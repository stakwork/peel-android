package com.sphinx.peel.engine

import org.json.JSONObject

// MARK: - Relay Wire DTOs (plan.md Contracts §3 & Item 1 relay.mjs)

data class SignalLinkStart(val deviceLinkUri: String) {
    companion object {
        fun fromJson(obj: JSONObject): SignalLinkStart =
            SignalLinkStart(obj.optString("deviceLinkUri"))
    }
}

data class SignalLinkStatus(
    val linked: Boolean,
    val account: String? = null,
    val aci: String? = null,
    val error: String? = null,
) {
    companion object {
        fun fromJson(obj: JSONObject): SignalLinkStatus = SignalLinkStatus(
            linked = obj.optBoolean("linked", false),
            account = obj.optString("account").takeIf { it.isNotEmpty() },
            aci = obj.optString("aci").takeIf { it.isNotEmpty() },
            error = obj.optString("error").takeIf { it.isNotEmpty() },
        )
    }
}

data class SignalChatSummary(
    val id: String,
    val kind: String,
    val name: String,
    val number: String? = null,
    val aci: String? = null,
    val blocked: Boolean? = null,
    val groupId: String? = null,
    val description: String? = null,
    val isMember: Boolean? = null,
    val members: List<String>? = null,
) {
    val isGroup: Boolean get() = kind == "group" || SignalChatId.isGroup(id)

    companion object {
        fun fromJson(obj: JSONObject): SignalChatSummary? {
            val id = obj.optString("id").takeIf { it.isNotEmpty() } ?: return null
            val kind = obj.optString("kind").takeIf { it.isNotEmpty() }
                ?: if (SignalChatId.isGroup(id)) "group" else "dm"
            val name = obj.optString("name").ifEmpty { SignalChatId.identifier(id) ?: id }
            val membersArr = obj.optJSONArray("members")
            val members = if (membersArr != null) {
                (0 until membersArr.length()).mapNotNull { i -> membersArr.optString(i).takeIf { it.isNotEmpty() } }
            } else {
                null
            }
            return SignalChatSummary(
                id = id,
                kind = kind,
                name = name,
                number = obj.optString("number").takeIf { it.isNotEmpty() },
                aci = obj.optString("aci").takeIf { it.isNotEmpty() },
                blocked = if (obj.has("blocked") && !obj.isNull("blocked")) obj.optBoolean("blocked") else null,
                groupId = obj.optString("groupId").takeIf { it.isNotEmpty() },
                description = obj.optString("description").takeIf { it.isNotEmpty() },
                isMember = if (obj.has("isMember") && !obj.isNull("isMember")) obj.optBoolean("isMember") else null,
                members = members,
            )
        }
    }
}

data class SignalEvent(
    val seq: Long,
    val receivedAt: Long? = null,
    val kind: String,
    val account: String? = null,
    val chatId: String,
    val sender: String? = null,
    val fromMe: Boolean = false,
    val timestamp: Long,
    val text: String? = null,
    val quote: SignalQuote? = null,
    val attachments: List<SignalAttachmentRef>? = null,
    val sticker: SignalSticker? = null,
    val expiresInSeconds: Int? = null,
    val emoji: String? = null,
    val targetAuthor: String? = null,
    val targetTimestamp: Long? = null,
    val isRemove: Boolean? = null,
    val receiptType: String? = null,
    val timestamps: List<Long>? = null,
    val action: String? = null,
) {
    companion object {
        fun fromJson(obj: JSONObject): SignalEvent? {
            val kind = obj.optString("kind").takeIf { it.isNotEmpty() } ?: return null
            val chatId = obj.optString("chatId").takeIf { it.isNotEmpty() } ?: return null
            val attachmentsArr = obj.optJSONArray("attachments")
            val attachments = if (attachmentsArr != null) {
                (0 until attachmentsArr.length()).mapNotNull { i ->
                    attachmentsArr.optJSONObject(i)?.let(SignalAttachmentRef::fromJson)
                }
            } else {
                null
            }
            val timestampsArr = obj.optJSONArray("timestamps")
            val timestamps = if (timestampsArr != null) {
                (0 until timestampsArr.length()).map { i -> timestampsArr.optLong(i) }
            } else {
                null
            }
            return SignalEvent(
                seq = obj.optLong("seq", 0L),
                receivedAt = if (obj.has("receivedAt") && !obj.isNull("receivedAt")) obj.optLong("receivedAt") else null,
                kind = kind,
                account = obj.optString("account").takeIf { it.isNotEmpty() },
                chatId = chatId,
                sender = obj.optString("sender").takeIf { it.isNotEmpty() },
                fromMe = obj.optBoolean("fromMe", false),
                timestamp = obj.optLong("timestamp", 0L),
                text = if (obj.has("text") && !obj.isNull("text")) obj.optString("text") else null,
                quote = obj.optJSONObject("quote")?.let(SignalQuote::fromJson),
                attachments = attachments,
                sticker = obj.optJSONObject("sticker")?.let(SignalSticker::fromJson),
                expiresInSeconds = if (obj.has("expiresInSeconds") && !obj.isNull("expiresInSeconds")) obj.optInt("expiresInSeconds") else null,
                emoji = obj.optString("emoji").takeIf { it.isNotEmpty() },
                targetAuthor = obj.optString("targetAuthor").takeIf { it.isNotEmpty() },
                targetTimestamp = if (obj.has("targetTimestamp") && !obj.isNull("targetTimestamp")) obj.optLong("targetTimestamp") else null,
                isRemove = if (obj.has("isRemove") && !obj.isNull("isRemove")) obj.optBoolean("isRemove") else null,
                receiptType = obj.optString("receiptType").takeIf { it.isNotEmpty() },
                timestamps = timestamps,
                action = obj.optString("action").takeIf { it.isNotEmpty() },
            )
        }
    }
}

