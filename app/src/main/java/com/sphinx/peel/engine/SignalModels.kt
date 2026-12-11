package com.sphinx.peel.engine

import java.net.URI
import java.security.MessageDigest
import org.json.JSONArray
import org.json.JSONObject

/// Which messaging transport owns a contact, message, or chatState row
/// (plan.md Contracts §1). Existing Sphinx rows default to [SPHINX].
enum class MessageTransport(val raw: String) {
    SPHINX("sphinx"),
    SIGNAL("signal"),
    NOSTR("nostr"),
    ;

    companion object {
        fun fromRaw(raw: String?): MessageTransport = when (raw?.lowercase()) {
            SIGNAL.raw -> SIGNAL
            NOSTR.raw -> NOSTR
            else -> SPHINX
        }
    }
}

/// Default send transport for a merged contact (`contact_link.defaultTransport`,
/// plan.md Contracts §2).
enum class DefaultTransport(val raw: String) {
    SPHINX("sphinx"),
    SIGNAL("signal"),
    NOSTR("nostr"),
    LAST_USED("last_used"),
    ;

    /// The concrete [MessageTransport] when this default targets a specific app,
    /// or null for [LAST_USED].
    val concreteTransport: MessageTransport?
        get() = when (this) {
            SPHINX -> MessageTransport.SPHINX
            SIGNAL -> MessageTransport.SIGNAL
            NOSTR -> MessageTransport.NOSTR
            LAST_USED -> null
        }

    companion object {
        fun fromRaw(raw: String?): DefaultTransport = when (raw?.lowercase()) {
            SPHINX.raw -> SPHINX
            SIGNAL.raw -> SIGNAL
            NOSTR.raw -> NOSTR
            LAST_USED.raw -> LAST_USED
            else -> LAST_USED
        }
    }
}

/// Canonical Signal chat ID namespacing shared across `peel` and `peel-android`
/// (plan.md Contracts §1):
/// - 1:1 chats: `signal:dm:<aci-uuid>` (E.164 fallback only before ACI resolution)
/// - Group chats: `signal:group:<base64-group-id>`
object SignalChatId {
    const val DM_PREFIX = "signal:dm:"
    const val GROUP_PREFIX = "signal:group:"

    fun dm(recipient: String): String {
        val trimmed = recipient.trim()
        return if (trimmed.startsWith(DM_PREFIX)) trimmed else "$DM_PREFIX$trimmed"
    }

    fun group(groupId: String): String {
        val trimmed = groupId.trim()
        return if (trimmed.startsWith(GROUP_PREFIX)) trimmed else "$GROUP_PREFIX$trimmed"
    }

    fun isDm(chat: String): Boolean = chat.startsWith(DM_PREFIX) && chat.length > DM_PREFIX.length

    fun isGroup(chat: String): Boolean = chat.startsWith(GROUP_PREFIX) && chat.length > GROUP_PREFIX.length

    fun isSignal(chat: String): Boolean = isDm(chat) || isGroup(chat)

    fun identifier(chat: String): String? = when {
        isDm(chat) -> chat.removePrefix(DM_PREFIX)
        isGroup(chat) -> chat.removePrefix(GROUP_PREFIX)
        else -> null
    }
}

/// Canonical Nostr chat ID namespacing shared across `peel`, `peel-android`,
/// and `home/nostr/` (plan.md Contracts §1):
/// - 1:1 DMs:                 `nostr:dm:<64-char-lowercase-hex-pubkey>`
/// - NIP-17 private groups:   `nostr:group:<sha256-of-sorted-participant-pubkeys>`
/// - NIP-29 relay groups:     `nostr:nip29:<relay-host>/<group-id>`
object NostrChatId {
    const val DM_PREFIX = "nostr:dm:"
    const val GROUP_PREFIX = "nostr:group:"
    const val NIP29_PREFIX = "nostr:nip29:"

    fun isValidHex64(value: String): Boolean {
        if (value.length != 64) return false
        return value.all { ch -> ch in '0'..'9' || ch in 'a'..'f' }
    }

    fun normalizeHexPubkey(value: String): String? {
        val trimmed = value.trim().lowercase()
        return if (isValidHex64(trimmed)) trimmed else null
    }

    fun dm(pubkey: String): String {
        val trimmed = pubkey.trim().lowercase()
        return if (trimmed.startsWith(DM_PREFIX)) trimmed else "$DM_PREFIX$trimmed"
    }

