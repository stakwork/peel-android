package com.sphinx.peel.engine

import com.sphinx.peel.storage.ContactRow
import org.junit.Assert.assertEquals
import org.junit.Test

/// Which tribes each connection asks the registry about (`Engine.refreshTribes`). A tribe that moved
/// to a new key is found only by asking: once its old key stops sending the move's notice, the
/// registry's answer for that key is the one way an app updated late learns of the move.
class TribeRefreshTest {
    private fun tribe(pubkey: String, alias: String?, ready: Boolean = true, left: Boolean = false) =
        ContactRow(pubkey = pubkey, alias = alias, photoUrl = null, isTribe = true, ready = ready, left = left)

    @Test
    fun `every joined tribe is asked about, named or not`() {
        val tribes = listOf(tribe("02aa", "Club"), tribe("02bb", null), tribe("02cc", " "))
        assertEquals(listOf("02aa", "02bb", "02cc"), tribesToRefresh(tribes))
    }

    @Test
    fun `a tribe left, not yet ready, or a person is not`() {
        val rows = listOf(
            tribe("02aa", "Left", left = true),
            tribe("02bb", "Pending", ready = false),
            ContactRow(pubkey = "02cc", alias = "Ann", photoUrl = null, isTribe = false, ready = true),
            tribe("02dd", "Club"),
        )
        assertEquals(listOf("02dd"), tribesToRefresh(rows))
    }
}
