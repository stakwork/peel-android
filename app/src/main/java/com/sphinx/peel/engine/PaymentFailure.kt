package com.sphinx.peel.engine

/// Why a payment of ours failed, for the person paying. The server gives the Lightning node's own error
/// (`status: Unknown, message: "Error calling method Pay: RpcError { code: Some(209), …`): it is kept with the payment
/// (`InvoiceRecord.error`, `PaymentRecord.error`) and never shown; the screens show each case's words
/// (`PaymentFailure.stringRes`). PeelCore's `PaymentFailure`.
enum class PaymentFailure {
    /// No route to them, or none that worked in time.
    UNREACHABLE,
    EXPIRED,
    BALANCE_TOO_LOW,
    ALREADY_PAID,

    /// An earlier payment of the same invoice is still open: it may yet pay, so its words never say that nothing was sent.
    IN_PROGRESS,
    OTHER,
    ;

    companion object {
        private val CODE = Regex("""code: some\((\d+)\)""")

        /// Core Lightning's code when the text has one (its common/jsonrpc_errors.h), else what the server says in its own words.
        fun of(error: String?): PaymentFailure {
            val text = error.orEmpty().lowercase()
            fun says(vararg words: String) = words.any { it in text }
            CODE.find(text)?.let {
                return when (it.groupValues[1].toIntOrNull()) {
                    204, 205, 209, 210 -> UNREACHABLE
                    207 -> EXPIRED
                    else -> OTHER
                }
            }
            return when {
                says("insufficient balance", "not enough balance") -> BALANCE_TOO_LOW
                says("already paid") -> ALREADY_PAID
                says("still in progress") -> IN_PROGRESS
                says("invoice expired", "invoice has expired") -> EXPIRED
                says("no route", "find a route", "timed out") -> UNREACHABLE
                else -> OTHER
            }
        }
    }
}
