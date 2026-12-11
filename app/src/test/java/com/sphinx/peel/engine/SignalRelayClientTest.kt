package com.sphinx.peel.engine

import androidx.test.core.app.ApplicationProvider
import com.sphinx.peel.storage.Setting
import com.sphinx.peel.storage.Storage
import java.time.Instant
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
class SignalRelayClientTest {
    private val signalDm = SignalChatId.dm("99999999-8888-7777-6666-555555555555")
    private val signalGroup = SignalChatId.group("Z3JvdXA5OQ==")

    private fun newStorage() = Storage(ApplicationProvider.getApplicationContext(), account = "relay-test-${System.nanoTime()}")

    private class FakeSignalTransport : SignalRelayTransport {
        var status = SignalLinkStatus(linked = false)
        var qrUri = "sgnl://linkdevice?uuid=abc&pub_key=xyz"
        var chats = mutableListOf<SignalChatSummary>()
        var events = mutableListOf<SignalEvent>()
        var uploadedCount = 0
        var lastSendAttachments = emptyList<String>()
        var attachmentBytes = mutableMapOf<String, SignalDownloadedAttachment>()
        var unlinkedCalled = false

        override suspend fun startLink(deviceName: String?) = SignalLinkStart(qrUri)
        override suspend fun linkStatus() = status
        override suspend fun unlink() {
            unlinkedCalled = true
            status = SignalLinkStatus(linked = false)
        }

        override suspend fun listChats() = chats.toList()
        override suspend fun fetchEvents(after: Long, limit: Int): SignalEventsPage {
            val filtered = events.filter { it.seq > after }.sortedBy { it.seq }
            val page = filtered.take(limit)
            val next = page.lastOrNull()?.seq ?: after
            return SignalEventsPage(page, next, hasMore = filtered.size > page.size)
        }

        override suspend fun sendMessage(
            chatId: String,
            text: String?,
            quote: SignalQuote?,
            attachments: List<String>,
            sticker: SignalSticker?,
        ): SignalActionResult {
            lastSendAttachments = attachments
            val seq = (events.maxOfOrNull { it.seq } ?: 0L) + 1L
            val ts = 50_000L + seq
            val ev = SignalEvent(
                seq = seq,
                kind = "message",
                chatId = chatId,
                sender = status.aci ?: "me",
                fromMe = true,
                timestamp = ts,
                text = text,
                quote = quote,
                attachments = attachments.map { SignalAttachmentRef(id = it, mimeType = "image/jpeg") }.takeIf { it.isNotEmpty() },
                sticker = sticker,
            )
            events.add(ev)
            return SignalActionResult(timestamp = ts, seq = seq, event = ev)
        }

        override suspend fun sendReaction(
            chatId: String,
            emoji: String,
            targetAuthor: String,
            targetTimestamp: Long,
            remove: Boolean,
        ): SignalActionResult {
            val seq = (events.maxOfOrNull { it.seq } ?: 0L) + 1L
            val ev = SignalEvent(
                seq = seq,
                kind = "reaction",
                chatId = chatId,
                sender = status.aci ?: "me",
                fromMe = true,
                timestamp = 60_000L + seq,
                emoji = emoji,
                targetAuthor = targetAuthor,
                targetTimestamp = targetTimestamp,
                isRemove = remove,
            )
            events.add(ev)
            return SignalActionResult(timestamp = ev.timestamp, seq = seq, event = ev)
        }

        override suspend fun editMessage(chatId: String, targetTimestamp: Long, text: String): SignalActionResult {
            val seq = (events.maxOfOrNull { it.seq } ?: 0L) + 1L
            val ev = SignalEvent(
                seq = seq,
                kind = "edit",
                chatId = chatId,
                sender = status.aci ?: "me",
                fromMe = true,
                timestamp = 70_000L + seq,
                text = text,
                targetTimestamp = targetTimestamp,
            )
            events.add(ev)
            return SignalActionResult(timestamp = ev.timestamp, seq = seq, event = ev)
        }

        override suspend fun deleteMessage(chatId: String, targetTimestamp: Long): SignalActionResult {
            val seq = (events.maxOfOrNull { it.seq } ?: 0L) + 1L
            val ev = SignalEvent(
                seq = seq,
                kind = "delete",
                chatId = chatId,
                sender = status.aci ?: "me",
                fromMe = true,
                timestamp = 80_000L + seq,
                targetTimestamp = targetTimestamp,
            )
            events.add(ev)
            return SignalActionResult(timestamp = ev.timestamp, seq = seq, event = ev)
        }

        override suspend fun sendReceipt(chatId: String, type: String, targetTimestamps: List<Long>, stop: Boolean) = Unit

        override suspend fun uploadAttachment(data: ByteArray, mimeType: String, filename: String?): SignalUploadedAttachment {
            uploadedCount++
            val id = "att-$uploadedCount"
            attachmentBytes[id] = SignalDownloadedAttachment(data, mimeType, filename)
            return SignalUploadedAttachment(id = id, mimeType = mimeType, filename = filename, size = data.size.toLong(), sha256 = "deadbeef")
        }

