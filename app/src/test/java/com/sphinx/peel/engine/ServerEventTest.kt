package com.sphinx.peel.engine

import java.time.Instant
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class ServerEventTest {
    private fun box(
        url: String = "https://strut.stakwork.stadeum.ai",
        token: String = "tok-1",
    ): BoxLink {
        val now = Instant.ofEpochMilli(1_766_140_800_000L)
        return BoxLink(
            url = url,
            actor = "paul",
            name = "Paul",
            token = token,
            exp = now.plusSeconds(3600),
            linkedAt = now,
            renewedAt = now,
        )
    }

    private fun makeEnvelope(
        id: String = "msg_01",
        dedupeKey: String? = "proposal:prop_123",
        origin: String = "https://strut.stakwork.stadeum.ai",
        seq: Long = 10L,
        kind: String = "proposal",
        severity: String = "high",
        title: String = "Deploy waiting",
        summary: String? = "PR #1430 needs approval",
        sender: String? = "paulitoi-1",
        pointer: JSONObject? = JSONObject().put("proposalId", "prop_123").put("status", "pending"),
    ): Pair<InboxEnvelope, String> {
        val env = InboxEnvelope(
            id = id,
            dedupeKey = dedupeKey,
            origin = origin,
            seq = seq,
            kind = kind,
            severity = severity,
            title = title,
            summary = summary,
            pointerJson = pointer?.toString(),
            sender = sender,
            createdAt = "2026-12-19T10:15:00Z",
            updatedAt = "2026-12-19T10:15:00Z",
        )
        val raw = JSONObject()
            .put("id", id)
            .put("origin", origin)
            .put("seq", seq)
            .put("kind", kind)
            .put("severity", severity)
            .put("title", title)
            .put("createdAt", env.createdAt)
            .put("updatedAt", env.updatedAt)
        if (dedupeKey != null) raw.put("dedupeKey", dedupeKey)
        if (summary != null) raw.put("summary", summary)
        if (sender != null) raw.put("sender", sender)
        if (pointer != null) raw.put("pointer", pointer)
        return env to raw.toString()
    }

    /// In-memory stub implementing [StrutServerEventClient] (simulating Strut's
    /// graph-backed `StrutMessage` upsert, `GET /inbox?full=1`, and `PATCH /inbox/:id`).
    private class StubStrutClient : StrutServerEventClient {
        private var nextSeq = 1L
        private val byDedupeKey = LinkedHashMap<String, String>()
        private val messages = LinkedHashMap<String, JSONObject>()
        val deliverCalls = mutableListOf<JSONObject>()
        val patchCalls = mutableListOf<Pair<String, JSONObject>>()

        override suspend fun deliver(input: JSONObject): JSONObject = synchronized(this) {
            deliverCalls += JSONObject(input.toString())
            val dedupeKey = input.optString("dedupeKey").takeIf { !input.isNull("dedupeKey") && it.isNotEmpty() }
            val existingId = dedupeKey?.let { byDedupeKey[it] }
            val id = existingId ?: "sm_$nextSeq"
            val created = existingId == null
            val seq = nextSeq++

            val existingMeta = existingId?.let { messages[it]?.optJSONObject("meta") }?.let { JSONObject(it.toString()) } ?: JSONObject()
            input.optJSONObject("meta")?.let { incomingMeta ->
                val keys = incomingMeta.keys()
                while (keys.hasNext()) {
                    val k = keys.next()
                    if (incomingMeta.isNull(k)) existingMeta.remove(k) else existingMeta.put(k, incomingMeta.get(k))
                }
            }

            val record = existingId?.let { messages[it] }?.let { JSONObject(it.toString()) } ?: JSONObject()
            record.put("id", id)
            record.put("seq", seq)
            record.put("title", input.optString("title"))
            record.put("kind", input.optString("kind", "alert"))
            record.put("severity", input.optString("severity", "normal"))
            record.put("status", input.optString("status", "open"))
            if (input.has("summary") && !input.isNull("summary")) record.put("summary", input.get("summary"))
            if (input.has("origin") && !input.isNull("origin")) record.put("origin", input.get("origin"))
            if (input.has("originId") && !input.isNull("originId")) record.put("originId", input.get("originId"))
            if (dedupeKey != null) {
                record.put("dedupeKey", dedupeKey)
                byDedupeKey[dedupeKey] = id
            }
            record.put("meta", existingMeta)
            messages[id] = record

            JSONObject()
                .put("id", id)
                .put("seq", seq)
                .put("created", created)
                .put("message", JSONObject(record.toString()))
        }

        override suspend fun listMessages(
            origin: String?,
            status: String?,
            limit: Int,
            beforeSeq: Long?,
        ): List<JSONObject> = synchronized(this) {
            messages.values
                .filter { msg ->
                    (origin == null || msg.optString("origin") == origin) &&
                        (status == null || msg.optString("status") == status)
                }
                .take(limit)
                .map { JSONObject(it.toString()) }
        }

        override suspend fun patchMessage(id: String, patch: JSONObject): JSONObject = synchronized(this) {
            patchCalls += id to JSONObject(patch.toString())
            val record = messages[id] ?: return@synchronized JSONObject().put("id", id)
            val keys = patch.keys()
            while (keys.hasNext()) {
                val k = keys.next()
                if (k == "meta" && patch.optJSONObject("meta") != null) {
                    val metaPatch = patch.getJSONObject("meta")
                    val existingMeta = record.optJSONObject("meta") ?: JSONObject()
                    val mKeys = metaPatch.keys()
                    while (mKeys.hasNext()) {
                        val mk = mKeys.next()
                        if (metaPatch.isNull(mk)) existingMeta.remove(mk) else existingMeta.put(mk, metaPatch.get(mk))
                    }
                    record.put("meta", existingMeta)
                } else if (patch.isNull(k)) {
                    record.remove(k)
                } else {
                    record.put(k, patch.get(k))
                }
            }
            messages[id] = record
            JSONObject(record.toString())
        }
    }

    @Test
    fun `StrutServerEventStore upserts StrutMessage with remote dedupeKey, preserves metadata on updates, and updates in place on interaction`() = runBlocking {
        val client = StubStrutClient()
        val store = StrutServerEventStore(client = client, actor = "owner")
        val origin = "https://strut.stakwork.stadeum.ai"
        val t1 = 1_766_140_800_000L
        val t2 = 1_766_141_400_000L

        val (pending, rawPending) = makeEnvelope(seq = 10L, severity = "high", title = "Deploy waiting")
        val r1 = store.ingest(pending, origin, rawPending, receivedAtMs = t1)
        assertTrue(r1.created)
        assertFalse(r1.updated)
        assertEquals(ServerEventVerdict.PENDING, r1.event.verdict)
        assertEquals(10L, r1.event.seq)
        assertEquals("sm_1", r1.event.graphRefId)

        // Verify deliver payload uses remote:<origin>:<id>, originId, and meta.
        val deliver1 = client.deliverCalls.first()
        assertEquals("remote:$origin:msg_01", deliver1.getString("dedupeKey"))
        assertEquals(origin, deliver1.getString("origin"))
        assertEquals("msg_01", deliver1.getString("originId"))
        assertEquals(10L, deliver1.getJSONObject("meta").getLong("remoteSeq"))
        assertEquals("pending", deliver1.getJSONObject("meta").getString("verdict"))

        // Duplicate delivery of the exact same (origin, id, seq) is idempotent with no extra deliver call.
        val dup = store.ingest(pending, origin, rawPending, receivedAtMs = t1)
        assertFalse(dup.created)
        assertFalse(dup.updated)
        assertFalse(dup.isFresh)
        assertEquals(1, client.deliverCalls.size)

        // Update verdict, delivery channel, and user interaction directly on the StrutMessage node.
        store.updateVerdict(origin, "msg_01", ServerEventVerdict.ALERT, "Important deploy", "banner")
        val interacted = store.recordInteraction(origin, "msg_01", ServerEventInteraction.WANTED, atMs = t1)
        assertEquals("sm_1", interacted?.graphRefId)
        assertEquals(ServerEventFeedback.WANTED, interacted?.userFeedback)
        assertEquals(t1, interacted?.interactedAtMs)
        assertEquals(t1, interacted?.readAtMs)

        // Higher seq upserts latest state only (d2 = a), preserving userFeedback, interactedAtMs, deliveredVia, and graphRefId.
        val (approved, rawApproved) = makeEnvelope(
            seq = 12L,
            severity = "normal",
            title = "Deploy approved",
            pointer = JSONObject().put("proposalId", "prop_123").put("status", "approved"),
        )
        val r2 = store.ingest(approved, origin, rawApproved, receivedAtMs = t2)
        assertFalse(r2.created)
        assertTrue(r2.updated)
        assertEquals("Deploy approved", r2.event.title)
        assertEquals(12L, r2.event.seq)
        assertEquals(ServerEventVerdict.PENDING, r2.event.verdict)
        assertEquals(ServerEventFeedback.WANTED, r2.event.userFeedback)
        assertEquals("banner", r2.event.deliveredVia)
        assertEquals("sm_1", r2.event.graphRefId)
        assertEquals("paulitoi-1", r2.event.decodedEnvelope()?.sender)

        // A fresh StrutServerEventStore instance hydrates the same state from StrutMessage nodes.
        val reloadedStore = StrutServerEventStore(client = client, actor = "owner")
        val reloaded = reloadedStore.event(origin, "msg_01")
        assertEquals("Deploy approved", reloaded?.title)
        assertEquals(12L, reloaded?.seq)
        assertEquals(ServerEventFeedback.WANTED, reloaded?.userFeedback)
        assertEquals("banner", reloaded?.deliveredVia)
        assertEquals("sm_1", reloaded?.graphRefId)
    }

    @Test
    fun `30-day silent retention archives silent un-interacted StrutMessage nodes in place`() = runBlocking {
        val client = StubStrutClient()
        val store = StrutServerEventStore(client = client, actor = "owner")
        val origin = "https://strut.stakwork.stadeum.ai"
        val nowMs = 1_766_140_800_000L
        val oldMs = nowMs - 35L * 24L * 3600L * 1000L
        val recentMs = nowMs - 5L * 24L * 3600L * 1000L

        // 1. Old silent, un-interacted -> archivable
        val (e1, r1) = makeEnvelope(id = "old_silent", seq = 1L)
        store.ingest(e1, origin, r1, receivedAtMs = oldMs)
        store.updateVerdict(origin, "old_silent", ServerEventVerdict.SILENT)

        // 2. Old silent, interacted -> MUST NOT be archived
        val (e2, r2) = makeEnvelope(id = "old_interacted", seq = 2L)
        store.ingest(e2, origin, r2, receivedAtMs = oldMs)
        store.updateVerdict(origin, "old_interacted", ServerEventVerdict.SILENT)
        store.recordInteraction(origin, "old_interacted", ServerEventInteraction.OPENED, atMs = oldMs)

        // 3. Recent silent -> MUST NOT be archived
        val (e3, r3) = makeEnvelope(id = "recent_silent", seq = 3L)
        store.ingest(e3, origin, r3, receivedAtMs = recentMs)
        store.updateVerdict(origin, "recent_silent", ServerEventVerdict.SILENT)

        val archivable = store.archivableSilentEvents(olderThanDays = 30, nowMs = nowMs)
        assertEquals(listOf("old_silent"), archivable.map { it.id })

        val archivedCount = store.archiveSilentEvents(olderThanDays = 30, nowMs = nowMs)
        assertEquals(1, archivedCount)

        // Active listing excludes archived items, while the StrutMessage node itself is archived in place.
        val active = store.events(origin = origin, includeArchived = false, limit = 50)
        assertEquals(setOf("old_interacted", "recent_silent"), active.map { it.id }.toSet())

        val allIncludingArchived = store.events(origin = origin, includeArchived = true, limit = 50)
        val archivedItem = allIncludingArchived.firstOrNull { it.id == "old_silent" }
        assertEquals("archived", archivedItem?.status)
    }

    @Test
    fun `LiveServerEventStore fallback reads live from linked Stadeum GET inbox with zero SQLite storage`() = runBlocking {
        val linked = box()
        val patched = mutableListOf<Pair<String, JSONObject>>()
        val transport = object : ServerInboxTransport {
            override suspend fun fetchChanges(box: BoxLink, cursor: String?, limit: Int): String =
                """{"cursor":"0","messages":[]}"""

            override fun openRoom(box: BoxLink): Flow<String> = emptyFlow()

            override suspend fun fetchInbox(box: BoxLink, limit: Int): String = """
                {
                  "cursor": "9",
                  "messages": [{
                    "id": "remote_9",
                    "origin": "https://strut.stakwork.stadeum.ai",
                    "seq": 9,
                    "kind": "alert",
                    "severity": "urgent",
                    "status": "open",
                    "title": "Build server unreachable",
                    "createdAt": "2026-12-20T10:00:00Z",
                    "updatedAt": "2026-12-20T10:00:00Z"
                  }]
                }
            """.trimIndent()

            override suspend fun patchInboxMessage(box: BoxLink, id: String, patch: JSONObject) {
                patched += id to patch
            }
        }

        val liveStore = LiveServerEventStore(transport = transport, linksProvider = { listOf(linked) })
        val listed = liveStore.events(limit = 50)
        assertEquals(1, listed.size)
        assertEquals("remote_9", listed[0].id)
        assertEquals("Build server unreachable", listed[0].title)
        assertNull(listed[0].graphRefId)

        val updated = liveStore.recordInteraction(
            origin = linked.url,
            id = "remote_9",
            interaction = ServerEventInteraction.APPROVED,
        )
        assertEquals("done", updated?.status)
        assertNotNull(updated?.resolvedAtMs)
        assertEquals("remote_9", patched.firstOrNull()?.first)
    }

    @Test
    fun `parseRoomFrame extracts inbox message with sender and pointer status and ignores other room events`() {
        val frame = """
            {
              "event": "inbox.message",
              "message": {
                "id": "msg_99",
                "dedupeKey": "proposal:prop_99",
                "origin": "https://strut.stakwork.stadeum.ai/",
                "seq": 42,
                "kind": "proposal",
                "severity": "high",
                "title": "Approve PR #759",
                "summary": "Server alert storage",
                "pointer": { "proposalId": "prop_99", "status": "pending" },
                "sender": "paulitoi-1",
                "createdAt": "2026-12-19T12:00:00Z",
                "updatedAt": "2026-12-19T12:00:00Z"
              }
            }
        """.trimIndent()

        val parsed = ServerInboxParser.parseRoomFrame(frame)
        assertNotNull(parsed)
        val (env, rawJson) = parsed!!
        assertEquals("msg_99", env.id)
        assertEquals("proposal:prop_99", env.dedupeKey)
        assertEquals(42L, env.seq)
        assertEquals("paulitoi-1", env.sender)
        assertEquals("https://strut.stakwork.stadeum.ai", InboxEnvelope.normalizeOrigin(env.origin!!))
        assertTrue(rawJson.contains("Approve PR #759"))

        val nonInbox = """{"event":"run.end","runId":"r1","status":"success"}"""
        assertNull(ServerInboxParser.parseRoomFrame(nonInbox))
    }

    @Test
    fun `catchUp paginates, persists to ServerEventStore before firing onEvent, saves device cursor, and renews token once on 401`() = runBlocking {
        val client = StubStrutClient()
        val eventStore = StrutServerEventStore(client = client, actor = "owner")
        val cursorStore = InMemoryServerInboxCursorStore()
        val expiredBox = box(token = "expired-token")
        val freshBox = box(token = "fresh-token")
        // A box this device has read before: its cursor is saved.
        cursorStore.setServerInboxCursor(expiredBox.url, "0", 0L)

        val calls = mutableListOf<Pair<String?, String>>()
        val transport = object : ServerInboxTransport {
            override suspend fun fetchChanges(box: BoxLink, cursor: String?, limit: Int): String {
                calls += cursor to box.token
                if (box.token == "expired-token") {
                    throw ServerInboxException.Unauthorized()
                }
                return if (cursor == "0") {
                    """
                    {
                      "cursor": "1",
                      "reset": false,
                      "more": true,
                      "messages": [{
                        "id": "m1",
                        "origin": "https://strut.stakwork.stadeum.ai",
                        "seq": 1,
                        "kind": "alert",
                        "severity": "normal",
                        "title": "First",
                        "createdAt": "2026-12-19T10:00:00Z",
                        "updatedAt": "2026-12-19T10:00:00Z"
                      }]
                    }
                    """.trimIndent()
                } else {
                    """
                    {
                      "cursor": "2",
                      "reset": false,
                      "more": false,
                      "messages": [{
                        "id": "m2",
                        "origin": "https://strut.stakwork.stadeum.ai",
                        "seq": 2,
                        "kind": "alert",
                        "severity": "urgent",
                        "title": "Second",
                        "createdAt": "2026-12-19T10:05:00Z",
                        "updatedAt": "2026-12-19T10:05:00Z"
                      }]
                    }
                    """.trimIndent()
                }
            }

            override fun openRoom(box: BoxLink): Flow<String> = emptyFlow()
        }

        val seenInCallback = mutableListOf<String>()
        var persistedBeforeCallback = true
        val watcher = ServerInboxWatcher(
            transport = transport,
            renewLink = { freshBox },
            onEvent = { res ->
                if (eventStore.event(res.event.origin, res.event.id) == null) {
                    persistedBeforeCallback = false
                }
                seenInCallback += res.event.id
            },
        )
        watcher.open(cursorStore = cursorStore, store = eventStore)

        val results = watcher.catchUp(expiredBox)
        assertEquals(2, results.size)
        assertEquals(listOf("m1", "m2"), seenInCallback)
        assertTrue(persistedBeforeCallback)
        assertEquals("2", cursorStore.serverInboxCursor(expiredBox.url))
        assertEquals(3, calls.size)
        assertEquals("0" to "expired-token", calls[0])
        assertEquals("0" to "fresh-token", calls[1])
        assertEquals("1" to "fresh-token", calls[2])
        watcher.close()
    }

    /// One page of `/inbox/changes` holding [messages], each `(id, seq, severity)`.
    private fun changesPage(cursor: String, vararg messages: Triple<String, Long, String>): String {
        val items = messages.joinToString(",") { (id, seq, severity) ->
            """{"id":"$id","origin":"https://strut.stakwork.stadeum.ai","seq":$seq,"kind":"job",""" +
                """"severity":"$severity","title":"T $id","createdAt":"2026-12-19T10:00:00Z","updatedAt":"2026-12-19T10:00:00Z"}"""
        }
        return """{"cursor":"$cursor","messages":[$items]}"""
    }

    private class PagedTransport(private val pages: Map<String?, String>) : ServerInboxTransport {
        override suspend fun fetchChanges(box: BoxLink, cursor: String?, limit: Int): String =
            pages[cursor] ?: throw ServerInboxException.HttpStatus(500, null)

        override fun openRoom(box: BoxLink): Flow<String> = emptyFlow()
    }

    private class CountingEvaluator : ServerAlertEvaluator {
        var calls = 0
        override suspend fun evaluate(event: ServerEvent, serverTitle: String?): ServerAlertEvaluation {
            calls++
            return ServerAlertEvaluation(ServerEventVerdict.URGENT, "test")
        }
    }

    @Test
    fun `the first read of a box keeps its backlog silent, and what comes after is evaluated and notified`() = runBlocking {
        val box = box()
        val store = LiveServerEventStore()
        val cursors = InMemoryServerInboxCursorStore()
        val evaluator = CountingEvaluator()
        val notified = mutableListOf<String>()
        val watcher = ServerInboxWatcher(
            transport = PagedTransport(
                mapOf(
                    null to changesPage("2", Triple("old_1", 1L, "urgent"), Triple("old_2", 2L, "high")),
                    "2" to changesPage("3", Triple("new_3", 3L, "urgent")),
                ),
            ),
            onEvent = { notified += it.event.id },
        )
        watcher.evaluator = evaluator
        watcher.open(cursorStore = cursors, store = store)

        watcher.catchUp(box)
        assertTrue(notified.isEmpty())
        assertEquals(0, evaluator.calls)
        val old = store.event(box.url, "old_1")
        assertEquals(ServerEventVerdict.SILENT, old?.verdict)
        assertEquals(ServerInboxWatcher.BACKLOG_REASON, old?.verdictReason)
        assertEquals("2", cursors.serverInboxCursor(box.url))

        watcher.catchUp(box)
        assertEquals(listOf("new_3"), notified)
        assertEquals(1, evaluator.calls)
        watcher.close()
    }

    @Test
    fun `a live frame is filed under the box it came on, whatever origin it names, so catch-up finds it`() = runBlocking {
        val box = box(url = "https://box-a.example")
        val store = LiveServerEventStore()
        val cursors = InMemoryServerInboxCursorStore()
        cursors.setServerInboxCursor(box.url, "4", 0L)
        val message = """{"id":"msg_5","origin":"https://box-b.example","seq":5,"kind":"job",""" +
            """"severity":"urgent","title":"Deploy failed","createdAt":"2026-12-19T10:00:00Z","updatedAt":"2026-12-19T10:00:00Z"}"""
        var notified = 0
        val watcher = ServerInboxWatcher(
            transport = PagedTransport(mapOf("4" to """{"cursor":"5","messages":[$message]}""")),
            onEvent = { notified++ },
        )
        watcher.open(cursorStore = cursors, store = store)

        // Arriving while catch-up still runs, so the cursor stays at 4 and catch-up then
        // returns the same message.
        val live = watcher.handleRoomFrame("""{"event":"inbox.message","message":$message}""", box, caughtUp = false)
        assertEquals("https://box-a.example", live?.event?.origin)
        assertNull(store.event("https://box-b.example", "msg_5"))
        // The same message from catch-up is not new.
        watcher.catchUp(box)
        assertEquals(1, notified)
        watcher.close()
    }

    @Test
    fun `a box whose strut has no inbox yet (404) is tried again in an hour, not every 30 seconds`() = runBlocking {
        val waits = java.util.Collections.synchronizedList(mutableListOf<Long>())
        val noInbox = object : ServerInboxTransport {
            override suspend fun fetchChanges(box: BoxLink, cursor: String?, limit: Int): String =
                throw ServerInboxException.HttpStatus(404, "not found")

            override fun openRoom(box: BoxLink): Flow<String> = emptyFlow()
        }
        val watcher = ServerInboxWatcher(
            transport = noInbox,
            sleepMs = { ms ->
                waits += ms
                kotlinx.coroutines.awaitCancellation()
            },
        )
        watcher.open(cursorStore = InMemoryServerInboxCursorStore(), initialLinks = listOf(box()), store = LiveServerEventStore())
        repeat(200) { if (waits.isEmpty()) Thread.sleep(10) }
        watcher.close()
        assertEquals(listOf(ServerInboxWatcher.NO_INBOX_RETRY_MS), waits.toList())
    }
}
