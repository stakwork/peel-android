package com.sphinx.peel.engine

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/// Ports of iOS `OrgPageTests` (`OrgPage.hiveApp`, sharing an app) and `StadeumTests` (`opening`, `tap`, `opensFromTribe`), and the
/// app-wide link handler of `MainTabs`.
class OpeningsTest {
    private val acme = StadeumPeer("acme", "https://acme.sphinx.chat:3355/lab", "jwt-acme", "Acme")
    private fun openings(live: List<StadeumPeer> = listOf(acme), connected: Boolean = true) = Openings(live, connected)
    private fun app(name: String, peer: String? = "sphinx") = WorkspaceApp(peer, name, name)

    // MARK: Hive's link for an app

    @Test fun `a shared app is Hive's page for it and opens the same app it came from`() {
        for (name in listOf("board", "acme/hvac/invoices", "a.b-c_d/x9")) {
            val link = app(name).shareLink()!!
            assertEquals(link, OrgPage.app(name, "sphinx"), OrgPage.hiveApp(link))
        }
    }

    @Test fun `a link that is not Hive's page for an app opens nothing`() {
        for (link in listOf(
            "http://hive.sphinx.chat/w/sphinx/apps/board",
            "https://example.com/w/sphinx/apps/board",
            "https://hive.sphinx.chat.evil.com/w/sphinx/apps/board",
            "https://evil.com/hive.sphinx.chat/w/sphinx/apps/board",
            "https://user@hive.sphinx.chat/w/sphinx/apps/board",
            "https://hive.sphinx.chat:8443/w/sphinx/apps/board",
            "https://hive.sphinx.chat:443/w/sphinx/apps/board",
            "https://hive.sphinx.chat/w/sphinx/apps/",
            "https://hive.sphinx.chat/w/sphinx/apps",
            "https://hive.sphinx.chat/w/sphinx/apps/board/",
            "https://hive.sphinx.chat/w/sphinx/apps/v2",
            "https://hive.sphinx.chat/w/sphinx/apps/acme/v2/board",
            "https://hive.sphinx.chat/w/sphinx/apps/data.db",
            "https://hive.sphinx.chat/w/sphinx/apps/..",
            "https://hive.sphinx.chat/w/sphinx/apps/a/../b",
            "https://hive.sphinx.chat/w/sphinx/apps/a%2Fb",
            "https://hive.sphinx.chat/w/sphinx/apps/%40acme",
            "https://hive.sphinx.chat/w/sphinx/apps/board/extra//more",
            "https://hive.sphinx.chat/w/sphinx/tasks/board",
            "https://hive.sphinx.chat/x/sphinx/apps/board",
            "https://hive.sphinx.chat/w/-bad/apps/board",
            "https://hive.sphinx.chat/w/acme",
            "not a url",
            "",
        )) assertNull(link, OrgPage.hiveApp(link))
    }

    @Test fun `the scheme and host ignore case and the query and fragment are ignored`() {
        for (link in listOf(
            "HTTPS://HIVE.SPHINX.CHAT/w/sphinx/apps/board",
            "https://hive.sphinx.chat/w/sphinx/apps/board?input=view-2",
            "https://hive.sphinx.chat/w/sphinx/apps/board#top",
        )) assertEquals(link, OrgPage("sphinx", "app", "board"), OrgPage.hiveApp(link))
    }

    @Test fun `another hive is another host`() {
        assertEquals(OrgPage.app("board", "acme"), OrgPage.hiveApp("https://hive.example.org/w/acme/apps/board", hive = "https://hive.example.org"))
        assertNull(OrgPage.hiveApp("https://hive.sphinx.chat/w/acme/apps/board", hive = "https://hive.example.org"))
    }

    // MARK: Opening

    @Test fun `an app opens on its workspaces own strut with its token`() {
        val opened = (openings().opening(WorkspaceApp("acme", "hive/board", "Board")) as Opening.Page).request
        assertEquals("https://acme.sphinx.chat:3355/lab/?app=hive%2Fboard&solo=1", opened.url)
        assertEquals("acme", opened.peer)
        assertEquals("Acme", opened.workspace)
        assertEquals("Board", opened.title)
        assertEquals("Bearer jwt-acme", opened.request.headers["Authorization"])
        // Never described with its token.
        assertFalse("$opened".contains("jwt"))
        assertFalse(openings().opening(WorkspaceApp("acme", "x", "X")).toString().contains("jwt"))
    }

