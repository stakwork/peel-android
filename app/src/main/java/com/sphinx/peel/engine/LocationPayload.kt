package com.sphinx.peel.engine

import org.json.JSONObject
import java.net.URLEncoder
import java.util.Locale
import java.util.UUID

/// A location shared in a Sphinx text message under `metadata.peel.location`
/// (ported from PeelCore's `LocationPayload.swift`).
///
/// Wire shape inside `metadata`:
/// ```json
/// {
///   "peel": {
///     "v": 1,
///     "location": {
///       "kind": "static",
///       "id": "550e8400-e29b-41d4-a716-446655440000",
///       "lat": 37.774929,
///       "lng": -122.419416,
///       "accuracy": 12.5,
///       "ts": 1735000000000
///     }
///   }
/// }
/// ```
///
/// The message's `content` carries a short human-readable fallback ([fallbackText])
/// so older Peel builds and official Sphinx clients show a readable line instead
/// of raw JSON. Pure; JVM-tested.
data class LocationPayload(
    val kind: Kind,
    val id: String = UUID.randomUUID().toString().lowercase(Locale.US),
    val lat: Double? = null,
    val lng: Double? = null,
    val accuracy: Double? = null,
    val label: String? = null,
    val ts: Long = System.currentTimeMillis(),
    val expiresAt: Long? = null,
    val seq: Int? = null,
) {
    enum class Kind(val raw: String) {
        STATIC("static"),
        LIVE("live"),
        LIVE_UPDATE("live_update"),
        LIVE_STOP("live_stop"),
    }

    /// Whether this payload satisfies all wire-format invariants for its [kind].
    val isValid: Boolean
        get() {
            if (id.trim().isEmpty()) return false
            if (accuracy != null && (!accuracy.isFinite() || accuracy < 0.0)) return false
            return when (kind) {
                Kind.STATIC -> lat != null && lng != null && isValidCoordinate(lat, lng)
                Kind.LIVE ->
                    lat != null && lng != null && isValidCoordinate(lat, lng) &&
                        expiresAt != null && seq != null && seq >= 0
                Kind.LIVE_UPDATE ->
                    lat != null && lng != null && isValidCoordinate(lat, lng) &&
                        seq != null && seq >= 0
                Kind.LIVE_STOP -> {
                    if (seq == null || seq < 0) return false
                    if (lat != null || lng != null) {
                        lat != null && lng != null && isValidCoordinate(lat, lng)
                    } else {
                        true
                    }
                }
            }
        }

    /// Validated coordinate pair, if present.
    val coordinates: Pair<Double, Double>?
        get() = if (lat != null && lng != null && isValidCoordinate(lat, lng)) lat to lng else null

    /// Coordinates formatted for display (`"37.7749, -122.4194"`).
    val formattedCoordinates: String?
        get() {
            val (la, ln) = coordinates ?: return null
            return String.format(Locale.US, "%.4f, %.4f", la, ln)
        }

    /// Trimmed non-empty place label, if any.
    val displayLabel: String?
        get() = label?.trim()?.takeIf { it.isNotEmpty() }

    /// Human-readable `content` fallback for older Peel builds and official Sphinx apps.
    val fallbackText: String
        get() = when (kind) {
            Kind.STATIC -> {
                val coords = formattedCoordinates
                if (coords != null) {
                    val name = displayLabel
                    if (name != null) "Shared location ($name): $coords" else "Shared location: $coords"
                } else {
                    "Shared location"
                }
            }
            Kind.LIVE -> formattedCoordinates?.let { "Live location: $it" } ?: "Live location"
            Kind.LIVE_UPDATE -> formattedCoordinates?.let { "Live location update: $it" } ?: "Live location update"
            Kind.LIVE_STOP -> "Live location ended"
        }

    /// Whether this payload starts a live-location session.
    val isLive: Boolean
        get() = kind == Kind.LIVE

    /// Whether this payload is a hidden live-location control event (`live_update` or `live_stop`)
    /// that folds into its matching `live` session instead of appearing in the timeline,
    /// unread counts, conversation previews, search, or notifications.
    val isHiddenLiveEvent: Boolean
        get() = kind == Kind.LIVE_UPDATE || kind == Kind.LIVE_STOP

    /// One-line conversation / quote preview string.
    val previewText: String
        get() = when (kind) {
            Kind.STATIC -> PREVIEW_TEXT
            Kind.LIVE, Kind.LIVE_UPDATE -> LIVE_PREVIEW_TEXT
            Kind.LIVE_STOP -> LIVE_ENDED_PREVIEW_TEXT
        }

    /// Builds an Android `geo:` URI for opening this location in an external maps app.
    /// Returns null when the payload has no valid coordinates.
    fun geoUri(fallbackLabel: String? = null): String? {
        val (la, ln) = coordinates ?: return null
        val latStr = String.format(Locale.US, "%.6f", la)
        val lngStr = String.format(Locale.US, "%.6f", ln)
        val pinLabel = (displayLabel ?: fallbackLabel?.trim()?.takeIf { it.isNotEmpty() })
        return if (pinLabel != null) {
            val encoded = URLEncoder.encode(pinLabel, Charsets.UTF_8.name()).replace("+", "%20")
            "geo:$latStr,$lngStr?q=$latStr,$lngStr($encoded)"
        } else {
            "geo:$latStr,$lngStr?q=$latStr,$lngStr"
        }
    }

    /// Encodes this payload as the JSON string for the message's `metadata` field:
    /// `{"peel":{"v":1,"location":{...}}}`, preserving any existing top-level fields
    /// (such as `tz`) in [baseMetadata].
    fun metadataJson(baseMetadata: String? = null): String {
        require(isValid) { "invalid location payload" }
        val root = baseMetadata?.let { runCatching { JSONObject(it) }.getOrNull() } ?: JSONObject()
        val peel = root.optJSONObject("peel") ?: JSONObject()
        val loc = JSONObject().apply {
            put("kind", kind.raw)
            put("id", id)
            if (lat != null) put("lat", lat)
            if (lng != null) put("lng", lng)
            if (accuracy != null) put("accuracy", accuracy)
            if (label != null) put("label", label)
            put("ts", ts)
            if (expiresAt != null) put("expires_at", expiresAt)
            if (seq != null) put("seq", seq)
        }
        peel.put("v", VERSION)
        peel.put("location", loc)
        root.put("peel", peel)
        val text = root.toString()
        require(text.toByteArray(Charsets.UTF_8).size <= MessageMetadata.MAX_LENGTH) {
            "location metadata exceeds ${MessageMetadata.MAX_LENGTH} bytes"
        }
        return text
    }

    companion object {
        /// The `metadata.peel.v` version this Peel reads and writes.
        const val VERSION = 1

        /// Clock-skew grace window (60 seconds) past `expires_at` when accepting `live_update` events.
        const val EXPIRY_GRACE_MS = 60_000L

        /// Preview text used in conversation rows, reply quotes, and notifications.
        const val PREVIEW_TEXT = "Shared location"
        const val LIVE_PREVIEW_TEXT = "Live location"
        const val LIVE_ENDED_PREVIEW_TEXT = "Live location ended"

        /// Convenience factory for a Phase 1 one-time location pin.
        fun staticPin(
            id: String = UUID.randomUUID().toString().lowercase(Locale.US),
            lat: Double,
            lng: Double,
            accuracy: Double? = null,
            label: String? = null,
            ts: Long = System.currentTimeMillis(),
        ): LocationPayload = LocationPayload(
            kind = Kind.STATIC,
            id = id,
            lat = lat,
            lng = lng,
            accuracy = accuracy,
            label = label,
            ts = ts,
        )

        /// Convenience factory for starting a Phase 2 live-location session (`seq: 0`).
        fun liveStart(
            id: String = UUID.randomUUID().toString().lowercase(Locale.US),
            lat: Double,
            lng: Double,
            accuracy: Double? = null,
            ts: Long = System.currentTimeMillis(),
            expiresAt: Long,
            seq: Int = 0,
        ): LocationPayload = LocationPayload(
            kind = Kind.LIVE,
            id = id,
            lat = lat,
            lng = lng,
            accuracy = accuracy,
            ts = ts,
            expiresAt = expiresAt,
            seq = seq,
        )

        /// Convenience factory for a periodic Phase 2 live-location coordinate update.
        fun liveUpdate(
            id: String,
            lat: Double,
            lng: Double,
            accuracy: Double? = null,
            ts: Long = System.currentTimeMillis(),
            seq: Int,
        ): LocationPayload = LocationPayload(
            kind = Kind.LIVE_UPDATE,
            id = id,
            lat = lat,
            lng = lng,
            accuracy = accuracy,
            ts = ts,
            seq = seq,
        )

        /// Convenience factory for explicitly stopping a Phase 2 live-location session.
        fun liveStop(
            id: String,
            ts: Long = System.currentTimeMillis(),
            seq: Int,
        ): LocationPayload = LocationPayload(
            kind = Kind.LIVE_STOP,
            id = id,
            ts = ts,
            seq = seq,
        )

        /// Whether `(lat, lng)` are finite WGS-84 coordinates within valid bounds.
        fun isValidCoordinate(lat: Double, lng: Double): Boolean =
            lat.isFinite() && lng.isFinite() && lat >= -90.0 && lat <= 90.0 && lng >= -180.0 && lng <= 180.0

        /// The location carried in `metadata.peel.location`, if this is a non-deleted text message with one.
        fun fromMessage(type: Int, deleted: Boolean, body: String?): LocationPayload? =
            if (type == TEXT_MESSAGE_TYPE && !deleted) read(body) else null

        /// Whether a message is a hidden live-location update or stop event (`live_update` / `live_stop`).
        fun isHiddenLiveUpdate(type: Int, deleted: Boolean, body: String?): Boolean =
            fromMessage(type, deleted, body)?.isHiddenLiveEvent == true

        /// Whether [row] is a hidden live-location update or stop event (`live_update` / `live_stop`).
        fun isHiddenLiveUpdate(row: com.sphinx.peel.storage.MessageRow): Boolean =
            isHiddenLiveUpdate(row.type, row.deleted, row.body)

        /// Reads a validated [LocationPayload] from a message's raw `body` JSON string.
        fun read(body: String?): LocationPayload? {
            if (body == null) return null
            if (!((body.contains("\\\"peel\\\"") && body.contains("\\\"location\\\"")) || body.contains("\\u"))) {
                return null
            }
            return readMetadata(MessageMetadata.string(body))
        }

        /// Reads a validated [LocationPayload] from a message's `metadata` JSON string.
        fun readMetadata(metadata: String?): LocationPayload? {
            if (metadata == null) return null
            if (metadata.toByteArray(Charsets.UTF_8).size > MessageMetadata.MAX_LENGTH) return null
            val root = try {
                JSONObject(metadata)
            } catch (_: Throwable) {
                return null
            }
            val peel = root.opt("peel") as? JSONObject ?: return null
            val v = wholeNumber(peel, "v") ?: return null
            if (v != VERSION.toLong()) return null
            val loc = peel.opt("location") as? JSONObject ?: return null
            return decodeLocation(loc)
        }

        private class Mismatch : Exception()

        private fun strictString(o: JSONObject, key: String): String? {
            if (!o.has(key) || o.isNull(key)) return null
            return o.get(key) as? String ?: throw Mismatch()
        }

        private fun strictDouble(o: JSONObject, key: String): Double? {
            if (!o.has(key) || o.isNull(key)) return null
            val value = o.get(key)
            if (value is Boolean) throw Mismatch()
            val d = when (value) {
                is Double -> value
                is Float -> value.toDouble()
                is Int -> value.toDouble()
                is Long -> value.toDouble()
                else -> throw Mismatch()
            }
            if (!d.isFinite()) throw Mismatch()
            return d
        }

        private fun wholeNumber(o: JSONObject, key: String): Long? {
            if (!o.has(key) || o.isNull(key)) return null
            val value = o.get(key)
            return when (value) {
                is Int -> value.toLong()
                is Long -> value
                is Double -> {
                    if (value.isFinite() && value == Math.floor(value) && Math.abs(value) < 9.0e18) {
                        value.toLong()
                    } else {
                        null
                    }
                }
                else -> null
            }
        }

        private fun strictLong(o: JSONObject, key: String): Long? {
            if (!o.has(key) || o.isNull(key)) return null
            return wholeNumber(o, key) ?: throw Mismatch()
        }

        private fun decodeLocation(o: JSONObject): LocationPayload? = try {
            val rawKind = strictString(o, "kind") ?: throw Mismatch()
            val kind = Kind.entries.firstOrNull { it.raw == rawKind } ?: throw Mismatch()
            val id = strictString(o, "id") ?: throw Mismatch()
            val ts = strictLong(o, "ts") ?: throw Mismatch()
            val lat = strictDouble(o, "lat")
            val lng = strictDouble(o, "lng")
            val accuracy = strictDouble(o, "accuracy")
            val label = strictString(o, "label")
            val expiresAt = strictLong(o, "expires_at")
            val seqLong = strictLong(o, "seq")
            val seq = seqLong?.let {
                if (it < Int.MIN_VALUE || it > Int.MAX_VALUE) throw Mismatch()
                it.toInt()
            }
            val payload = LocationPayload(
                kind = kind,
                id = id,
                lat = lat,
                lng = lng,
                accuracy = accuracy,
                label = label,
                ts = ts,
                expiresAt = expiresAt,
                seq = seq,
            )
            payload.takeIf { it.isValid }
        } catch (_: Mismatch) {
            null
        }
    }
}

