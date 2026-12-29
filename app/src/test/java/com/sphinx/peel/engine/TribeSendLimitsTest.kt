package com.sphinx.peel.engine

import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Test

/// What a tribe message may cost before anything of it is kept or goes out (stakwork/peel#817): a longer message goes in
/// parts that each pay the tribe's whole price, so its whole cost is what is held.
class TribeSendLimitsTest {
    /// A live share's agreed price holds: the same price goes, a raise is refused.
    @Test fun `a share pays no more than was agreed`() {
        TribeSendLimits.check(parts = 1, eachMsat = 3_000, priceAtMost = 3_000, inOnePart = true, spendableMsat = 100_000)
        assertThrows(TribePriceRose::class.java) {
            TribeSendLimits.check(parts = 1, eachMsat = 5_000, priceAtMost = 3_000, inOnePart = true, spendableMsat = 100_000)
        }
    }

    /// Counted on all of a message's parts: a price agreed for one does not cover four.
    @Test fun `the whole message is held not one part`() {
        assertThrows(TribePriceRose::class.java) {
            TribeSendLimits.check(parts = 4, eachMsat = 3_000, priceAtMost = 3_000, inOnePart = false, spendableMsat = 100_000)
        }
        TribeSendLimits.check(parts = 4, eachMsat = 3_000, priceAtMost = 12_000, inOnePart = false, spendableMsat = 100_000)
        assertEquals(Long.MAX_VALUE, TribeSendLimits.total(4, Long.MAX_VALUE / 2))
    }

    /// What must go in one part and would not is sent back to be made shorter.
    @Test fun `one part is one part`() {
        assertThrows(TooLongForOnePart::class.java) {
            TribeSendLimits.check(parts = 2, eachMsat = 3_000, priceAtMost = 10_000, inOnePart = true, spendableMsat = 100_000)
        }
    }

    /// A message in parts goes only when the balance covers them all; one part is the server's to judge, as before.
    @Test fun `a message in parts the balance does not cover is refused`() {
        assertThrows(PaymentRefused::class.java) {
            TribeSendLimits.check(parts = 3, eachMsat = 3_000, priceAtMost = null, inOnePart = false, spendableMsat = 8_000)
        }
        TribeSendLimits.check(parts = 3, eachMsat = 3_000, priceAtMost = null, inOnePart = false, spendableMsat = 9_000)
        TribeSendLimits.check(parts = 1, eachMsat = 3_000, priceAtMost = null, inOnePart = false, spendableMsat = 1_000)
        TribeSendLimits.check(parts = 3, eachMsat = 3_000, priceAtMost = null, inOnePart = false, spendableMsat = null)
    }
}
