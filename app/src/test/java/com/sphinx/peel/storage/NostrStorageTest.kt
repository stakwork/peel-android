package com.sphinx.peel.storage

import android.content.Context
import android.database.sqlite.SQLiteDatabase
import androidx.test.core.app.ApplicationProvider
import com.sphinx.peel.engine.ContactLink
import com.sphinx.peel.engine.ContactLinksSync
import com.sphinx.peel.engine.DefaultTransport
import com.sphinx.peel.engine.MessageQuery
import com.sphinx.peel.engine.MessageTransport
import com.sphinx.peel.engine.NostrChatId
import com.sphinx.peel.engine.NostrCustomEmoji
import com.sphinx.peel.engine.PreferencesFile
import com.sphinx.peel.engine.SignalAttachmentRef
import com.sphinx.peel.engine.SignalChatId
import com.sphinx.peel.engine.SignalReaction
import com.sphinx.peel.engine.SyncedContactLink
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
class NostrStorageTest {
    private val sphinxKey = "02" + "dd".repeat(32)
    private val signalDm = SignalChatId.dm("11112222-3333-4444-5555-666677778888")
    private val nostrPub = "c".repeat(64)
    private val nostrDm = NostrChatId.dm(nostrPub)
    private val nostrGroup = NostrChatId.privateGroup(listOf("a".repeat(64), "b".repeat(64)))!!
    private val nostrNip29 = NostrChatId.nip29("wss://groups.0xchat.com", "devs")

    private fun newStorage(account: String = "nostr-test-${System.nanoTime()}"): Storage =
        Storage(ApplicationProvider.getApplicationContext(), account = account)

    private fun seedNostrMessage(
        storage: Storage,
        chatId: String = nostrDm,
        eventId: String,
        seq: Long,
        timestamp: Long,
        text: String,
        fromMe: Boolean = false,
        attachments: List<SignalAttachmentRef> = emptyList(),
        emojis: List<NostrCustomEmoji> = emptyList(),
    ): Long = storage.upsertNostrMessage(
        MessageRow(
            uuid = "nostr:$eventId",
            serverIndex = seq,
            type = if (attachments.isNotEmpty()) 6 else 0,
            chat = chatId,
            fromMe = fromMe,
            sender = if (fromMe) "me" else nostrPub,
            body = """{"content":"$text"}""",
            msat = null,
            timestamp = timestamp,
            tag = null,
            paymentHash = null,
            transport = MessageTransport.NOSTR.raw,
            stickerJson = NostrCustomEmoji.encodeList(emojis),
            signalAttachmentsJson = SignalAttachmentRef.encodeList(attachments),
            signalTimestamp = timestamp,
            nostrEventId = eventId,
        ),
    )