    /// Computes the deterministic NIP-17 private group chat ID by SHA-256 hashing
    /// sorted unique lowercase hex participant pubkeys joined by `,`
    /// (matching `home/nostr/normalize.mjs:chatIdForPrivateGroup` and `PeelCore`).
    fun privateGroup(participants: Collection<String>): String? {
        val unique = participants.mapNotNull(::normalizeHexPubkey).distinct().sorted()
        if (unique.size < 2) return null
        val digest = MessageDigest.getInstance("SHA-256")
            .digest(unique.joinToString(",").toByteArray(Charsets.UTF_8))
        val hex = digest.joinToString("") { "%02x".format(it) }
        return "$GROUP_PREFIX$hex"
    }

    fun group(hash: String): String {
        val trimmed = hash.trim().lowercase()
        return if (trimmed.startsWith(GROUP_PREFIX)) trimmed else "$GROUP_PREFIX$trimmed"
    }

    fun nip29(relayHost: String, groupId: String): String {
        val host = normalizeRelayHost(relayHost) ?: relayHost.trim().lowercase()
        val gid = groupId.trim()
        return "$NIP29_PREFIX$host/$gid"
    }

    fun normalizeRelayHost(relayUrlOrHost: String): String? {
        val trimmed = relayUrlOrHost.trim()
        if (trimmed.isEmpty()) return null
        val withScheme = if (trimmed.contains("://")) trimmed else "wss://$trimmed"
        val uri = runCatching { URI(withScheme) }.getOrNull() ?: return null
        val host = uri.host?.lowercase()?.takeIf { it.isNotEmpty() } ?: return null
        return if (uri.port > 0) "$host:${uri.port}" else host
    }

    fun isDm(chat: String): Boolean =
        chat.startsWith(DM_PREFIX) && isValidHex64(chat.removePrefix(DM_PREFIX))

    fun isPrivateGroup(chat: String): Boolean =
        chat.startsWith(GROUP_PREFIX) && isValidHex64(chat.removePrefix(GROUP_PREFIX))

    fun isNip29(chat: String): Boolean = nip29Parts(chat) != null

    fun isGroup(chat: String): Boolean = isPrivateGroup(chat) || isNip29(chat)

    fun isNostr(chat: String): Boolean = isDm(chat) || isPrivateGroup(chat) || isNip29(chat)

    fun pubkey(chat: String): String? =
        if (isDm(chat)) chat.removePrefix(DM_PREFIX) else null

    fun privateGroupHash(chat: String): String? =
        if (isPrivateGroup(chat)) chat.removePrefix(GROUP_PREFIX) else null

    fun nip29Parts(chat: String): Pair<String, String>? {
        if (!chat.startsWith(NIP29_PREFIX)) return null
        val rest = chat.removePrefix(NIP29_PREFIX)
        val slash = rest.indexOf('/')
        if (slash <= 0 || slash >= rest.lastIndex) return null
        val host = rest.substring(0, slash)
        val groupId = rest.substring(slash + 1)
        if (host.isEmpty() || groupId.isEmpty() || groupId.contains('/')) return null
        return host.lowercase() to groupId
    }

    fun identifier(chat: String): String? = when {
        isDm(chat) -> pubkey(chat)
        isPrivateGroup(chat) -> privateGroupHash(chat)
        isNip29(chat) -> nip29Parts(chat)?.second
        else -> null
    }
}

/// A NIP-30 custom emoji tag (`["emoji", shortcode, url]`), stored in `message.stickerJson`
/// on Nostr messages (matching `PeelCore`'s `NostrCustomEmoji`).
data class NostrCustomEmoji(
    val shortcode: String,
    val url: String,
) {
    fun toJson(): JSONObject = JSONObject().apply {
        put("shortcode", shortcode)
        put("url", url)
    }

    companion object {
        fun fromJson(obj: JSONObject): NostrCustomEmoji? {
            val shortcode = obj.optString("shortcode").trim().takeIf { it.isNotEmpty() } ?: return null
            val url = obj.optString("url").trim().takeIf { it.isNotEmpty() } ?: return null
            return NostrCustomEmoji(shortcode, url)
        }

        fun encodeList(list: List<NostrCustomEmoji>): String? {
            if (list.isEmpty()) return null
            val arr = JSONArray()
            for (e in list) arr.put(e.toJson())
            return arr.toString()
        }

        fun decodeList(raw: String?): List<NostrCustomEmoji> {
            if (raw.isNullOrBlank()) return emptyList()
            return try {
                val arr = JSONArray(raw)
                (0 until arr.length()).mapNotNull { i -> arr.optJSONObject(i)?.let(::fromJson) }
            } catch (_: Exception) {
                emptyList()
            }
        }
    }
}

