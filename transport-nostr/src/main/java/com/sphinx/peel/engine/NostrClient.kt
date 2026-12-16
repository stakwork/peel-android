package com.sphinx.peel.engine

import java.io.IOException
import java.net.URI
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.withContext
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import okio.ByteString
import org.json.JSONArray
import org.json.JSONObject

/// Failure returned by Peel Home's `/nostr/*` relay.
class NostrRelayException(
    message: String,
    val statusCode: Int? = null,
) : IOException(message)

/// Connection details for Peel Home's `/nostr/*` relay (reusing `BoxLink` person-token auth).
/// Never exposes its Bearer token in `toString()`.
class NostrRelayEndpoint private constructor(
    val baseUrl: String,
    val token: String,
) {
    val isLoopback: Boolean
        get() {
            val host = runCatching { URI(baseUrl).host?.lowercase() }.getOrNull() ?: return false
            return host == "127.0.0.1" || host == "localhost" || host == "::1" || host == "[::1]"
        }

    override fun toString(): String = "NostrRelayEndpoint(baseUrl=$baseUrl)"

    override fun equals(other: Any?): Boolean =
        other is NostrRelayEndpoint && baseUrl == other.baseUrl && token == other.token

    override fun hashCode(): Int = 31 * baseUrl.hashCode() + token.hashCode()

    companion object {
        /// Returns null unless `baseUrl` is `https://` or an exact loopback `http://` address
        /// and `token` is non-empty.
        fun of(baseUrl: String, token: String): NostrRelayEndpoint? {
            val trimmedUrl = baseUrl.trim().trimEnd('/')
            val trimmedToken = token.trim()
            if (trimmedToken.isEmpty() || !isAllowedUrl(trimmedUrl)) return null
            return NostrRelayEndpoint(trimmedUrl, trimmedToken)
        }

        fun isAllowedUrl(url: String): Boolean {
            val uri = runCatching { URI(url) }.getOrNull() ?: return false
            val scheme = uri.scheme?.lowercase() ?: return false
            val host = uri.host?.lowercase()?.takeIf { it.isNotEmpty() } ?: return false
            if (scheme == "https") return true
            if (scheme == "http" && (host == "127.0.0.1" || host == "localhost" || host == "::1" || host == "[::1]")) {
                return true
            }
            return false
        }
    }
}

// MARK: - Relay Wire DTOs (plan.md Contracts §3 & home/nostr/relay.mjs)

data class NostrAuthStatus(
    val connected: Boolean = false,
    val pubkey: String? = null,
    val npub: String? = null,
    val mode: String? = null,
    val relays: List<String> = emptyList(),
    val blossomServers: List<String> = emptyList(),
    val error: String? = null,
) {
    companion object {
        fun fromJson(obj: JSONObject): NostrAuthStatus = NostrAuthStatus(
            connected = obj.optBoolean("connected", false),
            pubkey = obj.optString("pubkey").takeIf { it.isNotEmpty() },
            npub = obj.optString("npub").takeIf { it.isNotEmpty() },
            mode = obj.optString("mode").takeIf { it.isNotEmpty() },
            relays = jsonStringList(obj.optJSONArray("relays")),
            blossomServers = jsonStringList(obj.optJSONArray("blossomServers")),
            error = obj.optString("error").takeIf { it.isNotEmpty() },
        )
    }
}

data class NostrKeyAuthResult(
    val connected: Boolean,
    val pubkey: String,
    val npub: String,
    val mode: String = "local",
) {
    companion object {
        fun fromJson(obj: JSONObject): NostrKeyAuthResult = NostrKeyAuthResult(
            connected = obj.optBoolean("connected", false),
            pubkey = obj.optString("pubkey"),
            npub = obj.optString("npub"),
            mode = obj.optString("mode").ifEmpty { "local" },
        )
    }
}

