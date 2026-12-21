package com.sphinx.peel.storage

import android.content.ContentValues
import android.database.Cursor
import android.database.sqlite.SQLiteDatabase
import com.sphinx.peel.engine.InboxEnvelope
import com.sphinx.peel.engine.ServerEvent
import com.sphinx.peel.engine.ServerEventFeedback
import com.sphinx.peel.engine.ServerEventIngestResult
import com.sphinx.peel.engine.ServerEventInteraction
import com.sphinx.peel.engine.ServerEventRetention
import com.sphinx.peel.engine.ServerEventRevision
import com.sphinx.peel.engine.ServerEventVerdict

/// SQLite implementation for `server_event`, `server_event_revision`, and
/// `server_inbox_cursor` (schema `v25`; matches PeelCore migration `v49`).
internal object StorageServerEvents {
    fun createTables(db: SQLiteDatabase) {
        db.execSQL(
            """
            CREATE TABLE IF NOT EXISTS server_event (
                origin TEXT NOT NULL,
                id TEXT NOT NULL,
                dedupe_key TEXT,
                seq INTEGER NOT NULL,
                kind TEXT NOT NULL,
                severity TEXT NOT NULL,
                title TEXT NOT NULL,
                summary TEXT,
                raw_json TEXT NOT NULL,
                received_at INTEGER NOT NULL,
                verdict TEXT NOT NULL DEFAULT 'pending',
                verdict_reason TEXT,
                delivered_via TEXT,
                user_feedback TEXT,
                interacted_at INTEGER,
                graph_ref_id TEXT,
                PRIMARY KEY (origin, id)
            )
            """.trimIndent(),
        )
        db.execSQL("CREATE INDEX IF NOT EXISTS server_event_origin_seq ON server_event (origin, seq)")
        db.execSQL("CREATE INDEX IF NOT EXISTS server_event_received_at ON server_event (received_at DESC)")
        db.execSQL("CREATE INDEX IF NOT EXISTS server_event_origin_dedupe ON server_event (origin, dedupe_key) WHERE dedupe_key IS NOT NULL")
        db.execSQL("CREATE INDEX IF NOT EXISTS server_event_verdict_received ON server_event (verdict, received_at)")

        db.execSQL(
            """
            CREATE TABLE IF NOT EXISTS server_event_revision (
                revision_id INTEGER PRIMARY KEY AUTOINCREMENT,
                origin TEXT NOT NULL,
                event_id TEXT NOT NULL,
                dedupe_key TEXT,
                seq INTEGER NOT NULL,
                raw_json TEXT NOT NULL,
                received_at INTEGER NOT NULL,
                UNIQUE (origin, event_id, seq)
            )
            """.trimIndent(),
        )
        db.execSQL("CREATE INDEX IF NOT EXISTS server_event_revision_event ON server_event_revision (origin, event_id, seq)")

        db.execSQL(
            """
            CREATE TABLE IF NOT EXISTS server_inbox_cursor (
                origin TEXT PRIMARY KEY NOT NULL,
                cursor TEXT NOT NULL,
                updated_at INTEGER NOT NULL
            )
            """.trimIndent(),
        )
    }

    fun ingest(
        db: SQLiteDatabase,
        envelope: InboxEnvelope,
        origin: String,
        rawJson: String,
        receivedAtMs: Long,
    ): ServerEventIngestResult {
        val normalized = InboxEnvelope.normalizeOrigin(origin)
        db.beginTransaction()
        try {
            val result = ingestInTx(db, envelope, normalized, rawJson, receivedAtMs)
            db.setTransactionSuccessful()
            return result
        } finally {
            db.endTransaction()
        }
    }

