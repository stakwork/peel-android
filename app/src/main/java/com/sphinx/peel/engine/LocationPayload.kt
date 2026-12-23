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

    /// One-line conversation / quote preview string.
    val previewText: String
        get() = PREVIEW_TEXT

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

        /// Preview text used in conversation rows, reply quotes, and notifications.
        const val PREVIEW_TEXT = "Shared location"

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

        /// Whether `(lat, lng)` are finite WGS-84 coordinates within valid bounds.
        fun isValidCoordinate(lat: Double, lng: Double): Boolean =
            lat.isFinite() && lng.isFinite() && lat >= -90.0 && lat <= 90.0 && lng >= -180.0 && lng <= 180.0

        /// The location carried in `metadata.peel.location`, if this is a non-deleted text message with one.
        fun fromMessage(type: Int, deleted: Boolean, body: String?): LocationPayload? =
            if (type == TEXT_MESSAGE_TYPE && !deleted) read(body) else null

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