    @Test
    fun `v24 migration preserves v23 signal links and supports 2-way and 3-way contact links`() {
        val ctx = ApplicationProvider.getApplicationContext<Context>()
        val account = "v23-upgrade-${System.nanoTime()}"
        val dbName = "peel-$account.db"
        ctx.deleteDatabase(dbName)

        // Create a real v23 database with an existing Sphinx + Signal link.
        val dbFile = ctx.getDatabasePath(dbName)
        dbFile.parentFile?.mkdirs()
        val raw = SQLiteDatabase.openOrCreateDatabase(dbFile, null)
        try {
            raw.version = 23
            raw.execSQL("CREATE TABLE coreState (key TEXT PRIMARY KEY NOT NULL, value BLOB NOT NULL)")
            raw.execSQL("CREATE TABLE setting (key TEXT PRIMARY KEY NOT NULL, value TEXT NOT NULL)")
            raw.execSQL(
                """
                CREATE TABLE contact (
                    pubkey TEXT PRIMARY KEY NOT NULL,
                    alias TEXT,
                    photoUrl TEXT,
                    isTribe INTEGER NOT NULL DEFAULT 0,
                    ready INTEGER NOT NULL DEFAULT 0,
                    pricePerMessageMsat INTEGER NOT NULL DEFAULT 0,
                    escrowMsat INTEGER NOT NULL DEFAULT 0,
                    isNew INTEGER NOT NULL DEFAULT 0,
                    addedAt INTEGER,
                    transport TEXT NOT NULL DEFAULT 'sphinx'
                )
                """.trimIndent(),
            )
            raw.execSQL(
                """
                CREATE TABLE message (
                    id INTEGER PRIMARY KEY AUTOINCREMENT,
                    uuid TEXT UNIQUE,
                    serverIndex INTEGER,
                    type INTEGER NOT NULL,
                    chat TEXT NOT NULL,
                    fromMe INTEGER NOT NULL,
                    sender TEXT,
                    body TEXT,
                    msat INTEGER,
                    timestamp INTEGER,
                    tag TEXT,
                    paymentHash TEXT,
                    status TEXT,
                    replyUuid TEXT,
                    threadUuid TEXT,
                    deleted INTEGER NOT NULL DEFAULT 0,
                    firstSentAt INTEGER,
                    autoResentAt INTEGER,
                    isControl INTEGER NOT NULL DEFAULT 0,
                    content TEXT,
                    transport TEXT NOT NULL DEFAULT 'sphinx',
                    reactionsJson TEXT,
                    editedAt INTEGER,
                    stickerJson TEXT,
                    signalAttachmentsJson TEXT,
                    signalLocalPath TEXT,
                    signalTimestamp INTEGER
                )
                """.trimIndent(),
            )
            raw.execSQL(
                """
                CREATE TABLE chatState (
                    chat TEXT PRIMARY KEY NOT NULL,
                    lastRead INTEGER,
                    readPending INTEGER NOT NULL DEFAULT 0,
                    muteLevel INTEGER NOT NULL DEFAULT 0,
                    transport TEXT NOT NULL DEFAULT 'sphinx'
                )
                """.trimIndent(),
            )
            raw.execSQL(
                """
                CREATE TABLE contact_link (
                    unifiedId TEXT PRIMARY KEY NOT NULL,
                    sphinxPubkey TEXT NOT NULL UNIQUE,
                    signalChatId TEXT NOT NULL UNIQUE,
                    defaultTransport TEXT NOT NULL DEFAULT 'last_used',
                    updatedAt INTEGER NOT NULL
                )
                """.trimIndent(),
            )
            raw.execSQL(
                "INSERT INTO contact_link (unifiedId, sphinxPubkey, signalChatId, defaultTransport, updatedAt) VALUES (?, ?, ?, 'signal', 10000)",
                arrayOf(sphinxKey, sphinxKey, signalDm),
            )
        } finally {
            raw.close()
        }

        // Opening Storage upgrades v23 -> v24 losslessly.
        val storage = Storage(ctx, account = account)
        val migrated = storage.contactLink(sphinxKey)
        assertNotNull(migrated)
        assertEquals(sphinxKey, migrated!!.sphinxPubkey)
        assertEquals(signalDm, migrated.signalChatId)
        assertNull(migrated.nostrChatId)
        assertEquals(DefaultTransport.SIGNAL, migrated.defaultTransport)

        // Upgrade to 3-way (Sphinx + Signal + Nostr).
        storage.upsertContactLink(migrated.copy(nostrChatId = nostrDm, defaultTransport = DefaultTransport.NOSTR, updatedAt = 20_000L))
        val threeWay = storage.contactLink(nostrDm)
        assertNotNull(threeWay)
        assertEquals(sphinxKey, threeWay!!.unifiedId)
        assertEquals(signalDm, threeWay.signalChatId)
        assertEquals(nostrDm, threeWay.nostrChatId)
        assertEquals(DefaultTransport.NOSTR, threeWay.defaultTransport)

        // Also support 2-way Signal + Nostr (no Sphinx).
        val signalOnlyDm = SignalChatId.dm("99990000-1111-2222-3333-444455556666")
        val nostrOnlyDm = NostrChatId.dm("d".repeat(64))
        storage.upsertContactLink(
            ContactLink(
                unifiedId = signalOnlyDm,
                sphinxPubkey = null,
                signalChatId = signalOnlyDm,
                nostrChatId = nostrOnlyDm,
                defaultTransport = DefaultTransport.LAST_USED,
                updatedAt = 30_000L,
            ),
        )
        val twoWay = storage.contactLink(nostrOnlyDm)
        assertNotNull(twoWay)
        assertNull(twoWay!!.sphinxPubkey)
        assertEquals(signalOnlyDm, twoWay.signalChatId)
        assertEquals(nostrOnlyDm, twoWay.nostrChatId)
    }

