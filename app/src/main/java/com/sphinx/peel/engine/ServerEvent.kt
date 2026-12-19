package com.sphinx.peel.engine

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
import org.json.JSONArray
import org.json.JSONObject

// Stadeum server alert inbox models (work item `peel-storage`; ported from
// `peel`'s `Sources/PeelCore/ServerEvent.swift` and `Sources/PeelAgent/ServerEventPromoter.swift`).
// Pure JVM logic — no Android SDK dependency.

/// Severity of an inbound server alert, matching Strut's `INBOX_SEVERITIES`.
enum class ServerEventSeverity(val raw: String) {
    INFO("info"),
    NORMAL("normal"),
    HIGH("high"),
    URGENT("urgent"),
    ;

    companion object {
        fun fromRaw(raw: String?): ServerEventSeverity =
            entries.firstOrNull { it.raw == raw } ?: NORMAL
    }
}

/// Filter verdict assigned to a logged `server_event` row.
/// Raw events always land as [PENDING] and are never deleted on rejection.
enum class ServerEventVerdict(val raw: String) {
    PENDING("pending"),
    SILENT("silent"),
    DIGEST("digest"),
    ALERT("alert"),
    URGENT("urgent"),
    ;

    companion object {
        fun fromRaw(raw: String?): ServerEventVerdict =
            entries.firstOrNull { it.raw == raw } ?: PENDING
    }
}

/// Explicit user feedback recorded on a `server_event` row.
enum class ServerEventFeedback(val raw: String) {
    WANTED("wanted"),
    NOISY("noisy"),
    ;

    companion object {
        fun fromRaw(raw: String?): ServerEventFeedback? =
            entries.firstOrNull { it.raw == raw }
    }
}

/// User interactions that promote a `server_event` into the user's graph DB
/// (`workspace/graph/graph.lbug` as a `ServerAlert` node).
enum class ServerEventInteraction(val raw: String) {
    OPENED("opened"),
    REPLIED("replied"),
    APPROVED("approved"),
    REJECTED("rejected"),
    SNOOZED("snoozed"),
    WANTED("wanted"),
    NOISY("noisy"),
    ASKED_PEEL("asked_peel"),
    ;

    /// Feedback value implied by this interaction, if any.
    val feedback: ServerEventFeedback?
        get() = when (this) {
            WANTED -> ServerEventFeedback.WANTED
            NOISY -> ServerEventFeedback.NOISY
            else -> null
        }
}

/// Compact wire envelope emitted by Strut's `GET /inbox`, `GET /inbox/changes`,
/// and `GET /rooms` (`{ event: "inbox.message", message }`).
data class InboxEnvelope(
    val id: String,
    val dedupeKey: String? = null,
    val origin: String? = null,
    val seq: Long,
    val kind: String,
    val severity: String,
    val title: String,
    val summary: String? = null,
    val pointerJson: String? = null,
    val sender: String? = null,
    val createdAt: String,
    val updatedAt: String,
) {
    val parsedSeverity: ServerEventSeverity
        get() = ServerEventSeverity.fromRaw(severity)

    /// Proposal lifecycle status from `pointer.status`, when present.
    val proposalStatus: String?
        get() = pointerJson?.let { raw ->
            runCatching { JSONObject(raw).optString("status").takeIf { it.isNotEmpty() } }.getOrNull()
        }

    /// Canonical origin string: uses [origin] when present, falling back to the
    /// linked server's normalized base URL (trailing slashes trimmed).
    fun resolvedOrigin(fallback: String): String {
        val explicit = origin?.trim()?.takeIf { it.isNotEmpty() }
        return normalizeOrigin(explicit ?: fallback)
    }

    companion object {
        fun normalizeOrigin(raw: String): String = raw.trim().trimEnd('/')

        fun fromJson(obj: JSONObject): InboxEnvelope? {
            val id = obj.optString("id").takeIf { it.isNotEmpty() } ?: return null
            if (!obj.has("seq")) return null
            val seq = obj.optLong("seq", -1L)
            if (seq < 0L) return null
            val kind = obj.optString("kind").takeIf { it.isNotEmpty() } ?: "alert"
            val severity = obj.optString("severity").takeIf { it.isNotEmpty() } ?: "normal"
            val title = obj.optString("title").takeIf { it.isNotEmpty() } ?: return null
            val createdAt = obj.optString("createdAt").takeIf { it.isNotEmpty() } ?: ""
            val updatedAt = obj.optString("updatedAt").takeIf { it.isNotEmpty() } ?: createdAt
            val dedupeKey = obj.optString("dedupeKey").takeIf { !obj.isNull("dedupeKey") && it.isNotEmpty() }
            val origin = obj.optString("origin").takeIf { !obj.isNull("origin") && it.isNotEmpty() }
            val summary = obj.optString("summary").takeIf { !obj.isNull("summary") && it.isNotEmpty() }
            val sender = obj.optString("sender").takeIf { !obj.isNull("sender") && it.isNotEmpty() }
            val pointerJson = obj.optJSONObject("pointer")?.toString()
            return InboxEnvelope(
                id = id,
                dedupeKey = dedupeKey,
                origin = origin,
                seq = seq,
                kind = kind,
                severity = severity,
                title = title,
                summary = summary,
                pointerJson = pointerJson,
                sender = sender,
                createdAt = createdAt,
                updatedAt = updatedAt,
            )
        }
    }
}