    fun ingestBatch(
        db: SQLiteDatabase,
        items: List<Pair<InboxEnvelope, String>>,
        origin: String,
        cursor: String,
        receivedAtMs: Long,
    ): List<ServerEventIngestResult> {
        val normalized = InboxEnvelope.normalizeOrigin(origin)
        db.beginTransaction()
        try {
            val results = items.map { (env, raw) ->
                ingestInTx(db, env, normalized, raw, receivedAtMs)
            }
            writeCursorInTx(db, normalized, cursor, receivedAtMs)
            db.setTransactionSuccessful()
            return results
        } finally {
            db.endTransaction()
        }
    }

    fun ingestLive(
        db: SQLiteDatabase,
        envelope: InboxEnvelope,
        origin: String,
        rawJson: String,
        advanceCursor: Boolean,
        receivedAtMs: Long,
    ): ServerEventIngestResult {
        val normalized = InboxEnvelope.normalizeOrigin(origin)
        db.beginTransaction()
        try {
            val result = ingestInTx(db, envelope, normalized, rawJson, receivedAtMs)
            if (advanceCursor) {
                val existingSeq = readCursor(db, normalized)?.toLongOrNull() ?: 0L
                if (envelope.seq > existingSeq) {
                    writeCursorInTx(db, normalized, envelope.seq.toString(), receivedAtMs)
                }
            }
            db.setTransactionSuccessful()
            return result
        } finally {
            db.endTransaction()
        }
    }

    fun readCursor(db: SQLiteDatabase, origin: String): String? {
        val normalized = InboxEnvelope.normalizeOrigin(origin)
        return db.rawQuery(
            "SELECT cursor FROM server_inbox_cursor WHERE origin = ?",
            arrayOf(normalized),
        ).use { c -> if (c.moveToFirst()) c.getString(0) else null }
    }

    fun writeCursor(db: SQLiteDatabase, origin: String, cursor: String, atMs: Long) {
        val normalized = InboxEnvelope.normalizeOrigin(origin)
        writeCursorInTx(db, normalized, cursor, atMs)
    }

    fun getEvent(db: SQLiteDatabase, origin: String, id: String): ServerEvent? {
        val normalized = InboxEnvelope.normalizeOrigin(origin)
        return db.rawQuery(
            "SELECT * FROM server_event WHERE origin = ? AND id = ?",
            arrayOf(normalized, id),
        ).use { c -> if (c.moveToFirst()) eventFromCursor(c) else null }
    }

    fun getEventByDedupeKey(db: SQLiteDatabase, origin: String, dedupeKey: String): ServerEvent? {
        val normalized = InboxEnvelope.normalizeOrigin(origin)
        return db.rawQuery(
            "SELECT * FROM server_event WHERE origin = ? AND dedupe_key = ? ORDER BY seq DESC LIMIT 1",
            arrayOf(normalized, dedupeKey),
        ).use { c -> if (c.moveToFirst()) eventFromCursor(c) else null }
    }

    fun listEvents(
        db: SQLiteDatabase,
        origin: String?,
        verdict: ServerEventVerdict?,
        limit: Int,
        beforeReceivedAtMs: Long?,
    ): List<ServerEvent> {
        val clauses = mutableListOf<String>()
        val args = mutableListOf<String>()
        if (origin != null) {
            clauses += "origin = ?"
            args += InboxEnvelope.normalizeOrigin(origin)
        }
        if (verdict != null) {
            clauses += "verdict = ?"
            args += verdict.raw
        }
        if (beforeReceivedAtMs != null) {
            clauses += "received_at < ?"
            args += beforeReceivedAtMs.toString()
        }
        val where = if (clauses.isEmpty()) "" else " WHERE " + clauses.joinToString(" AND ")
        args += maxOf(1, limit).toString()
        return db.rawQuery(
            "SELECT * FROM server_event$where ORDER BY received_at DESC, seq DESC LIMIT ?",
            args.toTypedArray(),
        ).use { c ->
            buildList { while (c.moveToNext()) add(eventFromCursor(c)) }
        }
    }

