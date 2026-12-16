package com.sphinx.peel.ui.dashboard

import android.view.View
import android.view.ViewGroup
import android.webkit.WebView
import androidx.activity.ComponentActivity
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsNotDisplayed
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import com.sphinx.peel.engine.KeptAppKey
import com.sphinx.peel.engine.OrgPageRequest
import com.sphinx.peel.engine.ScriptedWallet
import com.sphinx.peel.engine.WalletConnection
import com.sphinx.peel.engine.WalletConnections
import com.sphinx.peel.engine.WalletHost
import com.sphinx.peel.ui.apps.OrgPageScreen
import com.sphinx.peel.ui.page.PhoneWalletSheets
import com.sphinx.peel.ui.theme.PeelTheme
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf

/// Kept Apps pages (`KeptPage` + `KeptAppPages` + `OrgPageScreen(shown)`), composed over Robolectric's
/// WebView: hiding an open app to switch to Chats keeps the same WebView and wallet slot alive without
/// reloading, disables its Back handler while out of sight, and tears it down when evicted.
@RunWith(RobolectricTestRunner::class)
class KeptPageUiTest {
    @get:Rule val rule = createAndroidComposeRule<ComponentActivity>()

    private class Connections : WalletConnections {
        val rows = mutableMapOf<String, WalletConnection>()
        override fun connection(key: String) = rows[key]
        override fun save(connection: WalletConnection) { rows[connection.key] = connection }
    }

    private val host = WalletHost(Connections(), ScriptedWallet(), { 1_793_800_000_000L })
    private val boxUrl = "https://strut.invalid/lab"
    private val canvas = OrgPageRequest("$boxUrl/?app=canvas&solo=1", "tok", "box:$boxUrl", "strut", "Infinite Canvas")
    private val canvasKey = KeptAppKey.Box(boxUrl, "canvas")

    private fun webViews(): List<WebView> = rule.runOnIdle {
        fun walk(v: View): List<WebView> =
            if (v is WebView) listOf(v)
            else (v as? ViewGroup)?.let { g -> (0 until g.childCount).flatMap { walk(g.getChildAt(it)) } } ?: emptyList()
        walk(rule.activity.window.decorView)
    }

    @Test fun `switching away from an open app and back keeps the same WebView without reloading`() {
        val sheets = PhoneWalletSheets(CoroutineScope(Dispatchers.Unconfined))
        val keptApps = KeptAppPages(limit = 3)
        keptApps.open(canvasKey, canvas, "Infinite Canvas")
        var onAppsTab by mutableStateOf(true)

        rule.setContent {
            PeelTheme {
                for (entry in keptApps.entries) {
                    key(entry.page) {
                        val inFront = onAppsTab && keptApps.activeKey == entry.key
                        KeptPage(shown = inFront) {
                            OrgPageScreen(
                                entry.page, host, onClose = { keptApps.hide() }, sheets = sheets,
                                shown = inFront, inApps = true, title = entry.title,
                            )
                        }
                    }
                }
            }
        }

        val web = webViews().single()
        assertEquals(canvas.url, shadowOf(web).lastLoadedUrl)
        rule.onNodeWithText("Infinite Canvas").assertIsDisplayed()
        rule.onNodeWithContentDescription("Refresh").assertIsDisplayed()
        assertTrue(rule.activity.onBackPressedDispatcher.hasEnabledCallbacks())

        // Leave the app for Apps list, then switch to Chats: WebView stays alive and unplaced, Back off.
        rule.runOnIdle { keptApps.hide(); onAppsTab = false }
        rule.waitForIdle()
        rule.onNodeWithContentDescription("Refresh").assertIsNotDisplayed()
        assertTrue("the kept page was not closed", sheets.stillOpen)
        assertSame(web, webViews().single())
        assertFalse("a hidden app takes no Back", rule.activity.onBackPressedDispatcher.hasEnabledCallbacks())

        // Return to Apps and reopen Infinite Canvas: exact same WebView, not recreated or reloaded.
        rule.runOnIdle { onAppsTab = true; assertTrue(keptApps.show(canvasKey)) }
        rule.waitForIdle()
        rule.onNodeWithText("Infinite Canvas").assertIsDisplayed()
        rule.onNodeWithContentDescription("Refresh").assertIsDisplayed()
        assertSame("the same WebView, not loaded again", web, webViews().single())
        assertEquals(canvas.url, shadowOf(web).lastLoadedUrl)
        assertTrue(sheets.stillOpen)
        assertTrue(rule.activity.onBackPressedDispatcher.hasEnabledCallbacks())

        // Evicting the box disposes the page and closes its wallet slot.
        rule.runOnIdle { keptApps.evictUnlinkedBoxes { false } }
        rule.waitForIdle()
        assertTrue(webViews().isEmpty())
        assertFalse(sheets.stillOpen)
    }
}