/// Latest snapshot row in `server_event` for `(origin, id)`.
data class ServerEvent(
    val origin: String,
    val id: String,
    val dedupeKey: String? = null,
    val seq: Long,
    val kind: String,
    val severity: String,
    val title: String,
    val summary: String? = null,
    val rawJson: String,
    val receivedAtMs: Long,
    val verdict: ServerEventVerdict = ServerEventVerdict.PENDING,
    val verdictReason: String? = null,
    val deliveredVia: String? = null,
    val userFeedback: ServerEventFeedback? = null,
    val interactedAtMs: Long? = null,
    val graphRefId: String? = null,
) {
    val storageKey: String get() = "$origin#$id"

    fun decodedEnvelope(): InboxEnvelope? =
        runCatching { InboxEnvelope.fromJson(JSONObject(rawJson)) }.getOrNull()
}

/// Immutable append-only revision row in `server_event_revision`.
/// Every raw payload update from the server creates a new revision so zero
/// server data is ever lost on `dedupeKey` updates (`d1 = a`).
data class ServerEventRevision(
    val revisionId: Long,
    val origin: String,
    val eventId: String,
    val dedupeKey: String? = null,
    val seq: Long,
    val rawJson: String,
    val receivedAtMs: Long,
)

/// Outcome of committing an inbound server event to SQLite.
data class ServerEventIngestResult(
    val event: ServerEvent,
    /// True when `(origin, id)` was newly inserted into `server_event`.
    val created: Boolean,
    /// True when an existing `(origin, id)` snapshot was advanced to a newer `seq`.
    val updated: Boolean,
    /// True when a new immutable row was appended to `server_event_revision`.
    val revisionInserted: Boolean,
) {
    val isFresh: Boolean get() = created || updated
}

/// Retention defaults for silently filtered, un-interacted raw events (`q1 = 30`).
object ServerEventRetention {
    const val DEFAULT_SILENT_RETENTION_DAYS = 30
    private const val DAY_MS = 24L * 60L * 60L * 1000L

    fun cutoffMs(days: Int = DEFAULT_SILENT_RETENTION_DAYS, nowMs: Long = System.currentTimeMillis()): Long? {
        if (days <= 0) return null
        return nowMs - days.toLong() * DAY_MS
    }
}

/// Storage contract implemented by [com.sphinx.peel.storage.Storage] (`v25`).
/// Pure interface so [ServerInboxWatcher] stays JVM-testable.
interface ServerEventStore {
    fun ingestServerEvent(
        envelope: InboxEnvelope,
        origin: String,
        rawJson: String,
        receivedAtMs: Long = System.currentTimeMillis(),
    ): ServerEventIngestResult

    fun ingestServerEventsBatch(
        items: List<Pair<InboxEnvelope, String>>,
        origin: String,
        cursor: String,
        receivedAtMs: Long = System.currentTimeMillis(),
    ): List<ServerEventIngestResult>

    fun ingestLiveServerEvent(
        envelope: InboxEnvelope,
        origin: String,
        rawJson: String,
        advanceCursor: Boolean,
        receivedAtMs: Long = System.currentTimeMillis(),
    ): ServerEventIngestResult

