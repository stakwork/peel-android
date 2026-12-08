package com.sphinx.peel.ui.you

import androidx.annotation.StringRes
import com.sphinx.peel.R

/// Pure helpers behind Profile's pickers, kept free of Compose so they can
/// be unit-tested on the JVM.
object YouOptions {
    /// What "Your contact info" shows as a QR and copies: the stored
    /// `<pubkey>_<lsp_pubkey>_<scid>`, trimmed. Null when it isn't there yet,
    /// or isn't all three parts (a bare pubkey is refused when adding a contact).
    fun contactInfoToShare(stored: String?): String? {
        val text = stored?.trim()?.takeIf { it.isNotEmpty() } ?: return null
        return text.takeIf { com.sphinx.peel.engine.PaymentRules.contactInfoParts(it) != null }
    }

    /// One entry in a Profile picker: what is stored and the string resource shown.
    data class Choice<T>(val value: T, @StringRes val labelRes: Int)

    /// Whole sats with '.' between thousands, as the iOS app shows them
    /// ("5.179", "1.000").
    fun groupedSats(sats: Long): String {
        val digits = Math.abs(sats).toString()
        val grouped = digits.reversed().chunked(3).joinToString(".").reversed()
        return if (sats < 0) "-$grouped" else grouped
    }

    /// "Ask for the PIN" (PeelCore's `PINTimeout`): the stored string is
    /// hours away, or "never".
    const val PIN_TIMEOUT_NEVER = "never"
    val pinTimeouts: List<Choice<String>> = listOf(
        Choice("0", R.string.misc_you_pin_opt_every_time),
        Choice("1", R.string.misc_you_pin_1h),
        Choice("4", R.string.misc_you_pin_4h),
        Choice("12", R.string.misc_you_pin_12h),
        Choice("24", R.string.misc_you_pin_24h),
        Choice(PIN_TIMEOUT_NEVER, R.string.misc_you_pin_never),
    )

    /// Unset reads as a day, the iOS default.
    fun pinTimeoutOf(stored: String?): String =
        stored?.takeIf { s -> pinTimeouts.any { it.value == s } } ?: "24"

    /// "Confirm payments" (PeelCore's `paymentConfirmationMsat`).
    const val PAYMENT_CONFIRMATION_DEFAULT_MSAT = 100_000L
    val paymentConfirmations: List<Choice<Long>> = listOf(
        Choice(0L, R.string.misc_always),
        Choice(100_000L, R.string.misc_you_over_100),
        Choice(1_000_000L, R.string.misc_you_over_1000),
        Choice(10_000_000L, R.string.misc_you_over_10000),
    )

    /// Unset (or an unknown value) reads as the iOS default, over 100 sats.
    fun paymentConfirmationOf(stored: String?): Long =
        stored?.toLongOrNull()?.takeIf { m -> paymentConfirmations.any { it.value == m } }
            ?: PAYMENT_CONFIRMATION_DEFAULT_MSAT

    /// The boost presets, in sats.
    val boostPresets: List<Long> = listOf(10, 50, 100, 500, 1000)

    /// A custom boost amount: a whole number of sats, more than zero.
    fun parseBoostSats(text: String): Long? = text.toLongOrNull()?.takeIf { it > 0 }
}