/// Folded state of a live-location sharing session (`kind: "live"` plus
/// accepted `live_update` and `live_stop` messages from the same sender).
/// Ported from PeelCore's `LiveLocationState` in `LocationPayload.swift`.
data class LiveLocationState(
    val id: String,
    val lat: Double,
    val lng: Double,
    val accuracy: Double? = null,
    /// Epoch milliseconds when the `live` start payload was sent.
    val startedAt: Long,
    /// Epoch milliseconds of the latest accepted payload (`live`, `live_update`, or `live_stop`).
    val updatedAt: Long,
    /// Epoch milliseconds when the session expires.
    val expiresAt: Long,
    /// Monotonic sequence number of the latest accepted event.
    val latestSeq: Int,
    /// True once a valid `live_stop` from the session's sender has been applied.
    val stopped: Boolean = false,
    /// Whether this account started the session.
    val fromMe: Boolean,
    /// Conversation pubkey (contact pubkey in a DM, tribe pubkey in a tribe).
    val chat: String,
    /// In a tribe, the sender alias that started the session (null for our own or in a DM).
    val senderAlias: String? = null,
) {
    /// Latest validated coordinates for this session.
    val coordinates: Pair<Double, Double>
        get() = lat to lng

    /// Latest coordinates formatted for display (`"37.7749, -122.4194"`).
    val formattedCoordinates: String
        get() = String.format(Locale.US, "%.4f, %.4f", lat, lng)

    /// Builds an Android `geo:` URI for the latest coordinate of this session.
    fun geoUri(fallbackLabel: String? = null): String {
        val latStr = String.format(Locale.US, "%.6f", lat)
        val lngStr = String.format(Locale.US, "%.6f", lng)
        val pinLabel = fallbackLabel?.trim()?.takeIf { it.isNotEmpty() }
        return if (pinLabel != null) {
            val encoded = URLEncoder.encode(pinLabel, Charsets.UTF_8.name()).replace("+", "%20")
            "geo:$latStr,$lngStr?q=$latStr,$lngStr($encoded)"
        } else {
            "geo:$latStr,$lngStr?q=$latStr,$lngStr"
        }
    }

    /// Whether the session is still live at [nowMs] (not explicitly stopped and before [expiresAt]).
    fun isActive(nowMs: Long = System.currentTimeMillis()): Boolean =
        !stopped && nowMs < expiresAt

    /// Milliseconds remaining until [expiresAt], clamped to `0`.
    fun remainingMillis(nowMs: Long = System.currentTimeMillis()): Long =
        if (isActive(nowMs)) maxOf(0L, expiresAt - nowMs) else 0L

    /// Seconds remaining until [expiresAt], clamped to `0.0`.
    fun remainingSeconds(nowMs: Long = System.currentTimeMillis()): Double =
        remainingMillis(nowMs) / 1000.0

    /// Short live status text for cards and viewers (`"Live · X min left"` or `"Live location ended"`).
    fun statusText(nowMs: Long = System.currentTimeMillis()): String {
        if (!isActive(nowMs)) return LocationPayload.LIVE_ENDED_PREVIEW_TEXT
        return liveBadgeText(remainingSeconds(nowMs))
    }

    /// Whether [row] comes from the exact same sender who started this session.
    fun matchesSender(row: com.sphinx.peel.storage.MessageRow, inTribe: Boolean): Boolean {
        if (row.chat != chat || row.fromMe != fromMe) return false
        if (fromMe || !inTribe) return true
        val expected = senderAlias?.takeIf { it.isNotEmpty() } ?: return false
        return senderAliasOf(row.sender) == expected
    }

    /// Attempts to fold a `live_update` or `live_stop` message into this session.
    ///
    /// Rejects updates from a different sender, with `seq <= latestSeq`, after
    /// the session was stopped, or with `ts > expiresAt + 60s` clock-skew grace.
    /// Returns the updated state if accepted, or `null` if rejected.
    fun apply(row: com.sphinx.peel.storage.MessageRow, payload: LocationPayload, inTribe: Boolean): LiveLocationState? {
        if (row.deleted || payload.id != id || !payload.isValid || !matchesSender(row, inTribe)) {
            return null
        }
        val seq = payload.seq ?: return null
        if (seq <= latestSeq) return null
        return when (payload.kind) {
            LocationPayload.Kind.LIVE_UPDATE -> {
                if (stopped || payload.lat == null || payload.lng == null || payload.ts > expiresAt + LocationPayload.EXPIRY_GRACE_MS) {
                    return null
                }
                copy(
                    lat = payload.lat,
                    lng = payload.lng,
                    accuracy = payload.accuracy,
                    updatedAt = payload.ts,
                    latestSeq = seq,
                )
            }
            LocationPayload.Kind.LIVE_STOP -> {
                val hasValidCoords = payload.lat != null && payload.lng != null &&
                    LocationPayload.isValidCoordinate(payload.lat, payload.lng)
                copy(
                    lat = if (hasValidCoords) payload.lat else lat,
                    lng = if (hasValidCoords) payload.lng else lng,
                    accuracy = if (hasValidCoords) payload.accuracy else accuracy,
                    updatedAt = payload.ts,
                    latestSeq = seq,
                    stopped = true,
                )
            }
            LocationPayload.Kind.STATIC, LocationPayload.Kind.LIVE -> null
        }
    }

    companion object {
        /// Initializes a live session from its starting `kind: "live"` message.
        fun fromStart(
            payload: LocationPayload,
            row: com.sphinx.peel.storage.MessageRow,
            inTribe: Boolean,
        ): LiveLocationState? {
            if (row.deleted || payload.kind != LocationPayload.Kind.LIVE || !payload.isValid) return null
            val lat = payload.lat ?: return null
            val lng = payload.lng ?: return null
            val expiresAt = payload.expiresAt ?: return null
            val seq = payload.seq ?: return null
            return LiveLocationState(
                id = payload.id,
                lat = lat,
                lng = lng,
                accuracy = payload.accuracy,
                startedAt = payload.ts,
                updatedAt = payload.ts,
                expiresAt = expiresAt,
                latestSeq = seq,
                stopped = false,
                fromMe = row.fromMe,
                chat = row.chat,
                senderAlias = if (!row.fromMe && inTribe) senderAliasOf(row.sender) else null,
            )
        }

        /// Extracts the trimmed non-empty `alias` from a message's `sender` JSON string.
        fun senderAliasOf(senderJson: String?): String? =
            senderJson?.let { runCatching { JSONObject(it).optString("alias") }.getOrNull() }
                ?.trim()
                ?.takeIf { it.isNotEmpty() }

        /// Formats a remaining duration for the live status badge (`"Live · X min left"`).
        fun liveBadgeText(remainingSeconds: Double): String {
            if (remainingSeconds <= 0.0) return LocationPayload.LIVE_ENDED_PREVIEW_TEXT
            if (remainingSeconds < 60.0) return "Live · <1 min left"
            val totalMinutes = Math.ceil(remainingSeconds / 60.0).toInt()
            if (totalMinutes < 60) return "Live · $totalMinutes min left"
            val hours = totalMinutes / 60
            val mins = totalMinutes % 60
            return if (mins == 0) "Live · $hours hr left" else "Live · ${hours}h ${mins}m left"
        }

        /// Folds a sequence of messages (containing `live` starts and any `live_update` / `live_stop`
        /// events) into the latest [LiveLocationState] per session `id`.
        fun fold(messages: List<com.sphinx.peel.storage.MessageRow>, inTribe: Boolean): Map<String, LiveLocationState> {
            data class StartEntry(val state: LiveLocationState, val ts: Long, val rowId: Long)
            data class EventEntry(
                val row: com.sphinx.peel.storage.MessageRow,
                val payload: LocationPayload,
                val seq: Int,
                val ts: Long,
                val rowId: Long,
            )

            val sessions = HashMap<String, StartEntry>()
            val events = ArrayList<EventEntry>()

            for (row in messages) {
                val payload = LocationPayload.fromMessage(row.type, row.deleted, row.body) ?: continue
                val ts = row.timestamp ?: payload.ts
                val rowId = row.id
                when (payload.kind) {
                    LocationPayload.Kind.LIVE -> {
                        val state = fromStart(payload, row, inTribe) ?: continue
                        val existing = sessions[payload.id]
                        if (existing != null && (existing.ts < ts || (existing.ts == ts && existing.rowId <= rowId))) {
                            continue
                        }
                        sessions[payload.id] = StartEntry(state, ts, rowId)
                    }
                    LocationPayload.Kind.LIVE_UPDATE, LocationPayload.Kind.LIVE_STOP -> {
                        events.add(EventEntry(row, payload, payload.seq ?: 0, ts, rowId))
                    }
                    LocationPayload.Kind.STATIC -> Unit
                }
            }

            if (sessions.isEmpty()) return emptyMap()
            val folded = HashMap<String, LiveLocationState>(sessions.size)
            for ((id, entry) in sessions) folded[id] = entry.state

            events.sortWith(compareBy<EventEntry> { it.seq }.thenBy { it.ts }.thenBy { it.rowId })
            for (event in events) {
                val current = folded[event.payload.id] ?: continue
                val next = current.apply(event.row, event.payload, inTribe)
                if (next != null) folded[event.payload.id] = next
            }
            return folded
        }
    }
}

