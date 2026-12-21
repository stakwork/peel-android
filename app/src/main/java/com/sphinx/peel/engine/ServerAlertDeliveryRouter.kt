package com.sphinx.peel.engine

import java.util.Calendar
import java.util.TimeZone

/// Pure wave-one delivery router for Stadeum server alerts (`delivery-methods`,
/// locked decision `d3 = a`): maps an evaluated [ServerEvent], synced global +
/// per-server `peel.alert_prefs`, privacy settings, and current local time into
/// a concrete delivery decision (`silent | badge | banner | sound | lockscreen |
/// urgent | voice`) and records `delivered_via` on `server_event`.
/// CallKit/Telecom incoming call rings and GrapheneOS context hooks are deferred
/// to wave two (`graphene-context`); [ServerAlertDeliveryMethod.CALL] degrades
/// gracefully to [ServerAlertDeliveryChannel.URGENT].

enum class ServerAlertDeliveryChannel(val wireValue: String) {
    SILENT("silent"),
    BADGE("badge"),
    BANNER("banner"),
    SOUND("sound"),
    LOCKSCREEN("lockscreen"),
    URGENT("urgent"),
    VOICE("voice");

    companion object {
        fun fromWire(raw: String?): ServerAlertDeliveryChannel? =
            entries.firstOrNull { it.wireValue == raw?.trim()?.lowercase() }
    }
}

data class ServerAlertDeliveryDecision(
    val channel: ServerAlertDeliveryChannel,
    val postsNotification: Boolean = false,
    val updatesBadge: Boolean = false,
    val playsSound: Boolean = false,
    val soundName: String = "",
    val isTimeSensitive: Boolean = false,
    val speaksAloud: Boolean = false,
    val redactBody: Boolean = false,
    val suppressedByQuietHours: Boolean = false,
    val notificationTitle: String = "",
    val notificationBody: String = "",
    val spokenText: String = "",
) {
    /// Wire value stored in `server_event.delivered_via`.
    val deliveredVia: String
        get() = channel.wireValue
}

object ServerAlertDeliveryRouter {
    const val DEFAULT_REDACTED_BODY = "New server alert"
    private const val MAX_BODY_CHARS = 400

    /// Parses `"HH:mm"` (00:00–23:59) into minutes since midnight (`0 until 1440`).
    fun parseMinutesOfDay(clock: String): Int? {
        val parts = clock.trim().split(":")
        if (parts.size != 2) return null
        val hour = parts[0].toIntOrNull() ?: return null
        val minute = parts[1].toIntOrNull() ?: return null
        if (hour !in 0..23 || minute !in 0..59) return null
        return hour * 60 + minute
    }

    /// Returns true when [minutesOfDay] falls inside `[start, end)`, supporting
    /// overnight windows where `start > end` (e.g. `"22:00"` to `"07:00"`).
    fun isWithinQuietHours(minutesOfDay: Int, start: String, end: String): Boolean {
        val startMin = parseMinutesOfDay(start) ?: return false
        val endMin = parseMinutesOfDay(end) ?: return false
        if (startMin == endMin) return false
        val normalized = ((minutesOfDay % 1440) + 1440) % 1440
        return if (startMin < endMin) {
            normalized in startMin until endMin
        } else {
            normalized >= startMin || normalized < endMin
        }
    }

    /// Convenience overload taking an epoch millisecond timestamp and [TimeZone].
    fun isWithinQuietHours(
        nowMs: Long,
        start: String,
        end: String,
        timeZone: TimeZone = TimeZone.getDefault(),
    ): Boolean {
        val cal = Calendar.getInstance(timeZone).apply { timeInMillis = nowMs }
        val minutesOfDay = cal.get(Calendar.HOUR_OF_DAY) * 60 + cal.get(Calendar.MINUTE)
        return isWithinQuietHours(minutesOfDay, start, end)
    }

