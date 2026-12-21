package com.sphinx.peel.storage

import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class StorageServerEventsTest {
    private fun newStorage(account: String = "server-events-${System.nanoTime()}") =
        Storage(ApplicationProvider.getApplicationContext(), account = account)

    private fun existingAlertTables(db: SQLiteDatabase): List<String> =
        db.rawQuery(
            "SELECT name FROM sqlite_master WHERE type = 'table' AND name IN ('server_event', 'server_event_revision', 'server_inbox_cursor')",
            null,
        ).use { cursor ->
            buildList {
                while (cursor.moveToNext()) add(cursor.getString(0))
            }
        }

    @Test
    fun `fresh v27 database has no SQLite server alert tables and stores cursors in device setting`() {
        val account = "fresh-v27-${System.nanoTime()}"
        val context = ApplicationProvider.getApplicationContext<android.content.Context>()
        val storage = Storage(context, account = account)

        // Verify device-local cursor persistence with origin normalization across multiple servers.
        val originA = "https://strut.stakwork.stadeum.ai/"
        val originB = "https://ops.example.com"
        assertNull(storage.serverInboxCursor(originA))
        storage.setServerInboxCursor(originA, "42")
        storage.setServerInboxCursor(originB, "9")
        assertEquals("42", storage.serverInboxCursor("https://strut.stakwork.stadeum.ai"))
        assertEquals("9", storage.serverInboxCursor("https://ops.example.com/"))

        // Verify the setting key is device-local (`device.server_inbox_cursor`).
        assertTrue(storage.value(Setting.DEVICE_SERVER_INBOX_CURSOR)?.contains("\"42\"") == true)

        // Verify none of the obsolete SQLite alert tables exist.
        val db = context.openOrCreateDatabase("peel-$account.db", android.content.Context.MODE_PRIVATE, null)
        db.use {
            assertEquals(Storage.VERSION, it.version)
            assertTrue(existingAlertTables(it).isEmpty())
        }
    }

    @Test
    fun `migration v27 drops legacy v25 server_event, server_event_revision, and server_inbox_cursor tables`() {
        val account = "upgrade-v25-to-v27-${System.nanoTime()}"
        val context = ApplicationProvider.getApplicationContext<android.content.Context>()
        val dbName = "peel-$account.db"

        // Seed a legacy v25 database containing the three obsolete server alert tables.
        val legacyHelper = object : SQLiteOpenHelper(context, dbName, null, 25) {
            override fun onCreate(db: SQLiteDatabase) {
                db.execSQL("CREATE TABLE coreState (key TEXT PRIMARY KEY NOT NULL, value BLOB NOT NULL)")
                db.execSQL("CREATE TABLE setting (key TEXT PRIMARY KEY NOT NULL, value TEXT NOT NULL)")
                // v26 adds a column to `contact`, so the seed needs the table.
                db.execSQL("CREATE TABLE contact (pubkey TEXT PRIMARY KEY NOT NULL)")
                db.execSQL("CREATE TABLE server_event (origin TEXT NOT NULL, id TEXT NOT NULL, PRIMARY KEY (origin, id))")
                db.execSQL("CREATE TABLE server_event_revision (revision_id INTEGER PRIMARY KEY AUTOINCREMENT, origin TEXT NOT NULL, event_id TEXT NOT NULL)")
                db.execSQL("CREATE TABLE server_inbox_cursor (origin TEXT PRIMARY KEY NOT NULL, cursor TEXT NOT NULL, updated_at INTEGER NOT NULL)")
                db.execSQL("INSERT INTO server_event VALUES ('https://a.example', 'm1')")
                db.execSQL("INSERT INTO server_event_revision (origin, event_id) VALUES ('https://a.example', 'm1')")
                db.execSQL("INSERT INTO server_inbox_cursor VALUES ('https://a.example', '10', 1000)")
            }

            override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) {}
        }
        legacyHelper.writableDatabase.use { db ->
            assertEquals(3, existingAlertTables(db).size)
        }
        legacyHelper.close()

        // Opening Storage upgrades to v27 (v26 adds the pin column) and drops all three tables.
        val storage = Storage(context, account = account)
        storage.setServerInboxCursor("https://a.example", "11")
        assertEquals("11", storage.serverInboxCursor("https://a.example"))

        val upgraded = context.openOrCreateDatabase(dbName, android.content.Context.MODE_PRIVATE, null)
        upgraded.use { db ->
            assertEquals(Storage.VERSION, db.version)
            assertTrue(existingAlertTables(db).isEmpty())
        }
    }
}