    @Test fun `something opens on its orgs own strut or says why not`() {
        val file = AgentHandle.file("/peers/acme/jobs/peer%2Fj-1/files/plan.md")!!
        // No Stadeum here yet, or Stadeum no longer knows this device.
        assertEquals(Opening.ConnectFirst, openings(emptyList(), connected = false).opening(file))
        val page = (openings().opening(file) as Opening.Page).request
        assertEquals("https://acme.sphinx.chat:3355/lab/?artifact=%2Fjobs%2Fpeer%252Fj-1%2Ffiles%2Fplan.md&solo=1", page.url)
        assertEquals("jwt-acme", page.request.headers["Authorization"]?.removePrefix("Bearer "))
        assertEquals("Acme", page.workspace)
        assertNull(page.title)
        // Titled by what the caller names; the token still hidden.
        val titled = (openings().opening(file, title = "Plan") as Opening.Page).request
        assertEquals("Plan", titled.title)
        assertFalse("$titled".contains("jwt") || "$titled".contains("Plan"))
        // An org this device holds no token for; one of the brain's own, which only the Mac reaches.
        assertEquals(Opening.NotPaired("globex"), openings().opening(AgentHandle.file("/peers/globex/jobs/j/files/a.md")!!))
        assertEquals(Opening.OnMac, openings().opening(AgentHandle.file("/jobs/j/files/a.md")!!))
        assertEquals(Opening.OnMac, openings().opening(AgentHandle.app("reports")!!))
        assertEquals(Opening.OnMac, openings().opening(WorkspaceApp(null, "mine", "Mine")))
        // A workspace whose address is no address does not open.
        assertEquals(Opening.NotPaired("acme"), Openings(listOf(StadeumPeer("acme", "not a url", "t", null)), true).opening(file))
    }

    @Test fun `a revoked or absent pairing says to connect first, a paired one without that org says not paired`() {
        val page = OrgPage.app("board", "acme")
        assertEquals(Opening.ConnectFirst, openings(emptyList(), connected = false).opening(page))
        assertEquals(Opening.NotPaired("acme"), openings(emptyList(), connected = true).opening(page))
        assertEquals(Opening.NotPaired("acme"), openings(listOf(StadeumPeer("globex", "https://g.example", "t", null))).opening(page))
    }

    // MARK: A tapped link

    @Test fun `a tapped hive link opens a paired workspaces app or says to connect first`() {
        val mine = "https://hive.sphinx.chat/w/acme/apps/hive/board"
        // No Stadeum here yet.
        assertEquals(LinkTap.ConnectFirst("acme"), openings(emptyList(), connected = false).tap(mine))
        val tapped = openings().tap(mine) as LinkTap.Open
        assertEquals(OrgPage.app("hive/board", "acme"), tapped.page)
        assertEquals("acme", tapped.request.peer)
        // A workspace not paired here, then links that are not Hive's apps.
        assertEquals(LinkTap.ConnectFirst("globex"), openings().tap("https://hive.sphinx.chat/w/globex/apps/board"))
        assertEquals(LinkTap.NotOurs, openings().tap("https://example.com/w/acme/apps/board"))
        assertEquals(LinkTap.NotOurs, openings().tap("http://hive.sphinx.chat/w/acme/apps/board"))
        assertEquals(LinkTap.NotOurs, openings().tap("https://hive.sphinx.chat/w/acme"))
        assertEquals(LinkTap.NotOurs, openings().tap("mailto:a@b.c"))
    }

    @Test fun `a deliverable sent in a tribe opens only on an org this device pairs`() {
        val o = openings()
        assertTrue(o.opensFromTribe(AgentHandle.app("@acme/board")!!))
        assertFalse(o.opensFromTribe(AgentHandle.file("/peers/initech/jobs/j/files/a.md")!!))
        assertFalse(o.opensFromTribe(AgentHandle.file("/jobs/j/files/a.md")!!))
        assertTrue(o.opensFromTribe(AgentHandle.file("/peers/acme/jobs/j/files/a.md")!!))
        assertFalse(openings(emptyList()).opensFromTribe(AgentHandle.app("@acme/board")!!))
    }

