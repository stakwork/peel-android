package com.sphinx.peel.engine

import java.net.URLEncoder
import java.time.Instant
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONObject

// Graph-native `ServerEventStore` abstraction and implementations (ported from
// `peel`'s `Sources/PeelCore/ServerEventStore.swift`):
// - [StrutServerEventStore]: writes, reads, and updates `StrutMessage` nodes in
//   the user's personal Strut (e.g. Peel Home Strut when linked).
// - [LiveServerEventStore]: zero-SQLite in-memory fallback reading live from
//   each linked Stadeum server's graph-native `GET /inbox?full=1` when no
//   personal Strut is connected (`d1 = a`).
// - [ServerInboxCursorStore]: lightweight per-origin catch-up cursor store
//   backed by device-local preferences (`device.server_inbox_cursor`) instead
//   of SQLite alert tables.

// MARK: - Cursor Store

/// Per-origin `GET /inbox/changes` catch-up cursor store (device-local).
interface ServerInboxCursorStore {
    fun serverInboxCursor(origin: String): String?
    fun setServerInboxCursor(origin: String, cursor: String, atMs: Long = System.currentTimeMillis())
}

/// Thread-safe in-memory cursor store for tests or ephemeral sessions.
class InMemoryServerInboxCursorStore : ServerInboxCursorStore {
    private val cursors = LinkedHashMap<String, String>()

    @Synchronized
    override fun serverInboxCursor(origin: String): String? =
        cursors[InboxEnvelope.normalizeOrigin(origin)]

    @Synchronized
    override fun setServerInboxCursor(origin: String, cursor: String, atMs: Long) {
        cursors[InboxEnvelope.normalizeOrigin(origin)] = cursor
    }
}

// MARK: - ServerEventStore Contract

/// Persistent or live-fallback store for ingested Stadeum server alerts.
interface ServerEventStore {
    suspend fun ingest(
        envelope: InboxEnvelope,
        origin: String,
        rawJson: String,
        receivedAtMs: Long = System.currentTimeMillis(),
    ): ServerEventIngestResult

    suspend fun event(origin: String, id: String): ServerEvent?

    suspend fun events(
        origin: String? = null,
        verdict: ServerEventVerdict? = null,
        includeArchived: Boolean = false,
        limit: Int = 100,
    ): List<ServerEvent>

    suspend fun summary(origin: String, sinceMs: Long): ServerEventCounts

    suspend fun summaries(sinceMs: Long): Map<String, ServerEventCounts>

    suspend fun updateVerdict(
        origin: String,
        id: String,
        verdict: ServerEventVerdict,
        reason: String? = null,
        deliveredVia: String? = null,
    )

    suspend fun setDeliveredVia(origin: String, id: String, deliveredVia: String)

    suspend fun recordInteraction(
        origin: String,
        id: String,
        interaction: ServerEventInteraction,
        atMs: Long = System.currentTimeMillis(),
    ): ServerEvent?

    suspend fun archivableSilentEvents(
        olderThanDays: Int = ServerEventRetention.DEFAULT_SILENT_RETENTION_DAYS,
        nowMs: Long = System.currentTimeMillis(),
    ): List<ServerEvent>

    suspend fun archiveSilentEvents(
        olderThanDays: Int = ServerEventRetention.DEFAULT_SILENT_RETENTION_DAYS,
        nowMs: Long = System.currentTimeMillis(),
    ): Int
}

// MARK: - Strut Personal Graph Client Seam

/// Minimal HTTP seam over a personal Strut server's `deliver` step,
/// `GET /inbox?full=1`, and `PATCH /inbox/:id` endpoints so
/// [StrutServerEventStore] can be unit-tested cleanly.
interface StrutServerEventClient {
    suspend fun deliver(input: JSONObject): JSONObject
    suspend fun listMessages(
        origin: String? = null,
        status: String? = null,
        limit: Int = 200,
        beforeSeq: Long? = null,
    ): List<JSONObject>

    suspend fun patchMessage(id: String, patch: JSONObject): JSONObject
}

