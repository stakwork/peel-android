package com.sphinx.peel.engine

import org.json.JSONObject

/// A chat's last message as one line for a dashboard row — PeelCore's
/// `ConversationPreview.swift` (`Conversation.previewLine`): its text
/// without markup, or for one with no words what it is ("Photo", "Video",
/// "Voice message", "File", "GIF", "Payment", "Payment request", "Call",
/// "Message deleted"); "You: " first for your own, and in a tribe the
/// sender's nickname ("Paul: ") for anyone else's. Null for a chat with no
/// message. The row truncates it to one line. A boost reads as a sentence
/// of its own ("Paul boosted your message: 5 sats", "You boosted a message:
/// 5 sats"), with no "You: "/nickname prefix in front of it.
///
/// Not ported: `Giphy`'s host allowlist (only the caption is read), since
/// nothing is fetched here.
object ConversationPreview {
    /// `body` is the stored message body (JSON with `content`, and for an
    /// attachment `mediaType`); `senderJson` the stored `sender` JSON.
    fun line(
        type: Int?,
        body: String?,
        deleted: Boolean,
        fromMe: Boolean?,
        isTribe: Boolean,
        senderJson: String?,
        msat: Long? = null,
        boostOnMine: Boolean = false,
    ): String? {
        if (type == null) return null
        if (type == BOOST_MESSAGE_TYPE && deleted) return "Message deleted"
        if (type == BOOST_MESSAGE_TYPE) return boostLine(fromMe == true, boostOnMine, msat, senderJson)
        val json = body?.let { runCatching { JSONObject(it) }.getOrNull() }
        val rawContent = json?.optString("content")?.takeIf { it.isNotEmpty() }
        val content = if (rawContent != null && fromMe != true && !isTribe) AgentErrorDisplay.sanitize(rawContent) else rawContent
        val mediaType = json?.optString("mediaType")?.takeIf { it.isNotEmpty() }
        val text = if (!deleted && type == TEXT_MESSAGE_TYPE && LocationPayload.read(body) != null) {
            LocationPayload.PREVIEW_TEXT
        } else {
            text(type, content, mediaType, deleted)
        }
        if (text.isEmpty()) return null
        if (fromMe == true) return "You: $text"
        // In a tribe, who said it; a contact's row is theirs alone.
        if (isTribe) {
            val name = senderJson?.let { runCatching { JSONObject(it).optString("alias") }.getOrNull() }?.trim()
            if (!name.isNullOrEmpty()) return "$name: $text"
        }
        return text
    }

    /// A single message's own preview text (no sender prefix) — for a pinned
    /// message bar. Handles text (markdown stripped, single line), GIFs, calls,
    /// and attachments (caption if present, else `"File: <name>"` for files/PDFs
    /// with a known filename, else "Photo"/"Video"/"Voice message"/"File").
    fun messageText(type: Int, body: String?, deleted: Boolean, fileName: String? = null): String {
        if (deleted) return "Message deleted"
        if (type == TEXT_MESSAGE_TYPE && LocationPayload.read(body) != null) return LocationPayload.PREVIEW_TEXT
        val json = body?.let { runCatching { JSONObject(it) }.getOrNull() }
        fun field(key: String): String? =
            if (json == null || json.isNull(key)) null else json.optString(key).takeIf { it.isNotEmpty() }
        val content = field("content")
        val mediaType = field("mediaType")
        val resolvedName = fileName?.trim()?.takeIf { it.isNotEmpty() }
            ?: field("fileName")?.trim()?.takeIf { it.isNotEmpty() }
            ?: field("filename")?.trim()?.takeIf { it.isNotEmpty() }
        if (type == 0) giphyCaption(content)?.let { return if (it.isEmpty()) "GIF" else "GIF: $it" }
        when (type) {
            DIRECT_PAYMENT_MESSAGE_TYPE, BOOST_MESSAGE_TYPE -> return "Payment"
            INVOICE_MESSAGE_TYPE -> return "Payment request"
            CALL_MESSAGE_TYPE -> {
                if (content != null) {
                    val isAudio = content.contains("startAudioOnly=true", ignoreCase = true)
                    if (content.startsWith(CallLink.PREFIX) || content.contains(CallLink.ROOM_PREFIX)) {
                        return if (isAudio) "Audio call" else "Video call"
                    }
                    val plain = MessageMarkup.plainText(content).trim().replace(Regex("\\s*\\R\\s*"), " ")
                    if (plain.isNotEmpty()) return plain
                }
                return "Call"
            }
        }
        content?.let { MessageMarkup.plainText(it).trim() }?.takeIf { it.isNotEmpty() }?.let { return it.replace(Regex("\\s*\\R\\s*"), " ") }
        if (type != ATTACHMENT_MESSAGE_TYPE) return ""
        return when (attachmentKind(mediaType)) {
            AttachmentKind.IMAGE -> "Photo"
            AttachmentKind.VIDEO -> "Video"
            AttachmentKind.AUDIO -> "Voice message"
            AttachmentKind.PDF, AttachmentKind.FILE -> if (resolvedName != null) "File: $resolvedName" else "File"
        }
    }

    /// Any boost reaches a row: "You boosted a message", "<alias> boosted
    /// your message" or "<alias> boosted a message" (alias "Someone").
    private fun boostLine(fromMe: Boolean, onMine: Boolean, msat: Long?, senderJson: String?): String {
        val amount = if (msat != null && msat > 0) ": ${Sats.format(msat)}" else ""
        if (fromMe) return "You boosted a message$amount"
        val name = senderJson?.let { runCatching { JSONObject(it).optString("alias") }.getOrNull() }?.trim()
        return "${name?.takeIf { it.isNotEmpty() } ?: "Someone"} boosted ${if (onMine) "your" else "a"} message$amount"
    }

    private fun text(type: Int, content: String?, mediaType: String?, deleted: Boolean): String {
        if (deleted) return "Message deleted"
        if (type == 0) giphyCaption(content)?.let { return if (it.isEmpty()) "GIF" else "GIF: $it" }
        when (type) {
            DIRECT_PAYMENT_MESSAGE_TYPE, BOOST_MESSAGE_TYPE -> return "Payment"
            INVOICE_MESSAGE_TYPE -> return "Payment request"
            CALL_MESSAGE_TYPE -> return "Call"
        }
        // A one-line preview: the start of a huge message is enough (iOS `plainText(_:maxCharacters:)`).
        content?.let { MessageMarkup.plainText(it.take(2_000)).trim() }?.takeIf { it.isNotEmpty() }?.let { return it.replace(Regex("\\s*\\R\\s*"), " ") }
        if (type != ATTACHMENT_MESSAGE_TYPE) return ""
        return when (attachmentKind(mediaType)) {
            AttachmentKind.IMAGE -> "Photo"
            AttachmentKind.VIDEO -> "Video"
            AttachmentKind.AUDIO -> "Voice message"
            AttachmentKind.PDF, AttachmentKind.FILE -> "File"
        }
    }

    /// The caption of a `giphy::` message (base64 of JSON with `text`),
    /// "" when it has none, null when `content` is not one.
    private fun giphyCaption(content: String?): String? {
        if (content == null || !content.startsWith("giphy::")) return null
        val decoded = runCatching { String(java.util.Base64.getDecoder().decode(content.removePrefix("giphy::")), Charsets.UTF_8) }.getOrNull()
            ?: return null
        val fields = runCatching { JSONObject(decoded) }.getOrNull() ?: return null
        return MessageMarkup.plainText(fields.optString("text")).trim()
    }
}
