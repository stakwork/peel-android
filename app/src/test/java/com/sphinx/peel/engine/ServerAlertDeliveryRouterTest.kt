package com.sphinx.peel.engine

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Calendar
import java.util.TimeZone

class ServerAlertDeliveryRouterTest {
    private val utc = TimeZone.getTimeZone("UTC")

    private fun utcMs(hour: Int, minute: Int): Long =
        Calendar.getInstance(utc).apply {
            set(2026, Calendar.DECEMBER, 19, hour, minute, 0)
            set(Calendar.MILLISECOND, 0)
        }.timeInMillis

    private fun sampleEvent(
        id: String = "msg_1",
        verdict: ServerEventVerdict = ServerEventVerdict.ALERT,
        severity: String = "normal",
        title: String = "Prod deploy waiting",
        summary: String? = "stakwork/strut#1430 passed checks.",
    ) = ServerEvent(
        origin = "https://strut.stakwork.stadeum.ai",
        id = id,
        dedupeKey = "proposal:prop_1",
        seq = 10L,
        kind = "proposal",
        severity = severity,
        title = title,
        summary = summary,
        rawJson = """{"id":"$id","seq":10}""",
        receivedAtMs = 1_766_100_000_000L,
        verdict = verdict,
    )

    @Test
    fun `mode overrides handle muted, disabled, all, and agent with per-server override`() {
        val noon = utcMs(12, 0)
        val global = GlobalServerAlertPreferences.DEFAULT

        // Muted suppresses even urgent alerts.
        val urgentEvent = sampleEvent(verdict = ServerEventVerdict.URGENT, severity = "urgent")
        val muted = ServerAlertDeliveryRouter.resolve(
            event = urgentEvent,
            globalPrefs = global,
            serverPrefs = PerServerAlertPreferences(enabled = true, mode = ServerAlertMode.MUTED),
            serverTitle = "Stakwork",
            nowMs = noon,
            timeZone = utc,
        )
        assertEquals(ServerAlertDeliveryChannel.SILENT, muted.channel)
        assertEquals("silent", muted.deliveredVia)
        assertFalse(muted.postsNotification)
        assertFalse(muted.speaksAloud)

        // Disabled behaves as muted even if mode is ALL.
        val disabled = ServerAlertDeliveryRouter.resolve(
            event = urgentEvent,
            globalPrefs = global,
            serverPrefs = PerServerAlertPreferences(enabled = false, mode = ServerAlertMode.ALL),
            serverTitle = "Stakwork",
            nowMs = noon,
            timeZone = utc,
        )
        assertEquals(ServerAlertDeliveryChannel.SILENT, disabled.channel)

        // Mode ALL promotes agent-filtered SILENT events to ALERT (banner).
        val silentEvent = sampleEvent(verdict = ServerEventVerdict.SILENT, severity = "normal")
        val allMode = ServerAlertDeliveryRouter.resolve(
            event = silentEvent,
            globalPrefs = global,
            serverPrefs = PerServerAlertPreferences(enabled = true, mode = ServerAlertMode.ALL),
            serverTitle = "Stakwork",
            nowMs = noon,
            timeZone = utc,
        )
        assertEquals(ServerAlertDeliveryChannel.BANNER, allMode.channel)
        assertTrue(allMode.postsNotification)
        assertEquals("[Stakwork] Prod deploy waiting", allMode.notificationTitle)

        // Mode AGENT keeps SILENT events silent even when per-server deliveryOverride is set.
        val agentSilent = ServerAlertDeliveryRouter.resolve(
            event = silentEvent,
            globalPrefs = global,
            serverPrefs = PerServerAlertPreferences(
                enabled = true,
                mode = ServerAlertMode.AGENT,
                deliveryOverride = ServerAlertDeliveryMethod.SOUND,
            ),
            serverTitle = "Stakwork",
            nowMs = noon,
            timeZone = utc,
        )
        assertEquals(ServerAlertDeliveryChannel.SILENT, agentSilent.channel)

        // Mode AGENT applies per-server deliveryOverride to non-silent verdicts.
        val agentOverride = ServerAlertDeliveryRouter.resolve(
            event = sampleEvent(verdict = ServerEventVerdict.ALERT),
            globalPrefs = GlobalServerAlertPreferences(sound = "chime"),
            serverPrefs = PerServerAlertPreferences(
                enabled = true,
                mode = ServerAlertMode.AGENT,
                deliveryOverride = ServerAlertDeliveryMethod.SOUND,
            ),
            serverTitle = "Stakwork",
            nowMs = noon,
            timeZone = utc,
        )
        assertEquals(ServerAlertDeliveryChannel.SOUND, agentOverride.channel)
        assertTrue(agentOverride.playsSound)
        assertEquals("chime", agentOverride.soundName)
    }

