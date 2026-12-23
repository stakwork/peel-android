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
}