data class NostrBunkerAuthResult(
    val connected: Boolean,
    val pubkey: String? = null,
    val npub: String? = null,
    val nostrConnectUri: String? = null,
    val mode: String = "nip46",
) {
    companion object {
        fun fromJson(obj: JSONObject): NostrBunkerAuthResult = NostrBunkerAuthResult(
            connected = obj.optBoolean("connected", false),
            pubkey = obj.optString("pubkey").takeIf { it.isNotEmpty() },
            npub = obj.optString("npub").takeIf { it.isNotEmpty() },
            nostrConnectUri = obj.optString("nostrConnectUri").takeIf { it.isNotEmpty() },
            mode = obj.optString("mode").ifEmpty { "nip46" },
        )
    }
}

data class NostrConfigResult(
    val relays: List<String>,
    val blossomServers: List<String>,
) {
    companion object {
        fun fromJson(obj: JSONObject): NostrConfigResult = NostrConfigResult(
            relays = jsonStringList(obj.optJSONArray("relays")),
            blossomServers = jsonStringList(obj.optJSONArray("blossomServers")),
        )
    }
}

data class NostrChatSummary(
    val chatId: String,
    val kind: String,
    val pubkey: String? = null,
    val npub: String? = null,
    val name: String? = null,
    val displayName: String? = null,
    val picture: String? = null,
    val nip05: String? = null,
    val dmRelays: List<String>? = null,
    val participants: List<String>? = null,
    val subject: String? = null,
    val updatedAt: Long? = null,
    val relay: String? = null,
    val relayHost: String? = null,
    val groupId: String? = null,
    val about: String? = null,
    val joinedAt: Long? = null,
) {
    val isGroup: Boolean get() = kind == "group" || kind == "nip29" || NostrChatId.isGroup(chatId)

    /// Best display name for upserting into `contact.alias`.
    val resolvedName: String?
        get() = listOf(name, displayName, subject, nip05, npub, groupId)
            .firstNotNullOfOrNull { it?.trim()?.takeIf { s -> s.isNotEmpty() } }

    companion object {
        fun fromJson(obj: JSONObject): NostrChatSummary? {
            val chatId = obj.optString("chatId").takeIf { it.isNotEmpty() } ?: return null
            val kind = obj.optString("kind").takeIf { it.isNotEmpty() }
                ?: when {
                    NostrChatId.isNip29(chatId) -> "nip29"
                    NostrChatId.isPrivateGroup(chatId) -> "group"
                    else -> "dm"
                }
            return NostrChatSummary(
                chatId = chatId,
                kind = kind,
                pubkey = obj.optString("pubkey").takeIf { it.isNotEmpty() },
                npub = obj.optString("npub").takeIf { it.isNotEmpty() },
                name = obj.optString("name").takeIf { it.isNotEmpty() },
                displayName = obj.optString("displayName").takeIf { it.isNotEmpty() },
                picture = obj.optString("picture").takeIf { it.isNotEmpty() },
                nip05 = obj.optString("nip05").takeIf { it.isNotEmpty() },
                dmRelays = obj.optJSONArray("dmRelays")?.let(::jsonStringList),
                participants = obj.optJSONArray("participants")?.let(::jsonStringList),
                subject = obj.optString("subject").takeIf { it.isNotEmpty() },
                updatedAt = if (obj.has("updatedAt") && !obj.isNull("updatedAt")) obj.optLong("updatedAt") else null,
                relay = obj.optString("relay").takeIf { it.isNotEmpty() },
                relayHost = obj.optString("relayHost").takeIf { it.isNotEmpty() },
                groupId = obj.optString("groupId").takeIf { it.isNotEmpty() },
                about = obj.optString("about").takeIf { it.isNotEmpty() },
                joinedAt = if (obj.has("joinedAt") && !obj.isNull("joinedAt")) obj.optLong("joinedAt") else null,
            )
        }
    }
}