    @Test
    fun `quiet hours suppress non-urgent alerts while urgent and call fallback bypass`() {
        val global = GlobalServerAlertPreferences(
            digestDelivery = ServerAlertDeliveryMethod.BADGE,
            alertDelivery = ServerAlertDeliveryMethod.SOUND,
            urgentDelivery = ServerAlertDeliveryMethod.URGENT,
            quietHoursEnabled = true,
            quietStart = "22:00",
            quietEnd = "07:00",
            sound = "chime",
        )
        val server = PerServerAlertPreferences(enabled = true, mode = ServerAlertMode.AGENT)

        // Overnight window checks.
        assertTrue(ServerAlertDeliveryRouter.isWithinQuietHours(utcMs(23, 30), "22:00", "07:00", utc))
        assertTrue(ServerAlertDeliveryRouter.isWithinQuietHours(utcMs(6, 59), "22:00", "07:00", utc))
        assertFalse(ServerAlertDeliveryRouter.isWithinQuietHours(utcMs(7, 0), "22:00", "07:00", utc))
        assertFalse(ServerAlertDeliveryRouter.isWithinQuietHours(utcMs(15, 0), "22:00", "07:00", utc))

        // Same-day window checks.
        assertTrue(ServerAlertDeliveryRouter.isWithinQuietHours(utcMs(14, 0), "13:00", "17:00", utc))
        assertFalse(ServerAlertDeliveryRouter.isWithinQuietHours(utcMs(17, 0), "13:00", "17:00", utc))

        // Non-urgent alert at 23:30 is suppressed to silent.
        val suppressed = ServerAlertDeliveryRouter.resolve(
            event = sampleEvent(verdict = ServerEventVerdict.ALERT),
            globalPrefs = global,
            serverPrefs = server,
            serverTitle = "Stakwork",
            nowMs = utcMs(23, 30),
            timeZone = utc,
        )
        assertEquals(ServerAlertDeliveryChannel.SILENT, suppressed.channel)
        assertTrue(suppressed.suppressedByQuietHours)
        assertFalse(suppressed.postsNotification)
        assertFalse(suppressed.playsSound)

        // Urgent alert at 23:30 bypasses quiet hours.
        val urgent = ServerAlertDeliveryRouter.resolve(
            event = sampleEvent(verdict = ServerEventVerdict.URGENT, severity = "urgent"),
            globalPrefs = global,
            serverPrefs = server,
            serverTitle = "Stakwork",
            nowMs = utcMs(23, 30),
            timeZone = utc,
        )
        assertEquals(ServerAlertDeliveryChannel.URGENT, urgent.channel)
        assertFalse(urgent.suppressedByQuietHours)
        assertTrue(urgent.isTimeSensitive)
        assertTrue(urgent.playsSound)
        assertTrue(urgent.postsNotification)

        // Wave-one CALL falls back to URGENT and bypasses quiet hours.
        val callFallback = ServerAlertDeliveryRouter.resolve(
            event = sampleEvent(verdict = ServerEventVerdict.URGENT, severity = "urgent"),
            globalPrefs = GlobalServerAlertPreferences(
                urgentDelivery = ServerAlertDeliveryMethod.CALL,
                quietHoursEnabled = true,
                quietStart = "22:00",
                quietEnd = "07:00",
            ),
            serverPrefs = server,
            serverTitle = "Stakwork",
            nowMs = utcMs(23, 30),
            timeZone = utc,
        )
        assertEquals(ServerAlertDeliveryChannel.URGENT, callFallback.channel)
        assertEquals("urgent", callFallback.deliveredVia)
        assertTrue(callFallback.isTimeSensitive)
    }

