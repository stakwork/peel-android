package com.sphinx.peel.storage

import androidx.test.core.app.ApplicationProvider
import com.sphinx.peel.engine.InboxEnvelope
import com.sphinx.peel.engine.ServerEventFeedback
import com.sphinx.peel.engine.ServerEventInteraction
import com.sphinx.peel.engine.ServerEventVerdict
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
class StorageServerEventsTest {
    private fun newStorage(account: String = "server-events-${System.nanoTime()}") =
        Storage(ApplicationProvider.getApplicationContext(), account = account)

    private fun envelope(
        id: String = "msg_01",
        dedupeKey: String? = "proposal:prop_123",
        origin: String = "https://strut.stakwork.stadeum.ai",
        seq: Long = 10L,
        kind: String = "proposal",
        severity: String = "high",
        title: String = "Deploy waiting",
        summary: String? = "PR #1430 needs approval",
        status: String = "pending",
        sender: String? = "paulitoi-1",
    ): Pair<InboxEnvelope, String> {
        val pointer = JSONObject().put("proposalId", "prop_123").put("status", status)
        val env = InboxEnvelope(
            id = id,
            dedupeKey = dedupeKey,
            origin = origin,
            seq = seq,
            kind = kind,
            severity = severity,
            title = title,
            summary = summary,
            pointerJson = pointer.toString(),
            sender = sender,
            createdAt = "2026-12-19T10:15:00Z",
            updatedAt = "2026-12-19T10:15:00Z",
        )
        val raw = JSONObject()
            .put("id", id)
            .put("dedupeKey", dedupeKey)
            .put("origin", origin)
            .put("seq", seq)
            .put("kind", kind)
            .put("severity", severity)
            .put("title", title)
            .put("summary", summary)
            .put("sender", sender)
            .put("pointer", pointer)
            .put("createdAt", env.createdAt)
            .put("updatedAt", env.updatedAt)
            .toString()
        return env to raw
    }

    @Test
    fun `append-only log keeps latest snapshot and immutable revision history on dedupeKey updates`() {
        val storage = newStorage()
        val origin = "https://strut.stakwork.stadeum.ai"
        val t1 = 1_766_140_800_000L
        val t2 = 1_766_141_400_000L

        val (pending, rawPending) = envelope(seq = 10L, title = "Deploy waiting", status = "pending")
        val r1 = storage.ingestServerEvent(pending, origin, rawPending, receivedAtMs = t1)
        assertTrue(r1.created)
        assertFalse(r1.updated)
        assertTrue(r1.revisionInserted)
        assertEquals(ServerEventVerdict.PENDING, r1.event.verdict)

        // Duplicate (origin, id, seq) is idempotent.
        val dup = storage.ingestServerEvent(pending, origin, rawPending, receivedAtMs = t1)
        assertFalse(dup.created)
        assertFalse(dup.updated)
        assertFalse(dup.revisionInserted)
        assertFalse(dup.isFresh)

        // Record interaction, graph_ref_id, and verdict before server updates the proposal.
        storage.recordServerEventInteraction(origin, "msg_01", ServerEventInteraction.WANTED, atMs = t1)
        storage.setServerEventGraphRef(origin, "msg_01", "node_alert_1")
        storage.updateServerEventVerdict(origin, "msg_01", ServerEventVerdict.ALERT, reason = "Important deploy", deliveredVia = "banner")

        // Proposal lifecycle update arrives with higher seq: snapshot advances while preserving user interaction & graph_ref_id.
        val (approved, rawApproved) = envelope(seq = 12L, severity = "normal", title = "Deploy approved", status = "approved")
        val r2 = storage.ingestServerEvent(approved, origin, rawApproved, receivedAtMs = t2)
        assertFalse(r2.created)
        assertTrue(r2.updated)
        assertTrue(r2.revisionInserted)
        assertEquals("Deploy approved", r2.event.title)
        assertEquals(12L, r2.event.seq)
        assertEquals(ServerEventVerdict.PENDING, r2.event.verdict)
        assertEquals(ServerEventFeedback.WANTED, r2.event.userFeedback)
        assertEquals("node_alert_1", r2.event.graphRefId)
        assertEquals("banner", r2.event.deliveredVia)
        assertEquals("approved", r2.event.decodedEnvelope()?.proposalStatus)
        assertEquals("paulitoi-1", r2.event.decodedEnvelope()?.sender)

        val revisions = storage.serverEventRevisions(origin, "msg_01")
        assertEquals(listOf(10L, 12L), revisions.map { it.seq })
        assertTrue(revisions[0].rawJson.contains("Deploy waiting"))
        assertTrue(revisions[1].rawJson.contains("Deploy approved"))
    }

