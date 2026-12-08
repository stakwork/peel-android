package com.sphinx.peel.ui.details

import androidx.compose.foundation.layout.Column
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isDialog
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import com.sphinx.peel.engine.BoxFixture
import com.sphinx.peel.engine.BoxJamies
import com.sphinx.peel.engine.JamieApprover
import com.sphinx.peel.engine.PlacesStrut
import com.sphinx.peel.engine.TribeMember
import com.sphinx.peel.engine.TribeOwner
import com.sphinx.peel.engine.TribePlace
import com.sphinx.peel.engine.boxJamies
import com.sphinx.peel.ui.theme.PeelTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/// A tribe's Jamie row drawn ([TribeJamieSection]; docs/phases/54-jamie-from-a-box.md): absent with no box ready, "Answers from"
/// with No Jamie and the boxes in its menu, a box picked linking the tribe there, and a join request waiting from that box's Jamie
/// approved as the details open; another Jamie in the tribe listed by name and key, removed only on the owner's confirm. Against
/// stand-in struts ([PlacesStrut]) and a stand-in tribe ([owner]).
@RunWith(RobolectricTestRunner::class)
class TribeJamieSectionUiTest {
    @get:Rule val rule = createComposeRule()

    private val box = BoxFixture.box("https://strut.alpha.example.com")
    private val tribe = TribePlace(PlacesStrut.TRIBE, PlacesStrut.LINK, "Builders")
    private val approved = mutableListOf<String>()
    private val approver = JamieApprover { _, key -> approved += key; true }

    /// The tribe as its owner reads it: none listed unless a test lists some.
    private var members: List<TribeMember>? = emptyList()
    private val removed = mutableListOf<String>()
    private val owner = object : TribeOwner {
        override val key = "02" + "0e".repeat(32)
        override suspend fun members(tribe: String) = members
        override suspend fun remove(tribe: String, member: String) { removed += member }
    }
    private val hive = "02" + "4e".repeat(32)

    private fun show(jamies: BoxJamies, waiting: Boolean = false) = rule.setContent {
        PeelTheme { Column { TribeJamieSection(tribe, "Builders", approver, waiting = { waiting }, owner = owner, jamies = jamies) } }
    }

    @Test fun `no row without a box ready`() {
        show(boxJamies(box to PlacesStrut(box, jamie = null)))
        rule.onNodeWithText("Jamie").assertDoesNotExist()
        rule.onNodeWithText("Answers from").assertDoesNotExist()
    }

    @Test fun `no row without a box`() {
        show(boxJamies())
        rule.onNodeWithText("Jamie").assertDoesNotExist()
    }

    /// No Jamie yet: the row says what a pick does; the box picked from the menu links the tribe there, and the row says where Jamie
    /// answers from.
    @Test fun `a box is picked from the row`() {
        val strut = PlacesStrut(box)
        show(boxJamies(box to strut))
        rule.onNodeWithText("Jamie").assertExists()
        rule.onNodeWithText("No Jamie").assertExists()
        rule.onNodeWithText(
            "Pick one of your Stadeum servers: Jamie joins #Builders and answers @jamie there from that server, using your access to it.",
        ).assertExists()

        rule.onNodeWithText("Answers from").performClick()
        rule.onNodeWithText("alpha").performClick()
        rule.waitForIdle()
        assertEquals(PlacesStrut.ADA, strut.linkers[tribe.key])
        rule.onNodeWithText("Anyone in #Builders can ask @jamie. Jamie answers from alpha, using your access to it.").assertExists()
    }

    /// A refusal is said in place of the line under the row.
    @Test fun `a refusal is said in the row`() {
        val strut = PlacesStrut(box).apply { linkAs("02" + "cd".repeat(32), PlacesStrut.TRIBE) }
        show(boxJamies(box to strut))
        rule.onNodeWithText("Answers from").performClick()
        rule.onNodeWithText("alpha").performClick()
        rule.waitForIdle()
        rule.onNodeWithText(
            "Could not add Jamie from alpha. Someone else on alpha already added Jamie to this tribe.",
        ).assertExists()
    }

