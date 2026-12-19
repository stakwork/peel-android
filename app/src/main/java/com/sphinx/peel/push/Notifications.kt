package com.sphinx.peel.push

import android.Manifest
import androidx.annotation.StringRes
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import com.sphinx.peel.MainActivity
import com.sphinx.peel.R
import com.sphinx.peel.engine.ServerAlertDeliveryChannel
import com.sphinx.peel.engine.ServerAlertDeliveryDecision
import com.sphinx.peel.engine.ServerEvent
import com.sphinx.peel.engine.ServerEventInteraction

/// What a notification is about; one channel each, so the system's own
/// settings can silence them separately (iOS: message, payments thread,
/// "Started a call", `Notifier.swift`).
enum class NotificationKind(val channelId: String, @StringRes val label: Int, val importance: Int) {
    MESSAGES("messages", R.string.misc_notif_messages, NotificationManager.IMPORTANCE_HIGH),
    PAYMENTS("payments", R.string.misc_notif_payments, NotificationManager.IMPORTANCE_HIGH),
    CALLS("calls", R.string.misc_notif_calls, NotificationManager.IMPORTANCE_HIGH),
    /// The quiet, ongoing one a running call holds (`CallService`).
    ONGOING_CALL("ongoing_call", R.string.misc_notif_ongoing, NotificationManager.IMPORTANCE_LOW),
    /// Stadeum server alerts (normal priority).
    SERVER_ALERTS("server_alerts", R.string.misc_notif_server_alerts, NotificationManager.IMPORTANCE_DEFAULT),
    /// Stadeum server alerts marked urgent (high priority, bypasses quiet hours).
    SERVER_ALERTS_URGENT("server_alerts_urgent", R.string.misc_notif_server_alerts_urgent, NotificationManager.IMPORTANCE_HIGH),
}

/// Posts Peel's notifications. Ported from PeelUI's `Notifier.swift` in
/// what it shows (a message, a payment request/sats received, a call
/// someone started) and where a tap goes (its chat; Payments for money);
/// the policy of *what* notifies (past the read marker, not muted, not the
/// chat in view) is `MessageNotifier`.
object Notifications {
    /// Intent extras `MainActivity` reads to open the right place.
    const val EXTRA_CHAT = "com.sphinx.peel.extra.CHAT"
    const val EXTRA_OPEN_PAYMENTS = "com.sphinx.peel.extra.PAYMENTS"
    const val EXTRA_JOIN_CALL = "com.sphinx.peel.extra.JOIN_CALL"
    const val EXTRA_SERVER_ALERT_ORIGIN = "com.sphinx.peel.extra.SERVER_ALERT_ORIGIN"
    const val EXTRA_SERVER_ALERT_ID = "com.sphinx.peel.extra.SERVER_ALERT_ID"
    const val EXTRA_SERVER_ALERT_INTERACTION = "com.sphinx.peel.extra.SERVER_ALERT_INTERACTION"
    const val EXTRA_SERVER_ALERT_NOTIF_ID = "com.sphinx.peel.extra.SERVER_ALERT_NOTIF_ID"

    private val GENERIC_ID = "generic".hashCode()
    const val CALL_NOTIFICATION_ID = 7001
    const val ONGOING_CALL_NOTIFICATION_ID = 7002
    const val CALL_ENDED_NOTIFICATION_ID = 7003

