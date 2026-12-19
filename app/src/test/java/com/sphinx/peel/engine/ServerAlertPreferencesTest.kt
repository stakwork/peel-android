package com.sphinx.peel.engine

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class ServerAlertPreferencesTest {
    @Test
    fun `peel alert_prefs global and per-server JSON-string round-trip and legacy compatibility`() {
        val global = GlobalServerAlertPreferences(
            silentDelivery = ServerAlertDeliveryMethod.SILENT,
            digestDelivery = ServerAlertDeliveryMethod.BADGE,
            alertDelivery = ServerAlertDeliveryMethod.SOUND,
            urgentDelivery = ServerAlertDeliveryMethod.VOICE,
            quietHoursEnabled = true,
            quietStart = "22:30",
            quietEnd = "06:45",
            sound = "Glass",
            lockscreenPreview = false,
        )
        val globalJson = ServerAlertPreferenceItem.Global(global).toJsonString()
        assertTrue(globalJson.contains("\"scope\":\"global\""))
        assertEquals(ServerAlertPreferenceItem.Global(global), ServerAlertPreferenceItem.fromJsonString(globalJson))

        val server = PerServerAlertPreferences(
            enabled = true,
            mode = ServerAlertMode.AGENT,
            deliveryOverride = ServerAlertDeliveryMethod.URGENT,
        )
        val serverJson = ServerAlertPreferenceItem.Server(server).toJsonString()
        assertTrue(serverJson.contains("\"scope\":\"server\""))
        assertEquals(ServerAlertPreferenceItem.Server(server), ServerAlertPreferenceItem.fromJsonString(serverJson))

        // Stored inside PreferencesFile as plain JSON strings so legacy Sphinx apps pass them through.
        val host = ServerAlertPreferenceItem.serverIdentifier("https://strut.stakwork.stadeum.ai/")
        assertEquals("strut.stakwork.stadeum.ai", host)

        val file = PreferencesFile.empty()
        file.setAlertPrefsItem(PreferencesFile.ACCOUNT_WIDE, globalJson, 1000L)
        file.setAlertPrefsItem(host, serverJson, 1005L)

        val rawText = file.text()
        // Verify raw JSON items carry `value` as a String, not a nested object.
        val parsedRoot = JSONObject(rawText)
        val items = parsedRoot.getJSONArray("items")
        assertEquals(2, items.length())
        assertTrue(items.getJSONObject(0).get("value") is String)
        assertTrue(items.getJSONObject(1).get("value") is String)

        val reparsed = PreferencesFile.parse(rawText)
        assertEquals(2, reparsed.alertPrefsItems().size)
        assertEquals(globalJson, reparsed.alertPrefsItem(PreferencesFile.ACCOUNT_WIDE)?.jsonValue)
        assertEquals(serverJson, reparsed.alertPrefsItem(host)?.jsonValue)
    }

    @Test
    fun `PreferencesFile preserves unknown legacy keys alongside peel alert_prefs`() {
        val raw = """
            {
              "extra_top_field": "keep",
              "items": [
                {"key": "legacy_unknown_key", "identifier": "0", "date": "500", "value": "keep-me"},
                {"key": "peel.alert_prefs", "identifier": "0", "date": "1000", "value": "{\"alertDelivery\":\"banner\",\"digestDelivery\":\"badge\",\"lockscreenPreview\":true,\"quietEnd\":\"07:00\",\"quietHoursEnabled\":false,\"quietStart\":\"22:00\",\"scope\":\"global\",\"silentDelivery\":\"silent\",\"sound\":\"\",\"urgentDelivery\":\"urgent\"}"}
              ]
            }
        """.trimIndent()

        val file = PreferencesFile.parse(raw)
        val updatedGlobal = GlobalServerAlertPreferences(alertDelivery = ServerAlertDeliveryMethod.VOICE)
        file.setAlertPrefsItem(
            PreferencesFile.ACCOUNT_WIDE,
            ServerAlertPreferenceItem.Global(updatedGlobal).toJsonString(),
            2000L,
        )

        val out = PreferencesFile.parse(file.text())
        assertEquals("keep", JSONObject(out.text()).getString("extra_top_field"))
        assertEquals("keep-me", out.entry("legacy_unknown_key")?.first)
        val decoded = ServerAlertPreferenceItem.fromJsonString(out.alertPrefsItem(PreferencesFile.ACCOUNT_WIDE)!!.jsonValue)
        assertEquals(ServerAlertPreferenceItem.Global(updatedGlobal), decoded)
    }

    @Test
    fun `PreferencesMerge decideAlertPrefs performs last-write-wins per identifier`() {
        val oldGlobal = GlobalServerAlertPreferences(alertDelivery = ServerAlertDeliveryMethod.BANNER)
        val newGlobal = GlobalServerAlertPreferences(alertDelivery = ServerAlertDeliveryMethod.VOICE, quietHoursEnabled = true)
        val oldServer = PerServerAlertPreferences(enabled = true, mode = ServerAlertMode.AGENT)
        val newServer = PerServerAlertPreferences(enabled = false, mode = ServerAlertMode.MUTED, deliveryOverride = ServerAlertDeliveryMethod.SILENT)

        val host = "strut.stakwork.stadeum.ai"
        val file = PreferencesFile.empty()
        file.setAlertPrefsItem(PreferencesFile.ACCOUNT_WIDE, ServerAlertPreferenceItem.Global(oldGlobal).toJsonString(), 1000L)
        file.setAlertPrefsItem(host, ServerAlertPreferenceItem.Server(newServer).toJsonString(), 2000L)

        // Newer local global pref -> Upload
        val localGlobal = ServerAlertPrefsStore.Entry(ServerAlertPreferenceItem.Global(newGlobal), 1500L)
        val globalOutcome = PreferencesMerge.decideAlertPrefs(
            file.alertPrefsItem(PreferencesFile.ACCOUNT_WIDE),
            localGlobal,
            nowSeconds = 2500L,
        )
        assertTrue(globalOutcome is PreferencesMerge.AlertPrefsOutcome.Upload)
        assertEquals(localGlobal, (globalOutcome as PreferencesMerge.AlertPrefsOutcome.Upload).entry)

        // Newer remote server pref -> Take
        val localServer = ServerAlertPrefsStore.Entry(ServerAlertPreferenceItem.Server(oldServer), 1200L)
        val serverOutcome = PreferencesMerge.decideAlertPrefs(
            file.alertPrefsItem(host),
            localServer,
            nowSeconds = 2500L,
        )
        assertTrue(serverOutcome is PreferencesMerge.AlertPrefsOutcome.Take)
        assertEquals(
            ServerAlertPrefsStore.Entry(ServerAlertPreferenceItem.Server(newServer), 2000L),
            (serverOutcome as PreferencesMerge.AlertPrefsOutcome.Take).entry,
        )

        // Same value & date -> Nothing
        val sameOutcome = PreferencesMerge.decideAlertPrefs(
            file.alertPrefsItem(host),
            ServerAlertPrefsStore.Entry(ServerAlertPreferenceItem.Server(newServer), 2000L),
            nowSeconds = 2500L,
        )
        assertEquals(PreferencesMerge.AlertPrefsOutcome.Nothing, sameOutcome)
    }

    @Test
    fun `ServerAlertPrefsStore encodes and decodes multiple identifiers`() {
        val entries = mapOf(
            PreferencesFile.ACCOUNT_WIDE to ServerAlertPrefsStore.Entry(
                ServerAlertPreferenceItem.Global(GlobalServerAlertPreferences(sound = "Ping")),
                100L,
            ),
            "strut.stakwork.stadeum.ai" to ServerAlertPrefsStore.Entry(
                ServerAlertPreferenceItem.Server(PerServerAlertPreferences(enabled = true, mode = ServerAlertMode.ALL)),
                200L,
            ),
        )
        val encoded = ServerAlertPrefsStore.encode(entries)
        val decoded = ServerAlertPrefsStore.decode(encoded)
        assertEquals(entries, decoded)
    }

    @Test
    fun `ServerAlertSummary formats per-server status lines`() {
        val counts = ServerEventCounts(allowedToday = 3, totalSaved = 28, silentSaved = 25)
        assertEquals(
            "Filtered by your agent · 3 allowed today, 28 saved",
            ServerAlertSummary.statusLine(PerServerAlertPreferences(enabled = true, mode = ServerAlertMode.AGENT), counts),
        )
        assertEquals(
            "All alerts enabled · 3 allowed today, 28 saved",
            ServerAlertSummary.statusLine(PerServerAlertPreferences(enabled = true, mode = ServerAlertMode.ALL), counts),
        )
        assertEquals(
            "Muted · 3 allowed today, 28 saved",
            ServerAlertSummary.statusLine(PerServerAlertPreferences(enabled = false, mode = ServerAlertMode.AGENT), counts),
        )
        assertEquals(
            "Filtered by your agent · No events yet",
            ServerAlertSummary.statusLine(PerServerAlertPreferences(), ServerEventCounts.ZERO),
        )
    }
}
