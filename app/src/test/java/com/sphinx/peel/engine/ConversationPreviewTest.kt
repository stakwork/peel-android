package com.sphinx.peel.engine

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/// `ConversationPreview.line`: PeelCore's `ConversationPreviewTests`.
@RunWith(RobolectricTestRunner::class)
class ConversationPreviewTest {
    private fun body(content: String? = null, mediaType: String? = null) =
        JSONObject().apply { content?.let { put("content", it) }; mediaType?.let { put("mediaType", it) } }.toString()

    private fun line(
        type: Int, content: String? = null, media: String? = null, me: Boolean = false,
        deleted: Boolean = false, tribe: Boolean = false, from: String? = null,
    ) = ConversationPreview.line(
        type, body(content, media), deleted, me, tribe, from?.let { JSONObject().put("alias", it).toString() },
    )

    @Test
    fun `text and own prefix`() {
        assertEquals("hello you", line(0, "hello **you**"))
        assertEquals("You: hi", line(0, "hi", me = true))
    }

    @Test
    fun `wordless messages say what they are`() {
        assertEquals("Photo", line(ATTACHMENT_MESSAGE_TYPE, media = "image/png"))
        assertEquals("Video", line(ATTACHMENT_MESSAGE_TYPE, media = "video/mp4"))
        assertEquals("Voice message", line(ATTACHMENT_MESSAGE_TYPE, media = "audio/wav"))
        assertEquals("File", line(ATTACHMENT_MESSAGE_TYPE, media = "application/zip"))
        assertEquals("Payment", line(DIRECT_PAYMENT_MESSAGE_TYPE))
        assertEquals("Payment request", line(INVOICE_MESSAGE_TYPE))
        assertEquals("Call", line(CALL_MESSAGE_TYPE))
        assertEquals("Message deleted", line(0, deleted = true))
        assertEquals("You: Photo", line(ATTACHMENT_MESSAGE_TYPE, media = "image/png", me = true))
    }

    @Test
    fun `a caption wins over the kind, and a gif is named`() {
        assertEquals("look", line(ATTACHMENT_MESSAGE_TYPE, "look", media = "image/png"))
        val gif = "giphy::" + java.util.Base64.getEncoder().encodeToString("""{"text":"wow"}""".toByteArray())
        assertEquals("GIF: wow", line(0, gif))
        val bare = "giphy::" + java.util.Base64.getEncoder().encodeToString("""{"id":"1"}""".toByteArray())
        assertEquals("GIF", line(0, bare))
    }

    @Test
    fun `a tribe names the sender and a contact does not`() {
        assertEquals("Paul: this is a test", line(0, "this is a test", tribe = true, from = "Paul"))
        assertEquals("Paul: Photo", line(ATTACHMENT_MESSAGE_TYPE, media = "image/png", tribe = true, from = "Paul"))
        assertEquals("You: hi", line(0, "hi", me = true, tribe = true, from = "Paul"))
        assertEquals("hi", line(0, "hi", tribe = true, from = null))
        assertEquals("hi", line(0, "hi", tribe = true, from = "  "))
        assertEquals("hi", line(0, "hi", tribe = false, from = "Paul"))
    }

    @Test
    fun `a boost reads as a sentence without a prefix`() {
        val sender = JSONObject().put("alias", "Paul").toString()
        fun boost(fromMe: Boolean, onMine: Boolean, from: String? = sender, msat: Long? = 5000, deleted: Boolean = false) =
            ConversationPreview.line(BOOST_MESSAGE_TYPE, "{}", deleted, fromMe, true, from, msat, onMine)
        assertEquals("You boosted a message: 5 sats", boost(fromMe = true, onMine = false))
        assertEquals("Paul boosted your message: 5 sats", boost(fromMe = false, onMine = true))
        assertEquals("Paul boosted a message: 5 sats", boost(fromMe = false, onMine = false))
        assertEquals("Someone boosted a message: 1 sat", boost(false, false, null, 1000))
        assertEquals("Someone boosted your message: 1 sat", boost(false, true, null, 1000))
        assertEquals("Paul boosted your message", boost(false, true, msat = null))
        assertEquals("Message deleted", boost(false, true, deleted = true))
    }

    @Test
    fun `no message and wordless text give no line`() {
        assertNull(ConversationPreview.line(null, null, false, null, true, null))
        assertNull(line(0, ""))
    }

