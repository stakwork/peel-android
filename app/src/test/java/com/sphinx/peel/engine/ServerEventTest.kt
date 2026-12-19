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
    private fun makeBox(
        url: String = "https://strut.stakwork.stadeum.ai",
        token: String = "strut-person.tok1",
    ): BoxLink {
        val now = Instant.ofEpochSecond(1_766_140_800)
        return BoxLink(
            url = url,
            actor = "alice",
            name = "Alice",
            token = token,
            exp = now.plusSeconds(7 * 24 * 3600),
            linkedAt = now,
            renewedAt = now,
        )
    }

    private class InMemoryServerEventStore : ServerEventStore {
        val events = LinkedHashMap<Pair<String, String>, ServerEvent>()
        val revisions = mutableListOf<ServerEventRevision>()
        val cursors = LinkedHashMap<String, String>()
        private var nextRevId = 1L

        override fun ingestServerEvent(
            envelope: InboxEnvelope,
            origin: String,
            rawJson: String,
            receivedAtMs: Long,
        ): ServerEventIngestResult {
            val norm = InboxEnvelope.normalizeOrigin(origin)
            val dupRev = revisions.any { it.origin == norm && it.eventId == envelope.id && it.seq == envelope.seq }
            if (!dupRev) {
                revisions += ServerEventRevision(nextRevId++, norm, envelope.id, envelope.dedupeKey, envelope.seq, rawJson, receivedAtMs)
            }
            val key = norm to envelope.id
            val existing = events[key]
            val created: Boolean
            val updated: Boolean
            if (existing == null) {
                events[key] = ServerEvent(
                    origin = norm,
                    id = envelope.id,
                    dedupeKey = envelope.dedupeKey,
                    seq = envelope.seq,
                    kind = envelope.kind,
                    severity = envelope.severity,
                    title = envelope.title,
                    summary = envelope.summary,
                    rawJson = rawJson,
                    receivedAtMs = receivedAtMs,
                )
                created = true
                updated = false
            } else if (envelope.seq > existing.seq) {
                events[key] = existing.copy(
                    dedupeKey = envelope.dedupeKey,
                    seq = envelope.seq,
                    kind = envelope.kind,
                    severity = envelope.severity,
                    title = envelope.title,
                    summary = envelope.summary,
                    rawJson = rawJson,
                    receivedAtMs = receivedAtMs,
                    verdict = ServerEventVerdict.PENDING,
                    verdictReason = null,
                )
                created = false
                updated = true
            } else {
                created = false
                updated = false
            }
            return ServerEventIngestResult(events.getValue(key), created, updated, !dupRev)
        }

        override fun ingestServerEventsBatch(
            items: List<Pair<InboxEnvelope, String>>,
            origin: String,
            cursor: String,
            receivedAtMs: Long,
        ): List<ServerEventIngestResult> {
            val results = items.map { (env, raw) -> ingestServerEvent(env, origin, raw, receivedAtMs) }
            setServerInboxCursor(origin, cursor, receivedAtMs)
            return results
        }

        override fun ingestLiveServerEvent(
            envelope: InboxEnvelope,
            origin: String,
            rawJson: String,
            advanceCursor: Boolean,
            receivedAtMs: Long,
        ): ServerEventIngestResult {
            val result = ingestServerEvent(envelope, origin, rawJson, receivedAtMs)
            if (advanceCursor) {
                val existingSeq = serverInboxCursor(origin)?.toLongOrNull() ?: 0L
                if (envelope.seq > existingSeq) setServerInboxCursor(origin, envelope.seq.toString(), receivedAtMs)
            }
            return result
        }

        override fun serverInboxCursor(origin: String): String? = cursors[InboxEnvelope.normalizeOrigin(origin)]
        override fun setServerInboxCursor(origin: String, cursor: String, atMs: Long) {
            cursors[InboxEnvelope.normalizeOrigin(origin)] = cursor
        }

        override fun serverEvent(origin: String, id: String): ServerEvent? =
            events[InboxEnvelope.normalizeOrigin(origin) to id]

        override fun serverEventByDedupeKey(origin: String, dedupeKey: String): ServerEvent? =
            events.values.filter { it.origin == InboxEnvelope.normalizeOrigin(origin) && it.dedupeKey == dedupeKey }
                .maxByOrNull { it.seq }

        override fun serverEvents(origin: String?, verdict: ServerEventVerdict?, limit: Int, beforeReceivedAtMs: Long?): List<ServerEvent> =
            events.values.filter {
                (origin == null || it.origin == InboxEnvelope.normalizeOrigin(origin)) &&
                    (verdict == null || it.verdict == verdict) &&
                    (beforeReceivedAtMs == null || it.receivedAtMs < beforeReceivedAtMs)
            }.sortedWith(compareByDescending<ServerEvent> { it.receivedAtMs }.thenByDescending { it.seq }).take(limit)

        override fun serverEventRevisions(origin: String, eventId: String): List<ServerEventRevision> =
            revisions.filter { it.origin == InboxEnvelope.normalizeOrigin(origin) && it.eventId == eventId }.sortedBy { it.seq }

        override fun updateServerEventVerdict(origin: String, id: String, verdict: ServerEventVerdict, reason: String?, deliveredVia: String?) {
            val key = InboxEnvelope.normalizeOrigin(origin) to id
            val cur = events[key] ?: return
            events[key] = cur.copy(verdict = verdict, verdictReason = reason, deliveredVia = deliveredVia ?: cur.deliveredVia)
        }

        override fun recordServerEventInteraction(origin: String, id: String, interaction: ServerEventInteraction, atMs: Long): ServerEvent? {
            val key = InboxEnvelope.normalizeOrigin(origin) to id
            val cur = events[key] ?: return null
            val next = cur.copy(interactedAtMs = atMs, userFeedback = interaction.feedback ?: cur.userFeedback)
            events[key] = next
            return next
        }

        override fun setServerEventGraphRef(origin: String, id: String, graphRefId: String) {
            val key = InboxEnvelope.normalizeOrigin(origin) to id
            val cur = events[key] ?: return
            events[key] = cur.copy(graphRefId = graphRefId)
        }

        override fun unpromotedInteractedServerEvents(limit: Int): List<ServerEvent> =
            events.values.filter { it.interactedAtMs != null && it.graphRefId == null }.sortedBy { it.interactedAtMs }.take(limit)

        override fun archivableSilentServerEvents(olderThanDays: Int, nowMs: Long): List<ServerEvent> {
            val cutoff = ServerEventRetention.cutoffMs(olderThanDays, nowMs) ?: return emptyList()
            return events.values.filter {
                it.verdict == ServerEventVerdict.SILENT && it.interactedAtMs == null && it.graphRefId == null && it.receivedAtMs < cutoff
            }
        }

        override fun archiveSilentServerEvents(olderThanDays: Int, nowMs: Long): Int {
            val doomed = archivableSilentServerEvents(olderThanDays, nowMs)
            for (e in doomed) {
                events.remove(e.origin to e.id)
                revisions.removeAll { it.origin == e.origin && it.eventId == e.id }
            }
            return doomed.size
        }
    }

    @Test
    fun `parses inbox message room frame with sender and pointer and ignores non-inbox frames`() {
        val frame = """
            {
              "event": "inbox.message",
              "message": {
                "id": "msg_42",
                "dedupeKey": "proposal:p_9",
                "origin": "https://strut.stakwork.stadeum.ai",
                "seq": 42,
                "kind": "proposal",
                "severity": "high",
                "title": "Approve release",
                "sender": "tom-1",
                "pointer": { "proposalId": "p_9", "status": "pending" },
                "createdAt": "2026-12-19T10:15:00Z",
                "updatedAt": "2026-12-19T10:15:00Z"
              }
            }
        """.trimIndent()
        val parsed = ServerInboxParser.parseRoomFrame(frame)
        assertNotNull(parsed)
        assertEquals("msg_42", parsed!!.first.id)
        assertEquals("tom-1", parsed.first.sender)
        assertEquals("pending", JSONObject(parsed.first.pointerJson!!).getString("status"))
        assertTrue(parsed.second.contains("Approve release"))

        assertNull(ServerInboxParser.parseRoomFrame("""{"event":"run.end","runId":"r1"}"""))
    }

    @Test
    fun `catchUp paginates, commits to SQLite before firing onEvent, and auto-renews token once on 401`() = runBlocking {
        val store = InMemoryServerEventStore()
        val expired = makeBox(token = "expired-token")
        val fresh = makeBox(token = "fresh-token")
        val calls = mutableListOf<Pair<String, String?>>()

        val page1 = """
            {
              "cursor": "1",
              "more": true,
              "messages": [{
                "id": "msg_1",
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
        val page2 = """
            {
              "cursor": "2",
              "messages": [{
                "id": "msg_2",
                "origin": "https://strut.stakwork.stadeum.ai",
                "seq": 2,
                "kind": "job",
                "severity": "urgent",
                "title": "Second",
                "createdAt": "2026-12-19T10:01:00Z",
                "updatedAt": "2026-12-19T10:01:00Z"
              }]
            }
        """.trimIndent()

        val transport = object : ServerInboxTransport {
            override suspend fun fetchChanges(box: BoxLink, cursor: String?, limit: Int): String {
                calls += box.token to cursor
                if (box.token == "expired-token") throw ServerInboxException.Unauthorized()
                return if (cursor == null) page1 else page2
            }

            override fun openRoom(box: BoxLink): Flow<String> = emptyFlow()
        }

        val seenInCallback = mutableListOf<String>()
        var persistedBeforeCallback = true
        val watcher = ServerInboxWatcher(
            transport = transport,
            renewLink = { fresh },
            onEvent = { res ->
                if (store.serverEvent(res.event.origin, res.event.id) == null) {
                    persistedBeforeCallback = false
                }
                seenInCallback += res.event.id
            },
        )
        watcher.open(store)

        val results = watcher.catchUp(expired)
        assertEquals(listOf("msg_1", "msg_2"), results.map { it.event.id })
        assertEquals(listOf("msg_1", "msg_2"), seenInCallback)
        assertTrue(persistedBeforeCallback)
        assertEquals("2", store.serverInboxCursor(expired.url))
        assertEquals(3, calls.size)
        assertEquals("expired-token", calls[0].first)
        assertEquals("fresh-token", calls[1].first)
        assertEquals("1", calls[2].second)
        watcher.close()
    }

    @Test
    fun `StrutServerEventPromoter creates schema once, creates node and links owner, then edits existing node without duplicating`() = runBlocking {
        val store = InMemoryServerEventStore()
        val origin = "https://strut.stakwork.stadeum.ai"
        val env = InboxEnvelope(
            id = "msg_01",
            dedupeKey = "proposal:prop_123",
            origin = origin,
            seq = 5,
            kind = "proposal",
            severity = "high",
            title = "Prod deploy waiting",
            summary = "PR #1430 passed checks",
            createdAt = "2026-12-19T10:15:00Z",
            updatedAt = "2026-12-19T10:15:00Z",
        )
        store.ingestServerEvent(env, origin, "{}", receivedAtMs = 1_766_140_800_000L)

        val steps = mutableListOf<Pair<String, JSONObject>>()
        val runner = object : GraphStepRunner {
            override suspend fun runStep(step: String, arguments: JSONObject): JSONObject {
                steps += step to arguments
                return when (step) {
                    "graph/create-schema" -> JSONObject().put("status", "ok")
                    "graph/create-node" -> JSONObject().put("ref_id", "alert_ref_100")
                    "graph/edit-node" -> JSONObject().put("ref_id", "alert_ref_100")
                    "graph/graph-get" -> JSONObject().put("ref_id", "owner_ref_1").put("name", "Paul")
                    "graph/assert" -> JSONObject().put("edge_ref_id", "edge_ref_1")
                    else -> JSONObject()
                }
            }
        }

        val promoter = StrutServerEventPromoter(runner)
        val watcher = ServerInboxWatcher()
        watcher.promoter = promoter
        watcher.open(store)

        val first = watcher.recordInteraction(origin, "msg_01", ServerEventInteraction.OPENED, atMs = 1_766_140_900_000L)
        assertEquals("alert_ref_100", first?.graphRefId)
        assertEquals(
            listOf("graph/create-schema", "graph/create-node", "graph/graph-get", "graph/assert"),
            steps.map { it.first },
        )
        assertEquals("ServerAlert", steps[1].second.getString("node_type"))
        assertEquals("owner_ref_1", steps[3].second.getString("source_ref_id"))
        assertEquals("alert_ref_100", steps[3].second.getString("target_ref_id"))
        assertEquals("INTERACTED_WITH_ALERT", steps[3].second.getString("edge_type"))

        // Second interaction reuses graph_ref_id via graph/edit-node and does not duplicate node or re-run create-schema.
        val second = watcher.recordInteraction(origin, "msg_01", ServerEventInteraction.WANTED, atMs = 1_766_141_000_000L)
        assertEquals("alert_ref_100", second?.graphRefId)
        assertEquals(ServerEventFeedback.WANTED, second?.userFeedback)
        assertEquals(
            listOf("graph/edit-node", "graph/graph-get", "graph/assert"),
            steps.drop(4).map { it.first },
        )
        assertEquals("alert_ref_100", steps[4].second.getString("ref_id"))
        watcher.close()
    }

    @Test
    fun `toWebSocketUrl maps https to wss and http to ws`() {
        assertEquals("wss://strut.example.com/rooms", OkHttpServerInboxTransport.toWebSocketUrl("https://strut.example.com/rooms"))
        assertEquals("ws://127.0.0.1:3000/rooms", OkHttpServerInboxTransport.toWebSocketUrl("http://127.0.0.1:3000/rooms"))
    }
}