/// Production [StrutServerEventClient] talking to the user's personal Strut
/// server (e.g. Peel Home) over OkHttp.
class OkHttpStrutServerEventClient(
    private val baseUrl: String,
    private val bearerToken: String,
    private val actor: String? = null,
    private val client: OkHttpClient = defaultClient,
) : StrutServerEventClient {
    private fun Request.Builder.withAuth(): Request.Builder {
        header("Authorization", "Bearer $bearerToken")
        if (!actor.isNullOrEmpty()) {
            header("x-strut-actor", actor)
        }
        return this
    }

    override suspend fun deliver(input: JSONObject): JSONObject = withContext(Dispatchers.IO) {
        val normalizedBase = baseUrl.trimEnd('/')
        val bodyJson = JSONObject()
            .put("input", input)
            .put("config", "{{ input }}")
            .toString()
        val request = Request.Builder()
            .url("$normalizedBase/steps/deliver/run")
            .withAuth()
            .post(bodyJson.toRequestBody(JSON_MEDIA_TYPE))
            .build()
        client.newCall(request).execute().use { response ->
            val raw = response.body?.string().orEmpty()
            checkStatus(response.code, raw)
            val parsed = JSONObject(raw)
            if (parsed.optString("status") != "success") {
                val msg = parsed.optJSONObject("error")?.optString("message").orEmpty()
                throw ServerInboxException.HttpStatus(response.code, msg.ifEmpty { "deliver step failed" })
            }
            parsed.optJSONObject("output")
                ?: throw ServerInboxException.InvalidPayload("deliver step returned no output")
        }
    }

    override suspend fun listMessages(
        origin: String?,
        status: String?,
        limit: Int,
        beforeSeq: Long?,
    ): List<JSONObject> = withContext(Dispatchers.IO) {
        val normalizedBase = baseUrl.trimEnd('/')
        val clamped = limit.coerceIn(1, 200)
        val query = buildString {
            append("full=1&limit=").append(clamped)
            if (!origin.isNullOrEmpty()) {
                append("&origin=").append(URLEncoder.encode(InboxEnvelope.normalizeOrigin(origin), "UTF-8"))
            }
            if (!status.isNullOrEmpty()) {
                append("&status=").append(URLEncoder.encode(status, "UTF-8"))
            }
            if (beforeSeq != null && beforeSeq > 0L) {
                append("&before=").append(beforeSeq)
            }
        }
        val request = Request.Builder()
            .url("$normalizedBase/inbox?$query")
            .withAuth()
            .get()
            .build()
        client.newCall(request).execute().use { response ->
            val raw = response.body?.string().orEmpty()
            checkStatus(response.code, raw)
            val parsed = runCatching { JSONObject(raw) }.getOrNull()
                ?: throw ServerInboxException.InvalidPayload("invalid JSON")
            val arr = parsed.optJSONArray("messages")
                ?: throw ServerInboxException.InvalidPayload("missing messages array")
            val list = ArrayList<JSONObject>(arr.length())
            for (i in 0 until arr.length()) {
                arr.optJSONObject(i)?.let { list += it }
            }
            list
        }
    }

    override suspend fun patchMessage(id: String, patch: JSONObject): JSONObject = withContext(Dispatchers.IO) {
        val normalizedBase = baseUrl.trimEnd('/')
        val encodedId = URLEncoder.encode(id, "UTF-8")
        val request = Request.Builder()
            .url("$normalizedBase/inbox/$encodedId")
            .withAuth()
            .patch(patch.toString().toRequestBody(JSON_MEDIA_TYPE))
            .build()
        client.newCall(request).execute().use { response ->
            val raw = response.body?.string().orEmpty()
            checkStatus(response.code, raw)
            val parsed = runCatching { JSONObject(raw) }.getOrNull() ?: JSONObject()
            parsed.optJSONObject("message") ?: parsed
        }
    }

    private fun checkStatus(code: Int, body: String) {
        when (code) {
            in 200..299 -> return
            401 -> throw ServerInboxException.Unauthorized()
            403 -> throw ServerInboxException.Forbidden(extractError(body))
            else -> throw ServerInboxException.HttpStatus(code, extractError(body))
        }
    }

    companion object {
        private val JSON_MEDIA_TYPE = "application/json; charset=utf-8".toMediaType()
        private fun extractError(body: String): String? =
            runCatching { JSONObject(body).optString("error").takeIf { it.isNotEmpty() } }.getOrNull()

        private val defaultClient: OkHttpClient by lazy {
            OkHttpClient.Builder()
                .followRedirects(false)
                .followSslRedirects(false)
                .connectTimeout(15, TimeUnit.SECONDS)
                .readTimeout(30, TimeUnit.SECONDS)
                .build()
        }
    }
}

// MARK: - Graph-Backed Personal Strut Store