data class NostrNip29Group(
    val chatId: String,
    val groupId: String,
    val relay: String,
    val relayHost: String,
    val name: String,
    val about: String? = null,
    val picture: String? = null,
    val isPrivate: Boolean? = null,
    val isClosed: Boolean? = null,
    val joinedAt: Long? = null,
) {
    companion object {
        fun fromJson(obj: JSONObject): NostrNip29Group? {
            val chatId = obj.optString("chatId").takeIf { it.isNotEmpty() } ?: return null
            val groupId = obj.optString("groupId").takeIf { it.isNotEmpty() } ?: return null
            val relay = obj.optString("relay").takeIf { it.isNotEmpty() } ?: return null
            val relayHost = obj.optString("relayHost").ifEmpty { NostrChatId.normalizeRelayHost(relay) ?: relay }
            val name = obj.optString("name").ifEmpty { groupId }
            return NostrNip29Group(
                chatId = chatId,
                groupId = groupId,
                relay = relay,
                relayHost = relayHost,
                name = name,
                about = obj.optString("about").takeIf { it.isNotEmpty() },
                picture = obj.optString("picture").takeIf { it.isNotEmpty() },
                isPrivate = if (obj.has("private") && !obj.isNull("private")) obj.optBoolean("private") else null,
                isClosed = if (obj.has("closed") && !obj.isNull("closed")) obj.optBoolean("closed") else null,
                joinedAt = if (obj.has("joinedAt") && !obj.isNull("joinedAt")) obj.optLong("joinedAt") else null,
            )
        }
    }
}

data class NostrNip29GroupList(
    val relay: String,
    val relayHost: String,
    val groups: List<NostrNip29Group>,
) {
    companion object {
        fun fromJson(obj: JSONObject): NostrNip29GroupList {
            val arr = obj.optJSONArray("groups")
            val groups = if (arr != null) {
                (0 until arr.length()).mapNotNull { i -> arr.optJSONObject(i)?.let(NostrNip29Group::fromJson) }
            } else {
                emptyList()
            }
            val relay = obj.optString("relay")
            return NostrNip29GroupList(
                relay = relay,
                relayHost = obj.optString("relayHost").ifEmpty { NostrChatId.normalizeRelayHost(relay) ?: relay },
                groups = groups,
            )
        }
    }
}

data class NostrNip29JoinResult(
    val ok: Boolean = true,
    val chatId: String,
    val group: NostrNip29Group,
    val eventId: String,
) {
    companion object {
        fun fromJson(obj: JSONObject): NostrNip29JoinResult {
            val groupObj = obj.optJSONObject("group")
                ?: throw IllegalArgumentException("missing group in NIP-29 join result")
            val group = NostrNip29Group.fromJson(groupObj)
                ?: throw IllegalArgumentException("unreadable group in NIP-29 join result")
            return NostrNip29JoinResult(
                ok = obj.optBoolean("ok", true),
                chatId = obj.optString("chatId").ifEmpty { group.chatId },
                group = group,
                eventId = obj.optString("eventId"),
            )
        }
    }
}

data class NostrNip29LeaveResult(
    val ok: Boolean = true,
    val chatId: String,
    val eventId: String,
) {
    companion object {
        fun fromJson(obj: JSONObject): NostrNip29LeaveResult = NostrNip29LeaveResult(
            ok = obj.optBoolean("ok", true),
            chatId = obj.optString("chatId"),
            eventId = obj.optString("eventId"),
        )
    }
}