/// A single emoji reaction on a Signal message (`message.reactionsJson`).
data class SignalReaction(
    val emoji: String,
    val sender: String,
    val timestamp: Long,
) {
    fun toJson(): JSONObject = JSONObject().apply {
        put("emoji", emoji)
        put("sender", sender)
        put("timestamp", timestamp)
    }

    companion object {
        fun fromJson(obj: JSONObject): SignalReaction? {
            val emoji = obj.optString("emoji").takeIf { it.isNotEmpty() } ?: return null
            val sender = obj.optString("sender").takeIf { it.isNotEmpty() } ?: return null
            val timestamp = obj.optLong("timestamp", 0L)
            return SignalReaction(emoji, sender, timestamp)
        }

        fun encodeList(list: List<SignalReaction>): String? {
            if (list.isEmpty()) return null
            val arr = JSONArray()
            for (r in list) arr.put(r.toJson())
            return arr.toString()
        }

        fun decodeList(raw: String?): List<SignalReaction> {
            if (raw.isNullOrBlank()) return emptyList()
            return try {
                val arr = JSONArray(raw)
                (0 until arr.length()).mapNotNull { i -> arr.optJSONObject(i)?.let(::fromJson) }
            } catch (_: Exception) {
                emptyList()
            }
        }
    }
}

/// Metadata for a Signal sticker message (`message.stickerJson`).
data class SignalSticker(
    val packId: String,
    val stickerId: Int,
) {
    fun toJson(): JSONObject = JSONObject().apply {
        put("packId", packId)
        put("stickerId", stickerId)
    }

    fun encode(): String = toJson().toString()

    companion object {
        fun fromJson(obj: JSONObject): SignalSticker? {
            val packId = obj.optString("packId").takeIf { it.isNotEmpty() } ?: return null
            if (!obj.has("stickerId")) return null
            val stickerId = obj.optInt("stickerId", -1)
            if (stickerId < 0) return null
            return SignalSticker(packId, stickerId)
        }

        fun decode(raw: String?): SignalSticker? {
            if (raw.isNullOrBlank()) return null
            return try {
                fromJson(JSONObject(raw))
            } catch (_: Exception) {
                null
            }
        }
    }
}

/// Metadata for a Signal or Nostr attachment stored on the relay (`message.signalAttachmentsJson`).
data class SignalAttachmentRef(
    val id: String? = null,
    val url: String? = null,
    val mimeType: String = "application/octet-stream",
    val filename: String? = null,
    val size: Long? = null,
    val width: Int? = null,
    val height: Int? = null,
    val voiceNote: Boolean = false,
    val caption: String? = null,
    val sha256: String? = null,
    val localPath: String? = null,
) {
    val isImage: Boolean get() = mimeType.startsWith("image/", ignoreCase = true)
    val isVideo: Boolean get() = mimeType.startsWith("video/", ignoreCase = true)
    val isAudio: Boolean get() = voiceNote || mimeType.startsWith("audio/", ignoreCase = true)

    fun toJson(): JSONObject = JSONObject().apply {
        if (id != null) put("id", id)
        if (url != null) put("url", url)
        put("mimeType", mimeType)
        if (filename != null) put("filename", filename)
        if (size != null) put("size", size)
        if (width != null) put("width", width)
        if (height != null) put("height", height)
        if (voiceNote) put("voiceNote", true)
        if (caption != null) put("caption", caption)
        if (sha256 != null) put("sha256", sha256)
        if (localPath != null) put("localPath", localPath)
    }

    companion object {
        fun fromJson(obj: JSONObject): SignalAttachmentRef = SignalAttachmentRef(
            id = obj.optString("id").takeIf { it.isNotEmpty() },
            url = obj.optString("url").takeIf { it.isNotEmpty() },
            mimeType = obj.optString("mimeType").takeIf { it.isNotEmpty() } ?: "application/octet-stream",
            filename = obj.optString("filename").takeIf { it.isNotEmpty() },
            size = if (obj.has("size") && !obj.isNull("size")) obj.optLong("size") else null,
            width = if (obj.has("width") && !obj.isNull("width")) obj.optInt("width") else null,
            height = if (obj.has("height") && !obj.isNull("height")) obj.optInt("height") else null,
            voiceNote = obj.optBoolean("voiceNote", false),
            caption = obj.optString("caption").takeIf { it.isNotEmpty() },
            sha256 = obj.optString("sha256").takeIf { it.isNotEmpty() },
            localPath = obj.optString("localPath").takeIf { it.isNotEmpty() },
        )

        fun encodeList(list: List<SignalAttachmentRef>): String? {
            if (list.isEmpty()) return null
            val arr = JSONArray()
            for (a in list) arr.put(a.toJson())
            return arr.toString()
        }

        fun decodeList(raw: String?): List<SignalAttachmentRef> {
            if (raw.isNullOrBlank()) return emptyList()
            return try {
                val arr = JSONArray(raw)
                (0 until arr.length()).mapNotNull { i -> arr.optJSONObject(i)?.let(::fromJson) }
            } catch (_: Exception) {
                emptyList()
            }
        }
    }
}

