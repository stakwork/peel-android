package com.sphinx.peel.storage

import androidx.test.core.app.ApplicationProvider
import com.sphinx.peel.engine.ContactLink
import com.sphinx.peel.engine.DefaultTransport
import com.sphinx.peel.engine.MessageQuery
import com.sphinx.peel.engine.MessageTransport
import com.sphinx.peel.engine.PreferencesFile
import com.sphinx.peel.engine.SignalAttachmentRef
import com.sphinx.peel.engine.SignalChatId
import com.sphinx.peel.engine.SignalLinksSync
import com.sphinx.peel.engine.SignalReaction
import com.sphinx.peel.engine.SignalSticker
import com.sphinx.peel.engine.SyncedSignalLink
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class SignalStorageTest {
    private val sphinxKey = "02" + "bb".repeat(32)
    private val signalDm = SignalChatId.dm("aaaaaaaa-bbbb-cccc-dddd-eeeeeeeeeeee")
    private val signalGroup = SignalChatId.group("Z3JvdXAx")

    private fun newStorage() = Storage(ApplicationProvider.getApplicationContext(), account = "signal-test-${System.nanoTime()}")

    private fun seedSphinxContact(storage: Storage, pubkey: String = sphinxKey, alias: String = "Alice") {
        storage.apply(
            Storage.Commit(
                contacts = listOf(ContactRow(pubkey = pubkey, alias = alias, photoUrl = null, isTribe = false, ready = true, addedAt = 1_000L)),
            ),
        )
    }

    private fun seedSphinxMessage(
        storage: Storage,
        uuid: String,
        serverIndex: Long,
        content: String,
        timestamp: Long,
        fromMe: Boolean = false,
    ) {
        storage.apply(
            Storage.Commit(
                messages = listOf(
                    MessageRow(
                        uuid = uuid,
                        serverIndex = serverIndex,
                        type = 0,
                        chat = sphinxKey,
                        fromMe = fromMe,
                        sender = null,
                        body = """{"content":"$content"}""",
                        msat = null,
                        timestamp = timestamp,
                        tag = null,
                        paymentHash = null,
                    ),
                ),
            ),
        )
    }

    private fun seedSignalMessage(
        storage: Storage,
        chatId: String = signalDm,
        seq: Long,
        timestamp: Long,
        text: String,
        fromMe: Boolean = false,
        attachments: List<SignalAttachmentRef> = emptyList(),
        sticker: SignalSticker? = null,
    ): Long = storage.upsertSignalMessage(
        MessageRow(
            uuid = "signal:$chatId:$timestamp",
            serverIndex = seq,
            type = if (attachments.isNotEmpty()) 6 else 0,
            chat = chatId,
            fromMe = fromMe,
            sender = if (fromMe) "me" else "alice-aci",
            body = """{"content":"$text"}""",
            msat = null,
            timestamp = timestamp,
            tag = null,
            paymentHash = null,
            transport = MessageTransport.SIGNAL.raw,
            stickerJson = sticker?.encode(),
            signalAttachmentsJson = SignalAttachmentRef.encodeList(attachments),
            signalTimestamp = timestamp,
        ),
    )

    @Test
    fun `sphinx isolation excludes signal rows from server index and read queries`() {
        val storage = newStorage()
        seedSphinxContact(storage)
        seedSphinxMessage(storage, uuid = "sp-1", serverIndex = 10L, content = "sphinx hi", timestamp = 1_000L)

        storage.upsertSignalContact(signalDm, "Alice Signal", isGroup = false, addedAt = 1_000L)
        seedSignalMessage(storage, seq = 999L, timestamp = 2_000L, text = "signal hi")

        // Sphinx maxServerIndex must NOT see Signal's seq=999.
        assertEquals(10L, storage.maxServerIndex())
        assertEquals(10L, storage.highestServerIndex(sphinxKey))
        assertNull(storage.highestServerIndex(signalDm))
        assertEquals(listOf(10L), storage.serverIndexes(sphinxKey, listOf(0)))
        assertTrue(storage.serverIndexes(signalDm, listOf(0)).isEmpty())

        // Sphinx server read/mute sync ignores Signal chats.
        storage.applyServerReads(mapOf(sphinxKey to 10L, signalDm to 999L))
        assertEquals(10L, storage.lastRead(sphinxKey))
        assertNull(storage.lastRead(signalDm))

        storage.applyServerMutes(mapOf(sphinxKey to 2, signalDm to 2))
        assertEquals(2, storage.muteLevel(sphinxKey))
        assertEquals(0, storage.muteLevel(signalDm))
    }

    @Test
    fun `merged contact folds conversations, combines unread counts, and merges timelines chronologically`() {
        val storage = newStorage()
        seedSphinxContact(storage, alias = "Alice")
        storage.upsertSignalContact(signalDm, "Alice on Signal", isGroup = false, addedAt = 1_000L)
        storage.upsertSignalContact(signalGroup, "Family Group", isGroup = true, addedAt = 1_000L)

        seedSphinxMessage(storage, uuid = "sp-1", serverIndex = 1L, content = "first on sphinx", timestamp = 1_000L)
        seedSignalMessage(storage, seq = 1L, timestamp = 2_000L, text = "second on signal")
        seedSphinxMessage(storage, uuid = "sp-2", serverIndex = 2L, content = "third on sphinx", timestamp = 3_000L)
        seedSignalMessage(storage, seq = 2L, timestamp = 4_000L, text = "fourth on signal")

        // Before merge: 3 separate conversations (Sphinx Alice, Signal Alice, Signal Group).
        val unmerged = storage.conversations()
        assertEquals(3, unmerged.size)
        assertTrue(unmerged.first { it.chat == signalDm }.isSignalOnly)
        assertTrue(unmerged.first { it.chat == signalGroup }.isSignalOnly)

        // Merge Alice Sphinx + Signal.
        val link = ContactLink(sphinxKey, signalDm, DefaultTransport.LAST_USED, updatedAt = 5_000L)
        storage.upsertContactLink(link)

        val merged = storage.conversations()
        assertEquals(2, merged.size)
        assertTrue(merged.none { it.chat == signalDm })

        val alice = merged.first { it.chat == sphinxKey }
        assertTrue(alice.isMerged)
        assertFalse(alice.isSignalOnly)
        assertEquals(signalDm, alice.linkedSignalChat)
        assertEquals(DefaultTransport.LAST_USED.raw, alice.defaultTransport)
        // 2 unread Sphinx + 2 unread Signal = 4 combined unread.
        assertEquals(4L, alice.unread)
        assertEquals(4_000L, alice.lastTimestamp)

        // Unified timeline returns all 4 messages in chronological order.
        val timeline = storage.messages(sphinxKey)
        assertEquals(4, timeline.size)
        assertEquals(listOf("sphinx", "signal", "sphinx", "signal"), timeline.map { it.transport })
        assertEquals(listOf(1_000L, 2_000L, 3_000L, 4_000L), timeline.map { it.timestamp })

        // Cross-transport search finds both Sphinx and Signal messages in the merged chat.
        val hits = storage.searchMessages(MessageQuery.parse("on"), sphinxKey)
        assertEquals(4, hits.size)
        val signalOnlyHits = storage.searchMessages(MessageQuery.parse("fourth"), sphinxKey)
        assertEquals(1, signalOnlyHits.size)
        assertEquals(MessageTransport.SIGNAL.raw, signalOnlyHits.first().transport)
    }

    @Test
    fun `signal reactions, edits, deletes, and attachment paths persist cleanly`() {
        val storage = newStorage()
        storage.upsertSignalContact(signalDm, "Bob", isGroup = false)
        val att = SignalAttachmentRef(id = "att-1", mimeType = "image/jpeg", filename = "photo.jpg", size = 1234L)
        val rowId = seedSignalMessage(storage, seq = 1L, timestamp = 10_000L, text = "original", attachments = listOf(att))

        assertTrue(storage.applySignalReaction(signalDm, 10_000L, "👍", "bob-aci", 10_500L, remove = false))
        assertEquals(1, SignalReaction.decodeList(storage.message(rowId)?.reactionsJson).size)

        assertTrue(storage.applySignalReaction(signalDm, 10_000L, "👍", "bob-aci", 10_600L, remove = true))
        assertTrue(SignalReaction.decodeList(storage.message(rowId)?.reactionsJson).isEmpty())

        assertTrue(storage.updateSignalAttachmentLocalPath(rowId, "att-1", "/tmp/att-1.jpg"))
        val withPath = storage.message(rowId)!!
        assertEquals("/tmp/att-1.jpg", withPath.signalLocalPath)
        assertEquals("/tmp/att-1.jpg", SignalAttachmentRef.decodeList(withPath.signalAttachmentsJson).first().localPath)

        assertTrue(storage.applySignalEdit(signalDm, 10_000L, "edited text", editedAt = 11_000L))
        val edited = storage.message(rowId)!!
        assertEquals(11_000L, edited.editedAt)
        assertTrue(edited.body!!.contains("edited text"))

        assertTrue(storage.applySignalDelete(signalDm, 10_000L))
        val deleted = storage.message(rowId)!!
        assertTrue(deleted.deleted)
        assertNull(deleted.body)
        assertNull(deleted.signalAttachmentsJson)
    }

    @Test
    fun `preferences sync round-trips contact_link and unlink tombstones`() {
        val file = PreferencesFile.empty()
        val localLink = ContactLink(sphinxKey, signalDm, DefaultTransport.SIGNAL, updatedAt = 100_000L)

        // Local link uploads into PreferencesFile.
        val first = SignalLinksSync.merge(listOf(localLink), emptyMap(), file)
        assertEquals(1, first.uploadItems.size)
        for ((id, value, dateSec) in first.uploadItems) {
            file.setSignalLink(id, value, dateSec)
        }
        val reparsed = PreferencesFile.parse(file.text())
        val stored = reparsed.signalLinks()[sphinxKey]
        assertNotNull(stored)
        assertEquals(
            SyncedSignalLink.Linked(sphinxKey, signalDm, DefaultTransport.SIGNAL),
            stored!!.first,
        )
        assertEquals(100L, stored.second)

        // Second device receives the link from PreferencesFile.
        val secondDevice = SignalLinksSync.merge(emptyList(), emptyMap(), reparsed)
        assertEquals(1, secondDevice.upsertLocal.size)
        assertEquals(DefaultTransport.SIGNAL, secondDevice.upsertLocal.first().defaultTransport)

        // First device unmerges at t=200s -> tombstone uploads.
        val unlinkMerge = SignalLinksSync.merge(emptyList(), mapOf(sphinxKey to 200_000L), reparsed)
        assertEquals(1, unlinkMerge.uploadItems.size)
        assertEquals(SyncedSignalLink.Unlinked, unlinkMerge.uploadItems.first().second)
        for ((id, value, dateSec) in unlinkMerge.uploadItems) {
            reparsed.setSignalLink(id, value, dateSec)
        }

        // Second device syncs and deletes its older local link.
        val afterUnlink = SignalLinksSync.merge(listOf(localLink), emptyMap(), PreferencesFile.parse(reparsed.text()))
        assertTrue(sphinxKey in afterUnlink.deleteLocal)
        assertEquals(200_000L, afterUnlink.updatedTombstones[sphinxKey])
    }
}