    fun createChannels(context: Context) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return
        val manager = context.getSystemService(NotificationManager::class.java)
        for (kind in NotificationKind.values()) {
            manager.createNotificationChannel(NotificationChannel(kind.channelId, context.getString(kind.label), kind.importance))
        }
    }

    /// POST_NOTIFICATIONS is a runtime permission from Android 13 on.
    fun permitted(context: Context): Boolean =
        Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU ||
            ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED

    /// The intent a tap runs: opens `MainActivity` on `chat` (or Payments).
    fun openIntent(
        context: Context,
        chat: String? = null,
        payments: Boolean = false,
        joinCall: Boolean = false,
        requestCode: Int = chat?.hashCode() ?: if (payments) 1 else 0,
    ): PendingIntent {
        val intent = Intent(context, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
            chat?.let { putExtra(EXTRA_CHAT, it) }
            if (payments) putExtra(EXTRA_OPEN_PAYMENTS, true)
            if (joinCall) putExtra(EXTRA_JOIN_CALL, true)
        }
        return PendingIntent.getActivity(
            context, requestCode, intent, PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
    }

    /// A message notification, one per chat (a newer one replaces it).
    fun showMessage(context: Context, chat: String, title: String, text: String) {
        // The real notification replaces a push's per-chat one (same id); a
        // push that could not name its chat posted the generic one: drop it.
        NotificationManagerCompat.from(context).cancel(GENERIC_ID)
        post(context, chat.hashCode(), builder(context, NotificationKind.MESSAGES, title, text)
            .setContentIntent(openIntent(context, chat = chat))
            .setCategory(NotificationCompat.CATEGORY_MESSAGE)
            .setGroup("messages")
            .build())
    }

    fun showPayment(context: Context, title: String, text: String, chat: String? = null) {
        post(context, "payments".hashCode(), builder(context, NotificationKind.PAYMENTS, title, text)
            .setContentIntent(if (chat != null) openIntent(context, chat = chat) else openIntent(context, payments = true))
            .setCategory(NotificationCompat.CATEGORY_EVENT)
            .build())
    }

    /// Posts an evaluated Stadeum server alert notification honoring wave-one
    /// [ServerAlertDeliveryDecision] (channel priority, sound, lockscreen visibility,
    /// tap-to-open interaction, and quick feedback actions).
    fun showServerAlert(
        context: Context,
        event: ServerEvent,
        decision: ServerAlertDeliveryDecision,
    ) {
        if (!decision.postsNotification) return
        val kind = if (decision.channel == ServerAlertDeliveryChannel.URGENT || decision.isTimeSensitive) {
            NotificationKind.SERVER_ALERTS_URGENT
        } else {
            NotificationKind.SERVER_ALERTS
        }
        val notificationId = ("server_alert:" + event.storageKey).hashCode()
        val openIntent = Intent(context, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
            putExtra(EXTRA_SERVER_ALERT_ORIGIN, event.origin)
            putExtra(EXTRA_SERVER_ALERT_ID, event.id)
            putExtra(EXTRA_SERVER_ALERT_INTERACTION, ServerEventInteraction.OPENED.raw)
        }
        val contentPendingIntent = PendingIntent.getActivity(
            context,
            notificationId,
            openIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )

        fun feedbackIntent(interaction: ServerEventInteraction, salt: Int): PendingIntent {
            val intent = Intent(context, ServerAlertActionReceiver::class.java).apply {
                putExtra(EXTRA_SERVER_ALERT_ORIGIN, event.origin)
                putExtra(EXTRA_SERVER_ALERT_ID, event.id)
                putExtra(EXTRA_SERVER_ALERT_INTERACTION, interaction.raw)
                putExtra(EXTRA_SERVER_ALERT_NOTIF_ID, notificationId)
            }
            return PendingIntent.getBroadcast(
                context,
                notificationId xor salt,
                intent,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
            )
        }

        val notifBuilder = builder(context, kind, decision.notificationTitle, decision.notificationBody)
            .setContentIntent(contentPendingIntent)
            .setGroup("server_alerts")
            .setSilent(!decision.playsSound)
            .setPriority(
                if (kind == NotificationKind.SERVER_ALERTS_URGENT) {
                    NotificationCompat.PRIORITY_HIGH
                } else {
                    NotificationCompat.PRIORITY_DEFAULT
                },
            )
            .setCategory(
                if (kind == NotificationKind.SERVER_ALERTS_URGENT) {
                    NotificationCompat.CATEGORY_ALARM
                } else {
                    NotificationCompat.CATEGORY_STATUS
                },
            )
            .setVisibility(
                if (decision.redactBody) {
                    NotificationCompat.VISIBILITY_PRIVATE
                } else {
                    NotificationCompat.VISIBILITY_PUBLIC
                },
            )
            .addAction(
                0,
                context.getString(R.string.misc_notif_server_alert_wanted),
                feedbackIntent(ServerEventInteraction.WANTED, 0x101),
            )
            .addAction(
                0,
                context.getString(R.string.misc_notif_server_alert_noisy),
                feedbackIntent(ServerEventInteraction.NOISY, 0x202),
            )

        if (decision.redactBody) {
            val publicVersion = NotificationCompat.Builder(context, kind.channelId)
                .setSmallIcon(R.drawable.ic_notification)
                .setContentTitle(context.getString(R.string.misc_notif_server_alerts))
                .setContentText(context.getString(R.string.misc_notif_server_alert_hidden))
                .build()
            notifBuilder.setPublicVersion(publicVersion)
        }

        post(context, notificationId, notifBuilder.build())
    }

    /// A call someone started: full-screen on a locked screen, with a Join
    /// action. Not a ring (iOS shows "Started a call" the same way: no
    /// CallKit), but it can take the whole screen like one.
    fun showIncomingCall(context: Context, chat: String, who: String) {
        val open = openIntent(context, chat = chat, joinCall = true, requestCode = ("call" + chat).hashCode())
        post(context, CALL_NOTIFICATION_ID, builder(context, NotificationKind.CALLS, who, context.getString(R.string.misc_notif_started_call))
            .setContentIntent(open)
            .setFullScreenIntent(open, true)
            .addAction(0, context.getString(R.string.misc_notif_join), open)
            .setCategory(NotificationCompat.CATEGORY_CALL)
            .setPriority(NotificationCompat.PRIORITY_MAX)
            .setTimeoutAfter(60_000)
            .setAutoCancel(true)
            .build())
    }

    /// Takes down what is still showing for a chat (its message notification, which `showMessage` and
    /// `showPush` post under the chat's id): a removed contact's (PeelUI `notifier.removeDelivered`).
    fun cancelChat(context: Context, chat: String) =
        NotificationManagerCompat.from(context).cancel(chat.hashCode())

    fun cancelIncomingCall(context: Context) =
        NotificationManagerCompat.from(context).cancel(CALL_NOTIFICATION_ID)

    /// The notification a push shows when its payload carries nothing but
    /// an encrypted child index: iOS' generic line, "You have new messages".
    fun showGeneric(context: Context, body: String? = null) {
        showPush(context, PushContent(PushContent.TITLE, body ?: context.getString(R.string.misc_notif_new_messages), null))
    }

    /// A push's own notification: the chat's id (and a tap into it) when the
    /// push could be resolved to a chat, so the real MQTT notification for
    /// that chat ([showMessage]) replaces it; else the one generic id.
    fun showPush(context: Context, content: PushContent) {
        val chat = content.route?.chat
        post(context, chat?.hashCode() ?: GENERIC_ID, builder(context, NotificationKind.MESSAGES, content.title, content.body)
            .setContentIntent(if (chat != null) openIntent(context, chat = chat) else openIntent(context))
            .setCategory(NotificationCompat.CATEGORY_MESSAGE)
            .build())
    }

    /// The quiet, ongoing notification the call service holds: a running
    /// clock from [whenMs], Mute/Unmute (only with a microphone to mute: [micOn]
    /// is null before the call has one) and Leave, both handled by `CallService`
    /// straight into `CallController`.
    fun ongoingCall(context: Context, title: String, chat: String?, whenMs: Long, micOn: Boolean?): Notification {
        val flags = PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        fun action(code: Int, name: String) = PendingIntent.getService(
            context, code, Intent(context, com.sphinx.peel.call.CallService::class.java).setAction(name), flags,
        )
        val builder = builder(context, NotificationKind.ONGOING_CALL, title, context.getString(R.string.misc_notif_call_in_progress))
            .setContentIntent(openIntent(context, chat = chat, requestCode = 2))
            .setOngoing(true)
            .setAutoCancel(false)
            .setOnlyAlertOnce(true)
            .setWhen(whenMs)
            .setShowWhen(true)
            .setUsesChronometer(true)
            .setForegroundServiceBehavior(NotificationCompat.FOREGROUND_SERVICE_IMMEDIATE)
            .setCategory(NotificationCompat.CATEGORY_CALL)
        if (micOn != null) {
            builder.addAction(0, context.getString(if (micOn) R.string.misc_call_mute else R.string.misc_call_unmute), action(4, com.sphinx.peel.call.CallService.ACTION_MUTE))
        }
        return builder.addAction(0, context.getString(R.string.misc_notif_leave), action(3, com.sphinx.peel.call.CallService.ACTION_STOP)).build()
    }

    /// A call that ended while Peel was in the background (or with the process):
    /// said once, a tap opens the app (which shows the same line as a banner).
    fun callEnded(context: Context, text: String) {
        post(context, CALL_ENDED_NOTIFICATION_ID, builder(context, NotificationKind.CALLS, context.getString(R.string.misc_notif_call_ended), text)
            .setContentIntent(openIntent(context, requestCode = 5))
            .setCategory(NotificationCompat.CATEGORY_STATUS)
            .build())
    }

    fun cancelCallEnded(context: Context) =
        NotificationManagerCompat.from(context).cancel(CALL_ENDED_NOTIFICATION_ID)

    /// Quietly updates the ongoing-call notification the foreground service holds.
    @android.annotation.SuppressLint("MissingPermission") // `permitted` checks POST_NOTIFICATIONS
    fun updateOngoingCall(context: Context, notification: Notification) {
        if (!permitted(context)) return
        runCatching { NotificationManagerCompat.from(context).notify(ONGOING_CALL_NOTIFICATION_ID, notification) }
    }

    /// The notification a screen share's capture service shows (Android
    /// requires one while the screen is being captured).
    fun sharingScreen(context: Context, title: String): Notification =
        builder(context, NotificationKind.ONGOING_CALL, title, context.getString(R.string.misc_notif_sharing))
            .setContentIntent(openIntent(context, chat = null, requestCode = 2))
            .setOngoing(true)
            .setCategory(NotificationCompat.CATEGORY_CALL)
            .build()

    private fun builder(context: Context, kind: NotificationKind, title: String, text: String) =
        NotificationCompat.Builder(context, kind.channelId)
            .setSmallIcon(R.drawable.ic_notification)
            .setContentTitle(title)
            .setContentText(text)
            .setStyle(NotificationCompat.BigTextStyle().bigText(text))
            .setAutoCancel(true)
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .setVisibility(NotificationCompat.VISIBILITY_PRIVATE)

    @android.annotation.SuppressLint("MissingPermission") // `permitted` checks POST_NOTIFICATIONS just below
    private fun post(context: Context, id: Int, notification: Notification) {
        if (!permitted(context)) return
        createChannels(context)
        runCatching { NotificationManagerCompat.from(context).notify(id, notification) }
    }
}
