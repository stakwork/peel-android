package com.sphinx.peel.ui.components

import androidx.compose.ui.text.LinkAnnotation
import androidx.compose.ui.unit.sp
import com.sphinx.peel.engine.AppLinkHandler
import com.sphinx.peel.ui.theme.LightPeelPalette
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/// A link tapped in a message goes to the one handler of the app (`LocalLinkOpener`, iOS `\.openURL`): non-Peel HTTPS links
/// (including legacy Hive URLs) go straight to the system browser.
@RunWith(RobolectricTestRunner::class)
class MessageTextLinkTest {
    /// Taps every link in `text` as drawn, in order, through `openLink`.
    private fun tapAll(text: String, openLink: (String) -> Unit) {
        val drawn = attributed(text, emptySet(), LightPeelPalette, 14.sp, openLink)
        drawn.getLinkAnnotations(0, drawn.length).forEach { range ->
            val link = range.item as LinkAnnotation.Url
            link.linkInteractionListener!!.onClick(link)
        }
    }

    @Test fun `https links including legacy hive urls go straight to the system browser`() {
        val system = mutableListOf<String>()
        val handler = AppLinkHandler(system = { system += it })
        tapAll("see https://hive.sphinx.chat/w/acme/apps/board and [docs](https://example.com/docs)", handler::open)
        assertEquals(listOf("https://hive.sphinx.chat/w/acme/apps/board", "https://example.com/docs"), system)
    }

    @Test fun `only https links are links at all`() {
        val opened = mutableListOf<String>()
        tapAll("http://hive.sphinx.chat/w/acme/apps/board and javascript:alert(1) and tel:1", opened::add)
        assertTrue(opened.toString(), opened.isEmpty())
    }
}
