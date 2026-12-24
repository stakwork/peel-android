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
    fun `a free tribe takes the 1 sat the core needs`() = assertEquals(1_000L, messageAmountMsat(tribe(0)))

    @Test
    fun `a price under 3 sats is sent as is`() = assertEquals(2_000L, messageAmountMsat(tribe(2_000)))

    @Test
    fun `a price under 1 sat is raised to 1 sat`() = assertEquals(1_000L, messageAmountMsat(tribe(500)))

    @Test
    fun `a price above 3 sats adds the escrow`() = assertEquals(15_000L, messageAmountMsat(tribe(10_000, 5_000)))

    @Test
    fun `escrow alone is the price`() = assertEquals(2_000L, messageAmountMsat(tribe(0, 2_000)))

    @Test
    fun `a huge price saturates`() = assertEquals(Long.MAX_VALUE, messageAmountMsat(tribe(Long.MAX_VALUE, 5)))

    @Test
    fun `an unknown tribe is refused, not guessed`() {
        assertThrows(IllegalStateException::class.java) { messageAmountMsat(null) }
    }
}
