package com.sphinx.peel.ui.payments

import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.test.core.app.ApplicationProvider
import com.sphinx.peel.engine.InvoiceRecord
import com.sphinx.peel.storage.Storage
import com.sphinx.peel.ui.theme.PeelTheme
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/// A payment's page in the phone's language, drawn under Robolectric (docs/phases/43-test-coverage.md).
@RunWith(RobolectricTestRunner::class)
class PaymentDetailUiTest {
    @get:Rule val rule = createComposeRule()

    private val hash = "ab".repeat(32)

    @Test @Config(qualifiers = "es") fun `an invoice paid reads in Spanish`() {
        val storage = Storage(ApplicationProvider.getApplicationContext(), account = "detail-${System.nanoTime()}")
        storage.saveInvoice(
            InvoiceRecord(hash, false, "lnbc1", 12_000, "", "02aa", 1_798_021_292_000, null, InvoiceRecord.Status.PENDING, tag = "t"),
        )
        rule.setContent { PeelTheme { PaymentDetailScreen(storage, "out/$hash", onBack = {}, onOpenChat = {}) } }
        rule.onNodeWithText("Pago de factura en camino").assertExists()
        rule.onNodeWithText("Factura Lightning").assertExists()
        rule.onNodeWithText("Sin relación con un contacto").assertExists()
        rule.onNodeWithText("de diciembre de 2026", substring = true).assertExists()
    }
}