    @Test
    fun `three-way merged contact folds conversations, combines timeline, and searches across all transports`() {
        val storage = newStorage()
        storage.upsertContact(pubkey = sphinxKey, alias = "Alice", photoUrl = null, isTribe = false, ready = true)
        storage.upsertSignalContact(chatId = signalDm, alias = "Alice Signal", isGroup = false)
        storage.upsertNostrContact(chatId = nostrDm, alias = "Alice Nostr", isGroup = false)
        storage.upsertNostrContact(chatId = nostrGroup, alias = "Private Group", isGroup = true)
        storage.upsertNostrContact(chatId = nostrNip29, alias = "Peel Devs", isGroup = true)

        storage.insertMessages(
            listOf(
                MessageRow(
                    uuid = "sphinx-1",
                    serverIndex = 10L,
                    type = 0,
                    chat = sphinxKey,
                    fromMe = false,
                    sender = null,
                    body = """{"content":"hello from sphinx unicorn"}""",
                    msat = null,
                    timestamp = 1_000L,
                    tag = null,
                    paymentHash = null,
                ),
            ),
        )
        storage.upsertSignalMessage(
            MessageRow(
                uuid = "signal:$signalDm:2000",
                serverIndex = 1L,
                type = 0,
                chat = signalDm,
                fromMe = false,
                sender = "alice-aci",
                body = """{"content":"hello from signal unicorn"}""",
                msat = null,
                timestamp = 2_000L,
                tag = null,
                paymentHash = null,
                transport = MessageTransport.SIGNAL.raw,
                signalTimestamp = 2_000L,
            ),
        )
        seedNostrMessage(storage, nostrDm, eventId = "e".repeat(64), seq = 1L, timestamp = 3_000L, text = "hello from nostr unicorn")

        storage.upsertContactLink(
            ContactLink(
                unifiedId = sphinxKey,
                sphinxPubkey = sphinxKey,
                signalChatId = signalDm,
                nostrChatId = nostrDm,
                defaultTransport = DefaultTransport.LAST_USED,
                updatedAt = 5_000L,
            ),
        )

        // Merged conversation hides standalone Signal & Nostr DM rows and shows newest Nostr preview.
        val convs = storage.conversations()
        assertFalse(convs.any { it.chat == signalDm })
        assertFalse(convs.any { it.chat == nostrDm })
        val mergedRow = convs.first { it.chat == sphinxKey }
        assertTrue(mergedRow.isMerged)
        assertFalse(mergedRow.isNostrOnly)
        assertEquals(signalDm, mergedRow.linkedSignalChat)
        assertEquals(nostrDm, mergedRow.linkedNostrChat)
        assertEquals(3_000L, mergedRow.lastTimestamp)

        // Nostr-only groups remain visible with isNostrOnly = true.
        val privGroupRow = convs.first { it.chat == nostrGroup }
        assertTrue(privGroupRow.isNostrOnly)
        assertTrue(privGroupRow.isTribe)
        val nip29Row = convs.first { it.chat == nostrNip29 }
        assertTrue(nip29Row.isNostrOnly)
        assertTrue(nip29Row.isTribe)

        // Unified timeline contains all 3 messages in chronological order.
        val timeline = storage.messages(sphinxKey)
        assertEquals(3, timeline.size)
        assertEquals(listOf("sphinx", "signal", "nostr"), timeline.map { it.transport })

        // Cross-transport search hits all 3 transports.
        val hits = storage.searchMessages(MessageQuery.parse("unicorn"), sphinxKey)
        assertEquals(3, hits.size)

        // Strict Sphinx isolation: Nostr/Signal messages never pollute Sphinx serverIndex queries.
        assertEquals(10L, storage.maxServerIndex())
        assertEquals(10L, storage.highestServerIndex(sphinxKey))
        assertNull(storage.highestServerIndex(nostrDm))
        assertTrue(storage.pendingReads().isEmpty())
    }

