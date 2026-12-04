package com.sphinx.peel.engine

import com.sphinx.peel.ui.apps.ArtifactOpening
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/// Where an agent's deliverable opens and what a tap does (`ArtifactOpening`, iOS `AgentArtifactLine`), and how a link inside a page is
/// followed (`OrgNavigation`).
class ArtifactOpeningTest {
    private fun artifact(handle: AgentHandle? = null, url: String? = null) = AgentArtifact("a", "Plan", handle = handle, url = url)

    @Test fun `a line says where it is`() {
        fun where(a: AgentArtifact) = ArtifactOpening.whereTo(a)
        assertEquals("example.com", where(artifact(url = "https://example.com/plan")))
        assertNull(where(artifact()))
        assertEquals("On your Mac", where(artifact(AgentHandle.file("/jobs/j/files/a.md"))))
        assertEquals("On your Mac", where(artifact(AgentHandle.app("@acme/board"))))
        // A link beats the reason a handle does not open.
        assertEquals("example.com", where(artifact(AgentHandle.app("@globex/board"), url = "https://example.com/p")))
    }

    @Test fun `a tap opens its link, else nothing`() {
        fun action(a: AgentArtifact) = ArtifactOpening.action(a)
        assertEquals(ArtifactOpening.Action.Link("https://example.com/p"), action(artifact(AgentHandle.app("@globex/board"), url = "https://example.com/p")))
        assertNull(action(artifact(AgentHandle.app("@globex/board"))))
        assertNull(action(artifact()))
        assertEquals(ArtifactOpening.Action.Link("https://example.com/p"), action(artifact(url = "https://example.com/p")))
    }

    /// A box's deliverable (strut's plans/tribe-cards-from-a-box.md §3): on a box this account is linked to, its short name and a tap
    /// that opens it there; on any other, its title and "<host> isn't linked here", and no tap.
    @Test fun `a box's line opens on the box linked here, else says it isn't linked`() {
        val linked = listOf(BoxFixture.box("https://strut.peel.stakwork.ai"))
        val plan = AgentArtifact("p", "Plan", box = BoxTarget("https://strut.peel.stakwork.ai/", AgentHandle.File("/jobs/j7/files/plan.md")))
        val elsewhere = plan.copy(box = BoxTarget("https://strut.other.example", AgentHandle.File("/jobs/j7/files/plan.md")))
        fun where(a: AgentArtifact, links: List<BoxLink> = linked) = ArtifactOpening.whereTo(a, links)
        fun action(a: AgentArtifact, links: List<BoxLink> = linked) = ArtifactOpening.action(a, links)
        assertEquals("peel", where(plan))
        assertEquals(ArtifactOpening.Action.Box(plan.box!!, "Plan"), action(plan))
        assertEquals("strut.other.example isn't linked here", where(elsewhere))
        assertNull(action(elsewhere))
        assertEquals("strut.peel.stakwork.ai isn't linked here", where(plan, links = emptyList()))
        assertNull(action(plan, links = emptyList()))
    }

    /// A deliverable from a linked server's Jamie in the agent's DM (peel's docs/box-agent-peer.md, D5), its first hop the server's
    /// short name as the Mac's strut has it: a file or an app names the server and a tap opens it there, as the member, a second hop
    /// kept. In a tribe, where anyone could have named the server, and for an id no server linked here has, it opens nothing.
    @Test fun `a server's deliverable from the agent opens on the server linked here`() {
        val server = BoxFixture.box("https://peel.stakwork.ai")
        val linked = listOf(server)
        val plan = artifact(AgentHandle.file("/peers/peel/jobs/j7/files/plan.md"))
        val board = artifact(AgentHandle.app("@peel/board@v3"))
        val report = artifact(AgentHandle.file("/peers/peel/peers/lab/jobs/j2/files/report.md"))
        val globex = artifact(AgentHandle.file("/peers/globex/jobs/j7/files/plan.md"))
        val servers = BoxLink.peers(linked, allowsLoopback = false)
        fun where(a: AgentArtifact, servers: List<BoxLink> = servers, inTribe: Boolean = false) = ArtifactOpening.whereTo(a, linked, servers, inTribe)
        fun action(a: AgentArtifact, servers: List<BoxLink> = servers, inTribe: Boolean = false) = ArtifactOpening.action(a, linked, servers, inTribe)

        for (a in listOf(plan, board, report)) {
            assertEquals("peel", where(a))
            assertEquals(ArtifactOpening.Action.Server(server, a.handle!!, "Plan"), action(a))
        }
        // It opens on the server before its link.
        val linkToo = plan.copy(url = "https://example.com/plan")
        assertEquals("peel", where(linkToo))
        assertEquals(ArtifactOpening.Action.Server(server, plan.handle!!, "Plan"), action(linkToo))

        // Never in a tribe, and never for an id no server linked here has.
        assertEquals("On your Mac", where(plan, inTribe = true))
        assertNull(action(plan, inTribe = true))
        assertEquals("example.com", where(linkToo, inTribe = true))
        assertEquals(ArtifactOpening.Action.Link("https://example.com/plan"), action(linkToo, inTribe = true))
        assertEquals("On your Mac", where(globex))
        assertNull(action(globex))
        assertEquals("On your Mac", where(plan, servers = emptyList()))
        assertNull(action(plan, servers = emptyList()))
        // One of the brain's own is still the Mac's.
        assertEquals("On your Mac", where(artifact(AgentHandle.file("/jobs/j7/files/plan.md"))))
    }

    // MARK: A link to another app in the page, Back returning

    private val strut = OrgPageRequest("https://acme.example.com:3355/lab/?app=x&solo=1", "tok", "acme", "Acme", "Board")

    @Test fun `a link to another app opens in the same page at the view it names, only on a tap`() {
        val from = strut.url
        val link = "https://acme.example.com:3355/lab/?app=board&input=view%3D%252Fruns%26run%3D12"
        val here = OrgNavigation.window(strut, link, from, personActed = true) as OrgNavigation.Window.Here
        assertEquals("https://acme.example.com:3355/lab/?app=board&input=view%3D%252Fruns%26run%3D12&solo=1", here.url)
        assertEquals("Bearer tok", here.request!!.headers["Authorization"])
        assertEquals(OrgNavigation.Window.Nothing, OrgNavigation.window(strut, link, from, personActed = false))
    }

    @Test fun `a link to the orgs peers app, a run or a file is not followed`() {
        val from = strut.url
        assertEquals(OrgNavigation.Window.Nothing, OrgNavigation.window(strut, "https://acme.example.com:3355/lab/?app=%40globex%2Fx", from, true))
        assertEquals(OrgNavigation.Window.Nothing, OrgNavigation.window(strut, "https://acme.example.com:3355/lab/?wf=clip&run=1", from, true))
        // An input past a view's address is no link.
        val long = "%C3%A9".repeat(StrutAppLink.LONGEST_INPUT / 2 + 1)
        assertEquals(OrgNavigation.Window.Nothing, OrgNavigation.window(strut, "https://acme.example.com:3355/lab/?app=board&input=$long", from, true))
        // From a file's page, none.
        assertEquals(
            OrgNavigation.Window.Nothing,
            OrgNavigation.window(strut, "https://acme.example.com:3355/lab/?app=board", "https://acme.example.com:3355/lab/jobs/j/files/a.md", true),
        )
    }
}
