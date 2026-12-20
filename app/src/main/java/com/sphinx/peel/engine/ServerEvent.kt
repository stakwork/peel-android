package com.sphinx.peel.engine

import java.util.concurrent.TimeUnit
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONObject

// Stadeum server alert inbox models (ported from `peel`'s
// `Sources/PeelCore/ServerEvent.swift`). Pure JVM logic — no Android SDK
// dependency. Alerts are stored natively as `StrutMessage` nodes in the user's
// personal Strut graph (or read live from linked Stadeum servers when no
// personal Strut is connected).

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

/// Filter verdict assigned to an ingested server alert (`StrutMessage.meta.verdict`).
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

/// Explicit user feedback recorded on a `StrutMessage` alert (`meta.userFeedback`).
enum class ServerEventFeedback(val raw: String) {
    WANTED("wanted"),
    NOISY("noisy"),
    ;

    companion object {
        fun fromRaw(raw: String?): ServerEventFeedback? =
            entries.firstOrNull { it.raw == raw }
    }
}

/// User interactions recorded directly on the alert's `StrutMessage` node
/// (`readAt`, `resolvedAt`, `status`, and `meta`).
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

/// Latest snapshot of an ingested server alert, backed by a `StrutMessage` node
/// in the user's personal Strut graph (or read live from the origin server's
/// `GET /inbox` in memory when no personal Strut is connected).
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
    /// `StrutMessage` `ref_id` in the user's personal Strut graph (null in live-only fallback).
    val graphRefId: String? = null,
    /// `StrutMessage` lifecycle status (`scheduled | open | snoozed | done | archived`).
    val status: String = "open",
    val readAtMs: Long? = null,
    val resolvedAtMs: Long? = null,
) {
    val storageKey: String get() = "$origin#$id"

    fun decodedEnvelope(): InboxEnvelope? =
        runCatching { InboxEnvelope.fromJson(JSONObject(rawJson)) }.getOrNull()

    companion object {
        /// Canonical `StrutMessage.dedupeKey` used when upserting a remote server alert
        /// into the user's personal Strut graph (`"remote:<origin>:<id>"`).
        fun remoteDedupeKey(origin: String, id: String): String =
            "remote:${InboxEnvelope.normalizeOrigin(origin)}:$id"
    }
}

/// Outcome of upserting an inbound server event into the active [ServerEventStore].
data class ServerEventIngestResult(
    val event: ServerEvent,
    /// True when `(origin, id)` was newly created in the store.
    val created: Boolean,
    /// True when an existing `(origin, id)` snapshot was advanced to a newer `seq`.
    val updated: Boolean,
) {
    val isFresh: Boolean get() = created || updated
}

/// Retention defaults for silently filtered, un-interacted alerts (`q1 = 30`).
/// Eligible `StrutMessage` nodes are archived in place (`status = "archived"`).
object ServerEventRetention {
    const val DEFAULT_SILENT_RETENTION_DAYS = 30
    private const val DAY_MS = 24L * 60L * 60L * 1000L

    fun cutoffMs(days: Int = DEFAULT_SILENT_RETENTION_DAYS, nowMs: Long = System.currentTimeMillis()): Long? {
        if (days <= 0) return null
        return nowMs - days.toLong() * DAY_MS
    }
}

/// Minimal HTTP seam over Strut's `POST /steps/<step>/run` endpoint so
/// [StrutServerAlertConceptStore] and [StrutLlmAlertClassifier] can be
/// unit-tested without network I/O.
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
