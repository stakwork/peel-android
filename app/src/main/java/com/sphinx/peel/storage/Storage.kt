package com.sphinx.peel.storage

import com.sphinx.peel.engine.ContactLink
import com.sphinx.peel.engine.ControlMessage
import com.sphinx.peel.engine.ControlMessages
import com.sphinx.peel.engine.DefaultTransport
import com.sphinx.peel.engine.INVOICE_MESSAGE_TYPE
import com.sphinx.peel.engine.MONEY_SEND_TYPES
import com.sphinx.peel.engine.MessageTransport
import com.sphinx.peel.engine.MuteLevel
import com.sphinx.peel.engine.NostrChatId
import com.sphinx.peel.engine.ReadToggle
import com.sphinx.peel.engine.SendRetry
import com.sphinx.peel.engine.SendStatus
import com.sphinx.peel.engine.SignalAttachmentRef
import com.sphinx.peel.engine.SignalChatId
import com.sphinx.peel.engine.SignalReaction
import com.sphinx.peel.engine.SignInKey
import com.sphinx.peel.engine.OpenedApp
import com.sphinx.peel.engine.PublicAppLink
import com.sphinx.peel.engine.KeysendRecord
import com.sphinx.peel.engine.OverBudget
import com.sphinx.peel.engine.OverBudgetException
import com.sphinx.peel.engine.PING_PRICE_MSAT
import com.sphinx.peel.engine.WalletBudget
import com.sphinx.peel.engine.SiteLocationGrant
import com.sphinx.peel.engine.WalletConnection
import com.sphinx.peel.engine.WalletMethod
import com.sphinx.peel.engine.WalletNotificationType
import com.sphinx.peel.engine.WalletProtocol
import com.sphinx.peel.engine.WalletRecord
import com.sphinx.peel.engine.WalletRenewal
import com.sphinx.peel.engine.WalletUsage
import org.json.JSONArray
import android.content.ContentValues
import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import com.sphinx.peel.engine.InviteRecord
import com.sphinx.peel.engine.InviteRules
import com.sphinx.peel.engine.InvoiceRecord
import com.sphinx.peel.engine.Mentions
import com.sphinx.peel.engine.MessageQuery
import com.sphinx.peel.engine.PaymentRecord
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import org.json.JSONObject

/// `engine/Attachment.kt`'s own `ATTACHMENT_MESSAGE_TYPE`/
/// `DELETE_MESSAGE_TYPE`, copied as plain literals rather than imported —
/// `Engine` already depends on `Storage`, so importing the other
/// direction here would make the two packages depend on each other.
/// `Storage.applyDeletes` is the one place in this file that needs to
/// know a message's type by its number at all.
private const val attachmentMessageType = 6
private const val deleteMessageType = 17

/// The message types whose `content` is searchable (iOS types 0 and 6): text and an attachment's caption.
private const val textMessageType = 0

/// The messages of ours that carry sats and are tracked until the server says how it went
/// (PeelCore's `MessageType.moneySends`: direct payment 5, boost 29, purchase 7, purchase deny 9).
private val MONEY_SEND_TYPES = listOf(5, 29, 7, 9)

/// The first message of a key exchange: someone adding this account (PeelCore's `MessageType.contactKey`).
const val CONTACT_KEY_MESSAGE_TYPE = 10

/// One contact as `message`/`contact` know it: a pubkey, and whatever name
/// and photo its own messages have revealed so far (names and photos are
/// not core state — PeelCore's `contact` table comment says the same).
/// `isTribe` tells a tribe from a direct contact — see `Engine.contactHint`
/// for how it's actually detected (a tribes server marking what it
/// forwards, not anything the chat itself declares).
data class ContactRow(
    val pubkey: String,
    val alias: String?,
    val photoUrl: String?,
    val isTribe: Boolean,
    val ready: Boolean,
    /// The tribe's own price per message and escrow, in msat — PeelCore's
    /// own `Tribe.pricePerMessageMsat`/`escrowMsat`, from its registry
    /// (`TribeInfo`, `Storage.v7`). Always 0 for a direct contact, and
    /// for a tribe whose price was never fetched (offline on first
    /// sight, say — `Engine.refreshTribeNames` only fetches once, the
    /// same gap its own name/photo already has).
    val pricePerMessageMsat: Long = 0,
    val escrowMsat: Long = 0,
    /// Someone just added this account and it has not been opened since (PeelCore's `contact.isNew`).
    val isNew: Boolean = false,
    /// When this contact was added (ms): where a chat with no message yet sorts, until a message gives it a time.
    val addedAt: Long? = null,
    /// Which messaging transport owns this contact ("sphinx" or "signal").
    val transport: String = MessageTransport.SPHINX.raw,
)

/// The message types that count as unread (and that "Mark unread" can sit
/// just below): the list in [Storage.conversations]'s unread subquery,
/// plus any undeleted boost from someone else (`ANY_BOOST`, the server's badge counts them all).
private const val COUNTED_TYPES = "(0, 5, 6, 2, 32)"

/// Any undeleted boost, whoever sent it and whatever it targets: it is the
/// chat's last message and preview, as on iOS. Someone else's also counts as
/// unread (our own never does), whatever message it boosts.
private const val ANY_BOOST = "(type = 29 AND deleted = 0)"

/// A stranger's page's connection key starts so (`WalletScope.Origin.key`).
private const val ORIGIN_KEY_PREFIX = "origin:"

/// One row the dashboard shows: a chat (a ready contact or a discovered
/// tribe) and its newest message, if it has one yet. The Android shape of
/// PeelCore's `Conversation` (`Models.swift`) and `Storage.conversations()`.
data class ConversationRow(
    val chat: String,
    val alias: String?,
    val photoUrl: String?,
    val isTribe: Boolean,
    val lastContent: String?,
    val lastTimestamp: Long?,
    val lastFromMe: Boolean?,
    /// Someone else's messages past this chat's read marker
    /// (`chatState.lastRead`) — PeelCore's `ChatReadState.unread`, trimmed:
    /// every non-`fromMe`, non-boost message counts, not just the content
    /// types PeelCore's own `countsAsUnreadSQL` picks out (no payment/
    /// control-message filtering here, since this port doesn't parse
    /// message bodies that finely yet).
    val unread: Long = 0,
    /// `chatState.muteLevel` as the server stores it — 0 "all" (loudest),
    /// 1 "mentions only", 2 "muted" — PeelCore's own `MuteLevel`. Kept as
    /// the raw level, not just a bool, so a chat list row can still tell
    /// "mentions only" from "fully muted" for its own trailing glyph
    /// (`ChatRow` in `ChatsScreen.kt`), even though `shownUnread` below
    /// still can't distinguish them (no mention tracking to pick a
    /// mentions-only count out of `unread`).
    val muteLevel: Int = 0,
    /// The newest message as the preview line reads it (`previewType` null
    /// when there is none): see `ConversationPreview`. Kept apart from
    /// `lastContent` since it also takes deleted messages and invoices.
    val previewType: Int? = null,
    val previewBody: String? = null,
    val previewDeleted: Boolean = false,
    val previewFromMe: Boolean? = null,
    val previewSender: String? = null,
    /// The preview message's msat, read only for a boost ("boosted your message: 5 sats").
    val previewMsat: Long? = null,
    /// The preview is a boost on one of our own messages.
    val previewBoostOnMine: Boolean = false,
    /// Unread messages that mention this account (tribes only), filled in
    /// by [Storage.conversations] only for a chat on "mentions only" —
    /// what that level shows instead of `unread` (`ChatReadState.shownUnread`).
    val mentions: Long = 0,
    /// The server index of the newest counted message from someone else —
    /// what "Mark unread" moves the marker just below, and whether the
    /// chat can be marked unread at all (PeelCore's `ReadToggle`: only
    /// once someone else has written in it). Null when there is none.
    val newestIncoming: Long? = null,
    /// A contact who just added this account, until its chat is opened (PeelCore's `ChatReadState.isNew`).
    val isNew: Boolean = false,
    /// Which messaging transport owns this row ("sphinx", "signal", or "nostr").
    val transport: String = MessageTransport.SPHINX.raw,
    /// When merged with a Signal DM via `contact_link`, the linked Signal chat ID (`signal:dm:<aci>`).
    val linkedSignalChat: String? = null,
    /// When merged with a Nostr DM via `contact_link`, the linked Nostr chat ID (`nostr:dm:<hex>`).
    val linkedNostrChat: String? = null,
    /// For a merged contact, the configured default send transport ("sphinx" | "signal" | "nostr" | "last_used").
    val defaultTransport: String? = null,
) {
    /// True when this row represents an unmerged Signal-only contact or Signal group.
    val isSignalOnly: Boolean get() = transport == MessageTransport.SIGNAL.raw && !isMerged

    /// True when this row represents an unmerged Nostr-only contact, NIP-17 private group, or NIP-29 group.
    val isNostrOnly: Boolean get() = transport == MessageTransport.NOSTR.raw && !isMerged

    /// True when this row merges 2 or 3 transports into one unified chat.
    val isMerged: Boolean
        get() = (linkedSignalChat != null && linkedSignalChat != chat) ||
            (linkedNostrChat != null && linkedNostrChat != chat) ||
            (transport != MessageTransport.SPHINX.raw && linkedSignalChat != null && linkedNostrChat != null)
    /// In the Unread section and bold: something new, or a new contact (PeelCore's `isUnread`).
    val isUnread: Boolean get() = shownUnread > 0 || isNew

    /// One line for the row, null for a chat with nothing yet.
    val previewLine: String? get() =
        com.sphinx.peel.engine.ConversationPreview.line(previewType, previewBody, previewDeleted, previewFromMe, isTribe, previewSender, previewMsat, previewBoostOnMine)

    /// The alias, or the chat's own key trimmed to 12 characters — same
    /// fallback as `Conversation.name`.
    val name: String get() = alias?.takeIf { it.isNotEmpty() } ?: chat.take(12)

    /// Fully muted ("Nothing"); "mentions only" is level 1.
    val muted: Boolean get() = muteLevel == MuteLevel.MUTED.raw

    /// What a chat row actually shows — PeelCore's `ChatReadState.shownUnread`:
    /// every unread message, only the mentions, or nothing, by mute level.
    val shownUnread: Long
        get() = when (MuteLevel.of(muteLevel)) {
            MuteLevel.ALL -> unread
            MuteLevel.MENTIONS_ONLY -> mentions
            MuteLevel.MUTED -> 0
        }

    /// Mark as read while something is unread, otherwise Mark as unread
    /// once someone else has written in the chat, otherwise nothing —
    /// PeelCore's `ReadToggle.offered`. Asked of the *real* unread count,
    /// not [shownUnread]: a muted chat with unread messages can be marked read.
    val readToggle: ReadToggle?
        get() = when {
            unread > 0 || isNew -> ReadToggle.MARK_READ
            newestIncoming != null && newestIncoming > 0 -> ReadToggle.MARK_UNREAD
            else -> null
        }
}

/// One row of the Threads list — PeelCore's `ThreadSummary` as
/// `Storage.threads()` builds it: a thread's original message, how many
/// replies it has, when it last moved, how many of them are new, and its
/// newest reply. See `Storage.threads()` for which threads make the list.
data class ThreadListItem(
    val conversation: ConversationRow,
    /// The thread's original message (the root every reply names by uuid).
    val root: MessageRow,
    /// Replies with words, not counting the original.
    val count: Int,
    val lastTimestamp: Long,
    /// Replies from others past the chat's read marker.
    val unread: Long,
    val latest: MessageRow,
    /// Up to the last 3 distinct senders, most recent first.
    val participants: List<MessageRow>,
)

/// Content type 0 is text, 6 an attachment (`engine/Attachment.kt`'s
/// `ATTACHMENT_MESSAGE_TYPE`); same rule as the conversation screen's
/// `isThreadContent` — PeelCore's `type IN contentSQL AND noWords = 0`.
private fun isThreadContentRow(row: MessageRow): Boolean {
    if (row.deleted || (row.type != 0 && row.type != 6)) return false
    if (row.type == 6) return true
    val content = row.body?.let { runCatching { JSONObject(it).optString("content") }.getOrNull() }.orEmpty()
    return content.isNotBlank()
}

/// What a message's own JSON `body` names as its reply/thread target —
/// shared by `Storage.insertMessages` (deriving `message.replyUuid`/
/// `threadUuid` for a row being written) and `Storage.v6` (backfilling
/// every row already stored before those columns existed). File-private,
/// not a `Storage` method, so the migration (on `Helper`, a different
/// class) can call it too without either class reaching into the other.
private fun extractReplyUuid(body: String?): String? =
    body?.let { runCatching { JSONObject(it).optString("replyUuid") }.getOrNull() }?.takeIf { it.isNotEmpty() }

private fun extractThreadUuid(body: String?): String? =
    body?.let { runCatching { JSONObject(it).optString("threadUuid") }.getOrNull() }?.takeIf { it.isNotEmpty() }

/// A message's own text, from `body`'s `content` field.
private fun messageContent(body: String?): String =
    body?.let { runCatching { JSONObject(it).optString("content") }.getOrNull() }.orEmpty()

/// What the search index holds for a message: its text, for the types that have any a person would look for
/// (text, an attachment's caption); null for the rest and for an empty one.
private fun searchContent(type: Int, body: String?): String? =
    if (type == textMessageType || type == attachmentMessageType) messageContent(body).takeIf { it.isNotEmpty() } else null

/// A `LIKE` pattern's own characters made literal (the query's `ESCAPE '\'`).
private fun escapeLike(text: String): String = text.replace("\\", "\\\\").replace("%", "\\%").replace("_", "\\_")

/// A row's own claimed sender alias, from its raw `sender` JSON — used
/// only by `Storage.applyDeletes`'s own authorization check (matching a
/// tribe delete's sender against its target's, the same way
/// `ConversationScreen.kt`'s own `senderAlias` does for display; kept as
/// a separate one-line copy here rather than a cross-layer import, since
/// storage has no reason to depend on a UI file).
private fun aliasOf(senderJson: String?): String? =
    senderJson?.let { runCatching { JSONObject(it).optString("alias") }.getOrNull() }?.takeIf { it.isNotEmpty() }

/// One stored message, trimmed to `message` v1's columns (PeelCore's
/// `Storage+Migrations.swift`): no media fields yet, those come from a
/// body a chat screen actually needs to render.
data class MessageRow(
    val uuid: String?,
    val serverIndex: Long?,
    val type: Int,
    val chat: String,
    val fromMe: Boolean,
    val sender: String?,
    val body: String?,
    val msat: Long?,
    val timestamp: Long?,
    val tag: String?,
    val paymentHash: String?,
    /// The `message` table's own row id — 0 for a row not read from it yet
    /// (one just sent, or built by a test), never a real stored id: SQLite's
    /// own `AUTOINCREMENT` starts at 1. A stable key for a message list; see
    /// `messages(in:)`.
    val id: Long = 0,
    /// A sent message's own delivery state (`PENDING`/`DELIVERED`/`FAILED`)
    /// — see `Storage.v4`. Always null for anything not `fromMe`.
    val status: String? = null,
    /// What this message replies to, by uuid — `body`'s own `replyUuid`
    /// field, a boost's too (it names what it boosts the same way a
    /// reply names what it answers). PeelCore's typed `Message.replyUUID`
    /// is always a real column, decoded once at write time; this port's
    /// `body` stays raw JSON (nothing here decodes a whole message into
    /// typed fields), so `replyUuid`/`threadUuid` are columns derived
    /// from it once, in `Storage.insertMessages` — see `Storage.v6` — not
    /// re-parsed out of JSON every time a reply, thread or boost needs
    /// to know it, the way this port briefly did before v6.
    val replyUuid: String? = null,
    /// The thread this message belongs to, by its root's uuid — `body`'s
    /// own `threadUuid` field, same derivation as `replyUuid` above.
    val threadUuid: String? = null,
    /// Deleted for everyone — PeelCore's own `Message.deleted`, set here
    /// only by `insertMessages`'s own apply-on-receipt step (a type-17
    /// message naming this one), never by a caller building a row by
    /// hand. `body` is cleared alongside it (`Storage.v8`).
    val deleted: Boolean = false,
    /// For a send of ours sent again: when it was first sent (ms;
    /// `Storage.v10`) — a resend moves `timestamp`. Null for one never resent.
    val firstSentAt: Long? = null,
    /// When a reconnect sent it again by itself (ms; `Storage.v10`).
    val autoResentAt: Long? = null,
    /// Which messaging transport owns this message ("sphinx", "signal", or "nostr").
    val transport: String = MessageTransport.SPHINX.raw,
    /// Whether this row is an agent control message (never counts for unread or `last_used` routing).
    val isControl: Boolean = false,
    /// JSON array of `SignalReaction` objects for reactions on this Signal or Nostr message.
    val reactionsJson: String? = null,
    /// Epoch ms when this Signal message was last edited, or null if never edited.
    val editedAt: Long? = null,
    /// JSON metadata for a Signal sticker (`SignalSticker`) or Nostr custom emojis (`[NostrCustomEmoji]`).
    val stickerJson: String? = null,
    /// JSON array of `SignalAttachmentRef` objects for attachments on this Signal or Nostr message.
    val signalAttachmentsJson: String? = null,
    /// Primary cached local file path for a Signal or Nostr attachment, if downloaded.
    val signalLocalPath: String? = null,
    /// Signal's native millisecond timestamp (used as targetTimestamp for reactions/edits/deletes/quotes).
    val signalTimestamp: Long? = null,
    /// Nostr event ID (64-char hex) for NIP-17/NIP-04/NIP-29 deduplication, replies, reactions, and NIP-09 deletes.
    val nostrEventId: String? = null,
)

