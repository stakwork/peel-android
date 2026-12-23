package com.sphinx.peel.ui.payments

import androidx.annotation.StringRes
import androidx.compose.runtime.Composable
import androidx.compose.ui.res.stringResource
import com.sphinx.peel.R
import com.sphinx.peel.engine.BOOST_MESSAGE_TYPE
import com.sphinx.peel.engine.DIRECT_PAYMENT_MESSAGE_TYPE
import com.sphinx.peel.engine.INVOICE_MESSAGE_TYPE
import com.sphinx.peel.engine.INVOICE_PAYMENT_MESSAGE_TYPE
import com.sphinx.peel.engine.InvoiceRecord
import com.sphinx.peel.engine.PaymentFailure
import com.sphinx.peel.engine.PaymentRecord
import com.sphinx.peel.storage.ContactRow
import com.sphinx.peel.storage.MessageRow
import java.util.Calendar

/// What a payment's row or page says: a string of ours and what goes in it, or a name, note or time as it is.
sealed interface PaymentWords {
    data class Ours(@StringRes val res: Int, val arg: String? = null) : PaymentWords
    data class AsIs(val text: String) : PaymentWords
}

/// The words in the phone's language.
@Composable
internal fun PaymentWords.text(): String = when (this) {
    is PaymentWords.Ours -> if (arg == null) stringResource(res) else stringResource(res, arg)
    is PaymentWords.AsIs -> text
}