    @Test
    fun `cursor persistence and 30-day silent retention archiving`() {
        val storage = newStorage()
        val origin = "https://strut.stakwork.stadeum.ai"
        val nowMs = 1_766_140_800_000L
        val oldMs = nowMs - 35L * 24 * 60 * 60 * 1000
        val recentMs = nowMs - 5L * 24 * 60 * 60 * 1000

        assertNull(storage.serverInboxCursor(origin))
        val (e1, raw1) = envelope(id = "old_silent", dedupeKey = null, seq = 1L)
        storage.ingestServerEventsBatch(listOf(e1 to raw1), origin, cursor = "1", receivedAtMs = oldMs)
        assertEquals("1", storage.serverInboxCursor(origin))
        storage.updateServerEventVerdict(origin, "old_silent", ServerEventVerdict.SILENT)

        val (e2, raw2) = envelope(id = "old_interacted", dedupeKey = null, seq = 2L)
        storage.ingestServerEvent(e2, origin, raw2, receivedAtMs = oldMs)
        storage.updateServerEventVerdict(origin, "old_interacted", ServerEventVerdict.SILENT)
        storage.recordServerEventInteraction(origin, "old_interacted", ServerEventInteraction.OPENED, atMs = oldMs)

        val (e3, raw3) = envelope(id = "recent_silent", dedupeKey = null, seq = 3L)
        storage.ingestServerEvent(e3, origin, raw3, receivedAtMs = recentMs)
        storage.updateServerEventVerdict(origin, "recent_silent", ServerEventVerdict.SILENT)

        // Unpromoted interacted query returns old_interacted.
        assertEquals(listOf("old_interacted"), storage.unpromotedInteractedServerEvents().map { it.id })

        // 30-day silent retention only targets old_silent.
        assertEquals(listOf("old_silent"), storage.archivableSilentServerEvents(olderThanDays = 30, nowMs = nowMs).map { it.id })
        assertEquals(1, storage.archiveSilentServerEvents(olderThanDays = 30, nowMs = nowMs))
        assertNull(storage.serverEvent(origin, "old_silent"))
        assertTrue(storage.serverEventRevisions(origin, "old_silent").isEmpty())
        assertNotNull(storage.serverEvent(origin, "old_interacted"))
        assertNotNull(storage.serverEvent(origin, "recent_silent"))
    }

    @Test
    fun `serverEventSummary computes allowedToday, totalSaved, and silentSaved per origin`() {
        val storage = newStorage()
        val origin = "https://strut.stakwork.stadeum.ai"
        val nowMs = 1_766_200_000_000L
        val startOfTodayMs = nowMs - 3_600_000L
        val yesterdayMs = nowMs - 90_000_000L

        val (e1, raw1) = envelope(id = "today_alert", dedupeKey = null, seq = 1L)
        val (e2, raw2) = envelope(id = "today_silent", dedupeKey = null, seq = 2L)
        val (e3, raw3) = envelope(id = "yesterday_urgent", dedupeKey = null, seq = 3L)

        storage.ingestServerEvent(e1, origin, raw1, receivedAtMs = nowMs)
        storage.ingestServerEvent(e2, origin, raw2, receivedAtMs = nowMs)
        storage.ingestServerEvent(e3, origin, raw3, receivedAtMs = yesterdayMs)

        storage.updateServerEventVerdict(origin, "today_alert", ServerEventVerdict.ALERT, "Important")
        storage.updateServerEventVerdict(origin, "today_silent", ServerEventVerdict.SILENT, "Noisy")
        storage.updateServerEventVerdict(origin, "yesterday_urgent", ServerEventVerdict.URGENT, "Urgent")

        val summary = storage.serverEventSummary(origin, startOfTodayMs)
        assertEquals(1, summary.allowedToday)
        assertEquals(3, summary.totalSaved)
        assertEquals(1, summary.silentSaved)

        val grouped = storage.serverEventSummaries(startOfTodayMs)
        assertEquals(summary, grouped[origin])
    }

    @Test
    fun `setServerEventDeliveredVia persists delivered_via without overwriting verdict`() {
        val storage = newStorage()
        val origin = "https://strut.stakwork.stadeum.ai"
        val (e1, raw1) = envelope(id = "delivery_01", dedupeKey = "proposal:prop_77", seq = 1L)
        storage.ingestServerEvent(e1, origin, raw1)
        storage.updateServerEventVerdict(origin, "delivery_01", ServerEventVerdict.ALERT, "matched rule")

        storage.setServerEventDeliveredVia(origin, "delivery_01", "voice")
        val updated = storage.serverEvent(origin, "delivery_01")
        assertNotNull(updated)
        assertEquals("voice", updated!!.deliveredVia)
        assertEquals(ServerEventVerdict.ALERT, updated.verdict)
        assertEquals("matched rule", updated.verdictReason)
    }
}