        override suspend fun downloadAttachment(id: String): SignalDownloadedAttachment =
            attachmentBytes[id] ?: throw SignalRelayException("not found", 404)

        override fun openStream(after: Long): Flow<SignalStreamFrame> = emptyFlow()
    }

    @Test
    fun `endpoint validation enforces https or loopback and hides token`() {
        val https = SignalRelayEndpoint.of("https://home.example.com/", "secret-token-123")
        assertNotNull(https)
        assertEquals("https://home.example.com", https!!.baseUrl)
        assertFalse(https.toString().contains("secret-token-123"))

        assertNotNull(SignalRelayEndpoint.of("http://127.0.0.1:8443", "tok"))
        assertNull(SignalRelayEndpoint.of("http://home.example.com", "tok"))
        assertNull(SignalRelayEndpoint.of("https://home.example.com", "   "))

        val box = BoxLink(
            url = "https://box.example.com",
            actor = "alice",
            name = "Alice",
            token = "strut-person.abc",
            exp = Instant.now().plusSeconds(3600),
            linkedAt = Instant.now(),
            renewedAt = Instant.now(),
        )
        val fromBox = SignalRelayEndpoint.fromBox(box)
        assertNotNull(fromBox)
        assertEquals("https://box.example.com", fromBox!!.baseUrl)
        assertEquals("strut-person.abc", fromBox.token)
    }

    @Test
    fun `attachment id validation rejects path traversal`() {
        assertTrue(SignalClient.isValidAttachmentId("att_123-abc.jpg"))
        assertFalse(SignalClient.isValidAttachmentId("../secret"))
        assertFalse(SignalClient.isValidAttachmentId("a/b"))
        assertFalse(SignalClient.isValidAttachmentId(""))
    }

    @Test
    fun `stream frame decoder parses event, ready, and link_status`() {
        val ready = SignalStreamFrame.decode("""{"type":"ready","lastSeq":42,"linked":true}""")
        assertEquals(SignalStreamFrame.Ready(42L, true), ready)

        val linkStatus = SignalStreamFrame.decode("""{"type":"link_status","status":{"linked":true,"account":"+15551234567"}}""")
        assertEquals(
            SignalStreamFrame.LinkStatus(SignalLinkStatus(linked = true, account = "+15551234567")),
            linkStatus,
        )

        val evFrame = SignalStreamFrame.decode(
            """{"type":"event","event":{"seq":7,"kind":"message","chatId":"$signalDm","fromMe":false,"timestamp":12345,"text":"hi"}}""",
        )
        assertTrue(evFrame is SignalStreamFrame.Event)
        assertEquals("hi", (evFrame as SignalStreamFrame.Event).event.text)
    }

    @Test
    fun `signal engine catches up events, sends attachments, and downloads media`() = runBlocking {
        val storage = newStorage()
        val fake = FakeSignalTransport().apply {
            status = SignalLinkStatus(linked = true, account = "+15550001111", aci = "my-aci")
            chats.add(SignalChatSummary(id = signalDm, kind = "dm", name = "Carol"))
            chats.add(SignalChatSummary(id = signalGroup, kind = "group", name = "Design"))
            events.add(
                SignalEvent(
                    seq = 1L,
                    kind = "message",
                    chatId = signalDm,
                    sender = "carol-aci",
                    fromMe = false,
                    timestamp = 10_000L,
                    text = "hello from signal",
                ),
            )
            events.add(
                SignalEvent(
                    seq = 2L,
                    kind = "reaction",
                    chatId = signalDm,
                    sender = "carol-aci",
                    fromMe = false,
                    timestamp = 10_100L,
                    emoji = "❤️",
                    targetTimestamp = 10_000L,
                    isRemove = false,
                ),
            )
        }

        val engine = SignalEngine(storage, fake, sleep = {})
        engine.syncChats()
        val applied = engine.catchUp(pageSize = 1)
        assertEquals(2, applied)
        assertEquals("2", storage.value(Setting.SIGNAL_CURSOR))

        val msgs = storage.messages(signalDm)
        assertEquals(1, msgs.size)
        assertEquals(1, SignalReaction.decodeList(msgs.first().reactionsJson).size)

        // Upload + send an attachment message.
        val result = engine.sendMessage(
            chatId = signalDm,
            text = "see photo",
            localAttachments = listOf(com.sphinx.peel.transport.core.LocalAttachment(byteArrayOf(1, 2, 3, 4), "image/jpeg", "pic.jpg")),
        )
        assertEquals(1, fake.uploadedCount)
        assertEquals(listOf("att-1"), fake.lastSendAttachments)
        assertEquals(3L, result.seq)

        // Download the attachment into storage.signalMediaDir().
        val sentRow = storage.messages(signalDm).last()
        val cachedFile = engine.downloadAttachment(sentRow.id, "att-1", "pic.jpg")
        assertTrue(cachedFile.exists())
        assertEquals(4L, cachedFile.length())
        assertEquals(cachedFile.absolutePath, storage.message(sentRow.id)?.signalLocalPath)

        // Unlink clears linked state.
        engine.unlink()
        assertTrue(fake.unlinkedCalled)
        assertFalse(engine.state.value.linked)
    }
}
