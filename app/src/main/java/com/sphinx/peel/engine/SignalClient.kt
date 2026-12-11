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

/// Failure returned by Peel Home's `/signal/*` relay.
class SignalRelayException(
    message: String,
    val statusCode: Int? = null,
) : IOException(message)

/// Connection details for Peel Home's `/signal/*` relay (reusing `BoxLink` person-token auth).
/// Never exposes its Bearer token in `toString()`.
class SignalRelayEndpoint private constructor(
    val baseUrl: String,
    val token: String,
) {
    val isLoopback: Boolean
        get() {
            val host = runCatching { URI(baseUrl).host?.lowercase() }.getOrNull() ?: return false
            return host == "127.0.0.1" || host == "localhost" || host == "::1" || host == "[::1]"
        }

    override fun toString(): String = "SignalRelayEndpoint(baseUrl=$baseUrl)"

    override fun equals(other: Any?): Boolean =
        other is SignalRelayEndpoint && baseUrl == other.baseUrl && token == other.token

    override fun hashCode(): Int = 31 * baseUrl.hashCode() + token.hashCode()

    companion object {
        /// Returns null unless `baseUrl` is `https://` or an exact loopback `http://` address
        /// and `token` is non-empty.
        fun of(baseUrl: String, token: String): SignalRelayEndpoint? {
            val trimmedUrl = baseUrl.trim().trimEnd('/')
            val trimmedToken = token.trim()
            if (trimmedToken.isEmpty() || !isAllowedUrl(trimmedUrl)) return null
            return SignalRelayEndpoint(trimmedUrl, trimmedToken)
        }

        /// Builds a Signal relay endpoint directly from a linked Peel Home [BoxLink].
        fun fromBox(box: BoxLink): SignalRelayEndpoint? = of(box.url, box.token)

        fun isAllowedUrl(url: String): Boolean {
            val uri = runCatching { URI(url) }.getOrNull() ?: return false
            val scheme = uri.scheme?.lowercase() ?: return false
            val host = uri.host?.lowercase()?.takeIf { it.isNotEmpty() } ?: return false
            if (scheme == "https") return true
            if (scheme == "http") {
                return host == "127.0.0.1" || host == "localhost" || host == "::1" || host == "[::1]"
            }
            return false
        }
    }
}

/// Downloaded attachment bytes + headers from `GET /signal/attachments/:id`.
data class SignalDownloadedAttachment(
    val bytes: ByteArray,
    val mimeType: String?,
    val filename: String?,
)

/// Network interface to Peel Home's `/signal/*` relay, injected into [SignalEngine]
/// so JVM tests can drive the engine with an in-memory fake or OkHttp MockWebServer.
interface SignalRelayTransport {
    suspend fun startLink(deviceName: String? = null): SignalLinkStart
    suspend fun linkStatus(): SignalLinkStatus
    suspend fun unlink()
    suspend fun listChats(): List<SignalChatSummary>
    suspend fun fetchEvents(after: Long, limit: Int = 200): SignalEventsPage
    suspend fun sendMessage(
        chatId: String,
        text: String? = null,
        quote: SignalQuote? = null,
        attachments: List<String> = emptyList(),
        sticker: SignalSticker? = null,
    ): SignalActionResult

    suspend fun sendReaction(
        chatId: String,
        emoji: String,
        targetAuthor: String,
        targetTimestamp: Long,
        remove: Boolean = false,
    ): SignalActionResult

    suspend fun editMessage(chatId: String, targetTimestamp: Long, text: String): SignalActionResult
    suspend fun deleteMessage(chatId: String, targetTimestamp: Long): SignalActionResult
    suspend fun sendReceipt(
        chatId: String,
        type: String,
        targetTimestamps: List<Long> = emptyList(),
        stop: Boolean = false,
    )

    suspend fun uploadAttachment(
        data: ByteArray,
        mimeType: String,
        filename: String? = null,
    ): SignalUploadedAttachment

    suspend fun downloadAttachment(id: String): SignalDownloadedAttachment
    fun openStream(after: Long): Flow<SignalStreamFrame>
}