/// Graph-backed [ServerEventStore] storing ingested Stadeum alerts as
/// `StrutMessage` nodes in the user's personal Strut graph (e.g. Peel Home).
///
/// - Upserts with `origin`, `originId`, and `dedupeKey: "remote:<origin>:<id>"`
///   (latest state only, no revision table per `d2 = a`).
/// - Stores local filter `verdict`, `verdictReason`, `deliveredVia`,
///   `userFeedback`, `interactedAt`, `remoteSeq`, and `rawEnvelope` in
///   `StrutMessage.meta`.
/// - Updates the existing `StrutMessage` node directly on user interactions
///   (`readAt`, `resolvedAt`, `status`, `meta`) — no separate `ServerAlert` node.
/// - Archives silent un-interacted alerts older than 30 days by setting
///   `status = "archived"` in place.
class StrutServerEventStore(
    private val client: StrutServerEventClient,
    private val actor: String? = null,
) : ServerEventStore {
    constructor(
        baseUrl: String,
        bearerToken: String,
        actor: String? = null,
    ) : this(OkHttpStrutServerEventClient(baseUrl, bearerToken, actor), actor)

    private val mutex = Mutex()
    private val cache = LinkedHashMap<String, ServerEvent>()
    private val hydratedOrigins = HashSet<String>()
    private var hydratedAll = false

    override suspend fun ingest(
        envelope: InboxEnvelope,
        origin: String,
        rawJson: String,
        receivedAtMs: Long,
    ): ServerEventIngestResult {
        val normalizedOrigin = InboxEnvelope.normalizeOrigin(origin)
        hydrateIfNeeded(normalizedOrigin)
        val key = "$normalizedOrigin#${envelope.id}"
        val existing = mutex.withLock { cache[key] }

        // Idempotent on duplicate or older (origin, id, seq).
        if (existing != null && envelope.seq <= existing.seq) {
            return ServerEventIngestResult(event = existing, created = false, updated = false)
        }

        val isoReceived = ServerEventMapping.isoString(receivedAtMs)
        val meta = JSONObject()
            .put("remoteSeq", envelope.seq)
            .put("severity", envelope.severity)
            .put("verdict", ServerEventVerdict.PENDING.raw)
            .put("verdictReason", JSONObject.NULL)
            .put("receivedAt", isoReceived)
            .put("rawEnvelope", rawJson)
        if (!envelope.dedupeKey.isNullOrEmpty()) {
            meta.put("remoteDedupeKey", envelope.dedupeKey)
        }
        if (!envelope.sender.isNullOrEmpty()) {
            meta.put("remoteSender", envelope.sender)
        }

        val deliverInput = JSONObject()
            .put("title", envelope.title)
            .put("kind", envelope.kind)
            .put("severity", ServerEventMapping.validWireSeverity(envelope.severity))
            .put("dedupeKey", ServerEvent.remoteDedupeKey(normalizedOrigin, envelope.id))
            .put("origin", normalizedOrigin)
            .put("originId", envelope.id)
            .put("status", "open")
            .put("meta", meta)
        if (!actor.isNullOrEmpty()) {
            deliverInput.put("to", actor)
        }
        if (!envelope.summary.isNullOrEmpty()) {
            deliverInput.put("summary", envelope.summary)
        }
        if (!envelope.pointerJson.isNullOrEmpty()) {
            runCatching { JSONObject(envelope.pointerJson) }.getOrNull()?.let {
                deliverInput.put("pointer", it)
            }
        }

        val output = client.deliver(deliverInput)
        val refId = output.optString("id").takeIf { !output.isNull("id") && it.isNotEmpty() }
            ?: output.optJSONObject("message")?.optString("id")?.takeIf { it.isNotEmpty() }
            ?: existing?.graphRefId
        val createdFlag = if (output.has("created")) output.optBoolean("created", existing == null) else existing == null

        val event = ServerEvent(
            origin = normalizedOrigin,
            id = envelope.id,
            dedupeKey = envelope.dedupeKey,
            seq = envelope.seq,
            kind = envelope.kind,
            severity = envelope.severity,
            title = envelope.title,
            summary = envelope.summary,
            rawJson = rawJson,
            receivedAtMs = receivedAtMs,
            verdict = ServerEventVerdict.PENDING,
            verdictReason = null,
            deliveredVia = existing?.deliveredVia,
            userFeedback = existing?.userFeedback,
            interactedAtMs = existing?.interactedAtMs,
            graphRefId = refId,
            status = "open",
            readAtMs = existing?.readAtMs,
            resolvedAtMs = existing?.resolvedAtMs,
        )
        mutex.withLock { cache[key] = event }
        val created = existing == null && createdFlag
        return ServerEventIngestResult(event = event, created = created, updated = !created)
    }

    override suspend fun event(origin: String, id: String): ServerEvent? {
        val normalizedOrigin = InboxEnvelope.normalizeOrigin(origin)
        val key = "$normalizedOrigin#$id"
        mutex.withLock { cache[key] }?.let { return it }
        refresh(origin = normalizedOrigin, limit = 200)
        return mutex.withLock { cache[key] }
    }

    override suspend fun events(
        origin: String?,
        verdict: ServerEventVerdict?,
        includeArchived: Boolean,
        limit: Int,
    ): List<ServerEvent> {
        val normalizedOrigin = origin?.let { InboxEnvelope.normalizeOrigin(it) }
        try {
            refresh(origin = normalizedOrigin, limit = maxOf(limit, 200))
        } catch (e: Exception) {
            val isEmpty = mutex.withLock { cache.isEmpty() }
            if (isEmpty) throw e
        }
        val snapshot = mutex.withLock { cache.values.toList() }
        return ServerEventMapping.filterAndSort(
            all = snapshot,
            origin = normalizedOrigin,
            verdict = verdict,
            includeArchived = includeArchived,
            limit = limit,
        )
    }

    override suspend fun summary(origin: String, sinceMs: Long): ServerEventCounts {
        val normalizedOrigin = InboxEnvelope.normalizeOrigin(origin)
        val list = events(origin = normalizedOrigin, verdict = null, includeArchived = false, limit = 200)
        return ServerEventMapping.counts(list, sinceMs)
    }

    override suspend fun summaries(sinceMs: Long): Map<String, ServerEventCounts> {
        val list = events(origin = null, verdict = null, includeArchived = false, limit = 200)
        return ServerEventMapping.groupedCounts(list, sinceMs)
    }

    override suspend fun updateVerdict(
        origin: String,
        id: String,
        verdict: ServerEventVerdict,
        reason: String?,
        deliveredVia: String?,
    ) {
        val current = event(origin, id) ?: return
        val meta = JSONObject()
            .put("verdict", verdict.raw)
            .put("verdictReason", reason ?: JSONObject.NULL)
        if (deliveredVia != null) {
            meta.put("deliveredVia", deliveredVia)
        }
        if (!current.graphRefId.isNullOrEmpty()) {
            client.patchMessage(current.graphRefId, JSONObject().put("meta", meta))
        }
        val updated = current.copy(
            verdict = verdict,
            verdictReason = reason,
            deliveredVia = deliveredVia ?: current.deliveredVia,
        )
        mutex.withLock { cache[updated.storageKey] = updated }
    }

    override suspend fun setDeliveredVia(origin: String, id: String, deliveredVia: String) {
        val current = event(origin, id) ?: return
        if (!current.graphRefId.isNullOrEmpty()) {
            client.patchMessage(
                current.graphRefId,
                JSONObject().put("meta", JSONObject().put("deliveredVia", deliveredVia)),
            )
        }
        val updated = current.copy(deliveredVia = deliveredVia)
        mutex.withLock { cache[updated.storageKey] = updated }
    }

    override suspend fun recordInteraction(
        origin: String,
        id: String,
        interaction: ServerEventInteraction,
        atMs: Long,
    ): ServerEvent? {
        val current = event(origin, id) ?: return null
        val isoAt = ServerEventMapping.isoString(atMs)
        val patch = ServerEventMapping.interactionPatch(interaction, isoAt)
        if (!current.graphRefId.isNullOrEmpty()) {
            client.patchMessage(current.graphRefId, patch)
        }
        val updated = ServerEventMapping.applyInteraction(interaction, atMs, current)
        mutex.withLock { cache[updated.storageKey] = updated }
        return updated
    }

    override suspend fun archivableSilentEvents(
        olderThanDays: Int,
        nowMs: Long,
    ): List<ServerEvent> {
        val cutoff = ServerEventRetention.cutoffMs(olderThanDays, nowMs) ?: return emptyList()
        val all = events(origin = null, verdict = ServerEventVerdict.SILENT, includeArchived = false, limit = 200)
        return all
            .filter {
                it.verdict == ServerEventVerdict.SILENT &&
                    it.interactedAtMs == null &&
                    it.status != "archived" &&
                    it.receivedAtMs < cutoff
            }
            .sortedBy { it.receivedAtMs }
    }

    override suspend fun archiveSilentEvents(
        olderThanDays: Int,
        nowMs: Long,
    ): Int {
        val eligible = archivableSilentEvents(olderThanDays, nowMs)
        var archived = 0
        for (item in eligible) {
            if (!item.graphRefId.isNullOrEmpty()) {
                client.patchMessage(item.graphRefId, JSONObject().put("status", "archived"))
            }
            val updated = item.copy(status = "archived")
            mutex.withLock { cache[updated.storageKey] = updated }
            archived++
        }
        return archived
    }

    private suspend fun hydrateIfNeeded(origin: String) {
        val needsHydrate = mutex.withLock { !hydratedAll && origin !in hydratedOrigins }
        if (!needsHydrate) return
        runCatching { refresh(origin = origin, limit = 200) }
    }

    private suspend fun refresh(origin: String?, limit: Int) {
        val records = client.listMessages(origin = origin, status = null, limit = limit, beforeSeq = null)
        mutex.withLock {
            for (record in records) {
                ServerEventMapping.serverEventFromMessageRecord(record, fallbackOrigin = null)?.let { event ->
                    cache[event.storageKey] = event
                }
            }
            if (origin != null) {
                hydratedOrigins += origin
            } else {
                hydratedAll = true
            }
        }
    }
}