/// Canonical event record emitted by `nostr-relay` (`events.ndjson`, `GET /nostr/events`,
/// and `WSS /nostr/stream`).
data class NostrEvent(
    val seq: Long,
    val receivedAt: Long? = null,
    val type: String,
    val protocol: String? = null,
    val chatId: String,
    val nostrEventId: String? = null,
    val senderPubkey: String? = null,
    val fromMe: Boolean = false,
    val timestamp: Long,
    val text: String? = null,
    val replyTo: String? = null,
    val attachments: List<SignalAttachmentRef>? = null,
    val customEmojis: List<NostrCustomEmoji>? = null,
    val targetEventId: String? = null,
    val emoji: String? = null,
) {
    companion object {
        fun fromJson(obj: JSONObject): NostrEvent? {
            val type = obj.optString("type").takeIf { it.isNotEmpty() } ?: return null
            val chatId = obj.optString("chatId").takeIf { it.isNotEmpty() } ?: return null
            val attachmentsArr = obj.optJSONArray("attachments")
            val attachments = if (attachmentsArr != null) {
                (0 until attachmentsArr.length()).mapNotNull { i ->
                    attachmentsArr.optJSONObject(i)?.let(SignalAttachmentRef::fromJson)
                }
            } else {
                null
            }
            val emojisArr = obj.optJSONArray("customEmojis")
            val customEmojis = if (emojisArr != null) {
                (0 until emojisArr.length()).mapNotNull { i ->
                    emojisArr.optJSONObject(i)?.let(NostrCustomEmoji::fromJson)
                }
            } else {
                null
            }
            return NostrEvent(
                seq = obj.optLong("seq", 0L),
                receivedAt = if (obj.has("receivedAt") && !obj.isNull("receivedAt")) obj.optLong("receivedAt") else null,
                type = type,
                protocol = obj.optString("protocol").takeIf { it.isNotEmpty() },
                chatId = chatId,
                nostrEventId = obj.optString("nostrEventId").takeIf { it.isNotEmpty() },
                senderPubkey = obj.optString("senderPubkey").takeIf { it.isNotEmpty() },
                fromMe = obj.optBoolean("fromMe", false),
                timestamp = obj.optLong("timestamp", 0L),
                text = if (obj.has("text") && !obj.isNull("text")) obj.optString("text") else null,
                replyTo = obj.optString("replyTo").takeIf { it.isNotEmpty() },
                attachments = attachments,
                customEmojis = customEmojis,
                targetEventId = obj.optString("targetEventId").takeIf { it.isNotEmpty() },
                emoji = obj.optString("emoji").takeIf { it.isNotEmpty() },
            )
        }
    }
}

data class NostrEventsPage(
    val events: List<NostrEvent>,
    val nextSeq: Long,
    val hasMore: Boolean,
) {
    companion object {
        fun fromJson(obj: JSONObject): NostrEventsPage {
            val arr = obj.optJSONArray("events")
            val list = if (arr != null) {
                (0 until arr.length()).mapNotNull { i -> arr.optJSONObject(i)?.let(NostrEvent::fromJson) }
            } else {
                emptyList()
            }
            return NostrEventsPage(
                events = list,
                nextSeq = obj.optLong("nextSeq", 0L),
                hasMore = obj.optBoolean("hasMore", false),
            )
        }
    }
}

data class NostrSendResult(
    val ok: Boolean = true,
    val eventId: String,
    val chatId: String,
    val protocol: String,
    val seq: Long,
) {
    companion object {
        fun fromJson(obj: JSONObject): NostrSendResult = NostrSendResult(
            ok = obj.optBoolean("ok", true),
            eventId = obj.optString("eventId"),
            chatId = obj.optString("chatId"),
            protocol = obj.optString("protocol").ifEmpty { "nip17" },
            seq = obj.optLong("seq", 0L),
        )
    }
}

data class NostrActionResult(
    val ok: Boolean = true,
    val eventId: String,
    val seq: Long,
) {
    companion object {
        fun fromJson(obj: JSONObject): NostrActionResult = NostrActionResult(
            ok = obj.optBoolean("ok", true),
            eventId = obj.optString("eventId"),
            seq = obj.optLong("seq", 0L),
        )
    }
}

data class NostrUploadedAttachment(
    val id: String,
    val url: String,
    val mimeType: String,
    val size: Long,
    val sha256: String,
    val encryptedSha256: String? = null,
    val encryptionKey: String? = null,
    val nonce: String? = null,
    val filename: String? = null,
) {
    companion object {
        fun fromJson(obj: JSONObject): NostrUploadedAttachment = NostrUploadedAttachment(
            id = obj.optString("id"),
            url = obj.optString("url"),
            mimeType = obj.optString("mimeType").ifEmpty { "application/octet-stream" },
            size = obj.optLong("size", 0L),
            sha256 = obj.optString("sha256"),
            encryptedSha256 = obj.optString("encryptedSha256").takeIf { it.isNotEmpty() },
            encryptionKey = obj.optString("encryptionKey").takeIf { it.isNotEmpty() },
            nonce = obj.optString("nonce").takeIf { it.isNotEmpty() },
            filename = obj.optString("filename").takeIf { it.isNotEmpty() },
        )
    }
}

