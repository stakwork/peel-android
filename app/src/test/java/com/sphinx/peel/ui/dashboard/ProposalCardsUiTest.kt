package com.sphinx.peel.ui.dashboard

import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import com.sphinx.peel.engine.BoxClient
import com.sphinx.peel.engine.BoxFixture
import com.sphinx.peel.engine.BoxLink
import com.sphinx.peel.engine.BoxProposals
import com.sphinx.peel.engine.BoxProposalsClient
import com.sphinx.peel.engine.BoxesModel
import com.sphinx.peel.engine.MemoryBoxStore
import com.sphinx.peel.engine.MemoryProposalStore
import com.sphinx.peel.engine.ProposalStrut
import com.sphinx.peel.engine.TEXT_MESSAGE_TYPE
import com.sphinx.peel.engine.VisitorSignature
import com.sphinx.peel.storage.MessageRow
import com.sphinx.peel.ui.theme.PeelTheme
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.awaitCancellation
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/// A box's proposal card under Jamie's post (docs/phases/61-box-proposal-cards.md), drawn over a stand-in box: shut with the title,
/// where it is from and "Waiting on you"; opened, strut's card with its own words on the buttons; Accept deciding on the box; Reject
/// alone with the line for an admin-only one, both buttons when the box said the token is an admin's, and Accept taken back when strut
/// refuses it as an admin's; "isn't linked here" and nothing to press for a reader not linked.
@RunWith(RobolectricTestRunner::class)
class ProposalCardsUiTest {
    @get:Rule val rule = createComposeRule()

    private val box = BoxFixture.box("https://strut.peel.stakwork.ai")

    private val row = MessageRow(
        uuid = "post-1", serverIndex = null, type = TEXT_MESSAGE_TYPE, chat = "tribe", fromMe = false,
        sender = JSONObject().put("alias", "jamie").toString(),
        body = JSONObject().put("content", "Waiting for Ada to approve in Peel or the Jamie app: Let Board read your calendar").put(
            "metadata",
            JSONObject().put(
                "strut",
                JSONObject().put("box", box.url).put("conversation", "host/sphinx/3f9a0c21b7e4").put(
                    "proposals",
                    JSONArray("""[{"id":"p_3f9a","step":"app/grant","title":"Let Board read your calendar","status":"pending","url":"/proposals/p_3f9a"}]"""),
                ),
            ).toString(),
        ).toString(),
        msat = null, timestamp = 1_000, tag = null, paymentHash = null, threadUuid = "mention-1",
    )

    /// The account's proposals, linked to the box (or not), the post taken up.
    private fun proposals(strut: ProposalStrut, linked: Boolean = true): BoxProposals {
        val boxes = BoxesModel(
            clientFor = { url -> BoxClient(url, strut.http) }, dispatcher = Dispatchers.Unconfined, now = { BoxFixture.now },
            sleep = { awaitCancellation() },
        ).apply { sign = { VisitorSignature("02ab", "1f") } }
        val kept = MemoryBoxStore()
        if (linked) BoxLink.write(listOf(box), kept)
        boxes.open(kept)
        return BoxProposals(
            boxes, clientFor = { BoxProposalsClient(it, strut.http) }, dispatcher = Dispatchers.Unconfined,
            writeDispatcher = Dispatchers.Unconfined, sleep = {},
        ).apply {
            open(MemoryProposalStore())
            noticed(listOf(row))
        }
    }

    private fun show(proposals: BoxProposals) = rule.setContent { PeelTheme { BoxProposalCards(row, proposals = proposals) } }

    @Test fun `the person it waits on opens the card and accepts it on the box`() {
        val strut = ProposalStrut(box)
        show(proposals(strut))
        rule.onNodeWithText("Grant Board your calendar").assertExists()
        rule.onNodeWithText("From peel · app/grant").assertExists()
        rule.onNodeWithText("Waiting on you").assertExists()
        rule.onNodeWithText("Grant").assertDoesNotExist()

        rule.onNodeWithText("Grant Board your calendar").performClick()
        rule.onNodeWithText("calendar:read").assertExists()
        rule.onNodeWithText("Nothing changes until you accept.").assertExists()
        rule.onNodeWithText("Don't grant").assertExists()
        rule.onNodeWithText("Grant").performClick()
        rule.waitForIdle()
        assertTrue(strut.seen.last().startsWith("POST /proposals/p_3f9a/decide"))
        rule.onNodeWithText("Applied").assertExists()
        rule.onNodeWithText("Done.").assertExists()
        rule.onNodeWithText("Don't grant").assertDoesNotExist()
    }

    @Test fun `an admin-only card offers Reject alone and says why`() {
        show(proposals(ProposalStrut(box, approver = "admin")))
        rule.onNodeWithText("Only an admin of peel can accept this.").assertExists()
        rule.onNodeWithText("Grant Board your calendar").performClick()
        rule.onNodeWithText("Don't grant").assertExists()
        rule.onNodeWithText("Grant").assertDoesNotExist()
    }

    @Test fun `a token on an admin's link accepts an admin-only card`() {
        val strut = ProposalStrut(box, approver = "admin").apply { admin = true }
        show(proposals(strut))
        rule.onNodeWithText("Only an admin of peel can accept this.").assertDoesNotExist()
        rule.onNodeWithText("Waiting on you").assertExists()
        rule.onNodeWithText("Grant Board your calendar").performClick()
        rule.onNodeWithText("Don't grant").assertExists()
        rule.onNodeWithText("Grant").performClick()
        rule.waitForIdle()
        assertTrue(strut.seen.last().startsWith("POST /proposals/p_3f9a/decide"))
        rule.onNodeWithText("Applied").assertExists()
    }

    @Test fun `an accept refused as an admin's takes the Accept back and says why`() {
        val strut = ProposalStrut(box, approver = "admin").apply { admin = true }
        show(proposals(strut))
        rule.onNodeWithText("Grant Board your calendar").performClick()
        // Linked again as a member's meanwhile.
        strut.admin = false
        rule.onNodeWithText("Grant").performClick()
        rule.waitForIdle()
        rule.onNodeWithText("Only an admin of peel can accept this.").assertExists()
        rule.onNodeWithText("Grant").assertDoesNotExist()
        rule.onNodeWithText("Don't grant").assertExists()
    }

    @Test fun `someone else's card shows its badge and no buttons`() {
        show(proposals(ProposalStrut(box, actor = "grace-7c1e")))
        rule.onNodeWithText("Pending").assertExists()
        rule.onNodeWithText("Grant Board your calendar").performClick()
        rule.onNodeWithText("Grant").assertDoesNotExist()
        rule.onNodeWithText("Don't grant").assertDoesNotExist()
    }

    @Test fun `a reader not linked here sees the posts title and that it isn't linked`() {
        val strut = ProposalStrut(box)
        show(proposals(strut, linked = false))
        rule.onNodeWithText("Let Board read your calendar").assertExists()
        rule.onNodeWithText("strut.peel.stakwork.ai isn't linked here").assertExists()
        rule.onNodeWithText("Let Board read your calendar").performClick()
        rule.onNodeWithText("Accept").assertDoesNotExist()
        rule.onNodeWithText("Reject").assertDoesNotExist()
        assertTrue(strut.calls.isEmpty())
    }
}
