package com.sphinx.peel.storage

import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class StorageTribeMembershipTest {
    private fun open(account: String = "tribe-membership-${System.nanoTime()}") =
        Storage(ApplicationProvider.getApplicationContext(), account = account)

    @Test
    fun `left tribes are excluded from conversations and mentions but retained in tribes()`() {
        val storage = open()
        storage.upsertContact("02active", null, null, isTribe = true, ready = true)
        storage.updateTribeInfo("02active", "Active Tribe", null)
        storage.upsertContact("02left", null, null, isTribe = true, ready = true)
        storage.updateTribeInfo("02left", "Left Tribe", null)
        storage.updateTribeMembership("02left", left = true, status = TribeStatus.DELETED)
        storage.upsertContact("02alice", "Alice", null, isTribe = false, ready = true)

        storage.insertMessages(
            listOf(
                MessageRow(uuid = "m1", serverIndex = 1, type = 0, chat = "02active", fromMe = false, sender = null, body = """{"content":"hey @Me"}""", msat = null, timestamp = 100, tag = null, paymentHash = null),
                MessageRow(uuid = "m2", serverIndex = 2, type = 0, chat = "02left", fromMe = false, sender = null, body = """{"content":"hey @Me"}""", msat = null, timestamp = 200, tag = null, paymentHash = null),
            ),
        )

        val chats = storage.conversations().map { it.chat }
        assertTrue("02active" in chats)
        assertTrue("02alice" in chats)
        assertFalse("02left" in chats)

        val mentionedChats = storage.mentions("Me").map { it.chat }
        assertEquals(listOf("02active"), mentionedChats)

        val allTribes = storage.tribes()
        assertEquals(setOf("02active", "02left"), allTribes.keys)
        assertFalse(allTribes["02active"]!!.left)
        assertEquals(TribeStatus.ACTIVE, allTribes["02active"]!!.tribeStatus)
        assertTrue(allTribes["02left"]!!.left)
        assertEquals(TribeStatus.DELETED, allTribes["02left"]!!.tribeStatus)
    }

    @Test
    fun `tribe membership survives upsertContact, updateTribeInfo, and reopen`() {
        val account = "tribe-persist-${System.nanoTime()}"
        val first = open(account)
        first.upsertContact("02t", null, null, isTribe = true, ready = true)
        first.updateTribeMembership("02t", left = true, status = TribeStatus.REMOVED)
        first.upsertContact("02t", null, null, isTribe = true, ready = true)
        first.updateTribeInfo("02t", "Renamed", null)
        first.close()

        val reopened = open(account)
        val row = reopened.contact("02t")!!
        assertTrue(row.left)
        assertEquals(TribeStatus.REMOVED, row.tribeStatus)
        assertEquals("Renamed", row.alias)
    }

    @Test
    fun `insertMessages commits tribeUpdates atomically`() {
        val storage = open()
        storage.insertMessages(
            rows = listOf(
                MessageRow(uuid = "l1", serverIndex = 5, type = 15, chat = "02t", fromMe = true, sender = null, body = null, msat = null, timestamp = 100, tag = "tag-leave", paymentHash = null),
            ),
            contacts = listOf(ContactRow("02t", null, null, isTribe = true, ready = true)),
            tribeUpdates = listOf(TribeMembershipUpdate("02t", left = true, status = TribeStatus.ACTIVE)),
        )

        val tribe = storage.contact("02t")!!
        assertTrue(tribe.left)
        assertTrue(storage.conversations().none { it.chat == "02t" })
    }

    @Test
    fun `holdsTag detects replayed tags and allows exact same delivery`() {
        val storage = open()
        storage.insertMessages(
            listOf(
                MessageRow(uuid = "u1", serverIndex = 10, type = 15, chat = "02t", fromMe = true, sender = null, body = null, msat = null, timestamp = 100, tag = "tag-1", paymentHash = null),
            ),
        )

        assertFalse(storage.holdsTag("tag-1", uuid = "u1", serverIndex = 10, originalUuid = null, chat = "02t", type = 15, content = null))
        assertTrue(storage.holdsTag("tag-1", uuid = "u2", serverIndex = 11, originalUuid = null, chat = "02t", type = 15, content = null))
        assertFalse(storage.holdsTag("tag-other", uuid = "u2", serverIndex = 11, originalUuid = null, chat = "02t", type = 15, content = null))
    }

    @Test
    fun `echoedTribeAliases returns distinct aliases echoed on own tribe messages`() {
        val storage = open()
        storage.upsertContact("02t", null, null, isTribe = true, ready = true)
        storage.insertMessages(
            listOf(
                MessageRow(uuid = "m1", serverIndex = 1, type = 0, chat = "02t", fromMe = true, sender = """{"alias":"Me_2"}""", body = """{"content":"a"}""", msat = null, timestamp = 100, tag = null, paymentHash = null),
                MessageRow(uuid = "m2", serverIndex = 2, type = 0, chat = "02t", fromMe = false, sender = """{"alias":"Other"}""", body = """{"content":"b"}""", msat = null, timestamp = 200, tag = null, paymentHash = null),
            ),
        )

        assertEquals(mapOf("02t" to setOf("Me_2")), storage.echoedTribeAliases())
    }
}