/// A quoted message reference on Signal.
data class SignalQuote(
    val id: Long? = null,
    val author: String? = null,
    val text: String? = null,
) {
    fun toJson(): JSONObject = JSONObject().apply {
        if (id != null) put("id", id)
        if (author != null) put("author", author)
        if (text != null) put("text", text)
    }

    companion object {
        fun fromJson(obj: JSONObject): SignalQuote = SignalQuote(
            id = if (obj.has("id") && !obj.isNull("id")) obj.optLong("id") else null,
            author = obj.optString("author").takeIf { it.isNotEmpty() },
            text = obj.optString("text").takeIf { it.isNotEmpty() },
        )
    }
}

/// A merged multi-transport contact (`contact_link` table, v24, plan.md Contracts §2).
///
/// Holds any 2 or 3 linked endpoints across Sphinx, Signal, and Nostr.
/// `unifiedId` equals `sphinxPubkey` when Sphinx is linked so existing Sphinx
/// deep links keep working, otherwise the primary linked chat ID (`signalChatId`,
/// else `nostrChatId`). Synced across Mac, iPhone, and Android under `Preference`
/// key `peel.contact_links` (with backward-compatible reads from `peel.signal_links`).
data class ContactLink(
    val unifiedId: String,
    val sphinxPubkey: String? = null,
    val signalChatId: String? = null,
    val nostrChatId: String? = null,
    val defaultTransport: DefaultTransport = DefaultTransport.LAST_USED,
    val updatedAt: Long = System.currentTimeMillis(),
) {
    /// Backward-compatible convenience constructor for a 2-way Sphinx + Signal link.
    constructor(
        sphinxPubkey: String,
        signalChatId: String,
        defaultTransport: DefaultTransport = DefaultTransport.LAST_USED,
        updatedAt: Long = System.currentTimeMillis(),
    ) : this(
        unifiedId = sphinxPubkey,
        sphinxPubkey = sphinxPubkey,
        signalChatId = signalChatId,
        nostrChatId = null,
        defaultTransport = defaultTransport,
        updatedAt = updatedAt,
    )

    /// Concrete transports linked on this contact, in canonical priority order.
    val linkedTransports: List<MessageTransport>
        get() = buildList {
            if (sphinxPubkey != null) add(MessageTransport.SPHINX)
            if (signalChatId != null) add(MessageTransport.SIGNAL)
            if (nostrChatId != null) add(MessageTransport.NOSTR)
        }

    /// All concrete chat IDs linked on this contact, in canonical priority order.
    val chatIds: List<String>
        get() = listOfNotNull(sphinxPubkey, signalChatId, nostrChatId)

    val endpointCount: Int
        get() = chatIds.size

    fun supports(transport: MessageTransport): Boolean = chatId(transport) != null

    fun chatId(transport: MessageTransport): String? = when (transport) {
        MessageTransport.SPHINX -> sphinxPubkey
        MessageTransport.SIGNAL -> signalChatId
        MessageTransport.NOSTR -> nostrChatId
    }

    fun contains(chat: String): Boolean =
        unifiedId == chat || sphinxPubkey == chat || signalChatId == chat || nostrChatId == chat

    companion object {
        /// Computes canonical `unifiedId` for a set of linked endpoints:
        /// `sphinxPubkey` if present, else `signalChatId`, else `nostrChatId`.
        fun canonicalUnifiedId(
            sphinxPubkey: String? = null,
            signalChatId: String? = null,
            nostrChatId: String? = null,
        ): String? = sphinxPubkey ?: signalChatId ?: nostrChatId
    }
}

/// Wire format synced under `PreferencesFile.CONTACT_LINKS_KEY` (`peel.contact_links`,
/// identifier = `unifiedId`), matching `PeelCore`'s `SyncedContactLink` byte-for-byte.
sealed class SyncedContactLink {
    data class Linked(
        val sphinxPubkey: String? = null,
        val signalChatId: String? = null,
        val nostrChatId: String? = null,
        val defaultTransport: DefaultTransport = DefaultTransport.LAST_USED,
    ) : SyncedContactLink() {
        val endpointCount: Int
            get() = (if (sphinxPubkey != null) 1 else 0) +
                (if (signalChatId != null) 1 else 0) +
                (if (nostrChatId != null) 1 else 0)

        val canonicalUnifiedId: String?
            get() = sphinxPubkey ?: signalChatId ?: nostrChatId
    }

