package com.sphinx.peel.storage

import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.json.JSONObject
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/// A tribe that moved to a new key (stakwork/sphinx `docs/lsp-key-migration.md` item 5): the core
/// reports the move, and everything filed under the old key is filed under the new one.
@RunWith(RobolectricTestRunner::class)
class TribeMoveStorageTest {
    private fun newStorage() = Storage(ApplicationProvider.getApplicationContext(), account = "test-${System.nanoTime()}")
    private val old = "02e493dbf1c10d80f3581e4904930b1404cc6c13900ee0758474fa94abe8c4cd13"
    private val new = "022f8bde4d1a07209355b4a7250a5c5128e88b84bddc619ab7cba8d569b240efe4"
    private fun row(n: Int, chat: String) = MessageRow(
        uuid = "$n", serverIndex = n.toLong(), type = 0, chat = chat, fromMe = false, sender = null, body = "hi $n",
        msat = null, timestamp = n * 100L, tag = null, paymentHash = null,
    )

    @Test
    fun `a moved tribe takes its chat, reads, mute and settings with it`() {
        val storage = newStorage()
        storage.upsertContact(old, null, null, isTribe = true, ready = true)
        storage.updateTribeInfo(old, "Club", null, 0, 0, pin = null)
        storage.insertMessages(listOf(row(1, old), row(2, old), row(3, "bob")))
        storage.setRead(old, 2, pending = false)
        storage.setMute(old, 1)
        storage.setChatTimeZone(old, Storage.ChatTimeZone(enabled = false, identifier = "Europe/Paris"))
        storage.apply(
            Storage.Commit(
                settings = mapOf(
                    Setting.TRIBE_PRIVACY to """{"$old":true,"bob":false}""",
                    Setting.TRIBE_IDENTITIES to """{"$old":{"a":"Ann"}}""",
                    Setting.CHAT_TIME_ZONES to """{"$old":{"on":false}}""",
                    Setting.OWNED_TRIBES to "aa,$old",
                ),
            ),
        )

        storage.refileChat(old, new)

        assertEquals(listOf("1", "2"), storage.messages(new).map { it.uuid })
        assertTrue(storage.messages(old).isEmpty())
        assertEquals(listOf("3"), storage.messages("bob").map { it.uuid })
        assertEquals("Club", storage.contact(new)?.alias)
        assertTrue(storage.contact(new)?.isTribe == true)
        assertNull(storage.contact(old))
        assertEquals(2L, storage.lastRead(new))
        assertEquals(1, storage.muteLevel(new))
        assertNull(storage.lastRead(old))
        assertEquals("Europe/Paris", storage.chatTimeZone(new)?.identifier)
        assertNull(storage.chatTimeZone(old))
        val privacy = JSONObject(storage.value(Setting.TRIBE_PRIVACY)!!)
        assertTrue(privacy.getBoolean(new) && !privacy.getBoolean("bob") && !privacy.has(old))
        assertEquals("Ann", JSONObject(storage.value(Setting.TRIBE_IDENTITIES)!!).getJSONObject(new).getString("a"))
        val zones = JSONObject(storage.value(Setting.CHAT_TIME_ZONES)!!)
        assertTrue(zones.has(new) && !zones.has(old))
        assertEquals("aa,$new", storage.value(Setting.OWNED_TRIBES))
    }

    /// A row the new key already has gives way to the old one, which holds what the person set; a
    /// move filed already changes nothing (each start files again what the core says moved).
    @Test
    fun `the old key's rows win, and filing again changes nothing`() {
        val storage = newStorage()
        storage.upsertContact(old, null, null, isTribe = true, ready = true)
        storage.updateTribeInfo(old, "Club", null, 0, 0, pin = null)
        storage.upsertContact(new, null, null, isTribe = true, ready = false)
        storage.insertMessages(listOf(row(1, old)))
        storage.setMute(old, 2)
        storage.setMute(new, 0)

        storage.refileChat(old, new)
        storage.refileChat(old, new)

        assertEquals("Club", storage.contact(new)?.alias)
        assertEquals(2, storage.muteLevel(new))
        assertEquals(listOf("1"), storage.messages(new).map { it.uuid })
        assertNull(storage.contact(old))
    }
}