data class SignalEventsPage(
    val events: List<SignalEvent>,
    val nextSeq: Long,
    val hasMore: Boolean,
) {
    companion object {
        fun fromJson(obj: JSONObject): SignalEventsPage {
            val arr = obj.optJSONArray("events")
            val list = if (arr != null) {
                (0 until arr.length()).mapNotNull { i -> arr.optJSONObject(i)?.let(SignalEvent::fromJson) }
            } else {
                emptyList()
            }
            return SignalEventsPage(
                events = list,
                nextSeq = obj.optLong("nextSeq", 0L),
                hasMore = obj.optBoolean("hasMore", false),
            )
        }
    }
}

data class SignalActionResult(
    val timestamp: Long,
    val seq: Long,
    val event: SignalEvent,
) {
    companion object {
        fun fromJson(obj: JSONObject): SignalActionResult {
            val eventObj = obj.optJSONObject("event")
                ?: throw IllegalArgumentException("missing event in Signal action result")
            val event = SignalEvent.fromJson(eventObj)
                ?: throw IllegalArgumentException("unreadable event in Signal action result")
            return SignalActionResult(
                timestamp = obj.optLong("timestamp", event.timestamp),
                seq = obj.optLong("seq", event.seq),
                event = event,
            )
        }
    }
}

data class SignalUploadedAttachment(
    val id: String,
    val mimeType: String,
    val filename: String?,
    val size: Long,
    val sha256: String,
) {
    companion object {
        fun fromJson(obj: JSONObject): SignalUploadedAttachment = SignalUploadedAttachment(
            id = obj.optString("id"),
            mimeType = obj.optString("mimeType").ifEmpty { "application/octet-stream" },
            filename = obj.optString("filename").takeIf { it.isNotEmpty() },
            size = obj.optLong("size", 0L),
            sha256 = obj.optString("sha256"),
        )
    }
}

/// A frame pushed by `WSS /signal/stream`.
sealed class SignalStreamFrame {
    data class Event(val event: SignalEvent) : SignalStreamFrame()
    data class Ready(val lastSeq: Long, val linked: Boolean) : SignalStreamFrame()
    data class LinkStatus(val status: SignalLinkStatus) : SignalStreamFrame()

    companion object {
        fun decode(text: String): SignalStreamFrame? {
            val obj = JSONObject(text)
            return when (obj.optString("type")) {
                "event" -> obj.optJSONObject("event")?.let(SignalEvent::fromJson)?.let(::Event)
                "ready" -> Ready(
                    lastSeq = obj.optLong("lastSeq", 0L),
                    linked = obj.optBoolean("linked", false),
                )
                "link_status" -> obj.optJSONObject("status")?.let(SignalLinkStatus::fromJson)?.let(::LinkStatus)
                else -> null
            }
        }
    }
}
