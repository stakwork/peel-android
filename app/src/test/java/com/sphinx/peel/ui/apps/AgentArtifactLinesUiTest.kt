package com.sphinx.peel.ui.apps

import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import com.sphinx.peel.engine.AgentArtifact
import com.sphinx.peel.engine.AgentHandle
import com.sphinx.peel.engine.BoxClient
import com.sphinx.peel.engine.BoxFixture
import com.sphinx.peel.engine.BoxLink
import com.sphinx.peel.engine.BoxResponse
import com.sphinx.peel.engine.BoxTarget
import com.sphinx.peel.engine.BoxesModel
import com.sphinx.peel.engine.FakeBox
import com.sphinx.peel.engine.MemoryBoxStore
import com.sphinx.peel.engine.OrgPageRequest
import com.sphinx.peel.ui.theme.PeelTheme
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.awaitCancellation
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/// `AgentArtifactLines` drawn and tapped (docs/phases/31-open-paths.md): a line's words, a link through the app-wide opener, a line that
/// cannot open, a box's deliverable (opened on the box linked here after the ask-first dialog for an app sent in a tribe, or said not
/// linked), and a linked server's in the agent's DM.
@RunWith(RobolectricTestRunner::class)
class AgentArtifactLinesUiTest {
    @get:Rule val rule = createComposeRule()

    private val opened = mutableListOf<OrgPageRequest>()
    private val links = mutableListOf<String>()
    private val app = AgentArtifact("1", "Board", label = "App", handle = AgentHandle.App("@acme/board@v2"))
    private val page = AgentArtifact("2", "Plan", label = "Plan", url = "https://example.com/plan")

    private fun show(artifacts: List<AgentArtifact>, inTribe: Boolean = false) = rule.setContent {
        PeelTheme {
            CompositionLocalProvider(
                LocalPageOpener provides { request: OrgPageRequest -> opened += request },
                LocalLinkOpener provides LinkOpener { links += it },
            ) { AgentArtifactLines(artifacts, inTribe = inTribe) }
        }
    }

    @Test fun `a line says its label, title and where it opens`() {
        show(listOf(page))
        rule.onNodeWithText("Plan: Plan").assertExists()
        rule.onNodeWithText("Open").assertExists()
    }

    @Test fun `a link goes to the app wide opener`() {
        show(listOf(page))
        rule.onNodeWithText("Plan: Plan").performClick()
        assertEquals(listOf("https://example.com/plan"), links)
        assertTrue(opened.isEmpty())
    }

    /// A box's app in a tribe (strut's plans/tribe-cards-from-a-box.md §3): it asks first naming the app and the box, then opens on the
    /// box linked here with the member's token; on a box not linked here it says so and opens nothing.
    @Test fun `a box's app asks naming the box, then opens there as the member`() {
        val base = "https://strut.peel.stakwork.ai"
        val http = FakeBox { _, url, _, _ -> if (url.endsWith("/apps")) BoxResponse(200, """{"apps":[]}""") else BoxResponse(404, "{}") }
        val boxes = BoxesModel(
            clientFor = { BoxClient(it, http) }, dispatcher = Dispatchers.Unconfined, now = { BoxFixture.now }, sleep = { awaitCancellation() },
        )
        val store = MemoryBoxStore()
        BoxLink.write(listOf(BoxFixture.box(base)), store)
        boxes.open(store)
        val board = AgentArtifact("b", "Board", label = "App", box = BoxTarget(base, AgentHandle.App("acme/board@v3")))
        val elsewhere = AgentArtifact("p", "Plan", box = BoxTarget("https://strut.other.example", AgentHandle.File("/jobs/j/files/p.md")))
        rule.setContent {
            PeelTheme {
                CompositionLocalProvider(
                    LocalPageOpener provides { request: OrgPageRequest -> opened += request },
                    LocalLinkOpener provides LinkOpener { links += it },
                ) { AgentArtifactLines(listOf(board, elsewhere), inTribe = true, boxes = boxes) }
            }
        }
        rule.onNodeWithText("· strut.other.example isn't linked here").assertExists()
        rule.onNodeWithText("Plan").performClick()
        rule.onNodeWithText("App: Board").performClick()
        rule.onNodeWithText("Open the app “acme/board” v3 from peel? Anyone in the tribe could have sent this link.").assertExists()
        assertTrue(opened.isEmpty())
        rule.onNodeWithText("Open app").performClick()
        rule.waitUntil { opened.isNotEmpty() }
        val request = opened.single()
        assertEquals("$base/?app=acme%2Fboard%40v3&solo=1", request.url)
        assertEquals("Bearer ${BoxFixture.box(base).token}", request.request.headers["Authorization"])
        assertTrue(links.isEmpty())
        boxes.close()
    }

    /// A deliverable from a linked server's Jamie in the agent's DM (peel's docs/box-agent-peer.md, D5): the line names the server
    /// and a tap opens it there as the member, the hop naming the server taken off. The same line in a tribe opens nothing.
    @Test fun `a server's deliverable names the server and opens there as the member`() {
        val base = "https://peel.stakwork.ai"
        val http = FakeBox { _, url, _, _ -> if (url.endsWith("/apps")) BoxResponse(200, """{"apps":[]}""") else BoxResponse(404, "{}") }
        val boxes = BoxesModel(
            clientFor = { BoxClient(it, http) }, dispatcher = Dispatchers.Unconfined, now = { BoxFixture.now }, sleep = { awaitCancellation() },
        )
        val store = MemoryBoxStore()
        BoxLink.write(listOf(BoxFixture.box(base)), store)
        boxes.open(store)
        val plan = AgentArtifact("p", "Plan", label = "Plan", handle = AgentHandle.file("/peers/peel/jobs/j7/files/plan.md"))
        var inTribe by mutableStateOf(false)
        rule.setContent {
            PeelTheme {
                CompositionLocalProvider(
                    LocalPageOpener provides { request: OrgPageRequest -> opened += request },
                    LocalLinkOpener provides LinkOpener { links += it },
                ) { AgentArtifactLines(listOf(plan), inTribe = inTribe, boxes = boxes) }
            }
        }
        rule.onNodeWithText("· peel").assertExists()
        rule.onNodeWithText("Plan: Plan").performClick()
        rule.waitUntil { opened.isNotEmpty() }
        val request = opened.single()
        assertEquals("$base/?artifact=%2Fjobs%2Fj7%2Ffiles%2Fplan.md&solo=1", request.url)
        assertEquals("Bearer ${BoxFixture.box(base).token}", request.request.headers["Authorization"])
        assertTrue(links.isEmpty())

        inTribe = true
        rule.onNodeWithText("· On your Mac").assertExists()
        rule.onNodeWithText("Open").assertDoesNotExist()
        rule.onNodeWithText("Plan: Plan").performClick()
        assertEquals(1, opened.size)
        boxes.close()
    }

    @Test fun `an app on no linked server shows why and does not open`() {
        show(listOf(app))
        rule.onNodeWithText("· On your Mac").assertExists()
        rule.onNodeWithText("Open").assertDoesNotExist()
        rule.onNodeWithText("App: Board").performClick()
        assertTrue(opened.isEmpty() && links.isEmpty())
    }
}
