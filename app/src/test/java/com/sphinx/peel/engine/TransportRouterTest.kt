package com.sphinx.peel.engine

import com.sphinx.peel.storage.MessageRow
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class TransportRouterTest {
    private val sphinxKey = "02" + "aa".repeat(32)
    private val signalDm = SignalChatId.dm("11111111-2222-3333-4444-555555555555")
    private val signalGroup = SignalChatId.group("YWJjZGVmZ2g=")
    private val nostrPubA = "a".repeat(64)
    private val nostrPubB = "b".repeat(64)
    private val nostrDm = NostrChatId.dm(nostrPubA)
    private val nostrNip29 = NostrChatId.nip29("wss://groups.0xchat.com", "peel-dev")

    private fun msg(
        id: Long,
        chat: String,
        transport: MessageTransport,
        timestamp: Long,
        deleted: Boolean = false,
        isControl: Boolean = false,
        body: String = """{"content":"hello"}""",
    ) = MessageRow(
        uuid = "u-$id",
        serverIndex = id,
        type = 0,
        chat = chat,
        fromMe = false,
        sender = null,
        body = body,
        msat = null,
        timestamp = timestamp,
        tag = null,
        paymentHash = null,
        id = id,
        deleted = deleted,
        transport = transport.raw,
        isControl = isControl,
    )

    @Test
    fun `signal chat id helpers validate and extract identifiers`() {
        assertTrue(SignalChatId.isDm(signalDm))
        assertTrue(SignalChatId.isSignal(signalDm))
        assertFalse(SignalChatId.isGroup(signalDm))
        assertEquals("11111111-2222-3333-4444-555555555555", SignalChatId.identifier(signalDm))

        assertTrue(SignalChatId.isGroup(signalGroup))
        assertTrue(SignalChatId.isSignal(signalGroup))
        assertFalse(SignalChatId.isDm(signalGroup))
        assertEquals("YWJjZGVmZ2g=", SignalChatId.identifier(signalGroup))

        assertFalse(SignalChatId.isSignal(sphinxKey))
        assertNull(SignalChatId.identifier(sphinxKey))
        assertEquals(signalDm, SignalChatId.dm(signalDm))
        assertEquals(signalGroup, SignalChatId.group(signalGroup))
    }

    @Test
    fun `unmerged chats route by chat id prefix`() {
        assertEquals(MessageTransport.SPHINX, TransportRouter.resolve(sphinxKey, null, latestMessageTransport = null))
        assertEquals(MessageTransport.SIGNAL, TransportRouter.resolve(signalDm, null, latestMessageTransport = null))
        assertEquals(MessageTransport.SIGNAL, TransportRouter.resolve(signalGroup, null, latestMessageTransport = null))
    }

    @Test
    fun `merged contact respects fixed default transport`() {
        val sphinxDefault = ContactLink(sphinxKey, signalDm, DefaultTransport.SPHINX)
        val signalDefault = ContactLink(sphinxKey, signalDm, DefaultTransport.SIGNAL)

        assertEquals(
            MessageTransport.SPHINX,
            TransportRouter.resolve(sphinxKey, sphinxDefault, latestMessageTransport = MessageTransport.SIGNAL),
        )
        assertEquals(
            MessageTransport.SIGNAL,
            TransportRouter.resolve(sphinxKey, signalDefault, latestMessageTransport = MessageTransport.SPHINX),
        )
    }

    @Test
    fun `merged contact last_used follows newest non-deleted non-control message`() {
        val link = ContactLink(sphinxKey, signalDm, DefaultTransport.LAST_USED)

        // Empty timeline falls back to Sphinx.
        assertEquals(MessageTransport.SPHINX, TransportRouter.resolve(sphinxKey, link, emptyList()))

        val timeline = listOf(
            msg(1, sphinxKey, MessageTransport.SPHINX, timestamp = 1_000L),
            msg(2, signalDm, MessageTransport.SIGNAL, timestamp = 2_000L),
            // Deleted newer Sphinx message must be ignored.
            msg(3, sphinxKey, MessageTransport.SPHINX, timestamp = 3_000L, deleted = true),
            // Control newer Sphinx message must be ignored.
            msg(4, sphinxKey, MessageTransport.SPHINX, timestamp = 4_000L, isControl = true),
        )
        assertEquals(MessageTransport.SIGNAL, TransportRouter.resolve(sphinxKey, link, timeline))

        // A real newer Sphinx message switches routing back to Sphinx.
        val updated = timeline + msg(5, sphinxKey, MessageTransport.SPHINX, timestamp = 5_000L)
        assertEquals(MessageTransport.SPHINX, TransportRouter.resolve(sphinxKey, link, updated))
    }

    @Test
    fun `explicit composer override wins over default transport`() {
        val sphinxDefault = ContactLink(sphinxKey, signalDm, DefaultTransport.SPHINX)
        val signalDefault = ContactLink(sphinxKey, signalDm, DefaultTransport.SIGNAL)
        val lastUsed = ContactLink(sphinxKey, signalDm, DefaultTransport.LAST_USED)

        assertEquals(
            MessageTransport.SIGNAL,
            TransportRouter.resolve(sphinxKey, sphinxDefault, MessageTransport.SPHINX, composerOverride = MessageTransport.SIGNAL),
        )
        assertEquals(
            MessageTransport.SPHINX,
            TransportRouter.resolve(sphinxKey, signalDefault, MessageTransport.SIGNAL, composerOverride = MessageTransport.SPHINX),
        )
        assertEquals(
            MessageTransport.SIGNAL,
            TransportRouter.resolve(sphinxKey, lastUsed, MessageTransport.SPHINX, composerOverride = MessageTransport.SIGNAL),
        )
    }

    @Test
    fun `targetChatId maps unified chat to concrete transport chat id`() {
        val link = ContactLink(sphinxKey, signalDm, DefaultTransport.LAST_USED)
        assertEquals(sphinxKey, TransportRouter.targetChatId(sphinxKey, link, MessageTransport.SPHINX))
        assertEquals(signalDm, TransportRouter.targetChatId(sphinxKey, link, MessageTransport.SIGNAL))
        assertEquals(signalGroup, TransportRouter.targetChatId(signalGroup, null, MessageTransport.SIGNAL))
    }

    @Test
    fun `nostr chat id helpers validate dms, private groups, and nip29 groups`() {
        assertTrue(NostrChatId.isDm(nostrDm))
        assertTrue(NostrChatId.isNostr(nostrDm))
        assertFalse(NostrChatId.isGroup(nostrDm))
        assertEquals(nostrPubA, NostrChatId.pubkey(nostrDm))

        val privateGroupA = NostrChatId.privateGroup(listOf(nostrPubB, nostrPubA, nostrPubA))
        val privateGroupB = NostrChatId.privateGroup(listOf(nostrPubA.uppercase(), nostrPubB))
        assertEquals(privateGroupA, privateGroupB)
        assertTrue(privateGroupA != null && NostrChatId.isPrivateGroup(privateGroupA))
        assertTrue(privateGroupA != null && NostrChatId.isGroup(privateGroupA))
        assertNull(NostrChatId.privateGroup(listOf(nostrPubA)))

        assertEquals("nostr:nip29:groups.0xchat.com/peel-dev", nostrNip29)
        assertTrue(NostrChatId.isNip29(nostrNip29))
        assertTrue(NostrChatId.isGroup(nostrNip29))
        assertEquals("groups.0xchat.com" to "peel-dev", NostrChatId.nip29Parts(nostrNip29))

        assertFalse(NostrChatId.isNostr(sphinxKey))
        assertFalse(NostrChatId.isNostr(signalDm))
    }

    @Test
    fun `unmerged nostr chats route to nostr`() {
        val privateGroup = NostrChatId.privateGroup(listOf(nostrPubA, nostrPubB))!!
        assertEquals(MessageTransport.NOSTR, TransportRouter.resolve(nostrDm, null, latestMessageTransport = null))
        assertEquals(MessageTransport.NOSTR, TransportRouter.resolve(privateGroup, null, latestMessageTransport = null))
        assertEquals(MessageTransport.NOSTR, TransportRouter.resolve(nostrNip29, null, latestMessageTransport = null))
    }

    @Test
    fun `three-transport merged contact routes across sphinx, signal, and nostr`() {
        val threeWay = ContactLink(
            unifiedId = sphinxKey,
            sphinxPubkey = sphinxKey,
            signalChatId = signalDm,
            nostrChatId = nostrDm,
            defaultTransport = DefaultTransport.LAST_USED,
        )
        assertEquals(listOf(MessageTransport.SPHINX, MessageTransport.SIGNAL, MessageTransport.NOSTR), threeWay.linkedTransports)

        val timeline = listOf(
            msg(1, sphinxKey, MessageTransport.SPHINX, timestamp = 1_000L),
            msg(2, signalDm, MessageTransport.SIGNAL, timestamp = 2_000L),
            msg(3, nostrDm, MessageTransport.NOSTR, timestamp = 3_000L),
        )
        assertEquals(MessageTransport.NOSTR, TransportRouter.resolve(sphinxKey, threeWay, timeline))
        assertEquals(
            MessageTransport.SIGNAL,
            TransportRouter.resolve(sphinxKey, threeWay, timeline, composerOverride = MessageTransport.SIGNAL),
        )
        assertEquals(nostrDm, TransportRouter.targetChatId(sphinxKey, threeWay, MessageTransport.NOSTR))
    }

    @Test
    fun `two-way signal and nostr link ignores unlinked sphinx default and falls back cleanly`() {
        val signalNostr = ContactLink(
            unifiedId = signalDm,
            sphinxPubkey = null,
            signalChatId = signalDm,
            nostrChatId = nostrDm,
            defaultTransport = DefaultTransport.SPHINX, // unlinked on this contact
        )
        // Unlinked composerOverride (SPHINX) and unlinked default (SPHINX) fall back to latest or first linked.
        assertEquals(
            MessageTransport.NOSTR,
            TransportRouter.resolve(signalDm, signalNostr, latestMessageTransport = MessageTransport.NOSTR, composerOverride = MessageTransport.SPHINX),
        )
        assertEquals(
            MessageTransport.SIGNAL,
            TransportRouter.resolve(signalDm, signalNostr, latestMessageTransport = null),
        )
    }
}
