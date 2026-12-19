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
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import org.json.JSONObject

// Push & catch-up client for Stadeum server alerts (`GET /rooms` WebSocket +
// `GET /inbox/changes?cursor=<seq>`). Ported from `peel`'s `ServerInboxClient.swift`.
// Per linked [BoxLink], commits every raw event to SQLite (`server_event` +
// `server_event_revision`) before firing any downstream filtering callback, and
// provides the interaction hook that promotes interacted alerts into the user's
// graph DB ([ServerEventGraphPromoter]).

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
}

/// Production [ServerInboxTransport] over OkHttp (`GET /inbox/changes` and
/// `GET /rooms` WebSocket with `Authorization: Bearer <token>`, no redirects).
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
/// linked [BoxLink], committing every raw event to SQLite ([ServerEventStore])
/// before firing [onEvent], and exposing the user-interaction graph promotion
/// hook ([recordInteraction], [promotePendingInteractions]).
class ServerInboxWatcher(
    private val transport: ServerInboxTransport = OkHttpServerInboxTransport(),
    private val renewLink: (suspend (String) -> BoxLink?)? = null,
    onEvent: (suspend (ServerEventIngestResult) -> Unit)? = null,
    private val dispatcher: CoroutineDispatcher = Dispatchers.IO,
    private val nowMs: () -> Long = { System.currentTimeMillis() },
    private val sleepMs: suspend (Long) -> Unit = { delay(it) },
) {
    private val scope = CoroutineScope(SupervisorJob() + dispatcher)
    private var store: ServerEventStore? = null
    @Volatile var onEvent: (suspend (ServerEventIngestResult) -> Unit)? = onEvent
    @Volatile var promoter: ServerEventGraphPromoter? = null
    @Volatile var ruleStore: ServerAlertRuleStore? = null
    @Volatile var evaluator: ServerAlertEvaluator? = null

    /// Persists the resolved wave-one delivery channel (`delivered_via`) on a logged `server_event`.
    fun recordDelivery(origin: String, id: String, deliveredVia: String) {
        store?.setServerEventDeliveredVia(origin, id, deliveredVia)
    }

    private val currentLinks = LinkedHashMap<String, BoxLink>()
    private val workers = LinkedHashMap<String, Job>()

    @Synchronized
    fun open(store: ServerEventStore, initialLinks: List<BoxLink> = emptyList()) {
        close()
        this.store = store
        sync(initialLinks)
    }

    @Synchronized
    fun close() {
        for (job in workers.values) job.cancel()
        workers.clear()
        currentLinks.clear()
        store = null
    }

    /// Reconciles active per-box watchers against the currently linked boxes.
    @Synchronized
    fun sync(links: List<BoxLink>) {
        if (store == null) return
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
    /// paginating while `more == true` and committing each page + cursor atomically
    /// to SQLite before firing [onEvent] for fresh events.
    suspend fun catchUp(box: BoxLink): List<ServerEventIngestResult> {
        val activeStore = store ?: return emptyList()
        var activeBox = box
        var renewed = false
        val origin = InboxEnvelope.normalizeOrigin(activeBox.url)
        var cursor = activeStore.serverInboxCursor(origin)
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
            val batch = activeStore.ingestServerEventsBatch(
                items = parsed.items,
                origin = origin,
                cursor = parsed.cursor,
                receivedAtMs = nowMs(),
            )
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

    /// Processes a single raw `GET /rooms` WebSocket frame: commits to SQLite first,
    /// evaluates against local alert rules when an evaluator is active, then notifies
    /// [onEvent] if the event is new or updated.
    suspend fun handleRoomFrame(text: String, box: BoxLink, caughtUp: Boolean): ServerEventIngestResult? {
        val activeStore = store ?: return null
        val (envelope, rawJson) = ServerInboxParser.parseRoomFrame(text) ?: return null
        val origin = envelope.resolvedOrigin(box.url)
        val ingested = activeStore.ingestLiveServerEvent(
            envelope = envelope,
            origin = origin,
            rawJson = rawJson,
            advanceCursor = caughtUp,
            receivedAtMs = nowMs(),
        )
        val result = evaluateIfNeeded(activeStore, ingested, box.shortName)
        if (result.isFresh) {
            onEvent?.invoke(result)
        }
        return result
    }

    /// Evaluates any logged events still in [ServerEventVerdict.PENDING] verdict.
    suspend fun evaluatePendingEvents(limit: Int = 50): Int {
        val activeStore = store ?: return 0
        val activeEvaluator = evaluator ?: return 0
        val pending = activeStore.serverEvents(verdict = ServerEventVerdict.PENDING, limit = limit)
        var evaluated = 0
        for (event in pending) {
            val title = serverTitle(event.origin)
            val outcome = activeEvaluator.evaluate(event, title)
            if (outcome.verdict != ServerEventVerdict.PENDING) {
                activeStore.updateServerEventVerdict(
                    origin = event.origin,
                    id = event.id,
                    verdict = outcome.verdict,
                    reason = outcome.reason,
                )
                evaluated++
            }
        }
        return evaluated
    }

    /// Interaction hook: records user interaction on `(origin, id)` in SQLite
    /// immediately, promotes the event into the user's graph DB (`ServerAlert`)
    /// storing `graph_ref_id` back on `server_event`, and for `WANTED`/`NOISY`
    /// feedback appends/updates the matching `Personal` -> `Server Alerts`
    /// Concept page so the local filter learns from the user.
    suspend fun recordInteraction(
        origin: String,
        id: String,
        interaction: ServerEventInteraction,
        atMs: Long = nowMs(),
        note: String? = null,
        serverTitleOverride: String? = null,
        promoterOverride: ServerEventGraphPromoter? = null,
        ruleStoreOverride: ServerAlertRuleStore? = null,
    ): ServerEvent? {
        val activeStore = store ?: return null
        var event = activeStore.recordServerEventInteraction(origin, id, interaction, atMs) ?: return null
        val activePromoter = promoterOverride ?: promoter
        if (activePromoter != null) {
            val refId = activePromoter.promote(event, interaction, atMs)
            activeStore.setServerEventGraphRef(event.origin, event.id, refId)
            event = event.copy(graphRefId = refId)
        }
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
        activeStore.updateServerEventVerdict(
            origin = result.event.origin,
            id = result.event.id,
            verdict = outcome.verdict,
            reason = outcome.reason,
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

    /// Promotes any interacted events that do not yet have a `graph_ref_id`.
    suspend fun promotePendingInteractions(
        promoterOverride: ServerEventGraphPromoter? = null,
        limit: Int = 50,
    ): Int {
        val activeStore = store ?: return 0
        val activePromoter = promoterOverride ?: promoter ?: return 0
        val pending = activeStore.unpromotedInteractedServerEvents(limit)
        var promoted = 0
        for (event in pending) {
            val interaction = when (event.userFeedback) {
                ServerEventFeedback.WANTED -> ServerEventInteraction.WANTED
                ServerEventFeedback.NOISY -> ServerEventInteraction.NOISY
                null -> ServerEventInteraction.OPENED
            }
            val atMs = event.interactedAtMs ?: nowMs()
            val refId = runCatching { activePromoter.promote(event, interaction, atMs) }.getOrNull() ?: continue
            activeStore.setServerEventGraphRef(event.origin, event.id, refId)
            promoted++
        }
        return promoted
    }

    private suspend fun runLoop(url: String) {
        var backoffMs = INITIAL_BACKOFF_MS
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
                val fresh = runCatching { renewLink?.invoke(url) }.getOrNull()
                if (fresh != null) {
                    synchronized(this) { currentLinks[url] = fresh }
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
    }
}
