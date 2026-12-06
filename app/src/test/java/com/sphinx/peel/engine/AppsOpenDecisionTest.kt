package com.sphinx.peel.engine

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/// Apps list decisions: what a tap opens, unread server names, and empty-state copy.
class AppsOpenDecisionTest {
    private fun boxApp(name: String, box: String = "https://peel.stakwork.ai") = WorkspaceApp(null, name, name, box = box)

    @Test fun `a linked server's app opens on its box, anything else opens nothing`() {
        val app = boxApp("board")
        assertEquals(AppsOpenDecision.Tap.OnBox(app), AppsOpenDecision.tap(app))
        assertNull(AppsOpenDecision.tap(WorkspaceApp(null, "mine", "Mine")))
    }

    @Test fun `unread names are those of linked servers that did not answer`() {
        val peel = BoxFixture.box("https://peel.stakwork.ai")
        assertEquals(listOf("peel"), AppsOpenDecision.unreadNames(listOf(peel)))
    }

    @Test fun `the empty words`() {
        assertEquals(BoxWords.HOW_TO_LINK, AppsOpenDecision.emptyText(true, emptyList()))
        assertEquals(BoxWords.HOW_TO_LINK, AppsOpenDecision.emptyText(true, listOf("peel")))
        assertEquals("Apps from your Stadeum servers show here.", AppsOpenDecision.emptyText(false, emptyList()))
        assertEquals("peel, beta did not answer. Pull to try again.", AppsOpenDecision.emptyText(false, listOf("peel", "beta")))
        assertEquals("Couldn't read peel, beta just now. Pull to try again.", AppsOpenDecision.unreadNote(listOf("peel", "beta")))
    }
}
