package com.sphinx.peel.ui.payments

import com.sphinx.peel.R
import com.sphinx.peel.engine.InvoiceRecord
import com.sphinx.peel.engine.PaymentFailure
import com.sphinx.peel.engine.PaymentRecord
import com.sphinx.peel.storage.MessageRow
import java.util.Locale
import java.util.TimeZone
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class PaymentItemsTest {
    private val a = "abababababababababababababababababababababababababababababababab"
    private val b = "cd".repeat(32)

    private fun message(type: Int, fromMe: Boolean, body: String, status: String? = null) =
        MessageRow("u", 1, type, "chat1", fromMe, null, body, 1, 1, "t", null, status = status)

    private fun ours(res: Int, arg: String? = null) = PaymentWords.Ours(res, arg)
    private fun asIs(text: String) = PaymentWords.AsIs(text)

    @Test
    fun `a history row is joined to its message for kind, chat and note`() {
        val items = PaymentItem.build(
            listOf(PaymentRecord(a, 2_000, 5_000, false, null, false, null)),
            emptyList(),
        ) { message(5, true, "{\"content\":\"thanks\"}") }
        assertEquals(1, items.size)
        assertEquals(PaymentItem.Kind.PAYMENT, items[0].kind)
        assertEquals("chat1", items[0].chat)
        assertEquals("thanks", items[0].note)
        assertEquals(PaymentItem.Status.COMPLETE, items[0].status)
    }

    @Test
    fun `a bare keysend has no chat, a fee is not shown as a note, a failed row is failed`() {
        val bare = PaymentItem.build(listOf(PaymentRecord(a, 1, 1, true, 2, false, null)), emptyList()) { null }.single()
        assertEquals(PaymentItem.Kind.KEYSEND, bare.kind)
        assertNull(bare.chat)

        val fee = PaymentItem.build(listOf(PaymentRecord(a, 1, 3_000, false, null, false, null)), emptyList()) {
            message(0, true, "{\"content\":\"hello tribe\"}")
        }.single()
        assertEquals(PaymentItem.Kind.MESSAGE_FEE, fee.kind)
        assertNull(fee.note)

        val failed = PaymentItem.build(listOf(PaymentRecord(a, 1, 1, false, null, false, "no route")), emptyList()) { null }.single()
        assertEquals(PaymentItem.Status.FAILED, failed.status)
    }

    @Test
    fun `a failure of ours has a reason, and its row never the server's own text`() {
        val raw = "status: Unknown, message: \"Error calling method Pay: RpcError { code: Some(209) }\""
        fun row(incoming: Boolean, error: String?) =
            PaymentItem.build(listOf(PaymentRecord(a, 1, 1, incoming, null, false, error)), emptyList()) { null }.single()
        val failed = row(false, raw)
        assertEquals(PaymentFailure.UNREACHABLE, failed.failure)
        assertEquals(raw, failed.error)
        assertEquals(ours(R.string.pay_item_sent_no_chat), failed.subtitle)
        assertNull(row(false, null).failure)
        assertNull(row(true, raw).failure)
        assertEquals(ours(R.string.pay_item_received_no_chat), row(true, raw).subtitle)
    }

    @Test
    fun `a payment of ours still pending is listed before the history has it, newest first`() {
        val pending = InvoiceRecord(b, false, "lnbc1", 9_000, "tea", "02aa", 5_000, null, InvoiceRecord.Status.PENDING, tag = "t")
        val items = PaymentItem.build(listOf(PaymentRecord(a, 1_000, 1, true, 2, false, null)), listOf(pending)) { null }
        assertEquals(listOf("out/$b", "in/$a"), items.map { it.id })
        assertEquals(PaymentItem.Status.PENDING, items[0].status)
        assertEquals("tea", items[0].note)
    }

    @Test
    fun `a sent message still going out reads pending`() {
        val item = PaymentItem.build(listOf(PaymentRecord(a, 1, 1, false, null, false, null)), emptyList()) {
            message(5, true, "{}", status = "PENDING")
        }.single()
        assertEquals(PaymentItem.Status.PENDING, item.status)
    }

    @Test
    fun `items group by calendar day in order`() {
        val utc = TimeZone.getTimeZone("UTC")
        val day = 86_400_000L
        val items = listOf(3 * day + 5, 3 * day + 1, 2 * day + 9).mapIndexed { i, ts ->
            PaymentItem("i$i", a, true, 1, ts, PaymentItem.Status.COMPLETE, PaymentItem.Kind.KEYSEND, null, null, null)
        }
        val days = PaymentItem.byDay(items, utc)
        assertEquals(listOf(3 * day, 2 * day), days.map { it.first })
        assertEquals(listOf(2, 1), days.map { it.second.size })
    }

    @Test
    fun `display words follow the iPhone`() {
        val tribe = com.sphinx.peel.storage.ContactRow("chat1", "Sphinx & Stak", null, true, true)
        val fee = PaymentItem.build(listOf(PaymentRecord(a, 1, 3_000, false, null, false, null)), emptyList(), { tribe }, { message(0, true, "{}") }).single()
        assertEquals(asIs("Sphinx & Stak"), fee.title)
        assertEquals(ours(R.string.pay_item_message_fee_in_tribe, "Sphinx & Stak"), fee.subtitle)
        assertEquals(R.string.pay_item_message_fee to R.string.pay_item_how_sent, fee.headlineWhat to fee.headlineHow)
        assertEquals(ours(R.string.pay_item_in_tribe, "Sphinx & Stak"), fee.context)
        val bare = PaymentItem.build(listOf(PaymentRecord(a, 1, 3_000, false, null, false, null)), emptyList()) { null }.single()
        assertEquals(ours(R.string.pay_item_keysend), bare.title)
        assertEquals(ours(R.string.pay_item_sent_no_chat), bare.subtitle)
        assertEquals(ours(R.string.pay_item_no_contact), bare.context)
        assertEquals("62c22a\u2026" + "27d6", PaymentItem.shortKey("62c22a" + "0".repeat(52) + "27d6"))
    }

    @Test
    fun `a boost, a member and a note say whose they are`() {
        fun item(kind: PaymentItem.Kind, incoming: Boolean = true, counterpart: String? = null, note: String? = null, tribe: Boolean = true) =
            PaymentItem("i", a, incoming, 1, 1, PaymentItem.Status.COMPLETE, kind, "chat1", note, null, "tea", tribe, counterpart)
        val boost = item(PaymentItem.Kind.BOOST, counterpart = "Ann", note = "a note a boost never shows")
        assertEquals(asIs("Ann"), boost.title)
        assertEquals(ours(R.string.pay_item_boost_in_tribe, "tea"), boost.subtitle)
        assertEquals(ours(R.string.pay_item_member_of, "tea"), boost.context)
        assertEquals(ours(R.string.pay_item_boost), item(PaymentItem.Kind.BOOST, tribe = false).subtitle)
        assertEquals(asIs("thanks"), item(PaymentItem.Kind.PAYMENT, note = "thanks").subtitle)
        assertEquals(ours(R.string.pay_payment), item(PaymentItem.Kind.PAYMENT, tribe = false).subtitle)
        assertEquals(ours(R.string.pay_item_contact), item(PaymentItem.Kind.PAYMENT, tribe = false).context)
        assertEquals(ours(R.string.pay_item_invoice_paid), item(PaymentItem.Kind.INVOICE).title)
        assertEquals(ours(R.string.pay_item_lightning_invoice), item(PaymentItem.Kind.INVOICE, incoming = false).title)
        assertEquals(ours(R.string.pay_someone), item(PaymentItem.Kind.PAYMENT).copy(chatName = null).title)
    }

    @Test
    fun `what is still to happen goes with the time and the headline`() {
        fun item(status: PaymentItem.Status, incoming: Boolean, chat: String? = null) =
            PaymentItem("i", a, incoming, 1, 1, status, PaymentItem.Kind.PAYMENT, chat, null, null)
        val done = item(PaymentItem.Status.COMPLETE, true)
        assertEquals(asIs("14:22"), done.timeWithStatus("14:22"))
        assertEquals(R.string.pay_item_how_received, done.headlineHow)
        val pending = item(PaymentItem.Status.PENDING, false)
        assertEquals(ours(R.string.pay_item_pending_at, "14:22"), pending.timeWithStatus("14:22"))
        assertEquals(R.string.pay_item_how_on_its_way, pending.headlineHow)
        assertEquals(ours(R.string.pay_item_waiting_at, "14:22"), item(PaymentItem.Status.PENDING, false, chat = "chat1").timeWithStatus("14:22"))
        assertEquals(ours(R.string.pay_item_failed_at, "14:22"), item(PaymentItem.Status.FAILED, false).timeWithStatus("14:22"))
        val lost = item(PaymentItem.Status.FAILED, true)
        assertEquals(ours(R.string.pay_item_not_received_at, "14:22"), lost.timeWithStatus("14:22"))
        assertEquals(R.string.pay_item_how_not_received, lost.headlineHow)
    }

    @Test
    fun `a date is written the language's own way`() {
        val utc = TimeZone.getTimeZone("UTC")
        val ts = 1_798_021_292_000 // 2026-12-23 10:21:32 UTC
        fun date(tag: String, is24Hour: Boolean = true) = moment(ts, is24Hour, Locale.forLanguageTag(tag), utc)
        assertEquals("miércoles, 23 de diciembre de 2026, 10:21:32", date("es"))
        assertTrue(date("de"), date("de").startsWith("Mittwoch, 23. Dezember 2026") && date("de").endsWith("10:21:32"))
        assertEquals("2026年12月23日星期三 10:21:32", date("zh-Hans"))
        assertTrue(date("en-US", is24Hour = false), date("en-US", is24Hour = false).startsWith("Wednesday, December 23, 2026"))
        assertTrue(date("en-US", is24Hour = false), date("en-US", is24Hour = false).endsWith("AM"))
        assertEquals("miércoles, 23 de diciembre", localized(ts, "EEEEdMMMM", Locale.forLanguageTag("es"), utc))
    }
}