    fun summaryForOrigin(db: SQLiteDatabase, origin: String, sinceMs: Long): com.sphinx.peel.engine.ServerEventCounts {
        val normalized = InboxEnvelope.normalizeOrigin(origin)
        return db.rawQuery(
            """
            SELECT
                COUNT(*) AS total_saved,
                COALESCE(SUM(CASE WHEN received_at >= ? AND verdict IN ('alert', 'urgent') THEN 1 ELSE 0 END), 0) AS allowed_today,
                COALESCE(SUM(CASE WHEN verdict = 'silent' THEN 1 ELSE 0 END), 0) AS silent_saved
            FROM server_event
            WHERE origin = ?
            """.trimIndent(),
            arrayOf(sinceMs.toString(), normalized),
        ).use { c ->
            if (!c.moveToFirst()) return@use com.sphinx.peel.engine.ServerEventCounts.ZERO
            com.sphinx.peel.engine.ServerEventCounts(
                allowedToday = c.getInt(c.getColumnIndexOrThrow("allowed_today")),
                totalSaved = c.getInt(c.getColumnIndexOrThrow("total_saved")),
                silentSaved = c.getInt(c.getColumnIndexOrThrow("silent_saved")),
            )
        }
    }

    fun summaries(db: SQLiteDatabase, sinceMs: Long): Map<String, com.sphinx.peel.engine.ServerEventCounts> {
        return db.rawQuery(
            """
            SELECT
                origin,
                COUNT(*) AS total_saved,
                COALESCE(SUM(CASE WHEN received_at >= ? AND verdict IN ('alert', 'urgent') THEN 1 ELSE 0 END), 0) AS allowed_today,
                COALESCE(SUM(CASE WHEN verdict = 'silent' THEN 1 ELSE 0 END), 0) AS silent_saved
            FROM server_event
            GROUP BY origin
            """.trimIndent(),
            arrayOf(sinceMs.toString()),
        ).use { c ->
            val out = LinkedHashMap<String, com.sphinx.peel.engine.ServerEventCounts>()
            while (c.moveToNext()) {
                val origin = c.getString(c.getColumnIndexOrThrow("origin"))
                out[origin] = com.sphinx.peel.engine.ServerEventCounts(
                    allowedToday = c.getInt(c.getColumnIndexOrThrow("allowed_today")),
                    totalSaved = c.getInt(c.getColumnIndexOrThrow("total_saved")),
                    silentSaved = c.getInt(c.getColumnIndexOrThrow("silent_saved")),
                )
            }
            out
        }
    }

    fun listRevisions(db: SQLiteDatabase, origin: String, eventId: String): List<ServerEventRevision> {
        val normalized = InboxEnvelope.normalizeOrigin(origin)
        return db.rawQuery(
            """
            SELECT revision_id, origin, event_id, dedupe_key, seq, raw_json, received_at
            FROM server_event_revision
            WHERE origin = ? AND event_id = ?
            ORDER BY seq ASC, revision_id ASC
            """.trimIndent(),
            arrayOf(normalized, eventId),
        ).use { c ->
            buildList {
                while (c.moveToNext()) {
                    add(
                        ServerEventRevision(
                            revisionId = c.getLong(0),
                            origin = c.getString(1),
                            eventId = c.getString(2),
                            dedupeKey = if (c.isNull(3)) null else c.getString(3),
                            seq = c.getLong(4),
                            rawJson = c.getString(5),
                            receivedAtMs = c.getLong(6),
                        ),
                    )
                }
            }
        }
    }

    fun updateVerdict(
        db: SQLiteDatabase,
        origin: String,
        id: String,
        verdict: ServerEventVerdict,
        reason: String?,
        deliveredVia: String?,
    ) {
        val normalized = InboxEnvelope.normalizeOrigin(origin)
        val cv = ContentValues().apply {
            put("verdict", verdict.raw)
            put("verdict_reason", reason)
            if (deliveredVia != null) put("delivered_via", deliveredVia)
        }
        db.update("server_event", cv, "origin = ? AND id = ?", arrayOf(normalized, id))
    }