    @Test
    fun `nostr reactions and nip09 deletes update message rows by nostrEventId`() {
        val storage = newStorage()
        storage.upsertNostrContact(chatId = nostrDm, alias = "Bob", isGroup = false)
        val eventId = "f".repeat(64)
        seedNostrMessage(
            storage,
            nostrDm,
            eventId = eventId,
            seq = 5L,
            timestamp = 10_000L,
            text = "Check this :pepe:",
            emojis = listOf(NostrCustomEmoji("pepe", "https://example.com/pepe.png")),
        )

        assertTrue(storage.applyNostrReaction(nostrDm, eventId, "🔥", nostrPub, 11_000L))
        val afterReact = storage.messages(nostrDm).single()
        val reactions = SignalReaction.decodeList(afterReact.reactionsJson)
        assertEquals(1, reactions.size)
        assertEquals("🔥", reactions.single().emoji)
        assertEquals(1, NostrCustomEmoji.decodeList(afterReact.stickerJson).size)

        assertTrue(storage.applyNostrDelete(nostrDm, eventId))
        val afterDelete = storage.messages(nostrDm).single()
        assertTrue(afterDelete.deleted)
        assertNull(afterDelete.body)
        assertNull(afterDelete.stickerJson)
    }

    @Test
    fun `contact links sync round-trips peel contact_links, upgrades legacy peel signal_links, and honors tombstones`() {
        val remote = PreferencesFile.empty()
        // Legacy v46 Signal link on another device.
        remote.setSignalLink(
            unifiedId = sphinxKey,
            link = SyncedSignalLink.Linked(sphinxKey, signalDm, DefaultTransport.SIGNAL),
            dateSeconds = 100L,
        )
        // New v47 3-way link for another contact.
        val otherSphinx = "03" + "ee".repeat(32)
        val otherNostr = NostrChatId.dm("e".repeat(64))
        remote.setContactLink(
            unifiedId = otherSphinx,
            link = SyncedContactLink.Linked(
                sphinxPubkey = otherSphinx,
                signalChatId = null,
                nostrChatId = otherNostr,
                defaultTransport = DefaultTransport.NOSTR,
            ),
            dateSeconds = 200L,
        )

        val firstMerge = ContactLinksSync.merge(emptyList(), emptyMap(), remote)
        assertEquals(2, firstMerge.upsertLocal.size)
        val upgraded = firstMerge.upsertLocal.first { it.unifiedId == sphinxKey }
        assertEquals(signalDm, upgraded.signalChatId)
        assertEquals(DefaultTransport.SIGNAL, upgraded.defaultTransport)
        val nostrLink = firstMerge.upsertLocal.first { it.unifiedId == otherSphinx }
        assertEquals(otherNostr, nostrLink.nostrChatId)
        assertEquals(DefaultTransport.NOSTR, nostrLink.defaultTransport)

        // Local unlink tombstone newer than remote deletes remotely via upload.
        val afterUnlink = ContactLinksSync.merge(
            localLinks = listOf(upgraded),
            localTombstones = mapOf(otherSphinx to 300_000L),
            remoteFile = remote,
        )
        assertTrue(afterUnlink.uploadItems.any { it.first == otherSphinx && it.second == SyncedContactLink.Unlinked })
    }
}
