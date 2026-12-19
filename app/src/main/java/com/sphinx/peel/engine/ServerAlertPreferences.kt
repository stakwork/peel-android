package com.sphinx.peel.engine

import org.json.JSONObject
import java.net.URI

/// Cross-device synced notification preferences for Stadeum server alerts
/// (`peel.alert_prefs` in [PreferencesFile], work item `peel-ui`):
/// - `identifier = "0"` holds global defaults (per-verdict delivery method,
///   quiet hours, sound, lockscreen preview).
/// - `identifier = "<server-host>"` holds per-server overrides (enabled,
///   mode `agent | all | muted`, optional delivery override).
/// Serialized as a compact JSON string (with keys sorted alphabetically) so
/// legacy Sphinx apps keep and pass it through untouched and Swift/Kotlin
/// produce identical canonical payloads.

enum class ServerAlertDeliveryMethod(val wireValue: String) {
    SILENT("silent"),
    BADGE("badge"),
    BANNER("banner"),
    SOUND("sound"),
    URGENT("urgent"),
    VOICE("voice"),
    CALL("call");

    companion object {
        fun fromWire(raw: String?): ServerAlertDeliveryMethod? =
            entries.firstOrNull { it.wireValue == raw?.trim()?.lowercase() }
    }
}

enum class ServerAlertMode(val wireValue: String) {
    AGENT("agent"),
    ALL("all"),
    MUTED("muted");

    companion object {
        fun fromWire(raw: String?): ServerAlertMode? =
            entries.firstOrNull { it.wireValue == raw?.trim()?.lowercase() }
    }
}

data class GlobalServerAlertPreferences(
    val silentDelivery: ServerAlertDeliveryMethod = ServerAlertDeliveryMethod.SILENT,
    val digestDelivery: ServerAlertDeliveryMethod = ServerAlertDeliveryMethod.BADGE,
    val alertDelivery: ServerAlertDeliveryMethod = ServerAlertDeliveryMethod.BANNER,
    val urgentDelivery: ServerAlertDeliveryMethod = ServerAlertDeliveryMethod.URGENT,
    val quietHoursEnabled: Boolean = false,
    val quietStart: String = "22:00",
    val quietEnd: String = "07:00",
    val sound: String = "",
    val lockscreenPreview: Boolean = true,
) {
    fun deliveryMethod(forVerdict: ServerEventVerdict): ServerAlertDeliveryMethod = when (forVerdict) {
        ServerEventVerdict.PENDING, ServerEventVerdict.SILENT -> silentDelivery
        ServerEventVerdict.DIGEST -> digestDelivery
        ServerEventVerdict.ALERT -> alertDelivery
        ServerEventVerdict.URGENT -> urgentDelivery
    }

    fun normalized(): GlobalServerAlertPreferences = copy(
        quietStart = normalizeClock(quietStart, "22:00"),
        quietEnd = normalizeClock(quietEnd, "07:00"),
        sound = sound.trim(),
    )

    companion object {
        val DEFAULT = GlobalServerAlertPreferences()

        fun normalizeClock(raw: String, fallback: String): String {
            val parts = raw.trim().split(":")
            if (parts.size != 2) return fallback
            val hour = parts[0].toIntOrNull() ?: return fallback
            val minute = parts[1].toIntOrNull() ?: return fallback
            if (hour !in 0..23 || minute !in 0..59) return fallback
            return "%02d:%02d".format(hour, minute)
        }
    }
}

data class PerServerAlertPreferences(
    val enabled: Boolean = true,
    val mode: ServerAlertMode = ServerAlertMode.AGENT,
    val deliveryOverride: ServerAlertDeliveryMethod? = null,
) {
    val effectiveMode: ServerAlertMode
        get() = if (enabled) mode else ServerAlertMode.MUTED

    companion object {
        val DEFAULT = PerServerAlertPreferences()
    }
}

sealed interface ServerAlertPreferenceItem {
    data class Global(val prefs: GlobalServerAlertPreferences) : ServerAlertPreferenceItem
    data class Server(val prefs: PerServerAlertPreferences) : ServerAlertPreferenceItem

    /// Canonical compact JSON string with sorted keys, matching PeelCore's
    /// `ServerAlertPreferenceItem.item()`.
    fun toJsonString(): String = when (this) {
        is Global -> {
            val n = prefs.normalized()
            // Sorted keys to match Swift JSONEncoder(.sortedKeys).
            buildString {
                append("{")
                append("\"alertDelivery\":"); append(JSONObject.quote(n.alertDelivery.wireValue))
                append(",\"digestDelivery\":"); append(JSONObject.quote(n.digestDelivery.wireValue))
                append(",\"lockscreenPreview\":"); append(n.lockscreenPreview)
                append(",\"quietEnd\":"); append(JSONObject.quote(n.quietEnd))
                append(",\"quietHoursEnabled\":"); append(n.quietHoursEnabled)
                append(",\"quietStart\":"); append(JSONObject.quote(n.quietStart))
                append(",\"scope\":\"global\"")
                append(",\"silentDelivery\":"); append(JSONObject.quote(n.silentDelivery.wireValue))
                append(",\"sound\":"); append(JSONObject.quote(n.sound))
                append(",\"urgentDelivery\":"); append(JSONObject.quote(n.urgentDelivery.wireValue))
                append("}")
            }
        }
        is Server -> {
            buildString {
                append("{")
                if (prefs.deliveryOverride != null) {
                    append("\"deliveryOverride\":"); append(JSONObject.quote(prefs.deliveryOverride.wireValue))
                    append(",")
                }
                append("\"enabled\":"); append(prefs.enabled)
                append(",\"mode\":"); append(JSONObject.quote(prefs.mode.wireValue))
                append(",\"scope\":\"server\"")
                append("}")
            }
        }
    }