// MARK: - Live In-Memory Fallback Store (`d1 = a`)

/// Zero-SQLite in-memory [ServerEventStore] used when no personal Strut is
/// connected (e.g. standalone Peel Android without Peel Home). Reads live from
/// each linked Stadeum server's graph-native `GET /inbox?full=1` when a
/// transport and links provider are supplied, keeping alert state strictly in
/// memory and sending best-effort `PATCH /inbox/:id` on user interactions.
class LiveServerEventStore(
    private val transport: ServerInboxTransport? = null,
    private val linksProvider: (() -> List<BoxLink>)? = null,
) : ServerEventStore {
    private val mutex = Mutex()
    private val store = LinkedHashMap<String, ServerEvent>()

    override suspend fun ingest(
        envelope: InboxEnvelope,
        origin: String,
        rawJson: String,
        receivedAtMs: Long,
    ): ServerEventIngestResult = mutex.withLock {
        val normalizedOrigin = InboxEnvelope.normalizeOrigin(origin)
        val key = "$normalizedOrigin#${envelope.id}"
        val existing = store[key]
        if (existing != null) {
            if (envelope.seq <= existing.seq) {
                return@withLock ServerEventIngestResult(event = existing, created = false, updated = false)
            }
            val updated = ServerEvent(
                origin = normalizedOrigin,
                id = envelope.id,
                dedupeKey = envelope.dedupeKey,
                seq = envelope.seq,
                kind = envelope.kind,
                severity = envelope.severity,
                title = envelope.title,
                summary = envelope.summary,
                rawJson = rawJson,
                receivedAtMs = receivedAtMs,
                verdict = ServerEventVerdict.PENDING,
                verdictReason = null,
                deliveredVia = existing.deliveredVia,
                userFeedback = existing.userFeedback,
                interactedAtMs = existing.interactedAtMs,
                graphRefId = existing.graphRefId,
                status = "open",
                readAtMs = existing.readAtMs,
                resolvedAtMs = existing.resolvedAtMs,
            )
            store[key] = updated
            return@withLock ServerEventIngestResult(event = updated, created = false, updated = true)
        }
        val created = ServerEvent(
            origin = normalizedOrigin,
            id = envelope.id,
            dedupeKey = envelope.dedupeKey,
            seq = envelope.seq,
            kind = envelope.kind,
            severity = envelope.severity,
            title = envelope.title,
            summary = envelope.summary,
            rawJson = rawJson,
            receivedAtMs = receivedAtMs,
            verdict = ServerEventVerdict.PENDING,
            status = "open",
        )
        store[key] = created
        ServerEventIngestResult(event = created, created = true, updated = false)
    }

    override suspend fun event(origin: String, id: String): ServerEvent? = mutex.withLock {
        val normalizedOrigin = InboxEnvelope.normalizeOrigin(origin)
        store["$normalizedOrigin#$id"]
    }

    override suspend fun events(
        origin: String?,
        verdict: ServerEventVerdict?,
        includeArchived: Boolean,
        limit: Int,
    ): List<ServerEvent> {
        refreshLiveFromServers(origin, limit)
        val snapshot = mutex.withLock { store.values.toList() }
        return ServerEventMapping.filterAndSort(
            all = snapshot,
            origin = origin,
            verdict = verdict,
            includeArchived = includeArchived,
            limit = limit,
        )
    }

    override suspend fun summary(origin: String, sinceMs: Long): ServerEventCounts {
        val normalizedOrigin = InboxEnvelope.normalizeOrigin(origin)
        val list = events(origin = normalizedOrigin, verdict = null, includeArchived = false, limit = 200)
        return ServerEventMapping.counts(list, sinceMs)
    }

    override suspend fun summaries(sinceMs: Long): Map<String, ServerEventCounts> {
        val list = events(origin = null, verdict = null, includeArchived = false, limit = 200)
        return ServerEventMapping.groupedCounts(list, sinceMs)
    }

    override suspend fun updateVerdict(
        origin: String,
        id: String,
        verdict: ServerEventVerdict,
        reason: String?,
        deliveredVia: String?,
    ) {
        mutex.withLock {
            val key = "${InboxEnvelope.normalizeOrigin(origin)}#$id"
            val current = store[key] ?: return
            store[key] = current.copy(
                verdict = verdict,
                verdictReason = reason,
                deliveredVia = deliveredVia ?: current.deliveredVia,
            )
        }
    }

    override suspend fun setDeliveredVia(origin: String, id: String, deliveredVia: String) {
        mutex.withLock {
            val key = "${InboxEnvelope.normalizeOrigin(origin)}#$id"
            val current = store[key] ?: return
            store[key] = current.copy(deliveredVia = deliveredVia)
        }
    }

    override suspend fun recordInteraction(
        origin: String,
        id: String,
        interaction: ServerEventInteraction,
        atMs: Long,
    ): ServerEvent? {
        val normalizedOrigin = InboxEnvelope.normalizeOrigin(origin)
        val key = "$normalizedOrigin#$id"
        val updated = mutex.withLock {
            val current = store[key] ?: return null
            val next = ServerEventMapping.applyInteraction(interaction, atMs, current)
            store[key] = next
            next
        }

        // Best-effort PATCH back to the origin Stadeum server's graph-native /inbox/:id.
        val activeTransport = transport
        val box = matchingBox(normalizedOrigin)
        if (activeTransport != null && box != null) {
            val isoAt = ServerEventMapping.isoString(atMs)
            val patch = ServerEventMapping.interactionPatch(interaction, isoAt)
            runCatching { activeTransport.patchInboxMessage(box, id, patch) }
        }
        return updated
    }

    override suspend fun archivableSilentEvents(
        olderThanDays: Int,
        nowMs: Long,
    ): List<ServerEvent> {
        val cutoff = ServerEventRetention.cutoffMs(olderThanDays, nowMs) ?: return emptyList()
        return mutex.withLock {
            store.values
                .filter {
                    it.verdict == ServerEventVerdict.SILENT &&
                        it.interactedAtMs == null &&
                        it.status != "archived" &&
                        it.receivedAtMs < cutoff
                }
                .sortedBy { it.receivedAtMs }
        }
    }

    override suspend fun archiveSilentEvents(
        olderThanDays: Int,
        nowMs: Long,
    ): Int {
        val eligible = archivableSilentEvents(olderThanDays, nowMs)
        mutex.withLock {
            for (item in eligible) {
                store[item.storageKey] = item.copy(status = "archived")
            }
        }
        return eligible.size
    }

    private fun matchingBox(normalizedOrigin: String): BoxLink? {
        val links = linksProvider?.invoke() ?: return null
        return links.firstOrNull { InboxEnvelope.normalizeOrigin(it.url) == normalizedOrigin }
    }

    private suspend fun refreshLiveFromServers(origin: String?, limit: Int) {
        val activeTransport = transport ?: return
        val links = linksProvider?.invoke().orEmpty()
        if (links.isEmpty()) return
        val normalizedFilter = origin?.let { InboxEnvelope.normalizeOrigin(it) }
        for (box in links) {
            val boxOrigin = InboxEnvelope.normalizeOrigin(box.url)
            if (normalizedFilter != null && boxOrigin != normalizedFilter) continue
            val body = runCatching { activeTransport.fetchInbox(box, maxOf(limit, 100)) }.getOrNull() ?: continue
            val messages = runCatching { JSONObject(body).optJSONArray("messages") }.getOrNull() ?: continue
            mutex.withLock {
                for (i in 0 until messages.length()) {
                    val record = messages.optJSONObject(i) ?: continue
                    val liveEvent = ServerEventMapping.serverEventFromMessageRecord(
                        record = record,
                        fallbackOrigin = boxOrigin,
                    ) ?: continue
                    val key = liveEvent.storageKey
                    val existing = store[key]
                    if (existing != null && existing.seq >= liveEvent.seq) continue
                    if (existing != null) {
                        // Preserve any local verdict/delivery/interaction metadata when remote seq advances.
                        store[key] = liveEvent.copy(
                            verdict = if (liveEvent.verdict == ServerEventVerdict.PENDING && existing.verdict != ServerEventVerdict.PENDING) {
                                existing.verdict
                            } else {
                                liveEvent.verdict
                            },
                            verdictReason = if (liveEvent.verdict == ServerEventVerdict.PENDING && existing.verdict != ServerEventVerdict.PENDING) {
                                existing.verdictReason
                            } else {
                                liveEvent.verdictReason
                            },
                            deliveredVia = liveEvent.deliveredVia ?: existing.deliveredVia,
                            userFeedback = liveEvent.userFeedback ?: existing.userFeedback,
                            interactedAtMs = liveEvent.interactedAtMs ?: existing.interactedAtMs,
                        )
                    } else {
                        store[key] = liveEvent
                    }
                }
            }
        }
    }
}