    fun setDeliveredVia(db: SQLiteDatabase, origin: String, id: String, deliveredVia: String) {
        val normalized = InboxEnvelope.normalizeOrigin(origin)
        val cv = ContentValues().apply { put("delivered_via", deliveredVia) }
        db.update("server_event", cv, "origin = ? AND id = ?", arrayOf(normalized, id))
    }

    fun recordInteraction(
        db: SQLiteDatabase,
        origin: String,
        id: String,
        interaction: ServerEventInteraction,
        atMs: Long,
    ): ServerEvent? {
        val normalized = InboxEnvelope.normalizeOrigin(origin)
        val cv = ContentValues().apply {
            put("interacted_at", atMs)
            interaction.feedback?.let { put("user_feedback", it.raw) }
        }
        db.update("server_event", cv, "origin = ? AND id = ?", arrayOf(normalized, id))
        return getEvent(db, normalized, id)
    }

    fun setGraphRef(db: SQLiteDatabase, origin: String, id: String, graphRefId: String) {
        val normalized = InboxEnvelope.normalizeOrigin(origin)
        val cv = ContentValues().apply { put("graph_ref_id", graphRefId) }
        db.update("server_event", cv, "origin = ? AND id = ?", arrayOf(normalized, id))
    }

    fun unpromotedInteracted(db: SQLiteDatabase, limit: Int): List<ServerEvent> =
        db.rawQuery(
            """
            SELECT * FROM server_event
            WHERE interacted_at IS NOT NULL AND graph_ref_id IS NULL
            ORDER BY interacted_at ASC
            LIMIT ?
            """.trimIndent(),
            arrayOf(maxOf(1, limit).toString()),
        ).use { c ->
            buildList { while (c.moveToNext()) add(eventFromCursor(c)) }
        }

    fun archivableSilent(db: SQLiteDatabase, olderThanDays: Int, nowMs: Long): List<ServerEvent> {
        val cutoff = ServerEventRetention.cutoffMs(olderThanDays, nowMs) ?: return emptyList()
        return db.rawQuery(
            """
            SELECT * FROM server_event
            WHERE verdict = 'silent'
              AND interacted_at IS NULL
              AND graph_ref_id IS NULL
              AND received_at < ?
            ORDER BY received_at ASC
            """.trimIndent(),
            arrayOf(cutoff.toString()),
        ).use { c ->
            buildList { while (c.moveToNext()) add(eventFromCursor(c)) }
        }
    }

    fun archiveSilent(db: SQLiteDatabase, olderThanDays: Int, nowMs: Long): Int {
        val cutoff = ServerEventRetention.cutoffMs(olderThanDays, nowMs) ?: return 0
        db.beginTransaction()
        try {
            val doomed = db.rawQuery(
                """
                SELECT origin, id FROM server_event
                WHERE verdict = 'silent'
                  AND interacted_at IS NULL
                  AND graph_ref_id IS NULL
                  AND received_at < ?
                """.trimIndent(),
                arrayOf(cutoff.toString()),
            ).use { c ->
                buildList { while (c.moveToNext()) add(c.getString(0) to c.getString(1)) }
            }
            for ((origin, id) in doomed) {
                db.delete("server_event_revision", "origin = ? AND event_id = ?", arrayOf(origin, id))
                db.delete("server_event", "origin = ? AND id = ?", arrayOf(origin, id))
            }
            db.setTransactionSuccessful()
            return doomed.size
        } finally {
            db.endTransaction()
        }
    }

    // Internal helpers

