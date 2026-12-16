package com.sphinx.peel.storage

import android.database.sqlite.SQLiteDatabase
import androidx.test.core.app.ApplicationProvider
import com.sphinx.peel.engine.KeptProposal
import com.sphinx.peel.engine.ProposalKey
import com.sphinx.peel.engine.ProposalRecord
import com.sphinx.peel.engine.TribePost
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/// `proposal` (v20, docs/phases/61-box-proposal-cards.md): a box's proposal as Peel last read it, kept with its post and conversation, so
/// a restart draws its card as it stood.
@RunWith(RobolectricTestRunner::class)
class StorageProposalTest {
    private fun newStorage(account: String = "test-${System.nanoTime()}") = Storage(ApplicationProvider.getApplicationContext(), account = account)

    private val record = ProposalRecord.strut(
        JSONObject().put("id", "p_1").put("step", "app/grant").put("title", "Grant").put("status", "pending").put("approver", "admin")
            .put("by", JSONObject().put("workflow", "jamie").put("runId", "r_1").put("actor", "ada-3f9a").put("conversation", "host/sphinx/abc"))
            .put("card", JSONObject().put("v", 1).put("title", "Grant Board your calendar").put("fields", org.json.JSONArray()).put("full", true))
            .put("input", JSONObject().put("app", "board"))
            .put("viewer", JSONObject().put("admin", true)),
    )!!

    @Test fun `a kept proposal reads back as it was, its post, conversation, ending and the box's word on the reader with it`() {
        val storage = newStorage()
        assertTrue(storage.proposals().isEmpty())
        val kept = KeptProposal(
            "box:https://strut.peel.stakwork.ai", record, readAtMs = 1_000,
            post = TribePost("tribe", "post-1", "jamie", "mention-1"), conversation = "host/sphinx/abc",
        )
        storage.keepProposal(kept)
        assertEquals(listOf(kept), storage.proposals())
        assertTrue(storage.proposals().single().record.viewerAdmin)

        // The same key again replaces it: decided and over.
        val decided = kept.takeRead(record.copy(status = ProposalRecord.Status.REJECTED, decision = ProposalRecord.Decision(false, "not now")))
        storage.keepProposal(decided)
        val read = storage.proposals().single()
        assertEquals(decided, read)
        assertEquals(KeptProposal.Ending.Kind.FINAL, read.ending?.kind)
        assertEquals(ProposalKey("box:https://strut.peel.stakwork.ai", "p_1"), read.key)

        // Gone, and a stub with no post's thread.
        val gone = kept.copy(record = record.copy(id = "p_2"), ending = KeptProposal.Ending(KeptProposal.Ending.Kind.GONE, 9), post = TribePost("tribe", "post-2", null, null))
        storage.keepProposal(gone)
        assertEquals(gone, storage.proposals().single { it.record.id == "p_2" })
    }

    @Test fun `a row this build cannot read is left out`() {
        val account = "test-${System.nanoTime()}"
        val storage = newStorage(account)
        storage.keepProposal(KeptProposal("box:https://a.example.com", record, 1))
        val file = ApplicationProvider.getApplicationContext<android.content.Context>().getDatabasePath("peel-$account.db")
        SQLiteDatabase.openDatabase(file.path, null, SQLiteDatabase.OPEN_READWRITE).use { db ->
            db.execSQL("INSERT INTO proposal (source, id, record, readAt) VALUES ('box:https://a.example.com', 'p_9', 'not json', 1)")
        }
        assertEquals(listOf("p_1"), storage.proposals().map { it.record.id })
    }
}