    @Test
    fun `messageText formats every pinnable message type cleanly`() {
        assertEquals("Read this", ConversationPreview.messageText(0, body("Read **this**"), false))
        assertEquals("Photo", ConversationPreview.messageText(ATTACHMENT_MESSAGE_TYPE, body(mediaType = "image/png"), false))
        assertEquals("Video", ConversationPreview.messageText(ATTACHMENT_MESSAGE_TYPE, body(mediaType = "video/mp4"), false))
        assertEquals("Voice message", ConversationPreview.messageText(ATTACHMENT_MESSAGE_TYPE, body(mediaType = "audio/wav"), false))
        assertEquals("File", ConversationPreview.messageText(ATTACHMENT_MESSAGE_TYPE, body(mediaType = "application/pdf"), false))
        assertEquals("File: handbook.pdf", ConversationPreview.messageText(ATTACHMENT_MESSAGE_TYPE, body(mediaType = "application/pdf"), false, fileName = "handbook.pdf"))
        val bodyWithFileName = JSONObject().put("mediaType", "application/pdf").put("fileName", "guide.pdf").toString()
        assertEquals("File: guide.pdf", ConversationPreview.messageText(ATTACHMENT_MESSAGE_TYPE, bodyWithFileName, false))
        assertEquals("See attached", ConversationPreview.messageText(ATTACHMENT_MESSAGE_TYPE, body("See attached", "application/pdf"), false, fileName = "guide.pdf"))
        val audioCall = """{"content":"call::{\"link\":\"https://meet.example/rooms/sphinx.call.1?startAudioOnly=true\"}"}"""
        val videoCall = """{"content":"call::{\"link\":\"https://meet.example/rooms/sphinx.call.1\"}"}"""
        assertEquals("Audio call", ConversationPreview.messageText(CALL_MESSAGE_TYPE, audioCall, false))
        assertEquals("Video call", ConversationPreview.messageText(CALL_MESSAGE_TYPE, videoCall, false))
        assertEquals("Call", ConversationPreview.messageText(CALL_MESSAGE_TYPE, null, false))
        assertEquals("Call", ConversationPreview.messageText(CALL_MESSAGE_TYPE, """{"content":"   "}""", false))
        assertEquals("Message deleted", ConversationPreview.messageText(ATTACHMENT_MESSAGE_TYPE, body("handbook"), true))
    }

    @Test
    fun `location messages show Shared location in conversation and message previews`() {
        val pin = LocationPayload.staticPin(id = "loc-preview-1", lat = 37.7749, lng = -122.4194, ts = 1L)
        val rawBody = JSONObject().put("content", pin.fallbackText).put("metadata", pin.metadataJson()).toString()
        val paul = JSONObject().put("alias", "Paul").toString()
        assertEquals("Shared location", ConversationPreview.line(0, rawBody, deleted = false, fromMe = false, isTribe = false, senderJson = null))
        assertEquals("You: Shared location", ConversationPreview.line(0, rawBody, deleted = false, fromMe = true, isTribe = false, senderJson = null))
        assertEquals("Paul: Shared location", ConversationPreview.line(0, rawBody, deleted = false, fromMe = false, isTribe = true, senderJson = paul))
        assertEquals("Message deleted", ConversationPreview.line(0, rawBody, deleted = true, fromMe = false, isTribe = false, senderJson = null))
        assertEquals("Shared location", ConversationPreview.messageText(0, rawBody, deleted = false))

        val live = LocationPayload.liveStart(id = "loc-live-1", lat = 37.7749, lng = -122.4194, ts = 1L, expiresAt = 3_600_001L)
        val liveBody = JSONObject().put("content", live.fallbackText).put("metadata", live.metadataJson()).toString()
        assertEquals("Live location", ConversationPreview.line(0, liveBody, deleted = false, fromMe = false, isTribe = false, senderJson = null))
        assertEquals("You: Live location", ConversationPreview.line(0, liveBody, deleted = false, fromMe = true, isTribe = false, senderJson = null))
        assertEquals("Paul: Live location", ConversationPreview.line(0, liveBody, deleted = false, fromMe = false, isTribe = true, senderJson = paul))
        assertEquals("Message deleted", ConversationPreview.line(0, liveBody, deleted = true, fromMe = false, isTribe = false, senderJson = null))
        assertEquals("Live location", ConversationPreview.messageText(0, liveBody, deleted = false))
    }
}