    /// Resolves an evaluated [ServerEvent] against global + per-server `peel.alert_prefs`,
    /// privacy flags, and the current local time.
    fun resolve(
        event: ServerEvent,
        globalPrefs: GlobalServerAlertPreferences,
        serverPrefs: PerServerAlertPreferences,
        serverTitle: String? = null,
        showsText: Boolean = true,
        isLocked: Boolean = false,
        nowMs: Long = System.currentTimeMillis(),
        timeZone: TimeZone = TimeZone.getDefault(),
        redactedBodyPlaceholder: String = DEFAULT_REDACTED_BODY,
    ): ServerAlertDeliveryDecision {
        val displayServer = resolvedServerLabel(serverTitle, event.origin)
        val redactBody = !globalPrefs.lockscreenPreview || !showsText || isLocked
        val title = resolvedNotificationTitle(displayServer, event.title, redactBody, isLocked)
        val body = resolvedNotificationBody(event, redactBody, redactedBodyPlaceholder)
        val spoken = resolvedSpokenText(displayServer, event, redactBody, isLocked)

        // 1. Per-server mode resolution (`muted` / `all` / `agent`).
        val configuredMethod = when (serverPrefs.effectiveMode) {
            ServerAlertMode.MUTED -> return ServerAlertDeliveryDecision(
                channel = ServerAlertDeliveryChannel.SILENT,
                redactBody = redactBody,
                notificationTitle = title,
                notificationBody = body,
                spokenText = spoken,
            )
            ServerAlertMode.ALL -> {
                serverPrefs.deliveryOverride ?: run {
                    val promotedVerdict = when (event.verdict) {
                        ServerEventVerdict.PENDING, ServerEventVerdict.SILENT ->
                            if (event.severity == ServerEventSeverity.URGENT.raw) {
                                ServerEventVerdict.URGENT
                            } else {
                                ServerEventVerdict.ALERT
                            }
                        ServerEventVerdict.DIGEST, ServerEventVerdict.ALERT, ServerEventVerdict.URGENT ->
                            event.verdict
                    }
                    globalPrefs.deliveryMethod(promotedVerdict)
                }
            }
            ServerAlertMode.AGENT -> when (event.verdict) {
                ServerEventVerdict.PENDING, ServerEventVerdict.SILENT -> globalPrefs.silentDelivery
                ServerEventVerdict.DIGEST, ServerEventVerdict.ALERT, ServerEventVerdict.URGENT ->
                    serverPrefs.deliveryOverride ?: globalPrefs.deliveryMethod(event.verdict)
            }
        }

        // 2. Wave-one normalization: CALL degrades to URGENT until wave two (`graphene-context`).
        val effectiveMethod = if (configuredMethod == ServerAlertDeliveryMethod.CALL) {
            ServerAlertDeliveryMethod.URGENT
        } else {
            configuredMethod
        }

        // 3. Quiet hours suppression (except urgent overrides).
        val inQuietHours = globalPrefs.quietHoursEnabled &&
            isWithinQuietHours(nowMs, globalPrefs.quietStart, globalPrefs.quietEnd, timeZone)
        val urgentOverride = effectiveMethod == ServerAlertDeliveryMethod.URGENT ||
            event.verdict == ServerEventVerdict.URGENT
        if (inQuietHours && !urgentOverride && effectiveMethod != ServerAlertDeliveryMethod.SILENT) {
            return ServerAlertDeliveryDecision(
                channel = ServerAlertDeliveryChannel.SILENT,
                redactBody = redactBody,
                suppressedByQuietHours = true,
                notificationTitle = title,
                notificationBody = body,
                spokenText = spoken,
            )
        }

        // 4. Map to concrete wave-one channel & delivery actions.
        val soundName = globalPrefs.sound.trim()
        return when (effectiveMethod) {
            ServerAlertDeliveryMethod.SILENT -> ServerAlertDeliveryDecision(
                channel = ServerAlertDeliveryChannel.SILENT,
                redactBody = redactBody,
                notificationTitle = title,
                notificationBody = body,
                spokenText = spoken,
            )
            ServerAlertDeliveryMethod.BADGE -> ServerAlertDeliveryDecision(
                channel = ServerAlertDeliveryChannel.BADGE,
                updatesBadge = true,
                redactBody = redactBody,
                notificationTitle = title,
                notificationBody = body,
                spokenText = spoken,
            )
            ServerAlertDeliveryMethod.BANNER -> ServerAlertDeliveryDecision(
                channel = if (redactBody) ServerAlertDeliveryChannel.LOCKSCREEN else ServerAlertDeliveryChannel.BANNER,
                postsNotification = true,
                updatesBadge = true,
                playsSound = false,
                redactBody = redactBody,
                notificationTitle = title,
                notificationBody = body,
                spokenText = spoken,
            )
            ServerAlertDeliveryMethod.SOUND -> ServerAlertDeliveryDecision(
                channel = ServerAlertDeliveryChannel.SOUND,
                postsNotification = true,
                updatesBadge = true,
                playsSound = true,
                soundName = soundName,
                redactBody = redactBody,
                notificationTitle = title,
                notificationBody = body,
                spokenText = spoken,
            )
            ServerAlertDeliveryMethod.URGENT, ServerAlertDeliveryMethod.CALL -> ServerAlertDeliveryDecision(
                channel = ServerAlertDeliveryChannel.URGENT,
                postsNotification = true,
                updatesBadge = true,
                playsSound = true,
                soundName = soundName,
                isTimeSensitive = true,
                redactBody = redactBody,
                notificationTitle = title,
                notificationBody = body,
                spokenText = spoken,
            )
            ServerAlertDeliveryMethod.VOICE -> ServerAlertDeliveryDecision(
                channel = ServerAlertDeliveryChannel.VOICE,
                postsNotification = true,
                updatesBadge = true,
                playsSound = false,
                speaksAloud = true,
                redactBody = redactBody,
                notificationTitle = title,
                notificationBody = body,
                spokenText = spoken,
            )
        }
    }

    private fun resolvedServerLabel(serverTitle: String?, origin: String): String {
        val trimmed = serverTitle?.trim()
        if (!trimmed.isNullOrEmpty()) return trimmed
        val host = ServerAlertPreferenceItem.serverIdentifier(origin)
        return host.ifEmpty { "Stadeum" }
    }

    private fun resolvedNotificationTitle(
        displayServer: String,
        eventTitle: String,
        redactBody: Boolean,
        isLocked: Boolean,
    ): String {
        if (isLocked) return "Peel"
        if (redactBody) return displayServer
        val trimmed = eventTitle.trim()
        return if (trimmed.isEmpty()) displayServer else "[$displayServer] $trimmed"
    }

    private fun resolvedNotificationBody(
        event: ServerEvent,
        redactBody: Boolean,
        placeholder: String,
    ): String {
        if (redactBody) return placeholder
        val raw = event.summary?.trim()?.takeIf { it.isNotEmpty() } ?: event.title.trim()
        return raw.take(MAX_BODY_CHARS)
    }

    private fun resolvedSpokenText(
        displayServer: String,
        event: ServerEvent,
        redactBody: Boolean,
        isLocked: Boolean,
    ): String {
        if (isLocked && redactBody) return "New alert from $displayServer"
        val title = event.title.trim()
        val summary = event.summary?.trim()
        val combined = when {
            !summary.isNullOrEmpty() && summary != title ->
                if (title.isEmpty()) "$displayServer: $summary" else "$displayServer: $title. $summary"
            title.isNotEmpty() -> "$displayServer: $title"
            else -> "New alert from $displayServer"
        }
        return combined.take(MAX_BODY_CHARS)
    }
}