// MARK: - StrutMessage <-> ServerEvent Mapping Helpers

internal object ServerEventMapping {
    private val validSeverities = setOf("info", "normal", "high", "urgent")

    fun validWireSeverity(raw: String): String =
        if (raw in validSeverities) raw else "normal"

    fun isoString(epochMs: Long): String = Instant.ofEpochMilli(epochMs).toString()

    fun parseIsoMs(raw: String?): Long? {
        if (raw.isNullOrBlank()) return null
        return runCatching { Instant.parse(raw.trim()).toEpochMilli() }.getOrNull()
    }

    fun interactionPatch(interaction: ServerEventInteraction, isoAt: String): JSONObject {
        val meta = JSONObject()
            .put("interactedAt", isoAt)
            .put("lastInteraction", interaction.raw)
        interaction.feedback?.let { meta.put("userFeedback", it.raw) }

        val patch = JSONObject()
            .put("readAt", isoAt)
            .put("meta", meta)
        when (interaction) {
            ServerEventInteraction.APPROVED,
            ServerEventInteraction.REJECTED,
            ServerEventInteraction.REPLIED,
            ServerEventInteraction.NOISY,
            -> {
                patch.put("resolvedAt", isoAt)
                patch.put("status", "done")
            }
            ServerEventInteraction.SNOOZED -> {
                patch.put("status", "snoozed")
            }
            ServerEventInteraction.OPENED,
            ServerEventInteraction.WANTED,
            ServerEventInteraction.ASKED_PEEL,
            -> {}
        }
        return patch
    }

