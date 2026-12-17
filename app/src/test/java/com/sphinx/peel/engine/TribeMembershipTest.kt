package com.sphinx.peel.engine

import com.sphinx.peel.storage.TribeStatus
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class TribeMembershipTest {
    private val ownKey = "02me"
    private val tribeKey = "02tribe"
    private val ownHost = "tribes.sphinx.chat"

    private fun senderJson(
        pubkey: String? = tribeKey,
        alias: String? = "Alice",
        host: String? = ownHost,
        role: Int? = null,
    ): String = JSONObject().apply {
        if (pubkey != null) put("pubkey", pubkey)
        if (alias != null) put("alias", alias)
        if (host != null) put("host", host)
        if (role != null) put("role", role)
    }.toString()

    private fun input(
        uuid: String? = "u1",
        serverIndex: Long? = 1L,
        type: Int? = 0,
        fromMe: Boolean = false,
        sentTo: String? = if (fromMe) tribeKey else null,
        sender: String? = senderJson(),
        body: String? = """{"content":"hi"}""",
        tag: String? = null,
    ) = InboundTribeInput(
        uuid = uuid,
        serverIndex = serverIndex,
        type = type,
        fromMe = fromMe,
        sentTo = sentTo,
        senderJson = sender,
        body = body,
        msat = null,
        timestamp = 1_000L,
        tag = tag,
        paymentHash = null,
    )

    // MARK: - membership state machine

    @Test
    fun `own groupJoin marks active and role 0 marks owner`() {
        val initial = TribeState(pubkey = tribeKey, left = true, status = TribeStatus.PENDING)
        val changed = TribeMembership.membership(
            type = GROUP_JOIN_MESSAGE_TYPE,
            fromMe = true,
            senderRole = 0,
            senderAlias = "Me",
            tribe = initial,
            sent = "Me",
            echoed = emptySet(),
            replaying = true,
        )
        assertNotNull(changed)
        assertFalse(changed!!.left)
        assertEquals(TribeStatus.ACTIVE, changed.status)
        assertTrue(changed.isOwner)
    }

    @Test
    fun `own groupLeave marks tribe left`() {
        val initial = TribeState(pubkey = tribeKey, left = false, status = TribeStatus.ACTIVE)
        val changed = TribeMembership.membership(
            type = GROUP_LEAVE_MESSAGE_TYPE,
            fromMe = true,
            senderRole = null,
            senderAlias = "Me",
            tribe = initial,
            sent = "Me",
            echoed = emptySet(),
            replaying = true,
        )
        assertNotNull(changed)
        assertTrue(changed!!.left)
    }

    @Test
    fun `tribeDelete from owner marks deleted and marks left only when replaying`() {
        val initial = TribeState(pubkey = tribeKey, left = false, status = TribeStatus.ACTIVE)

        val replayed = TribeMembership.membership(
            type = TRIBE_DELETE_MESSAGE_TYPE,
            fromMe = false,
            senderRole = 0,
            senderAlias = "Owner",
            tribe = initial,
            sent = "Me",
            echoed = emptySet(),
            replaying = true,
        )
        assertNotNull(replayed)
        assertEquals(TribeStatus.DELETED, replayed!!.status)
        assertTrue(replayed.left)

        val live = TribeMembership.membership(
            type = TRIBE_DELETE_MESSAGE_TYPE,
            fromMe = false,
            senderRole = 0,
            senderAlias = "Owner",
            tribe = initial,
            sent = "Me",
            echoed = emptySet(),
            replaying = false,
        )
        assertNotNull(live)
        assertEquals(TribeStatus.DELETED, live!!.status)
        assertFalse(live.left)
    }

    @Test
    fun `owner decisions without role 0 are ignored`() {
        val initial = TribeState(pubkey = tribeKey, left = false, status = TribeStatus.ACTIVE)
        for (type in listOf(TRIBE_DELETE_MESSAGE_TYPE, GROUP_KICK_MESSAGE_TYPE, MEMBER_REJECT_MESSAGE_TYPE, MEMBER_APPROVE_MESSAGE_TYPE)) {
            val changed = TribeMembership.membership(
                type = type,
                fromMe = false,
                senderRole = 1,
                senderAlias = "Me",
                tribe = initial,
                sent = "Me",
                echoed = emptySet(),
                replaying = true,
            )
            assertNull("type $type from non-owner should be ignored", changed)
        }
    }

    @Test
    fun `groupKick and memberReject update status for non-owner`() {
        val initial = TribeState(pubkey = tribeKey, isOwner = false, left = false, status = TribeStatus.ACTIVE)
        val kicked = TribeMembership.membership(
            type = GROUP_KICK_MESSAGE_TYPE,
            fromMe = false,
            senderRole = 0,
            senderAlias = "Owner",
            tribe = initial,
            sent = "Me",
            echoed = emptySet(),
            replaying = false,
        )
        assertEquals(TribeStatus.REMOVED, kicked?.status)

        val rejected = TribeMembership.membership(
            type = MEMBER_REJECT_MESSAGE_TYPE,
            fromMe = false,
            senderRole = 0,
            senderAlias = "Owner",
            tribe = initial.copy(status = TribeStatus.PENDING),
            sent = "Me",
            echoed = emptySet(),
            replaying = false,
        )
        assertEquals(TribeStatus.REJECTED, rejected?.status)
    }

    @Test
    fun `memberApprove activates pending or left non-deleted tribe, never a deleted tribe`() {
        val pending = TribeState(pubkey = tribeKey, left = false, status = TribeStatus.PENDING)
        val approved = TribeMembership.membership(
            type = MEMBER_APPROVE_MESSAGE_TYPE,
            fromMe = false,
            senderRole = 0,
            senderAlias = "Me_2",
            tribe = pending,
            sent = "Me",
            echoed = emptySet(),
            replaying = true,
        )
        assertEquals(TribeStatus.ACTIVE, approved?.status)

        val leftTribe = TribeState(pubkey = tribeKey, left = true, status = TribeStatus.ACTIVE)
        val rejoined = TribeMembership.membership(
            type = MEMBER_APPROVE_MESSAGE_TYPE,
            fromMe = false,
            senderRole = 0,
            senderAlias = "SomeoneElse",
            tribe = leftTribe,
            sent = "Me",
            echoed = emptySet(),
            replaying = true,
        )
        assertNotNull(rejoined)
        assertFalse(rejoined!!.left)
        assertEquals(TribeStatus.ACTIVE, rejoined.status)

        val deletedTribe = TribeState(pubkey = tribeKey, left = true, status = TribeStatus.DELETED)
        val stillDeleted = TribeMembership.membership(
            type = MEMBER_APPROVE_MESSAGE_TYPE,
            fromMe = false,
            senderRole = 0,
            senderAlias = "Me",
            tribe = deletedTribe,
            sent = "Me",
            echoed = emptySet(),
            replaying = true,
        )
        assertNull(stillDeleted)
    }

    // MARK: - discovery, replay, and batch processing

    @Test
    fun `discoveredTribe requires core-known non-person with host and keeps only own host`() {
        assertNull(TribeMembership.discoveredTribe(tribeKey, fromMe = false, trustSender = true, senderHost = ownHost, ownTribeHost = ownHost, isPerson = true))
        assertNull(TribeMembership.discoveredTribe(tribeKey, fromMe = false, trustSender = true, senderHost = ownHost, ownTribeHost = ownHost, isPerson = null))
        assertNull(TribeMembership.discoveredTribe(tribeKey, fromMe = false, trustSender = false, senderHost = ownHost, ownTribeHost = ownHost, isPerson = false))
        assertNull(TribeMembership.discoveredTribe(tribeKey, fromMe = true, trustSender = false, senderHost = null, ownTribeHost = ownHost, isPerson = false))

        val own = TribeMembership.discoveredTribe(tribeKey, fromMe = false, trustSender = true, senderHost = ownHost, ownTribeHost = ownHost, isPerson = false)
        assertEquals(ownHost, own?.host)

        val other = TribeMembership.discoveredTribe(tribeKey, fromMe = false, trustSender = true, senderHost = "evil.example", ownTribeHost = ownHost, isPerson = false)
        assertNotNull(other)
        assertNull(other?.host)
    }

    @Test
    fun `restore replay of groupJoin then groupLeave marks tribe left and drops subsequent messages`() {
        val batch = TribeMessageProcessor.processBatch(
            inputs = listOf(
                input(uuid = "j1", serverIndex = 1, type = GROUP_JOIN_MESSAGE_TYPE, fromMe = true, sender = senderJson(pubkey = tribeKey, alias = "Me"), tag = "t-join"),
                input(uuid = "m1", serverIndex = 2, type = 0, fromMe = false, sender = senderJson(pubkey = tribeKey, alias = "Bob")),
                input(uuid = "l1", serverIndex = 3, type = GROUP_LEAVE_MESSAGE_TYPE, fromMe = true, sender = senderJson(pubkey = tribeKey, alias = "Me"), tag = "t-leave"),
                input(uuid = "m2", serverIndex = 4, type = 0, fromMe = false, sender = senderJson(pubkey = tribeKey, alias = "Bob")),
            ),
            accountKey = ownKey,
            accountAlias = "Me",
            ownTribeHost = ownHost,
            expectedSender = null,
            restoring = true,
            initialTribes = emptyMap(),
            initialEchoedAliases = emptyMap(),
            notListed = emptySet(),
            inCoreState = { it == tribeKey },
            isPersonLookup = { if (it == tribeKey) false else null },
            holdsTag = { _, _, _, _, _, _, _ -> false },
        )

        assertTrue(batch.updatedTribes[tribeKey]?.left == true)
        assertEquals(listOf("j1", "m1", "l1"), batch.messagesToStore.map { it.uuid })
        assertEquals(listOf("m1"), batch.incomingRows.map { it.uuid })
    }

    @Test
    fun `restore replay of tribeDelete marks tribe left and deleted and drops later messages`() {
        val batch = TribeMessageProcessor.processBatch(
            inputs = listOf(
                input(uuid = "j1", serverIndex = 1, type = GROUP_JOIN_MESSAGE_TYPE, fromMe = true, sender = senderJson(pubkey = tribeKey, alias = "Me")),
                input(uuid = "d1", serverIndex = 2, type = TRIBE_DELETE_MESSAGE_TYPE, fromMe = false, sender = senderJson(pubkey = tribeKey, alias = "Owner", role = 0)),
                input(uuid = "m2", serverIndex = 3, type = 0, fromMe = false, sender = senderJson(pubkey = tribeKey, alias = "Bob")),
            ),
            accountKey = ownKey,
            accountAlias = "Me",
            ownTribeHost = ownHost,
            expectedSender = null,
            restoring = true,
            initialTribes = emptyMap(),
            initialEchoedAliases = emptyMap(),
            notListed = emptySet(),
            inCoreState = { it == tribeKey },
            isPersonLookup = { if (it == tribeKey) false else null },
            holdsTag = { _, _, _, _, _, _, _ -> false },
        )

        val state = batch.updatedTribes[tribeKey]
        assertNotNull(state)
        assertTrue(state!!.left)
        assertEquals(TribeStatus.DELETED, state.status)
        assertEquals(listOf("j1"), batch.messagesToStore.map { it.uuid })
    }

    @Test
    fun `replayed tag from another member is dropped before changing membership`() {
        val batch = TribeMessageProcessor.processBatch(
            inputs = listOf(
                input(uuid = "j1", serverIndex = 1, type = GROUP_JOIN_MESSAGE_TYPE, fromMe = true, sender = senderJson(pubkey = tribeKey, alias = "Me"), tag = "same-tag"),
                input(uuid = "forged-leave", serverIndex = 2, type = GROUP_LEAVE_MESSAGE_TYPE, fromMe = true, sender = senderJson(pubkey = tribeKey, alias = "Me"), tag = "same-tag"),
            ),
            accountKey = ownKey,
            accountAlias = "Me",
            ownTribeHost = ownHost,
            expectedSender = null,
            restoring = true,
            initialTribes = emptyMap(),
            initialEchoedAliases = emptyMap(),
            notListed = emptySet(),
            inCoreState = { it == tribeKey },
            isPersonLookup = { if (it == tribeKey) false else null },
            holdsTag = { _, _, _, _, _, _, _ -> false },
        )

        assertFalse(batch.updatedTribes[tribeKey]!!.left)
        assertEquals(listOf("j1"), batch.messagesToStore.map { it.uuid })
    }

    @Test
    fun `unfiled tribe message unknown to core is held for registry confirmation rather than inserted`() {
        val batch = TribeMessageProcessor.processBatch(
            inputs = listOf(
                input(uuid = "j1", serverIndex = 1, type = GROUP_JOIN_MESSAGE_TYPE, fromMe = true, sentTo = null, sender = senderJson(pubkey = tribeKey, alias = "Me", host = ownHost)),
            ),
            accountKey = ownKey,
            accountAlias = "Me",
            ownTribeHost = ownHost,
            expectedSender = null,
            restoring = true,
            initialTribes = emptyMap(),
            initialEchoedAliases = emptyMap(),
            notListed = emptySet(),
            inCoreState = { false },
            isPersonLookup = { null },
            holdsTag = { _, _, _, _, _, _, _ -> false },
        )

        assertTrue(batch.contactsToUpsert.isEmpty())
        assertTrue(batch.messagesToStore.isEmpty())
        assertTrue(batch.confirmTribes)
        assertEquals(1, batch.held.size)
        assertEquals(ownHost, batch.held[0].host)
    }

    @Test
    fun `incoming message from unknown pubkey without memberApprove is dropped`() {
        val batch = TribeMessageProcessor.processBatch(
            inputs = listOf(
                input(uuid = "m1", serverIndex = 1, type = 0, fromMe = false, sender = senderJson(pubkey = "02unknown", alias = "Ghost", host = ownHost)),
            ),
            accountKey = ownKey,
            accountAlias = "Me",
            ownTribeHost = ownHost,
            expectedSender = null,
            restoring = true,
            initialTribes = emptyMap(),
            initialEchoedAliases = emptyMap(),
            notListed = emptySet(),
            inCoreState = { false },
            isPersonLookup = { null },
            holdsTag = { _, _, _, _, _, _, _ -> false },
        )

        assertTrue(batch.contactsToUpsert.isEmpty())
        assertTrue(batch.messagesToStore.isEmpty())
        assertTrue(batch.held.isEmpty())
    }

    // MARK: - HeldTribeBuffer registry confirmation gate

    @Test
    fun `confirm drops 404 and deleted tribes as notListed and confirms live tribes`() = runBlocking {
        val buffer = HeldTribeBuffer<String>()
        buffer.hold("02gone", "m-gone", ownHost, isKnownTribe = false)
        buffer.hold("02del", "m-del", ownHost, isKnownTribe = false)
        buffer.hold("02live", "m-live", ownHost, isKnownTribe = false)

        val confirmed = mutableListOf<Pair<String, List<String>>>()
        buffer.confirm(
            isClosed = { false },
            isKnownTribe = { false },
            fetch = { pubkey, _ ->
                when (pubkey) {
                    "02gone" -> throw TribeInfo.NotServedException(404)
                    "02del" -> TribeInfo(pubkey = pubkey, name = "Old", img = null, pricePerMessageMsat = 0, escrowMsat = 0, deleted = true)
                    else -> TribeInfo(pubkey = pubkey, name = "Live Tribe", img = null, pricePerMessageMsat = 0, escrowMsat = 0, deleted = false)
                }
            },
            onConfirmed = { pubkey, _, _, msgs -> confirmed.add(pubkey to msgs) },
            onReplayKnown = { _, _ -> },
        )

        assertEquals(listOf("02live" to listOf("m-live")), confirmed)
        val notListed = buffer.notListedSnapshot()
        assertTrue("02gone" in notListed)
        assertTrue("02del" in notListed)
        assertFalse("02live" in notListed)
    }

    @Test
    fun `confirm keeps held tribe on transient error for later retry`() = runBlocking {
        val buffer = HeldTribeBuffer<String>()
        buffer.hold("02flaky", "m1", ownHost, isKnownTribe = false)

        buffer.confirm(
            isClosed = { false },
            isKnownTribe = { false },
            fetch = { _, _ -> throw java.io.IOException("network down") },
            onConfirmed = { _, _, _, _ -> },
            onReplayKnown = { _, _ -> },
        )

        assertTrue(buffer.hasPendingHosts())
        assertFalse("02flaky" in buffer.notListedSnapshot())
    }

    @Test
    fun `parsePeoplePubkeys excludes tribes without contact_key`() {
        val json = """
            [
                {"pubkey":"02alice","contact_key":"ck_alice","my_idx":1},
                {"pubkey":"02tribe_null","contact_key":null,"my_idx":2},
                {"pubkey":"02tribe_absent","my_idx":3},
                {"pubkey":"02tribe_empty","contact_key":"","my_idx":4},
                {"pubkey":"02bob","contact_key":"ck_bob","my_idx":5}
            ]
        """.trimIndent()

        assertEquals(listOf("02alice", "02bob"), TribeMembership.parsePeoplePubkeys(json))
    }
}