    fun serverInboxCursor(origin: String): String?
    fun setServerInboxCursor(origin: String, cursor: String, atMs: Long = System.currentTimeMillis())

    fun serverEvent(origin: String, id: String): ServerEvent?
    fun serverEventByDedupeKey(origin: String, dedupeKey: String): ServerEvent?
    fun serverEvents(
        origin: String? = null,
        verdict: ServerEventVerdict? = null,
        limit: Int = 100,
        beforeReceivedAtMs: Long? = null,
    ): List<ServerEvent>

    fun serverEventRevisions(origin: String, eventId: String): List<ServerEventRevision>

    fun updateServerEventVerdict(
        origin: String,
        id: String,
        verdict: ServerEventVerdict,
        reason: String? = null,
        deliveredVia: String? = null,
    )

    fun setServerEventDeliveredVia(origin: String, id: String, deliveredVia: String) {
        val current = serverEvent(origin, id) ?: return
        updateServerEventVerdict(origin, id, current.verdict, current.verdictReason, deliveredVia)
    }

    fun recordServerEventInteraction(
        origin: String,
        id: String,
        interaction: ServerEventInteraction,
        atMs: Long = System.currentTimeMillis(),
    ): ServerEvent?

    fun setServerEventGraphRef(origin: String, id: String, graphRefId: String)
    fun unpromotedInteractedServerEvents(limit: Int = 50): List<ServerEvent>

    fun archivableSilentServerEvents(
        olderThanDays: Int = ServerEventRetention.DEFAULT_SILENT_RETENTION_DAYS,
        nowMs: Long = System.currentTimeMillis(),
    ): List<ServerEvent>

    fun archiveSilentServerEvents(
        olderThanDays: Int = ServerEventRetention.DEFAULT_SILENT_RETENTION_DAYS,
        nowMs: Long = System.currentTimeMillis(),
    ): Int
}

/// Promotes an interacted [ServerEvent] into the user's graph DB
/// (`workspace/graph/graph.lbug` as a `ServerAlert` node linked to the owner).
interface ServerEventGraphPromoter {
    suspend fun promote(event: ServerEvent, interaction: ServerEventInteraction, atMs: Long): String
}

/// Minimal HTTP seam over Strut's `POST /steps/<step>/run` endpoint so
/// [StrutServerEventPromoter] can be unit-tested without network I/O.
interface GraphStepRunner {
    suspend fun runStep(step: String, arguments: JSONObject): JSONObject
}

