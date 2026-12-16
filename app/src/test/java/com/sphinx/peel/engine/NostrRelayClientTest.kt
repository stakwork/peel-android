package com.sphinx.peel.engine

import androidx.test.core.app.ApplicationProvider
import com.sphinx.peel.storage.Setting
import com.sphinx.peel.storage.Storage
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class NostrRelayClientTest {
    private val myPub = "1".repeat(64)
    private val peerPub = "2".repeat(64)
    private val nostrDm = NostrChatId.dm(peerPub)
    private val nip29Chat = NostrChatId.nip29("wss://groups.0xchat.com", "peel-room")

    private fun newStorage() = Storage(ApplicationProvider.getApplicationContext(), account = "nostr-relay-${System.nanoTime()}")

    private class FakeNostrTransport(private val myPub: String) : NostrRelayTransport {
        var status = NostrAuthStatus(connected = false)
        var chats = mutableListOf<NostrChatSummary>()
        var events = mutableListOf<NostrEvent>()
        var nip29Groups = mutableListOf<NostrNip29Group>()
        var uploadedAttachments = mutableListOf<NostrUploadedAttachment>()
        var attachmentBytes = mutableMapOf<String, NostrDownloadedAttachment>()
        var lastSendAttachments = emptyList<String>()
        var logoutCalled = false
        var leftChatIds = mutableListOf<String>()

        override suspend fun authWithKey(
            nsec: String?,
            hex: String?,
            mnemonic: String?,
            generate: Boolean,
        ): NostrKeyAuthResult {
            status = NostrAuthStatus(
                connected = true,
                pubkey = myPub,
                npub = "npub1testkey1234567890",
                mode = "local",
                relays = listOf("wss://relay.damus.io"),
                blossomServers = listOf("https://blossom.primal.net"),
            )
            return NostrKeyAuthResult(true, myPub, "npub1testkey1234567890", "local")
        }

        override suspend fun authWithBunker(
            uri: String?,
            startQr: Boolean,
            relays: List<String>?,
            name: String?,
        ): NostrBunkerAuthResult {
            return if (startQr) {
                NostrBunkerAuthResult(
                    connected = false,
                    nostrConnectUri = "nostrconnect://clientpub?relay=wss%3A%2F%2Frelay.nsec.app&secret=xyz",
                    mode = "nip46",
                )
            } else {
                status = NostrAuthStatus(
                    connected = true,
                    pubkey = myPub,
                    npub = "npub1bunker1234567890",
                    mode = "nip46",
                    relays = listOf("wss://relay.nsec.app"),
                )
                NostrBunkerAuthResult(true, myPub, "npub1bunker1234567890", null, "nip46")
            }
        }

        override suspend fun authStatus(): NostrAuthStatus = status

        override suspend fun logout() {
            logoutCalled = true
            status = NostrAuthStatus(connected = false)
        }

        override suspend fun updateConfig(relays: List<String>?, blossomServers: List<String>?): NostrConfigResult {
            val nextRelays = relays ?: status.relays
            val nextBlossom = blossomServers ?: status.blossomServers
            status = status.copy(relays = nextRelays, blossomServers = nextBlossom)
            return NostrConfigResult(nextRelays, nextBlossom)
        }

        override suspend fun listChats(): List<NostrChatSummary> = chats.toList()

        override suspend fun fetchEvents(after: Long, limit: Int): NostrEventsPage {
            val filtered = events.filter { it.seq > after }.sortedBy { it.seq }
            val page = filtered.take(limit)
            val next = page.lastOrNull()?.seq ?: after
            return NostrEventsPage(page, next, hasMore = filtered.size > page.size)
        }

        override suspend fun listNip29Groups(relay: String): NostrNip29GroupList =
            NostrNip29GroupList(relay, NostrChatId.normalizeRelayHost(relay) ?: relay, nip29Groups.toList())

        override suspend fun joinNip29Group(
            relay: String,
            groupId: String,
            inviteCode: String?,
            name: String?,
        ): NostrNip29JoinResult {
            val chatId = NostrChatId.nip29(relay, groupId)
            val group = NostrNip29Group(
                chatId = chatId,
                groupId = groupId,
                relay = relay,
                relayHost = NostrChatId.normalizeRelayHost(relay) ?: relay,
                name = name ?: groupId,
                joinedAt = 12345L,
            )
            return NostrNip29JoinResult(ok = true, chatId = chatId, group = group, eventId = "9".repeat(64))
        }

        override suspend fun leaveNip29Group(chatId: String): NostrNip29LeaveResult {
            leftChatIds.add(chatId)
            return NostrNip29LeaveResult(ok = true, chatId = chatId, eventId = "8".repeat(64))
        }

        override suspend fun sendMessage(
            chatId: String?,
            participants: List<String>?,
            subject: String?,
            text: String?,
            replyTo: String?,
            attachments: List<String>,
            customEmojis: List<NostrCustomEmoji>,
            legacyNip04Fallback: Boolean,
        ): NostrSendResult {
            lastSendAttachments = attachments
            val seq = (events.maxOfOrNull { it.seq } ?: 0L) + 1L
            return NostrSendResult(
                ok = true,
                eventId = "%064x".format(seq),
                chatId = chatId.orEmpty(),
                protocol = if (chatId != null && NostrChatId.isNip29(chatId)) "nip29" else "nip17",
                seq = seq,
            )
        }

        override suspend fun sendReaction(
            chatId: String,
            targetEventId: String,
            emoji: String,
            targetPubkey: String?,
        ): NostrActionResult {
            val seq = (events.maxOfOrNull { it.seq } ?: 0L) + 1L
            return NostrActionResult(ok = true, eventId = "%064x".format(1000L + seq), seq = seq)
        }

        override suspend fun deleteMessage(chatId: String, targetEventId: String): NostrActionResult {
            val seq = (events.maxOfOrNull { it.seq } ?: 0L) + 1L
            return NostrActionResult(ok = true, eventId = "%064x".format(2000L + seq), seq = seq)
        }

        override suspend fun uploadAttachment(
            data: ByteArray,
            mimeType: String,
            filename: String?,
        ): NostrUploadedAttachment {
            val id = "att-${uploadedAttachments.size + 1}"
            val uploaded = NostrUploadedAttachment(
                id = id,
                url = "https://blossom.primal.net/$id",
                mimeType = mimeType,
                size = data.size.toLong(),
                sha256 = "a".repeat(64),
                filename = filename,
            )
            uploadedAttachments.add(uploaded)
            return uploaded
        }

        override suspend fun downloadAttachment(id: String): NostrDownloadedAttachment =
            attachmentBytes[id] ?: NostrDownloadedAttachment("bytes".toByteArray(), "image/png", "photo.png")

        override fun openStream(after: Long): Flow<NostrStreamFrame> = emptyFlow()
    }

    @Test
    fun `endpoint rejects cleartext non-loopback urls and redacts bearer token`() {
        assertNull(NostrRelayEndpoint.of("http://example.com:8096", "tok"))
        assertNull(NostrRelayEndpoint.of("https://home.example.com", "   "))
        val https = NostrRelayEndpoint.of("https://home.example.com/", "secret-token-123")
        assertNotNull(https)
        assertFalse(https!!.toString().contains("secret-token-123"))
        assertEquals("https://home.example.com", https.baseUrl)
        assertTrue(NostrRelayEndpoint.of("http://127.0.0.1:8096", "tok")!!.isLoopback)
    }

    @Test
    fun `attachment id validation blocks path traversal`() {
        assertTrue(NostrClient.isValidAttachmentId("abc_123-xyz.png"))
        assertFalse(NostrClient.isValidAttachmentId("../secret"))
        assertFalse(NostrClient.isValidAttachmentId("foo/bar"))
        assertFalse(NostrClient.isValidAttachmentId(""))
    }

    @Test
    fun `stream frame decodes event and status payloads`() {
        val evJson = """{"type":"event","event":{"seq":4,"type":"message","chatId":"$nostrDm","nostrEventId":"${"a".repeat(64)}","fromMe":false,"timestamp":1700000000000,"text":"gm"}}"""
        val evFrame = NostrStreamFrame.decode(evJson)
        assertTrue(evFrame is NostrStreamFrame.Event)
        assertEquals("gm", (evFrame as NostrStreamFrame.Event).event.text)

        val statusJson = """{"type":"status","connected":true,"pubkey":"$myPub","npub":"npub1abc","mode":"local","relays":["wss://relay.damus.io"]}"""
        val statusFrame = NostrStreamFrame.decode(statusJson)
        assertTrue(statusFrame is NostrStreamFrame.Status)
        assertTrue((statusFrame as NostrStreamFrame.Status).status.connected)
    }

    @Test
    fun `nostr engine handles key auth, bunker auth, config, catch-up, media, nip29, react, delete, and logout`() = runBlocking {
        val storage = newStorage()
        val fake = FakeNostrTransport(myPub)
        fake.chats.add(NostrChatSummary(chatId = nostrDm, kind = "dm", pubkey = peerPub, name = "Satoshi"))
        fake.events.add(
            NostrEvent(
                seq = 1L,
                type = "message",
                protocol = "nip17",
                chatId = nostrDm,
                nostrEventId = "a".repeat(64),
                senderPubkey = peerPub,
                fromMe = false,
                timestamp = 10_000L,
                text = "gm from nostr",
            ),
        )
        fake.nip29Groups.add(
            NostrNip29Group(
                chatId = nip29Chat,
                groupId = "peel-room",
                relay = "wss://groups.0xchat.com",
                relayHost = "groups.0xchat.com",
                name = "Peel Room",
            ),
        )

        val engine = NostrEngine(storage = storage, transport = fake, sleep = {})
        val keyAuth = engine.signInWithKey(generate = true)
        assertTrue(keyAuth.connected)
        assertEquals(myPub, storage.value(Setting.NOSTR_PUBKEY))
        assertEquals("1", storage.value(Setting.NOSTR_CURSOR))
        assertEquals(1, storage.messages(nostrDm).size)

        // Update relays & Blossom servers.
        val cfg = engine.updateConfig(
            relays = listOf("wss://nos.lol"),
            blossomServers = listOf("https://blossom.band"),
        )
        assertEquals(listOf("wss://nos.lol"), cfg.relays)
        assertEquals(listOf("https://blossom.band"), cfg.blossomServers)

        // Send message with attachment upload + download into nostrMediaDir.
        val sent = engine.sendMessage(
            chatId = nostrDm,
            text = "photo attached",
            localAttachments = listOf(com.sphinx.peel.transport.core.LocalAttachment("img".toByteArray(), "image/png", "cat.png")),
        )
        assertTrue(sent.ok)
        assertEquals(listOf("att-1"), fake.lastSendAttachments)
        val sentRow = storage.messages(nostrDm).first { it.nostrEventId == sent.eventId }
        val downloadedFile = engine.downloadAttachment(sentRow.id, "att-1", "cat.png")
        assertTrue(downloadedFile.exists())
        assertTrue(downloadedFile.absolutePath.contains("nostr_media"))

        // NIP-25 reaction & NIP-09 delete.
        engine.sendReaction(nostrDm, sent.eventId, "🤙", myPub)
        val reacted = storage.messages(nostrDm).first { it.nostrEventId == sent.eventId }
        assertEquals("🤙", SignalReaction.decodeList(reacted.reactionsJson).single().emoji)
        engine.deleteMessage(nostrDm, sent.eventId)
        assertTrue(storage.messages(nostrDm).first { it.nostrEventId == sent.eventId }.deleted)

        // NIP-29 browse, join, leave.
        val discovered = engine.listNip29Groups("wss://groups.0xchat.com")
        assertEquals(1, discovered.groups.size)
        val joined = engine.joinNip29Group("wss://groups.0xchat.com", "peel-room", name = "Peel Room")
        assertEquals(nip29Chat, joined.chatId)
        assertNotNull(storage.contact(nip29Chat))
        engine.leaveNip29Group(nip29Chat)
        assertEquals(listOf(nip29Chat), fake.leftChatIds)

        // Logout clears state.
        engine.logout()
        assertTrue(fake.logoutCalled)
        assertFalse(engine.state.value.connected)

        // NIP-46 bunker URI sign-in works cleanly.
        val bunker = engine.signInWithBunkerUri("bunker://remote?relay=wss://relay.nsec.app")
        assertTrue(bunker.connected)
        assertEquals("nip46", engine.state.value.mode)
        engine.stopStream()
    }
}