/// Concrete OkHttp + WebSocket [SignalRelayTransport] speaking to Peel Home's `/signal/*` relay.
class SignalClient(
    val endpoint: SignalRelayEndpoint,
    private val http: OkHttpClient = defaultClient(),
) : SignalRelayTransport {
    companion object {
        private val JSON_MEDIA = "application/json; charset=utf-8".toMediaType()
        private val ATTACHMENT_ID_REGEX = Regex("^[A-Za-z0-9._-]{1,128}$")

        fun isValidAttachmentId(id: String): Boolean =
            ATTACHMENT_ID_REGEX.matches(id) && !id.contains("..")

        fun defaultClient(): OkHttpClient = OkHttpClient.Builder()
            .connectTimeout(15, TimeUnit.SECONDS)
            .readTimeout(30, TimeUnit.SECONDS)
            .writeTimeout(60, TimeUnit.SECONDS)
            .pingInterval(25, TimeUnit.SECONDS)
            .followRedirects(false)
            .followSslRedirects(false)
            .build()

        internal fun parseFilename(contentDisposition: String?): String? {
            if (contentDisposition.isNullOrBlank()) return null
            val marker = "filename=\""
            val start = contentDisposition.indexOf(marker)
            if (start < 0) return null
            val rest = contentDisposition.substring(start + marker.length)
            val end = rest.indexOf('"')
            if (end <= 0) return null
            return rest.substring(0, end).takeIf { it.isNotBlank() }
        }
    }

    private fun buildUrl(path: String, query: Map<String, String> = emptyMap()): String {
        val base = (endpoint.baseUrl + path).toHttpUrlOrNull()
            ?: throw SignalRelayException("invalid Signal relay URL for $path")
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
                throw SignalRelayException(
                    "Signal relay refused ${request.url.encodedPath} (HTTP ${resp.code})",
                    statusCode = resp.code,
                )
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
                throw SignalRelayException(
                    "Signal relay refused ${request.url.encodedPath} (HTTP ${resp.code})",
                    statusCode = resp.code,
                )
            }
        }
    }

    override suspend fun startLink(deviceName: String?): SignalLinkStart {
        val payload = JSONObject().apply {
            if (!deviceName.isNullOrBlank()) put("deviceName", deviceName)
        }
        val req = requestBuilder("/signal/link/start")
            .post(payload.toString().toRequestBody(JSON_MEDIA))
            .build()
        return SignalLinkStart.fromJson(executeJson(req))
    }

    override suspend fun linkStatus(): SignalLinkStatus {
        val req = requestBuilder("/signal/link/status").get().build()
        return SignalLinkStatus.fromJson(executeJson(req))
    }

    override suspend fun unlink() {
        val req = requestBuilder("/signal/unlink")
            .post("{}".toRequestBody(JSON_MEDIA))
            .build()
        executeEmpty(req)
    }

    override suspend fun listChats(): List<SignalChatSummary> {
        val req = requestBuilder("/signal/chats").get().build()
        val obj = executeJson(req)
        val arr = obj.optJSONArray("chats") ?: return emptyList()
        return (0 until arr.length()).mapNotNull { i ->
            arr.optJSONObject(i)?.let(SignalChatSummary::fromJson)
        }
    }

    override suspend fun fetchEvents(after: Long, limit: Int): SignalEventsPage {
        val clampedAfter = after.coerceAtLeast(0L)
        val clampedLimit = limit.coerceIn(1, 1000)
        val req = requestBuilder(
            "/signal/events",
            mapOf("after" to clampedAfter.toString(), "limit" to clampedLimit.toString()),
        ).get().build()
        return SignalEventsPage.fromJson(executeJson(req))
    }

    override suspend fun sendMessage(
        chatId: String,
        text: String?,
        quote: SignalQuote?,
        attachments: List<String>,
        sticker: SignalSticker?,
    ): SignalActionResult {
        val payload = JSONObject().apply {
            put("chatId", chatId)
            if (text != null) put("text", text)
            if (quote != null) put("quote", quote.toJson())
            if (attachments.isNotEmpty()) put("attachments", JSONArray(attachments))
            if (sticker != null) put("sticker", sticker.toJson())
        }
        val req = requestBuilder("/signal/send")
            .post(payload.toString().toRequestBody(JSON_MEDIA))
            .build()
        return SignalActionResult.fromJson(executeJson(req))
    }

    override suspend fun sendReaction(
        chatId: String,
        emoji: String,
        targetAuthor: String,
        targetTimestamp: Long,
        remove: Boolean,
    ): SignalActionResult {
        val payload = JSONObject().apply {
            put("chatId", chatId)
            put("emoji", emoji)
            put("targetAuthor", targetAuthor)
            put("targetTimestamp", targetTimestamp)
            put("remove", remove)
        }
        val req = requestBuilder("/signal/react")
            .post(payload.toString().toRequestBody(JSON_MEDIA))
            .build()
        return SignalActionResult.fromJson(executeJson(req))
    }

    override suspend fun editMessage(chatId: String, targetTimestamp: Long, text: String): SignalActionResult {
        val payload = JSONObject().apply {
            put("chatId", chatId)
            put("targetTimestamp", targetTimestamp)
            put("text", text)
        }
        val req = requestBuilder("/signal/edit")
            .post(payload.toString().toRequestBody(JSON_MEDIA))
            .build()
        return SignalActionResult.fromJson(executeJson(req))
    }

    override suspend fun deleteMessage(chatId: String, targetTimestamp: Long): SignalActionResult {
        val payload = JSONObject().apply {
            put("chatId", chatId)
            put("targetTimestamp", targetTimestamp)
        }
        val req = requestBuilder("/signal/delete")
            .post(payload.toString().toRequestBody(JSON_MEDIA))
            .build()
        return SignalActionResult.fromJson(executeJson(req))
    }

    override suspend fun sendReceipt(
        chatId: String,
        type: String,
        targetTimestamps: List<Long>,
        stop: Boolean,
    ) {
        val payload = JSONObject().apply {
            put("chatId", chatId)
            put("type", type)
            if (targetTimestamps.isNotEmpty()) put("targetTimestamps", JSONArray(targetTimestamps))
            if (type == "typing") put("stop", stop)
        }
        val req = requestBuilder("/signal/receipt")
            .post(payload.toString().toRequestBody(JSON_MEDIA))
            .build()
        executeEmpty(req)
    }

    override suspend fun uploadAttachment(
        data: ByteArray,
        mimeType: String,
        filename: String?,
    ): SignalUploadedAttachment {
        val mediaType = runCatching { mimeType.toMediaType() }.getOrElse { "application/octet-stream".toMediaType() }
        val builder = requestBuilder("/signal/attachments")
            .post(data.toRequestBody(mediaType))
        if (!filename.isNullOrBlank()) {
            val safe = filename.replace("\r", "").replace("\n", "")
            builder.header("X-Filename", safe)
        }
        return SignalUploadedAttachment.fromJson(executeJson(builder.build(), setOf(200, 201)))
    }

    override suspend fun downloadAttachment(id: String): SignalDownloadedAttachment = withContext(Dispatchers.IO) {
        if (!isValidAttachmentId(id)) {
            throw SignalRelayException("invalid Signal attachment ID")
        }
        val req = requestBuilder("/signal/attachments/$id").get().build()
        http.newCall(req).execute().use { resp ->
            if (resp.code != 200) {
                throw SignalRelayException(
                    "Signal relay refused attachment download (HTTP ${resp.code})",
                    statusCode = resp.code,
                )
            }
            val bytes = resp.body?.bytes() ?: ByteArray(0)
            SignalDownloadedAttachment(
                bytes = bytes,
                mimeType = resp.header("Content-Type"),
                filename = parseFilename(resp.header("Content-Disposition")),
            )
        }
    }

    override fun openStream(after: Long): Flow<SignalStreamFrame> = callbackFlow {
        val httpUrl = buildUrl("/signal/stream", mapOf("after" to after.coerceAtLeast(0L).toString()))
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
                    val frame = runCatching { SignalStreamFrame.decode(text) }.getOrNull() ?: return
                    trySend(frame)
                }

                override fun onMessage(webSocket: WebSocket, bytes: ByteString) {
                    val frame = runCatching { SignalStreamFrame.decode(bytes.utf8()) }.getOrNull() ?: return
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
}
