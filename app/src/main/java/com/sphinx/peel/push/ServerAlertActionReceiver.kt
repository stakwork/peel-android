package com.sphinx.peel.push

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import androidx.core.app.NotificationManagerCompat
import com.sphinx.peel.engine.Boxes
import com.sphinx.peel.engine.ServerEventInteraction
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch

/// Handles quick-feedback notification actions (`Always alert` / `Show less like this`)
/// on Stadeum server alert notifications without forcing the main UI open.
class ServerAlertActionReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent?) {
        val origin = intent?.getStringExtra(Notifications.EXTRA_SERVER_ALERT_ORIGIN)?.takeIf { it.isNotBlank() } ?: return
        val eventId = intent.getStringExtra(Notifications.EXTRA_SERVER_ALERT_ID)?.takeIf { it.isNotBlank() } ?: return
        val interactionRaw = intent.getStringExtra(Notifications.EXTRA_SERVER_ALERT_INTERACTION)
        val interaction = ServerEventInteraction.entries.firstOrNull { it.raw == interactionRaw } ?: return
        val notificationId = intent.getIntExtra(Notifications.EXTRA_SERVER_ALERT_NOTIF_ID, 0)
        if (notificationId != 0) {
            NotificationManagerCompat.from(context).cancel(notificationId)
        }
        val pendingResult = goAsync()
        scope.launch {
            try {
                runCatching {
                    Boxes.inbox.recordInteraction(
                        origin = origin,
                        id = eventId,
                        interaction = interaction,
                    )
                }
            } finally {
                pendingResult.finish()
            }
        }
    }

    companion object {
        private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    }
}