    @Test fun `a workspace is read by its name when live, else by its id`() {
        assertEquals("Acme", openings().workspaceName("acme"))
        assertEquals("@initech", openings().workspaceName("initech"))
    }

    // MARK: The app-wide handler

    private class Recorder(var tap: LinkTap, var reopened: Opening? = null) {
        val pages = mutableListOf<OrgPageRequest>()
        val said = mutableListOf<String>()
        val system = mutableListOf<String>()
        fun handler() = AppLinkHandler({ tap }, { reopened ?: Opening.OnMac }, { pages += it }, { said += it }, { system += it })
    }

    @Test fun `a tapped link for a paired workspace opens its page and nothing goes to the browser`() {
        val o = openings()
        val url = "https://hive.sphinx.chat/w/acme/apps/board"
        val r = Recorder(o.tap(url), reopened = o.opening(OrgPage.app("board", "acme")))
        r.handler().open(url)
        assertEquals(1, r.pages.size)
        assertEquals("acme", r.pages.single().peer)
        assertTrue(r.said.isEmpty() && r.system.isEmpty())
    }

    @Test fun `a link for an unpaired workspace says to connect it first and still goes to the browser`() {
        val url = "https://hive.sphinx.chat/w/globex/apps/board"
        val r = Recorder(openings().tap(url))
        r.handler().open(url)
        assertEquals(listOf("Connect @globex first"), r.said)
        assertEquals(listOf(url), r.system)
        assertTrue(r.pages.isEmpty())
    }

    @Test fun `any other link is the systems`() {
        val r = Recorder(LinkTap.NotOurs)
        r.handler().open("https://example.com/")
        assertEquals(listOf("https://example.com/"), r.system)
        assertTrue(r.pages.isEmpty() && r.said.isEmpty())
    }

    @Test fun `a page that cannot be opened again as it was tapped opens nothing`() {
        val o = openings()
        val url = "https://hive.sphinx.chat/w/acme/apps/board"
        val r = Recorder(o.tap(url), reopened = Opening.NotPaired("acme"))
        r.handler().open(url)
        assertTrue(r.pages.isEmpty() && r.system.isEmpty() && r.said.isEmpty())
    }

    // MARK: An artifact's line

    private fun artifact(handle: AgentHandle? = null, url: String? = null) = AgentArtifact("a", "Plan", handle = handle, url = url)

    @Test fun `a line says where it is`() {
        val o = openings()
        fun where(a: AgentArtifact) = com.sphinx.peel.ui.apps.ArtifactOpening.whereTo(a) { o.opening(it) }
        assertEquals("Acme", where(artifact(AgentHandle.app("@acme/board"))))
        assertEquals("example.com", where(artifact(url = "https://example.com/plan")))
        assertNull(where(artifact()))
        assertEquals("@globex isn't connected here", where(artifact(AgentHandle.app("@globex/board"))))
        assertEquals("On your Mac", where(artifact(AgentHandle.file("/jobs/j/files/a.md"))))
        // A link beats the reason a handle does not open.
        assertEquals("example.com", where(artifact(AgentHandle.app("@globex/board"), url = "https://example.com/p")))
        val offline = Openings(emptyList(), connected = false)
        assertEquals("Connect Hive in You to open", com.sphinx.peel.ui.apps.ArtifactOpening.whereTo(artifact(AgentHandle.app("@acme/board"))) { offline.opening(it) })
    }