    fun applyInteraction(
        interaction: ServerEventInteraction,
        atMs: Long,
        event: ServerEvent,
    ): ServerEvent {
        var next = event.copy(
            interactedAtMs = atMs,
            readAtMs = atMs,
            userFeedback = interaction.feedback ?: event.userFeedback,
        )
        when (interaction) {
            ServerEventInteraction.APPROVED,
            ServerEventInteraction.REJECTED,
            ServerEventInteraction.REPLIED,
            ServerEventInteraction.NOISY,
            -> {
                next = next.copy(resolvedAtMs = atMs, status = "done")
            }
            ServerEventInteraction.SNOOZED -> {
                next = next.copy(status = "snoozed")
            }
            ServerEventInteraction.OPENED,
            ServerEventInteraction.WANTED,
            ServerEventInteraction.ASKED_PEEL,
            -> {}
        }
        return next
    }

    fun serverEventFromMessageRecord(
        record: JSONObject,
        fallbackOrigin: String? = null,
    ): ServerEvent? {
        val nodeId = record.optString("id").takeIf { !record.isNull("id") && it.isNotEmpty() } ?: return null
        val meta = record.optJSONObject("meta") ?: JSONObject()
        val rawOrigin = record.optString("origin").takeIf { !record.isNull("origin") && it.isNotEmpty() }
            ?: fallbackOrigin
            ?: ""
        val origin = InboxEnvelope.normalizeOrigin(rawOrigin)
        if (origin.isEmpty()) return null

        // Remote alert id is stored in `originId` on the personal Strut graph,
        // or equals `id` when read directly from the origin Stadeum server.
        val remoteId = record.optString("originId").takeIf { !record.isNull("originId") && it.isNotEmpty() } ?: nodeId
        val seq = when {
            meta.has("remoteSeq") && !meta.isNull("remoteSeq") -> meta.optLong("remoteSeq", 0L)
            record.has("seq") && !record.isNull("seq") -> record.optLong("seq", 0L)
            else -> 0L
        }
        val kind = record.optString("kind").takeIf { !record.isNull("kind") && it.isNotEmpty() } ?: "alert"
        val severity = meta.optString("severity").takeIf { !meta.isNull("severity") && it.isNotEmpty() }
            ?: record.optString("severity").takeIf { !record.isNull("severity") && it.isNotEmpty() }
            ?: "normal"
        val title = record.optString("title").takeIf { !record.isNull("title") } ?: ""
        val summary = record.optString("summary").takeIf { !record.isNull("summary") && it.isNotEmpty() }
        val dedupeKey = meta.optString("remoteDedupeKey").takeIf { !meta.isNull("remoteDedupeKey") && it.isNotEmpty() }
            ?: record.optString("dedupeKey").takeIf { !record.isNull("dedupeKey") && it.isNotEmpty() }
        val rawJson = meta.optString("rawEnvelope").takeIf { !meta.isNull("rawEnvelope") && it.isNotEmpty() }
            ?: record.toString()
        val receivedAtMs = parseIsoMs(meta.optString("receivedAt").takeIf { !meta.isNull("receivedAt") })
            ?: parseIsoMs(record.optString("updatedAt").takeIf { !record.isNull("updatedAt") })
            ?: parseIsoMs(record.optString("createdAt").takeIf { !record.isNull("createdAt") })
            ?: System.currentTimeMillis()
        val verdict = ServerEventVerdict.fromRaw(meta.optString("verdict").takeIf { !meta.isNull("verdict") && it.isNotEmpty() })
        val verdictReason = meta.optString("verdictReason").takeIf { !meta.isNull("verdictReason") && it.isNotEmpty() }
        val deliveredVia = meta.optString("deliveredVia").takeIf { !meta.isNull("deliveredVia") && it.isNotEmpty() }
        val userFeedback = ServerEventFeedback.fromRaw(
            meta.optString("userFeedback").takeIf { !meta.isNull("userFeedback") && it.isNotEmpty() },
        )
        val interactedAtMs = parseIsoMs(meta.optString("interactedAt").takeIf { !meta.isNull("interactedAt") })
        val status = record.optString("status").takeIf { !record.isNull("status") && it.isNotEmpty() } ?: "open"
        val readAtMs = parseIsoMs(record.optString("readAt").takeIf { !record.isNull("readAt") })
        val resolvedAtMs = parseIsoMs(record.optString("resolvedAt").takeIf { !record.isNull("resolvedAt") })

        // graphRefId is the personal Strut `StrutMessage.ref_id` (null when read live
        // from an origin Stadeum server with no personal Strut).
        val graphRefId = if (fallbackOrigin == null) nodeId else null

        return ServerEvent(
            origin = origin,
            id = remoteId,
            dedupeKey = dedupeKey,
            seq = seq,
            kind = kind,
            severity = severity,
            title = title,
            summary = summary,
            rawJson = rawJson,
            receivedAtMs = receivedAtMs,
            verdict = verdict,
            verdictReason = verdictReason,
            deliveredVia = deliveredVia,
            userFeedback = userFeedback,
            interactedAtMs = interactedAtMs,
            graphRefId = graphRefId,
            status = status,
            readAtMs = readAtMs,
            resolvedAtMs = resolvedAtMs,
        )
    }