/// One row of the Payments list: the server's history joined to what this
/// phone knows about it (the message it came with, the invoice record).
/// Ported from PeelUI's `PaymentItem` (`PaymentItem+Display.swift`), trimmed:
/// no routing fee, no "not arrived" verdict, no paid-attachment or
/// template kinds (`docs/money-parity.md`).
data class PaymentItem(
    val id: String,
    val rhash: String,
    val incoming: Boolean,
    val amountMsat: Long,
    /// Milliseconds since 1970.
    val ts: Long,
    val status: Status,
    val kind: Kind,
    /// The chat it belongs to, when a stored message names one.
    val chat: String?,
    val note: String?,
    val error: String?,
    /// The chat's name (a tribe's, or the contact's alias) and whether it is a tribe.
    val chatName: String? = null,
    val isTribe: Boolean = false,
    /// Who paid or was paid: the contact, or the tribe member. Null when nobody is known.
    val counterpart: String? = null,
    /// The stored message the payment came with, when there is one.
    val message: MessageRow? = null,
) {
    enum class Status { COMPLETE, PENDING, FAILED }

    enum class Kind {
        /// A boost (type 29).
        BOOST,
        /// Sats sent in a direct message (type 5).
        PAYMENT,
        /// A request or an invoice paid (types 2 and 3), or one pasted.
        INVOICE,
        /// A payment with no message of ours: a bare keysend, or the ping a send adds.
        KEYSEND,
        /// Anything else ours in a tribe: what posting it cost.
        MESSAGE_FEE,
    }

    /// The row's name: who, or what it was when nobody is known (iOS `title`).
    val title: PaymentWords
        get() = counterpart?.let { PaymentWords.AsIs(it) } ?: when (kind) {
            Kind.INVOICE -> PaymentWords.Ours(if (incoming) R.string.pay_item_invoice_paid else R.string.pay_item_lightning_invoice)
            Kind.KEYSEND -> PaymentWords.Ours(R.string.pay_item_keysend)
            else -> chatName?.let { PaymentWords.AsIs(it) } ?: PaymentWords.Ours(R.string.pay_someone)
        }

    /// Why a payment of ours failed, when the server said: the list and the detail show its words (`stringRes`), never
    /// [error], the server's own text, which the detail only copies.
    val failure: PaymentFailure?
        get() = if (status == Status.FAILED && !incoming && error != null) PaymentFailure.of(error) else null

    /// The one line under the name (iOS `subtitle`), unless [failure] has words.
    val subtitle: PaymentWords
        get() {
            if (kind == Kind.BOOST) return if (isTribe) inTribe(R.string.pay_item_boost_in_tribe) else PaymentWords.Ours(R.string.pay_item_boost)
            note?.let { return PaymentWords.AsIs(it) }
            return when (kind) {
                Kind.KEYSEND -> PaymentWords.Ours(if (incoming) R.string.pay_item_received_no_chat else R.string.pay_item_sent_no_chat)
                Kind.INVOICE -> PaymentWords.Ours(if (incoming) R.string.pay_item_your_invoice else R.string.pay_item_invoice)
                Kind.PAYMENT, Kind.BOOST -> if (isTribe) inTribe(R.string.pay_item_in_tribe) else PaymentWords.Ours(R.string.pay_payment)
                Kind.MESSAGE_FEE -> inTribe(R.string.pay_item_message_fee_in_tribe)
            }
        }

    /// The two halves of the page's headline (iOS `headline`): "Boost", "Message fee"…
    @get:StringRes
    val headlineWhat: Int
        get() = when (kind) {
            Kind.BOOST -> R.string.pay_item_boost
            Kind.PAYMENT -> R.string.pay_payment
            Kind.INVOICE -> R.string.pay_item_invoice_payment
            Kind.KEYSEND -> R.string.pay_item_keysend
            Kind.MESSAGE_FEE -> R.string.pay_item_message_fee
        }

    /// …and "received", "sent".
    @get:StringRes
    val headlineHow: Int
        get() = when {
            status == Status.PENDING && !incoming -> R.string.pay_item_how_on_its_way
            status == Status.FAILED && incoming -> R.string.pay_item_how_not_received
            else -> if (incoming) R.string.pay_item_how_received else R.string.pay_item_how_sent
        }

    /// Who it was with, under their name in the detail (iOS `context`).
    val context: PaymentWords
        get() = when {
            isTribe -> inTribe(if (counterpart == null) R.string.pay_item_in_tribe else R.string.pay_item_member_of)
            chat != null -> PaymentWords.Ours(R.string.pay_item_contact)
            else -> PaymentWords.Ours(R.string.pay_item_no_contact)
        }

    /// A row's time with what is still to happen: "Pending · 14:22" (iOS `timeWithStatus`).
    fun timeWithStatus(time: String): PaymentWords = when (status) {
        Status.COMPLETE -> PaymentWords.AsIs(time)
        Status.PENDING -> PaymentWords.Ours(if (isToContact) R.string.pay_item_waiting_at else R.string.pay_item_pending_at, time)
        Status.FAILED -> PaymentWords.Ours(if (incoming) R.string.pay_item_not_received_at else R.string.pay_item_failed_at, time)
    }

    private fun inTribe(@StringRes res: Int) = PaymentWords.Ours(res, chatName.orEmpty())

    /// Sats of ours to a contact, which wait for the contact's app to come online.
    val isToContact: Boolean
        get() = !incoming && !isTribe && chat != null && (kind == Kind.PAYMENT || kind == Kind.BOOST)

    /// The message a fee was for (iOS `quoted`, trimmed: no boosted message).
    val quotedMessage: MessageRow?
        get() = if (kind == Kind.MESSAGE_FEE) message else null

    companion object {
        /// The history joined to messages (`messageOf`, by payment hash) and
        /// invoice records, newest first. A send of ours still pending, with
        /// no history row yet, is listed too; a pending record is greyed,
        /// a failed one struck through, neither red.
        fun build(
            history: List<PaymentRecord>,
            invoices: List<InvoiceRecord>,
            contactOf: (String) -> ContactRow? = { null },
            messageOf: (String) -> MessageRow?,
        ): List<PaymentItem> {
            val rows = history.map { p ->
                val message = messageOf(p.rhash)
                val out = invoices.firstOrNull { it.paymentHash == p.rhash && !it.incoming }
                val inv = invoices.firstOrNull { it.paymentHash == p.rhash && it.incoming }
                val chat = message?.chat ?: out?.chat ?: inv?.chat
                val names = namesOf(chat, message, contactOf)
                PaymentItem(
                    id = (if (p.incoming) "in/" else "out/") + p.rhash,
                    rhash = p.rhash,
                    incoming = p.incoming,
                    amountMsat = p.amountMsat,
                    ts = p.ts,
                    status = when {
                        p.failed -> Status.FAILED
                        message?.fromMe == true && message.status == "PENDING" -> Status.PENDING
                        message?.fromMe == true && message.status == "FAILED" -> Status.FAILED
                        else -> Status.COMPLETE
                    },
                    kind = kindOf(message, out ?: inv),
                    chat = chat,
                    note = noteOf(message) ?: (out ?: inv)?.memo?.takeIf { it.isNotEmpty() },
                    error = p.error,
                    chatName = names.chatName, isTribe = names.isTribe, counterpart = names.counterpart, message = message,
                )
            }
            val known = history.map { it.incoming to it.rhash }.toSet()
            val pending = invoices.filter { !it.incoming && it.status != InvoiceRecord.Status.PAID && (false to it.paymentHash) !in known }
                .filter { it.status == InvoiceRecord.Status.PENDING || it.status == InvoiceRecord.Status.UNSETTLED || it.status == InvoiceRecord.Status.FAILED }
                .map {
                    val names = namesOf(it.chat, null, contactOf)
                    PaymentItem(
                        id = "out/" + it.paymentHash, rhash = it.paymentHash, incoming = false, amountMsat = it.amountMsat,
                        ts = it.createdAt,
                        status = if (it.status == InvoiceRecord.Status.FAILED) Status.FAILED else Status.PENDING,
                        kind = Kind.INVOICE, chat = it.chat, note = it.memo.takeIf { m -> m.isNotEmpty() }, error = it.error,
                        chatName = names.chatName, isTribe = names.isTribe, counterpart = names.counterpart,
                    )
                }
            return (rows + pending).sortedByDescending { it.ts }
        }

        private data class Names(val chatName: String?, val isTribe: Boolean, val counterpart: String?)

        /// PeelCore's chat naming: a tribe's name with the member as the
        /// counterpart (the sender of a message not ours); a contact's alias
        /// (or the start of its key) as both.
        private fun namesOf(chat: String?, message: MessageRow?, contactOf: (String) -> ContactRow?): Names {
            if (chat == null) return Names(null, false, null)
            val contact = contactOf(chat)
            if (contact?.isTribe == true) {
                val member = message?.takeIf { !it.fromMe }?.sender
                    ?.let { runCatching { org.json.JSONObject(it).optString("alias") }.getOrNull() }?.takeIf { it.isNotEmpty() }
                return Names(contact.alias?.takeIf { it.isNotEmpty() } ?: chat.take(12), true, member)
            }
            val name = contact?.alias?.takeIf { it.isNotEmpty() } ?: chat.take(12)
            return Names(name, false, name)
        }

        private fun kindOf(message: MessageRow?, invoice: InvoiceRecord?): Kind = when {
            message == null -> if (invoice != null) Kind.INVOICE else Kind.KEYSEND
            message.type == BOOST_MESSAGE_TYPE -> Kind.BOOST
            message.type == DIRECT_PAYMENT_MESSAGE_TYPE -> Kind.PAYMENT
            message.type == INVOICE_MESSAGE_TYPE || message.type == INVOICE_PAYMENT_MESSAGE_TYPE -> Kind.INVOICE
            else -> Kind.MESSAGE_FEE
        }

        /// A payment's own words, never a fee's message shown as a note.
        private fun noteOf(message: MessageRow?): String? {
            if (message == null || message.type == INVOICE_PAYMENT_MESSAGE_TYPE) return null
            if (message.type != BOOST_MESSAGE_TYPE && message.type != DIRECT_PAYMENT_MESSAGE_TYPE &&
                message.type != INVOICE_MESSAGE_TYPE
            ) return null
            return runCatching { org.json.JSONObject(message.body ?: return null).optString("content") }.getOrNull()
                ?.trim()?.takeIf { it.isNotEmpty() }
        }

        /// "Hash…tail" for a long key or hash (iOS `Formatting.shortKey`).
        fun shortKey(key: String): String = if (key.length > 12) "${key.take(6)}…${key.takeLast(4)}" else key

        /// Items by calendar day, in the list's order (newest first): the
        /// start of each day in milliseconds, then its items.
        fun byDay(items: List<PaymentItem>, zone: java.util.TimeZone = java.util.TimeZone.getDefault()): List<Pair<Long, List<PaymentItem>>> {
            val days = mutableListOf<Pair<Long, MutableList<PaymentItem>>>()
            for (item in items) {
                val day = Calendar.getInstance(zone).apply {
                    timeInMillis = item.ts
                    set(Calendar.HOUR_OF_DAY, 0); set(Calendar.MINUTE, 0); set(Calendar.SECOND, 0); set(Calendar.MILLISECOND, 0)
                }.timeInMillis
                if (days.lastOrNull()?.first == day) days.last().second.add(item) else days.add(day to mutableListOf(item))
            }
            return days
        }
    }
}
