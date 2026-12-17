package com.sphinx.peel.engine

import com.sphinx.peel.storage.MessageRow
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class ChatTimelineTest {
    private fun row(
        id: Long = 1L,
        uuid: String? = "u$id",
        type: Int = TEXT_MESSAGE_TYPE,
        fromMe: Boolean = false,
        body: String? = """{"content":"hello"}""",
        replyUuid: String? = null,
        deleted: Boolean = false,
        status: String = SendStatus.DELIVERED.raw,
    ) = MessageRow(
        id = id,
        uuid = uuid,
        serverIndex = id,
        type = type,
        chat = "02tribe",
        fromMe = fromMe,
        sender = """{"pubkey":"02tribe","alias":"Alice"}""",
        body = body,
        msat = null,
        timestamp = 1_700_000_000_000L + id * 1000L,
        tag = null,
        paymentHash = null,
        status = status,
        replyUuid = replyUuid,
        deleted = deleted,
    )

    @Test
    fun `isShownInChat matches iOS shownInChats allowlist and hides own kick`() {
        val shown = listOf(
            TEXT_MESSAGE_TYPE,
            ATTACHMENT_MESSAGE_TYPE,
            DIRECT_PAYMENT_MESSAGE_TYPE,
            INVOICE_MESSAGE_TYPE,
            CALL_MESSAGE_TYPE,
            GROUP_JOIN_MESSAGE_TYPE,
            GROUP_LEAVE_MESSAGE_TYPE,
            GROUP_KICK_MESSAGE_TYPE,
            MEMBER_REQUEST_MESSAGE_TYPE,
            MEMBER_APPROVE_MESSAGE_TYPE,
            MEMBER_REJECT_MESSAGE_TYPE,
            TRIBE_DELETE_MESSAGE_TYPE,
        )
        for (t in shown) {
            assertTrue("type $t should be shown", ChatTimeline.isShownInChat(row(type = t, fromMe = false)))
        }
        assertFalse("own group kick is hidden", ChatTimeline.isShownInChat(row(type = GROUP_KICK_MESSAGE_TYPE, fromMe = true)))
        assertTrue("own join is shown", ChatTimeline.isShownInChat(row(type = GROUP_JOIN_MESSAGE_TYPE, fromMe = true)))
        assertTrue("own leave is shown", ChatTimeline.isShownInChat(row(type = GROUP_LEAVE_MESSAGE_TYPE, fromMe = true)))

        val hidden = listOf(-1, 1, 3, 4, 7, 8, 9, 10, 11, 13, 17, 25, 28, 29, 33, 35, 36, 37, 38)
        for (t in hidden) {
            assertFalse("protocol type $t should be hidden", ChatTimeline.isShownInChat(row(type = t)))
        }
    }

    @Test
    fun `membershipNote formats join, leave, kick, request, approve, reject, and delete`() {
        assertEquals(
            ChatTimeline.MembershipNote.Joined("Alice"),
            ChatTimeline.membershipNote(row(type = GROUP_JOIN_MESSAGE_TYPE, fromMe = false), "Alice", "Alice", null),
        )
        assertEquals(
            ChatTimeline.MembershipNote.Joined("You"),
            ChatTimeline.membershipNote(row(type = GROUP_JOIN_MESSAGE_TYPE, fromMe = true), "You", "Alice", null),
        )
        assertEquals(
            ChatTimeline.MembershipNote.Left("Bob"),
            ChatTimeline.membershipNote(row(type = GROUP_LEAVE_MESSAGE_TYPE, fromMe = false), "Bob", "Bob", null),
        )
        assertEquals(
            ChatTimeline.MembershipNote.Left("You"),
            ChatTimeline.membershipNote(row(type = GROUP_LEAVE_MESSAGE_TYPE, fromMe = true), "You", "Bob", null),
        )
        assertEquals(
            ChatTimeline.MembershipNote.Kicked,
            ChatTimeline.membershipNote(row(type = GROUP_KICK_MESSAGE_TYPE, fromMe = false), "Owner", "Owner", null),
        )
        assertEquals(
            ChatTimeline.MembershipNote.YouAskedToJoin,
            ChatTimeline.membershipNote(row(type = MEMBER_REQUEST_MESSAGE_TYPE, fromMe = true), "You", "Me", null),
        )
        assertEquals(
            ChatTimeline.MembershipNote.WantsToJoin("Carol", null),
            ChatTimeline.membershipNote(row(type = MEMBER_REQUEST_MESSAGE_TYPE, fromMe = false), "Carol", "Carol", null),
        )
        assertEquals(
            ChatTimeline.MembershipNote.WantsToJoin("Carol", true),
            ChatTimeline.membershipNote(row(type = MEMBER_REQUEST_MESSAGE_TYPE, fromMe = false), "Carol", "Carol", true),
        )
        assertEquals(
            ChatTimeline.MembershipNote.WantsToJoin("Carol", false),
            ChatTimeline.membershipNote(row(type = MEMBER_REQUEST_MESSAGE_TYPE, fromMe = false), "Carol", "Carol", false),
        )
        // Approve always names the member from sender metadata, even if fromMe is true.
        assertEquals(
            ChatTimeline.MembershipNote.Approved("Carol"),
            ChatTimeline.membershipNote(row(type = MEMBER_APPROVE_MESSAGE_TYPE, fromMe = true), "You", "Carol", null),
        )
        assertEquals(
            ChatTimeline.MembershipNote.YouDeclined,
            ChatTimeline.membershipNote(row(type = MEMBER_REJECT_MESSAGE_TYPE, fromMe = true), "You", "Carol", null),
        )
        assertEquals(
            ChatTimeline.MembershipNote.OwnerDeclined,
            ChatTimeline.membershipNote(row(type = MEMBER_REJECT_MESSAGE_TYPE, fromMe = false), "Owner", "Owner", null),
        )
        assertEquals(
            ChatTimeline.MembershipNote.TribeDeleted,
            ChatTimeline.membershipNote(row(type = TRIBE_DELETE_MESSAGE_TYPE, fromMe = false), "Owner", "Owner", null),
        )
        assertNull(ChatTimeline.membershipNote(row(type = TEXT_MESSAGE_TYPE), "Alice", "Alice", null))
    }

    @Test
    fun `joinRequestAnswers maps approve and reject replyUuids`() {
        val messages = listOf(
            row(id = 1, uuid = "req-1", type = MEMBER_REQUEST_MESSAGE_TYPE),
            row(id = 2, uuid = "req-2", type = MEMBER_REQUEST_MESSAGE_TYPE),
            row(id = 3, uuid = "ans-1", type = MEMBER_APPROVE_MESSAGE_TYPE, replyUuid = "req-1"),
            row(id = 4, uuid = "ans-2", type = MEMBER_REJECT_MESSAGE_TYPE, replyUuid = "req-2"),
        )
        assertEquals(mapOf("req-1" to true, "req-2" to false), ChatTimeline.joinRequestAnswers(messages))
    }

    @Test
    fun `isBlank identifies wordless delivered text and call rows without hiding notes or pending sends`() {
        assertTrue(ChatTimeline.isBlank(row(type = TEXT_MESSAGE_TYPE, body = """{"content":""}""")))
        assertTrue(ChatTimeline.isBlank(row(type = TEXT_MESSAGE_TYPE, body = """{"content":"   \u200B  "}""")))
        assertTrue(ChatTimeline.isBlank(row(type = TEXT_MESSAGE_TYPE, body = null)))
        assertTrue(ChatTimeline.isBlank(row(type = CALL_MESSAGE_TYPE, body = """{"content":""}""")))

        assertFalse(ChatTimeline.isBlank(row(type = TEXT_MESSAGE_TYPE, body = """{"content":"hi"}""")))
        assertFalse(ChatTimeline.isBlank(row(type = TEXT_MESSAGE_TYPE, body = """{"content":"giphy::abc"}""")))
        assertFalse(ChatTimeline.isBlank(row(type = TEXT_MESSAGE_TYPE, body = """{"content":""}""", deleted = true)))
        assertFalse(ChatTimeline.isBlank(row(type = TEXT_MESSAGE_TYPE, body = """{"content":""}""", status = SendStatus.PENDING.raw)))
        assertFalse(ChatTimeline.isBlank(row(type = TEXT_MESSAGE_TYPE, body = """{"content":""}""", status = SendStatus.FAILED.raw)))
        assertFalse(ChatTimeline.isBlank(row(type = ATTACHMENT_MESSAGE_TYPE, body = """{"content":""}""")))
        assertFalse(ChatTimeline.isBlank(row(type = GROUP_JOIN_MESSAGE_TYPE, body = "{}")))
        assertFalse(ChatTimeline.isBlank(row(type = GROUP_LEAVE_MESSAGE_TYPE, body = "{}")))
    }

    @Test
    fun `resolveQuote never quotes non-said rows, agent replies, or non-content parents`() {
        val textParent = row(id = 1, uuid = "p-text", type = TEXT_MESSAGE_TYPE, body = """{"content":"original"}""")
        val blankParent = row(id = 2, uuid = "p-blank", type = TEXT_MESSAGE_TYPE, body = """{"content":""}""")
        val joinParent = row(id = 3, uuid = "p-join", type = GROUP_JOIN_MESSAGE_TYPE, body = "{}")
        val parents = listOf(textParent, blankParent, joinParent).associateBy { it.uuid!! }

        // Membership approve/reject carrying replyUuid to missing request must never show "Original message not available".
        assertEquals(
            ChatTimeline.QuoteTarget.None,
            ChatTimeline.resolveQuote(row(type = MEMBER_APPROVE_MESSAGE_TYPE, replyUuid = "missing-req"), parents, isAgent = false),
        )
        assertEquals(
            ChatTimeline.QuoteTarget.None,
            ChatTimeline.resolveQuote(row(type = MEMBER_REJECT_MESSAGE_TYPE, replyUuid = "missing-req"), parents, isAgent = false),
        )
        assertEquals(
            ChatTimeline.QuoteTarget.None,
            ChatTimeline.resolveQuote(row(type = DIRECT_PAYMENT_MESSAGE_TYPE, replyUuid = "missing-pay"), parents, isAgent = false),
        )

        // Incoming agent replies never quote.
        assertEquals(
            ChatTimeline.QuoteTarget.None,
            ChatTimeline.resolveQuote(row(type = TEXT_MESSAGE_TYPE, fromMe = false, replyUuid = "p-text"), parents, isAgent = true),
        )

        // Valid content parent resolves to Parent.
        assertEquals(
            ChatTimeline.QuoteTarget.Parent(textParent),
            ChatTimeline.resolveQuote(row(type = TEXT_MESSAGE_TYPE, replyUuid = "p-text"), parents, isAgent = false),
        )

        // Non-content, blank, or control parent produces None rather than a broken quote.
        assertEquals(
            ChatTimeline.QuoteTarget.None,
            ChatTimeline.resolveQuote(row(type = TEXT_MESSAGE_TYPE, replyUuid = "p-blank"), parents, isAgent = false),
        )
        assertEquals(
            ChatTimeline.QuoteTarget.None,
            ChatTimeline.resolveQuote(row(type = TEXT_MESSAGE_TYPE, replyUuid = "p-join"), parents, isAgent = false),
        )
        assertEquals(
            ChatTimeline.QuoteTarget.None,
            ChatTimeline.resolveQuote(row(type = TEXT_MESSAGE_TYPE, replyUuid = "p-text"), parents, isAgent = false, isControl = { it.uuid == "p-text" }),
        )

        // Real text reply whose parent is absent resolves to Missing.
        assertEquals(
            ChatTimeline.QuoteTarget.Missing,
            ChatTimeline.resolveQuote(row(type = TEXT_MESSAGE_TYPE, replyUuid = "older-not-stored"), parents, isAgent = false),
        )
    }

    @Test
    fun `shouldHideBlankRow drops wordless rows with missing quote but keeps real replies and notes`() {
        val blankReply = row(type = TEXT_MESSAGE_TYPE, body = """{"content":""}""", replyUuid = "missing")
        val realReply = row(type = TEXT_MESSAGE_TYPE, body = """{"content":"good point"}""", replyUuid = "missing")
        val parent = row(id = 2, uuid = "p1", type = TEXT_MESSAGE_TYPE, body = """{"content":"hello"}""")
        val join = row(type = GROUP_JOIN_MESSAGE_TYPE, body = "{}")

        assertTrue(ChatTimeline.shouldHideBlankRow(blankReply, hasCollapsedThread = false, hasBoosts = false, quote = ChatTimeline.QuoteTarget.Missing))
        assertTrue(ChatTimeline.shouldHideBlankRow(blankReply, hasCollapsedThread = false, hasBoosts = false, quote = ChatTimeline.QuoteTarget.None))
        assertFalse(ChatTimeline.shouldHideBlankRow(blankReply, hasCollapsedThread = false, hasBoosts = false, quote = ChatTimeline.QuoteTarget.Parent(parent)))
        assertFalse(ChatTimeline.shouldHideBlankRow(blankReply, hasCollapsedThread = false, hasBoosts = true, quote = ChatTimeline.QuoteTarget.Missing))
        assertFalse(ChatTimeline.shouldHideBlankRow(blankReply, hasCollapsedThread = true, hasBoosts = false, quote = ChatTimeline.QuoteTarget.Missing))
        assertFalse(ChatTimeline.shouldHideBlankRow(realReply, hasCollapsedThread = false, hasBoosts = false, quote = ChatTimeline.QuoteTarget.Missing))
        assertFalse(ChatTimeline.shouldHideBlankRow(join, hasCollapsedThread = false, hasBoosts = false, quote = ChatTimeline.QuoteTarget.None))
    }
}