/// Production [GraphStepRunner] calling Strut's `POST /steps/<step>/run`
/// with `{ "input": arguments, "config": "{{ input }}" }` and bearer auth.
class OkHttpGraphStepRunner(
    private val baseUrl: String,
    private val bearerToken: String,
    private val client: OkHttpClient = defaultClient,
) : GraphStepRunner {
    override suspend fun runStep(step: String, arguments: JSONObject): JSONObject = withContext(Dispatchers.IO) {
        val normalizedBase = baseUrl.trimEnd('/')
        val bodyJson = JSONObject()
            .put("input", arguments)
            .put("config", "{{ input }}")
            .toString()
        val request = Request.Builder()
            .url("$normalizedBase/steps/$step/run")
            .header("Authorization", "Bearer $bearerToken")
            .post(bodyJson.toRequestBody(JSON_MEDIA_TYPE))
            .build()
        client.newCall(request).execute().use { response ->
            val raw = response.body?.string().orEmpty()
            if (!response.isSuccessful) {
                throw BoxException("Strut step $step failed (HTTP ${response.code})")
            }
            val parsed = JSONObject(raw)
            if (parsed.optString("status") != "success") {
                val msg = parsed.optJSONObject("error")?.optString("message").orEmpty()
                throw BoxException("Strut step $step refused: ${msg.ifEmpty { "unknown error" }}")
            }
            val output = parsed.optJSONObject("output")
                ?: throw BoxException("Strut step $step returned no output")
            val refusal = output.optString("error").takeIf { !output.isNull("error") && it.isNotEmpty() }
            if (refusal != null) throw BoxException(refusal)
            output
        }
    }

    companion object {
        private val JSON_MEDIA_TYPE = "application/json; charset=utf-8".toMediaType()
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

/// Promotes interacted [ServerEvent] rows into the user's graph DB
/// (`workspace/graph/graph.lbug`) via Strut's `graph/create-schema`,
/// `graph/create-node` / `graph/edit-node`, `graph/graph-get` (`owner: true`),
/// and `graph/assert` (`INTERACTED_WITH_ALERT`).
class StrutServerEventPromoter(
    private val runner: GraphStepRunner,
) : ServerEventGraphPromoter {
    private val schemaMutex = Mutex()
    private var schemaEnsured = false

    override suspend fun promote(event: ServerEvent, interaction: ServerEventInteraction, atMs: Long): String {
        ensureSchema()
        val isoAt = Instant.ofEpochMilli(atMs).toString()

        val alertRefId = if (!event.graphRefId.isNullOrEmpty()) {
            val editData = JSONObject()
                .put("title", event.title)
                .put("interaction", interaction.raw)
                .put("at", isoAt)
            if (!event.summary.isNullOrEmpty()) editData.put("summary", event.summary)
            runner.runStep(
                "graph/edit-node",
                JSONObject()
                    .put("ref_id", event.graphRefId)
                    .put("node_data", editData),
            )
            event.graphRefId
        } else {
            val nodeData = JSONObject()
                .put("origin", event.origin)
                .put("event_id", event.id)
                .put("kind", event.kind)
                .put("title", event.title)
                .put("interaction", interaction.raw)
                .put("at", isoAt)
            if (!event.summary.isNullOrEmpty()) nodeData.put("summary", event.summary)
            val created = runner.runStep(
                "graph/create-node",
                JSONObject()
                    .put("node_type", "ServerAlert")
                    .put("node_data", nodeData),
            )
            extractRefId(created) ?: throw BoxException("graph/create-node returned no ref_id for ServerAlert")
        }

        // Best-effort link to the owner node (`is_owner: true`).
        val owner = runCatching { fetchOwner() }.getOrNull()
        if (owner != null) {
            val host = Seller.host(event.origin) ?: event.origin
            val actorLabel = owner.second ?: "User"
            val sentence = "$actorLabel ${interaction.raw} alert \"${event.title}\" from $host"
            runCatching {
                runner.runStep(
                    "graph/assert",
                    JSONObject()
                        .put("source_ref_id", owner.first)
                        .put("edge_type", "INTERACTED_WITH_ALERT")
                        .put("target_ref_id", alertRefId)
                        .put("text", sentence)
                        .put("valid_at", isoAt)
                        .put("create_schema_if_missing", true)
                        .put("cardinality", "many"),
                )
            }
        }

        return alertRefId
    }

    private suspend fun ensureSchema() {
        schemaMutex.withLock {
            if (schemaEnsured) return
            runner.runStep(
                "graph/create-schema",
                JSONObject()
                    .put("type", "ServerAlert")
                    .put("type_description", "A Stadeum server alert that the user interacted with in Peel.")
                    .put(
                        "attributes",
                        JSONObject()
                            .put("origin", "string")
                            .put("event_id", "string")
                            .put("kind", "string")
                            .put("title", "string")
                            .put("summary", "?string")
                            .put("interaction", "string")
                            .put("at", "string"),
                    )
                    .put("key_spec", "origin-event_id")
                    .put("title_key", "title")
                    .put("description_key", "summary")
                    .put("index", JSONArray(listOf("title", "summary", "origin", "kind")))
                    .put("role", "record"),
            )
            schemaEnsured = true
        }
    }

    private suspend fun fetchOwner(): Pair<String, String?>? {
        val output = runner.runStep("graph/graph-get", JSONObject().put("owner", true))
        val refId = extractRefId(output) ?: return null
        val name = output.optString("name").takeIf { it.isNotEmpty() }
            ?: output.optJSONObject("properties")?.optString("name")?.takeIf { it.isNotEmpty() }
        return refId to name
    }

    private fun extractRefId(obj: JSONObject): String? {
        val direct = obj.optString("ref_id").takeIf { !obj.isNull("ref_id") && it.isNotEmpty() }
        if (direct != null) return direct
        val nested = obj.optJSONObject("node")?.optString("ref_id")?.takeIf { it.isNotEmpty() }
        return nested
    }
}