/// Downloaded attachment bytes + headers from `GET /nostr/attachments/:id`.
data class NostrDownloadedAttachment(
    val bytes: ByteArray,
    val mimeType: String?,
    val filename: String?,
)

/// A frame pushed by `WSS /nostr/stream`.
sealed class NostrStreamFrame {
    data class Event(val event: NostrEvent) : NostrStreamFrame()
    data class Status(val status: NostrAuthStatus) : NostrStreamFrame()

    companion object {
        fun decode(text: String): NostrStreamFrame? {
            val obj = JSONObject(text)
            return when (obj.optString("type")) {
                "event" -> obj.optJSONObject("event")?.let(NostrEvent::fromJson)?.let(::Event)
                "status" -> Status(NostrAuthStatus.fromJson(obj))
                else -> null
            }
        }
    }
}

private fun jsonStringList(arr: JSONArray?): List<String> {
    if (arr == null) return emptyList()
    return (0 until arr.length()).mapNotNull { i -> arr.optString(i).takeIf { it.isNotEmpty() } }
}

/// Network interface to Peel Home's `/nostr/*` relay, injected into [NostrEngine]
/// so JVM tests can drive the engine with an in-memory fake or OkHttp MockWebServer.
interface NostrRelayTransport {
    suspend fun authWithKey(
        nsec: String? = null,
        hex: String? = null,
        mnemonic: String? = null,
        generate: Boolean = false,
    ): NostrKeyAuthResult

    suspend fun authWithBunker(
        uri: String? = null,
        startQr: Boolean = false,
        relays: List<String>? = null,
        name: String? = null,
    ): NostrBunkerAuthResult

    suspend fun authStatus(): NostrAuthStatus
    suspend fun logout()
    suspend fun updateConfig(
        relays: List<String>? = null,
        blossomServers: List<String>? = null,
    ): NostrConfigResult

    suspend fun listChats(): List<NostrChatSummary>
    suspend fun fetchEvents(after: Long, limit: Int = 200): NostrEventsPage
    suspend fun listNip29Groups(relay: String): NostrNip29GroupList
    suspend fun joinNip29Group(
        relay: String,
        groupId: String,
        inviteCode: String? = null,
        name: String? = null,
    ): NostrNip29JoinResult

    suspend fun leaveNip29Group(chatId: String): NostrNip29LeaveResult

    suspend fun sendMessage(
        chatId: String? = null,
        participants: List<String>? = null,
        subject: String? = null,
        text: String? = null,
        replyTo: String? = null,
        attachments: List<String> = emptyList(),
        customEmojis: List<NostrCustomEmoji> = emptyList(),
        legacyNip04Fallback: Boolean = false,
    ): NostrSendResult

    suspend fun sendReaction(
        chatId: String,
        targetEventId: String,
        emoji: String,
        targetPubkey: String? = null,
    ): NostrActionResult

    suspend fun deleteMessage(chatId: String, targetEventId: String): NostrActionResult

    suspend fun uploadAttachment(
        data: ByteArray,
        mimeType: String,
        filename: String? = null,
    ): NostrUploadedAttachment

    suspend fun downloadAttachment(id: String): NostrDownloadedAttachment
    fun openStream(after: Long): Flow<NostrStreamFrame>
}

