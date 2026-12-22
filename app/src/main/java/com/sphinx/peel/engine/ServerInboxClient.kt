package com.sphinx.peel.engine

import java.net.URLEncoder
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import org.json.JSONObject

// Push & catch-up client for Stadeum server alerts (`GET /rooms` WebSocket +
// `GET /inbox/changes?cursor=<seq>`). Ported from `peel`'s `ServerInboxClient.swift`.
// Per linked [BoxLink], writes every raw event to the active [ServerEventStore]
// (`StrutMessage` in the user's personal Strut graph, or live in-memory fallback
// when no personal Strut is connected) before firing any downstream filtering
// callback, persists per-origin catch-up cursors in device-local preferences,
// and updates the existing `StrutMessage` node directly on user interactions.

/// Transport-level failures for inbox HTTP and WebSocket calls.
sealed class ServerInboxException(message: String) : Exception(message) {
    /// HTTP 401: the `peer:person` token was refused; caller should renew once.
    class Unauthorized : ServerInboxException("unauthorized")
    /// HTTP 403: the member is no longer linked or the credential lacks actor scope.
    class Forbidden(val detail: String?) : ServerInboxException(detail ?: "forbidden")
    /// Any other unexpected HTTP status.
    class HttpStatus(val code: Int, val detail: String?) : ServerInboxException("HTTP $code${detail?.let { ": $it" }.orEmpty()}")
    /// Unreadable response payload.
    class InvalidPayload(detail: String = "invalid payload") : ServerInboxException(detail)
}

/// Parsed `GET /inbox/changes` response preserving each raw JSON envelope string.
data class ParsedInboxChanges(
    val cursor: String,
    val reset: Boolean,
    val more: Boolean,
    val items: List<Pair<InboxEnvelope, String>>,
)

/// Pure parsers for `GET /rooms` frames and `GET /inbox/changes` bodies.
object ServerInboxParser {
    /// Parses a `GET /rooms` WebSocket frame. Returns `(envelope, rawJson)` for
    /// `{ "event": "inbox.message", "message": { ... } }`, or null for other
    /// room frames (`run.end`, `job.update`, etc.).
    fun parseRoomFrame(text: String): Pair<InboxEnvelope, String>? {
        val root = runCatching { JSONObject(text) }.getOrNull() ?: return null
        if (root.optString("event") != "inbox.message") return null
        val msgObj = root.optJSONObject("message") ?: return null
        val envelope = InboxEnvelope.fromJson(msgObj) ?: return null
        return envelope to msgObj.toString()
    }

    /// Parses a `GET /inbox/changes` response body into its cursor/flags and
    /// each message paired with its raw JSON string.
    fun parseChangesResponse(text: String): ParsedInboxChanges {
        val root = try {
            JSONObject(text)
        } catch (e: Exception) {
            throw ServerInboxException.InvalidPayload(e.message ?: "invalid JSON")
        }
        val cursor = root.optString("cursor").takeIf { !root.isNull("cursor") && it.isNotEmpty() }
            ?: throw ServerInboxException.InvalidPayload("missing cursor")
        val reset = root.optBoolean("reset", false)
        val more = root.optBoolean("more", false)
        val arr = root.optJSONArray("messages")
        val items = mutableListOf<Pair<InboxEnvelope, String>>()
        if (arr != null) {
            for (i in 0 until arr.length()) {
                val obj = arr.optJSONObject(i) ?: continue
                val env = InboxEnvelope.fromJson(obj) ?: continue
                items += env to obj.toString()
            }
        }
        return ParsedInboxChanges(cursor = cursor, reset = reset, more = more, items = items)
    }
}

/// Injectable network seam for [ServerInboxWatcher] (real implementation uses
/// OkHttp; tests supply an in-memory stub).
interface ServerInboxTransport {
    suspend fun fetchChanges(box: BoxLink, cursor: String?, limit: Int): String
    fun openRoom(box: BoxLink): Flow<String>

    suspend fun fetchInbox(box: BoxLink, limit: Int): String = """{"messages":[]}"""
    suspend fun patchInboxMessage(box: BoxLink, id: String, patch: JSONObject) {}
}

