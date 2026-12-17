package com.sphinx.peel.engine

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/// A linked box's app link tapped in a message (a tribe alert's "Chat with Jamie", iOS `BoxLink.appLink(from:)`): matched to the box
/// it points at, its `strut.` counterpart included, and opened in Peel as the box's member; anything else goes on to the browser.
class BoxAppLinkTest {
    private val root = BoxFixture.box("https://peel.stadeum.ai")
    private val strutHost = BoxFixture.box("https://strut.peel.stadeum.ai")

    @Test fun `an app link on the box or its strut counterpart names the app and its input`() {
        val alert = "https://strut.peel.stadeum.ai/?app=stadeum%2Fdevops%2Fapp&input=page%3Dinventory%26jamie%3D1"
        val link = root.appLink(alert)!!
        assertEquals("stadeum/devops/app", link.app.app)
        assertEquals("page=inventory&jamie=1", link.input)
        assertEquals("board", strutHost.appLink("https://strut.peel.stadeum.ai/?app=board")!!.app.app)
        assertEquals("board", strutHost.appLink("https://peel.stadeum.ai/?app=board")!!.app.app)
        assertEquals("board", root.appLink("https://peel.stadeum.ai/?app=board")!!.app.app)
    }

    @Test fun `no other host, scheme, path or query is the box's app`() {
        assertNull(root.appLink("https://other.stadeum.ai/?app=board"))
        assertNull(root.appLink("https://evil.strut.peel.stadeum.ai/?app=board"))
        assertNull(root.appLink("http://strut.peel.stadeum.ai/?app=board"))
        assertNull(root.appLink("https://peel.stadeum.ai/?wf=infra-health-check&run=123"))
        assertNull(root.appLink("https://example.com/?app=board"))
    }

    @Test fun `the handler opens a box app in Peel and sends everything else on`() {
        val system = mutableListOf<String>()
        val opened = mutableListOf<String>()
        val handler = AppLinkHandler(
            system = { system += it },
            boxApp = { url -> (root.appLink(url) != null).also { if (it) opened += url } },
        )
        handler.open("https://strut.peel.stadeum.ai/?app=board")
        handler.open("https://example.com/?app=board")
        assertEquals(listOf("https://strut.peel.stadeum.ai/?app=board"), opened)
        assertEquals(listOf("https://example.com/?app=board"), system)
    }
}