    @Test fun `a tap opens its page on its orgs strut, else its link, else nothing`() {
        val o = openings()
        fun action(a: AgentArtifact) = com.sphinx.peel.ui.apps.ArtifactOpening.action(a) { handle, title -> o.opening(handle, title) }
        val page = action(artifact(AgentHandle.app("@acme/board")))
        assertEquals(com.sphinx.peel.ui.apps.ArtifactOpening.Action.Page(AgentHandle.app("@acme/board")!!, "Plan"), page)
        assertEquals(com.sphinx.peel.ui.apps.ArtifactOpening.Action.Link("https://example.com/p"), action(artifact(AgentHandle.app("@globex/board"), url = "https://example.com/p")))
        assertNull(action(artifact(AgentHandle.app("@globex/board"))))
        assertNull(action(artifact()))
        assertEquals(com.sphinx.peel.ui.apps.ArtifactOpening.Action.Link("https://example.com/p"), action(artifact(url = "https://example.com/p")))
    }

    /// A box's deliverable (strut's plans/tribe-cards-from-a-box.md §3): on a box this account is linked to, its short name and a tap
    /// that opens it there; on any other, its title and "<host> isn't linked here", and no tap.
    @Test fun `a box's line opens on the box linked here, else says it isn't linked`() {
        val linked = listOf(BoxFixture.box("https://strut.peel.stakwork.ai"))
        val plan = AgentArtifact("p", "Plan", box = BoxTarget("https://strut.peel.stakwork.ai/", AgentHandle.File("/jobs/j7/files/plan.md")))
        val elsewhere = plan.copy(box = BoxTarget("https://strut.other.example", AgentHandle.File("/jobs/j7/files/plan.md")))
        fun where(a: AgentArtifact, links: List<BoxLink> = linked) = com.sphinx.peel.ui.apps.ArtifactOpening.whereTo(a, links) { openings().opening(it) }
        fun action(a: AgentArtifact, links: List<BoxLink> = linked) =
            com.sphinx.peel.ui.apps.ArtifactOpening.action(a, links) { handle, title -> openings().opening(handle, title) }
        assertEquals("peel", where(plan))
        assertEquals(com.sphinx.peel.ui.apps.ArtifactOpening.Action.Box(plan.box!!, "Plan"), action(plan))
        assertEquals("strut.other.example isn't linked here", where(elsewhere))
        assertNull(action(elsewhere))
        assertEquals("strut.peel.stakwork.ai isn't linked here", where(plan, links = emptyList()))
        assertNull(action(plan, links = emptyList()))
    }

    /// A deliverable from a linked server's Jamie in the agent's DM (peel's docs/box-agent-peer.md, D5), its first hop the server's
    /// short name as the Mac's strut has it: a file or an app names the server and a tap opens it there, as the member, a second hop
    /// kept. A workspace here with that id keeps it, whether or not the server is offered. In a tribe, where anyone could have named
    /// the server, and for an id no server linked here has, it says it isn't connected and opens nothing.
    @Test fun `a server's deliverable from the agent opens on the server linked here`() {
        val server = BoxFixture.box("https://peel.stakwork.ai")
        val linked = listOf(server)
        val plan = artifact(AgentHandle.file("/peers/peel/jobs/j7/files/plan.md"))
        val board = artifact(AgentHandle.app("@peel/board@v3"))
        val report = artifact(AgentHandle.file("/peers/peel/peers/lab/jobs/j2/files/report.md"))
        val globex = artifact(AgentHandle.file("/peers/globex/jobs/j7/files/plan.md"))
        fun servers(live: List<StadeumPeer>) = BoxLink.peers(linked, live, allowsLoopback = false)
        fun where(a: AgentArtifact, live: List<StadeumPeer> = listOf(acme), servers: List<BoxLink> = servers(live), inTribe: Boolean = false) =
            com.sphinx.peel.ui.apps.ArtifactOpening.whereTo(a, linked, servers, inTribe) { openings(live).opening(it) }
        fun action(a: AgentArtifact, live: List<StadeumPeer> = listOf(acme), servers: List<BoxLink> = servers(live), inTribe: Boolean = false) =
            com.sphinx.peel.ui.apps.ArtifactOpening.action(a, linked, servers, inTribe) { handle, title -> openings(live).opening(handle, title) }

        for (a in listOf(plan, board, report)) {
            assertEquals("peel", where(a))
            assertEquals(com.sphinx.peel.ui.apps.ArtifactOpening.Action.Server(server, a.handle!!, "Plan"), action(a))
        }
        // It opens on the server before its link.
        val linkToo = plan.copy(url = "https://example.com/plan")
        assertEquals("peel", where(linkToo))
        assertEquals(com.sphinx.peel.ui.apps.ArtifactOpening.Action.Server(server, plan.handle!!, "Plan"), action(linkToo))

        // A workspace here named peel keeps its own, the server off the Mac's strut; even offered the server, the workspace's.
        val workspace = listOf(acme, StadeumPeer("peel", "https://peel.sphinx.chat", "jwt-peel", "Peel workspace"))
        assertTrue(servers(workspace).isEmpty())
        assertEquals("Peel workspace", where(plan, workspace))
        assertEquals(com.sphinx.peel.ui.apps.ArtifactOpening.Action.Page(plan.handle!!, "Plan"), action(plan, workspace))
        assertEquals("Peel workspace", where(plan, workspace, servers = linked))
        assertEquals(com.sphinx.peel.ui.apps.ArtifactOpening.Action.Page(plan.handle!!, "Plan"), action(plan, workspace, servers = linked))

        // Never in a tribe, and never for an id no server linked here has.
        assertEquals("@peel isn't connected here", where(plan, inTribe = true))
        assertNull(action(plan, inTribe = true))
        assertEquals("example.com", where(linkToo, inTribe = true))
        assertEquals(com.sphinx.peel.ui.apps.ArtifactOpening.Action.Link("https://example.com/plan"), action(linkToo, inTribe = true))
        assertEquals("@globex isn't connected here", where(globex))
        assertNull(action(globex))
        assertEquals("@peel isn't connected here", where(plan, servers = emptyList()))
        assertNull(action(plan, servers = emptyList()))
        // One of the brain's own is still the Mac's.
        assertEquals("On your Mac", where(artifact(AgentHandle.file("/jobs/j7/files/plan.md"))))
    }