    data object Unlinked : SyncedContactLink()

    fun encode(): String = when (this) {
        is Unlinked -> JSONObject().put("unlinked", true).toString()
        is Linked -> {
            if (sphinxPubkey != null) {
                require(sphinxPubkey.isNotBlank() && !SignalChatId.isSignal(sphinxPubkey) && !NostrChatId.isNostr(sphinxPubkey)) {
                    "invalid sphinxPubkey in synced contact link"
                }
            }
            if (signalChatId != null) {
                require(SignalChatId.isDm(signalChatId)) { "invalid signalChatId in synced contact link" }
            }
            if (nostrChatId != null) {
                require(NostrChatId.isDm(nostrChatId)) { "invalid nostrChatId in synced contact link" }
            }
            require(endpointCount >= 2) { "synced contact link requires at least 2 endpoints" }
            JSONObject().apply {
                put("defaultTransport", defaultTransport.raw)
                if (nostrChatId != null) put("nostrChatId", nostrChatId)
                if (signalChatId != null) put("signalChatId", signalChatId)
                if (sphinxPubkey != null) put("sphinxPubkey", sphinxPubkey)
            }.toString()
        }
    }

    companion object {
        fun decode(raw: String): SyncedContactLink? {
            val obj = try { JSONObject(raw) } catch (_: Exception) { return null }
            if (obj.optBoolean("unlinked", false)) return Unlinked
            val sphinx = obj.optString("sphinxPubkey").trim().takeIf { it.isNotEmpty() }
            if (sphinx != null && (SignalChatId.isSignal(sphinx) || NostrChatId.isNostr(sphinx))) return null
            val signal = obj.optString("signalChatId").trim().takeIf { it.isNotEmpty() }
            if (signal != null && !SignalChatId.isDm(signal)) return null
            val nostr = obj.optString("nostrChatId").trim().takeIf { it.isNotEmpty() }
            if (nostr != null && !NostrChatId.isDm(nostr)) return null
            val mode = DefaultTransport.fromRaw(obj.optString("defaultTransport").takeIf { it.isNotEmpty() })
            val linked = Linked(sphinx, signal, nostr, mode)
            return if (linked.endpointCount >= 2) linked else null
        }

        fun fromLegacy(legacy: SyncedSignalLink): SyncedContactLink = when (legacy) {
            is SyncedSignalLink.Unlinked -> Unlinked
            is SyncedSignalLink.Linked -> Linked(
                sphinxPubkey = legacy.sphinxPubkey,
                signalChatId = legacy.signalChatId,
                nostrChatId = null,
                defaultTransport = legacy.defaultTransport,
            )
        }
    }
}

/// Wire format synced under `PreferencesFile.SIGNAL_LINKS_KEY` (`peel.signal_links`,
/// identifier = `unifiedId`), matching `PeelCore`'s `SyncedSignalLink` byte-for-byte.
sealed class SyncedSignalLink {
    data class Linked(
        val sphinxPubkey: String,
        val signalChatId: String,
        val defaultTransport: DefaultTransport = DefaultTransport.LAST_USED,
    ) : SyncedSignalLink()

    data object Unlinked : SyncedSignalLink()

    fun encode(): String = when (this) {
        is Unlinked -> JSONObject().put("unlinked", true).toString()
        is Linked -> {
            require(sphinxPubkey.isNotBlank() && SignalChatId.isDm(signalChatId)) {
                "invalid synced signal link"
            }
            JSONObject()
                .put("defaultTransport", defaultTransport.raw)
                .put("signalChatId", signalChatId)
                .put("sphinxPubkey", sphinxPubkey)
                .toString()
        }
    }

    companion object {
        fun decode(raw: String): SyncedSignalLink? {
            val obj = try { JSONObject(raw) } catch (_: Exception) { return null }
            if (obj.optBoolean("unlinked", false)) return Unlinked
            val sphinxPubkey = obj.optString("sphinxPubkey").trim()
            val signalChatId = obj.optString("signalChatId").trim()
            if (sphinxPubkey.isEmpty() || !SignalChatId.isDm(signalChatId)) return null
            val mode = DefaultTransport.fromRaw(obj.optString("defaultTransport").takeIf { it.isNotEmpty() })
            return Linked(sphinxPubkey, signalChatId, mode)
        }
    }
}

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