    @Test
    fun `lockscreen privacy redacts body and routes banner to lockscreen channel`() {
        val noon = utcMs(12, 0)
        val event = sampleEvent(verdict = ServerEventVerdict.ALERT)

        val hiddenPreview = ServerAlertDeliveryRouter.resolve(
            event = event,
            globalPrefs = GlobalServerAlertPreferences(
                alertDelivery = ServerAlertDeliveryMethod.BANNER,
                lockscreenPreview = false,
            ),
            serverPrefs = PerServerAlertPreferences.DEFAULT,
            serverTitle = "Stakwork",
            showsText = true,
            isLocked = false,
            nowMs = noon,
            timeZone = utc,
        )
        assertEquals(ServerAlertDeliveryChannel.LOCKSCREEN, hiddenPreview.channel)
        assertEquals("lockscreen", hiddenPreview.deliveredVia)
        assertTrue(hiddenPreview.redactBody)
        assertTrue(hiddenPreview.postsNotification)
        assertEquals("Stakwork", hiddenPreview.notificationTitle)
        assertEquals(ServerAlertDeliveryRouter.DEFAULT_REDACTED_BODY, hiddenPreview.notificationBody)

        val locked = ServerAlertDeliveryRouter.resolve(
            event = event,
            globalPrefs = GlobalServerAlertPreferences(
                alertDelivery = ServerAlertDeliveryMethod.BANNER,
                lockscreenPreview = true,
            ),
            serverPrefs = PerServerAlertPreferences.DEFAULT,
            serverTitle = "Stakwork",
            showsText = true,
            isLocked = true,
            nowMs = noon,
            timeZone = utc,
        )
        assertEquals(ServerAlertDeliveryChannel.LOCKSCREEN, locked.channel)
        assertTrue(locked.redactBody)
        assertEquals("Peel", locked.notificationTitle)
        assertEquals(ServerAlertDeliveryRouter.DEFAULT_REDACTED_BODY, locked.notificationBody)
    }

    @Test
    fun `voice readout routing and badge-only delivery`() {
        val noon = utcMs(12, 0)
        val event = sampleEvent(verdict = ServerEventVerdict.ALERT)

        val voice = ServerAlertDeliveryRouter.resolve(
            event = event,
            globalPrefs = GlobalServerAlertPreferences(alertDelivery = ServerAlertDeliveryMethod.VOICE),
            serverPrefs = PerServerAlertPreferences.DEFAULT,
            serverTitle = "Stakwork",
            nowMs = noon,
            timeZone = utc,
        )
        assertEquals(ServerAlertDeliveryChannel.VOICE, voice.channel)
        assertEquals("voice", voice.deliveredVia)
        assertTrue(voice.speaksAloud)
        assertTrue(voice.postsNotification)
        assertFalse(voice.playsSound)
        assertEquals("Stakwork: Prod deploy waiting. stakwork/strut#1430 passed checks.", voice.spokenText)

        val badge = ServerAlertDeliveryRouter.resolve(
            event = sampleEvent(verdict = ServerEventVerdict.DIGEST),
            globalPrefs = GlobalServerAlertPreferences(digestDelivery = ServerAlertDeliveryMethod.BADGE),
            serverPrefs = PerServerAlertPreferences.DEFAULT,
            serverTitle = "Stakwork",
            nowMs = noon,
            timeZone = utc,
        )
        assertEquals(ServerAlertDeliveryChannel.BADGE, badge.channel)
        assertEquals("badge", badge.deliveredVia)
        assertTrue(badge.updatesBadge)
        assertFalse(badge.postsNotification)
        assertFalse(badge.speaksAloud)
    }
}