    private fun ingestInTx(
        db: SQLiteDatabase,
        envelope: InboxEnvelope,
        origin: String,
        rawJson: String,
        receivedAtMs: Long,
    ): ServerEventIngestResult {
        val revCv = ContentValues().apply {
            put("origin", origin)
            put("event_id", envelope.id)
            put("dedupe_key", envelope.dedupeKey)
            put("seq", envelope.seq)
            put("raw_json", rawJson)
            put("received_at", receivedAtMs)
        }
        val insertedRowId = db.insertWithOnConflict(
            "server_event_revision",
            null,
            revCv,
            SQLiteDatabase.CONFLICT_IGNORE,
        )
        val revisionInserted = insertedRowId != -1L

        val existing = getEvent(db, origin, envelope.id)
        val created: Boolean
        val updated: Boolean
        if (existing != null) {
            if (envelope.seq > existing.seq) {
                val updateCv = ContentValues().apply {
                    put("dedupe_key", envelope.dedupeKey)
                    put("seq", envelope.seq)
                    put("kind", envelope.kind)
                    put("severity", envelope.severity)
                    put("title", envelope.title)
                    put("summary", envelope.summary)
                    put("raw_json", rawJson)
                    put("received_at", receivedAtMs)
                    put("verdict", ServerEventVerdict.PENDING.raw)
                    putNull("verdict_reason")
                }
                db.update("server_event", updateCv, "origin = ? AND id = ?", arrayOf(origin, envelope.id))
                created = false
                updated = true
            } else {
                created = false
                updated = false
            }
        } else {
            val insertCv = ContentValues().apply {
                put("origin", origin)
                put("id", envelope.id)
                put("dedupe_key", envelope.dedupeKey)
                put("seq", envelope.seq)
                put("kind", envelope.kind)
                put("severity", envelope.severity)
                put("title", envelope.title)
                put("summary", envelope.summary)
                put("raw_json", rawJson)
                put("received_at", receivedAtMs)
                put("verdict", ServerEventVerdict.PENDING.raw)
            }
            db.insertOrThrow("server_event", null, insertCv)
            created = true
            updated = false
        }

        val current = getEvent(db, origin, envelope.id)!!
        return ServerEventIngestResult(
            event = current,
            created = created,
            updated = updated,
            revisionInserted = revisionInserted,
        )
    }

    private fun writeCursorInTx(db: SQLiteDatabase, origin: String, cursor: String, atMs: Long) {
        val cv = ContentValues().apply {
            put("origin", origin)
            put("cursor", cursor)
            put("updated_at", atMs)
        }
        db.insertWithOnConflict("server_inbox_cursor", null, cv, SQLiteDatabase.CONFLICT_REPLACE)
    }

    private fun eventFromCursor(c: Cursor): ServerEvent {
        fun optString(col: String): String? {
            val idx = c.getColumnIndexOrThrow(col)
            return if (c.isNull(idx)) null else c.getString(idx)
        }
        fun optLong(col: String): Long? {
            val idx = c.getColumnIndexOrThrow(col)
            return if (c.isNull(idx)) null else c.getLong(idx)
        }
        return ServerEvent(
            origin = c.getString(c.getColumnIndexOrThrow("origin")),
            id = c.getString(c.getColumnIndexOrThrow("id")),
            dedupeKey = optString("dedupe_key"),
            seq = c.getLong(c.getColumnIndexOrThrow("seq")),
            kind = c.getString(c.getColumnIndexOrThrow("kind")),
            severity = c.getString(c.getColumnIndexOrThrow("severity")),
            title = c.getString(c.getColumnIndexOrThrow("title")),
            summary = optString("summary"),
            rawJson = c.getString(c.getColumnIndexOrThrow("raw_json")),
            receivedAtMs = c.getLong(c.getColumnIndexOrThrow("received_at")),
            verdict = ServerEventVerdict.fromRaw(optString("verdict")),
            verdictReason = optString("verdict_reason"),
            deliveredVia = optString("delivered_via"),
            userFeedback = ServerEventFeedback.fromRaw(optString("user_feedback")),
            interactedAtMs = optLong("interacted_at"),
            graphRefId = optString("graph_ref_id"),
        )
    }
}