/// Production [ServerInboxTransport] over OkHttp (`GET /inbox/changes`,
/// `GET /inbox?full=1`, `PATCH /inbox/:id`, and `GET /rooms` WebSocket with
/// `Authorization: Bearer <token>`, no redirects).
class OkHttpServerInboxTransport(
    private val httpClient: OkHttpClient = defaultHttpClient,
    private val wsClient: OkHttpClient = defaultWsClient,
) : ServerInboxTransport {
    override suspend fun fetchChanges(box: BoxLink, cursor: String?, limit: Int): String = withContext(Dispatchers.IO) {
        val base = box.url.trimEnd('/')
        val clamped = limit.coerceIn(1, 200)
        val query = buildString {
            append("limit=").append(clamped)
            if (!cursor.isNullOrEmpty()) {
                append("&cursor=").append(URLEncoder.encode(cursor, "UTF-8"))
            }
        }
        val request = Request.Builder()
            .url("$base/inbox/changes?$query")
            .header("Authorization", "Bearer ${box.token}")
            .get()
            .build()
        httpClient.newCall(request).execute().use { response ->
            val body = response.body?.string().orEmpty()
            when (response.code) {
                200 -> body
                401 -> throw ServerInboxException.Unauthorized()
                403 -> throw ServerInboxException.Forbidden(extractError(body))
                else -> throw ServerInboxException.HttpStatus(response.code, extractError(body))
            }
        }
    }

    override suspend fun fetchInbox(box: BoxLink, limit: Int): String = withContext(Dispatchers.IO) {
        val base = box.url.trimEnd('/')
        val clamped = limit.coerceIn(1, 200)
        val request = Request.Builder()
            .url("$base/inbox?full=1&limit=$clamped")
            .header("Authorization", "Bearer ${box.token}")
            .get()
            .build()
        httpClient.newCall(request).execute().use { response ->
            val body = response.body?.string().orEmpty()
            when (response.code) {
                200 -> body
                401 -> throw ServerInboxException.Unauthorized()
                403 -> throw ServerInboxException.Forbidden(extractError(body))
                else -> throw ServerInboxException.HttpStatus(response.code, extractError(body))
            }
        }
    }

    override suspend fun patchInboxMessage(box: BoxLink, id: String, patch: JSONObject) = withContext(Dispatchers.IO) {
        val base = box.url.trimEnd('/')
        val encodedId = URLEncoder.encode(id, "UTF-8")
        val request = Request.Builder()
            .url("$base/inbox/$encodedId")
            .header("Authorization", "Bearer ${box.token}")
            .patch(patch.toString().toRequestBody(JSON_MEDIA_TYPE))
            .build()
        httpClient.newCall(request).execute().use { response ->
            val body = response.body?.string().orEmpty()
            when (response.code) {
                in 200..299 -> return@use
                401 -> throw ServerInboxException.Unauthorized()
                403 -> throw ServerInboxException.Forbidden(extractError(body))
                else -> throw ServerInboxException.HttpStatus(response.code, extractError(body))
            }
        }
    }

    override fun openRoom(box: BoxLink): Flow<String> = callbackFlow {
        val wsUrl = toWebSocketUrl("${box.url.trimEnd('/')}/rooms")
        val request = Request.Builder()
            .url(wsUrl)
            .header("Authorization", "Bearer ${box.token}")
            .build()
        val socket = wsClient.newWebSocket(
            request,
            object : WebSocketListener() {
                override fun onMessage(webSocket: WebSocket, text: String) {
                    trySend(text)
                }

                override fun onClosing(webSocket: WebSocket, code: Int, reason: String) {
                    webSocket.close(1000, null)
                    close()
                }

                override fun onClosed(webSocket: WebSocket, code: Int, reason: String) {
                    close()
                }

                override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
                    val failure: Throwable = when (response?.code) {
                        401 -> ServerInboxException.Unauthorized()
                        403 -> ServerInboxException.Forbidden(null)
                        else -> t
                    }
                    close(failure)
                }
            },
        )
        awaitClose {
            socket.close(1000, "closed")
        }
    }

    companion object {
        private val JSON_MEDIA_TYPE = "application/json; charset=utf-8".toMediaType()

        internal fun toWebSocketUrl(httpUrl: String): String = when {
            httpUrl.startsWith("https://", ignoreCase = true) -> "wss://" + httpUrl.substring(8)
            httpUrl.startsWith("http://", ignoreCase = true) -> "ws://" + httpUrl.substring(7)
            else -> httpUrl
        }

        private fun extractError(body: String): String? =
            runCatching { JSONObject(body).optString("error").takeIf { it.isNotEmpty() } }.getOrNull()

        private val defaultHttpClient: OkHttpClient by lazy {
            OkHttpClient.Builder()
                .followRedirects(false)
                .followSslRedirects(false)
                .connectTimeout(15, TimeUnit.SECONDS)
                .readTimeout(30, TimeUnit.SECONDS)
                .build()
        }

        private val defaultWsClient: OkHttpClient by lazy {
            OkHttpClient.Builder()
                .followRedirects(false)
                .followSslRedirects(false)
                .connectTimeout(15, TimeUnit.SECONDS)
                .readTimeout(0, TimeUnit.MILLISECONDS)
                .pingInterval(30, TimeUnit.SECONDS)
                .build()
        }
    }
}

