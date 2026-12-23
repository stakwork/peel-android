package com.sphinx.peel.location

import android.app.Notification
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import android.os.PowerManager
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import com.sphinx.peel.R
import com.sphinx.peel.push.Notifications
import com.sphinx.peel.ui.location.CurrentLocationFetcher
import kotlin.math.ceil

/// Foreground service anchoring active live-location sharing sessions (modeled on `call/CallService`).
///
/// Started from the foreground with `ACCESS_FINE_LOCATION` / `ACCESS_COARSE_LOCATION`
/// (`foregroundServiceType="location"`, never `ACCESS_BACKGROUND_LOCATION`). Shows a
/// persistent notification with remaining time and a Stop action button directly in the
/// notification. A swipe from Recents ([onTaskRemoved]) stops all sessions and sends `live_stop`.
class LocationShareService : Service() {
    private var wakeLock: PowerManager.WakeLock? = null

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        instance = this
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_STOP) {
            LiveLocationManager.stopAll()
            stopSelf()
            return START_NOT_STICKY
        }

        val active = LiveLocationManager.activeSessions()
        if (active.isEmpty() || !CurrentLocationFetcher.hasAnyPermission(this)) {
            runCatching {
                Notifications.createChannels(this)
                ServiceCompat.startForeground(
                    this,
                    Notifications.LIVE_LOCATION_NOTIFICATION_ID,
                    buildNotification(emptyList()),
                    0,
                )
            }
            if (active.isNotEmpty()) LiveLocationManager.stopAll()
            stopSelf()
            return START_NOT_STICKY
        }

        Notifications.createChannels(this)
        val serviceType = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            ServiceInfo.FOREGROUND_SERVICE_TYPE_LOCATION
        } else {
            0
        }
        try {
            ServiceCompat.startForeground(
                this,
                Notifications.LIVE_LOCATION_NOTIFICATION_ID,
                buildNotification(active),
                serviceType,
            )
        } catch (_: Exception) {
            stopSelf()
            return START_NOT_STICKY
        }
        acquireWakeLock()
        return START_NOT_STICKY
    }

    /// Swiped away from Recents: stop all active live-location sessions cleanly (`live_stop`).
    override fun onTaskRemoved(rootIntent: Intent?) {
        LiveLocationManager.stopAll()
        stopSelf()
        super.onTaskRemoved(rootIntent)
    }

    override fun onDestroy() {
        if (instance === this) instance = null
        releaseWakeLock()
        super.onDestroy()
    }

    private fun refreshNotification() {
        val active = LiveLocationManager.activeSessions()
        if (active.isEmpty()) {
            stopSelf()
            return
        }
        Notifications.updateLiveLocation(this, buildNotification(active))
    }

    private fun buildNotification(active: List<ActiveLiveSession>): Notification {
        val primary = active.firstOrNull()
        val title = getString(R.string.conv_location_live_title)
        val subtitle = if (primary == null) {
            getString(R.string.conv_location_live_sharing)
        } else {
            val remaining = formatRemainingLabel(this, primary.remainingMillis())
            if (active.size == 1) {
                getString(R.string.conv_location_notif_sharing_with, primary.chatName, remaining)
            } else {
                getString(R.string.conv_location_notif_sharing_multiple, active.size, remaining)
            }
        }
        return Notifications.liveLocationSharing(this, title, subtitle, primary?.chat)
    }

    @android.annotation.SuppressLint("WakelockTimeout")
    private fun acquireWakeLock() {
        runCatching {
            if (wakeLock == null) {
                val power = getSystemService(PowerManager::class.java)
                wakeLock = power.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "peel:live_location").apply {
                    setReferenceCounted(false)
                    acquire(WAKE_BACKSTOP_MS)
                }
            }
        }
    }

    private fun releaseWakeLock() {
        runCatching { wakeLock?.takeIf { it.isHeld }?.release() }
        wakeLock = null
    }

    companion object {
        const val ACTION_STOP = "com.sphinx.peel.location.STOP"
        private const val WAKE_BACKSTOP_MS = (8L * 60 + 5) * 60 * 1000

        @Volatile private var instance: LocationShareService? = null

        fun start(context: Context): Boolean = try {
            ContextCompat.startForegroundService(context, Intent(context, LocationShareService::class.java))
            true
        } catch (_: Exception) {
            false
        }

        fun stop(context: Context) {
            context.stopService(Intent(context, LocationShareService::class.java))
        }

        fun refresh() {
            instance?.refreshNotification()
        }

        internal fun formatRemainingLabel(context: Context, remainingMs: Long): String {
            val totalSeconds = maxOf(0L, remainingMs) / 1000.0
            if (totalSeconds < 60.0) return context.getString(R.string.conv_location_live_lt_1_min)
            val totalMinutes = ceil(totalSeconds / 60.0).toInt()
            if (totalMinutes < 60) return context.getString(R.string.conv_location_live_mins_left, totalMinutes)
            val hours = totalMinutes / 60
            val mins = totalMinutes % 60
            return if (mins == 0) {
                context.getString(R.string.conv_location_live_hrs_left, hours)
            } else {
                context.getString(R.string.conv_location_live_hrs_mins_left, hours, mins)
            }
        }
    }
}