    /// Linked on the box, with a request to join waiting unanswered: the box's Jamie is approved by its key as the row opens.
    @Test fun `a waiting request from the box's Jamie is approved`() {
        val strut = PlacesStrut(box).apply { linkAs(PlacesStrut.ADA, PlacesStrut.TRIBE) }
        show(boxJamies(box to strut), waiting = true)
        rule.waitForIdle()
        assertEquals(listOf(PlacesStrut.JAMIE), approved)
        rule.onNodeWithText("Anyone in #Builders can ask @jamie. Jamie answers from alpha, using your access to it.").assertExists()
    }

    /// Another Jamie in the tribe (Hive's, marked when the Mac put it in) is listed by its name and the ends of its key, with no box
    /// linked too; its Remove asks first, naming it, and Cancel removes no one. Remove on the confirm takes out that member alone.
    @Test fun `another Jamie is listed and removed only on the owner's confirm`() {
        members = listOf(TribeMember(hive, "Jamie", null, seesSenders = true), TribeMember("02" + "bb".repeat(32), "Bob", null))
        show(boxJamies())
        rule.waitForIdle()
        rule.onNodeWithText("Jamie is in this tribe from a server not linked here.").assertExists()
        rule.onNodeWithText(" · 024e4e…4e4e").assertExists()
        rule.onNodeWithText("Bob", substring = true).assertDoesNotExist()

        rule.onNodeWithText("Remove").performClick()
        rule.onNodeWithText("Remove Jamie · 024e4e…4e4e?").assertExists()
        rule.onNodeWithText("Cancel").performClick()
        rule.waitForIdle()
        assertTrue(removed.isEmpty())

        rule.onNodeWithText("Remove").performClick()
        rule.onNode(hasText("Remove") and hasAnyAncestor(isDialog())).performClick()
        rule.waitForIdle()
        assertEquals(listOf(hive), removed)
        rule.onNodeWithText(" · 024e4e…4e4e").assertDoesNotExist()
    }

    /// A removal that did not go is said in the row, and the one that stayed is still listed.
    @Test fun `a removal that did not go is said in the row`() {
        members = listOf(TribeMember(hive, "Jamie", null, seesSenders = true))
        show(boxJamies())
        rule.waitForIdle()
        members = null
        rule.onNodeWithText("Remove").performClick()
        rule.onNode(hasText("Remove") and hasAnyAncestor(isDialog())).performClick()
        rule.waitForIdle()
        assertTrue(removed.isEmpty())
        rule.onNodeWithText("Could not remove Jamie · 024e4e…4e4e. The tribes server did not answer. Try again in a moment.").assertExists()
        rule.onNodeWithText(" · 024e4e…4e4e").assertExists()
    }

    /// One that only shares Jamie's name is listed as that, never called a Jamie.
    @Test fun `a member sharing Jamie's name is said as that`() {
        val strut = PlacesStrut(box).apply { linkAs(PlacesStrut.ADA, PlacesStrut.TRIBE) }
        members = listOf(TribeMember(PlacesStrut.JAMIE, "Jamie_2", null), TribeMember(hive, "Jamie", null))
        show(boxJamies(box to strut))
        rule.waitForIdle()
        rule.onNodeWithText("Also named Jamie").assertExists()
        rule.onNodeWithText(" · 024e4e…4e4e").assertExists()
    }

    /// Nothing waiting: nobody is approved.
    @Test fun `nothing waiting approves nobody`() {
        val strut = PlacesStrut(box).apply { linkAs(PlacesStrut.ADA, PlacesStrut.TRIBE) }
        show(boxJamies(box to strut), waiting = false)
        rule.waitForIdle()
        assertTrue(approved.isEmpty())
    }
}
