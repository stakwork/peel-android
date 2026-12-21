package com.sphinx.peel.engine

import java.time.Instant
import kotlinx.coroutines.runBlocking
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class ServerAlertFilterTest {
    private class FakeGraphRunner : GraphStepRunner {
        data class Node(
            val refId: String,
            val name: String,
            val description: String?,
            var docs: String,
        )

        val nodesByName = LinkedHashMap<String, Node>()
        val nodesByRef = LinkedHashMap<String, Node>()
        val children = LinkedHashMap<String, MutableList<String>>()
        val calls = mutableListOf<Pair<String, JSONObject>>()
        var nextId = 1
        var llmOutput: JSONObject? = null
        var failLlm = false
        var failGraphReads = false

        override suspend fun runStep(step: String, arguments: JSONObject): JSONObject {
            calls += step to arguments
            return when (step) {
                "graph/graph-get" -> {
                    if (failGraphReads) throw BoxException("graph offline")
                    if (arguments.optBoolean("owner", false)) {
                        return JSONObject().put("ref_id", "owner_1").put("name", "Paul")
                    }
                    val name = arguments.optString("name")
                    val node = nodesByName[name.lowercase()]
                        ?: return JSONObject().put("error", "not_found: no Concept named $name")
                    val out = JSONObject()
                        .put("ref_id", node.refId)
                        .put("node_type", "Concept")
                        .put("name", node.name)
                        .put(
                            "properties",
                            JSONObject()
                                .put("name", node.name)
                                .put("description", node.description.orEmpty())
                                .put("docs", node.docs),
                        )
                    if (arguments.optString("children") == "PARENT_OF") {
                        val kids = JSONArray()
                        for (childRef in children[node.refId].orEmpty()) {
                            val child = nodesByRef[childRef] ?: continue
                            kids.put(
                                JSONObject()
                                    .put("ref_id", child.refId)
                                    .put("node_type", "Concept")
                                    .put("name", child.name)
                                    .put("description", child.description.orEmpty()),
                            )
                        }
                        out.put("children", kids)
                    }
                    out
                }

                "graph/create-schema" -> JSONObject().put("status", "ok")

                "graph/create-node" -> {
                    val data = arguments.getJSONObject("node_data")
                    val ref = "node_${nextId++}"
                    if (arguments.optString("node_type") == "Concept") {
                        val name = data.getString("name")
                        val node = Node(ref, name, data.optString("description"), data.optString("docs"))
                        nodesByName[name.lowercase()] = node
                        nodesByRef[ref] = node
                    }
                    JSONObject().put("ref_id", ref)
                }

                "graph/create-triplet" -> {
                    val sourceRef = arguments.getString("source_ref_id")
                    val data = arguments.getJSONObject("target_data")
                    val name = data.getString("name")
                    val ref = "concept_${nextId++}"
                    val node = Node(ref, name, data.optString("description"), data.optString("docs"))
                    nodesByName[name.lowercase()] = node
                    nodesByRef[ref] = node
                    children.getOrPut(sourceRef) { mutableListOf() }.add(ref)
                    JSONObject().put("target_ref_id", ref).put("ref_id", ref)
                }

                "graph/edit-node" -> {
                    val ref = arguments.getString("ref_id")
                    val node = nodesByRef[ref]
                    if (node != null) {
                        val nodeData = arguments.optJSONObject("node_data")
                        if (nodeData != null && nodeData.has("docs")) {
                            if (node.docs.isNotEmpty()) {
                                throw BoxException("graph/edit-node refuses node_data.docs when docs already exists")
                            }
                            node.docs = nodeData.getString("docs")
                        }
                        val edits = arguments.optJSONArray("edits")
                        if (edits != null) {
                            for (i in 0 until edits.length()) {
                                val edit = edits.getJSONObject(i)
                                val old = edit.getString("old")
                                val replacement = edit.getString("new")
                                require(node.docs.contains(old)) { "edit old text not found" }
                                node.docs = node.docs.replace(old, replacement)
                            }
                        }
                    }
                    JSONObject().put("ref_id", ref)
                }

                "graph/assert" -> JSONObject().put("edge_ref_id", "edge_${nextId++}")

                "llm" -> {
                    if (failLlm) throw BoxException("model offline")
                    llmOutput ?: JSONObject().put("verdict", "digest").put("reason", "Default stub")
                }

                else -> JSONObject()
            }
        }
    }

    private class SimpleMemoryStore : ServerEventStore {
        val events = LinkedHashMap<String, ServerEvent>()
        val cursors = LinkedHashMap<String, String>()

        private fun key(origin: String, id: String) = "${InboxEnvelope.normalizeOrigin(origin)}#$id"

        override fun ingestServerEvent(envelope: InboxEnvelope, origin: String, rawJson: String, receivedAtMs: Long): ServerEventIngestResult {
            val norm = InboxEnvelope.normalizeOrigin(origin)
            val k = key(norm, envelope.id)
            val existing = events[k]
            val row = ServerEvent(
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
                verdict = ServerEventVerdict.PENDING,
            )
            events[k] = row
            return ServerEventIngestResult(row, created = existing == null, updated = existing != null && envelope.seq > existing.seq, revisionInserted = true)
        }

        override fun ingestServerEventsBatch(items: List<Pair<InboxEnvelope, String>>, origin: String, cursor: String, receivedAtMs: Long): List<ServerEventIngestResult> {
            setServerInboxCursor(origin, cursor, receivedAtMs)
            return items.map { (env, raw) -> ingestServerEvent(env, env.resolvedOrigin(origin), raw, receivedAtMs) }
        }

        override fun ingestLiveServerEvent(envelope: InboxEnvelope, origin: String, rawJson: String, advanceCursor: Boolean, receivedAtMs: Long): ServerEventIngestResult {
            val res = ingestServerEvent(envelope, origin, rawJson, receivedAtMs)
            if (advanceCursor) setServerInboxCursor(origin, envelope.seq.toString(), receivedAtMs)
            return res
        }

        override fun serverInboxCursor(origin: String): String? = cursors[InboxEnvelope.normalizeOrigin(origin)]
        override fun setServerInboxCursor(origin: String, cursor: String, atMs: Long) {
            cursors[InboxEnvelope.normalizeOrigin(origin)] = cursor
        }

        override fun serverEvent(origin: String, id: String): ServerEvent? = events[key(origin, id)]
        override fun serverEventByDedupeKey(origin: String, dedupeKey: String): ServerEvent? =
            events.values.firstOrNull { it.origin == InboxEnvelope.normalizeOrigin(origin) && it.dedupeKey == dedupeKey }

        override fun serverEvents(origin: String?, verdict: ServerEventVerdict?, limit: Int, beforeReceivedAtMs: Long?): List<ServerEvent> =
            events.values.filter {
                (origin == null || it.origin == InboxEnvelope.normalizeOrigin(origin)) &&
                    (verdict == null || it.verdict == verdict)
            }.take(limit)

        override fun serverEventRevisions(origin: String, eventId: String): List<ServerEventRevision> = emptyList()

        override fun updateServerEventVerdict(origin: String, id: String, verdict: ServerEventVerdict, reason: String?, deliveredVia: String?) {
            val k = key(origin, id)
            events[k] = events[k]?.copy(verdict = verdict, verdictReason = reason, deliveredVia = deliveredVia) ?: return
        }

        override fun recordServerEventInteraction(origin: String, id: String, interaction: ServerEventInteraction, atMs: Long): ServerEvent? {
            val k = key(origin, id)
            val cur = events[k] ?: return null
            val updated = cur.copy(userFeedback = interaction.feedback ?: cur.userFeedback, interactedAtMs = atMs)
            events[k] = updated
            return updated
        }

        override fun setServerEventGraphRef(origin: String, id: String, graphRefId: String) {
            val k = key(origin, id)
            events[k] = events[k]?.copy(graphRefId = graphRefId) ?: return
        }

        override fun unpromotedInteractedServerEvents(limit: Int): List<ServerEvent> =
            events.values.filter { it.interactedAtMs != null && it.graphRefId == null }.take(limit)

        override fun archivableSilentServerEvents(olderThanDays: Int, nowMs: Long): List<ServerEvent> = emptyList()
        override fun archiveSilentServerEvents(olderThanDays: Int, nowMs: Long): Int = 0
    }

    private fun sampleEvent(
        origin: String = "https://strut.stakwork.stadeum.ai",
        id: String = "msg_01",
        kind: String = "alert",
        severity: String = "normal",
        title: String = "Routine CI green",
        summary: String? = "All checks passed",
        rawJson: String = "{}",
    ) = ServerEvent(
        origin = origin,
        id = id,
        dedupeKey = null,
        seq = 1,
        kind = kind,
        severity = severity,
        title = title,
        summary = summary,
        rawJson = rawJson,
        receivedAtMs = 1_766_140_800_000L,
        verdict = ServerEventVerdict.PENDING,
    )

    @Test
    fun `Concept naming and feedback line formatting deduplicate per event`() {
        assertEquals("stakwork alerts", ServerAlertNaming.serverConceptName("Stakwork", "https://strut.stakwork.stadeum.ai"))
        assertEquals("infosec alerts", ServerAlertNaming.serverConceptName("Infosec Alerts", "https://infosec.stadeum.ai"))
        assertEquals("stakwork alerts", ServerAlertNaming.serverConceptName(null, "https://strut.stakwork.stadeum.ai"))

        val event = sampleEvent(id = "msg_42", kind = "run", severity = "normal", title = "Nightly CI green")
        val noisyLine = ServerAlertNaming.formatFeedbackLine(event, ServerEventFeedback.NOISY, "routine CI", 1_766_140_800_000L)
        assertTrue(noisyLine.contains("Show less like this (noisy)"))
        assertTrue(noisyLine.contains("event: msg_42)"))

        val docs1 = ServerAlertNaming.appendingFeedbackLine(noisyLine, "msg_42", "## Rules\n- Keep prod loud")
        assertTrue(docs1.contains("## Rules"))
        assertTrue(docs1.contains("## Learned Feedback"))
        assertTrue(docs1.contains(noisyLine))

        val wantedLine = ServerAlertNaming.formatFeedbackLine(event, ServerEventFeedback.WANTED, null, 1_766_140_800_000L)
        val docs2 = ServerAlertNaming.appendingFeedbackLine(wantedLine, "msg_42", docs1)
        assertFalse(docs2.contains("Show less like this (noisy)"))
        assertTrue(docs2.contains("Always alert me for this (wanted)"))
    }

    @Test
    fun `StrutServerAlertConceptStore creates Personal hierarchy and edits existing Concepts via edits`() = runBlocking {
        val runner = FakeGraphRunner()
        val store = StrutServerAlertConceptStore(runner)
        val event1 = sampleEvent(id = "msg_10", kind = "run", title = "Routine CI green")

        val page1 = store.recordFeedback(event1, ServerEventFeedback.NOISY, "stakwork", "ignore CI", 1_766_140_800_000L)
        assertEquals("stakwork alerts", page1.name)
        assertTrue(page1.docs.contains("Show less like this (noisy)"))

        val personal = runner.nodesByName["personal"]
        val serverAlerts = runner.nodesByName["server alerts"]
        val stakworkAlerts = runner.nodesByName["stakwork alerts"]
        assertNotNull(personal)
        assertNotNull(serverAlerts)
        assertNotNull(stakworkAlerts)
        assertTrue(runner.children[personal!!.refId].orEmpty().contains(serverAlerts!!.refId))
        assertTrue(runner.children[serverAlerts.refId].orEmpty().contains(stakworkAlerts!!.refId))

        // Second feedback edits existing Concept using `edits` (never `node_data.docs`).
        val event2 = sampleEvent(id = "msg_11", kind = "proposal", severity = "high", title = "Prod deploy waiting")
        val page2 = store.recordFeedback(event2, ServerEventFeedback.WANTED, "stakwork", null, 1_766_140_900_000L)
        assertTrue(page2.docs.contains("Routine CI green"))
        assertTrue(page2.docs.contains("Prod deploy waiting"))

        val editCalls = runner.calls.filter { it.first == "graph/edit-node" }
        assertEquals(1, editCalls.size)
        assertTrue(editCalls[0].second.has("edits"))
        assertFalse(editCalls[0].second.has("node_data"))

        // Global rule append + readRules exposes both global and per-server pages plus childNames.
        store.appendRule("Only wake me for prod incidents", serverTitle = null, origin = null)
        val rules = store.readRules("stakwork", event1.origin)
        assertTrue(rules.globalPage?.docs?.contains("Only wake me for prod incidents") == true)
        assertTrue(rules.serverPage?.docs?.contains("Prod deploy waiting") == true)
        assertEquals(listOf("stakwork alerts"), rules.childNames)
    }

    @Test
    fun `LocalServerAlertEvaluator evaluates deterministic rules, LLM classification, and offline fallback`() = runBlocking {
        val runner = FakeGraphRunner()
        val conceptStore = StrutServerAlertConceptStore(runner)
        val classifier = StrutLlmAlertClassifier(runner)
        val evaluator = LocalServerAlertEvaluator(conceptStore, classifier)

        // 1. Resolved proposal -> silent without calling LLM.
        val resolvedRaw = """
            {"id":"p1","seq":1,"kind":"proposal","severity":"high","title":"Deploy prod","pointer":{"status":"approved"},"createdAt":"2026-12-19T10:00:00Z","updatedAt":"2026-12-19T10:01:00Z"}
        """.trimIndent()
        val r1 = evaluator.evaluate(sampleEvent(id = "p1", kind = "proposal", severity = "high", title = "Deploy prod", rawJson = resolvedRaw), "stakwork")
        assertEquals(ServerEventVerdict.SILENT, r1.verdict)
        assertFalse(r1.usedModel)
        assertEquals(0, runner.calls.count { it.first == "llm" })

        // 2. Plain-English rule -> LLM classification.
        conceptStore.appendRule("Ignore routine CI green messages", serverTitle = null, origin = null)
        runner.llmOutput = JSONObject().put("verdict", "silent").put("reason", "Routine CI green ignored by rule")
        val r2 = evaluator.evaluate(sampleEvent(id = "ci_1", kind = "run", severity = "normal", title = "CI green on main"), "stakwork")
        assertEquals(ServerEventVerdict.SILENT, r2.verdict)
        assertTrue(r2.usedModel)
        assertEquals(1, runner.calls.count { it.first == "llm" })

        // 3. Offline / LLM failure -> safe fallback without returning PENDING.
        runner.failLlm = true
        val r3 = evaluator.evaluate(sampleEvent(id = "sec_1", kind = "alert", severity = "urgent", title = "Prod outage"), "stakwork")
        assertEquals(ServerEventVerdict.URGENT, r3.verdict)
        assertFalse(r3.usedModel)

        // 4. Graph unreachable -> safe severity/kind fallback.
        runner.failGraphReads = true
        val r4 = evaluator.evaluate(sampleEvent(id = "info_1", kind = "system", severity = "info", title = "Heartbeat"), "stakwork")
        assertEquals(ServerEventVerdict.SILENT, r4.verdict)
        assertFalse(r4.usedModel)
    }

    @Test
    fun `ServerInboxWatcher evaluates fresh events into verdicts without deleting rows and trains Concepts on feedback`() = runBlocking {
        val db = SimpleMemoryStore()
        val runner = FakeGraphRunner()
        val conceptStore = StrutServerAlertConceptStore(runner)
        conceptStore.appendRule("Silence routine CI builds", serverTitle = null, origin = null)
        runner.llmOutput = JSONObject().put("verdict", "silent").put("reason", "Matches routine CI rule")

        val seen = mutableListOf<Pair<String, ServerEventVerdict>>()
        val watcher = ServerInboxWatcher(onEvent = { res -> seen += res.event.id to res.event.verdict })
        watcher.promoter = StrutServerEventPromoter(runner)
        watcher.ruleStore = conceptStore
        watcher.evaluator = LocalServerAlertEvaluator(conceptStore, StrutLlmAlertClassifier(runner))
        watcher.open(db)

        val now = Instant.ofEpochMilli(1_766_140_800_000L)
        val box = BoxLink(
            url = "https://strut.stakwork.stadeum.ai",
            actor = "paul",
            name = "Paul",
            token = "tok",
            exp = now.plusSeconds(3600),
            linkedAt = now,
            renewedAt = now,
        )

        val frame = """
            {
              "event": "inbox.message",
              "message": {
                "id": "msg_eval_1",
                "origin": "https://strut.stakwork.stadeum.ai",
                "seq": 10,
                "kind": "run",
                "severity": "normal",
                "title": "Routine CI green",
                "createdAt": "2026-12-19T12:00:00Z",
                "updatedAt": "2026-12-19T12:00:00Z"
              }
            }
        """.trimIndent()

        val result = watcher.handleRoomFrame(frame, box, caughtUp = true)
        assertEquals(ServerEventVerdict.SILENT, result?.event?.verdict)
        assertEquals("Matches routine CI rule", result?.event?.verdictReason)
        assertEquals(listOf("msg_eval_1" to ServerEventVerdict.SILENT), seen)

        // Raw row is preserved in SQLite even when silently filtered.
        val stored = db.serverEvent(box.url, "msg_eval_1")
        assertNotNull(stored)
        assertEquals(ServerEventVerdict.SILENT, stored?.verdict)

        // Recording NOISY feedback promotes to graph DB AND appends to `stakwork alerts` Concept page.
        val afterNoisy = watcher.recordInteraction(
            origin = box.url,
            id = "msg_eval_1",
            interaction = ServerEventInteraction.NOISY,
            note = "never alert for green CI",
            serverTitleOverride = "stakwork",
        )
        assertNotNull(afterNoisy?.graphRefId)
        assertEquals(ServerEventFeedback.NOISY, afterNoisy?.userFeedback)

        val rules = conceptStore.readRules("stakwork", box.url)
        assertTrue(rules.serverPage?.docs?.contains("Show less like this (noisy)") == true)
        assertTrue(rules.serverPage?.docs?.contains("never alert for green CI") == true)
        watcher.close()
    }
}