/// Everything Peel keeps on disk for one account: `coreState` (opaque
/// entries owned by the Rust core), `setting` (this account's own config),
/// `contact` and `message` (what a restore, or a live connection, brings
/// back). Ported from PeelCore's Storage.swift; no `tribe`/`chatState`/
/// `payment` tables yet — nothing reads them (no chat UI), so there is
/// nothing to port them for.
class Storage(context: Context, account: String = "default") :
    com.sphinx.peel.engine.SiteLocationStore,
    com.sphinx.peel.engine.ProposalStore,
    com.sphinx.peel.engine.SignalStoragePort,
    com.sphinx.peel.engine.NostrStoragePort {
    private val appContext = context.applicationContext
    private val dbName = "peel-$account.db"
    private val helper = Helper(appContext, dbName)

    /// Where this account's decrypted attachments are cached, by `muid`
    /// — Android's own cache dir, which the OS may clear under storage
    /// pressure and which never counts as the user's data the way the
    /// files dir would: an attachment is always re-derivable from the
    /// memes server plus its key, so losing the cache only costs a
    /// re-download, never data (`Engine.downloadAttachment`).
    fun attachmentCacheDir(): java.io.File {
        val dir = java.io.File(appContext.cacheDir, "attachments/${dbName.removeSuffix(".db")}")
        dir.mkdirs()
        return dir
    }

    /// Every opaque entry the core owns, for the state a core call needs
    /// passed back in.
    fun loadCoreState(): Map<String, ByteArray> {
        val state = mutableMapOf<String, ByteArray>()
        helper.readableDatabase
            .query("coreState", arrayOf("key", "value"), null, null, null, null, null)
            .use { cursor ->
                while (cursor.moveToNext()) {
                    state[cursor.getString(0)] = cursor.getBlob(1)
                }
            }
        return state
    }

    /// This chat's time zone item: whether the offset is shared (null row = on)
    /// and the zone chosen for it (null = the device's).
    data class ChatTimeZone(val enabled: Boolean, val identifier: String?)

    fun chatTimeZone(chat: String): ChatTimeZone? {
        helper.readableDatabase
            .query("chatTimeZone", arrayOf("enabled", "identifier"), "chat = ?", arrayOf(chat), null, null, null)
            .use { c -> return if (c.moveToFirst()) ChatTimeZone(c.getInt(0) != 0, c.getString(1)) else null }
    }

    fun setChatTimeZone(chat: String, item: ChatTimeZone) {
        val values = ContentValues().apply {
            put("chat", chat)
            put("enabled", if (item.enabled) 1 else 0)
            put("identifier", item.identifier)
        }
        helper.writableDatabase.insertWithOnConflict("chatTimeZone", null, values, SQLiteDatabase.CONFLICT_REPLACE)
    }

    /// The bodies of the newest messages other people sent in `chat` since
    /// `since` (ms) that carry a `tz`, newest first.
    fun timeZoneBodies(chat: String, since: Long, limit: Int = 20): List<String?> {
        val bodies = mutableListOf<String?>()
        helper.readableDatabase.query(
            "message", arrayOf("body"),
            "chat = ? AND fromMe = 0 AND timestamp >= ? AND deleted = 0 AND body LIKE '%tz%'", arrayOf(chat, since.toString()),
            null, null, "timestamp DESC", limit.toString(),
        ).use { c -> while (c.moveToNext()) bodies += c.getString(0) }
        return bodies
    }

    /// How many different people have posted in a tribe, by alias, not counting this account
    /// (iOS `tribeSenders`: text and attachment messages).
    fun tribeSenderCount(chat: String): Int {
        helper.readableDatabase.rawQuery(
            "SELECT sender FROM message WHERE chat = ? AND fromMe = 0 AND sender IS NOT NULL AND type IN (0, 6)", arrayOf(chat),
        ).use { c ->
            val aliases = HashSet<String>()
            while (c.moveToNext()) aliasOf(c.getString(0))?.let { aliases += it }
            return aliases.size
        }
    }

    /// When the chat's oldest message was sent (ms): since when someone is a contact.
    fun firstMessageTime(chat: String): Long? {
        helper.readableDatabase
            .rawQuery("SELECT MIN(timestamp) FROM message WHERE chat = ? AND timestamp IS NOT NULL", arrayOf(chat))
            .use { c -> return if (c.moveToFirst() && !c.isNull(0)) c.getLong(0) else null }
    }

    fun value(setting: Setting): String? {
        helper.readableDatabase
            .query("setting", arrayOf("value"), "key = ?", arrayOf(setting.key), null, null, null)
            .use { cursor -> return if (cursor.moveToFirst()) cursor.getString(0) else null }
    }

    /// Everything one engine action changed, written in a single
    /// transaction so the account can never be half-updated. Ported from
    /// PeelCore's Storage+Writes.swift (`Commit`), trimmed to the two
    /// tables Android has so far: no messages, contacts, reads or mutes
    /// yet.
    data class Commit(
        val state: Map<String, ByteArray> = emptyMap(),
        val deleteState: List<String> = emptyList(),
        val settings: Map<Setting, String> = emptyMap(),
        /// Settings removed in the same transaction (e.g. a finished
        /// restore's cursor goes in the commit that marks it finished).
        val deleteSettings: List<Setting> = emptyList(),
        /// Rows of the server's payment history (stored, and settling the keysends they name: [reconcileKeysends]).
        val payments: List<PaymentRecord> = emptyList(),
        /// Invoices made here, or about to be paid (written before publishing); one already being paid or paid is never written over, and
        /// refusing abandons the whole commit.
        val invoices: List<InvoiceRecord> = emptyList(),
        /// Keysends sent for an app, written before they are published.
        val keysends: List<KeysendRecord> = emptyList(),
        /// An app's payment (the invoice or keysend in this commit) must fit its connection's budget, counted in this transaction before it is
        /// written; refused ([OverBudgetException]), the whole commit is abandoned and nothing is written or published.
        val walletBudget: WalletBudgetCheck? = null,
        /// Preimages the server sent with a send's COMPLETE, by its tag ([keepPreimage] keeps only one that proves the payment).
        val preimages: List<Pair<String, String>> = emptyList(),
    ) {
        /// The connection, what the payment adds (msat), and the budget.
        data class WalletBudgetCheck(val connection: String, val amountMsat: Long, val guard: WalletBudget.Guard)
    }

    /// Writes [commit] in one transaction. A refusal (over budget, an invoice already being paid or paid, a keysend repeating a hash or tag) throws and
    /// leaves the database as it was.
    fun apply(commit: Commit) {
        val db = helper.writableDatabase
        db.beginTransaction()
        try {
            for ((key, value) in commit.state) {
                val values = ContentValues().apply {
                    put("key", key)
                    put("value", value)
                }
                db.insertWithOnConflict("coreState", null, values, SQLiteDatabase.CONFLICT_REPLACE)
            }
            if (commit.deleteState.isNotEmpty()) {
                val placeholders = commit.deleteState.joinToString(",") { "?" }
                db.delete("coreState", "key IN ($placeholders)", commit.deleteState.toTypedArray())
            }
            for ((setting, value) in commit.settings) {
                val values = ContentValues().apply {
                    put("key", setting.key)
                    put("value", value)
                }
                db.insertWithOnConflict("setting", null, values, SQLiteDatabase.CONFLICT_REPLACE)
            }
            for (setting in commit.deleteSettings) {
                db.delete("setting", "key = ?", arrayOf(setting.key))
            }
            writePayments(db, commit.payments)
            commit.walletBudget?.let { check ->
                if (!check.guard.admits(check.amountMsat, walletRecords(db, check.connection).mapNotNull { it.entry })) throw OverBudgetException()
            }
            for (invoice in commit.invoices) {
                check(writeInvoice(db, invoice)) { "that invoice is already being paid or paid" }
            }
            for (keysend in commit.keysends) insertKeysend(db, keysend)
            for ((tag, preimage) in commit.preimages) keepPreimage(db, preimage, tag)
            db.setTransactionSuccessful()
        } finally {
            db.endTransaction()
        }
        if (commit.payments.isNotEmpty() || commit.invoices.isNotEmpty() || commit.keysends.isNotEmpty() || commit.preimages.isNotEmpty()) {
            walletRecordsVersionFlow.value += 1
        }
        if (commit.settings.isNotEmpty() || commit.deleteSettings.isNotEmpty()) settingsVersionFlow.value += 1
    }

    private val settingsVersionFlow = MutableStateFlow(0)

    /// Moves when a commit writes or removes a setting, so a screen showing one (the You tab's
    /// "not backed up" badge, `Setting.WORDS_CONFIRMED`) reads it again.
    val settingsVersion: StateFlow<Int> = settingsVersionFlow

    /// Every stored message's `chat`, `fromMe` and `sender` — what
    /// `Engine.contactHint` needs, and nothing it doesn't: `backfillContactsIfNeeded`
    /// re-derives `contact` rows from these without needing a whole
    /// `MessageRow` (`uuid`/`body`/etc. stay unset; nothing reads them off
    /// a backfilled row).
    fun messageSenders(): List<MessageRow> {
        val rows = mutableListOf<MessageRow>()
        helper.readableDatabase
            // Oldest first, same order a restore's own pages arrive in:
            // `upsertContact`'s "newest message wins" only holds if this
            // processes them in that order too, not whatever SQLite's
            // default row order happens to be.
            .query("message", arrayOf("chat", "fromMe", "sender"), null, null, null, null, "id ASC")
            .use { cursor ->
                while (cursor.moveToNext()) {
                    rows.add(
                        MessageRow(
                            uuid = null,
                            serverIndex = null,
                            type = 0,
                            chat = cursor.getString(0),
                            fromMe = cursor.getInt(1) != 0,
                            sender = cursor.getString(2),
                            body = null,
                            msat = null,
                            timestamp = null,
                            tag = null,
                            paymentHash = null,
                        ),
                    )
                }
            }
        return rows
    }

    /// The account's own name, from the newest message it sent in a direct
    /// chat (peel's `newestOwnAlias`): the server keeps no profile, but a
    /// sent message's `sender` carries the name it was sent under. Tribe
    /// chats are skipped, tribes rewrite the sender. First non-blank
    /// trimmed alias of the newest 50 wins.
    fun newestOwnAlias(): String? {
        for (sender in ownSenders(tribes = false, withoutPayments = false)) {
            val alias = runCatching { JSONObject(sender).optString("alias") }.getOrNull()?.trim()
            if (!alias.isNullOrEmpty()) return alias
        }
        return null
    }

    /// The account's own photo, likewise (peel's `newestOwnPhotoURL`): the
    /// newest own direct, non-payment/boost message that carries a
    /// `photo_url` field decides; empty means none; only https counts. Own
    /// messages in tribes are the fallback (tribes keep the photo).
    fun newestOwnPhotoUrl(): String? {
        for (tribes in listOf(false, true)) {
            for (sender in ownSenders(tribes, withoutPayments = true)) {
                val obj = runCatching { JSONObject(sender) }.getOrNull() ?: continue
                if (!obj.has("photo_url") || obj.isNull("photo_url")) continue
                return obj.optString("photo_url").trim().takeIf { it.startsWith("https://") }
            }
        }
        return null
    }

    private fun ownSenders(tribes: Boolean, withoutPayments: Boolean): List<String> {
        val senders = mutableListOf<String>()
        val chatTest = if (tribes) "chat IN (SELECT pubkey FROM contact WHERE isTribe = 1)"
        else "chat NOT IN (SELECT pubkey FROM contact WHERE isTribe = 1) AND chat IN (SELECT pubkey FROM contact)"
        val typeTest = if (withoutPayments) " AND type NOT IN (5, 29)" else ""
        helper.readableDatabase.rawQuery(
            "SELECT sender FROM message WHERE fromMe = 1 AND sender IS NOT NULL AND serverIndex IS NOT NULL AND $chatTest$typeTest " +
                "ORDER BY serverIndex DESC LIMIT 50",
            null,
        ).use { while (it.moveToNext()) senders.add(it.getString(0)) }
        return senders
    }

    /// The highest `serverIndex` any stored message carries, or null for
    /// no message at all yet — where a catch-up sync resumes from
    /// (`Engine.catchUpMessages`), one past this. Every message a restore
    /// or a live receive stores carries its own server index, so the
    /// highest one stored already *is* "every message below this has
    /// been handled," with no separate marker to keep in sync by hand.
    /// One gap: `Engine.sendMessage`'s own optimistic row has none (its
    /// uuid is already taken when the real echo, carrying one, tries to
    /// store under it — `insertMessages`' `INSERT OR IGNORE` keeps the
    /// first), so this can understate how far caught up a chat with
    /// recent sends of its own really is, and a catch-up may re-ask for a
    /// little more than strictly new. Harmless beyond the extra round
    /// trip: a message already stored (by uuid) is ignored again.
    fun maxServerIndex(): Long? {
        helper.readableDatabase.rawQuery(
            "SELECT MAX(serverIndex) FROM message WHERE transport = 'sphinx'", null,
        ).use { cursor ->
            if (!cursor.moveToFirst() || cursor.isNull(0)) return null
            return cursor.getLong(0)
        }
    }

    /// The highest `serverIndex` stored for one chat, or null for none —
    /// what `markRead` moves that chat's own marker up to.
    fun highestServerIndex(chat: String): Long? {
        helper.readableDatabase.rawQuery(
            "SELECT MAX(serverIndex) FROM message WHERE chat = ? AND transport = 'sphinx'", arrayOf(chat),
        ).use { cursor ->
            if (!cursor.moveToFirst() || cursor.isNull(0)) return null
            return cursor.getLong(0)
        }
    }

    /// Whether the newest stored message (by server index) of `chat` is
    /// ours — iOS's `setLastMessagesOnChats` rule for settling a restored
    /// chat as read. False when the chat has no indexed message.
    fun newestMessageFromMe(chat: String): Boolean {
        helper.readableDatabase.rawQuery(
            "SELECT fromMe FROM message WHERE chat = ? AND transport = 'sphinx' AND serverIndex IS NOT NULL ORDER BY serverIndex DESC LIMIT 1",
            arrayOf(chat),
        ).use { cursor ->
            return cursor.moveToFirst() && cursor.getInt(0) != 0
        }
    }

    /// Moves a chat's read marker to `index`, never back (PeelCore's
    /// `markRead` doc comment: "the server's may be past what is stored
    /// here"). `pending` says whether this device could actually tell the
    /// server just now (`Engine.markRead`: true offline, false once the
    /// `read` call has gone out) — kept as `readPending` for
    /// `pendingReads` to find and resend later, and can change on its own
    /// even when `index` doesn't (flushing a pending marker once a
    /// connection comes back resends the *same* index, only to clear the
    /// flag). Returns whether anything actually changed, the way
    /// PeelCore's own `setRead` returns whether the marker moved: a
    /// caller only publishes when it did.
    fun setRead(chat: String, index: Long, pending: Boolean, allowBack: Boolean = false): Boolean {
        val db = helper.writableDatabase
        val existing = readChatState(db, chat)
        val current = existing?.lastRead ?: -1L
        // `allowBack`: Mark unread (`setRead(.., as: .unread)`), the one
        // caller that moves the marker down, to just below a message.
        if (index < current && !allowBack) return false
        if (index == current && pending == (existing?.readPending ?: false)) return false
        val values = ContentValues().apply {
            put("chat", chat)
            put("lastRead", index)
            put("readPending", if (pending) 1 else 0)
            put("muteLevel", existing?.muteLevel ?: 0)
        }
        db.insertWithOnConflict("chatState", null, values, SQLiteDatabase.CONFLICT_REPLACE)
        return true
    }

    /// The server index of the newest counted message from someone else in
    /// `chat` (the types that count as unread, see [conversations]) — what
    /// Mark unread puts the marker just below, so it counts one. Null for none.
    fun newestIncomingIndex(chat: String): Long? {
        helper.readableDatabase.rawQuery(
            "SELECT MAX(serverIndex) FROM message WHERE chat = ? AND fromMe = 0 AND deleted = 0 AND type IN $COUNTED_TYPES",
            arrayOf(chat),
        ).use { cursor ->
            if (!cursor.moveToFirst() || cursor.isNull(0)) return null
            return cursor.getLong(0)
        }
    }

    /// Opening a chat clears its contact's NEW flag (PeelCore's `clearNewContact`). True when it was set.
    fun clearNewContact(chat: String): Boolean {
        val statement = helper.writableDatabase.compileStatement("UPDATE contact SET isNew = 0 WHERE pubkey = ? AND isNew = 1")
        statement.bindString(1, chat)
        return statement.use { it.executeUpdateDelete() } > 0
    }

    /// Sets a chat's own mute level here, keeping its read marker —
    /// PeelCore's `Storage.setMute`. The server holds the level too
    /// (`Engine.setMute` sends it first).
    fun setMute(chat: String, level: Int) {
        val db = helper.writableDatabase
        val existing = readChatState(db, chat)
        val values = ContentValues().apply {
            put("chat", chat)
            put("lastRead", existing?.lastRead)
            put("readPending", if (existing?.readPending == true) 1 else 0)
            put("muteLevel", level)
        }
        db.insertWithOnConflict("chatState", null, values, SQLiteDatabase.CONFLICT_REPLACE)
    }

    /// This chat's own read marker, or null if it has none yet — the
    /// snapshot a conversation screen takes once, right as it opens and
    /// before its own `markRead` call moves it, to know where "new
    /// messages" started this time (PeelCore's own `AppModel.newMessages`,
    /// captured the same way at open).
    fun lastRead(chat: String): Long? = readChatState(helper.readableDatabase, chat)?.lastRead

    /// `chatState.muteLevel` for `chat`: 0 all, 1 mentions only, 2 muted.
    fun muteLevel(chat: String): Int = readChatState(helper.readableDatabase, chat)?.muteLevel ?: 0

    /// Read markers set here while offline, not yet sent — PeelCore's
    /// `pendingReads`. What `Engine.fetchReadsAndMutes`'s
    /// `publishPendingReads` resends once a connection answers `getReads`.
    fun pendingReads(): Map<String, Long> {
        val reads = mutableMapOf<String, Long>()
        helper.readableDatabase.query(
            "chatState", arrayOf("chat", "lastRead"), "transport = 'sphinx' AND readPending != 0 AND lastRead IS NOT NULL",
            null, null, null, null,
        ).use { cursor ->
            while (cursor.moveToNext()) reads[cursor.getString(0)] = cursor.getLong(1)
        }
        return reads
    }

    /// The server's own read markers (`RunReturn.lastRead`, decoded by the
    /// caller), which are the truth once they answer `getReads` — applied
    /// to every chat they name, *except* one with a marker set here that
    /// hasn't reached the server yet (`readPending`): that one is left for
    /// `publishPendingReads` to push forward instead of being quietly
    /// reset backward by an answer that predates it.
    fun applyServerReads(reads: Map<String, Long>, except: Set<String> = emptySet()) {
        if (reads.isEmpty()) return
        val db = helper.writableDatabase
        db.beginTransaction()
        try {
            for ((chat, index) in reads) {
                if (chat in except || SignalChatId.isSignal(chat) || NostrChatId.isNostr(chat)) continue
                val existing = readChatState(db, chat)
                if (existing?.readPending == true) continue
                val values = ContentValues().apply {
                    put("chat", chat)
                    put("lastRead", index)
                    put("readPending", 0)
                    put("muteLevel", existing?.muteLevel ?: 0)
                    put("transport", MessageTransport.SPHINX.raw)
                }
                db.insertWithOnConflict("chatState", null, values, SQLiteDatabase.CONFLICT_REPLACE)
            }
            db.setTransactionSuccessful()
        } finally {
            db.endTransaction()
        }
    }

    /// The server's own mute levels (`RunReturn.muteLevels`), applied the
    /// same way as reads — set from another device (or a previous session),
    /// or here (`Engine.setMute`), whose chats `except` skips: an answer
    /// asked before this device's own change must not undo it.
    fun applyServerMutes(mutes: Map<String, Int>, except: Set<String> = emptySet()) {
        if (mutes.isEmpty()) return
        val db = helper.writableDatabase
        db.beginTransaction()
        try {
            for ((chat, level) in mutes) {
                if (chat in except || SignalChatId.isSignal(chat) || NostrChatId.isNostr(chat)) continue
                val existing = readChatState(db, chat)
                val values = ContentValues().apply {
                    put("chat", chat)
                    put("lastRead", existing?.lastRead)
                    put("readPending", if (existing?.readPending == true) 1 else 0)
                    put("muteLevel", level)
                    put("transport", MessageTransport.SPHINX.raw)
                }
                db.insertWithOnConflict("chatState", null, values, SQLiteDatabase.CONFLICT_REPLACE)
            }
            db.setTransactionSuccessful()
        } finally {
            db.endTransaction()
        }
    }

    private data class ChatStateRow(val lastRead: Long?, val readPending: Boolean, val muteLevel: Int)

    private fun readChatState(db: SQLiteDatabase, chat: String): ChatStateRow? {
        db.query(
            "chatState", arrayOf("lastRead", "readPending", "muteLevel"),
            "chat = ?", arrayOf(chat), null, null, null,
        ).use { cursor ->
            if (!cursor.moveToFirst()) return null
            return ChatStateRow(
                lastRead = if (cursor.isNull(0)) null else cursor.getLong(0),
                readPending = cursor.getInt(1) != 0,
                muteLevel = cursor.getInt(2),
            )
        }
    }

    /// One chat's messages, oldest first — what a conversation screen
    /// shows. Not paged yet: fine for how little history a real account
    /// here has per chat so far, revisit once a busy tribe makes "load
    /// more" worth building.
    /// Messages that may announce a call (a call message, or text holding a
    /// call room link) since [sinceMs], newest first — PeelCore's
    /// `Storage.recentCallMessages`.
    fun recentCallMessages(sinceMs: Long): List<MessageRow> = readMessages(
        "timestamp >= ? AND deleted = 0 AND (type = 32 OR (type = 0 AND instr(body, 'sphinx.call.') > 0))",
        arrayOf(sinceMs.toString()), "timestamp DESC, id DESC",
    ).take(500)

    fun messages(chat: String, enabledTransports: Set<MessageTransport>? = null): List<MessageRow> {
        val link = contactLink(chat)
        val rows = if (link != null && link.chatIds.isNotEmpty()) {
            val chatIds = if (enabledTransports != null) {
                link.linkedTransports.filter { it in enabledTransports }.mapNotNull { link.chatId(it) }.ifEmpty { listOf(chat) }
            } else {
                link.chatIds
            }
            val placeholders = chatIds.joinToString(",") { "?" }
            readMessages("chat IN ($placeholders)", chatIds.toTypedArray(), "timestamp ASC, id ASC")
        } else {
            readMessages("chat = ?", arrayOf(chat), "timestamp ASC, id ASC")
        }
        return if (enabledTransports == null) {
            rows
        } else {
            val allowedRaw = enabledTransports.mapTo(hashSetOf()) { it.raw }
            rows.filter { it.transport in allowedRaw }
        }
    }

    /// A chat's messages matching [query], newest first (`timestamp DESC, id DESC`), at most [limit], deleted
    /// ones never, thread messages included — the whole stored history, not a page of it (iOS `searchMessages`).
    /// Every term must be in the message's text or caption, in any order: through the FTS5 index `messageText`
    /// (v19) when this device's SQLite could build it, else (or if it fails) a `LIKE` over `content`, which
    /// matches the same words but is case-insensitive for ASCII only and blind to accents. `from:` keeps the
    /// messages whose sender's alias contains the name (case-insensitive; our own are ours, a direct
    /// message's other side is the contact's alias) — decided here, in Kotlin, since a sender is stored as JSON.
    fun searchMessages(
        query: MessageQuery,
        chat: String,
        limit: Int = 1000,
        enabledTransports: Set<MessageTransport>? = null,
    ): List<MessageRow> {
        if (query.isEmpty || limit <= 0) return emptyList()
        val db = helper.readableDatabase
        val order = "timestamp DESC, id DESC"
        val link = contactLink(chat)
        val chatIds = if (link != null && link.chatIds.isNotEmpty()) {
            if (enabledTransports != null) {
                link.linkedTransports.filter { it in enabledTransports }.mapNotNull { link.chatId(it) }.ifEmpty { listOf(chat) }
            } else {
                link.chatIds
            }
        } else {
            listOf(chat)
        }
        val chatWhere = if (chatIds.size > 1) {
            "chat IN (${chatIds.joinToString(",") { "?" }})"
        } else {
            "chat = ?"
        }
        val transportFilter = if (enabledTransports != null) {
            val allowed = enabledTransports.map { it.raw }
            if (allowed.isEmpty()) return emptyList()
            " AND transport IN (${allowed.joinToString(",") { "?" }})"
        } else {
            ""
        }
        val transportArgs = enabledTransports?.map { it.raw }?.toTypedArray() ?: emptyArray()
        val chatArgs = chatIds.toTypedArray() + transportArgs
        val base = "$chatWhere$transportFilter AND deleted = 0 AND content IS NOT NULL"
        // A `from:` filter runs after the query, so the limit then does too.
        val sqlLimit = if (query.from == null) limit.toString() else null
        var rows: List<MessageRow>? = null
        if (query.terms.isNotEmpty() && hasMessageIndex(db)) {
            rows = try {
                readMessages(
                    "$base AND id IN (SELECT rowid FROM messageText WHERE messageText MATCH ?)",
                    chatArgs + query.ftsMatch, order, sqlLimit,
                )
            } catch (e: android.database.SQLException) {
                null
            }
        }
        val found: List<MessageRow> = rows ?: run {
            val like = query.terms.joinToString("") { " AND content LIKE ? ESCAPE '\\'" }
            readMessages(base + like, chatArgs + query.terms.map { "%" + escapeLike(it) + "%" }, order, sqlLimit)
        }
        val name = query.from ?: return found
        val mine = value(Setting.ALIAS)
        val theirs = db.rawQuery("SELECT alias FROM contact WHERE pubkey = ?", arrayOf(link?.unifiedId ?: chat)).use { if (it.moveToFirst()) it.getString(0) else null }
        return found.filter { row ->
            val alias = aliasOf(row.sender) ?: if (row.fromMe) mine else theirs
            alias != null && alias.contains(name, ignoreCase = true)
        }.take(limit)
    }

    private fun hasMessageIndex(db: SQLiteDatabase): Boolean =
        db.rawQuery("SELECT 1 FROM sqlite_master WHERE type = 'table' AND name = 'messageText'", null).use { it.moveToFirst() }

    /// The newest `limit` messages that mention this account's own tribe
    /// alias, newest first — PeelCore's `Storage.mentions()`. There is no
    /// `mentionsMe` column here: a SQL prefilter (someone else's, not deleted,
    /// in a tribe, text containing an `@`) picks the candidates and
    /// `Mentions.mentions` decides in Kotlin. "@all" is not a mention for
    /// this list, only the alias itself.
    fun mentions(myAlias: String, limit: Int = 200): List<MessageRow> = mentionRows(myAlias).take(limit)

    /// Mentions past their chat's read marker, over every tribe — PeelCore's
    /// `unreadMentions`, the count on the Dashboard's Mentions row. A chat
    /// with no marker counts them all; a message with no server index yet
    /// never does.
    fun unreadMentions(myAlias: String): Long {
        val lastReads = HashMap<String, Long>()
        return mentionRows(myAlias).count { row ->
            val index = row.serverIndex ?: return@count false
            index > lastReads.getOrPut(row.chat) { lastRead(row.chat) ?: -1L }
        }.toLong()
    }

    private fun mentionRows(myAlias: String): List<MessageRow> {
        val aliases = setOf(Mentions.tribeAlias(myAlias))
        return readMessages(
            "fromMe = 0 AND deleted = 0 AND type IN (0, $attachmentMessageType) AND body LIKE '%@%' " +
                "AND chat IN (SELECT pubkey FROM contact WHERE isTribe = 1)",
            emptyArray(), "timestamp DESC, id DESC",
        ).filter { row -> Mentions.mentions(messageContent(row.body), aliases) }
    }

    private fun readMessages(selection: String, args: Array<String>, orderBy: String, limit: String? = null): List<MessageRow> {
        val rows = mutableListOf<MessageRow>()
        helper.readableDatabase.query(
            "message",
            arrayOf(
                "id", "uuid", "serverIndex", "type", "chat", "fromMe", "sender", "body", "msat", "timestamp", "tag",
                "paymentHash", "status", "replyUuid", "threadUuid", "deleted", "firstSentAt", "autoResentAt",
                "transport", "isControl", "reactionsJson", "editedAt", "stickerJson",
                "signalAttachmentsJson", "signalLocalPath", "signalTimestamp", "nostrEventId",
            ),
            selection, args, null, null, orderBy, limit,
        ).use { cursor ->
            while (cursor.moveToNext()) {
                rows.add(
                    MessageRow(
                        id = cursor.getLong(0),
                        uuid = cursor.getString(1),
                        serverIndex = if (cursor.isNull(2)) null else cursor.getLong(2),
                        type = cursor.getInt(3),
                        chat = cursor.getString(4),
                        fromMe = cursor.getInt(5) != 0,
                        sender = cursor.getString(6),
                        body = cursor.getString(7),
                        msat = if (cursor.isNull(8)) null else cursor.getLong(8),
                        timestamp = if (cursor.isNull(9)) null else cursor.getLong(9),
                        tag = cursor.getString(10),
                        paymentHash = cursor.getString(11),
                        status = cursor.getString(12),
                        replyUuid = cursor.getString(13),
                        threadUuid = cursor.getString(14),
                        deleted = cursor.getInt(15) != 0,
                        firstSentAt = if (cursor.isNull(16)) null else cursor.getLong(16),
                        autoResentAt = if (cursor.isNull(17)) null else cursor.getLong(17),
                        transport = cursor.getString(18) ?: MessageTransport.SPHINX.raw,
                        isControl = cursor.getInt(19) != 0,
                        reactionsJson = cursor.getString(20),
                        editedAt = if (cursor.isNull(21)) null else cursor.getLong(21),
                        stickerJson = cursor.getString(22),
                        signalAttachmentsJson = cursor.getString(23),
                        signalLocalPath = cursor.getString(24),
                        signalTimestamp = if (cursor.isNull(25)) null else cursor.getLong(25),
                        nostrEventId = cursor.getString(26),
                    ),
                )
            }
        }
        return rows
    }

    /// One page of history, stored `INSERT OR IGNORE`: a message a page
    /// repeats (two runs overlapping at a boundary) is simply skipped by
    /// its `uuid`, same as PeelCore's unique `uuid` column does. A row
    /// `Engine.sendMessage` already stored optimistically (`PENDING`) is
    /// its own kind of repeat — its own echo, now coming back through the
    /// ordinary live/restore path under the same `uuid` — and is ignored
    /// here the same way, but counts as proof the send actually reached
    /// the server: moved to `DELIVERED` rather than left exactly as
    /// `insertWithOnConflict` would leave it (unmatched silently, since
    /// `CONFLICT_IGNORE` cannot also update the row it left alone).
    fun insertMessages(rows: List<MessageRow>, contacts: List<ContactRow> = emptyList(), marksNewContacts: Boolean = false) {
        if (rows.isEmpty() && contacts.isEmpty()) return
        val db = helper.writableDatabase
        db.beginTransaction()
        try {
            for (row in rows) {
                val values = ContentValues().apply {
                    put("uuid", row.uuid)
                    put("serverIndex", row.serverIndex)
                    put("type", row.type)
                    put("chat", row.chat)
                    put("fromMe", if (row.fromMe) 1 else 0)
                    put("sender", row.sender)
                    put("body", row.body)
                    put("msat", row.msat)
                    put("timestamp", row.timestamp)
                    put("tag", row.tag)
                    put("paymentHash", row.paymentHash)
                    put("status", row.status)
                    // Derived from `body` here, once, at the one place
                    // every message (sent or received) is written —
                    // never from `row.replyUuid`/`threadUuid` directly,
                    // since `body` is the actual source of truth and a
                    // caller building a `MessageRow` by hand never sets
                    // those two fields itself (`Engine.sendMessage`, say,
                    // only ever sets `body`).
                    put("replyUuid", extractReplyUuid(row.body))
                    put("threadUuid", extractThreadUuid(row.body))
                    // What the search index reads (`messageText`, v19); its triggers keep the index in step.
                    put("content", if (row.deleted) null else searchContent(row.type, row.body))
                    // A control message in a direct message is a line, never unread (iOS `isControl`; not in a tribe).
                    put("isControl", if (ControlMessages.control(row.type, row.deleted, row.body) != null && !isTribe(db, row.chat)) 1 else 0)
                }
                // The echo of a message this device already stored optimistically, under
                // no uuid or another one (a call, say): it takes that row over rather than
                // adding a second one beside it.
                if (adoptPending(db, row)) continue
                val inserted = db.insertWithOnConflict("message", null, values, SQLiteDatabase.CONFLICT_IGNORE)
                // Someone who joined with one of our invites adds us with its code
                // (a key exchange, type 10, whose sender names it): the invite is used.
                if (inserted != -1L && row.type == CONTACT_KEY_MESSAGE_TYPE && !row.fromMe) {
                    inviteCodeOf(row.sender)?.let { markInviteUsed(db, it, row.chat) }
                }
                // Someone adding this account for the first time is a new contact until opened (not when restoring:
                // `marksNewContacts` false). Their contact row may not exist yet; `upsertContact` keeps the flag.
                if (inserted != -1L && marksNewContacts && row.type == CONTACT_KEY_MESSAGE_TYPE && !row.fromMe) {
                    db.execSQL("INSERT OR IGNORE INTO contact (pubkey) VALUES (?)", arrayOf(row.chat))
                    db.execSQL(
                        "UPDATE contact SET isNew = 1, addedAt = COALESCE(addedAt, ?) WHERE pubkey = ?",
                        arrayOf<Any?>(row.timestamp ?: System.currentTimeMillis(), row.chat),
                    )
                }
                if (inserted == -1L && row.uuid != null) {
                    db.execSQL(
                        "UPDATE message SET status = 'DELIVERED' WHERE uuid = ? AND status = 'PENDING'",
                        arrayOf(row.uuid),
                    )
                }
            }
            applyDeletes(db, rows)
            // The contacts these messages reveal go in the same
            // transaction (in order, so "newest wins" still holds): a
            // restore page used to cost one transaction for its messages
            // plus two more writes *per message* for the contact, each
            // its own journal sync.
            for (c in contacts) upsertContact(db, c.pubkey, c.alias, c.photoUrl, c.isTribe, c.ready)
            db.setTransactionSuccessful()
        } finally {
            db.endTransaction()
        }
    }

    private fun isTribe(db: SQLiteDatabase, chat: String): Boolean =
        db.rawQuery("SELECT 1 FROM contact WHERE pubkey = ? AND isTribe = 1", arrayOf(chat)).use { it.moveToFirst() }

    /// Whether [row], an echo of our own message (it has a server index), was folded into the
    /// optimistic row this device stored when sending: a pending row with no server index
    /// that has the same tag, or - when it was stored with no uuid - the same chat, type
    /// and body. The row then carries the echo's uuid and index and is delivered. A row
    /// already stored under the echo's own uuid is left to the normal conflict path.
    private fun adoptPending(db: SQLiteDatabase, row: MessageRow): Boolean {
        if (!row.fromMe || row.serverIndex == null || row.uuid == null) return false
        db.rawQuery("SELECT 1 FROM message WHERE uuid = ?", arrayOf(row.uuid)).use { if (it.moveToFirst()) return false }
        val id = pendingMatch(db, "tag = ?", row.tag?.let { arrayOf(row.chat, row.type.toString(), it) })
            ?: pendingMatch(db, "uuid IS NULL AND body = ?", row.body?.let { arrayOf(row.chat, row.type.toString(), it) })
            ?: return false
        db.execSQL(
            "UPDATE message SET uuid = ?, serverIndex = ?, status = 'DELIVERED' WHERE id = ?",
            arrayOf<Any?>(row.uuid, row.serverIndex, id),
        )
        return true
    }

    private fun pendingMatch(db: SQLiteDatabase, clause: String, args: Array<String>?): Long? {
        if (args == null) return null
        db.rawQuery(
            "SELECT id FROM message WHERE fromMe = 1 AND serverIndex IS NULL AND status = 'PENDING' " +
                "AND chat = ? AND type = ? AND $clause ORDER BY id LIMIT 1",
            args,
        ).use { return if (it.moveToFirst()) it.getLong(0) else null }
    }

    /// A type-17 message in this batch deletes the message it names by
    /// `replyUuid`, for everyone — PeelCore's own `applyDelete`, ported
    /// with its exact authorization rule minus the one piece this port
    /// cannot check (a tribe *owner* deleting someone else's message: no
    /// membership/role table exists here yet, `docs/phases/14-message-
    /// menu.md`'s own "Open"). Re-reads each delete row's own *stored*
    /// state rather than trusting the `MessageRow` passed in, because the
    /// same uuid may have just been inserted fresh (a received delete) or
    /// resolved a conflict (this device's own delete, finally echoed back
    /// — `insertMessages`'s own `status` flip above, in the very same
    /// transaction, already landed by the time this runs).
    ///
    /// A delete still `fromMe` and `PENDING` (not yet confirmed the
    /// server has it) is skipped — PeelCore's own comment on this is
    /// exact: "a delete that fails to send leaves the message as
    /// everyone else still sees it." The next batch that confirms it
    /// (an echo, or `markSendStatus`) applies it then.
    private fun applyDeletes(db: SQLiteDatabase, rows: List<MessageRow>) {
        val deleteUuids = rows.filter { it.type == deleteMessageType }.mapNotNull { it.uuid }.distinct()
        for (deleteUuid in deleteUuids) {
            db.query(
                "message", arrayOf("chat", "fromMe", "sender", "status", "replyUuid"),
                "uuid = ? AND type = ?", arrayOf(deleteUuid, deleteMessageType.toString()), null, null, null,
            ).use { cursor ->
                if (!cursor.moveToFirst()) return@use
                val chat = cursor.getString(0)
                val deleteFromMe = cursor.getInt(1) != 0
                val deleteSender = cursor.getString(2)
                val status = cursor.getString(3)
                val replyUuid = cursor.getString(4) ?: return@use
                if (deleteFromMe && status == "PENDING") return@use

                db.query(
                    "message", arrayOf("id", "type", "fromMe", "sender", "deleted"),
                    "chat = ? AND uuid = ?", arrayOf(chat, replyUuid), null, null, null,
                ).use { target ->
                    if (!target.moveToFirst()) return@use
                    val type = target.getInt(1)
                    if (type != 0 && type != attachmentMessageType) return@use
                    if (target.getInt(4) != 0) return@use // already deleted
                    val targetFromMe = target.getInt(2) != 0
                    val targetSender = target.getString(3)
                    val isTribe = db.query(
                        "contact", arrayOf("isTribe"), "pubkey = ?", arrayOf(chat), null, null, null,
                    ).use { c -> c.moveToFirst() && c.getInt(0) != 0 }
                    val allowed = if (deleteFromMe) {
                        targetFromMe
                    } else if (isTribe) {
                        val deleterAlias = aliasOf(deleteSender)
                        !targetFromMe && deleterAlias != null && deleterAlias == aliasOf(targetSender)
                    } else {
                        !targetFromMe
                    }
                    if (!allowed) return@use
                    db.execSQL(
                        "UPDATE message SET deleted = 1, body = NULL, content = NULL WHERE id = ?",
                        arrayOf(target.getLong(0)),
                    )
                }
            }
        }
    }

    /// What the mixer said about a tag this account sent under, whether
    /// live (`RunReturn.sentStatus`) or in a `getTags` reply — PeelCore's
    /// `Storage.applyStatus`, the one forward-only rule: no status or
    /// `PENDING` becomes `DELIVERED`, `UNSETTLED` (money sends only) or
    /// `FAILED`; `UNSETTLED` becomes `DELIVERED` or `FAILED`; `FAILED`
    /// becomes `DELIVERED` (the server had it after all); `DELIVERED` never
    /// changes. A tag naming no stored row is a no-op. Returns whether a
    /// message row moved.
    fun markSendStatus(tag: String, status: SendStatus, error: String? = null): Boolean {
        val from = status.movesFrom
        if (from.isEmpty()) return false
        val fromSql = from.joinToString(",") { "'$it'" }
        val onlyMoney = if (status == SendStatus.UNSETTLED) {
            "AND type IN (${MONEY_SEND_TYPES.joinToString(",")})"
        } else ""
        val db = helper.writableDatabase
        db.execSQL(
            "UPDATE message SET status = ? WHERE tag = ? AND fromMe = 1 AND (status IS NULL OR status IN ($fromSql)) $onlyMoney",
            arrayOf(status.raw, tag),
        )
        val moved = db.compileStatement("SELECT changes()").simpleQueryForLong() > 0
        // The invoice we pay, and the keysend sent for an app, follow it by the same rule (iOS `applyStatus`).
        applyTrackedStatus(db, tag, status, error)
        // The invite this payment funds follows it (PeelCore's `applyStatus`).
        InviteRules.forFunding(status)?.let { next ->
            val fromInvite = InviteRules.fundingMovesFrom(status).joinToString(",") { "'${it.raw}'" }
            if (fromInvite.isNotEmpty()) {
                db.execSQL(
                    "UPDATE invite SET status = ? WHERE tag = ? AND status IN ($fromInvite)",
                    arrayOf(next.raw, tag),
                )
            }
        }
        return moved
    }

    /// The invoice we pay and the keysend sent for an app, moved by the one forward-only rule (iOS `applyStatus`): a status only moves forward
    /// (pending → unsettled → failed → complete; a complete one never changes). A COMPLETE stamps `paidAt` once and clears the reason; a FAILED
    /// keeps the server's reason (an earlier one if it gives none).
    private fun applyTrackedStatus(db: SQLiteDatabase, tag: String, status: SendStatus, error: String?) {
        val from = status.movesFrom
        if (from.isEmpty()) return
        val fromSql = from.joinToString(",") { "'$it'" }
        val raw = if (status == SendStatus.DELIVERED) InvoiceRecord.Status.PAID.raw else status.raw
        val set = "status = ?1, paidAt = CASE WHEN ?1 = 'COMPLETE' THEN COALESCE(paidAt, ?2) ELSE paidAt END, " +
            "error = CASE WHEN ?1 = 'FAILED' THEN COALESCE(?3, error) WHEN ?1 = 'COMPLETE' THEN NULL ELSE error END"
        val args = arrayOf<Any?>(raw, System.currentTimeMillis(), error, tag)
        db.execSQL("UPDATE invoice SET $set WHERE tag = ?4 AND incoming = 0 AND status IN ($fromSql)", args)
        db.execSQL("UPDATE keysend SET $set WHERE tag = ?4 AND status IN ($fromSql)", args)
        walletRecordsVersionFlow.value += 1
    }

    /// The mixer's word on a payment's tag, for the invoice we pay and the keysend sent for an app only (a message row moves through [markSendStatus]).
    fun markInvoiceSendStatus(tag: String, delivered: Boolean, error: String? = null) =
        applyTrackedStatus(helper.writableDatabase, tag, if (delivered) SendStatus.DELIVERED else SendStatus.FAILED, error)

    // MARK: - Invites

    /// An invite made here, written before its payment is published.
    fun insertInvite(invite: InviteRecord) {
        helper.writableDatabase.insertWithOnConflict(
            "invite", null,
            ContentValues().apply {
                put("code", invite.code)
                put("link", invite.link)
                put("amountMsat", invite.amountMsat)
                put("nickname", invite.nickname)
                put("message", invite.message)
                put("tag", invite.tag)
                put("status", invite.status.raw)
                put("createdAt", invite.createdAt)
                put("usedBy", invite.usedBy)
            },
            SQLiteDatabase.CONFLICT_REPLACE,
        )
    }

    /// Every invite made here, newest first.
    fun invites(): List<InviteRecord> =
        helper.readableDatabase.query("invite", null, null, null, null, null, "createdAt DESC")
            .use { c -> buildList { while (c.moveToNext()) readInvite(c)?.let(::add) } }

    fun invite(code: String): InviteRecord? =
        helper.readableDatabase.query("invite", null, "code = ?", arrayOf(code.lowercase()), null, null, null)
            .use { c -> if (c.moveToFirst()) readInvite(c) else null }

    private fun readInvite(c: android.database.Cursor): InviteRecord? {
        val status = InviteRecord.Status.fromRaw(c.getString(c.getColumnIndexOrThrow("status"))) ?: return null
        fun text(name: String) = c.getColumnIndexOrThrow(name).let { if (c.isNull(it)) null else c.getString(it) }
        return InviteRecord(
            code = c.getString(c.getColumnIndexOrThrow("code")),
            link = c.getString(c.getColumnIndexOrThrow("link")),
            amountMsat = c.getLong(c.getColumnIndexOrThrow("amountMsat")),
            nickname = text("nickname"),
            message = text("message"),
            tag = text("tag"),
            status = status,
            createdAt = c.getLong(c.getColumnIndexOrThrow("createdAt")),
            usedBy = text("usedBy"),
        )
    }

    /// Moves an invite from one of `from` to `to`; false when it was in none.
    fun setInviteStatus(code: String, to: InviteRecord.Status, from: List<InviteRecord.Status>): Boolean {
        val db = helper.writableDatabase
        val marks = from.joinToString(",") { "?" }
        // `executeUpdateDelete` counts on the connection that ran it: `changes()` run
        // afterwards could land on another pooled connection (WAL).
        val statement = db.compileStatement("UPDATE invite SET status = ? WHERE code = ? AND status IN ($marks)")
        statement.bindAllArgsAsStrings((listOf(to.raw, code.lowercase()) + from.map { it.raw }).toTypedArray())
        return statement.use { it.executeUpdateDelete() } > 0
    }

    /// Whoever joined with `code` added this account: its invite is used, if it was still waiting.
    fun markInviteUsed(code: String, by: String) = markInviteUsed(helper.writableDatabase, code, by)

    private fun markInviteUsed(db: SQLiteDatabase, code: String, by: String) {
        val pending = InviteRecord.PENDING_STATUSES.map { it.raw }
        db.execSQL(
            "UPDATE invite SET status = ?, usedBy = ? WHERE code = ? AND status IN (${pending.joinToString(",") { "?" }})",
            (listOf(InviteRecord.Status.USED.raw, by, code.lowercase()) + pending).toTypedArray(),
        )
    }

    /// The invite code a type-10 message's sender JSON carries (`code`), if any.
    private fun inviteCodeOf(sender: String?): String? {
        val json = sender ?: return null
        return runCatching { org.json.JSONObject(json).optString("code") }.getOrNull()?.takeIf { it.isNotEmpty() }
    }

    /// Delivered-or-failed shorthand kept for the live `sentStatus` call sites.
    fun markSendStatus(tag: String, delivered: Boolean) {
        markSendStatus(tag, if (delivered) SendStatus.DELIVERED else SendStatus.FAILED)
    }

    /// The tags of this chat's own messages the server has not confirmed or
    /// refused (no status, or `PENDING`), newest first, at most 200 —
    /// PeelCore's `unconfirmedTags(in:)`, what `Engine.checkOwnMessageStatus`
    /// asks about when a chat is open.
    fun unconfirmedTags(chat: String): List<String> =
        helper.readableDatabase.query(
            "message", arrayOf("tag"),
            "chat = ? AND fromMe = 1 AND deleted = 0 AND tag IS NOT NULL AND (status IS NULL OR status = 'PENDING')",
            arrayOf(chat), null, null, "id DESC", "200",
        ).use { c -> buildList { while (c.moveToNext()) add(c.getString(0)) } }

    /// One stored message by its row id, or null.
    fun message(id: Long): MessageRow? = readMessages("id = ?", arrayOf(id.toString()), "id ASC").firstOrNull()

    /// Our messages of the resendable types still undelivered (pending or
    /// failed), carrying no sats, outside any tribe, never sent again by a
    /// reconnect, and first sent at or after [since] (ms), oldest first, at
    /// most 100: what a reconnect may send again (`Engine.resendRecent`) —
    /// PeelCore's `undeliveredSends(since:)`.
    fun undeliveredSends(since: Long): List<MessageRow> = readMessages(
        "transport = 'sphinx' AND fromMe = 1 AND deleted = 0 AND status IN ('PENDING', 'FAILED') AND type IN (${SendRetry.RESENDABLE_TYPES.joinToString(",")}) " +
            "AND COALESCE(msat, 0) = 0 AND autoResentAt IS NULL AND COALESCE(firstSentAt, timestamp) >= CAST(? AS INTEGER) " +
            "AND chat NOT IN (SELECT pubkey FROM contact WHERE isTribe = 1)",
        arrayOf(since.toString()), "COALESCE(firstSentAt, timestamp) ASC, id ASC",
    ).take(100)

    /// A send of ours sent again: the row keeps its id (so no second
    /// message appears) and takes the new uuid, tag and time — PeelCore's
    /// `Commit.resend`. One conditional UPDATE, so a second Retry racing
    /// the first (or an echo or status that landed since) finds the row no
    /// longer eligible and changes nothing: it is `PENDING` again after
    /// this, which the same rule (a pending row must be older than
    /// [SendRetry.CONFIRMATION_TIMEOUT_MS] at [now]) refuses until then. Eligible: failed, or pending and unable to have paid
    /// (`SendRetry.mayHavePaid`). Returns whether the row moved.
    fun commitResend(
        id: Long, chat: String, uuid: String?, tag: String?, paymentHash: String?, msat: Long?, now: Long, auto: Boolean,
    ): Boolean {
        val db = helper.writableDatabase
        val types = SendRetry.RESENDABLE_TYPES.joinToString(",")
        val moneyTypes = MONEY_SEND_TYPES.joinToString(",")
        val update = db.compileStatement(
            """
            UPDATE message SET uuid = ?, tag = ?, paymentHash = ?, msat = ?, status = 'PENDING', timestamp = ?,
                firstSentAt = COALESCE(firstSentAt, timestamp), autoResentAt = COALESCE(?, autoResentAt)
            WHERE id = ? AND chat = ? AND fromMe = 1 AND deleted = 0 AND type IN ($types)
                AND (status = 'FAILED' OR (status = 'PENDING' AND COALESCE(timestamp, 0) < ? - ${SendRetry.CONFIRMATION_TIMEOUT_MS}
                    AND NOT (tag IS NOT NULL AND (COALESCE(msat, 0) > 0 OR type IN ($moneyTypes)))))
            """.trimIndent(),
        )
        var i = 0
        for (value in listOf<Any?>(uuid, tag, paymentHash, msat, now, if (auto) now else null, id, chat, now)) {
            i++
            when (value) {
                null -> update.bindNull(i)
                is Long -> update.bindLong(i, value)
                else -> update.bindString(i, value.toString())
            }
        }
        return update.executeUpdateDelete() > 0
    }

    /// Drops an undelivered message of ours from this device: it never
    /// reached the server, so there is nothing to delete anywhere else.
    /// Only a row [SendRetry.isDiscardable] allows (re-checked here against
    /// what is stored now, so a message delivered since is never lost).
    /// Returns whether a row went.
    fun discardUndelivered(id: Long, now: Long = System.currentTimeMillis()): Boolean {
        val row = message(id) ?: return false
        if (!SendRetry.isDiscardable(row, now)) return false
        return helper.writableDatabase.delete(
            "message", "id = ? AND fromMe = 1 AND status IN ('PENDING', 'FAILED')", arrayOf(id.toString()),
        ) > 0
    }

    /// A send tracked by tag that the server has not confirmed or refused (iOS `PendingSend`).
    data class PendingSend(
        val tag: String,
        /// When it was sent or written, in milliseconds since 1970.
        val createdAt: Long,
        /// It pays: a payment, boost or purchase, a message that paid a tribe's price, an invoice we pay, an invite's funding payment or a keysend
        /// sent for an app, so one the server never recorded failed ([SendRetry.UNRECORDED_PAYMENT_TIMEOUT_MS]).
        val movesMoney: Boolean,
    )

    /// Every send of ours the server has not confirmed or refused, for `Engine.checkPendingSends` — PeelCore's `pendingSendTags(textBefore:)`:
    /// our messages still `PENDING` that either may have paid (sats, a payment or boost) or are older than [textBefore] (ms), newest first, at most
    /// 200; our messages with no status at all (restored history, another device's), at most 200, never failed for want of a record; the invoices we
    /// pay still `PENDING`, at most 200; the invites still `sending` (their funding payment's tag); and the keysends sent for apps still `PENDING`, at
    /// most 200. An unsettled one is not asked about: the server handed it on and is done with it.
    fun pendingSends(textBefore: Long): List<PendingSend> {
        val moneyTypes = MONEY_SEND_TYPES.joinToString(",")
        val mayHavePaid = "(tag IS NOT NULL AND (type IN ($moneyTypes) OR COALESCE(msat, 0) > 0))"
        val sql = """
            SELECT tag, createdAt, movesMoney FROM (SELECT tag, COALESCE(timestamp, 0) AS createdAt, $mayHavePaid AS movesMoney
                FROM message WHERE fromMe = 1 AND status = 'PENDING' AND tag IS NOT NULL AND ($mayHavePaid OR COALESCE(timestamp, 0) < CAST(? AS INTEGER))
                ORDER BY id DESC LIMIT 200)
            UNION ALL SELECT tag, createdAt, movesMoney FROM (SELECT tag, COALESCE(timestamp, 0) AS createdAt, 0 AS movesMoney
                FROM message WHERE fromMe = 1 AND status IS NULL AND tag IS NOT NULL ORDER BY id DESC LIMIT 200)
            UNION ALL SELECT tag, createdAt, movesMoney FROM (SELECT tag, createdAt, 1 AS movesMoney FROM invoice
                WHERE incoming = 0 AND status = 'PENDING' AND tag IS NOT NULL ORDER BY createdAt DESC LIMIT 200)
            UNION ALL SELECT tag, createdAt, movesMoney FROM (SELECT tag, createdAt, 1 AS movesMoney FROM invite
                WHERE status = 'sending' AND tag IS NOT NULL ORDER BY createdAt DESC LIMIT 200)
            UNION ALL SELECT tag, createdAt, movesMoney FROM (SELECT tag, createdAt, 1 AS movesMoney FROM keysend
                WHERE status = 'PENDING' ORDER BY createdAt DESC LIMIT 200)
        """.trimIndent()
        return helper.readableDatabase.rawQuery(sql, arrayOf(textBefore.toString()))
            .use { c -> buildList { while (c.moveToNext()) add(PendingSend(c.getString(0), c.getLong(1), c.getInt(2) != 0)) } }
    }

    /// The tags of [pendingSends], each once.
    fun pendingSendTags(textBefore: Long): List<String> = pendingSends(textBefore).map { it.tag }.distinct()

    /// When the oldest money send of ours still waiting on the server and tied to a payment hash was sent, if at or after [since] (ms): how far back
    /// the history must reach to settle it ([reconcileKeysends]); an app's keysend counts as well (iOS `oldestOpenSend`).
    fun oldestOpenSend(since: Long): Long? = scalarLong(
        "SELECT MIN(t) FROM (SELECT MIN(timestamp) AS t FROM message WHERE type IN (${MONEY_SEND_TYPES.joinToString(",")}) AND timestamp >= ?1 " +
            "AND fromMe = 1 AND status IN ('PENDING', 'UNSETTLED') AND paymentHash IS NOT NULL " +
            "UNION ALL SELECT MIN(createdAt) FROM keysend WHERE createdAt >= ?1 AND status IN ('PENDING', 'UNSETTLED'))",
        arrayOf(since.toString()),
    )

    /// A contact's alias/photo, from the newest message naming them so
    /// far — a blank field here means "unknown so far", not "cleared", so
    /// it never overwrites a value already stored (same reasoning as
    /// PeelCore's `contact` migration, which only ever takes the newest row).
    /// `ready` defaults false (only `markContactsReady` sets a direct
    /// contact ready); a tribe passes `ready = true` itself — nothing else
    /// ever confirms one the way the core confirms a direct contact's key
    /// exchange, so being seen at all is as ready as a tribe gets here.
    ///
    /// Once a chat is a tribe, `alias`/`photoUrl` are unconditionally
    /// `null` — never written from a message, whatever this call is asked
    /// to set them to, and never *kept* from one either: a tribe's own
    /// name and photo come from the tribes server itself
    /// (`Engine.contactHint`'s doc comment), not from any message, so
    /// there is no "newest message's alias" for a tribe to fall back to
    /// in the first place. This matters because not every one of a
    /// tribe's own messages carries the `host` field that identifies it
    /// as one — a real restore has some that don't (delivery/control
    /// messages, by the look of them) — so one of those can be the first
    /// call seen for a chat, writing a member's name in as if it belonged
    /// to the chat itself, before a later call reveals it's a tribe.
    /// A row that already was a tribe keeps its stored name/photo; they
    /// are nulled only when a row is newly recognised as a tribe, which
    /// fixes that regardless of call order, and also heals a row a
    /// previous, buggier version of this method already got wrong
    /// — confirmed on a real account (`docs/phases/04-dashboard.md`).
    fun upsertContact(pubkey: String, alias: String?, photoUrl: String?, isTribe: Boolean, ready: Boolean = false) =
        upsertContact(helper.writableDatabase, pubkey, alias, photoUrl, isTribe, ready)

    private fun upsertContact(db: SQLiteDatabase, pubkey: String, alias: String?, photoUrl: String?, isTribe: Boolean, ready: Boolean) {
        val existing = readContact(db, pubkey)
        val tribe = isTribe || existing?.isTribe == true
        val values = ContentValues().apply {
            put("pubkey", pubkey)
            // A tribe's name/photo are never taken from the message, but one
            // already stored for a row that was a tribe (`updateTribeInfo`,
            // the registry's own answer) is kept: nulling it here made every
            // later message of the tribe reset its name to the public key.
            // A row only just recognised as a tribe still drops what a member's
            // message wrote into it.
            val keepTribeInfo = tribe && existing?.isTribe == true
            put("alias", if (tribe) (if (keepTribeInfo) existing?.alias else null) else (alias ?: existing?.alias))
            put("photoUrl", if (tribe) (if (keepTribeInfo) existing?.photoUrl else null) else (photoUrl ?: existing?.photoUrl))
            put("isTribe", if (tribe) 1 else 0)
            put("ready", if (ready || existing?.ready == true) 1 else 0)
            // Stamped only as the contact becomes ready: one already ready from before `addedAt` existed keeps none (v22 gives it
            // its first message's time), or the next write would move every such chat to the top at once.
            put("addedAt", existing?.addedAt ?: if (ready && existing?.ready != true) System.currentTimeMillis() else null)
            // `CONFLICT_REPLACE` replaces the whole row — a price fetched
            // by `updateTribeInfo` must survive the next ordinary message
            // from the same tribe, or it would be silently wiped back to
            // 0 (no price) the moment any other field about it changes.
            put("pricePerMessageMsat", existing?.pricePerMessageMsat ?: 0)
            put("escrowMsat", existing?.escrowMsat ?: 0)
            put("isNew", if (existing?.isNew == true) 1 else 0)
        }
        db.insertWithOnConflict("contact", null, values, SQLiteDatabase.CONFLICT_REPLACE)
        contactsVersionFlow.value += 1
    }

    /// A tribe's real name and photo, from its own registry
    /// (`Engine.TribeInfo.fetch`) — the one legitimate source
    /// `upsertContact` itself refuses to accept them from (a message).
    /// No-op for a pubkey not already known as a tribe: this never turns
    /// a direct contact into one, only fills in what a known tribe's
    /// `contactHint` could never have, by design.
    fun updateTribeInfo(pubkey: String, name: String, photoUrl: String?, pricePerMessageMsat: Long = 0, escrowMsat: Long = 0) {
        val db = helper.writableDatabase
        val existing = readContact(db, pubkey) ?: return
        if (!existing.isTribe) return
        val values = ContentValues().apply {
            put("pubkey", pubkey)
            put("alias", name)
            put("photoUrl", photoUrl)
            put("isTribe", 1)
            put("ready", if (existing.ready) 1 else 0)
            put("addedAt", existing.addedAt)
            put("pricePerMessageMsat", pricePerMessageMsat)
            put("escrowMsat", escrowMsat)
            put("isNew", if (existing.isNew) 1 else 0)
        }
        db.insertWithOnConflict("contact", null, values, SQLiteDatabase.CONFLICT_REPLACE)
        contactsVersionFlow.value += 1
    }

    /// One contact or tribe, for whatever needs more than
    /// `conversations()` shows — a tribe's own price, so far
    /// (`Engine.sendMessage`/`sendImageAttachment`/`sendBoost`).
    fun contact(pubkey: String): ContactRow? = readContact(helper.readableDatabase, pubkey)

    /// Marks contacts the core itself now recognises (`listContacts`) —
    /// "ready" the way PeelCore's `contact.ready` is: the core holds their
    /// key, so this is a real conversation, not just a name seen in a
    /// message. Never a tribe: `listContacts` is the core's own direct-contact
    /// registry, tribes aren't in it.
    fun markContactsReady(pubkeys: List<String>) {
        if (pubkeys.isEmpty()) return
        val db = helper.writableDatabase
        db.beginTransaction()
        try {
            for (pubkey in pubkeys) {
                val existing = readContact(db, pubkey)
                val values = ContentValues().apply {
                    put("pubkey", pubkey)
                    put("alias", existing?.alias)
                    put("photoUrl", existing?.photoUrl)
                    put("isTribe", if (existing?.isTribe == true) 1 else 0)
                    put("ready", 1)
                    // Only a contact becoming ready now is stamped (as in `upsertContact`): marking everyone ready again after a
                    // key exchange must not give every older chat with no message today's time.
                    put("addedAt", existing?.addedAt ?: if (existing?.ready == true) null else System.currentTimeMillis())
                    put("pricePerMessageMsat", existing?.pricePerMessageMsat ?: 0)
                    put("escrowMsat", existing?.escrowMsat ?: 0)
                    put("isNew", if (existing?.isNew == true) 1 else 0)
                }
                db.insertWithOnConflict("contact", null, values, SQLiteDatabase.CONFLICT_REPLACE)
        contactsVersionFlow.value += 1
            }
            db.setTransactionSuccessful()
        } finally {
            db.endTransaction()
        }
    }

    /// The dashboard's rows: every ready contact or tribe, with its newest
    /// "last message" if it has one, newest chat first — PeelCore's
    /// `conversationsSQL`. Only text/attachment (0, 6) and undeleted
    /// payment/call (5, 32) messages with visible words count (noWords is
    /// approximated by a non-blank body), newest `timestamp DESC, id DESC`;
    /// joins and control messages never move a chat, nor do boosts — except
    /// any undeleted boost ([ANY_BOOST]), mine or theirs, on any message: it is
    /// the last message and the preview too. Order is
    /// `lastTimestamp IS NULL, lastTimestamp DESC, alias`: chats without
    /// such a message last, ties broken by plain alias ascending.
    ///
    /// Every undeleted boost from someone else counts toward unread, whatever
    /// message it targets (Tom: the server's badge counts all of them); our own
    /// boosts never do. The row badge, the app-icon total and read-all all sum
    /// this one count.
    fun conversations(enabledTransports: Set<MessageTransport>? = null): List<ConversationRow> {
        val raw = mutableListOf<ConversationRow>()
        val allowedRaw = enabledTransports?.mapTo(hashSetOf()) { it.raw }
        helper.readableDatabase.rawQuery(
            """
            SELECT
                c.pubkey, c.alias, c.photoUrl, c.isTribe,
                l.body,
                l.timestamp,
                l.fromMe,
                (SELECT COUNT(*) FROM message m
                    WHERE m.chat = c.pubkey AND m.fromMe = 0 AND m.isControl = 0
                        AND m.type IN (0, 5, 6, 2, 32, 29)
                        AND m.serverIndex > COALESCE((SELECT lastRead FROM chatState WHERE chat = c.pubkey), -1)
                        AND (m.type != 29 OR m.deleted = 0)),
                COALESCE((SELECT muteLevel FROM chatState WHERE chat = c.pubkey), 0),
                (SELECT MAX(m.serverIndex) FROM message m
                    WHERE m.chat = c.pubkey AND m.fromMe = 0 AND m.deleted = 0 AND m.type IN $COUNTED_TYPES),
                p.type, p.body, p.deleted, p.fromMe, p.sender,
                c.isNew, p.msat,
                (p.type = 29 AND EXISTS (SELECT 1 FROM message t WHERE t.chat = p.chat AND t.uuid = p.replyUuid AND t.fromMe = 1)),
                c.transport
            FROM contact c
            LEFT JOIN message p ON p.id = (
                SELECT id FROM message
                WHERE chat = c.pubkey
                    AND (
                        (type IN (0, 2, 5, 6, 32)
                            AND (deleted = 1 OR type != 0 OR TRIM(COALESCE(body, ''), ' ' || char(9) || char(10) || char(13)) != ''))
                        OR type = 29
                    )
                ORDER BY timestamp DESC, id DESC LIMIT 1
            )
            LEFT JOIN message l ON l.id = (
                SELECT id FROM message
                WHERE chat = c.pubkey AND deleted = 0
                    AND (
                        (type IN (0, 5, 6, 32)
                            AND (type = 6 OR TRIM(COALESCE(body, ''), ' ' || char(9) || char(10) || char(13)) != ''))
                        OR $ANY_BOOST
                    )
                ORDER BY timestamp DESC, id DESC LIMIT 1
            )
            WHERE c.ready = 1
            ORDER BY COALESCE(l.timestamp, c.addedAt) IS NULL, COALESCE(l.timestamp, c.addedAt) DESC, c.alias
            """.trimIndent(),
            null,
        ).use { cursor ->
            while (cursor.moveToNext()) {
                raw.add(
                    ConversationRow(
                        chat = cursor.getString(0),
                        alias = cursor.getString(1),
                        photoUrl = cursor.getString(2),
                        isTribe = cursor.getInt(3) != 0,
                        lastContent = cursor.getString(4),
                        lastTimestamp = if (cursor.isNull(5)) null else cursor.getLong(5),
                        lastFromMe = if (cursor.isNull(6)) null else cursor.getInt(6) != 0,
                        unread = cursor.getLong(7),
                        muteLevel = cursor.getInt(8),
                        newestIncoming = if (cursor.isNull(9)) null else cursor.getLong(9),
                        previewType = if (cursor.isNull(10)) null else cursor.getInt(10),
                        previewBody = cursor.getString(11),
                        previewDeleted = !cursor.isNull(12) && cursor.getInt(12) != 0,
                        previewFromMe = if (cursor.isNull(13)) null else cursor.getInt(13) != 0,
                        previewSender = cursor.getString(14),
                        isNew = cursor.getInt(15) != 0,
                        previewMsat = if (cursor.isNull(16)) null else cursor.getLong(16),
                        previewBoostOnMine = !cursor.isNull(17) && cursor.getInt(17) != 0,
                        transport = cursor.getString(18) ?: MessageTransport.SPHINX.raw,
                    ),
                )
            }
        }
        // Omit disabled transports when `enabledTransports` is supplied (plan.md Contracts §2).
        val visibleRaw = if (allowedRaw == null) raw else raw.filter { it.transport in allowedRaw }
        // Fold any linked Signal / Nostr DMs into their unified row (`unifiedId`): hide secondary
        // standalone rows, combine unread counts, and pick the newest message preview / timestamp
        // across all linked transports (2-way or 3-way).
        val links = contactLinks()
        val rows = if (links.isEmpty()) {
            visibleRaw
        } else {
            val byChat = visibleRaw.associateBy { it.chat }
            val linksByUnified = links.associateBy { it.unifiedId }
            val hiddenSecondaryIds = links.flatMap { link ->
                link.chatIds.filter { it != link.unifiedId }
            }.toSet()
            visibleRaw.mapNotNull { row ->
                if (row.chat in hiddenSecondaryIds) return@mapNotNull null
                val link = linksByUnified[row.chat] ?: return@mapNotNull row
                val secondaries = link.chatIds
                    .filter { it != row.chat }
                    .mapNotNull { byChat[it] }
                val signalAllowed = allowedRaw == null || MessageTransport.SIGNAL.raw in allowedRaw
                val nostrAllowed = allowedRaw == null || MessageTransport.NOSTR.raw in allowedRaw
                var merged = row.copy(
                    linkedSignalChat = link.signalChatId.takeIf { signalAllowed },
                    linkedNostrChat = link.nostrChatId.takeIf { nostrAllowed },
                    defaultTransport = link.defaultTransport.raw,
                )
                for (sec in secondaries) {
                    val secNewer = (sec.lastTimestamp ?: Long.MIN_VALUE) > (merged.lastTimestamp ?: Long.MIN_VALUE)
                    merged = merged.copy(
                        alias = merged.alias?.takeIf { it.isNotEmpty() } ?: sec.alias,
                        photoUrl = merged.photoUrl?.takeIf { it.isNotEmpty() } ?: sec.photoUrl,
                        lastContent = if (secNewer) sec.lastContent else merged.lastContent,
                        lastTimestamp = if (secNewer) sec.lastTimestamp else merged.lastTimestamp,
                        lastFromMe = if (secNewer) sec.lastFromMe else merged.lastFromMe,
                        unread = merged.unread + sec.unread,
                        previewType = if (secNewer) sec.previewType else merged.previewType,
                        previewBody = if (secNewer) sec.previewBody else merged.previewBody,
                        previewDeleted = if (secNewer) sec.previewDeleted else merged.previewDeleted,
                        previewFromMe = if (secNewer) sec.previewFromMe else merged.previewFromMe,
                        previewSender = if (secNewer) sec.previewSender else merged.previewSender,
                        previewMsat = if (secNewer) sec.previewMsat else merged.previewMsat,
                        previewBoostOnMine = if (secNewer) sec.previewBoostOnMine else merged.previewBoostOnMine,
                    )
                }
                merged
            }.sortedWith(
                compareBy<ConversationRow> { it.lastTimestamp == null }
                    .thenByDescending { it.lastTimestamp ?: Long.MIN_VALUE }
                    .thenBy { it.alias ?: "" },
            )
        }
        // A chat on "mentions only" shows its unread mentions, which only
        // Kotlin can tell (`Mentions`): worked out only when one exists.
        if (rows.none { it.muteLevel == MuteLevel.MENTIONS_ONLY.raw }) return rows
        val alias = value(Setting.ALIAS)?.takeIf { it.isNotEmpty() } ?: "You"
        val lastReads = HashMap<String, Long>()
        val mentionCounts = mentionRows(alias).filter { row ->
            val index = row.serverIndex ?: return@filter false
            index > lastReads.getOrPut(row.chat) { lastRead(row.chat) ?: -1L }
        }.groupingBy { it.chat }.eachCount()
        return rows.map { if (it.muteLevel == MuteLevel.MENTIONS_ONLY.raw) it.copy(mentions = (mentionCounts[it.chat] ?: 0).toLong()) else it }
    }

    /// The Threads list — PeelCore's `Storage.threads()`: threads (replies
    /// carrying a `threadUuid`, content with words only) in chats the
    /// dashboard lists, whose original message is stored. A tribe thread
    /// needs 2+ replies, a direct one shows from its first. Only threads
    /// this account took part in (it wrote a reply, or the original).
    /// Newest activity first, then newest original; at most 200.
    fun threads(): List<ThreadListItem> {
        val conversations = conversations().associateBy { it.chat }
        if (conversations.isEmpty()) return emptyList()
        val all = readMessages("threadUuid IS NOT NULL", emptyArray(), "timestamp ASC, id ASC")
            .filter { it.chat in conversations && isThreadContentRow(it) }
        if (all.isEmpty()) return emptyList()
        val byThread = all.groupBy { it.chat to it.threadUuid!! }
        val items = mutableListOf<ThreadListItem>()
        for ((key, replies) in byThread) {
            val (chat, rootUuid) = key
            val conversation = conversations.getValue(chat)
            if (conversation.isTribe && replies.size < 2) continue
            val root = readMessages("chat = ? AND uuid = ?", arrayOf(chat, rootUuid), "id ASC").firstOrNull() ?: continue
            if (replies.none { it.fromMe } && !root.fromMe) continue
            val newestFirst = replies.sortedWith(compareByDescending<MessageRow> { it.timestamp ?: 0L }.thenByDescending { it.id })
            val lastRead = readChatState(helper.readableDatabase, chat)?.lastRead ?: -1L
            val participants = mutableListOf<MessageRow>()
            val seen = mutableSetOf<String>()
            for (row in newestFirst) {
                val who = if (row.fromMe) "me" else (aliasOf(row.sender) ?: row.sender ?: "")
                if (seen.add(who)) {
                    participants.add(row)
                    if (participants.size == 3) break
                }
            }
            items.add(
                ThreadListItem(
                    conversation = conversation,
                    root = root,
                    count = replies.size,
                    lastTimestamp = replies.maxOf { it.timestamp ?: 0L },
                    unread = replies.count { !it.fromMe && (it.serverIndex ?: Long.MIN_VALUE) > lastRead }.toLong(),
                    latest = newestFirst.first(),
                    participants = participants,
                ),
            )
        }
        return items
            .sortedWith(compareByDescending<ThreadListItem> { it.lastTimestamp }.thenByDescending { it.root.id })
            .take(200)
    }

    /// Threads with something new — the dashboard Threads row's badge
    /// (`AppModel.unreadThreads`).
    fun unreadThreadCount(): Int = threads().count { it.unread > 0 }

    private fun readContact(db: SQLiteDatabase, pubkey: String): ContactRow? {
        db.query(
            "contact", arrayOf("pubkey", "alias", "photoUrl", "isTribe", "ready", "pricePerMessageMsat", "escrowMsat", "isNew", "addedAt", "transport"),
            "pubkey = ?", arrayOf(pubkey), null, null, null,
        ).use { cursor ->
            if (!cursor.moveToFirst()) return null
            return ContactRow(
                pubkey = cursor.getString(0),
                alias = cursor.getString(1),
                photoUrl = cursor.getString(2),
                isTribe = cursor.getInt(3) != 0,
                ready = cursor.getInt(4) != 0,
                pricePerMessageMsat = cursor.getLong(5),
                escrowMsat = cursor.getLong(6),
                isNew = cursor.getInt(7) != 0,
                addedAt = if (cursor.isNull(8)) null else cursor.getLong(8),
                transport = cursor.getString(9) ?: MessageTransport.SPHINX.raw,
            )
        }
    }

    private val contactsVersionFlow = MutableStateFlow(0)

    /// Bumps whenever a `contact` row is written (name, tribe info, ready):
    /// what `push/PushNameSync` watches to refresh the push name directory.
    val contactsVersion: StateFlow<Int> = contactsVersionFlow

    // MARK: - Money (invoices and the server's payment history)

    /// Writes an invoice record, refusing to replace a record that is not
    /// failed with one that would pay again: a second send for a hash that is
    /// pending or paid is turned down (returns false), so the same invoice
    /// can never be paid twice from here — PeelCore's `Storage.apply`
    /// invoice guard. An incoming (receive) record is replaced freely only
    /// while still open.
    fun saveInvoice(record: InvoiceRecord): Boolean {
        val db = helper.writableDatabase
        db.beginTransaction()
        try {
            if (!writeInvoice(db, record)) return false
            db.setTransactionSuccessful()
        } finally {
            db.endTransaction()
        }
        walletRecordsVersionFlow.value += 1
        return true
    }

    /// The write of [saveInvoice] inside a transaction of the caller's: false when it is refused (a record being paid or paid).
    private fun writeInvoice(db: SQLiteDatabase, record: InvoiceRecord): Boolean {
        val existing = readInvoice(db, record.paymentHash, record.incoming)
        if (existing != null && existing.status != InvoiceRecord.Status.FAILED && existing.status != InvoiceRecord.Status.OPEN) return false
        val values = ContentValues().apply {
            put("paymentHash", record.paymentHash)
            put("incoming", if (record.incoming) 1 else 0)
            put("bolt11", record.bolt11)
            put("amountMsat", record.amountMsat)
            put("memo", record.memo)
            put("payee", record.payee)
            put("createdAt", record.createdAt)
            put("expiresAt", record.expiresAt)
            put("status", record.status.raw)
            put("paidAt", record.paidAt)
            put("paidMsat", record.paidMsat)
            put("tag", record.tag)
            put("chat", record.chat)
            put("error", record.error)
            put("preimage", record.preimage)
            put("connection", record.connection)
            put("app", record.app)
        }
        db.insertWithOnConflict("invoice", null, values, SQLiteDatabase.CONFLICT_REPLACE)
        return true
    }

    fun invoice(paymentHash: String, incoming: Boolean): InvoiceRecord? =
        readInvoice(helper.readableDatabase, paymentHash, incoming)

    /// What the books say of an invoice we are asked to pay (iOS `InvoicePaidState`).
    enum class PaidState { OWN, PENDING, PAID }

    /// iOS `paidState`: [PaidState.OWN] for an invoice this account made; [PaidState.PENDING] for one we are paying (pending, open, underpaid or
    /// unsettled: never paid again until the server says how it went); [PaidState.PAID] for one we paid, or one that failed here but the server's
    /// history shows paid from another device; null for anything else (never tried, or failed).
    fun paidState(paymentHash: String): PaidState? {
        if (invoice(paymentHash, incoming = true) != null) return PaidState.OWN
        val sent = { sentInHistory(paymentHash) }
        return when (invoice(paymentHash, incoming = false)?.status) {
            null -> if (sent()) PaidState.PAID else null
            InvoiceRecord.Status.PENDING, InvoiceRecord.Status.OPEN, InvoiceRecord.Status.UNDERPAID, InvoiceRecord.Status.UNSETTLED -> PaidState.PENDING
            InvoiceRecord.Status.PAID -> PaidState.PAID
            InvoiceRecord.Status.FAILED -> if (sent()) PaidState.PAID else null
        }
    }

    /// A successful outgoing row of the server's history for this hash, from any device.
    private fun sentInHistory(paymentHash: String): Boolean =
        helper.readableDatabase.rawQuery(
            "SELECT 1 FROM payment WHERE rhash = ? AND incoming = 0 AND IFNULL(error, '') = '' LIMIT 1", arrayOf(paymentHash),
        ).use { it.moveToFirst() }

    /// Whether a payment request of ours (type 2) carries this invoice (iOS `isOurRequest`): one made on another device comes back from history, its
    /// invoice record does not. Only one signed by this account's key ([pubkey]): the core takes a message for ours by its date or a replayed tag,
    /// which a contact can arrange, with any key they like. `invoiceProblem` asks this only of an invoice our own server made.
    fun isOurRequest(paymentHash: String, pubkey: String): Boolean =
        helper.readableDatabase.rawQuery(
            "SELECT sender FROM message WHERE fromMe = 1 AND type = ? AND paymentHash = ? AND sender IS NOT NULL",
            arrayOf(INVOICE_MESSAGE_TYPE.toString(), paymentHash),
        ).use { c ->
            var ours = false
            while (!ours && c.moveToNext()) {
                ours = runCatching { org.json.JSONObject(c.getString(0)).optString("pubkey") }.getOrNull() == pubkey
            }
            ours
        }

    /// Newest first.
    fun invoices(): List<InvoiceRecord> {
        helper.readableDatabase.rawQuery("SELECT * FROM invoice ORDER BY createdAt DESC", null).use { c ->
            val out = mutableListOf<InvoiceRecord>()
            while (c.moveToNext()) out.add(invoiceFrom(c))
            return out
        }
    }

    private fun readInvoice(db: SQLiteDatabase, hash: String, incoming: Boolean): InvoiceRecord? =
        db.rawQuery("SELECT * FROM invoice WHERE paymentHash = ? AND incoming = ?", arrayOf(hash, if (incoming) "1" else "0")).use { c ->
            if (c.moveToFirst()) invoiceFrom(c) else null
        }

    private fun invoiceFrom(c: android.database.Cursor): InvoiceRecord = InvoiceRecord(
        paymentHash = c.getString(c.getColumnIndexOrThrow("paymentHash")),
        incoming = c.getInt(c.getColumnIndexOrThrow("incoming")) != 0,
        bolt11 = c.getString(c.getColumnIndexOrThrow("bolt11")),
        amountMsat = c.getLong(c.getColumnIndexOrThrow("amountMsat")),
        memo = c.getString(c.getColumnIndexOrThrow("memo")),
        payee = c.getString(c.getColumnIndexOrThrow("payee")),
        createdAt = c.getLong(c.getColumnIndexOrThrow("createdAt")),
        expiresAt = c.getColumnIndexOrThrow("expiresAt").let { if (c.isNull(it)) null else c.getLong(it) },
        status = InvoiceRecord.Status.of(c.getString(c.getColumnIndexOrThrow("status"))),
        paidAt = c.getColumnIndexOrThrow("paidAt").let { if (c.isNull(it)) null else c.getLong(it) },
        paidMsat = c.getColumnIndexOrThrow("paidMsat").let { if (c.isNull(it)) null else c.getLong(it) },
        tag = c.getColumnIndexOrThrow("tag").let { if (c.isNull(it)) null else c.getString(it) },
        chat = c.getColumnIndexOrThrow("chat").let { if (c.isNull(it)) null else c.getString(it) },
        error = c.getColumnIndexOrThrow("error").let { if (c.isNull(it)) null else c.getString(it) },
        preimage = c.getColumnIndexOrThrow("preimage").let { if (c.isNull(it)) null else c.getString(it) },
        connection = c.getColumnIndexOrThrow("connection").let { if (c.isNull(it)) null else c.getString(it) },
        app = c.getColumnIndexOrThrow("app").let { if (c.isNull(it)) null else c.getString(it) },
    )

    /// An invoice of ours that the server says was paid (a history row, a
    /// type-3 message): settled, never moved backwards. For one we made, an
    /// amount under what it asked is UNDERPAID, as PeelCore settles it.
    fun settleInvoice(paymentHash: String, incoming: Boolean, paidMsat: Long?, atMs: Long) {
        val record = invoice(paymentHash, incoming) ?: return
        if (record.status == InvoiceRecord.Status.PAID || record.status == InvoiceRecord.Status.UNDERPAID) return
        val under = incoming && paidMsat != null && paidMsat < record.amountMsat
        helper.writableDatabase.execSQL(
            "UPDATE invoice SET status = ?, paidAt = ?, paidMsat = ?, error = NULL WHERE paymentHash = ? AND incoming = ?",
            arrayOf<Any?>(
                (if (under) InvoiceRecord.Status.UNDERPAID else InvoiceRecord.Status.PAID).raw,
                atMs, paidMsat, paymentHash, if (incoming) 1 else 0,
            ),
        )
        walletRecordsVersionFlow.value += 1
    }

    /// A send of ours the server's history shows failed: free to be paid again.
    fun failPendingInvoice(paymentHash: String, error: String?) {
        helper.writableDatabase.execSQL(
            "UPDATE invoice SET status = 'FAILED', error = ? WHERE paymentHash = ? AND incoming = 0 AND status IN ('PENDING', 'UNSETTLED')",
            arrayOf<Any?>(error ?: "failed", paymentHash),
        )
        walletRecordsVersionFlow.value += 1
    }

    /// A page of the server's history, stored (a row seen again is replaced:
    /// its error may have been filled in since).
    fun insertPayments(rows: List<PaymentRecord>) {
        if (rows.isEmpty()) return
        val db = helper.writableDatabase
        db.beginTransaction()
        try {
            writePayments(db, rows)
            db.setTransactionSuccessful()
        } finally {
            db.endTransaction()
        }
        walletRecordsVersionFlow.value += 1
    }

    /// [insertPayments] inside a transaction of the caller's, settling or failing the keysends the rows name ([reconcileKeysends]).
    private fun writePayments(db: SQLiteDatabase, rows: List<PaymentRecord>) {
        for (row in rows) {
            val values = ContentValues().apply {
                put("rhash", row.rhash)
                put("ts", row.ts)
                put("amountMsat", row.amountMsat)
                put("incoming", if (row.incoming) 1 else 0)
                put("msgIndex", row.msgIndex)
                put("remote", if (row.remote) 1 else 0)
                put("error", row.error)
            }
            db.insertWithOnConflict("payment", null, values, SQLiteDatabase.CONFLICT_REPLACE)
        }
        reconcileKeysends(db, rows)
    }

    /// What a page of the server's history settles of our own sends (iOS `Storage.reconcile`, its outgoing half): a money send of ours (a payment,
    /// boost or purchase) still pending or unsettled whose outgoing row has no error went through; one still pending or unsettled whose only rows
    /// failed, failed (the server put the sats back); one that failed but has a good row settled after all. A keysend sent for an app follows by the same
    /// rule; settled from the history it carries no preimage (the server's rows have none).
    private fun reconcileKeysends(db: SQLiteDatabase, page: List<PaymentRecord>) {
        val sends = MONEY_SEND_TYPES.joinToString(",")
        for (row in page) {
            if (row.incoming) continue
            if (row.failed) {
                db.execSQL(
                    "UPDATE message SET status = 'FAILED' WHERE paymentHash = ?1 AND fromMe = 1 AND type IN ($sends) AND status IN ('PENDING', 'UNSETTLED') " +
                        "AND NOT EXISTS (SELECT 1 FROM payment WHERE rhash = ?1 AND incoming = 0 AND IFNULL(error, '') = '')",
                    arrayOf<Any?>(row.rhash),
                )
                db.execSQL(
                    "UPDATE keysend SET status = 'FAILED', error = COALESCE(error, ?2) WHERE paymentHash = ?1 AND status IN ('PENDING', 'UNSETTLED') " +
                        "AND NOT EXISTS (SELECT 1 FROM payment WHERE rhash = ?1 AND incoming = 0 AND IFNULL(error, '') = '')",
                    arrayOf<Any?>(row.rhash, row.error),
                )
            } else {
                db.execSQL(
                    "UPDATE message SET status = 'DELIVERED' WHERE paymentHash = ? AND fromMe = 1 AND type IN ($sends) " +
                        "AND status IN ('PENDING', 'UNSETTLED', 'FAILED')",
                    arrayOf<Any?>(row.rhash),
                )
                db.execSQL(
                    "UPDATE keysend SET status = 'COMPLETE', paidAt = COALESCE(paidAt, ?), error = NULL " +
                        "WHERE paymentHash = ? AND status IN ('PENDING', 'UNSETTLED', 'FAILED')",
                    arrayOf<Any?>(row.ts, row.rhash),
                )
            }
        }
    }

    /// Stored history, newest first, at most `limit` rows.
    fun payments(limit: Int): List<PaymentRecord> =
        helper.readableDatabase.rawQuery("SELECT * FROM payment ORDER BY ts DESC LIMIT ?", arrayOf(limit.toString())).use { c ->
            val out = mutableListOf<PaymentRecord>()
            while (c.moveToNext()) {
                out.add(
                    PaymentRecord(
                        rhash = c.getString(c.getColumnIndexOrThrow("rhash")),
                        ts = c.getLong(c.getColumnIndexOrThrow("ts")),
                        amountMsat = c.getLong(c.getColumnIndexOrThrow("amountMsat")),
                        incoming = c.getInt(c.getColumnIndexOrThrow("incoming")) != 0,
                        msgIndex = c.getColumnIndexOrThrow("msgIndex").let { if (c.isNull(it)) null else c.getLong(it) },
                        remote = c.getInt(c.getColumnIndexOrThrow("remote")) != 0,
                        error = c.getColumnIndexOrThrow("error").let { if (c.isNull(it)) null else c.getString(it) },
                    ),
                )
            }
            out
        }

    fun oldestPaymentTimestamp(): Long? = scalarLong("SELECT MIN(ts) FROM payment")

    fun newestPaymentTimestamp(): Long? = scalarLong("SELECT MAX(ts) FROM payment")

    private fun scalarLong(sql: String, args: Array<String>? = null): Long? =
        helper.readableDatabase.rawQuery(sql, args).use { c -> if (c.moveToFirst() && !c.isNull(0)) c.getLong(0) else null }

    /// The message with this payment hash, if stored: how a history row finds
    /// its chat, note and counterpart.
    fun messageByPaymentHash(hash: String): MessageRow? =
        readMessages("paymentHash = ?", arrayOf(hash), "id ASC").firstOrNull()

    fun close() = helper.close()

    /// Wipes this account's whole database. "Forget this account" (dev)
    /// needs this, not just `SecretStore.deleteMnemonic`: without it, the
    /// next account made on this device would start from the previous
    /// one's `coreState` (a different seed entirely), rather than empty.
    /// A chat taken off this device: its contact row, its messages and its read/mute state.
    /// What leaving or deleting a tribe does locally; nothing is sent from here.
    fun removeChat(pubkey: String) {
        val db = helper.writableDatabase
        db.beginTransaction()
        try {
            db.delete("message", "chat = ?", arrayOf(pubkey))
            db.delete("chatState", "chat = ?", arrayOf(pubkey))
            db.delete("contact", "pubkey = ?", arrayOf(pubkey))
            db.setTransactionSuccessful()
        } finally {
            db.endTransaction()
        }
        contactsVersionFlow.value += 1
    }

    /// Removes a contact and their chat in one transaction (PeelCore's `Storage.deleteContact`): the
    /// core's `c/<pubkey>` state row, every message in the chat, its read marker and mute level, and
    /// the contact row. Kept: the money tables (invoices, payment history: history, and what is
    /// still settling keeps its record), the chat's time zone switch (the account's preference,
    /// back if they are added again), tribes and the other chats. Returns the removed attachment
    /// messages so their files can go too.
    fun deleteContact(pubkey: String): List<MessageRow> {
        val db = helper.writableDatabase
        val attachments: List<MessageRow>
        db.beginTransaction()
        try {
            attachments = readMessages("chat = ? AND type = $attachmentMessageType", arrayOf(pubkey), "id ASC")
            db.delete("coreState", "key = ?", arrayOf("c/$pubkey"))
            db.delete("message", "chat = ?", arrayOf(pubkey))
            db.delete("chatState", "chat = ?", arrayOf(pubkey))
            db.delete("contact", "pubkey = ?", arrayOf(pubkey))
            db.setTransactionSuccessful()
        } finally {
            db.endTransaction()
        }
        contactsVersionFlow.value += 1
        return attachments
    }

    /// Whether sats with this chat are still on their way (PeelCore's `hasPendingPayment`): a
    /// payment, boost or purchase of ours, or an invoice of theirs we are paying, that the server
    /// has neither confirmed nor refused.
    fun hasPendingPayment(chat: String): Boolean {
        val types = MONEY_SEND_TYPES.joinToString(",")
        helper.readableDatabase.rawQuery(
            """
            SELECT EXISTS (SELECT 1 FROM message WHERE chat = ?1 AND fromMe = 1 AND status = 'PENDING' AND type IN ($types))
                OR EXISTS (SELECT 1 FROM invoice WHERE chat = ?1 AND incoming = 0 AND status = 'PENDING')
            """.trimIndent(),
            arrayOf(chat),
        ).use { return it.moveToFirst() && it.getInt(0) == 1 }
    }

    /// The server indexes of a chat's messages of these [types] (PeelCore's `serverIndexes`).
    fun serverIndexes(chat: String, types: List<Int>): List<Long> {
        helper.readableDatabase.rawQuery(
            "SELECT serverIndex FROM message WHERE chat = ? AND transport = 'sphinx' AND serverIndex IS NOT NULL AND type IN (${types.joinToString(",")}) ORDER BY serverIndex",
            arrayOf(chat),
        ).use { c ->
            val out = mutableListOf<Long>()
            while (c.moveToNext()) c.getLong(0).takeIf { it >= 0 }?.let(out::add)
            return out
        }
    }

    // MARK: - The app wallet (iOS `Storage+Wallet.swift`; docs/phases/32-wallet-storage.md)

    /// The connection a page was given (iOS `walletConnection`), by its scope key (`org:<peer>`, `origin:<origin>`). Null when there is none, or it was revoked.
    fun walletConnection(key: String): WalletConnection? =
        helper.readableDatabase.query("wallet_connection", null, "key = ?", arrayOf(key), null, null, null)
            .use { c -> if (c.moveToFirst()) readWalletConnection(c) else null }

    private val walletConnectionsVersionFlow = MutableStateFlow(0)

    /// Moves when a connection is saved or revoked, so a screen listing them follows.
    val walletConnectionsVersion: StateFlow<Int> = walletConnectionsVersionFlow

    private val walletRecordsVersionFlow = MutableStateFlow(0)

    /// Every connection, oldest first (iOS `walletConnections`).
    fun walletConnections(): List<WalletConnection> =
        helper.readableDatabase.query("wallet_connection", null, null, null, null, null, "createdAt ASC, key ASC")
            .use { c -> buildList { while (c.moveToNext()) add(readWalletConnection(c)) } }

    /// Every connection, oldest first, emitted again whenever one changes: Connected apps (iOS `walletConnectionUpdates`).
    fun walletConnectionUpdates(): Flow<List<WalletConnection>> =
        walletConnectionsVersion.map { walletConnections() }.distinctUntilChanged()

    fun saveWalletConnection(connection: WalletConnection) {
        val values = ContentValues().apply {
            put("key", connection.key)
            put("app", connection.app)
            put("title", connection.title)
            put("place", connection.place)
            put("methods", JSONArray(connection.methods.map { it.wire }).toString())
            put("notificationTypes", JSONArray(connection.notificationTypes.map { it.wire }).toString())
            put("maxAmountMsat", connection.maxAmountMsat)
            put("renewal", connection.renewal.wire)
            put("expiresAt", connection.expiresAt)
            put("overBudget", connection.overBudget.wire)
            put("signIn", connection.signIn?.wire)
            put("createdAt", connection.createdAt)
        }
        helper.writableDatabase.insertWithOnConflict("wallet_connection", null, values, SQLiteDatabase.CONFLICT_REPLACE)
        walletConnectionsVersionFlow.value += 1
    }

    /// Revoked: the app must `connect` again, and ask again to sign the person in. Its payments stay in history (iOS `deleteWalletConnection`).
    fun deleteWalletConnection(key: String) {
        helper.writableDatabase.delete("wallet_connection", "key = ?", arrayOf(key))
        walletConnectionsVersionFlow.value += 1
    }

    // MARK: - Site location (docs/phases/42-page-host-logs.md)

    private val siteLocationsVersionFlow = MutableStateFlow(0)

    /// Moves when a site's location answer is saved or removed, so You › Site location follows.
    val siteLocationsVersion: StateFlow<Int> = siteLocationsVersionFlow

    private fun readSiteLocation(c: android.database.Cursor) = SiteLocationGrant(
        origin = c.getString(c.getColumnIndexOrThrow("origin")),
        allowed = c.getInt(c.getColumnIndexOrThrow("allowed")) != 0,
        precise = c.getInt(c.getColumnIndexOrThrow("precise")) != 0,
        decidedAt = c.getLong(c.getColumnIndexOrThrow("decidedAt")),
    )

    override fun siteLocation(origin: String): SiteLocationGrant? =
        helper.readableDatabase.query("site_location", null, "origin = ?", arrayOf(origin), null, null, null)
            .use { c -> if (c.moveToFirst()) readSiteLocation(c) else null }

    /// Every site's answer, by origin.
    fun siteLocations(): List<SiteLocationGrant> =
        helper.readableDatabase.query("site_location", null, null, null, null, null, "origin ASC")
            .use { c -> buildList { while (c.moveToNext()) add(readSiteLocation(c)) } }

    override fun putSiteLocation(grant: SiteLocationGrant) {
        val values = ContentValues().apply {
            put("origin", grant.origin)
            put("allowed", if (grant.allowed) 1 else 0)
            put("precise", if (grant.precise) 1 else 0)
            put("decidedAt", grant.decidedAt)
        }
        helper.writableDatabase.insertWithOnConflict("site_location", null, values, SQLiteDatabase.CONFLICT_REPLACE)
        siteLocationsVersionFlow.value += 1
    }

    fun removeSiteLocation(origin: String) {
        helper.writableDatabase.delete("site_location", "origin = ?", arrayOf(origin))
        siteLocationsVersionFlow.value += 1
    }

    fun clearSiteLocations() {
        helper.writableDatabase.delete("site_location", null, null)
        siteLocationsVersionFlow.value += 1
    }

    /// Whether any allowed site is precise: the system's one app-wide permission follows it.
    fun anySitePrecise(): Boolean = siteLocations().any { it.allowed && it.precise }

    // MARK: - Public apps opened here (docs/phases/41-worker-onboarding.md)

    private val publicAppsVersionFlow = MutableStateFlow(0)

    /// Moves when a public app is remembered or forgotten, so the Apps list follows.
    val publicAppsVersion: StateFlow<Int> = publicAppsVersionFlow

    /// Remembers a stranger's public app as opened [at] (unix seconds), so Apps can open it again: one row per app on a seller
    /// (its `?app=`, none for the seller's own), with the address it was last opened at. Android only: iOS keeps none.
    fun rememberPublicApp(link: PublicAppLink, at: Long = System.currentTimeMillis() / 1000) {
        val values = ContentValues().apply {
            put("seller", link.seller)
            put("app", link.app ?: "")
            put("url", link.url)
            put("origin", link.origin)
            put("openedAt", at)
        }
        helper.writableDatabase.insertWithOnConflict("public_app", null, values, SQLiteDatabase.CONFLICT_REPLACE)
        publicAppsVersionFlow.value += 1
    }

    /// The public apps opened here, last opened first, each with the title its origin's connection holds, if it has one (the app's
    /// own claim, cleaned when it was saved). An address today's rules refuse is left out.
    fun openedApps(): List<OpenedApp> =
        helper.readableDatabase.rawQuery(
            "SELECT p.url, p.openedAt, w.title FROM public_app p LEFT JOIN wallet_connection w ON w.key = 'origin:' || p.origin " +
                "ORDER BY p.openedAt DESC, p.url ASC",
            null,
        ).use { c ->
            buildList {
                while (c.moveToNext()) {
                    val link = PublicAppLink.of(c.getString(0)) ?: continue
                    add(OpenedApp(link, c.getLong(1), if (c.isNull(2)) null else c.getString(2)))
                }
            }
        }

    /// Takes one app off the Apps list. Its connection, if any, stays (You › Connected apps).
    fun forgetPublicApp(link: PublicAppLink) {
        helper.writableDatabase.delete("public_app", "seller = ? AND app = ?", arrayOf(link.seller, link.app ?: ""))
        publicAppsVersionFlow.value += 1
    }

    /// Disconnect: every app at a stranger's origin (an `origin:<origin>` connection key) leaves the Apps list with its connection.
    /// Nothing for any other key.
    fun forgetPublicAppsOf(connectionKey: String) {
        if (!connectionKey.startsWith(ORIGIN_KEY_PREFIX)) return
        helper.writableDatabase.delete("public_app", "origin = ?", arrayOf(connectionKey.removePrefix(ORIGIN_KEY_PREFIX)))
        publicAppsVersionFlow.value += 1
    }

    // MARK: - Proposals (docs/phases/61-box-proposal-cards.md)

    /// Keeps [proposal] as it stands, in place of what was kept of it (iOS `keepProposal`): the record as Peel's own JSON, where it is,
    /// when it was read, how it ended, the post whose card it is and that post's conversation.
    override fun keepProposal(proposal: com.sphinx.peel.engine.KeptProposal) {
        val values = ContentValues().apply {
            put("source", proposal.source)
            put("id", proposal.record.id)
            put("record", proposal.record.toJson().toString())
            put("readAt", proposal.readAtMs)
            put("ending", proposal.ending?.kind?.word)
            put("endedAt", proposal.ending?.atMs)
            put("tribe", proposal.post?.tribe)
            put("post", proposal.post?.uuid)
            put("poster", proposal.post?.poster)
            put("thread", proposal.post?.thread)
            put("conversation", proposal.conversation)
        }
        helper.writableDatabase.insertWithOnConflict("proposal", null, values, SQLiteDatabase.CONFLICT_REPLACE)
    }

    /// Every proposal kept; a record this build cannot read is left out.
    override fun proposals(): List<com.sphinx.peel.engine.KeptProposal> =
        helper.readableDatabase.rawQuery(
            "SELECT source, record, readAt, ending, endedAt, tribe, post, poster, thread, conversation FROM proposal", null,
        ).use { c ->
            fun text(i: Int) = if (c.isNull(i)) null else c.getString(i)
            buildList {
                while (c.moveToNext()) {
                    val record = com.sphinx.peel.engine.ProposalRecord.kept(c.getString(1)) ?: continue
                    val kind = com.sphinx.peel.engine.KeptProposal.Ending.Kind.of(text(3))
                    val ending = if (kind != null && !c.isNull(4)) com.sphinx.peel.engine.KeptProposal.Ending(kind, c.getLong(4)) else null
                    val tribe = text(5)
                    val uuid = text(6)
                    val post = if (tribe != null && uuid != null) com.sphinx.peel.engine.TribePost(tribe, uuid, text(7), text(8)) else null
                    add(com.sphinx.peel.engine.KeptProposal(c.getString(0), record, c.getLong(2), ending, post, text(9)))
                }
            }
        }

    /// The spending limit per period, lowered or raised; null (or nothing above 0) asks for every payment (iOS `setSpendingLimit`). False when there is no such connection.
    fun setSpendingLimit(key: String, msat: Long?): Boolean = updateWalletConnection(key) { it.copy(maxAmountMsat = msat?.takeIf { m -> m > 0 }) }

    /// What happens over the limit: a sheet for each payment, or a refusal (iOS `setOverLimit`).
    fun setOverLimit(key: String, choice: OverBudget): Boolean = updateWalletConnection(key) { it.copy(overBudget = choice) }

    private fun updateWalletConnection(key: String, change: (WalletConnection) -> WalletConnection): Boolean {
        val connection = walletConnection(key) ?: return false
        saveWalletConnection(change(connection))
        return true
    }

    /// What a connection has spent this period, and when it renews (iOS `WalletHost.usage`); null for no such connection.
    fun walletUsage(key: String, now: Long = System.currentTimeMillis() / 1000): WalletUsage? {
        val connection = walletConnection(key) ?: return null
        val (start, renewsAt) = WalletBudget.period(connection.createdAt, connection.renewal, now)
        return WalletUsage(WalletBudget.used(walletRecords(key).mapNotNull { it.entry }, start), renewsAt)
    }

    private fun readWalletConnection(c: android.database.Cursor): WalletConnection {
        fun text(name: String) = c.getString(c.getColumnIndexOrThrow(name))
        fun longOrNull(name: String) = c.getColumnIndexOrThrow(name).let { if (c.isNull(it)) null else c.getLong(it) }
        // Names this build does not know (an older or a newer one wrote them) are left out, never a failure.
        fun <T> names(name: String, of: (String?) -> T?): List<T> = runCatching {
            val array = JSONArray(text(name))
            (0 until array.length()).mapNotNull { of(array.optString(it)) }
        }.getOrDefault(emptyList())
        val signIn = c.getColumnIndexOrThrow("signIn").let { if (c.isNull(it)) null else SignInKey.fromWire(c.getString(it)) }
        return WalletConnection(
            key = text("key"), app = text("app"), title = text("title"), place = text("place"),
            methods = names("methods", WalletMethod::of),
            notificationTypes = names("notificationTypes", WalletNotificationType::of),
            maxAmountMsat = longOrNull("maxAmountMsat"),
            renewal = WalletRenewal.of(text("renewal")) ?: WalletRenewal.NEVER,
            expiresAt = longOrNull("expiresAt"),
            overBudget = OverBudget.of(text("overBudget")) ?: OverBudget.ASK,
            createdAt = c.getLong(c.getColumnIndexOrThrow("createdAt")),
            signIn = signIn,
        )
    }

    // MARK: Transactions

    /// A connection's transactions, newest first; with null, every app's (iOS `walletRecords`).
    fun walletRecords(connection: String?): List<WalletRecord> = walletRecords(helper.readableDatabase, connection)

    /// Every app's transactions, emitted again whenever one changes: what the wallet host's notifications come from, whichever way a payment moved (the
    /// server's live word, its records, its history) (iOS `walletRecordUpdates`).
    fun walletRecordUpdates(): Flow<List<WalletRecord>> = walletRecordsVersionFlow.map { walletRecords(null) }.distinctUntilChanged()

    /// The keysends and invoices tagged with a connection (all of them for null), as the wallet host reads them. A fee is known once a settled payment's
    /// history row says what left: what it paid beyond its amount, and for a keysend sent the asynchronous way its 1-sat ping.
    internal fun walletRecords(db: SQLiteDatabase, connection: String?, nowMs: Long = System.currentTimeMillis()): List<WalletRecord> {
        val filter = if (connection == null) "connection IS NOT NULL" else "connection = ?"
        val args = connection?.let { arrayOf(it) } ?: emptyArray()
        val paid = "(SELECT MAX(p.amountMsat) FROM payment p WHERE p.rhash = paymentHash AND p.incoming = 0 AND IFNULL(p.error, '') = '')"
        val records = mutableListOf<WalletRecord>()
        db.rawQuery("SELECT *, $paid AS paidOut FROM keysend WHERE $filter", args).use { c ->
            fun text(name: String) = c.getString(c.getColumnIndexOrThrow(name))
            fun textOrNull(name: String) = c.getColumnIndexOrThrow(name).let { if (c.isNull(it)) null else c.getString(it) }
            fun longOrNull(name: String) = c.getColumnIndexOrThrow(name).let { if (c.isNull(it)) null else c.getLong(it) }
            while (c.moveToNext()) {
                val state = walletState(InvoiceRecord.Status.of(text("status")))
                val amount = c.getLong(c.getColumnIndexOrThrow("amountMsat"))
                var fees: Long? = null
                if (state == WalletRecord.State.SETTLED) {
                    val routed = longOrNull("paidOut")?.let { maxOf(it - amount, 0) } ?: 0
                    fees = routed + (if (c.getInt(c.getColumnIndexOrThrow("async")) != 0) PING_PRICE_MSAT else 0)
                }
                val hash = text("paymentHash")
                records += WalletRecord(
                    transactionId = hash, direction = WalletRecord.Direction.OUTGOING, paymentType = WalletRecord.PaymentType.KEYSEND, state = state,
                    paymentHash = hash, amountMsat = amount, feesMsat = fees,
                    preimage = if (state == WalletRecord.State.SETTLED) textOrNull("preimage") else null,
                    createdAt = c.getLong(c.getColumnIndexOrThrow("createdAt")) / 1000, settledAt = longOrNull("paidAt")?.let { it / 1000 },
                    failureReason = if (state == WalletRecord.State.FAILED) textOrNull("error")?.takeIf { it.isNotEmpty() } else null,
                    pubkey = textOrNull("pubkey"), connection = text("connection"), app = textOrNull("app") ?: "",
                )
            }
        }
        db.rawQuery("SELECT *, $paid AS paidOut FROM invoice WHERE $filter", args).use { c ->
            fun text(name: String) = c.getString(c.getColumnIndexOrThrow(name))
            fun textOrNull(name: String) = c.getColumnIndexOrThrow(name).let { if (c.isNull(it)) null else c.getString(it) }
            fun longOrNull(name: String) = c.getColumnIndexOrThrow(name).let { if (c.isNull(it)) null else c.getLong(it) }
            while (c.moveToNext()) {
                val status = InvoiceRecord.Status.of(text("status"))
                val incoming = c.getInt(c.getColumnIndexOrThrow("incoming")) != 0
                val amount = c.getLong(c.getColumnIndexOrThrow("amountMsat"))
                val expiresAt = longOrNull("expiresAt")
                var state = walletState(status)
                if (incoming && status == InvoiceRecord.Status.OPEN && expiresAt != null && expiresAt <= nowMs) state = WalletRecord.State.EXPIRED
                if (incoming && status == InvoiceRecord.Status.UNDERPAID) state = WalletRecord.State.FAILED
                var fees: Long? = null
                if (!incoming && state == WalletRecord.State.SETTLED) fees = longOrNull("paidOut")?.let { maxOf(it - amount, 0) }
                val hash = text("paymentHash")
                records += WalletRecord(
                    transactionId = hash, direction = if (incoming) WalletRecord.Direction.INCOMING else WalletRecord.Direction.OUTGOING,
                    paymentType = WalletRecord.PaymentType.BOLT11, state = state, paymentHash = hash,
                    amountMsat = if (incoming && state == WalletRecord.State.SETTLED) (longOrNull("paidMsat") ?: amount) else amount,
                    feesMsat = fees, preimage = if (!incoming && state == WalletRecord.State.SETTLED) textOrNull("preimage") else null,
                    createdAt = c.getLong(c.getColumnIndexOrThrow("createdAt")) / 1000, settledAt = longOrNull("paidAt")?.let { it / 1000 },
                    expiresAt = expiresAt?.let { it / 1000 },
                    failureReason = if (!incoming && state == WalletRecord.State.FAILED) textOrNull("error")?.takeIf { it.isNotEmpty() } else null,
                    invoice = textOrNull("bolt11"), description = textOrNull("memo")?.takeIf { it.isNotEmpty() },
                    connection = text("connection"), app = textOrNull("app") ?: "",
                )
            }
        }
        return records.sortedWith(compareByDescending<WalletRecord> { it.createdAt }.thenByDescending { it.transactionId })
    }

    /// (iOS `walletState`: an unsettled send is still pending to an app.)
    private fun walletState(status: InvoiceRecord.Status): WalletRecord.State = when (status) {
        InvoiceRecord.Status.OPEN, InvoiceRecord.Status.PENDING, InvoiceRecord.Status.UNSETTLED -> WalletRecord.State.PENDING
        InvoiceRecord.Status.PAID -> WalletRecord.State.SETTLED
        InvoiceRecord.Status.FAILED, InvoiceRecord.Status.UNDERPAID -> WalletRecord.State.FAILED
    }

    /// How long a send the server holds for an offline payee still holds sats back (iOS `Message.waitingLimit`): a week.
    private val waitingLimitMs = 7L * 24 * 60 * 60 * 1000

    /// What is promised to people and still in the balance, in msat (iOS `waitingMsat`): our payments, boosts and purchases to people, and an app's keysends sent
    /// the asynchronous way, that are still pending. The server holds them until the person's app comes online and takes their sats from the balance only then.
    /// Unsettled ones are left out (the server handed them on), and so are ones sent more than a week ago: they stay pending (never sent again) but no longer
    /// hold sats back, so a row the server never settles cannot shrink what can be spent for ever.
    fun waitingMsat(nowMs: Long = System.currentTimeMillis()): Long {
        val since = (nowMs - waitingLimitMs).toString()
        val db = helper.readableDatabase
        val messages = db.rawQuery(
            "SELECT IFNULL(SUM(msat), 0) FROM message WHERE fromMe = 1 AND status = 'PENDING' AND tag IS NOT NULL AND deleted = 0 AND timestamp >= ? " +
                "AND type IN (${MONEY_SEND_TYPES.joinToString(",")}) AND chat NOT IN (SELECT pubkey FROM contact WHERE isTribe = 1)",
            arrayOf(since),
        ).use { if (it.moveToFirst()) it.getLong(0) else 0L }
        // An app's keysend sent the asynchronous way waits the same way.
        val keysends = db.rawQuery(
            "SELECT IFNULL(SUM(amountMsat), 0) FROM keysend WHERE status = 'PENDING' AND async = 1 AND createdAt >= ?", arrayOf(since),
        ).use { if (it.moveToFirst()) it.getLong(0) else 0L }
        return maxOf(messages, 0) + maxOf(keysends, 0)
    }

    /// The balance the server last reported less what waits ([waitingMsat]); null until it has reported one (iOS `spendableMsat`).
    fun spendableMsat(nowMs: Long = System.currentTimeMillis()): Long? {
        val balance = value(Setting.BALANCE_MSAT)?.toLongOrNull() ?: return null
        val waiting = waitingMsat(nowMs)
        return if (balance > waiting) balance - waiting else 0
    }

    /// The name a ready contact goes by; null for anyone else (iOS `contactAlias`).
    fun contactAlias(pubkey: String): String? =
        helper.readableDatabase.rawQuery("SELECT alias FROM contact WHERE pubkey = ? AND ready = 1", arrayOf(pubkey)).use {
            if (it.moveToFirst() && !it.isNull(0)) it.getString(0) else null
        }

    /// An invoice we pay, by its send's tag (iOS `invoice(tag:)`).
    fun invoiceByTag(tag: String): InvoiceRecord? =
        helper.readableDatabase.rawQuery("SELECT * FROM invoice WHERE tag = ? AND incoming = 0", arrayOf(tag)).use { if (it.moveToFirst()) invoiceFrom(it) else null }

    /// One keysend by its send's tag.
    fun keysend(tag: String): KeysendRecord? = readKeysend("tag = ?", tag)

    /// One keysend by its payment hash.
    fun keysendByHash(paymentHash: String): KeysendRecord? = readKeysend("paymentHash = ?", paymentHash)

    private fun readKeysend(where: String, arg: String): KeysendRecord? =
        helper.readableDatabase.rawQuery("SELECT * FROM keysend WHERE $where", arrayOf(arg)).use { c ->
            if (!c.moveToFirst()) return null
            fun textOrNull(name: String) = c.getColumnIndexOrThrow(name).let { if (c.isNull(it)) null else c.getString(it) }
            fun longOrNull(name: String) = c.getColumnIndexOrThrow(name).let { if (c.isNull(it)) null else c.getLong(it) }
            KeysendRecord(
                paymentHash = c.getString(c.getColumnIndexOrThrow("paymentHash")), tag = c.getString(c.getColumnIndexOrThrow("tag")),
                pubkey = c.getString(c.getColumnIndexOrThrow("pubkey")), routeHint = textOrNull("routeHint"),
                async = c.getInt(c.getColumnIndexOrThrow("async")) != 0, amountMsat = c.getLong(c.getColumnIndexOrThrow("amountMsat")),
                createdAt = c.getLong(c.getColumnIndexOrThrow("createdAt")), status = InvoiceRecord.Status.of(c.getString(c.getColumnIndexOrThrow("status"))),
                paidAt = longOrNull("paidAt"), preimage = textOrNull("preimage"), error = textOrNull("error"),
                connection = textOrNull("connection"), app = textOrNull("app"),
            )
        }

    /// Writes a keysend about to be published; one with the same payment hash or tag (which the core never repeats) refuses, and with it the whole commit.
    private fun insertKeysend(db: SQLiteDatabase, keysend: KeysendRecord) {
        val values = ContentValues().apply {
            put("paymentHash", keysend.paymentHash)
            put("tag", keysend.tag)
            put("pubkey", keysend.pubkey)
            put("routeHint", keysend.routeHint)
            put("async", if (keysend.async) 1 else 0)
            put("amountMsat", keysend.amountMsat)
            put("createdAt", keysend.createdAt)
            put("status", keysend.status.raw)
            put("paidAt", keysend.paidAt)
            put("preimage", keysend.preimage)
            put("error", keysend.error)
            put("connection", keysend.connection)
            put("app", keysend.app)
        }
        db.insertOrThrow("keysend", null, values)
    }

    /// Keeps the preimage the server sent with a send's COMPLETE, on the keysend or invoice we pay that [tag] names, only when it hashes to that payment's
    /// hash: a page is never handed a preimage that proves nothing. One kept is never written over (iOS `keepPreimage`).
    fun keepPreimage(preimage: String, tag: String) {
        val db = helper.writableDatabase
        db.beginTransaction()
        try {
            keepPreimage(db, preimage, tag)
            db.setTransactionSuccessful()
        } finally {
            db.endTransaction()
        }
        walletRecordsVersionFlow.value += 1
    }

    private fun keepPreimage(db: SQLiteDatabase, preimage: String, tag: String) {
        val proof = preimage.lowercase()
        db.rawQuery("SELECT paymentHash FROM keysend WHERE tag = ?", arrayOf(tag)).use { c ->
            if (c.moveToFirst() && WalletProtocol.verifyPreimage(proof, c.getString(0))) {
                db.execSQL("UPDATE keysend SET preimage = ? WHERE tag = ? AND preimage IS NULL", arrayOf(proof, tag))
            }
        }
        val hashes = db.rawQuery("SELECT paymentHash FROM invoice WHERE tag = ? AND incoming = 0", arrayOf(tag)).use { c ->
            buildList { while (c.moveToNext()) add(c.getString(0)) }
        }
        for (hash in hashes.filter { WalletProtocol.verifyPreimage(proof, it) }) {
            db.execSQL("UPDATE invoice SET preimage = ? WHERE tag = ? AND incoming = 0 AND preimage IS NULL", arrayOf(proof, tag))
        }
    }

    // MARK: - Signal & Merged Contacts (plan.md Contracts §1–§2)

    /// Where cached Signal attachments live for this account (inside Android's cache dir).
    override fun signalMediaDir(): java.io.File {
        val dir = java.io.File(appContext.cacheDir, "signal_media/${dbName.removeSuffix(".db")}")
        dir.mkdirs()
        return dir
    }

    /// Where cached Nostr attachments live for this account (inside Android's cache dir).
    override fun nostrMediaDir(): java.io.File {
        val dir = java.io.File(appContext.cacheDir, "nostr_media/${dbName.removeSuffix(".db")}")
        dir.mkdirs()
        return dir
    }

    /// Returns the `contact_link` matching a unified ID, Sphinx pubkey, Signal chat ID, or Nostr chat ID.
    fun contactLink(chat: String): ContactLink? {
        helper.readableDatabase.query(
            "contact_link",
            arrayOf("unifiedId", "sphinxPubkey", "signalChatId", "nostrChatId", "defaultTransport", "updatedAt"),
            "unifiedId = ? OR sphinxPubkey = ? OR signalChatId = ? OR nostrChatId = ?",
            arrayOf(chat, chat, chat, chat),
            null, null, null, "1",
        ).use { c ->
            if (!c.moveToFirst()) return null
            return ContactLink(
                unifiedId = c.getString(0),
                sphinxPubkey = if (c.isNull(1)) null else c.getString(1),
                signalChatId = if (c.isNull(2)) null else c.getString(2),
                nostrChatId = if (c.isNull(3)) null else c.getString(3),
                defaultTransport = DefaultTransport.fromRaw(c.getString(4)),
                updatedAt = c.getLong(5),
            )
        }
    }

    /// All active merged contact links.
    fun contactLinks(): List<ContactLink> {
        val out = mutableListOf<ContactLink>()
        helper.readableDatabase.query(
            "contact_link",
            arrayOf("unifiedId", "sphinxPubkey", "signalChatId", "nostrChatId", "defaultTransport", "updatedAt"),
            null, null, null, null, "updatedAt DESC",
        ).use { c ->
            while (c.moveToNext()) {
                out.add(
                    ContactLink(
                        unifiedId = c.getString(0),
                        sphinxPubkey = if (c.isNull(1)) null else c.getString(1),
                        signalChatId = if (c.isNull(2)) null else c.getString(2),
                        nostrChatId = if (c.isNull(3)) null else c.getString(3),
                        defaultTransport = DefaultTransport.fromRaw(c.getString(4)),
                        updatedAt = c.getLong(5),
                    ),
                )
            }
        }
        return out
    }

    /// Inserts or replaces a generalized multi-transport contact link (removing any conflicting prior
    /// link on `unifiedId`, `sphinxPubkey`, `signalChatId`, or `nostrChatId` so UNIQUE constraints never throw).
    fun upsertContactLink(link: ContactLink) {
        require(link.endpointCount >= 2) { "contact_link requires at least 2 endpoints" }
        val db = helper.writableDatabase
        db.beginTransaction()
        try {
            val clauses = mutableListOf("unifiedId = ?")
            val args = mutableListOf(link.unifiedId)
            link.sphinxPubkey?.let { clauses.add("sphinxPubkey = ?"); args.add(it) }
            link.signalChatId?.let { clauses.add("signalChatId = ?"); args.add(it) }
            link.nostrChatId?.let { clauses.add("nostrChatId = ?"); args.add(it) }
            db.delete("contact_link", clauses.joinToString(" OR "), args.toTypedArray())
            val values = ContentValues().apply {
                put("unifiedId", link.unifiedId)
                if (link.sphinxPubkey != null) put("sphinxPubkey", link.sphinxPubkey) else putNull("sphinxPubkey")
                if (link.signalChatId != null) put("signalChatId", link.signalChatId) else putNull("signalChatId")
                if (link.nostrChatId != null) put("nostrChatId", link.nostrChatId) else putNull("nostrChatId")
                put("defaultTransport", link.defaultTransport.raw)
                put("updatedAt", link.updatedAt)
            }
            db.insertWithOnConflict("contact_link", null, values, SQLiteDatabase.CONFLICT_REPLACE)
            db.setTransactionSuccessful()
        } finally {
            db.endTransaction()
        }
        contactsVersionFlow.value += 1
    }

    /// Removes a merged contact link by `unifiedId` (or any linked chat ID), returning the removed link if any.
    fun deleteContactLink(chatOrUnifiedId: String): ContactLink? {
        val existing = contactLink(chatOrUnifiedId) ?: return null
        helper.writableDatabase.delete("contact_link", "unifiedId = ?", arrayOf(existing.unifiedId))
        contactsVersionFlow.value += 1
        return existing
    }

    /// Signal 1:1 contacts stored locally. Pass `unlinkedOnly = true` to list candidates for merging.
    fun signalContacts(unlinkedOnly: Boolean = false): List<ContactRow> {
        val selection = if (unlinkedOnly) {
            "transport = 'signal' AND isTribe = 0 AND ready = 1 AND pubkey NOT IN (SELECT signalChatId FROM contact_link WHERE signalChatId IS NOT NULL)"
        } else {
            "transport = 'signal' AND isTribe = 0 AND ready = 1"
        }
        return queryTransportContacts(selection, MessageTransport.SIGNAL)
    }

    /// Nostr 1:1 contacts stored locally. Pass `unlinkedOnly = true` to list candidates for merging.
    fun nostrContacts(unlinkedOnly: Boolean = false): List<ContactRow> {
        val selection = if (unlinkedOnly) {
            "transport = 'nostr' AND isTribe = 0 AND ready = 1 AND pubkey NOT IN (SELECT nostrChatId FROM contact_link WHERE nostrChatId IS NOT NULL)"
        } else {
            "transport = 'nostr' AND isTribe = 0 AND ready = 1"
        }
        return queryTransportContacts(selection, MessageTransport.NOSTR)
    }

    /// Sphinx 1:1 contacts stored locally. Pass `unlinkedOnly = true` to list candidates for merging.
    fun sphinxContacts(unlinkedOnly: Boolean = false): List<ContactRow> {
        val selection = if (unlinkedOnly) {
            "transport = 'sphinx' AND isTribe = 0 AND ready = 1 AND pubkey NOT IN (SELECT sphinxPubkey FROM contact_link WHERE sphinxPubkey IS NOT NULL)"
        } else {
            "transport = 'sphinx' AND isTribe = 0 AND ready = 1"
        }
        return queryTransportContacts(selection, MessageTransport.SPHINX)
    }

    private fun queryTransportContacts(selection: String, defaultTransport: MessageTransport): List<ContactRow> {
        val out = mutableListOf<ContactRow>()
        helper.readableDatabase.query(
            "contact",
            arrayOf("pubkey", "alias", "photoUrl", "isTribe", "ready", "pricePerMessageMsat", "escrowMsat", "isNew", "addedAt", "transport"),
            selection, null, null, null, "COALESCE(alias, pubkey) ASC",
        ).use { c ->
            while (c.moveToNext()) {
                out.add(
                    ContactRow(
                        pubkey = c.getString(0),
                        alias = c.getString(1),
                        photoUrl = c.getString(2),
                        isTribe = c.getInt(3) != 0,
                        ready = c.getInt(4) != 0,
                        pricePerMessageMsat = c.getLong(5),
                        escrowMsat = c.getLong(6),
                        isNew = c.getInt(7) != 0,
                        addedAt = if (c.isNull(8)) null else c.getLong(8),
                        transport = c.getString(9) ?: defaultTransport.raw,
                    ),
                )
            }
        }
        return out
    }

    /// Creates or updates a Nostr contact, NIP-17 private group, or NIP-29 group in `contact` with `transport = 'nostr'`.
    override fun upsertNostrContact(
        chatId: String,
        alias: String?,
        photoUrl: String?,
        isGroup: Boolean,
        addedAt: Long?,
    ) {
        val db = helper.writableDatabase
        val existing = readContact(db, chatId)
        val resolvedAlias = alias?.takeIf { it.isNotBlank() } ?: existing?.alias
        val resolvedPhoto = photoUrl?.takeIf { it.isNotBlank() } ?: existing?.photoUrl
        val values = ContentValues().apply {
            put("pubkey", chatId)
            put("alias", resolvedAlias)
            put("photoUrl", resolvedPhoto)
            put("isTribe", if (isGroup) 1 else 0)
            put("ready", 1)
            put("pricePerMessageMsat", 0L)
            put("escrowMsat", 0L)
            put("isNew", if (existing?.isNew == true) 1 else 0)
            put("addedAt", existing?.addedAt ?: addedAt ?: System.currentTimeMillis())
            put("transport", MessageTransport.NOSTR.raw)
        }
        db.insertWithOnConflict("contact", null, values, SQLiteDatabase.CONFLICT_REPLACE)
        contactsVersionFlow.value += 1
    }

    /// Inserts or updates a Nostr message (idempotent on `nostrEventId` or `uuid`, always tagged `transport = 'nostr'`).
    /// Returns the row id in `message`.
    fun upsertNostrMessage(row: MessageRow): Long {
        val db = helper.writableDatabase
        val content = if (row.deleted) null else searchContent(row.type, row.body)
        val existingId = row.nostrEventId?.let { eid ->
            db.rawQuery(
                "SELECT id FROM message WHERE nostrEventId = ? AND chat = ?",
                arrayOf(eid, row.chat),
            ).use { c -> if (c.moveToFirst()) c.getLong(0) else null }
        } ?: row.uuid?.let { u ->
            db.rawQuery("SELECT id FROM message WHERE uuid = ?", arrayOf(u)).use { c ->
                if (c.moveToFirst()) c.getLong(0) else null
            }
        }
        val values = ContentValues().apply {
            put("uuid", row.uuid)
            put("serverIndex", row.serverIndex)
            put("type", row.type)
            put("chat", row.chat)
            put("fromMe", if (row.fromMe) 1 else 0)
            put("sender", row.sender)
            put("body", row.body)
            put("msat", row.msat)
            put("timestamp", row.timestamp)
            put("tag", row.tag)
            put("paymentHash", row.paymentHash)
            put("status", row.status)
            put("replyUuid", row.replyUuid)
            put("threadUuid", row.threadUuid)
            put("deleted", if (row.deleted) 1 else 0)
            put("isControl", if (row.isControl) 1 else 0)
            put("content", content)
            put("transport", MessageTransport.NOSTR.raw)
            put("reactionsJson", row.reactionsJson)
            put("editedAt", row.editedAt)
            put("stickerJson", row.stickerJson)
            put("signalAttachmentsJson", row.signalAttachmentsJson)
            put("signalLocalPath", row.signalLocalPath)
            put("signalTimestamp", row.signalTimestamp ?: row.timestamp)
            put("nostrEventId", row.nostrEventId)
        }
        return if (existingId != null) {
            db.update("message", values, "id = ?", arrayOf(existingId.toString()))
            existingId
        } else {
            db.insert("message", null, values)
        }
    }

    /// Applies an emoji reaction (NIP-25) to the Nostr message identified by `targetEventId`.
    override fun applyNostrReaction(
        chatId: String,
        targetEventId: String,
        emoji: String,
        sender: String,
        timestamp: Long,
    ): Boolean {
        val db = helper.writableDatabase
        val existing = readMessages(
            "chat = ? AND transport = 'nostr' AND nostrEventId = ?",
            arrayOf(chatId, targetEventId),
            "id DESC",
            "1",
        ).firstOrNull() ?: readMessages(
            "transport = 'nostr' AND nostrEventId = ?",
            arrayOf(targetEventId),
            "id DESC",
            "1",
        ).firstOrNull() ?: return false
        val normalizedEmoji = if (emoji == "+" || emoji.isBlank()) "❤️" else emoji
        val current = SignalReaction.decodeList(existing.reactionsJson).toMutableList()
        current.removeAll { it.sender == sender && it.emoji == normalizedEmoji }
        current.add(SignalReaction(emoji = normalizedEmoji, sender = sender, timestamp = timestamp))
        val encoded = SignalReaction.encodeList(current)
        val values = ContentValues().apply {
            if (encoded != null) put("reactionsJson", encoded) else putNull("reactionsJson")
        }
        return db.update("message", values, "id = ?", arrayOf(existing.id.toString())) > 0
    }

    /// Applies a NIP-09 remote delete to the Nostr message identified by `targetEventId`.
    override fun applyNostrDelete(chatId: String, targetEventId: String): Boolean {
        val db = helper.writableDatabase
        val values = ContentValues().apply {
            put("deleted", 1)
            putNull("body")
            putNull("content")
            putNull("stickerJson")
            putNull("signalAttachmentsJson")
            putNull("signalLocalPath")
        }
        val updated = db.update(
            "message",
            values,
            "chat = ? AND transport = 'nostr' AND nostrEventId = ?",
            arrayOf(chatId, targetEventId),
        )
        if (updated > 0) return true
        return db.update(
            "message",
            values,
            "transport = 'nostr' AND nostrEventId = ?",
            arrayOf(targetEventId),
        ) > 0
    }

    /// Records the cached local file path for a downloaded Nostr attachment.
    override fun updateNostrAttachmentLocalPath(messageId: Long, attachmentId: String, localPath: String): Boolean =
        updateSignalAttachmentLocalPath(messageId, attachmentId, localPath)

    /// Advances the local read marker (`chatState.lastRead`) for a Nostr chat (never moves backwards).
    override fun markNostrRead(chatId: String, upToIndex: Long): Boolean {
        val db = helper.writableDatabase
        val existing = readChatState(db, chatId)
        val current = existing?.lastRead ?: -1L
        if (upToIndex <= current) return false
        val values = ContentValues().apply {
            put("chat", chatId)
            put("lastRead", upToIndex)
            put("readPending", 0)
            put("muteLevel", existing?.muteLevel ?: 0)
            put("transport", MessageTransport.NOSTR.raw)
        }
        db.insertWithOnConflict("chatState", null, values, SQLiteDatabase.CONFLICT_REPLACE)
        return true
    }

    /// Highest stored sequence index (`serverIndex`) for a Nostr chat, used when marking Nostr read.
    override fun highestNostrIndex(chatId: String): Long? =
        scalarLong("SELECT MAX(serverIndex) FROM message WHERE chat = ? AND transport = 'nostr'", arrayOf(chatId))

    /// Creates or updates a Signal contact or Signal group in `contact` with `transport = 'signal'`.
    override fun upsertSignalContact(chatId: String, alias: String?, isGroup: Boolean, addedAt: Long?) {
        val db = helper.writableDatabase
        val existing = readContact(db, chatId)
        val resolvedAlias = alias?.takeIf { it.isNotBlank() } ?: existing?.alias
        val values = ContentValues().apply {
            put("pubkey", chatId)
            put("alias", resolvedAlias)
            put("photoUrl", existing?.photoUrl)
            put("isTribe", if (isGroup) 1 else 0)
            put("ready", 1)
            put("pricePerMessageMsat", 0L)
            put("escrowMsat", 0L)
            put("isNew", if (existing?.isNew == true) 1 else 0)
            put("addedAt", existing?.addedAt ?: addedAt ?: System.currentTimeMillis())
            put("transport", MessageTransport.SIGNAL.raw)
        }
        db.insertWithOnConflict("contact", null, values, SQLiteDatabase.CONFLICT_REPLACE)
        contactsVersionFlow.value += 1
    }

    /// Inserts or updates a Signal message (idempotent on `uuid`, always tagged `transport = 'signal'`).
    /// Returns the row id in `message`.
    fun upsertSignalMessage(row: MessageRow): Long {
        val db = helper.writableDatabase
        val content = if (row.deleted) null else searchContent(row.type, row.body)
        val existingId = row.uuid?.let { u ->
            db.rawQuery("SELECT id FROM message WHERE uuid = ?", arrayOf(u)).use { c ->
                if (c.moveToFirst()) c.getLong(0) else null
            }
        }
        val values = ContentValues().apply {
            put("uuid", row.uuid)
            put("serverIndex", row.serverIndex)
            put("type", row.type)
            put("chat", row.chat)
            put("fromMe", if (row.fromMe) 1 else 0)
            put("sender", row.sender)
            put("body", row.body)
            put("msat", row.msat)
            put("timestamp", row.timestamp)
            put("tag", row.tag)
            put("paymentHash", row.paymentHash)
            put("status", row.status)
            put("replyUuid", row.replyUuid)
            put("threadUuid", row.threadUuid)
            put("deleted", if (row.deleted) 1 else 0)
            put("isControl", if (row.isControl) 1 else 0)
            put("content", content)
            put("transport", MessageTransport.SIGNAL.raw)
            put("reactionsJson", row.reactionsJson)
            put("editedAt", row.editedAt)
            put("stickerJson", row.stickerJson)
            put("signalAttachmentsJson", row.signalAttachmentsJson)
            put("signalLocalPath", row.signalLocalPath)
            put("signalTimestamp", row.signalTimestamp ?: row.timestamp)
        }
        return if (existingId != null) {
            db.update("message", values, "id = ?", arrayOf(existingId.toString()))
            existingId
        } else {
            db.insert("message", null, values)
        }
    }

    /// Applies an emoji reaction (add or remove) to the Signal message identified by `(chatId, targetTimestamp)`.
    override fun applySignalReaction(
        chatId: String,
        targetTimestamp: Long,
        emoji: String,
        sender: String,
        timestamp: Long,
        remove: Boolean,
    ): Boolean {
        val db = helper.writableDatabase
        val existing = readMessages(
            "chat = ? AND transport = 'signal' AND signalTimestamp = ?",
            arrayOf(chatId, targetTimestamp.toString()),
            "id DESC",
            "1",
        ).firstOrNull() ?: return false
        val current = SignalReaction.decodeList(existing.reactionsJson).toMutableList()
        current.removeAll { it.sender == sender && (remove || it.emoji == emoji) }
        if (!remove) {
            current.add(SignalReaction(emoji = emoji, sender = sender, timestamp = timestamp))
        }
        val encoded = SignalReaction.encodeList(current)
        val values = ContentValues().apply {
            if (encoded != null) put("reactionsJson", encoded) else putNull("reactionsJson")
        }
        return db.update("message", values, "id = ?", arrayOf(existing.id.toString())) > 0
    }

    /// Applies a Signal remote edit to the message identified by `(chatId, targetTimestamp)`.
    override fun applySignalEdit(chatId: String, targetTimestamp: Long, newText: String, editedAt: Long): Boolean {
        val db = helper.writableDatabase
        val existing = readMessages(
            "chat = ? AND transport = 'signal' AND signalTimestamp = ?",
            arrayOf(chatId, targetTimestamp.toString()),
            "id DESC",
            "1",
        ).firstOrNull() ?: return false
        val bodyObj = try {
            JSONObject(existing.body ?: "{}")
        } catch (_: Exception) {
            JSONObject()
        }
        bodyObj.put("content", newText)
        val newBody = bodyObj.toString()
        val values = ContentValues().apply {
            put("body", newBody)
            put("content", newText.takeIf { it.isNotBlank() })
            put("editedAt", editedAt)
        }
        return db.update("message", values, "id = ?", arrayOf(existing.id.toString())) > 0
    }

    /// Applies a Signal remote delete to the message identified by `(chatId, targetTimestamp)`.
    override fun applySignalDelete(chatId: String, targetTimestamp: Long): Boolean {
        val db = helper.writableDatabase
        val values = ContentValues().apply {
            put("deleted", 1)
            putNull("body")
            putNull("content")
            putNull("stickerJson")
            putNull("signalAttachmentsJson")
            putNull("signalLocalPath")
        }
        return db.update(
            "message",
            values,
            "chat = ? AND transport = 'signal' AND signalTimestamp = ?",
            arrayOf(chatId, targetTimestamp.toString()),
        ) > 0
    }

    /// Records the cached local file path for a downloaded Signal attachment.
    override fun updateSignalAttachmentLocalPath(messageId: Long, attachmentId: String, localPath: String): Boolean {
        val existing = message(messageId) ?: return false
        val updated = SignalAttachmentRef.decodeList(existing.signalAttachmentsJson).map { ref ->
            if (ref.id == attachmentId) ref.copy(localPath = localPath) else ref
        }
        val values = ContentValues().apply {
            put("signalLocalPath", existing.signalLocalPath ?: localPath)
            SignalAttachmentRef.encodeList(updated)?.let { put("signalAttachmentsJson", it) }
        }
        return helper.writableDatabase.update("message", values, "id = ?", arrayOf(messageId.toString())) > 0
    }

    /// Advances the local read marker (`chatState.lastRead`) for a Signal chat (never moves backwards).
    override fun markSignalRead(chatId: String, upToIndex: Long): Boolean {
        val db = helper.writableDatabase
        val existing = readChatState(db, chatId)
        val current = existing?.lastRead ?: -1L
        if (upToIndex <= current) return false
        val values = ContentValues().apply {
            put("chat", chatId)
            put("lastRead", upToIndex)
            put("readPending", 0)
            put("muteLevel", existing?.muteLevel ?: 0)
            put("transport", MessageTransport.SIGNAL.raw)
        }
        db.insertWithOnConflict("chatState", null, values, SQLiteDatabase.CONFLICT_REPLACE)
        return true
    }

    /// Highest stored sequence index (`serverIndex`) for a Signal chat, used when marking Signal read.
    override fun highestSignalIndex(chatId: String): Long? =
        scalarLong("SELECT MAX(serverIndex) FROM message WHERE chat = ? AND transport = 'signal'", arrayOf(chatId))

    // MARK: - Opt-in Messaging Protocols (`peel.enabled_protocols`) & Wipe (plan.md Contracts §1–§2, d3 = b)

    private val enabledProtocolsVersionFlow = kotlinx.coroutines.flow.MutableStateFlow(0L)
    val enabledProtocolsVersion: kotlinx.coroutines.flow.StateFlow<Long> = enabledProtocolsVersionFlow

    /// Reads the locally stored `EnabledProtocols` (defaults to empty `[]`, pure Sphinx).
    fun enabledProtocols(): com.sphinx.peel.transport.core.EnabledProtocols =
        com.sphinx.peel.transport.core.EnabledProtocols.decode(value(Setting.ENABLED_PROTOCOLS))
            ?: com.sphinx.peel.transport.core.EnabledProtocols.EMPTY

    /// Returns the locally stored `EnabledProtocols` if explicitly saved, else null.
    fun rawEnabledProtocols(): com.sphinx.peel.transport.core.EnabledProtocols? =
        com.sphinx.peel.transport.core.EnabledProtocols.decode(value(Setting.ENABLED_PROTOCOLS))

    /// Persists `EnabledProtocols` locally and bumps reactive observers.
    fun saveEnabledProtocols(value: com.sphinx.peel.transport.core.EnabledProtocols) {
        apply(Commit(settings = mapOf(Setting.ENABLED_PROTOCOLS to value.encode())))
        enabledProtocolsVersionFlow.value += 1
        contactsVersionFlow.value += 1
    }

    /// Active transports allowed in chat lists, search, and contact details (always includes SPHINX).
    fun enabledTransports(): Set<MessageTransport> = buildSet {
        add(MessageTransport.SPHINX)
        for (id in enabledProtocols().protocols) {
            add(id.toMessageTransport())
        }
    }

    /// Wipes all local data for a removed messaging protocol (`SIGNAL` or `NOSTR`, plan.md `d3 = b`):
    /// contacts, messages (plus FTS5 index via trigger), chatState, `contact_link` references
    /// (downgrading 3-way links to 2-way or deleting 2-way links), cursors, credentials, and cached media.
    fun wipeTransportData(transport: MessageTransport) {
        require(transport != MessageTransport.SPHINX) { "Sphinx core data cannot be wiped via wipeTransportData" }
        val db = helper.writableDatabase
        db.beginTransaction()
        try {
            val raw = transport.raw
            // Delete messages (triggers `messageText_ad` to clean FTS5 index).
            db.delete("message", "transport = ?", arrayOf(raw))
            // Delete chatState rows for this transport or its contacts.
            db.delete(
                "chatState",
                "transport = ? OR chat IN (SELECT pubkey FROM contact WHERE transport = ?)",
                arrayOf(raw, raw),
            )
            // Delete contacts belonging to this transport.
            db.delete("contact", "transport = ?", arrayOf(raw))
            // Clean or downgrade contact_link rows referencing this transport.
            val links = contactLinks()
            for (link in links) {
                if (!link.supports(transport)) continue
                val nextSphinx = if (transport == MessageTransport.SPHINX) null else link.sphinxPubkey
                val nextSignal = if (transport == MessageTransport.SIGNAL) null else link.signalChatId
                val nextNostr = if (transport == MessageTransport.NOSTR) null else link.nostrChatId
                val remainingCount = listOfNotNull(nextSphinx, nextSignal, nextNostr).size
                db.delete("contact_link", "unifiedId = ?", arrayOf(link.unifiedId))
                if (remainingCount >= 2) {
                    val nextUnified = ContactLink.canonicalUnifiedId(nextSphinx, nextSignal, nextNostr)!!
                    val nextDefault = if (link.defaultTransport.concreteTransport == transport) {
                        DefaultTransport.LAST_USED
                    } else {
                        link.defaultTransport
                    }
                    val values = ContentValues().apply {
                        put("unifiedId", nextUnified)
                        if (nextSphinx != null) put("sphinxPubkey", nextSphinx) else putNull("sphinxPubkey")
                        if (nextSignal != null) put("signalChatId", nextSignal) else putNull("signalChatId")
                        if (nextNostr != null) put("nostrChatId", nextNostr) else putNull("nostrChatId")
                        put("defaultTransport", nextDefault.raw)
                        put("updatedAt", System.currentTimeMillis())
                    }
                    db.insertWithOnConflict("contact_link", null, values, SQLiteDatabase.CONFLICT_REPLACE)
                }
            }
            // Clear protocol settings (cursors & linked credentials).
            val keysToClear = when (transport) {
                MessageTransport.SIGNAL -> listOf(
                    Setting.SIGNAL_CURSOR,
                    Setting.SIGNAL_LINKED_ACCOUNT,
                    Setting.SIGNAL_LINKED_ACI,
                )
                MessageTransport.NOSTR -> listOf(
                    Setting.NOSTR_CURSOR,
                    Setting.NOSTR_PUBKEY,
                    Setting.NOSTR_NPUB,
                    Setting.NOSTR_MODE,
                )
                MessageTransport.SPHINX -> emptyList()
            }
            for (s in keysToClear) {
                db.delete("setting", "key = ?", arrayOf(s.key))
            }
            db.setTransactionSuccessful()
        } finally {
            db.endTransaction()
        }
        // Delete cached media directory.
        val mediaDir = when (transport) {
            MessageTransport.SIGNAL -> java.io.File(appContext.cacheDir, "signal_media/${dbName.removeSuffix(".db")}")
            MessageTransport.NOSTR -> java.io.File(appContext.cacheDir, "nostr_media/${dbName.removeSuffix(".db")}")
            MessageTransport.SPHINX -> null
        }
        mediaDir?.deleteRecursively()
        contactsVersionFlow.value += 1
    }

    // MARK: - SignalStoragePort

    override fun signalLinkedAccount(): String? = value(Setting.SIGNAL_LINKED_ACCOUNT)?.takeIf { it.isNotBlank() }
    override fun signalLinkedAci(): String? = value(Setting.SIGNAL_LINKED_ACI)?.takeIf { it.isNotBlank() }
    override fun signalCursor(): Long = value(Setting.SIGNAL_CURSOR)?.toLongOrNull() ?: 0L

    override fun saveSignalIdentity(account: String?, aci: String?) {
        val updates = buildMap<Setting, String> {
            account?.let { put(Setting.SIGNAL_LINKED_ACCOUNT, it) }
            aci?.let { put(Setting.SIGNAL_LINKED_ACI, it) }
        }
        if (updates.isNotEmpty()) apply(Commit(settings = updates))
    }

    override fun clearSignalIdentity() {
        apply(
            Commit(
                settings = mapOf(
                    Setting.SIGNAL_LINKED_ACCOUNT to "",
                    Setting.SIGNAL_LINKED_ACI to "",
                ),
            ),
        )
    }

    override fun saveSignalCursor(seq: Long) {
        apply(Commit(settings = mapOf(Setting.SIGNAL_CURSOR to seq.toString())))
    }

    override fun upsertSignalMessageRecord(record: com.sphinx.peel.transport.core.TransportMessageRecord) {
        upsertSignalMessage(record.toMessageRow())
    }

    override fun recentIncomingSignalTimestamps(chatId: String, limit: Int): List<Long> =
        messages(chatId)
            .filter { it.transport == MessageTransport.SIGNAL.raw && !it.fromMe && !it.deleted && it.signalTimestamp != null }
            .takeLast(limit)
            .mapNotNull { it.signalTimestamp }

    override fun wipeSignalData() = wipeTransportData(MessageTransport.SIGNAL)

    // MARK: - NostrStoragePort

    override fun nostrPubkey(): String? = value(Setting.NOSTR_PUBKEY)?.takeIf { it.isNotBlank() }
    override fun nostrNpub(): String? = value(Setting.NOSTR_NPUB)?.takeIf { it.isNotBlank() }
    override fun nostrMode(): String? = value(Setting.NOSTR_MODE)?.takeIf { it.isNotBlank() }
    override fun nostrCursor(): Long = value(Setting.NOSTR_CURSOR)?.toLongOrNull() ?: 0L

    override fun saveNostrIdentity(pubkey: String?, npub: String?, mode: String?) {
        val updates = buildMap<Setting, String> {
            if (!pubkey.isNullOrBlank()) put(Setting.NOSTR_PUBKEY, pubkey)
            if (!npub.isNullOrBlank()) put(Setting.NOSTR_NPUB, npub)
            if (!mode.isNullOrBlank()) put(Setting.NOSTR_MODE, mode)
        }
        if (updates.isNotEmpty()) apply(Commit(settings = updates))
    }

    override fun clearNostrIdentity() {
        apply(
            Commit(
                settings = mapOf(
                    Setting.NOSTR_PUBKEY to "",
                    Setting.NOSTR_NPUB to "",
                    Setting.NOSTR_MODE to "",
                ),
            ),
        )
    }

    override fun saveNostrCursor(seq: Long) {
        apply(Commit(settings = mapOf(Setting.NOSTR_CURSOR to seq.toString())))
    }

    override fun upsertNostrMessageRecord(record: com.sphinx.peel.transport.core.TransportMessageRecord) {
        upsertNostrMessage(record.toMessageRow())
    }

    override fun wipeNostrData() = wipeTransportData(MessageTransport.NOSTR)

    private fun com.sphinx.peel.transport.core.TransportMessageRecord.toMessageRow(): MessageRow = MessageRow(
        uuid = uuid,
        serverIndex = serverIndex,
        type = type,
        chat = chat,
        fromMe = fromMe,
        sender = sender,
        body = body,
        msat = null,
        timestamp = timestamp,
        tag = null,
        paymentHash = null,
        status = status,
        replyUuid = replyUuid,
        threadUuid = null,
        deleted = deleted,
        transport = transport,
        isControl = false,
        reactionsJson = reactionsJson,
        editedAt = null,
        stickerJson = stickerJson,
        signalAttachmentsJson = signalAttachmentsJson,
        signalLocalPath = null,
        signalTimestamp = signalTimestamp,
        nostrEventId = nostrEventId,
    )

    companion object {
        /// The schema version the app's database is at (a seam: tests assert it rather than a number of their own).
        const val VERSION = 24
    }

    fun deleteAccount() {
        helper.close()
        appContext.deleteDatabase(dbName)
    }

    private class Helper(context: Context, name: String) : SQLiteOpenHelper(context, name, null, VERSION) {
        // WAL: a commit appends to the log instead of syncing a rollback
        // journal and the main file, which every restore page (and each of
        // its commits) used to pay. `deleteDatabase` removes -wal/-shm too.
        override fun onConfigure(db: SQLiteDatabase) {
            db.enableWriteAheadLogging()
        }

        override fun onCreate(db: SQLiteDatabase) {
            v1(db)
            v2(db)
            v3(db)
            v4(db)
            v5(db)
            v6(db)
            v7(db)
            v8(db)
            v9(db)
            v10(db)
            v11(db)
            v12(db)
            v13(db)
            v14(db)
            v15(db)
            v16(db)
            v17(db)
            v18(db)
            v19(db)
            v20(db)
            v21(db)
            v22(db)
            v23(db)
            v24(db)
        }

        // Append only, same rule PeelCore's migrator follows: a new version
        // adds its own step here and in onCreate (a fresh database runs
        // every step once; an existing one runs only what it's missing).
        override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) {
            if (oldVersion < 2) v2(db)
            if (oldVersion < 3) v3(db)
            if (oldVersion < 4) v4(db)
            if (oldVersion < 5) v5(db)
            if (oldVersion < 6) v6(db)
            if (oldVersion < 7) v7(db)
            if (oldVersion < 8) v8(db)
            if (oldVersion < 9) v9(db)
            if (oldVersion < 10) v10(db)
            if (oldVersion < 11) v11(db)
            if (oldVersion < 12) v12(db)
            if (oldVersion < 13) v13(db)
            if (oldVersion < 14) v14(db)
            if (oldVersion < 15) v15(db)
            if (oldVersion < 16) v16(db)
            if (oldVersion < 17) v17(db)
            if (oldVersion < 18) v18(db)
            if (oldVersion < 19) v19(db)
            if (oldVersion < 20) v20(db)
            if (oldVersion < 21) v21(db)
            if (oldVersion < 22) v22(db)
            if (oldVersion < 23) v23(db)
            if (oldVersion < 24) v24(db)
        }

        private fun v1(db: SQLiteDatabase) {
            db.execSQL("CREATE TABLE coreState (key TEXT PRIMARY KEY NOT NULL, value BLOB NOT NULL)")
            db.execSQL("CREATE TABLE setting (key TEXT PRIMARY KEY NOT NULL, value TEXT NOT NULL)")
        }

        // contact and message, ported from PeelCore's Storage+Migrations.swift
        // v1/v2/v3 (the columns a restore actually fills; chatState/tribe/
        // payment come with the features that need them).
        // `contact.addedAt` (PeelCore's v43): when a contact was added, the time a chat with no message sorts by. Not set for rows stored before, which stay last.
        private fun v21(db: SQLiteDatabase) {
            db.execSQL("ALTER TABLE contact ADD COLUMN addedAt INTEGER")
        }

        // `contact.addedAt` backfilled from each contact's first stored message (PeelCore's v44), so a contact from before v21
        // sorts by when it was added (its key exchange, at the latest) instead of last.
        private fun v22(db: SQLiteDatabase) {
            // A message table with no times (only the bare schemas the migration tests build) has nothing to backfill from.
            val hasTimes = db.rawQuery("PRAGMA table_info(message)", null).use { c ->
                generateSequence { if (c.moveToNext()) c.getString(c.getColumnIndexOrThrow("name")) else null }.any { it == "timestamp" }
            }
            if (!hasTimes) return
            db.execSQL("UPDATE contact SET addedAt = (SELECT MIN(timestamp) FROM message WHERE chat = contact.pubkey) WHERE addedAt IS NULL")
        }

        // Multi-transport Signal support (PeelCore v46, plan.md Contracts §1–§2):
        // - `transport` ("sphinx" default, "signal" for Signal) on `contact`, `message`, and `chatState`.
        // - `contact_link` table storing merged Sphinx + Signal contacts.
        // - Signal all-format fields on `message`: reactionsJson, editedAt, stickerJson,
        //   signalAttachmentsJson, signalLocalPath, signalTimestamp.
        private fun addColumnIfMissing(db: SQLiteDatabase, table: String, column: String, spec: String) {
            val hasColumn = db.rawQuery("PRAGMA table_info($table)", null).use { c ->
                generateSequence { if (c.moveToNext()) c.getString(c.getColumnIndexOrThrow("name")) else null }
                    .any { it == column }
            }
            if (!hasColumn) {
                db.execSQL("ALTER TABLE $table ADD COLUMN $column $spec")
            }
        }

        private fun v23(db: SQLiteDatabase) {
            addColumnIfMissing(db, "contact", "transport", "TEXT NOT NULL DEFAULT 'sphinx'")
            addColumnIfMissing(db, "message", "transport", "TEXT NOT NULL DEFAULT 'sphinx'")
            addColumnIfMissing(db, "message", "reactionsJson", "TEXT")
            addColumnIfMissing(db, "message", "editedAt", "INTEGER")
            addColumnIfMissing(db, "message", "stickerJson", "TEXT")
            addColumnIfMissing(db, "message", "signalAttachmentsJson", "TEXT")
            addColumnIfMissing(db, "message", "signalLocalPath", "TEXT")
            addColumnIfMissing(db, "message", "signalTimestamp", "INTEGER")
            val hasChatState = db.rawQuery(
                "SELECT 1 FROM sqlite_master WHERE type = 'table' AND name = 'chatState'",
                null,
            ).use { it.moveToFirst() }
            if (hasChatState) {
                addColumnIfMissing(db, "chatState", "transport", "TEXT NOT NULL DEFAULT 'sphinx'")
            }
            db.execSQL(
                """
                CREATE TABLE IF NOT EXISTS contact_link (
                    unifiedId TEXT PRIMARY KEY NOT NULL,
                    sphinxPubkey TEXT NOT NULL UNIQUE,
                    signalChatId TEXT NOT NULL UNIQUE,
                    defaultTransport TEXT NOT NULL DEFAULT 'last_used',
                    updatedAt INTEGER NOT NULL
                )
                """.trimIndent(),
            )
            db.execSQL("CREATE INDEX IF NOT EXISTS message_chat_signalTimestamp ON message (chat, signalTimestamp)")
            db.execSQL("CREATE INDEX IF NOT EXISTS message_transport ON message (transport)")
            db.execSQL("CREATE INDEX IF NOT EXISTS contact_transport ON contact (transport)")
        }

        // Generalized N-transport Nostr support (PeelCore v47, plan.md Contracts §1–§2):
        // - Rebuilds `contact_link` with nullable UNIQUE `sphinxPubkey`, `signalChatId`,
        //   `nostrChatId` + `CHECK (>= 2)` so any 2-way or 3-way merge is stored cleanly,
        //   migrating all v23 Sphinx+Signal links losslessly.
        // - Adds `nostrEventId TEXT` + index on `message` for NIP-17/NIP-04/NIP-29
        //   deduplication, replies, NIP-25 reactions, and NIP-09 deletes.
        private fun v24(db: SQLiteDatabase) {
            addColumnIfMissing(db, "message", "nostrEventId", "TEXT")
            db.execSQL("CREATE INDEX IF NOT EXISTS idx_message_nostrEventId ON message (nostrEventId)")

            val hasNostrLinkCol = db.rawQuery("PRAGMA table_info(contact_link)", null).use { c ->
                generateSequence { if (c.moveToNext()) c.getString(c.getColumnIndexOrThrow("name")) else null }
                    .any { it == "nostrChatId" }
            }
            if (!hasNostrLinkCol) {
                db.execSQL(
                    """
                    CREATE TABLE contact_link_v24 (
                        unifiedId TEXT PRIMARY KEY NOT NULL,
                        sphinxPubkey TEXT UNIQUE,
                        signalChatId TEXT UNIQUE,
                        nostrChatId TEXT UNIQUE,
                        defaultTransport TEXT NOT NULL DEFAULT 'last_used',
                        updatedAt INTEGER NOT NULL,
                        CHECK (
                            (CASE WHEN sphinxPubkey IS NOT NULL THEN 1 ELSE 0 END) +
                            (CASE WHEN signalChatId IS NOT NULL THEN 1 ELSE 0 END) +
                            (CASE WHEN nostrChatId IS NOT NULL THEN 1 ELSE 0 END) >= 2
                        )
                    )
                    """.trimIndent(),
                )
                val hasOld = db.rawQuery(
                    "SELECT 1 FROM sqlite_master WHERE type = 'table' AND name = 'contact_link'",
                    null,
                ).use { it.moveToFirst() }
                if (hasOld) {
                    db.execSQL(
                        """
                        INSERT INTO contact_link_v24 (unifiedId, sphinxPubkey, signalChatId, nostrChatId, defaultTransport, updatedAt)
                        SELECT unifiedId, sphinxPubkey, signalChatId, NULL, defaultTransport, updatedAt
                        FROM contact_link
                        """.trimIndent(),
                    )
                    db.execSQL("DROP TABLE contact_link")
                }
                db.execSQL("ALTER TABLE contact_link_v24 RENAME TO contact_link")
            }
        }

        private fun v2(db: SQLiteDatabase) {
            db.execSQL(
                """
                CREATE TABLE message (
                    id INTEGER PRIMARY KEY AUTOINCREMENT,
                    uuid TEXT UNIQUE,
                    serverIndex INTEGER,
                    type INTEGER NOT NULL,
                    chat TEXT NOT NULL,
                    fromMe INTEGER NOT NULL,
                    sender TEXT,
                    body TEXT,
                    msat INTEGER,
                    timestamp INTEGER,
                    tag TEXT,
                    paymentHash TEXT
                )
                """.trimIndent(),
            )
            db.execSQL("CREATE INDEX message_serverIndex ON message (serverIndex)")
            db.execSQL("CREATE INDEX message_tag ON message (tag)")
            db.execSQL("CREATE INDEX message_chat_timestamp ON message (chat, timestamp)")
            db.execSQL(
                """
                CREATE TABLE contact (
                    pubkey TEXT PRIMARY KEY NOT NULL,
                    alias TEXT,
                    photoUrl TEXT,
                    ready INTEGER NOT NULL DEFAULT 0
                )
                """.trimIndent(),
            )
        }

        // `isTribe`: whether a tribes server, not the chat itself, was
        // ever seen forwarding something in it (`Engine.contactHint`).
        // PeelCore's own v6 adds a whole `tribe` table (price, escrow,
        // membership, roles); this is only the one bit the dashboard needs
        // to sort a chat into the right section.
        private fun v3(db: SQLiteDatabase) {
            db.execSQL("ALTER TABLE contact ADD COLUMN isTribe INTEGER NOT NULL DEFAULT 0")
        }

        // `status`: a sent message's own delivery state (PeelCore's
        // `Message.Delivery`, trimmed to PENDING/DELIVERED/FAILED — no
        // UNSETTLED here, which is specifically about a payment the
        // mixer handed off but hasn't confirmed, not relevant to a free
        // text send). Always null for anything not `fromMe`: nothing but
        // our own sends ever has one.
        private fun v4(db: SQLiteDatabase) {
            db.execSQL("ALTER TABLE message ADD COLUMN status TEXT")
        }

        // `chatState`: each chat's own read marker and mute level — shared
        // across every device of the account on the server
        // (`Sphinxrs.getReads`/`getMutes`/`read`/`mute`), not something
        // this device decides alone. `readPending`: this device moved
        // `lastRead` while it had no connection to publish it over; kept
        // separate from `lastRead` itself so a reconnect's `getReads`
        // answer (the server's own truth) never undoes a marker that
        // simply hasn't reached the server yet (`Engine.fetchReadsAndMutes`).
        private fun v5(db: SQLiteDatabase) {
            db.execSQL(
                """
                CREATE TABLE chatState (
                    chat TEXT PRIMARY KEY NOT NULL,
                    lastRead INTEGER,
                    readPending INTEGER NOT NULL DEFAULT 0,
                    muteLevel INTEGER NOT NULL DEFAULT 0
                )
                """.trimIndent(),
            )
        }

        // `message.replyUuid`/`threadUuid`: a reply's or boost's own
        // target, and a reply's own thread, as real columns — both were
        // only ever inside a message's raw JSON `body` before, re-parsed
        // in Kotlin everywhere a reply, thread or boost needed to know
        // it (`ConversationScreen.kt`'s own `replyUuid`/`threadUuid`
        // functions, now reading the column instead). Lets a boost's
        // unread check (`Storage.conversations()`) be one correlated SQL
        // subquery, the way PeelCore's own typed `Message.replyUUID`
        // always let `countsAsUnreadSQL` be, instead of a separate
        // Kotlin pass over every unread boost.
        //
        // Backfills every row already stored under v2-v5: the column
        // didn't exist for them to have been written into yet, so
        // without this an account that restored before this version
        // would have every old reply/thread/boost silently stop being
        // found by uuid the moment this port started reading the column
        // instead of the body.
        private fun v6(db: SQLiteDatabase) {
            db.execSQL("ALTER TABLE message ADD COLUMN replyUuid TEXT")
            db.execSQL("ALTER TABLE message ADD COLUMN threadUuid TEXT")
            db.execSQL("CREATE INDEX message_replyUuid ON message (replyUuid)")
            db.query("message", arrayOf("id", "body"), "body IS NOT NULL", null, null, null, null).use { cursor ->
                while (cursor.moveToNext()) {
                    val id = cursor.getLong(0)
                    val body = cursor.getString(1)
                    val replyUuid = extractReplyUuid(body)
                    val threadUuid = extractThreadUuid(body)
                    if (replyUuid != null || threadUuid != null) {
                        db.execSQL(
                            "UPDATE message SET replyUuid = ?, threadUuid = ? WHERE id = ?",
                            arrayOf<Any?>(replyUuid, threadUuid, id),
                        )
                    }
                }
            }
        }

        // `contact.pricePerMessageMsat`/`escrowMsat`: a tribe's own price,
        // from its registry (`TribeInfo`, `Engine.refreshTribeNames`) —
        // the same `GET /tribes/<pubkey>` call already fetched for a
        // tribe's name and photo, now also kept for `Engine.sendMessage`/
        // `sendImageAttachment`/`sendBoost` to charge the right amount.
        // Always 0 for a direct contact, and for a tribe whose price was
        // never fetched. PeelCore's own `Tribe`/`pricePerMessageMsat`/
        // `escrowMsat` live in a whole separate `tribe` table (price,
        // escrow, membership, roles); two columns on `contact` cover the
        // one thing this port reads from it so far, the same trimming
        // `v3`'s own `isTribe` already did for the same table.
        private fun v7(db: SQLiteDatabase) {
            db.execSQL("ALTER TABLE contact ADD COLUMN pricePerMessageMsat INTEGER NOT NULL DEFAULT 0")
            db.execSQL("ALTER TABLE contact ADD COLUMN escrowMsat INTEGER NOT NULL DEFAULT 0")
        }

        // `message.deleted`: set only by `insertMessages`'s own
        // apply-on-receipt step (`applyDeletes`), never by a caller
        // building a row by hand — PeelCore's own `Message.deleted`,
        // trimmed to the one column this port's simpler, no-separate-
        // content-columns `message` table needs (PeelCore's own
        // `applyDelete` also clears `content`/`mediaType`/`fileName`/
        // `fileSize`/`mentionsMe`; this port's equivalent is just
        // clearing `body`, the one column any of those would have come
        // from). No backfill needed: a fresh column defaulting to 0 is
        // already correct for every row stored before this version —
        // none of them could have been deleted by a mechanism that did
        // not exist yet.
        private fun v8(db: SQLiteDatabase) {
            db.execSQL("ALTER TABLE message ADD COLUMN deleted INTEGER NOT NULL DEFAULT 0")
        }

        // `invoice` and `payment`, ported from PeelCore's Storage+Migrations
        // (the columns Android's Payments feature reads): an invoice made
        // here or paid here, and the server's payment history (fetch_payments).
        private fun v9(db: SQLiteDatabase) {
            db.execSQL(
                """
                CREATE TABLE invoice (
                    paymentHash TEXT NOT NULL,
                    incoming INTEGER NOT NULL,
                    bolt11 TEXT NOT NULL,
                    amountMsat INTEGER NOT NULL,
                    memo TEXT NOT NULL,
                    payee TEXT NOT NULL,
                    createdAt INTEGER NOT NULL,
                    expiresAt INTEGER,
                    status TEXT NOT NULL,
                    paidAt INTEGER,
                    paidMsat INTEGER,
                    tag TEXT,
                    chat TEXT,
                    error TEXT,
                    PRIMARY KEY (paymentHash, incoming)
                )
                """.trimIndent(),
            )
            db.execSQL("CREATE INDEX invoice_tag ON invoice(tag)")
            db.execSQL(
                """
                CREATE TABLE payment (
                    rhash TEXT PRIMARY KEY NOT NULL,
                    ts INTEGER NOT NULL,
                    amountMsat INTEGER NOT NULL,
                    incoming INTEGER NOT NULL,
                    msgIndex INTEGER,
                    remote INTEGER NOT NULL,
                    error TEXT
                )
                """.trimIndent(),
            )
            db.execSQL("CREATE INDEX payment_ts ON payment(ts)")
        }

        // `message.firstSentAt`/`autoResentAt`: PeelCore's v22, what a resend
        // needs. A resend moves `timestamp` (the row is reused, with a new
        // uuid and tag), so `firstSentAt` keeps when it was first sent for
        // the one-hour auto-resend window; `autoResentAt` marks a row a
        // reconnect already sent again by itself, so a relaunch does not
        // do it twice. chatState needs nothing new: its read marker,
        // `readPending` and `muteLevel` already carry Mark unread and Mute.
        private fun v10(db: SQLiteDatabase) {
            db.execSQL("ALTER TABLE message ADD COLUMN firstSentAt INTEGER")
            db.execSQL("ALTER TABLE message ADD COLUMN autoResentAt INTEGER")
        }

        // `invite`: invites made here with sats (PeelCore's v16). The core keeps no
        // record of them and the server only the code; `tag` is the funding
        // payment's, which the server confirms; `status` as `InviteRecord.Status`.
        private fun v11(db: SQLiteDatabase) {
            db.execSQL(
                """
                CREATE TABLE invite (
                    code TEXT PRIMARY KEY NOT NULL,
                    link TEXT NOT NULL,
                    amountMsat INTEGER NOT NULL,
                    nickname TEXT,
                    message TEXT,
                    tag TEXT,
                    status TEXT NOT NULL,
                    createdAt INTEGER NOT NULL,
                    usedBy TEXT
                )
                """.trimIndent(),
            )
            db.execSQL("CREATE INDEX invite_tag ON invite(tag) WHERE tag IS NOT NULL")
        }

        // `chatTimeZone`: per chat, whether this account's time zone offset goes
        // with what it sends there, and a zone chosen for that chat alone (null
        // follows the device's). Peel's `timezone` preference item, kept local.
        private fun v12(db: SQLiteDatabase) {
            db.execSQL("CREATE TABLE chatTimeZone (chat TEXT PRIMARY KEY NOT NULL, enabled INTEGER NOT NULL, identifier TEXT)")
        }

        // `wallet_connection`: what a page was allowed (iOS `walletConnection`, with its v34 `signIn` column folded
        // in): one row per scope key (`origin:<origin>` for a stranger's page), the methods it may call (none on
        // Android: no app wallet) and the key it signs in with (`root`/`domain`). Deleting the row revokes it.
        private fun v13(db: SQLiteDatabase) {
            db.execSQL(
                """
                CREATE TABLE wallet_connection (
                    key TEXT PRIMARY KEY NOT NULL,
                    app TEXT NOT NULL,
                    title TEXT NOT NULL,
                    place TEXT NOT NULL,
                    methods TEXT NOT NULL,
                    signIn TEXT,
                    createdAt INTEGER NOT NULL
                )
                """.trimIndent(),
            )
        }

        // The app wallet (iOS v33, with v34's `signIn` already in v13; docs/phases/32-wallet-storage.md). `wallet_connection` (iOS `walletConnection`)
        // gains the rest of what a grant holds: its notification types and methods as JSON text, a budget and its renewal, an expiry, and what to do over
        // budget; its times in unix seconds (v13 wrote `createdAt` in milliseconds: those rows are divided, by their size, so a renewal counts from the
        // right day). An invoice we pay keeps the preimage the server sent with its COMPLETE, and an invoice made or paid for an app the connection and the
        // app (`<peer>/<name>`) it was made for. A keysend sent for an app is tracked by its tag like any send of ours (iOS `keysend`, same columns).
        private fun v14(db: SQLiteDatabase) {
            db.execSQL("ALTER TABLE wallet_connection ADD COLUMN notificationTypes TEXT NOT NULL DEFAULT '[]'")
            db.execSQL("ALTER TABLE wallet_connection ADD COLUMN maxAmountMsat INTEGER")
            db.execSQL("ALTER TABLE wallet_connection ADD COLUMN renewal TEXT NOT NULL DEFAULT 'never'")
            db.execSQL("ALTER TABLE wallet_connection ADD COLUMN expiresAt INTEGER")
            db.execSQL("ALTER TABLE wallet_connection ADD COLUMN overBudget TEXT NOT NULL DEFAULT 'ask'")
            db.execSQL("UPDATE wallet_connection SET createdAt = createdAt / 1000 WHERE createdAt >= 100000000000")
            db.execSQL("ALTER TABLE invoice ADD COLUMN preimage TEXT")
            db.execSQL("ALTER TABLE invoice ADD COLUMN connection TEXT")
            db.execSQL("ALTER TABLE invoice ADD COLUMN app TEXT")
            db.execSQL("CREATE INDEX invoice_connection ON invoice(connection) WHERE connection IS NOT NULL")
            db.execSQL(
                """
                CREATE TABLE keysend (
                    paymentHash TEXT PRIMARY KEY NOT NULL,
                    tag TEXT NOT NULL,
                    pubkey TEXT NOT NULL,
                    routeHint TEXT,
                    async INTEGER NOT NULL,
                    amountMsat INTEGER NOT NULL,
                    createdAt INTEGER NOT NULL,
                    status TEXT NOT NULL,
                    paidAt INTEGER,
                    preimage TEXT,
                    error TEXT,
                    connection TEXT,
                    app TEXT
                )
                """.trimIndent(),
            )
            db.execSQL("CREATE UNIQUE INDEX keysend_tag ON keysend(tag)")
            db.execSQL("CREATE INDEX keysend_connection ON keysend(connection) WHERE connection IS NOT NULL")
        }

        // A control message in a direct message (iOS v27, `Message.isControl`; docs/phases/40-control-messages.md): drawn as a line or not at all, so never
        // unread. Set when stored; here for the rows stored before, read as `ControlMessage.read` reads them (a cheap filter first: the key, or an escape
        // that could spell it). Not in a tribe: there the same metadata leaves a member's message a message.
        private fun v15(db: SQLiteDatabase) {
            db.execSQL("ALTER TABLE message ADD COLUMN isControl INTEGER NOT NULL DEFAULT 0")
            val ids = mutableListOf<Long>()
            db.rawQuery(
                """
                SELECT id, body FROM message
                WHERE type = 0 AND deleted = 0
                    AND (instr(body, '\"peel\"') AND instr(body, '\"op\"') OR instr(body, '\u'))
                    AND chat NOT IN (SELECT pubkey FROM contact WHERE isTribe = 1)
                """.trimIndent(),
                null,
            ).use { c -> while (c.moveToNext()) if (ControlMessage.read(c.getString(1)) != null) ids += c.getLong(0) }
            for (id in ids) db.execSQL("UPDATE message SET isControl = 1 WHERE id = ?", arrayOf<Any>(id))
        }

        // `public_app` (Android only; docs/phases/41-worker-onboarding.md): the stranger's public apps opened here, kept for the Apps
        // list. One row per app on a seller (`app` '' for none); the address it was last opened at, its origin (Disconnect forgets an
        // origin's apps with its connection) and when, unix seconds.
        private fun v16(db: SQLiteDatabase) {
            db.execSQL(
                """
                CREATE TABLE public_app (
                    seller TEXT NOT NULL,
                    app TEXT NOT NULL,
                    url TEXT NOT NULL,
                    origin TEXT NOT NULL,
                    openedAt INTEGER NOT NULL,
                    PRIMARY KEY (seller, app)
                )
                """.trimIndent(),
            )
        }

        // `contact.isNew` (PeelCore's `contact.isNew`): someone who just added this account, until its chat is opened. Not set for rows stored before.
        private fun v17(db: SQLiteDatabase) {
            db.execSQL("ALTER TABLE contact ADD COLUMN isNew INTEGER NOT NULL DEFAULT 0")
        }

        // `site_location`: what the person said about a page's location, per origin (docs/phases/42-page-host-logs.md).
        private fun v18(db: SQLiteDatabase) {
            db.execSQL(
                "CREATE TABLE site_location (origin TEXT PRIMARY KEY NOT NULL, allowed INTEGER NOT NULL, precise INTEGER NOT NULL, decidedAt INTEGER NOT NULL)",
            )
        }

        // In-chat search (iOS `messageText`, peel#576; docs/phases/05-conversation.md "In-chat search"). iOS indexes a `message.content`
        // column; here the text is inside `body`'s JSON, so v19 adds the column (set when stored, here backfilled from `body` as v6 did
        // for replyUuid) for text and attachment captions (types 0 and 6). Then an FTS5 external-content table over it, trigram tokenizer
        // (`remove_diacritics` needs SQLite 3.45), backfilled and kept in step by triggers. If this device's SQLite has no FTS5 or no
        // trigram tokenizer the table is simply not made and `Storage.searchMessages` uses `LIKE`.
        private fun v19(db: SQLiteDatabase) {
            db.execSQL("ALTER TABLE message ADD COLUMN content TEXT")
            db.query("message", arrayOf("id", "type", "body"), "type IN (0, 6) AND deleted = 0 AND body IS NOT NULL", null, null, null, null).use { cursor ->
                while (cursor.moveToNext()) {
                    val content = searchContent(cursor.getInt(1), cursor.getString(2)) ?: continue
                    db.execSQL("UPDATE message SET content = ? WHERE id = ?", arrayOf<Any>(content, cursor.getLong(0)))
                }
            }
            val version = db.rawQuery("SELECT sqlite_version()", null).use { if (it.moveToFirst()) it.getString(0) else "" }
            val parts = version.split('.').mapNotNull { it.toIntOrNull() }
            val modern = parts.size >= 2 && (parts[0] > 3 || (parts[0] == 3 && parts[1] >= 45))
            var created = false
            for (tokenizer in if (modern) listOf("trigram remove_diacritics 1", "trigram") else listOf("trigram")) {
                try {
                    db.execSQL("CREATE VIRTUAL TABLE messageText USING fts5(content, content='message', content_rowid='id', tokenize='$tokenizer')")
                    created = true
                    break
                } catch (e: android.database.SQLException) {
                    // No FTS5, or no such tokenizer: try the next, else search falls back to LIKE.
                }
            }
            if (!created) return
            try {
                db.execSQL("INSERT INTO messageText(rowid, content) SELECT id, content FROM message WHERE type IN (0, 6) AND content IS NOT NULL")
                db.execSQL(
                    "CREATE TRIGGER messageText_ai AFTER INSERT ON message WHEN new.content IS NOT NULL BEGIN " +
                        "INSERT INTO messageText(rowid, content) VALUES (new.id, new.content); END",
                )
                db.execSQL(
                    "CREATE TRIGGER messageText_ad AFTER DELETE ON message WHEN old.content IS NOT NULL BEGIN " +
                        "INSERT INTO messageText(messageText, rowid, content) VALUES ('delete', old.id, old.content); END",
                )
                db.execSQL(
                    "CREATE TRIGGER messageText_au AFTER UPDATE OF content ON message BEGIN " +
                        "INSERT INTO messageText(messageText, rowid, content) SELECT 'delete', old.id, old.content WHERE old.content IS NOT NULL; " +
                        "INSERT INTO messageText(rowid, content) SELECT new.id, new.content WHERE new.content IS NOT NULL; END",
                )
            } catch (e: android.database.SQLException) {
                // A half-built index would break every later write: drop it and let search use LIKE.
                db.execSQL("DROP TRIGGER IF EXISTS messageText_ai")
                db.execSQL("DROP TRIGGER IF EXISTS messageText_ad")
                db.execSQL("DROP TRIGGER IF EXISTS messageText_au")
                db.execSQL("DROP TABLE IF EXISTS messageText")
            }
        }

        // `proposal` (iOS v30/v31; docs/phases/61-box-proposal-cards.md): a strut proposal as Peel last read it, for a linked box's
        // Jamie's post in a tribe: where it is (`box:<address>`), its record as Peel's own JSON, when it was read (ms), how and when it
        // ended for Peel, the post whose card it is (the tribe, the post's uuid, who posted it, the thread it is in when not its own)
        // and that post's conversation. iOS's `request`, `notAfter`, `answeredAt` and `answer` are for cards Android doesn't draw.
        private fun v20(db: SQLiteDatabase) {
            db.execSQL(
                """
                CREATE TABLE proposal (
                    source TEXT NOT NULL,
                    id TEXT NOT NULL,
                    record TEXT NOT NULL,
                    readAt INTEGER NOT NULL,
                    ending TEXT,
                    endedAt INTEGER,
                    tribe TEXT,
                    post TEXT,
                    poster TEXT,
                    thread TEXT,
                    conversation TEXT,
                    PRIMARY KEY (source, id)
                )
                """.trimIndent(),
            )
        }

        companion object {
            const val VERSION = Storage.VERSION
        }
    }
}
