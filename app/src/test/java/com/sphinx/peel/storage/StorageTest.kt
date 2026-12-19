package com.sphinx.peel.storage

import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class StorageTest {
    private fun newStorage() = Storage(ApplicationProvider.getApplicationContext(), account = "test-${System.nanoTime()}")

    @Test
    fun `coreState round trips through a commit`() {
        val storage = newStorage()
        storage.apply(Storage.Commit(state = mapOf("my_scid" to byteArrayOf(1, 2, 3))))

        assertEquals(byteArrayOf(1, 2, 3).toList(), storage.loadCoreState()["my_scid"]?.toList())
    }

    @Test
    fun `a later commit overwrites the same key`() {
        val storage = newStorage()
        storage.apply(Storage.Commit(state = mapOf("k" to byteArrayOf(1))))
        storage.apply(Storage.Commit(state = mapOf("k" to byteArrayOf(2))))

        assertEquals(byteArrayOf(2).toList(), storage.loadCoreState()["k"]?.toList())
    }

    @Test
    fun `deleteState removes the key`() {
        val storage = newStorage()
        storage.apply(Storage.Commit(state = mapOf("gone" to byteArrayOf(9))))
        storage.apply(Storage.Commit(deleteState = listOf("gone")))

        assertNull(storage.loadCoreState()["gone"])
    }

    @Test
    fun `setting round trips, unset is null`() {
        val storage = newStorage()
        assertNull(storage.value(Setting.ALIAS))

        storage.apply(Storage.Commit(settings = mapOf(Setting.ALIAS to "Tom")))
        assertEquals("Tom", storage.value(Setting.ALIAS))

        storage.apply(Storage.Commit(settings = mapOf(Setting.ALIAS to "Tomas")))
        assertEquals("Tomas", storage.value(Setting.ALIAS))
    }

    @Test
    fun `a single commit applies state, deletes and settings together`() {
        val storage = newStorage()
        storage.apply(Storage.Commit(state = mapOf("a" to byteArrayOf(1), "b" to byteArrayOf(2))))

        storage.apply(
            Storage.Commit(
                state = mapOf("c" to byteArrayOf(3)),
                deleteState = listOf("a"),
                settings = mapOf(Setting.WORDS_CONFIRMED to "1"),
            ),
        )

        val state = storage.loadCoreState()
        assertNull(state["a"])
        assertEquals(byteArrayOf(2).toList(), state["b"]?.toList())
        assertEquals(byteArrayOf(3).toList(), state["c"]?.toList())
        assertEquals("1", storage.value(Setting.WORDS_CONFIRMED))
    }

    @Test
    fun `deleteAccount wipes state, and the same instance starts clean afterwards`() {
        // "Forget this account" (HomeScreen) relies on exactly this: the
        // next account made on this device must not inherit the previous
        // one's coreState through the same Storage instance.
        val storage = newStorage()
        storage.apply(
            Storage.Commit(state = mapOf("my_scid" to byteArrayOf(1)), settings = mapOf(Setting.ALIAS to "Tom")),
        )

        storage.deleteAccount()

        assertEquals(emptyMap<String, ByteArray>(), storage.loadCoreState())
        assertNull(storage.value(Setting.ALIAS))

        storage.apply(Storage.Commit(settings = mapOf(Setting.ALIAS to "Ann")))
        assertEquals("Ann", storage.value(Setting.ALIAS))
    }

    @Test
    fun `conversations lists only ready chats, newest message first`() {
        val storage = newStorage()
        storage.upsertContact("alice", "Alice", null, isTribe = false, ready = true)
        storage.upsertContact("bob", "Bob", null, isTribe = false, ready = false) // not ready: excluded
        storage.insertMessages(
            listOf(
                MessageRow(uuid = "1", serverIndex = 1, type = 0, chat = "alice", fromMe = false, sender = null, body = "hi", msat = null, timestamp = 100, tag = null, paymentHash = null),
                MessageRow(uuid = "2", serverIndex = 2, type = 0, chat = "alice", fromMe = true, sender = null, body = "hey", msat = null, timestamp = 200, tag = null, paymentHash = null),
            ),
        )

        val conversations = storage.conversations()

        assertEquals(1, conversations.size)
        assertEquals("alice", conversations[0].chat)
        assertEquals("hey", conversations[0].lastContent)
        assertEquals(200L, conversations[0].lastTimestamp)
        assertEquals(true, conversations[0].lastFromMe)
    }

    @Test
    fun `messages returns one chat's rows, oldest first, leaving other chats out`() {
        val storage = newStorage()
        storage.insertMessages(
            listOf(
                MessageRow(uuid = "1", serverIndex = 1, type = 0, chat = "alice", fromMe = false, sender = null, body = "hi", msat = null, timestamp = 200, tag = null, paymentHash = null),
                MessageRow(uuid = "2", serverIndex = 2, type = 0, chat = "alice", fromMe = true, sender = null, body = "hey", msat = null, timestamp = 100, tag = null, paymentHash = null),
                MessageRow(uuid = "3", serverIndex = 3, type = 0, chat = "bob", fromMe = false, sender = null, body = "yo", msat = null, timestamp = 150, tag = null, paymentHash = null),
            ),
        )

        val messages = storage.messages("alice")

        assertEquals(2, messages.size)
        assertEquals("hey", messages[0].body)
        assertEquals("hi", messages[1].body)
    }

    @Test
    fun `a sent message's own echo moves it from PENDING to DELIVERED`() {
        val storage = newStorage()
        storage.insertMessages(
            listOf(
                MessageRow(uuid = "sent-1", serverIndex = null, type = 0, chat = "alice", fromMe = true, sender = null, body = "hey", msat = null, timestamp = 100, tag = "tag-1", paymentHash = null, status = "PENDING"),
            ),
        )
        // The same uuid, now with a real serverIndex, the way the echo
        // arrives through the ordinary live/restore path.
        storage.insertMessages(
            listOf(
                MessageRow(uuid = "sent-1", serverIndex = 42, type = 0, chat = "alice", fromMe = true, sender = null, body = "hey", msat = null, timestamp = 100, tag = "tag-1", paymentHash = null),
            ),
        )

        val stored = storage.messages("alice").single()
        assertEquals("DELIVERED", stored.status)
        // The echo's own fields (serverIndex) never overwrite the original row.
        assertNull(stored.serverIndex)
    }

    @Test
    fun `markSendStatus moves a pending send to FAILED by its tag`() {
        val storage = newStorage()
        storage.insertMessages(
            listOf(
                MessageRow(uuid = "sent-1", serverIndex = null, type = 0, chat = "alice", fromMe = true, sender = null, body = "hey", msat = null, timestamp = 100, tag = "tag-1", paymentHash = null, status = "PENDING"),
            ),
        )

        storage.markSendStatus("tag-1", delivered = false)

        assertEquals("FAILED", storage.messages("alice").single().status)
    }

    @Test
    fun `markSendStatus never moves a message already DELIVERED or FAILED`() {
        val storage = newStorage()
        storage.insertMessages(
            listOf(
                MessageRow(uuid = "sent-1", serverIndex = null, type = 0, chat = "alice", fromMe = true, sender = null, body = "hey", msat = null, timestamp = 100, tag = "tag-1", paymentHash = null, status = "DELIVERED"),
            ),
        )

        storage.markSendStatus("tag-1", delivered = false)

        assertEquals("DELIVERED", storage.messages("alice").single().status)
    }

    @Test
    fun `a chat with no messages yet still shows, with nothing to preview`() {
        val storage = newStorage()
        storage.upsertContact("alice", "Alice", null, isTribe = false, ready = true)

        val conversations = storage.conversations()

        assertEquals(1, conversations.size)
        assertNull(conversations[0].lastContent)
        assertNull(conversations[0].lastTimestamp)
    }

    @Test
    fun `upsertContact never overwrites a known field with an unknown one`() {
        val storage = newStorage()
        storage.upsertContact("alice", "Alice", "https://example.com/a.jpg", isTribe = false, ready = true)
        storage.upsertContact("alice", null, null, isTribe = false)

        val conversations = storage.conversations()

        assertEquals("Alice", conversations[0].alias)
        assertEquals("https://example.com/a.jpg", conversations[0].photoUrl)
        assertEquals(true, conversations[0].isTribe == false) // unchanged, still a direct contact
    }

    @Test
    fun `a tribe's name and photo never come from a message, even one with no host`() {
        // A real restore has tribe messages that don't carry the `host`
        // field (delivery/control messages) — a later one of those must
        // not attribute its own `pubkey == chat` match's alias/photo to
        // the tribe, the way it would for a genuine direct contact.
        val storage = newStorage()
        storage.upsertContact("tribe1", alias = null, photoUrl = null, isTribe = true, ready = true)
        storage.upsertContact("tribe1", alias = "Paul", photoUrl = "https://example.com/paul.jpg", isTribe = false)

        val conversations = storage.conversations()

        assertNull(conversations[0].alias)
        assertNull(conversations[0].photoUrl)
        assertEquals(true, conversations[0].isTribe)
    }

    @Test
    fun `a later message of a tribe keeps the name updateTribeInfo stored`() {
        val storage = newStorage()
        storage.upsertContact("tribe1", alias = null, photoUrl = null, isTribe = true, ready = true)
        storage.updateTribeInfo("tribe1", "The Watercooler", "https://example.com/tribe.jpg")
        storage.upsertContact("tribe1", alias = null, photoUrl = null, isTribe = true, ready = true)
        storage.upsertContact("tribe1", alias = "Paul", photoUrl = null, isTribe = false)

        val c = storage.conversations()[0]
        assertEquals("The Watercooler", c.alias)
        assertEquals("https://example.com/tribe.jpg", c.photoUrl)
    }

    @Test
    fun `updateTribeInfo fills in a known tribe's real name and photo`() {
        val storage = newStorage()
        storage.upsertContact("tribe1", alias = null, photoUrl = null, isTribe = true, ready = true)

        storage.updateTribeInfo("tribe1", "The Watercooler", "https://example.com/tribe.jpg")

        val conversations = storage.conversations()
        assertEquals("The Watercooler", conversations[0].alias)
        assertEquals("https://example.com/tribe.jpg", conversations[0].photoUrl)
    }

    @Test
    fun `updateTribeInfo stores a tribe's own price and escrow`() {
        val storage = newStorage()
        storage.upsertContact("tribe1", alias = null, photoUrl = null, isTribe = true, ready = true)

        storage.updateTribeInfo("tribe1", "The Watercooler", null, pricePerMessageMsat = 2_000, escrowMsat = 500)

        val contact = storage.contact("tribe1")
        assertEquals(2_000L, contact?.pricePerMessageMsat)
        assertEquals(500L, contact?.escrowMsat)
    }

    @Test
    fun `a tribe's price survives an ordinary message arriving afterward`() {
        // CONFLICT_REPLACE rewrites the whole contact row - a later
        // upsertContact (any incoming message) must not silently wipe a
        // price updateTribeInfo already fetched back to 0.
        val storage = newStorage()
        storage.upsertContact("tribe1", alias = null, photoUrl = null, isTribe = true, ready = true)
        storage.updateTribeInfo("tribe1", "The Watercooler", null, pricePerMessageMsat = 2_000, escrowMsat = 500)

        storage.upsertContact("tribe1", alias = "Someone", photoUrl = null, isTribe = true)

        val contact = storage.contact("tribe1")
        assertEquals(2_000L, contact?.pricePerMessageMsat)
        assertEquals(500L, contact?.escrowMsat)
    }

    @Test
    fun `updateTribeInfo does nothing for a pubkey that isn't a known tribe`() {
        val storage = newStorage()
        storage.upsertContact("alice", "Alice", null, isTribe = false, ready = true)

        storage.updateTribeInfo("alice", "Not Alice", null)

        val conversations = storage.conversations()
        assertEquals("Alice", conversations[0].alias)
    }

    @Test
    fun `updateTribeInfo persists pin and later messages preserve it`() {
        val storage = newStorage()
        storage.upsertContact("tribe1", alias = null, photoUrl = null, isTribe = true, ready = true)
        storage.updateTribeInfo("tribe1", "The Watercooler", null, pricePerMessageMsat = 1_000, escrowMsat = 0, pin = "msg-42")

        assertEquals("msg-42", storage.contact("tribe1")?.pin)

        // CONFLICT_REPLACE in upsertContact must keep the stored pin.
        storage.upsertContact("tribe1", alias = "Someone", photoUrl = null, isTribe = true)
        assertEquals("msg-42", storage.contact("tribe1")?.pin)

        // updateTribePin updates and clears only the pin without touching other fields.
        storage.updateTribePin("tribe1", "msg-99")
        assertEquals("msg-99", storage.contact("tribe1")?.pin)
        assertEquals("The Watercooler", storage.contact("tribe1")?.alias)

        storage.updateTribePin("tribe1", null)
        assertNull(storage.contact("tribe1")?.pin)
    }

    @Test
    fun `updateTribeInfo persists allowAnyonePin and upsertContact, markContactsReady, and updateTribePin preserve it`() {
        val account = "allow-anyone-pin-${System.nanoTime()}"
        val storage = Storage(ApplicationProvider.getApplicationContext(), account = account)
        storage.upsertContact("tribe1", alias = null, photoUrl = null, isTribe = true, ready = true)
        assertEquals(false, storage.contact("tribe1")?.allowAnyonePin)

        storage.updateTribeInfo("tribe1", "The Watercooler", null, pricePerMessageMsat = 2_000, escrowMsat = 0, pin = "msg-42", allowAnyonePin = true)
        assertEquals(true, storage.contact("tribe1")?.allowAnyonePin)
        assertEquals(true, storage.tribes()["tribe1"]?.allowAnyonePin)

        // CONFLICT_REPLACE in upsertContact and markContactsReady must preserve allowAnyonePin.
        storage.upsertContact("tribe1", alias = "Someone", photoUrl = null, isTribe = true)
        storage.markContactsReady(listOf("tribe1"))
        storage.updateTribePin("tribe1", "msg-99")
        assertEquals(true, storage.contact("tribe1")?.allowAnyonePin)
        assertEquals("msg-99", storage.contact("tribe1")?.pin)

        storage.close()
        val reopened = Storage(ApplicationProvider.getApplicationContext(), account = account)
        assertEquals(true, reopened.contact("tribe1")?.allowAnyonePin)

        reopened.updateTribeInfo("tribe1", "The Watercooler", null, allowAnyonePin = false)
        assertEquals(false, reopened.contact("tribe1")?.allowAnyonePin)
        reopened.close()
    }

    @Test
    fun `v25 migration adds allowAnyonePin with default false and is idempotent`() {
        val context = ApplicationProvider.getApplicationContext<android.content.Context>()

        fun createV24Db(account: String, alreadyHasColumn: Boolean) {
            val file = context.getDatabasePath("peel-$account.db").also { it.parentFile!!.mkdirs() }
            val db = android.database.sqlite.SQLiteDatabase.openOrCreateDatabase(file, null)
            db.execSQL("CREATE TABLE coreState (key TEXT PRIMARY KEY NOT NULL, value BLOB NOT NULL)")
            db.execSQL("CREATE TABLE setting (key TEXT PRIMARY KEY NOT NULL, value TEXT NOT NULL)")
            db.execSQL(
                "CREATE TABLE contact (" +
                    "pubkey TEXT PRIMARY KEY NOT NULL, alias TEXT, photoUrl TEXT, " +
                    "isTribe INTEGER NOT NULL DEFAULT 0, ready INTEGER NOT NULL DEFAULT 0, " +
                    "pricePerMessageMsat INTEGER NOT NULL DEFAULT 0, escrowMsat INTEGER NOT NULL DEFAULT 0, " +
                    "isNew INTEGER NOT NULL DEFAULT 0, addedAt INTEGER, pin TEXT, " +
                    "tribeLeft INTEGER NOT NULL DEFAULT 0, tribeStatus INTEGER NOT NULL DEFAULT 0" +
                    (if (alreadyHasColumn) ", allowAnyonePin INTEGER NOT NULL DEFAULT 0" else "") +
                    ")",
            )
            if (alreadyHasColumn) {
                db.execSQL("INSERT INTO contact (pubkey, alias, isTribe, ready, pin, allowAnyonePin) VALUES ('tribe1', 'Club', 1, 1, 'p1', 1)")
            } else {
                db.execSQL("INSERT INTO contact (pubkey, alias, isTribe, ready, pin) VALUES ('tribe1', 'Club', 1, 1, 'p1')")
            }
            db.version = 24
            db.close()
        }

        // Standard v24 -> v25 migration: adds column defaulting to false.
        val acct1 = "v25-migrate-${System.nanoTime()}"
        createV24Db(acct1, alreadyHasColumn = false)
        val s1 = Storage(context, account = acct1)
        s1.value(Setting.NETWORK) // Warm connection so Robolectric SQLite runs onUpgrade before reading new columns.
        val row1 = s1.contact("tribe1")!!
        assertEquals("Club", row1.alias)
        assertEquals("p1", row1.pin)
        assertEquals(false, row1.allowAnyonePin)
        s1.close()

        // Idempotent v24 -> v25 migration when column is already present: succeeds and keeps value.
        val acct2 = "v25-idempotent-${System.nanoTime()}"
        createV24Db(acct2, alreadyHasColumn = true)
        val s2 = Storage(context, account = acct2)
        s2.value(Setting.NETWORK)
        val row2 = s2.contact("tribe1")!!
        assertEquals("Club", row2.alias)
        assertEquals(true, row2.allowAnyonePin)
        s2.close()
    }

    @Test
    fun `messageByUuid finds an older pinned attachment by chat and uuid`() {
        val storage = newStorage()
        storage.upsertContact("tribe1", alias = null, photoUrl = null, isTribe = true, ready = true)
        val older = MessageRow(
            uuid = "pdf-1", serverIndex = 1, type = 6, chat = "tribe1", fromMe = false, sender = null,
            body = """{"mediaType":"application/pdf"}""", msat = null, timestamp = 1_000, tag = null, paymentHash = null,
        )
        val newer = (2..60).map { i ->
            MessageRow(
                uuid = "m-$i", serverIndex = i.toLong(), type = 0, chat = "tribe1", fromMe = false, sender = null,
                body = """{"content":"msg $i"}""", msat = null, timestamp = 1_000L + i, tag = null, paymentHash = null,
            )
        }
        storage.insertMessages(listOf(older) + newer)

        val found = storage.messageByUuid("tribe1", "pdf-1")
        assertEquals("pdf-1", found?.uuid)
        assertEquals(6, found?.type)
        assertNull(storage.messageByUuid("other-chat", "pdf-1"))
        assertNull(storage.messageByUuid("tribe1", "missing"))
    }

    @Test
    fun `a tribe's stale name is wiped the moment a later message reveals it's a tribe`() {
        // The actual order a real restore hit: a `host`-less message for
        // the chat processed first (looking exactly like a direct
        // contact naming itself), only later followed by the message
        // that actually reveals it's a tribe.
        val storage = newStorage()
        storage.upsertContact("tribe1", alias = "Paul", photoUrl = "https://example.com/paul.jpg", isTribe = false, ready = true)
        storage.upsertContact("tribe1", alias = null, photoUrl = null, isTribe = true, ready = true)

        val conversations = storage.conversations()

        assertNull(conversations[0].alias)
        assertNull(conversations[0].photoUrl)
        assertEquals(true, conversations[0].isTribe)
    }

    @Test
    fun `ConversationRow falls back to the chat's own key when there is no alias`() {
        val row = ConversationRow(
            chat = "03abcdefabcdefabcdef", alias = null, photoUrl = null, isTribe = false,
            lastContent = null, lastTimestamp = null, lastFromMe = null,
        )
        assertEquals("03abcdefabcd", row.name)
    }

    @Test
    fun `conversations counts messages past the read marker as unread`() {
        val storage = newStorage()
        storage.upsertContact("alice", "Alice", null, isTribe = false, ready = true)
        storage.insertMessages(
            listOf(
                MessageRow(uuid = "1", serverIndex = 10, type = 0, chat = "alice", fromMe = false, sender = null, body = "hi", msat = null, timestamp = 100, tag = null, paymentHash = null),
                MessageRow(uuid = "2", serverIndex = 11, type = 0, chat = "alice", fromMe = false, sender = null, body = "there", msat = null, timestamp = 200, tag = null, paymentHash = null),
                // Our own messages never count, however new.
                MessageRow(uuid = "3", serverIndex = 12, type = 0, chat = "alice", fromMe = true, sender = null, body = "hey", msat = null, timestamp = 300, tag = null, paymentHash = null),
            ),
        )

        assertEquals(2L, storage.conversations().single().unread)

        storage.setRead("alice", index = 10, pending = false)
        assertEquals(1L, storage.conversations().single().unread)

        storage.setRead("alice", index = 12, pending = false)
        assertEquals(0L, storage.conversations().single().unread)
    }

    @Test
    fun `a boost on my message and a boost on someone else's both count as unread`() {
        val storage = newStorage()
        storage.upsertContact("alice", "Alice", null, isTribe = true, ready = true)
        storage.insertMessages(
            listOf(
                // Mine, and someone else's, both already read.
                MessageRow(uuid = "mine", serverIndex = 1, type = 0, chat = "alice", fromMe = true, sender = null, body = "hey", msat = null, timestamp = 100, tag = null, paymentHash = null),
                MessageRow(uuid = "theirs", serverIndex = 2, type = 0, chat = "alice", fromMe = false, sender = null, body = "hi", msat = null, timestamp = 200, tag = null, paymentHash = null),
            ),
        )
        storage.setRead("alice", index = 2, pending = false)
        assertEquals(0L, storage.conversations().single().unread)

        // A boost on my own message: news to me.
        storage.insertMessages(
            listOf(
                MessageRow(
                    uuid = "boost-1", serverIndex = 3, type = 29, chat = "alice", fromMe = false, sender = null,
                    body = """{"replyUuid":"mine"}""", msat = 1000, timestamp = 300, tag = null, paymentHash = null,
                ),
            ),
        )
        assertEquals(1L, storage.conversations().single().unread)

        storage.setRead("alice", index = 3, pending = false)
        assertEquals(0L, storage.conversations().single().unread)

        // A boost on someone else's message counts too (the server's badge does).
        storage.insertMessages(
            listOf(
                MessageRow(
                    uuid = "boost-2", serverIndex = 4, type = 29, chat = "alice", fromMe = false, sender = null,
                    body = """{"replyUuid":"theirs"}""", msat = 1000, timestamp = 400, tag = null, paymentHash = null,
                ),
            ),
        )
        assertEquals(1L, storage.conversations().single().unread)

        // Our own boost never does.
        storage.insertMessages(
            listOf(
                MessageRow(
                    uuid = "boost-3", serverIndex = 5, type = 29, chat = "alice", fromMe = true, sender = null,
                    body = """{"replyUuid":"theirs"}""", msat = 1000, timestamp = 500, tag = null, paymentHash = null,
                ),
            ),
        )
        assertEquals(1L, storage.conversations().single().unread)
    }

    @Test
    fun `insertMessages derives replyUuid and threadUuid columns from body`() {
        val storage = newStorage()
        storage.upsertContact("alice", "Alice", null, isTribe = false, ready = true)
        storage.insertMessages(
            listOf(
                MessageRow(
                    uuid = "1", serverIndex = 1, type = 0, chat = "alice", fromMe = false, sender = null,
                    body = """{"content":"hi","replyUuid":"root-1","threadUuid":"root-1"}""", msat = null,
                    timestamp = 100, tag = null, paymentHash = null,
                ),
                MessageRow(uuid = "root-1", serverIndex = 2, type = 0, chat = "alice", fromMe = true, sender = null, body = "hey", msat = null, timestamp = 50, tag = null, paymentHash = null),
            ),
        )

        val rows = storage.messages("alice").associateBy { it.uuid }
        assertEquals("root-1", rows["1"]?.replyUuid)
        assertEquals("root-1", rows["1"]?.threadUuid)
        assertNull(rows["root-1"]?.replyUuid)
        assertNull(rows["root-1"]?.threadUuid)
    }

    @Test
    fun `a muted chat's unread count never shows`() {
        val storage = newStorage()
        storage.upsertContact("alice", "Alice", null, isTribe = false, ready = true)
        storage.insertMessages(
            listOf(
                MessageRow(uuid = "1", serverIndex = 10, type = 0, chat = "alice", fromMe = false, sender = null, body = "hi", msat = null, timestamp = 100, tag = null, paymentHash = null),
            ),
        )

        val before = storage.conversations().single()
        assertEquals(1L, before.unread)
        assertEquals(1L, before.shownUnread)

        storage.applyServerMutes(mapOf("alice" to 1))

        val after = storage.conversations().single()
        assertEquals(1L, after.unread)
        assertEquals(0L, after.shownUnread)
    }

    @Test
    fun `setRead never moves a chat's marker backward`() {
        val storage = newStorage()
        assertTrue(storage.setRead("alice", index = 10, pending = false))
        assertFalse(storage.setRead("alice", index = 5, pending = false))
        assertEquals(mapOf<String, Long>(), storage.pendingReads())
    }

    @Test
    fun `setRead can clear a pending marker without moving it`() {
        val storage = newStorage()
        storage.setRead("alice", index = 10, pending = true)
        assertEquals(mapOf("alice" to 10L), storage.pendingReads())

        assertTrue(storage.setRead("alice", index = 10, pending = false))
        assertEquals(mapOf<String, Long>(), storage.pendingReads())
    }

    @Test
    fun `applyServerReads leaves a chat with a pending marker alone`() {
        val storage = newStorage()
        storage.setRead("alice", index = 20, pending = true)

        // The server's own answer is older than what this device already
        // moved to and hasn't sent yet - must not roll it back.
        storage.applyServerReads(mapOf("alice" to 5))

        assertEquals(mapOf("alice" to 20L), storage.pendingReads())
    }

    @Test
    fun `applyServerReads applies directly to a chat with nothing pending`() {
        val storage = newStorage()
        storage.upsertContact("alice", "Alice", null, isTribe = false, ready = true)
        storage.insertMessages(
            listOf(
                MessageRow(uuid = "1", serverIndex = 10, type = 0, chat = "alice", fromMe = false, sender = null, body = "hi", msat = null, timestamp = 100, tag = null, paymentHash = null),
            ),
        )

        storage.applyServerReads(mapOf("alice" to 10))

        assertEquals(0L, storage.conversations().single().unread)
        assertEquals(mapOf<String, Long>(), storage.pendingReads())
    }

    private fun msg(uuid: String, index: Long, type: Int, chat: String, fromMe: Boolean = false, sender: String? = null, replyUuid: String? = null) =
        MessageRow(uuid = uuid, serverIndex = index, type = type, chat = chat, fromMe = fromMe, sender = sender, body = if (replyUuid != null) """{"replyUuid":"$replyUuid"}""" else "b", msat = null, timestamp = index, tag = null, paymentHash = null)

    @Test
    fun `unread counts only text, attachment, payment, invoice and call`() {
        val storage = newStorage()
        storage.upsertContact("alice", "Alice", null, isTribe = false, ready = true)
        val ignored = listOf(10, 11, 14, 20, 33, 35, 36, 37, 38)
        storage.insertMessages(
            ignored.mapIndexed { i, type -> msg("i$i", i + 1L, type, "alice") } +
                listOf(0, 6, 5, 2, 32).mapIndexed { i, type -> msg("c$i", 100L + i, type, "alice") },
        )

        assertEquals(5L, storage.conversations().single().unread)
    }

    @Test
    fun `every boost from someone else counts as unread, ours never`() {
        val storage = newStorage()
        storage.upsertContact("alice", "Alice", null, isTribe = false, ready = true)
        storage.insertMessages(
            listOf(
                msg("mine", 1, 0, "alice", fromMe = true),
                msg("theirs", 2, 0, "alice"),
                msg("b1", 3, 29, "alice", replyUuid = "mine"),
                msg("b2", 4, 29, "alice", replyUuid = "theirs"),
                msg("b3", 5, 29, "alice", fromMe = true, replyUuid = "theirs"),
            ),
        )

        // "theirs" and both boosts from them; our own boost is not counted.
        assertEquals(3L, storage.conversations().single().unread)
    }

    @Test
    fun `newestMessageFromMe follows the highest server index`() {
        val storage = newStorage()
        storage.insertMessages(listOf(msg("a", 1, 0, "alice"), msg("b", 2, 0, "alice", fromMe = true)))
        assertTrue(storage.newestMessageFromMe("alice"))
        storage.insertMessages(listOf(msg("c", 3, 0, "alice")))
        assertFalse(storage.newestMessageFromMe("alice"))
    }

    private fun threadMsg(uuid: String, index: Long, chat: String, fromMe: Boolean = false, thread: String? = null, content: String = "words", type: Int = 0) =
        MessageRow(
            uuid = uuid, serverIndex = index, type = type, chat = chat, fromMe = fromMe, sender = """{"alias":"${if (fromMe) "me" else "other"}"}""",
            body = if (thread != null) """{"content":"$content","threadUuid":"$thread"}""" else """{"content":"$content"}""",
            msat = null, timestamp = index, tag = null, paymentHash = null,
        )

    @Test
    fun `threads need our participation, 2 replies in a tribe and words`() {
        val storage = newStorage()
        storage.upsertContact("alice", "Alice", null, isTribe = false, ready = true)
        storage.upsertContact("tribe", "Tribe", null, isTribe = true, ready = true)
        storage.insertMessages(
            listOf(
                // Direct: one reply is enough, we replied.
                threadMsg("d-root", 1, "alice"), threadMsg("d-reply", 2, "alice", fromMe = true, thread = "d-root"),
                // Direct: nobody of ours in it.
                threadMsg("x-root", 3, "alice"), threadMsg("x-reply", 4, "alice", thread = "x-root"),
                // Tribe: our root, one reply only.
                threadMsg("t1-root", 5, "tribe", fromMe = true), threadMsg("t1-reply", 6, "tribe", thread = "t1-root"),
                // Tribe: our root, two replies, one of them wordless (not counted).
                threadMsg("t2-root", 7, "tribe", fromMe = true), threadMsg("t2-a", 8, "tribe", thread = "t2-root"),
                threadMsg("t2-b", 9, "tribe", thread = "t2-root", content = " "),
                // Tribe: our root, two replies with words.
                threadMsg("t3-root", 10, "tribe", fromMe = true), threadMsg("t3-a", 11, "tribe", thread = "t3-root"),
                threadMsg("t3-b", 12, "tribe", thread = "t3-root", content = "", type = 6),
                // Original not stored.
                threadMsg("o-reply", 13, "alice", fromMe = true, thread = "missing"),
            ),
        )

        val threads = storage.threads()

        assertEquals(listOf("t3-root", "d-root"), threads.map { it.root.uuid })
        assertEquals(2, threads[0].count)
        assertEquals(1, threads[1].count)
    }

    @Test
    fun `threads sort by last activity and count unread replies`() {
        val storage = newStorage()
        storage.upsertContact("alice", "Alice", null, isTribe = false, ready = true)
        storage.insertMessages(
            listOf(
                threadMsg("a-root", 1, "alice", fromMe = true), threadMsg("a-1", 2, "alice", thread = "a-root"),
                threadMsg("b-root", 3, "alice", fromMe = true), threadMsg("b-1", 4, "alice", thread = "b-root"),
                threadMsg("a-2", 5, "alice", thread = "a-root"), threadMsg("a-3", 6, "alice", fromMe = true, thread = "a-root"),
            ),
        )
        storage.setRead("alice", index = 2, pending = false)

        val threads = storage.threads()

        assertEquals(listOf("a-root", "b-root"), threads.map { it.root.uuid })
        assertEquals("a-3", threads[0].latest.uuid)
        assertEquals(6L, threads[0].lastTimestamp)
        assertEquals(1L, threads[0].unread) // a-2 only; a-3 is ours
        assertEquals(1L, threads[1].unread)
        assertEquals(2, storage.unreadThreadCount())

        storage.setRead("alice", index = 6, pending = false)
        assertEquals(0, storage.unreadThreadCount())
    }
}