    fun filterAndSort(
        all: List<ServerEvent>,
        origin: String?,
        verdict: ServerEventVerdict?,
        includeArchived: Boolean,
        limit: Int,
    ): List<ServerEvent> {
        val normalizedOrigin = origin?.let { InboxEnvelope.normalizeOrigin(it) }
        return all
            .asSequence()
            .filter { includeArchived || it.status != "archived" }
            .filter { normalizedOrigin == null || it.origin == normalizedOrigin }
            .filter { verdict == null || it.verdict == verdict }
            .sortedWith(compareByDescending<ServerEvent> { it.receivedAtMs }.thenByDescending { it.seq })
            .take(maxOf(1, limit))
            .toList()
    }

    fun counts(events: List<ServerEvent>, sinceMs: Long): ServerEventCounts {
        var allowedToday = 0
        var silentSaved = 0
        for (event in events) {
            if (event.receivedAtMs >= sinceMs && (event.verdict == ServerEventVerdict.ALERT || event.verdict == ServerEventVerdict.URGENT)) {
                allowedToday++
            }
            if (event.verdict == ServerEventVerdict.SILENT) {
                silentSaved++
            }
        }
        return ServerEventCounts(
            allowedToday = allowedToday,
            totalSaved = events.size,
            silentSaved = silentSaved,
        )
    }

    fun groupedCounts(events: List<ServerEvent>, sinceMs: Long): Map<String, ServerEventCounts> =
        events.groupBy { it.origin }.mapValues { (_, list) -> counts(list, sinceMs) }
}
