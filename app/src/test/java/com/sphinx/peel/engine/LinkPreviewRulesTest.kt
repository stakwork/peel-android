package com.sphinx.peel.engine

import org.json.JSONObject
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/// Which links load their pages unasked, and from where (stakwork/peel#816): each is a request from this device, to an
/// address someone else chose.
@RunWith(RobolectricTestRunner::class)
class LinkPreviewRulesTest {
    /// Public https names only: never this device, its network, an address, or plain http (iOS `Web.isPublic`).
    @Test fun `only a public https name is read`() {
        for (url in listOf("https://example.com/a", "https://www.airbnb.com", "https://sub.example.co.uk/x?y=1", "https://EXAMPLE.com.")) {
            assertTrue(url, LinkPreviewRules.isPublic(url))
        }
        for (url in listOf(
            "http://example.com", "https://user:pw@example.com", "https://localhost/", "https://printer.local",
            "https://nas.lan", "https://router.home.arpa", "https://svc.internal", "https://192.168.1.1", "https://10.0.0.1",
            "https://127.0.0.1", "https://127.1", "https://2130706433", "https://0x7f.1", "https://[::1]/", "https://intranet",
            "ftp://example.com", "not a url",
        )) {
            assertFalse(url, LinkPreviewRules.isPublic(url))
        }
    }

    private fun body(content: String, metadata: String? = null) =
        JSONObject().put("content", content).apply { metadata?.let { put("metadata", it) } }.toString()

    /// Words an agent chose: marked by the sending Mac, or from an older Peel only by their first word.
    @Test fun `an agent's words keep their links unread`() {
        val marked = """{"peel":{"v":1,"previews":false}}"""
        assertTrue(LinkPreviewRules.keepsLinksUnread("https://c.example", body("https://c.example", marked)))
        assertTrue(LinkPreviewRules.keepsLinksUnread("[Agent] https://c.example", body("[Agent] https://c.example")))
        assertFalse(LinkPreviewRules.keepsLinksUnread("https://c.example", body("https://c.example", """{"peel":{"v":1,"vision":true}}""")))
        assertFalse(LinkPreviewRules.keepsLinksUnread("see [Agent] https://c.example", body("see [Agent] https://c.example")))
    }

    /// Others' links load only in a direct message you have written in, not the agent's, with media on; never a tribe's.
    @Test fun `whose links load`() {
        assertTrue(LinkPreviewRules.othersLoad(isTribe = false, isAgent = false, autoDownload = true, youWroteThere = true))
        assertFalse(LinkPreviewRules.othersLoad(isTribe = true, isAgent = false, autoDownload = true, youWroteThere = true))
        assertFalse(LinkPreviewRules.othersLoad(isTribe = false, isAgent = true, autoDownload = true, youWroteThere = true))
        assertFalse(LinkPreviewRules.othersLoad(isTribe = false, isAgent = false, autoDownload = false, youWroteThere = true))
        assertFalse(LinkPreviewRules.othersLoad(isTribe = false, isAgent = false, autoDownload = true, youWroteThere = false))

        val link = "a https://a.example"
        assertTrue(LinkPreviewRules.loads(fromMe = true, othersLoad = false, keepsUnread = false, text = link))
        assertFalse(LinkPreviewRules.loads(fromMe = false, othersLoad = false, keepsUnread = false, text = link))
        assertTrue(LinkPreviewRules.loads(fromMe = false, othersLoad = true, keepsUnread = false, text = link))
        assertFalse(LinkPreviewRules.loads(fromMe = true, othersLoad = true, keepsUnread = true, text = link))
        val many = "list" + " https://b.example".repeat(LinkPreviewRules.MOST_PREVIEWS + 1)
        assertFalse(LinkPreviewRules.loads(fromMe = true, othersLoad = true, keepsUnread = false, text = many))
        val ten = "list" + " https://b.example".repeat(LinkPreviewRules.MOST_PREVIEWS)
        assertTrue(LinkPreviewRules.loads(fromMe = true, othersLoad = true, keepsUnread = false, text = ten))
    }
}