    companion object {
        /// Normalizes a server URL or host into the canonical `peel.alert_prefs`
        /// identifier (lowercase host, e.g. `"strut.stakwork.stadeum.ai"`).
        fun serverIdentifier(originOrHost: String): String {
            val trimmed = originOrHost.trim()
            if (trimmed.isEmpty()) return ""
            val direct = runCatching { URI(trimmed).host?.lowercase() }.getOrNull()
            if (!direct.isNullOrEmpty()) return direct
            val prefixed = runCatching { URI("https://$trimmed").host?.lowercase() }.getOrNull()
            if (!prefixed.isNullOrEmpty()) return prefixed
            return trimmed.lowercase()
        }

        fun fromJsonString(raw: String): ServerAlertPreferenceItem? {
            val obj = try {
                JSONObject(raw)
            } catch (_: Exception) {
                return null
            }
            val scope = obj.optString("scope", "").ifEmpty { null }
            if (scope == "global" || (scope == null && obj.has("alertDelivery"))) {
                val silent = ServerAlertDeliveryMethod.fromWire(obj.optString("silentDelivery")) ?: return null
                val digest = ServerAlertDeliveryMethod.fromWire(obj.optString("digestDelivery")) ?: return null
                val alert = ServerAlertDeliveryMethod.fromWire(obj.optString("alertDelivery")) ?: return null
                val urgent = ServerAlertDeliveryMethod.fromWire(obj.optString("urgentDelivery")) ?: return null
                if (!obj.has("quietHoursEnabled") || !obj.has("lockscreenPreview")) return null
                return Global(
                    GlobalServerAlertPreferences(
                        silentDelivery = silent,
                        digestDelivery = digest,
                        alertDelivery = alert,
                        urgentDelivery = urgent,
                        quietHoursEnabled = obj.optBoolean("quietHoursEnabled", false),
                        quietStart = GlobalServerAlertPreferences.normalizeClock(obj.optString("quietStart", "22:00"), "22:00"),
                        quietEnd = GlobalServerAlertPreferences.normalizeClock(obj.optString("quietEnd", "07:00"), "07:00"),
                        sound = obj.optString("sound", "").trim(),
                        lockscreenPreview = obj.optBoolean("lockscreenPreview", true),
                    ),
                )
            }
            if (scope == "server" || (scope == null && obj.has("mode"))) {
                val mode = ServerAlertMode.fromWire(obj.optString("mode")) ?: return null
                val enabled = if (obj.has("enabled")) obj.optBoolean("enabled", true) else true
                val overrideRaw = if (obj.isNull("deliveryOverride")) null else obj.optString("deliveryOverride", "").ifEmpty { null }
                val overrideMethod = if (overrideRaw == null) {
                    null
                } else {
                    ServerAlertDeliveryMethod.fromWire(overrideRaw) ?: return null
                }
                return Server(
                    PerServerAlertPreferences(
                        enabled = enabled,
                        mode = mode,
                        deliveryOverride = overrideMethod,
                    ),
                )
            }
            return null
        }
    }
}

/// Counts computed from SQLite `server_event` rows for one linked server.
data class ServerEventCounts(
    val allowedToday: Int = 0,
    val totalSaved: Int = 0,
    val silentSaved: Int = 0,
) {
    companion object {
        val ZERO = ServerEventCounts()
    }
}

/// Formatting helper for the one-line per-server status summary shown under Stadeum servers.
object ServerAlertSummary {
    fun statusLine(
        prefs: PerServerAlertPreferences,
        counts: ServerEventCounts,
    ): String {
        val modeText = when (prefs.effectiveMode) {
            ServerAlertMode.AGENT -> "Filtered by your agent"
            ServerAlertMode.ALL -> "All alerts enabled"
            ServerAlertMode.MUTED -> "Muted"
        }
        if (counts.totalSaved == 0) {
            return "$modeText · No events yet"
        }
        return "$modeText · ${counts.allowedToday} allowed today, ${counts.totalSaved} saved"
    }
}

/// Persisted local store format for `Setting.ALERT_PREFS`: maps each identifier
/// (`"0"` or `"<server-host>"`) to its canonical JSON value + last-write-wins timestamp.
object ServerAlertPrefsStore {
    data class Entry(val item: ServerAlertPreferenceItem, val dateSeconds: Long)

    fun decode(raw: String?): Map<String, Entry> {
        if (raw.isNullOrBlank()) return emptyMap()
        val root = try { JSONObject(raw) } catch (_: Exception) { return emptyMap() }
        val result = LinkedHashMap<String, Entry>()
        val keys = root.keys()
        while (keys.hasNext()) {
            val id = keys.next()
            val obj = root.optJSONObject(id) ?: continue
            val valueStr = obj.optString("value", "")
            val item = ServerAlertPreferenceItem.fromJsonString(valueStr) ?: continue
            val date = obj.optLong("date", 0L)
            result[id] = Entry(item, date)
        }
        return result
    }

    fun encode(entries: Map<String, Entry>): String {
        val root = JSONObject()
        for ((id, entry) in entries) {
            root.put(
                id,
                JSONObject()
                    .put("value", entry.item.toJsonString())
                    .put("date", entry.dateSeconds),
            )
        }
        return root.toString()
    }
}
