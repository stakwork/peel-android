package com.sphinx.peel.engine

import org.junit.Assert.assertEquals
import org.junit.Test

/// What a server's reason for a failed payment says to the person paying (PeelCore's `PaymentFailureTests`).
class PaymentFailureTest {
    private fun rpc(code: Int, message: String) =
        "status: Unknown, message: \"Error calling method Pay: RpcError { code: Some($code), message: \\\"$message\\\", data: None }\""

    @Test fun `a node's error is read by its code`() {
        // The mixer's words for a refused Lightning payment.
        val timedOut = rpc(209, "Timed out after after 12 attempts. We got temporary_channel_failure for 700000x1x0/0, assuming it can't carry 1000000msat")
        assertEquals(PaymentFailure.UNREACHABLE, PaymentFailure.of(timedOut))
        assertEquals(PaymentFailure.UNREACHABLE, PaymentFailure.of(rpc(204, "failed: WIRE_TEMPORARY_CHANNEL_FAILURE (reply from remote)")))
        assertEquals(PaymentFailure.UNREACHABLE, PaymentFailure.of(rpc(205, "Could not find a route")))
        assertEquals(PaymentFailure.UNREACHABLE, PaymentFailure.of(rpc(210, "Timed out")))
        assertEquals(PaymentFailure.EXPIRED, PaymentFailure.of(rpc(207, "Invoice expired")))
        // Refused by whoever is paid; and the node's own shortage of sats, which is not the person's balance.
        assertEquals(PaymentFailure.OTHER, PaymentFailure.of(rpc(203, "Destination said it doesn't know invoice")))
        assertEquals(PaymentFailure.OTHER, PaymentFailure.of(rpc(301, "Insufficient funds")))
    }

    @Test fun `with no code it is read by the server's words`() {
        assertEquals(PaymentFailure.UNREACHABLE, PaymentFailure.of("no route"))
        assertEquals(PaymentFailure.EXPIRED, PaymentFailure.of("Invoice expired"))
        assertEquals(PaymentFailure.BALANCE_TOO_LOW, PaymentFailure.of("insufficient balance"))
        assertEquals(PaymentFailure.BALANCE_TOO_LOW, PaymentFailure.of("not enough balance"))
        assertEquals(PaymentFailure.ALREADY_PAID, PaymentFailure.of("invoice already paid"))
        assertEquals(PaymentFailure.IN_PROGRESS, PaymentFailure.of("a payment of this invoice is still in progress"))
    }

    @Test fun `anything else only says that it failed`() {
        for (error in listOf(null, "", "failed", "not connected")) assertEquals(PaymentFailure.OTHER, PaymentFailure.of(error))
    }
}