    // MARK: A link to another app in the page, Back returning

    private val strut = OrgPageRequest("https://acme.sphinx.chat:3355/lab/?app=x&solo=1", "tok", "acme", "Acme", "Board")

    @Test fun `a link to another app opens in the same page at the view it names, only on a tap`() {
        val from = strut.url
        val link = "https://acme.sphinx.chat:3355/lab/?app=board&input=view%3D%252Fruns%26run%3D12"
        val here = OrgNavigation.window(strut, link, from, personActed = true) as OrgNavigation.Window.Here
        assertEquals("https://acme.sphinx.chat:3355/lab/?app=board&input=view%3D%252Fruns%26run%3D12&solo=1", here.url)
        assertEquals("Bearer tok", here.request!!.headers["Authorization"])
        assertEquals(OrgNavigation.Window.Nothing, OrgNavigation.window(strut, link, from, personActed = false))
    }

    @Test fun `a link to the orgs peers app, a run or a file is not followed`() {
        val from = strut.url
        assertEquals(OrgNavigation.Window.Nothing, OrgNavigation.window(strut, "https://acme.sphinx.chat:3355/lab/?app=%40globex%2Fx", from, true))
        assertEquals(OrgNavigation.Window.Nothing, OrgNavigation.window(strut, "https://acme.sphinx.chat:3355/lab/?wf=clip&run=1", from, true))
        // An input past a view's address is no link.
        val long = "%C3%A9".repeat(StrutAppLink.LONGEST_INPUT / 2 + 1)
        assertEquals(OrgNavigation.Window.Nothing, OrgNavigation.window(strut, "https://acme.sphinx.chat:3355/lab/?app=board&input=$long", from, true))
        // From a file's page, none.
        assertEquals(
            OrgNavigation.Window.Nothing,
            OrgNavigation.window(strut, "https://acme.sphinx.chat:3355/lab/?app=board", "https://acme.sphinx.chat:3355/lab/jobs/j/files/a.md", true),
        )
    }

    @Test fun `a page closes when its workspace is no longer live`() {
        assertTrue(strut.isLive(listOf(acme)))
        assertFalse(strut.isLive(listOf(StadeumPeer("globex", "https://g.example", "t", null))))
        assertFalse(strut.isLive(emptyList()))
    }
}
