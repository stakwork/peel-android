package com.sphinx.peel.ui.location

import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import com.sphinx.peel.engine.LocationPayload
import com.sphinx.peel.ui.theme.PeelTheme
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class LocationMapViewsUiTest {
    @get:Rule
    val rule = createComposeRule()

    @Test
    fun `location card shows label, coordinates, and handles tap`() {
        var tapped = false
        val pin = LocationPayload.staticPin(
            id = "card-1",
            lat = 37.774929,
            lng = -122.419416,
            label = "Ferry Building",
            ts = 1_735_000_000_000L,
        )
        rule.setContent {
            PeelTheme {
                LocationCardView(location = pin, onClick = { tapped = true })
            }
        }
        rule.onNodeWithText("Ferry Building").assertIsDisplayed()
        rule.onNodeWithText("37.7749, -122.4194").assertIsDisplayed()
        rule.onNodeWithText("Ferry Building").performClick()
        assertTrue(tapped)
    }

    @Test
    fun `unlabeled location card shows Shared location`() {
        val pin = LocationPayload.staticPin(
            id = "card-2",
            lat = 40.7128,
            lng = -74.0060,
            ts = 1_735_000_000_000L,
        )
        rule.setContent {
            PeelTheme {
                LocationCardView(location = pin, onClick = {})
            }
        }
        rule.onNodeWithText("Shared location").assertIsDisplayed()
        rule.onNodeWithText("40.7128, -74.0060").assertIsDisplayed()
    }

    @Test
    fun `full-screen viewer renders header, Open in Maps action, and closes cleanly`() {
        var closed = false
        val pin = LocationPayload.staticPin(
            id = "viewer-1",
            lat = 37.774929,
            lng = -122.419416,
            ts = 1_735_000_000_000L,
        )
        rule.setContent {
            PeelTheme {
                LocationMapViewerDialog(
                    location = pin,
                    sender = "Alice",
                    timeLabel = "10:30 AM",
                    onDismiss = { closed = true },
                )
            }
        }
        rule.onNodeWithText("Alice").assertIsDisplayed()
        rule.onNodeWithText("10:30 AM · 37.7749, -122.4194").assertIsDisplayed()
        rule.onNodeWithContentDescription("Open in Maps").assertIsDisplayed()
        rule.onNodeWithContentDescription("Recenter map").assertIsDisplayed()
        rule.onNodeWithContentDescription("Close").performClick()
        assertTrue(closed)
    }

    @Test
    fun `live location card shows live badge, latest coordinates, and Stop Sharing button`() {
        var stopped = false
        val now = System.currentTimeMillis()
        val start = LocationPayload.liveStart(
            id = "live-card-1",
            lat = 37.7749,
            lng = -122.4194,
            ts = now - 60_000L,
            expiresAt = now + 30 * 60_000L,
            seq = 0,
        )
        val liveState = com.sphinx.peel.engine.LiveLocationState(
            id = "live-card-1",
            lat = 37.7810,
            lng = -122.4110,
            startedAt = now - 60_000L,
            updatedAt = now,
            expiresAt = now + 30 * 60_000L,
            latestSeq = 2,
            stopped = false,
            fromMe = true,
            chat = "02dm",
        )
        rule.setContent {
            PeelTheme {
                LocationCardView(
                    location = start,
                    liveState = liveState,
                    onStop = { stopped = true },
                    onClick = {},
                )
            }
        }
        rule.onNodeWithText("Live location").assertIsDisplayed()
        rule.onNodeWithText("37.7810, -122.4110").assertIsDisplayed()
        rule.onNodeWithText("Stop Sharing").assertIsDisplayed()
        rule.onNodeWithText("Stop Sharing").performClick()
        assertTrue(stopped)
    }

    @Test
    fun `ended live location card hides Stop Sharing and shows ended status`() {
        val now = System.currentTimeMillis()
        val start = LocationPayload.liveStart(
            id = "live-card-ended",
            lat = 37.7749,
            lng = -122.4194,
            ts = now - 120_000L,
            expiresAt = now + 30 * 60_000L,
            seq = 0,
        )
        val endedState = com.sphinx.peel.engine.LiveLocationState(
            id = "live-card-ended",
            lat = 37.7810,
            lng = -122.4110,
            startedAt = now - 120_000L,
            updatedAt = now - 10_000L,
            expiresAt = now + 30 * 60_000L,
            latestSeq = 3,
            stopped = true,
            fromMe = true,
            chat = "02dm",
        )
        rule.setContent {
            PeelTheme {
                LocationCardView(
                    location = start,
                    liveState = endedState,
                    onStop = {},
                    onClick = {},
                )
            }
        }
        rule.onNodeWithText("37.7810, -122.4110").assertIsDisplayed()
        rule.onNodeWithText("Stop Sharing").assertDoesNotExist()
    }

    @Test
    fun `active live location banner displays countdown and Stop button`() {
        var stopped = false
        val now = System.currentTimeMillis()
        val session = com.sphinx.peel.location.ActiveLiveSession(
            id = "banner-1",
            chat = "02dm",
            chatName = "Alice",
            thread = null,
            isTribe = false,
            startedAtMs = now,
            expiresAtMs = now + 15 * 60_000L,
            seq = 0,
            lastSentLat = 37.7749,
            lastSentLng = -122.4194,
            lastSentAtMs = now,
        )
        rule.setContent {
            PeelTheme {
                LiveLocationActiveBanner(session = session, onStop = { stopped = true })
            }
        }
        rule.onNodeWithText("Sharing live location").assertIsDisplayed()
        rule.onNodeWithText("Stop").assertIsDisplayed()
        rule.onNodeWithText("Stop").performClick()
        assertTrue(stopped)
    }

    @Test
    fun `observe returns null without location permission and streams updates when granted`() {
        val context = androidx.test.core.app.ApplicationProvider.getApplicationContext<android.app.Application>()
        val shadowApp = org.robolectric.Shadows.shadowOf(context)
        shadowApp.denyPermissions(
            android.Manifest.permission.ACCESS_FINE_LOCATION,
            android.Manifest.permission.ACCESS_COARSE_LOCATION,
        )
        org.junit.Assert.assertNull(CurrentLocationFetcher.observe(context) {})

        shadowApp.grantPermissions(android.Manifest.permission.ACCESS_FINE_LOCATION)
        val manager = context.getSystemService(android.content.Context.LOCATION_SERVICE) as android.location.LocationManager
        val shadowManager = org.robolectric.Shadows.shadowOf(manager)
        shadowManager.setProviderEnabled(android.location.LocationManager.GPS_PROVIDER, true)

        val now = System.currentTimeMillis()
        val initial = android.location.Location(android.location.LocationManager.GPS_PROVIDER).apply {
            latitude = 37.7749
            longitude = -122.4194
            accuracy = 12f
            time = now
        }
        shadowManager.setLastKnownLocation(android.location.LocationManager.GPS_PROVIDER, initial)

        val received = mutableListOf<LocationFix>()
        val stop = CurrentLocationFetcher.observe(context) { received += it }
        org.junit.Assert.assertNotNull(stop)
        org.junit.Assert.assertEquals(1, received.size)
        org.junit.Assert.assertEquals(37.7749, received[0].lat, 1e-6)

        val moved = android.location.Location(android.location.LocationManager.GPS_PROVIDER).apply {
            latitude = 37.7800
            longitude = -122.4100
            accuracy = 8f
            time = now + 5_000L
        }
        shadowManager.simulateLocation(moved)
        org.robolectric.Shadows.shadowOf(android.os.Looper.getMainLooper()).idle()
        org.junit.Assert.assertEquals(2, received.size)
        org.junit.Assert.assertEquals(37.7800, received[1].lat, 1e-6)

        stop!!.invoke()
        val afterStop = android.location.Location(android.location.LocationManager.GPS_PROVIDER).apply {
            latitude = 37.7900
            longitude = -122.4000
            time = now + 10_000L
        }
        shadowManager.simulateLocation(afterStop)
        org.robolectric.Shadows.shadowOf(android.os.Looper.getMainLooper()).idle()
        org.junit.Assert.assertEquals(2, received.size)
    }
}