/// Maintains one `GET /rooms` WebSocket + `GET /inbox/changes` catch-up loop per
/// linked [BoxLink], writing every raw event to the active [ServerEventStore]
/// (`StrutMessage` in the user's personal Strut graph, or live in-memory fallback
/// when no personal Strut is connected) before firing [onEvent], and updating the
/// same `StrutMessage` node directly on user interactions.
class ServerInboxWatcher(
    private val transport: ServerInboxTransport = OkHttpServerInboxTransport(),
    fallbackStore: ServerEventStore? = null,
    private val renewLink: (suspend (String) -> BoxLink?)? = null,
    onEvent: (suspend (ServerEventIngestResult) -> Unit)? = null,
    private val dispatcher: CoroutineDispatcher = Dispatchers.IO,
    private val nowMs: () -> Long = { System.currentTimeMillis() },
    private val sleepMs: suspend (Long) -> Unit = { delay(it) },
) {
    private val scope = CoroutineScope(SupervisorJob() + dispatcher)
    private val fallbackStore: ServerEventStore = fallbackStore ?: LiveServerEventStore(transport = transport)
    @Volatile private var store: ServerEventStore = this.fallbackStore
    @Volatile private var cursorStore: ServerInboxCursorStore = InMemoryServerInboxCursorStore()
    @Volatile private var opened: Boolean = false
    @Volatile var onEvent: (suspend (ServerEventIngestResult) -> Unit)? = onEvent
    @Volatile var ruleStore: ServerAlertRuleStore? = null
    @Volatile var evaluator: ServerAlertEvaluator? = null

    private val currentLinks = LinkedHashMap<String, BoxLink>()
    private val workers = LinkedHashMap<String, Job>()

    /// Switches the active [ServerEventStore] (e.g. when the user's personal Strut
    /// connects/disconnects; null reverts to the live fallback store).
    fun setStore(store: ServerEventStore?) {
        this.store = store ?: fallbackStore
        if (store != null && opened) {
            scope.launch {
                runCatching { evaluatePendingEvents() }
                runCatching { archiveSilentEvents() }
            }
        }
    }

    /// Persists the resolved wave-one delivery channel (`deliveredVia`) on a stored alert.
    suspend fun recordDelivery(origin: String, id: String, deliveredVia: String) {
        store.setDeliveredVia(origin, id, deliveredVia)
    }

    /// Lists non-archived server alerts newest first from the active [ServerEventStore].
    suspend fun events(
        origin: String? = null,
        verdict: ServerEventVerdict? = null,
        includeArchived: Boolean = false,
        limit: Int = 200,
    ): List<ServerEvent> = runCatching {
        store.events(origin = origin, verdict = verdict, includeArchived = includeArchived, limit = limit)
    }.getOrDefault(emptyList())

    /// Returns alert counts for one origin since [sinceMs] from the active [ServerEventStore].
    suspend fun summary(origin: String, sinceMs: Long): ServerEventCounts = runCatching {
        store.summary(origin, sinceMs)
    }.getOrDefault(ServerEventCounts.ZERO)

    /// Returns per-origin server alert counts since [sinceMs] from the active [ServerEventStore].
    suspend fun summaries(sinceMs: Long): Map<String, ServerEventCounts> = runCatching {
        store.summaries(sinceMs)
    }.getOrDefault(emptyMap())

    /// Archives silently filtered, un-interacted alerts older than [olderThanDays]
    /// (`status = "archived"` in place on their `StrutMessage` nodes).
    suspend fun archiveSilentEvents(
        olderThanDays: Int = ServerEventRetention.DEFAULT_SILENT_RETENTION_DAYS,
    ): Int = runCatching {
        store.archiveSilentEvents(olderThanDays = olderThanDays, nowMs = nowMs())
    }.getOrDefault(0)

    @Synchronized
    fun open(
        cursorStore: ServerInboxCursorStore,
        initialLinks: List<BoxLink> = emptyList(),
        store: ServerEventStore? = null,
    ) {
        close()
        this.cursorStore = cursorStore
        if (store != null) {
            this.store = store
        }
        this.opened = true
        sync(initialLinks)
        scope.launch {
            runCatching { evaluatePendingEvents() }
            runCatching { archiveSilentEvents() }
        }
    }

    @Synchronized
    fun close() {
        for (job in workers.values) job.cancel()
        workers.clear()
        currentLinks.clear()
        opened = false
    }

    /// Reconciles active per-box watchers against the currently linked boxes.
    @Synchronized
    fun sync(links: List<BoxLink>) {
        if (!opened) return
        val nextByUrl = links.associateBy { it.url }
        // Stop watchers for forgotten/unlinked boxes.
        val removed = workers.keys.filter { it !in nextByUrl }
        for (url in removed) {
            workers.remove(url)?.cancel()
            currentLinks.remove(url)
        }
        // Start or restart watchers for linked boxes.
        for ((url, link) in nextByUrl) {
            val prev = currentLinks[url]
            currentLinks[url] = link
            if (url !in workers) {
                workers[url] = scope.launch { runLoop(url) }
            } else if (prev?.token != link.token) {
                workers[url]?.cancel()
                workers[url] = scope.launch { runLoop(url) }
            }
        }
    }

    /// Runs a single catch-up pass for [box] via `GET /inbox/changes?cursor=<saved>`,
    /// paginating while `more == true`, upserting each event into the active
    /// [ServerEventStore] and advancing the device-local cursor before firing
    /// [onEvent] for fresh events.
    suspend fun catchUp(box: BoxLink): List<ServerEventIngestResult> {
        val activeStore = store
        var activeBox = box
        var renewed = false
        val origin = InboxEnvelope.normalizeOrigin(activeBox.url)
        var cursor = cursorStore.serverInboxCursor(origin)
        // No saved cursor (a new link, install or restore): strut answers from the start of
        // the person's inbox, up to its last 1 000 messages. That backlog is kept but filed
        // silent, not evaluated and not notified.
        val backlog = cursor == null
        val allResults = mutableListOf<ServerEventIngestResult>()

        while (true) {
            val body = try {
                transport.fetchChanges(activeBox, cursor, CATCH_UP_PAGE_SIZE)
            } catch (e: ServerInboxException.Unauthorized) {
                if (renewed) throw e
                renewed = true
                val fresh = renewLink?.invoke(activeBox.url) ?: throw e
                activeBox = fresh
                synchronized(this) { currentLinks[activeBox.url] = fresh }
                continue
            }

            val parsed = ServerInboxParser.parseChangesResponse(body)
            val batchTimestamp = nowMs()
            val batch = ArrayList<ServerEventIngestResult>(parsed.items.size)
            for ((envelope, rawJson) in parsed.items) {
                var ingested = activeStore.ingest(
                    envelope = envelope,
                    origin = origin,
                    rawJson = rawJson,
                    receivedAtMs = batchTimestamp,
                )
                if (backlog && ingested.isFresh) {
                    activeStore.updateVerdict(origin, ingested.event.id, ServerEventVerdict.SILENT, BACKLOG_REASON)
                    ingested = ingested.copy(
                        event = ingested.event.copy(verdict = ServerEventVerdict.SILENT, verdictReason = BACKLOG_REASON),
                    )
                }
                batch += ingested
            }
            cursorStore.setServerInboxCursor(origin, parsed.cursor, batchTimestamp)
            if (backlog) {
                allResults += batch
                cursor = parsed.cursor
                if (!parsed.more) break
                continue
            }

            for (item in batch) {
                val evaluated = evaluateIfNeeded(activeStore, item, activeBox.shortName)
                allResults += evaluated
                if (evaluated.isFresh) {
                    onEvent?.invoke(evaluated)
                }
            }
            cursor = parsed.cursor
            if (!parsed.more) break
        }
        return allResults
    }

    /// Processes a single raw `GET /rooms` WebSocket frame: upserts into the active
    /// [ServerEventStore] first, advances the device-local cursor when caught up,
    /// evaluates against local alert rules when an evaluator is active, then notifies
    /// [onEvent] if the event is new or updated.
    suspend fun handleRoomFrame(text: String, box: BoxLink, caughtUp: Boolean): ServerEventIngestResult? {
        val activeStore = store
        val (envelope, rawJson) = ServerInboxParser.parseRoomFrame(text) ?: return null
        // Filed under the box the frame came on, as catch-up files it. The message's own
        // `origin` is whatever the sending workflow set, so trusting it could split one alert
        // into two, or give it another box's name and settings. It stays in the raw envelope.
        val origin = InboxEnvelope.normalizeOrigin(box.url)
        val timestamp = nowMs()
        val ingested = activeStore.ingest(
            envelope = envelope,
            origin = origin,
            rawJson = rawJson,
            receivedAtMs = timestamp,
        )
        if (caughtUp) {
            val existingSeq = cursorStore.serverInboxCursor(origin)?.toLongOrNull() ?: 0L
            if (envelope.seq > existingSeq) {
                cursorStore.setServerInboxCursor(origin, envelope.seq.toString(), timestamp)
            }
        }
        val result = evaluateIfNeeded(activeStore, ingested, box.shortName)
        if (result.isFresh) {
            onEvent?.invoke(result)
        }
        return result
    }

    /// Evaluates any stored events still in [ServerEventVerdict.PENDING] verdict.
    suspend fun evaluatePendingEvents(limit: Int = 50): Int {
        val activeStore = store
        val activeEvaluator = evaluator ?: return 0
        val pending = activeStore.events(
            origin = null,
            verdict = ServerEventVerdict.PENDING,
            includeArchived = false,
            limit = limit,
        )
        var evaluated = 0
        for (event in pending) {
            val title = serverTitle(event.origin)
            val outcome = activeEvaluator.evaluate(event, title)
            if (outcome.verdict != ServerEventVerdict.PENDING) {
                activeStore.updateVerdict(
                    origin = event.origin,
                    id = event.id,
                    verdict = outcome.verdict,
                    reason = outcome.reason,
                    deliveredVia = null,
                )
                evaluated++
            }
        }
        return evaluated
    }

    /// Interaction hook: updates the alert's `StrutMessage` node directly (`readAt`,
    /// `resolvedAt`, `status`, and `meta`) in the active [ServerEventStore], and for
    /// `WANTED`/`NOISY` feedback appends/updates the matching `Personal` ->
    /// `Server Alerts` Concept page so the local filter learns from the user.
    suspend fun recordInteraction(
        origin: String,
        id: String,
        interaction: ServerEventInteraction,
        atMs: Long = nowMs(),
        note: String? = null,
        serverTitleOverride: String? = null,
        ruleStoreOverride: ServerAlertRuleStore? = null,
    ): ServerEvent? {
        val activeStore = store
        val event = activeStore.recordInteraction(origin, id, interaction, atMs) ?: return null
        val feedback = interaction.feedback
        val activeRuleStore = ruleStoreOverride ?: ruleStore
        if (feedback != null && activeRuleStore != null) {
            val resolvedTitle = serverTitleOverride ?: serverTitle(event.origin)
            activeRuleStore.recordFeedback(
                event = event,
                feedback = feedback,
                serverTitle = resolvedTitle,
                note = note,
                atMs = atMs,
            )
        }
        return event
    }

    private suspend fun evaluateIfNeeded(
        activeStore: ServerEventStore,
        result: ServerEventIngestResult,
        serverTitle: String?,
    ): ServerEventIngestResult {
        val activeEvaluator = evaluator ?: return result
        if (!result.isFresh) return result
        val outcome = activeEvaluator.evaluate(result.event, serverTitle)
        if (outcome.verdict == ServerEventVerdict.PENDING) return result
        activeStore.updateVerdict(
            origin = result.event.origin,
            id = result.event.id,
            verdict = outcome.verdict,
            reason = outcome.reason,
            deliveredVia = null,
        )
        return result.copy(
            event = result.event.copy(
                verdict = outcome.verdict,
                verdictReason = outcome.reason,
            ),
        )
    }

    @Synchronized
    private fun serverTitle(origin: String): String? {
        val normalized = InboxEnvelope.normalizeOrigin(origin)
        return currentLinks.values.firstOrNull {
            InboxEnvelope.normalizeOrigin(it.url) == normalized
        }?.shortName
    }

    private suspend fun runLoop(url: String) {
        var backoffMs = INITIAL_BACKOFF_MS
        // A refused token is renewed once and retried at once; refused again before a
        // catch-up gets through, the box waits for its links to change.
        var renewedAfterRefusal = false
        while (scope.isActive) {
            val box = synchronized(this) { currentLinks[url] } ?: return
            try {
                // Collect live room frames in parallel with initial catch-up so nothing
                // arriving during catch-up is missed; advance cursor from WS frames only
                // once catch-up finishes.
                val liveFrames = Channel<String>(Channel.BUFFERED)
                var caughtUp = false
                val wsJob = scope.launch {
                    try {
                        transport.openRoom(box).collect { frame ->
                            liveFrames.send(frame)
                        }
                        liveFrames.close()
                    } catch (e: Throwable) {
                        liveFrames.close(e)
                    }
                }
                try {
                    catchUp(box)
                    caughtUp = true
                    backoffMs = INITIAL_BACKOFF_MS
                    renewedAfterRefusal = false
                    for (frame in liveFrames) {
                        runCatching { handleRoomFrame(frame, box, caughtUp) }
                    }
                } finally {
                    wsJob.cancel()
                }
            } catch (e: CancellationException) {
                throw e
            } catch (_: ServerInboxException.Forbidden) {
                // Box refused access (e.g. member unlinked): stop retrying until links change.
                return
            } catch (_: ServerInboxException.Unauthorized) {
                if (renewedAfterRefusal) return
                val renewal = runCatching { renewLink?.invoke(url) }
                if (renewal.isSuccess) {
                    // No link kept for this box any more: nothing to renew.
                    val fresh = renewal.getOrNull() ?: return
                    synchronized(this) { currentLinks[url] = fresh }
                    renewedAfterRefusal = true
                    continue
                }
                // Renewing failed (offline, the box is down): back off and try again.
            } catch (e: ServerInboxException.HttpStatus) {
                if (e.code == 404) {
                    // The box's strut has no inbox yet (before strut#1435): look again in an
                    // hour instead of reconnecting every 30 seconds.
                    sleepMs(NO_INBOX_RETRY_MS)
                    backoffMs = INITIAL_BACKOFF_MS
                    continue
                }
            } catch (_: Throwable) {
                // Transient network or server error: retry after backoff.
            }
            sleepMs(backoffMs)
            backoffMs = minOf(MAX_BACKOFF_MS, backoffMs * 2)
        }
    }

    companion object {
        private const val CATCH_UP_PAGE_SIZE = 200
        private const val INITIAL_BACKOFF_MS = 1_000L
        private const val MAX_BACKOFF_MS = 30_000L
        /// How long a box whose strut answers 404 for `/inbox/changes` waits before trying again.
        const val NO_INBOX_RETRY_MS = 60 * 60 * 1_000L
        /// `verdictReason` of an alert filed silent as backlog ([catchUp]).
        const val BACKLOG_REASON = "Already on the server when this device started reading it"
    }
}
