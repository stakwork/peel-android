package com.sphinx.peel.engine

import com.sphinx.peel.storage.MessageRow
import org.json.JSONObject

/// Pure chat timeline visibility, membership-note, blank-message, and quote rules
/// ported from PeelCore (`Message.swift`, `Storage+Threads.swift`) and PeelUI
/// (`ChatRow.swift`, `Labels.swift`). JVM-tested so `ConversationScreen` stays thin.
object ChatTimeline {
    /// Message types rendered in a conversation timeline (PeelCore's `MessageType.shownInChats`).
    val SHOWN_IN_CHATS: Set<Int> = setOf(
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

    /// User-authored content types that can be quoted as a reply parent (`Message.isContent`).
    val CONTENT_TYPES: Set<Int> = setOf(
        TEXT_MESSAGE_TYPE,
        ATTACHMENT_MESSAGE_TYPE,
    )

    /// Spoken/sent message types that render as a message bubble rather than a note or payment
    /// (`Message.isSaid`). Only these may carry a reply quote box.
    val SAID_TYPES: Set<Int> = setOf(
        TEXT_MESSAGE_TYPE,
        ATTACHMENT_MESSAGE_TYPE,
        CALL_MESSAGE_TYPE,
    )

    /// Tribe membership/lifecycle system note types.
    val MEMBERSHIP_NOTE_TYPES: Set<Int> = setOf(
        GROUP_JOIN_MESSAGE_TYPE,
        GROUP_LEAVE_MESSAGE_TYPE,
        GROUP_KICK_MESSAGE_TYPE,
        MEMBER_REQUEST_MESSAGE_TYPE,
        MEMBER_APPROVE_MESSAGE_TYPE,
        MEMBER_REJECT_MESSAGE_TYPE,
        TRIBE_DELETE_MESSAGE_TYPE,
    )

    /// Whether [row] is eligible to appear in a conversation timeline
    /// (`Storage+Threads.swift`'s `messagesSQL`: allowlist `shownInChats`, excluding the
    /// owner's own kick echo whose copy doesn't name whom it removed, and excluding hidden
    /// live-location update/stop events that fold into their `live` start card).
    fun isShownInChat(row: MessageRow): Boolean =
        row.type in SHOWN_IN_CHATS &&
            !(row.fromMe && row.type == GROUP_KICK_MESSAGE_TYPE) &&
            !LocationPayload.isHiddenLiveUpdate(row)

    fun isContent(row: MessageRow): Boolean = row.type in CONTENT_TYPES

    fun isSaid(row: MessageRow): Boolean = row.type in SAID_TYPES

    fun isMembershipNote(row: MessageRow): Boolean = row.type in MEMBERSHIP_NOTE_TYPES

    /// Membership notes that never count as unread (`MessageType.unreadTypes` includes
    /// `memberRequest` but not join/leave/kick/approve/reject/delete).
    fun isNonUnreadNote(row: MessageRow): Boolean =
        row.type in MEMBERSHIP_NOTE_TYPES && row.type != MEMBER_REQUEST_MESSAGE_TYPE

    /// Extracts the `content` field from a message's JSON body (empty when absent or unreadable).
    fun messageContent(body: String?): String =
        body?.let { runCatching { JSONObject(it).optString("content") }.getOrNull() }.orEmpty()

    /// Whether a text or call message carries no visible words (`Message.hasNoWords`).
    /// Deleted messages, attachments, payments, invoices, membership notes, and `giphy::`
    /// messages are never considered wordless.
    fun hasNoWords(row: MessageRow): Boolean {
        if (row.deleted) return false
        if (row.type != TEXT_MESSAGE_TYPE && row.type != CALL_MESSAGE_TYPE) return false
        val content = messageContent(row.body)
        if (row.type == TEXT_MESSAGE_TYPE && content.startsWith("giphy::")) return false
        return content.all { ch ->
            ch.isWhitespace() || Character.isSpaceChar(ch) || Character.getType(ch) == Character.FORMAT.toInt()
        }
    }

    /// A message with no words and nothing of its own to show (`Message.isBlank`).
    /// Pending and failed sends stay visible so Retry / Discard remains reachable.
    fun isBlank(row: MessageRow): Boolean =
        hasNoWords(row) && row.status != SendStatus.PENDING.raw && row.status != SendStatus.FAILED.raw

    /// Resolved quote for a message row (`ChatRow.Quote`).
    sealed interface QuoteTarget {
        data object None : QuoteTarget
        data object Missing : QuoteTarget
        data class Parent(val row: MessageRow) : QuoteTarget
    }

    /// Resolves the reply quote for [row] (`ChatRow.swift`'s `quote(...)` and `kind == .message`
    /// gate). Only `isSaid` messages (and not incoming agent replies) may quote; a reply to a
    /// non-content, blank, or control parent produces [QuoteTarget.None] rather than a broken box.
    fun resolveQuote(
        row: MessageRow,
        parents: Map<String, MessageRow>,
        isAgent: Boolean,
        isControl: (MessageRow) -> Boolean = { false },
        threadRoot: String? = null,
    ): QuoteTarget {
        if (!isSaid(row)) return QuoteTarget.None
        if (isAgent && !row.fromMe) return QuoteTarget.None
        val reply = row.replyUuid?.takeIf { it.isNotEmpty() } ?: return QuoteTarget.None
        if (reply == threadRoot) return QuoteTarget.None
        val parent = parents[reply] ?: return QuoteTarget.Missing
        if (!isContent(parent) || isBlank(parent) || isControl(parent) || LocationPayload.isHiddenLiveUpdate(parent)) return QuoteTarget.None
        return QuoteTarget.Parent(parent)
    }

    /// Whether a blank row should be omitted from the timeline (`ChatRow.swift` lines 237–239):
    /// no row that would draw nothing, or only "Original message not available".
    fun shouldHideBlankRow(
        row: MessageRow,
        hasCollapsedThread: Boolean,
        hasBoosts: Boolean,
        quote: QuoteTarget,
    ): Boolean = isBlank(row) && !hasCollapsedThread && !hasBoosts && quote !is QuoteTarget.Parent

    /// Maps each answered join request's UUID to whether it was approved (`true`) or declined
    /// (`false`), mirroring `ChatRow.swift`'s `answers` pass.
    fun joinRequestAnswers(messages: List<MessageRow>): Map<String, Boolean> {
        val answers = HashMap<String, Boolean>()
        for (row in messages) {
            if (row.type == MEMBER_APPROVE_MESSAGE_TYPE || row.type == MEMBER_REJECT_MESSAGE_TYPE) {
                val request = row.replyUuid?.takeIf { it.isNotEmpty() } ?: continue
                answers[request] = row.type == MEMBER_APPROVE_MESSAGE_TYPE
            }
        }
        return answers
    }

    /// Structured membership note descriptor (`Labels.swift`'s `membershipNote(by:)` and
    /// `MessageRows.swift`'s `JoinRequestRow`).
    sealed interface MembershipNote {
        data class Joined(val who: String) : MembershipNote
        data class Left(val who: String) : MembershipNote
        data object Kicked : MembershipNote
        data object YouAskedToJoin : MembershipNote
        data class WantsToJoin(val who: String, val approved: Boolean?) : MembershipNote
        data class Approved(val who: String) : MembershipNote
        data object YouDeclined : MembershipNote
        data object OwnerDeclined : MembershipNote
        data object TribeDeleted : MembershipNote
    }

    /// Builds the [MembershipNote] for a membership-type row, or null for non-membership types.
    /// [senderLabel] is "You" when `row.fromMe`, otherwise the sender's alias (or "Someone").
    /// [memberName] is always the message's `sender.alias` (or "Someone") — used by
    /// `MEMBER_APPROVE` (where the tribe names the approved member as the sender) and incoming
    /// `MEMBER_REQUEST`.
    fun membershipNote(
        row: MessageRow,
        senderLabel: String,
        memberName: String,
        requestApproved: Boolean?,
    ): MembershipNote? = when (row.type) {
        GROUP_JOIN_MESSAGE_TYPE -> MembershipNote.Joined(senderLabel)
        GROUP_LEAVE_MESSAGE_TYPE -> MembershipNote.Left(senderLabel)
        GROUP_KICK_MESSAGE_TYPE -> MembershipNote.Kicked
        MEMBER_REQUEST_MESSAGE_TYPE ->
            if (row.fromMe) MembershipNote.YouAskedToJoin
            else MembershipNote.WantsToJoin(memberName, requestApproved)
        MEMBER_APPROVE_MESSAGE_TYPE -> MembershipNote.Approved(memberName)
        MEMBER_REJECT_MESSAGE_TYPE ->
            if (row.fromMe) MembershipNote.YouDeclined else MembershipNote.OwnerDeclined
        TRIBE_DELETE_MESSAGE_TYPE -> MembershipNote.TribeDeleted
        else -> null
    }
}