/// Cadence and distance throttling policy for sending live-location updates.
/// Ported from PeelCore's `LiveLocationThrottle` in `LocationPayload.swift`.
data class LiveLocationThrottle(
    /// Minimum milliseconds between moving updates.
    val movingIntervalMs: Long,
    /// Minimum displacement (meters) required to send on the moving cadence.
    val minDistanceMeters: Double,
    /// Maximum milliseconds between updates when stationary (heartbeat).
    val heartbeatIntervalMs: Long,
) {
    /// Whether a new coordinate fix should be sent given elapsed time and distance since the last sent fix.
    fun shouldSend(elapsedMs: Long, distanceMeters: Double): Boolean {
        if (elapsedMs >= heartbeatIntervalMs) return true
        return elapsedMs >= movingIntervalMs && distanceMeters >= minDistanceMeters
    }

    companion object {
        /// Direct messages: every 30 s when moved >= 20 m, or every 2 min stationary.
        val DIRECT_MESSAGE = LiveLocationThrottle(
            movingIntervalMs = 30_000L,
            minDistanceMeters = 20.0,
            heartbeatIntervalMs = 120_000L,
        )

        /// Tribes: every 60 s when moved >= 25 m, or every 3 min stationary.
        val TRIBE = LiveLocationThrottle(
            movingIntervalMs = 60_000L,
            minDistanceMeters = 25.0,
            heartbeatIntervalMs = 180_000L,
        )

        fun forChat(isTribe: Boolean): LiveLocationThrottle = if (isTribe) TRIBE else DIRECT_MESSAGE

        /// Great-circle distance in meters between two WGS-84 coordinates (Haversine formula).
        /// Pure JVM helper so throttling does not depend on `android.location.Location`.
        fun distanceMeters(lat1: Double, lng1: Double, lat2: Double, lng2: Double): Double {
            val r = 6_371_000.0
            val dLat = Math.toRadians(lat2 - lat1)
            val dLng = Math.toRadians(lng2 - lng1)
            val sinLat = Math.sin(dLat / 2.0)
            val sinLng = Math.sin(dLng / 2.0)
            val a = sinLat * sinLat + Math.cos(Math.toRadians(lat1)) * Math.cos(Math.toRadians(lat2)) * sinLng * sinLng
            val c = 2.0 * Math.atan2(Math.sqrt(a), Math.sqrt(maxOf(0.0, 1.0 - a)))
            return r * c
        }
    }
}
