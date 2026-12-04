package com.sphinx.peel.engine

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/// iOS `AppsScreen`: what a tap opens, the words of an empty list.
class AppsOpenDecisionTest {
    private fun app(name: String, box: String?) = WorkspaceApp(null, name, name, box = box)

    @Test fun `an app on a box opens on its box`() {
        val onBox = app("board", "https://strut.acme.example.com")
        assertEquals(AppsOpenDecision.Tap.OnBox(onBox), AppsOpenDecision.tap(onBox))
    }

    @Test fun `an app on no box opens nothing`() {
        assertNull(AppsOpenDecision.tap(app("mine", null)))
    }

    @Test fun `unread names are the short names of the boxes that did not answer`() {
        assertEquals(listOf("acme"), AppsOpenDecision.unreadNames(listOf(BoxFixture.box("https://strut.acme.example.com"))))
    }

    @Test fun `the empty words`() {
        assertEquals(AppsOpenDecision.LINK_STADEUM, AppsOpenDecision.emptyText(true, emptyList()))
        assertEquals(AppsOpenDecision.LINK_STADEUM, AppsOpenDecision.emptyText(true, listOf("Acme")))
        assertEquals("Apps your Stadeum servers list show here.", AppsOpenDecision.emptyText(false, emptyList()))
        assertEquals("Acme, Beta did not answer. Pull to try again.", AppsOpenDecision.emptyText(false, listOf("Acme", "Beta")))
        assertEquals("Couldn't read Acme, Beta just now. Pull to try again.", AppsOpenDecision.unreadNote(listOf("Acme", "Beta")))
    }
}
