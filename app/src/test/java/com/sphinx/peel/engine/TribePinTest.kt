package com.sphinx.peel.engine

import androidx.test.core.app.ApplicationProvider
import com.sphinx.peel.storage.MessageRow
import com.sphinx.peel.storage.Storage
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class TribePinTest {
    private fun row(
        uuid: String? = "u1",
        type: Int = 0,
        fromMe: Boolean = false,
        serverIndex: Long? = 10L,
        status: String? = null,
        deleted: Boolean = false,
        chat: String = "02t1",
        body: String? = """{"content":"hello"}""",
    ) = MessageRow(
        uuid = uuid,
        serverIndex = serverIndex,
        type = type,
        chat = chat,
        fromMe = fromMe,
        sender = null,
        body = body,
        msat = null,
        timestamp = 1_000L,
        tag = null,
        paymentHash = null,
        status = status,
        deleted = deleted,
    )

    @Test
    fun `any delivered user message is pinnable and non-user or undelivered ones are not`() {
        // Incoming user messages: text, attachments (PDF/image/audio/video/file), calls.
        assertTrue(row(type = 0).isPinnable())
        assertTrue(row(type = ATTACHMENT_MESSAGE_TYPE, body = """{"mediaType":"application/pdf"}""").isPinnable())
        assertTrue(row(type = ATTACHMENT_MESSAGE_TYPE, body = """{"mediaType":"image/png"}""").isPinnable())
        assertTrue(row(type = ATTACHMENT_MESSAGE_TYPE, body = """{"mediaType":"audio/wav"}""").isPinnable())
        assertTrue(row(type = ATTACHMENT_MESSAGE_TYPE, body = """{"mediaType":"video/mp4"}""").isPinnable())
        assertTrue(row(type = CALL_MESSAGE_TYPE, body = """{"content":"call::{\"link\":\"https://meet.example/rooms/sphinx.call.1\"}"}""").isPinnable())

        // Own messages must be delivered by the tribe (serverIndex or DELIVERED status).
        assertTrue(row(type = 0, fromMe = true, serverIndex = 42L, status = null).isPinnable())
        assertTrue(row(type = ATTACHMENT_MESSAGE_TYPE, fromMe = true, serverIndex = null, status = SendStatus.DELIVERED.raw).isPinnable())
        assertFalse(row(type = 0, fromMe = true, serverIndex = null, status = SendStatus.PENDING.raw).isPinnable())
        assertFalse(row(type = ATTACHMENT_MESSAGE_TYPE, fromMe = true, serverIndex = null, status = SendStatus.FAILED.raw).isPinnable())
        assertFalse(row(type = 0, fromMe = true, serverIndex = null, status = null).isPinnable())

        // Missing/blank uuid and deleted messages are never pinnable.
        assertFalse(row(uuid = null).isPinnable())
        assertFalse(row(uuid = "").isPinnable())
        assertFalse(row(uuid = "   ").isPinnable())
        assertFalse(row(type = ATTACHMENT_MESSAGE_TYPE, deleted = true).isPinnable())

        // Membership notes, payments, boosts, requests, and protocol messages are never pinnable.
        for (nonUserType in listOf(
            INVOICE_MESSAGE_TYPE,
            DIRECT_PAYMENT_MESSAGE_TYPE,
            BOOST_MESSAGE_TYPE,
            GROUP_JOIN_MESSAGE_TYPE,
            GROUP_LEAVE_MESSAGE_TYPE,
            GROUP_KICK_MESSAGE_TYPE,
            DELETE_MESSAGE_TYPE,
            MEMBER_REQUEST_MESSAGE_TYPE,
            MEMBER_APPROVE_MESSAGE_TYPE,
            MEMBER_REJECT_MESSAGE_TYPE,
            TRIBE_RECORD_MESSAGE_TYPE,
            36,
            37,
        )) {
            assertFalse("type $nonUserType should not be pinnable", row(type = nonUserType).isPinnable())
        }
    }

    @Test
    fun `live TribeRecord only signals a coalesced registry refresh and never changes pin directly`() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<android.content.Context>()
        val storage = Storage(context, "tribe-pin-${System.nanoTime()}")
        val club = "02c1ab"
        storage.upsertContact(club, alias = null, photoUrl = null, isTribe = true, ready = true)
        storage.updateTribeInfo(club, "Club", null, pin = "existing-pin")
        storage.upsertContact("alice", alias = "Alice", photoUrl = null, isTribe = false, ready = true)

        fun tribeRecordRow(chat: String = club, pinInBody: String?, fromMe: Boolean = false): MessageRow {
            val inner = JSONObject().put("pubkey", chat).put("name", "Club").put("pin", pinInBody ?: JSONObject.NULL).toString()
            val encoded = java.util.Base64.getUrlEncoder().withoutPadding().encodeToString(inner.toByteArray(Charsets.UTF_8))
            val content = JSONObject().put("record", encoded).put("sig", "ab".repeat(65)).toString()
            val body = JSONObject().put("content", content).toString()
            return row(uuid = "rec-${System.nanoTime()}", type = TRIBE_RECORD_MESSAGE_TYPE, fromMe = fromMe, chat = chat, body = body)
        }

        // Replayed records from history, own records, and direct-contact records do nothing.
        assertEquals(emptyList<String>(), liveTribeRecordChats(listOf(tribeRecordRow(pinInBody = "forged-pin")), isLive = false, storage = storage))
        assertEquals(emptyList<String>(), liveTribeRecordChats(listOf(tribeRecordRow(pinInBody = "forged-pin", fromMe = true)), isLive = true, storage = storage))
        assertEquals(emptyList<String>(), liveTribeRecordChats(listOf(tribeRecordRow(chat = "alice", pinInBody = "forged-pin")), isLive = true, storage = storage))
        assertEquals("existing-pin", storage.contact(club)?.pin)

        // A live record for a tribe signals that tribe for refresh without changing contact.pin by itself,
        // even when the record body names a different pin.
        val liveRows = listOf(
            tribeRecordRow(pinInBody = "forged-pin"),
            tribeRecordRow(pinInBody = null),
        )
        val signaled = liveTribeRecordChats(liveRows, isLive = true, storage = storage)
        assertEquals(listOf(club), signaled)
        assertEquals("existing-pin", storage.contact(club)?.pin)

        // Repeated live signals coalesce so at most one refresh per tribe is in flight at a time,
        // and the pin changes only when the registry refresh writes its authoritative result.
        var refreshes = 0
        var gate = CompletableDeferred<Unit>()
        var started = CompletableDeferred<Unit>()
        var registryPin: String? = "registry-pin"
        val refresher = TribeRefresher(this) { chat ->
            refreshes += 1
            started.complete(Unit)
            gate.await()
            storage.updateTribeInfo(chat, "Club", null, pin = registryPin)
        }

        val firstJob = refresher.schedule(club)
        assertTrue(firstJob != null)
        started.await()
        // While refresh is in flight, a second live signal is coalesced and pin has not changed yet.
        assertNull(refresher.schedule(club))
        assertEquals("existing-pin", storage.contact(club)?.pin)
        assertEquals(1, refreshes)

        // Completing the registry refresh applies the registry's pin.
        gate.complete(Unit)
        firstJob!!.join()
        assertEquals("registry-pin", storage.contact(club)?.pin)

        // Once the first refresh finishes, a subsequent live signal schedules a fresh registry check.
        gate = CompletableDeferred()
        started = CompletableDeferred()
        registryPin = null
        val secondJob = refresher.schedule(club)
        assertTrue(secondJob != null)
        started.await()
        gate.complete(Unit)
        secondJob!!.join()
        assertEquals(2, refreshes)
        assertNull(storage.contact(club)?.pin)
    }
}
