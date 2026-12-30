package com.sphinx.peel.engine

import com.sphinx.peel.storage.ContactRow
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Test

/// What a tribe message pays: the tribe's own price plus escrow, nothing more (`messageAmountMsat`).
class TribeMessageAmountTest {
    private fun tribe(price: Long, escrow: Long = 0) = ContactRow(
        pubkey = "02aa", alias = "Club", photoUrl = null, isTribe = true, ready = true,
        pricePerMessageMsat = price, escrowMsat = escrow,
    )

    @Test
    fun `a free tribe costs 0`() = assertEquals(0L, messageAmountMsat(tribe(0)))

    @Test
    fun `a price under 3 sats is sent as is`() = assertEquals(2_000L, messageAmountMsat(tribe(2_000)))

    @Test
    fun `a price under 1 sat is sent as is with no floor`() = assertEquals(500L, messageAmountMsat(tribe(500)))

    @Test
    fun `negative prices clamp to 0`() = assertEquals(0L, messageAmountMsat(tribe(-100, -50)))

    @Test
    fun `a price above 3 sats adds the escrow`() = assertEquals(15_000L, messageAmountMsat(tribe(10_000, 5_000)))

    @Test
    fun `escrow alone is the price`() = assertEquals(2_000L, messageAmountMsat(tribe(0, 2_000)))

    @Test
    fun `a huge price saturates`() = assertEquals(Long.MAX_VALUE, messageAmountMsat(tribe(Long.MAX_VALUE, 5)))

    @Test
    fun `the tribe owner pays 0 even in a paid tribe`() {
        assertEquals(0L, messageAmountMsat(tribe(10_000, 5_000), isOwner = true))
        assertEquals(0L, messageAmountMsat(tribe(0, 2_000), isOwner = true))
        assertEquals(0L, messageAmountMsat(tribe(0, 0), isOwner = true))
    }

    @Test
    fun `an unknown tribe is refused, not guessed`() {
        assertThrows(IllegalStateException::class.java) { messageAmountMsat(null) }
        assertThrows(IllegalStateException::class.java) { messageAmountMsat(null, isOwner = true) }
    }
}