/// Concrete OkHttp + WebSocket [NostrRelayTransport] speaking to Peel Home's `/nostr/*` relay.
class NostrClient(
    val endpoint: NostrRelayEndpoint,
    private val http: OkHttpClient = defaultClient(),
) : NostrRelayTransport {
    companion object {
        private val JSON_MEDIA = "application/json; charset=utf-8".toMediaType()
        private val ATTACHMENT_ID_REGEX = Regex("^[A-Za-z0-9._-]{1,128}$")

        fun isValidAttachmentId(id: String): Boolean =
            ATTACHMENT_ID_REGEX.matches(id) && !id.contains("..")

        fun defaultClient(): OkHttpClient = OkHttpClient.Builder()
            .connectTimeout(15, TimeUnit.SECONDS)
            .readTimeout(30, TimeUnit.SECONDS)
            .writeTimeout(120, TimeUnit.SECONDS)
            .pingInterval(25, TimeUnit.SECONDS)
            .followRedirects(false)
            .followSslRedirects(false)
            .build()
    }

    private fun buildUrl(path: String, query: Map<String, String> = emptyMap()): String {
        val base = (endpoint.baseUrl + path).toHttpUrlOrNull()
            ?: throw NostrRelayException("invalid Nostr relay URL for $path")
        if (query.isEmpty()) return base.toString()
        val builder = base.newBuilder()
        for ((k, v) in query) builder.addQueryParameter(k, v)
        return builder.build().toString()
    }

    private fun requestBuilder(path: String, query: Map<String, String> = emptyMap()): Request.Builder =
        Request.Builder()
            .url(buildUrl(path, query))
            .header("Authorization", "Bearer ${endpoint.token}")

    private suspend fun executeJson(
        request: Request,
        expectedCodes: Set<Int> = setOf(200),
    ): JSONObject = withContext(Dispatchers.IO) {
        http.newCall(request).execute().use { resp ->
            val bodyText = resp.body?.string().orEmpty()
            if (resp.code !in expectedCodes) {
                val detail = runCatching { JSONObject(bodyText).optString("error") }.getOrNull()?.takeIf { it.isNotBlank() }
                val msg = if (detail != null) {
                    "Nostr relay refused ${request.url.encodedPath} (HTTP ${resp.code}): $detail"
                } else {
                    "Nostr relay refused ${request.url.encodedPath} (HTTP ${resp.code})"
                }
                throw NostrRelayException(msg, statusCode = resp.code)
            }
            if (bodyText.isBlank()) JSONObject() else JSONObject(bodyText)
        }
    }

    private suspend fun executeEmpty(
        request: Request,
        expectedCodes: Set<Int> = setOf(200),
    ) = withContext(Dispatchers.IO) {
        http.newCall(request).execute().use { resp ->
            if (resp.code !in expectedCodes) {
                throw NostrRelayException(
                    "Nostr relay refused ${request.url.encodedPath} (HTTP ${resp.code})",
                    statusCode = resp.code,
                )
            }
        }
    }

    override suspend fun authWithKey(
        nsec: String?,
        hex: String?,
        mnemonic: String?,
        generate: Boolean,
    ): NostrKeyAuthResult {
        val payload = JSONObject().apply {
            if (!nsec.isNullOrBlank()) put("nsec", nsec.trim())
            if (!hex.isNullOrBlank()) put("hex", hex.trim())
            if (!mnemonic.isNullOrBlank()) put("mnemonic", mnemonic.trim())
            if (generate) put("generate", true)
        }
        val req = requestBuilder("/nostr/auth/key")
            .post(payload.toString().toRequestBody(JSON_MEDIA))
            .build()
        return NostrKeyAuthResult.fromJson(executeJson(req))
    }

    override suspend fun authWithBunker(
        uri: String?,
        startQr: Boolean,
        relays: List<String>?,
        name: String?,
    ): NostrBunkerAuthResult {
        val payload = JSONObject().apply {
            if (!uri.isNullOrBlank()) put("uri", uri.trim())
            if (startQr) put("startQr", true)
            if (!relays.isNullOrEmpty()) put("relays", JSONArray(relays))
            if (!name.isNullOrBlank()) put("name", name)
        }
        val req = requestBuilder("/nostr/auth/bunker")
            .post(payload.toString().toRequestBody(JSON_MEDIA))
            .build()
        return NostrBunkerAuthResult.fromJson(executeJson(req))
    }

    override suspend fun authStatus(): NostrAuthStatus {
        val req = requestBuilder("/nostr/auth/status").get().build()
        return NostrAuthStatus.fromJson(executeJson(req))
    }

    override suspend fun logout() {
        val req = requestBuilder("/nostr/auth/logout")
            .post("{}".toRequestBody(JSON_MEDIA))
            .build()
        executeEmpty(req)
    }

    override suspend fun updateConfig(
        relays: List<String>?,
        blossomServers: List<String>?,
    ): NostrConfigResult {
        val payload = JSONObject().apply {
            if (relays != null) put("relays", JSONArray(relays))
            if (blossomServers != null) put("blossomServers", JSONArray(blossomServers))
        }
        val req = requestBuilder("/nostr/config")
            .put(payload.toString().toRequestBody(JSON_MEDIA))
            .build()
        return NostrConfigResult.fromJson(executeJson(req))
    }

    override suspend fun listChats(): List<NostrChatSummary> {
        val req = requestBuilder("/nostr/chats").get().build()
        val obj = executeJson(req)
        val arr = obj.optJSONArray("chats") ?: return emptyList()
        return (0 until arr.length()).mapNotNull { i ->
            arr.optJSONObject(i)?.let(NostrChatSummary::fromJson)
        }
    }

    override suspend fun fetchEvents(after: Long, limit: Int): NostrEventsPage {
        val clampedAfter = after.coerceAtLeast(0L)
        val clampedLimit = limit.coerceIn(1, 1000)
        val req = requestBuilder(
            "/nostr/events",
            mapOf("after" to clampedAfter.toString(), "limit" to clampedLimit.toString()),
        ).get().build()
        return NostrEventsPage.fromJson(executeJson(req))
    }

    override suspend fun listNip29Groups(relay: String): NostrNip29GroupList {
        val req = requestBuilder("/nostr/groups/nip29", mapOf("relay" to relay.trim())).get().build()
        return NostrNip29GroupList.fromJson(executeJson(req))
    }

    override suspend fun joinNip29Group(
        relay: String,
        groupId: String,
        inviteCode: String?,
        name: String?,
    ): NostrNip29JoinResult {
        val payload = JSONObject().apply {
            put("relay", relay.trim())
            put("groupId", groupId.trim())
            if (!inviteCode.isNullOrBlank()) put("inviteCode", inviteCode.trim())
            if (!name.isNullOrBlank()) put("name", name.trim())
        }
        val req = requestBuilder("/nostr/groups/nip29/join")
            .post(payload.toString().toRequestBody(JSON_MEDIA))
            .build()
        return NostrNip29JoinResult.fromJson(executeJson(req))
    }

    override suspend fun leaveNip29Group(chatId: String): NostrNip29LeaveResult {
        val payload = JSONObject().put("chatId", chatId)
        val req = requestBuilder("/nostr/groups/nip29/leave")
            .post(payload.toString().toRequestBody(JSON_MEDIA))
            .build()
        return NostrNip29LeaveResult.fromJson(executeJson(req))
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
        val payload = JSONObject().apply {
            if (!chatId.isNullOrBlank()) put("chatId", chatId)
            if (!participants.isNullOrEmpty()) put("participants", JSONArray(participants))
            if (!subject.isNullOrBlank()) put("subject", subject)
            if (text != null) put("text", text)
            if (!replyTo.isNullOrBlank()) put("replyTo", replyTo)
            if (attachments.isNotEmpty()) put("attachments", JSONArray(attachments))
            if (customEmojis.isNotEmpty()) {
                val arr = JSONArray()
                for (e in customEmojis) arr.put(e.toJson())
                put("customEmojis", arr)
            }
            if (legacyNip04Fallback) put("legacyNip04Fallback", true)
        }
        val req = requestBuilder("/nostr/send")
            .post(payload.toString().toRequestBody(JSON_MEDIA))
            .build()
        return NostrSendResult.fromJson(executeJson(req))
    }

    override suspend fun sendReaction(
        chatId: String,
        targetEventId: String,
        emoji: String,
        targetPubkey: String?,
    ): NostrActionResult {
        val payload = JSONObject().apply {
            put("chatId", chatId)
            put("targetEventId", targetEventId)
            put("emoji", emoji)
            if (!targetPubkey.isNullOrBlank()) put("targetPubkey", targetPubkey)
        }
        val req = requestBuilder("/nostr/react")
            .post(payload.toString().toRequestBody(JSON_MEDIA))
            .build()
        return NostrActionResult.fromJson(executeJson(req))
    }

    override suspend fun deleteMessage(chatId: String, targetEventId: String): NostrActionResult {
        val payload = JSONObject().apply {
            put("chatId", chatId)
            put("targetEventId", targetEventId)
        }
        val req = requestBuilder("/nostr/delete")
            .post(payload.toString().toRequestBody(JSON_MEDIA))
            .build()
        return NostrActionResult.fromJson(executeJson(req))
    }

    override suspend fun uploadAttachment(
        data: ByteArray,
        mimeType: String,
        filename: String?,
    ): NostrUploadedAttachment {
        val mediaType = runCatching { mimeType.toMediaType() }.getOrElse { "application/octet-stream".toMediaType() }
        val builder = requestBuilder("/nostr/attachments")
            .post(data.toRequestBody(mediaType))
        if (!filename.isNullOrBlank()) {
            val safe = filename.replace("\r", "").replace("\n", "")
            builder.header("X-Filename", safe)
        }
        return NostrUploadedAttachment.fromJson(executeJson(builder.build(), setOf(200, 201)))
    }

    override suspend fun downloadAttachment(id: String): NostrDownloadedAttachment = withContext(Dispatchers.IO) {
        if (!isValidAttachmentId(id)) {
            throw NostrRelayException("invalid Nostr attachment ID")
        }
        val req = requestBuilder("/nostr/attachments/$id").get().build()
        http.newCall(req).execute().use { resp ->
            if (resp.code != 200) {
                throw NostrRelayException(
                    "Nostr relay refused attachment download (HTTP ${resp.code})",
                    statusCode = resp.code,
                )
            }
            val bytes = resp.body?.bytes() ?: ByteArray(0)
            NostrDownloadedAttachment(
                bytes = bytes,
                mimeType = resp.header("Content-Type"),
                filename = parseContentDispositionFilename(resp.header("Content-Disposition")),
            )
        }
    }

    override fun openStream(after: Long): Flow<NostrStreamFrame> = callbackFlow {
        val httpUrl = buildUrl("/nostr/stream", mapOf("after" to after.coerceAtLeast(0L).toString()))
        val wsUrl = when {
            httpUrl.startsWith("https://") -> "wss://" + httpUrl.removePrefix("https://")
            httpUrl.startsWith("http://") -> "ws://" + httpUrl.removePrefix("http://")
            else -> httpUrl
        }
        val req = Request.Builder()
            .url(wsUrl)
            .header("Authorization", "Bearer ${endpoint.token}")
            .build()

        val ws = http.newWebSocket(
            req,
            object : WebSocketListener() {
                override fun onMessage(webSocket: WebSocket, text: String) {
                    val frame = runCatching { NostrStreamFrame.decode(text) }.getOrNull() ?: return
                    trySend(frame)
                }

                override fun onMessage(webSocket: WebSocket, bytes: ByteString) {
                    val frame = runCatching { NostrStreamFrame.decode(bytes.utf8()) }.getOrNull() ?: return
                    trySend(frame)
                }

                override fun onClosed(webSocket: WebSocket, code: Int, reason: String) {
                    close()
                }

                override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
                    close(t)
                }
            },
        )
        awaitClose { ws.close(1000, "closed") }
    }

    private fun parseContentDispositionFilename(contentDisposition: String?): String? {
        if (contentDisposition.isNullOrBlank()) return null
        val match = Regex("""filename="?([^";\r\n]+)"?""", RegexOption.IGNORE_CASE).find(contentDisposition)
        return match?.groupValues?.getOrNull(1)?.trim()?.takeIf { it.isNotEmpty() }
    }
}
