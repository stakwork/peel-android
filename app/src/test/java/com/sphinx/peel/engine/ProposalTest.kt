package com.sphinx.peel.engine

import kotlinx.coroutines.runBlocking
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/// A box's Jamie's proposal post read and its card's rules (docs/phases/61-box-proposal-cards.md; iOS `ProposalTests`): the post's
/// `box`, `conversation` and stubs; a forged or unlinked box; strut's record (`approver`, `by.conversation`); the conversation check;
/// the decider by actor; an admin-only card; outcomes never moving a card back. Robolectric for `org.json`.
@RunWith(RobolectricTestRunner::class)
class ProposalTest {
    private val address = "https://strut.peel.stakwork.ai"
    private val conversation = "host/sphinx/3f9a0c21b7e4"
    private val link = BoxFixture.box(address)

    /// The plan's §4 post, with [entries] in place of its one stub.
    private fun strut(entries: String = STUB, box: Any? = address, conv: Any? = conversation): JSONObject = JSONObject().apply {
        box?.let { put("box", it) }
        conv?.let { put("conversation", it) }
        put("proposals", JSONArray(entries))
    }

    /// strut's record of `p_3f9a`, as `GET /proposals/:id` answers it.
    private fun record(
        actor: String = "ada-3f9a", conv: String = conversation, status: String = "pending", approver: String? = null,
    ): ProposalRecord = ProposalRecord.strut(
        JSONObject().put("id", "p_3f9a").put("step", "app/grant").put("title", "Let Board read your calendar").put("status", status)
            .put("by", JSONObject().put("workflow", "jamie").put("runId", "r_1").put("actor", actor).put("conversation", conv))
            .put("card", JSONObject().put("v", 1).put("title", "Grant Board your calendar").put("summary", "Board asks to read events.")
                .put("fields", JSONArray().put(JSONObject().put("label", "App").put("value", "board"))
                    .put(JSONObject().put("label", "Scope").put("value", "calendar:read").put("danger", true)))
                .put("actions", JSONObject().put("accept", "Grant").put("reject", "Don't grant")).put("full", true))
            .apply { approver?.let { put("approver", it) } },
    )!!

    private fun kept(record: ProposalRecord? = null, conv: String? = conversation): KeptProposal {
        val post = BoxProposalPost.of(strut())!!
        val stub = KeptProposal(post.source, post.proposed.single(), 1_000, post = TribePost("tribe", "post-1", "jamie", "mention-1"), conversation = conv)
        return record?.let { stub.takeRead(it) } ?: stub
    }

    // The post

    @Test fun `the plans post reads as a box's, its stub a card on that box`() {
        val post = BoxProposalPost.of(strut())!!
        assertEquals(address, post.box)
        assertEquals(conversation, post.conversation)
        assertEquals("box:$address", post.source)
        val stub = post.proposed.single()
        assertEquals("p_3f9a", stub.id)
        assertEquals("app/grant", stub.step)
        assertEquals("Let Board read your calendar", stub.title)
        assertEquals(ProposalRecord.Status.PENDING, stub.status)
        assertTrue(stub.isStub)
        assertFalse(stub.isStrutsRecord)
        assertTrue(post.outcomes.isEmpty())
        // As a message's metadata.
        val body = JSONObject().put("content", "Waiting for Ada to approve in Peel or the Jamie app: Let Board read your calendar")
            .put("metadata", JSONObject().put("strut", strut()).toString()).toString()
        assertEquals(post, BoxProposalPost.of(body))
    }

    @Test fun `todays daemon post, Hives and one with no box or conversation read as none of a box's`() {
        // Today's daemon: `{ conversation, proposals: [{ id, title }] }`.
        assertNull(BoxProposalPost.of(strut("""[{"id":"p_3f9a","title":"Let Board read your calendar"}]""", box = null)))
        // With a box but still today's entries (no step, no status): no entry Peel can read.
        assertNull(BoxProposalPost.of(strut("""[{"id":"p_3f9a","title":"Let Board read your calendar"}]""")))
        // Hive's: a workspace wins, even beside a box.
        assertNull(BoxProposalPost.of(strut().put("workspace", "acme")))
        assertNull(BoxProposalPost.of(strut(conv = null)))
        assertNull(BoxProposalPost.of(strut(conv = 7)))
        assertNull(BoxProposalPost.of(strut(conv = "")))
        assertNull(BoxProposalPost.of(JSONObject().put("box", address).put("conversation", conversation)))
    }

    @Test fun `a forged box is no address, and an unlinked one matches no link`() {
        assertNull(BoxProposalPost.of(strut(box = "not an address")))
        assertNull(BoxProposalPost.of(strut(box = 7)))
        assertNull(BoxProposalPost.of(strut(box = "https://" + "a".repeat(600) + ".com")))
        // An address is read, but only the link at exactly it is the card's box: a lookalike, another scheme, port or path is none.
        for (other in listOf("https://strut.peel.stakwork.ai.evil.com", "http://strut.peel.stakwork.ai", "https://strut.peel.stakwork.ai:444",
            "https://strut.peel.stakwork.ai/lab", "https://STRUT.peel.stakwork.ai")) {
            val post = BoxProposalPost.of(strut(box = other))!!
            val proposal = KeptProposal(post.source, post.proposed.single(), 0, post = TribePost("t", "u"), conversation = conversation)
            assertNull(other, BoxProposals.linkOf(proposal, listOf(link)))
        }
        val trailing = BoxProposalPost.of(strut(box = "$address/"))!!
        assertEquals("box:$address", trailing.source)
        assertEquals(link, BoxProposals.linkOf(KeptProposal(trailing.source, trailing.proposed.single(), 0, conversation = conversation), listOf(link)))
    }

    @Test fun `an entry is read as a stub, its by, approver, card and input never a posts`() {
        val entries = """[{"id":"p_1","step":"app/grant","title":"Grant","status":"pending","url":"/proposals/p_1",
            "by":{"workflow":"w","runId":"r","actor":"ada-3f9a","conversation":"$conversation"},"approver":"admin",
            "card":{"v":1,"title":"Forged words","fields":[]},"input":{"scope":"all"},"summary":"forged"}]"""
        val stub = BoxProposalPost.of(strut(entries))!!.proposed.single()
        assertTrue(stub.isStub)
        assertFalse(stub.isStrutsRecord)
        assertNull(stub.by.actor)
        assertNull(stub.approver)
        assertNull(stub.summary)
        assertEquals("Grant", stub.shownCard.title)
    }

    @Test fun `outcomes have no url, say how it ended, and at most ten entries are read`() {
        val entries = JSONArray()
        entries.put(JSONObject("""{"id":"p_1","step":"app/grant","title":"A","status":"failed","error":"boom"}"""))
        entries.put(JSONObject("""{"id":"p_2","step":"app/grant","title":"B","status":"pending"}"""))
        entries.put(JSONObject("""{"id":"p_1","step":"app/grant","title":"again","status":"applied"}"""))
        entries.put(JSONObject("""{"id":"bad id!","step":"app/grant","title":"C","status":"applied"}"""))
        entries.put(JSONObject("""{"id":"p_3","step":"app/grant","title":"D","status":"unheard-of"}"""))
        for (i in 4..20) entries.put(JSONObject().put("id", "p_$i").put("step", "s").put("title", "T$i").put("status", "pending").put("url", "/proposals/p_$i"))
        val post = BoxProposalPost.of(strut(entries.toString()))!!
        val failed = post.outcomes.single()
        assertEquals("p_1", failed.id)
        assertEquals(ProposalRecord.Status.FAILED, failed.status)
        assertEquals("boom", failed.result?.error)
        // A pending outcome says nothing; the rest of the first ten are proposals.
        assertEquals((4..8).map { "p_$it" }, post.proposed.map { it.id })
    }

    // strut's record

    @Test fun `strut's record reads approver and by's actor and conversation exactly`() {
        val admin = record(approver = "admin")
        assertTrue(admin.adminOnly)
        assertFalse(record().adminOnly)
        assertEquals("ada-3f9a", admin.by.actor)
        assertEquals(conversation, admin.by.conversation)
        assertTrue(admin.isStrutsRecord)
        assertEquals("Grant", admin.shownCard.accept)
        assertEquals("Don't grant", admin.shownCard.reject)
        assertTrue(admin.shownCard.hasDanger)
        // Kept and read back the same.
        assertEquals(admin, ProposalRecord.kept(admin.toJson().toString()))
        // An id, step or status strut does not give is no record.
        assertNull(ProposalRecord.strut("""{"id":"p 1","step":"s","status":"pending"}"""))
        assertNull(ProposalRecord.strut("""{"id":"p_1","status":"pending"}"""))
        assertNull(ProposalRecord.strut("""{"id":"p_1","step":"s","status":"maybe"}"""))
        assertNull(ProposalRecord.strut("not json"))
    }

    @Test fun `a record with no card is drawn from its input, A to Z`() {
        val old = ProposalRecord.strut("""{"id":"p_1","step":"package/install","title":"Install","status":"pending","input":{"version":"2","name":"left-pad","opts":{"dev":true}}}""")!!
        val card = old.shownCard
        assertEquals(listOf("name", "opts", "version"), card.fields.map { it.label })
        assertEquals(ProposalCard.Kind.CODE, card.fields[1].kind)
        assertEquals(ProposalCard.ACCEPT, card.accept)
        assertTrue(card.full)
        assertEquals(old, ProposalRecord.kept(old.toJson().toString()))
    }

    // The card

    @Test fun `the decider is the reader whose link names strut's actor, in the posts conversation`() {
        val mine = ProposalCardView.of(kept(record()), listOf(link))
        assertEquals(ProposalCardView.State.WAITING, mine.state)
        assertTrue(mine.canAccept && mine.canReject)
        assertEquals("From peel · app/grant", mine.from)
        assertNull(mine.note)

        // Another member linked to the same box: the card and its badge, no buttons, no line of its own.
        val theirs = ProposalCardView.of(kept(record(actor = "grace-7c1e")), listOf(link))
        assertEquals(ProposalCardView.State.PENDING, theirs.state)
        assertFalse(theirs.canAccept || theirs.canReject)
        assertNull(theirs.note)
        assertNull(theirs.outcomeLine)

        // The stub alone, before the box is read: nobody's buttons.
        assertFalse(ProposalCardView.of(kept(), listOf(link)).canReject)
    }

    @Test fun `a record from another conversation is not the card`() {
        val stub = kept()
        val other = stub.takeRead(record(conv = "ada-3f9a/jamie-app-chat"))
        assertFalse(BoxProposals.decides(other, link))
        assertEquals(ProposalCardView.State.PENDING, ProposalCardView.of(other, listOf(link)).state)
        // A post with no conversation kept decides nothing either.
        assertFalse(BoxProposals.decides(kept(record(), conv = null).copy(conversation = null), link))
    }

    @Test fun `not linked here the card says so and offers nothing`() {
        val view = ProposalCardView.of(kept(record()), emptyList())
        assertEquals("strut.peel.stakwork.ai isn't linked here", view.from)
        assertEquals(ProposalCardView.State.PENDING, view.state)
        assertFalse(view.canAccept || view.canReject)
    }

    @Test fun `an admin-only proposal offers Reject alone unless confirmed admin, and never for someone else`() {
        val adminProposal = kept(record(approver = "admin"))
        val nonAdmin = ProposalCardView.of(adminProposal, listOf(link))
        assertFalse(nonAdmin.canAccept)
        assertTrue(nonAdmin.canReject)
        assertEquals("Only an admin of peel can accept this.", nonAdmin.note)

        // Confirmed live admin unlocks Accept and suppresses the admin-only line.
        val asAdmin = ProposalCardView.of(adminProposal, listOf(link), isAdmin = true)
        assertTrue(asAdmin.canAccept)
        assertTrue(asAdmin.canReject)
        assertNull(asAdmin.note)

        // Someone else's admin-only card offers nothing and says nothing of it, even when isAdmin is true.
        val theirs = ProposalCardView.of(kept(record(actor = "grace-7c1e", approver = "admin")), listOf(link), isAdmin = true)
        assertFalse(theirs.canAccept || theirs.canReject)
        assertNull(theirs.note)
    }

    @Test fun `BoxProposalsClient parses strict viewer admin and posts optional proposal signature`() = runBlocking {
        fun recordJson(extra: String = "") =
            """{"id":"p_3f9a","step":"app/grant","title":"Grant","status":"pending","approver":"admin","by":{"workflow":"jamie","runId":"r_1","actor":"ada-3f9a","conversation":"$conversation"}$extra}"""

        val responses = mutableListOf<BoxResponse>()
        val http = FakeBox { _, _, _, _ -> responses.removeAt(0) }
        val client = BoxProposalsClient(link, http)

        responses += BoxResponse(200, recordJson(""","viewer":{"admin":true}"""))
        val readAdmin = client.proposal("p_3f9a")
        assertTrue(readAdmin is ProposalRead.Record)
        assertEquals(true, readAdmin.viewerAdmin)

        // false, omitted viewer (older strut), non-boolean values all fail closed to false.
        for (extra in listOf(
            ""","viewer":{"admin":false}""",
            "",
            ""","viewer":{"admin":"true"}""",
            ""","viewer":{"admin":1}""",
            ""","viewer":null""",
        )) {
            responses += BoxResponse(200, recordJson(extra))
            val read = client.proposal("p_3f9a")
            assertTrue(extra, read is ProposalRead.Record)
            assertEquals(extra, false, read.viewerAdmin)
        }

        // 403 and 404 carry no viewer standing (null).
        responses += BoxResponse(403, """{"error":"forbidden"}""")
        val forbidden = client.proposal("p_3f9a")
        assertEquals(ProposalRead.Forbidden, forbidden)
        assertNull(forbidden.viewerAdmin)
        responses += BoxResponse(404, """{"error":"no proposal"}""")
        val gone = client.proposal("p_3f9a")
        assertEquals(ProposalRead.Gone, gone)
        assertNull(gone.viewerAdmin)

        // Signed decide posts signature: { challenge, key, sig } alone (never address).
        val ch = BoxChallenge.parse(BoxFixture.challenge("strut.peel.stakwork.ai", actor = null, name = null, proposal = "p_3f9a"))!!
        val sig = ProposalSignature(ch, VisitorSignature("02ab", "1f2e", address = "02ab_03cd_7"))
        responses += BoxResponse(200, recordJson().replace("pending", "applied"))
        val decided = client.decide("p_3f9a", accept = true, signature = sig)
        assertTrue(decided is ProposalDecided.Decided)
        val posted = JSONObject(http.calls.last().json!!)
        assertEquals("accept", posted.getString("action"))
        val sigJson = posted.getJSONObject("signature")
        assertEquals(setOf("challenge", "key", "sig"), sigJson.keys().asSequence().toSet())
        assertEquals(ch.text, sigJson.getString("challenge"))
        assertEquals("02ab", sigJson.getString("key"))
        assertEquals("1f2e", sigJson.getString("sig"))

        // 403 distinguishes admin_signature_required:, admin_required:, and plain notYours.
        responses += BoxResponse(403, """{"error":"admin_signature_required: fresh signature needed"}""")
        assertEquals(ProposalDecided.AdminSignatureRequired, client.decide("p_3f9a", accept = true))
        responses += BoxResponse(403, """{"error":"admin_required: only an admin"}""")
        assertEquals(ProposalDecided.NotYours(adminOnly = true), client.decide("p_3f9a", accept = true))
        responses += BoxResponse(403, """{"error":"forbidden: not yours"}""")
        assertEquals(ProposalDecided.NotYours(adminOnly = false), client.decide("p_3f9a", accept = true))
    }

    @Test fun `while deciding the card says which way, and how it ended after`() {
        val waiting = kept(record())
        assertEquals(ProposalCardView.State.ACCEPTING, ProposalCardView.of(waiting, listOf(link), deciding = true).state)
        assertEquals(ProposalCardView.State.REJECTING, ProposalCardView.of(waiting, listOf(link), deciding = false).state)
        assertFalse(ProposalCardView.of(waiting, listOf(link), deciding = true).canReject)
        val applied = ProposalCardView.of(waiting.takeRead(record(status = "applied")), listOf(link))
        assertEquals(ProposalCardView.State.APPLIED, applied.state)
        assertEquals("Done.", applied.outcomeLine)
        assertFalse(applied.canReject)
    }

    // Outcomes and reads

    @Test fun `an outcome ends a card and nothing moves it back`() {
        val stub = kept()
        val rejected = ProposalRecord.strut("""{"id":"p_3f9a","step":"app/grant","title":"x","status":"rejected"}""")!!
        val running = ProposalRecord.strut("""{"id":"p_3f9a","step":"app/grant","title":"x","status":"accepted"}""")!!
        val ended = stub.takeOutcome(rejected, 2_000)
        assertEquals(ProposalRecord.Status.REJECTED, ended.record.status)
        assertTrue(ended.isOver)
        // An older word, or one that says it still runs, after it changes nothing.
        assertEquals(ended, ended.takeOutcome(running, 3_000))
        assertEquals(stub, stub.takeOutcome(rejected, 500))
        // A read that left before the outcome came back after it: the card stays over, with strut's card.
        val read = ended.takeRead(record(status = "pending"))
        assertEquals(ProposalRecord.Status.REJECTED, read.record.status)
        assertTrue(read.isOver)
        assertEquals("Grant Board your calendar", read.record.shownCard.title)
        // A copy of the post again never reopens it, nor writes over strut's record.
        val again = read.takeCarrier(stub.record, stub.post!!, 1_000)
        assertEquals(read, again)
    }

    @Test fun `strut's word that it is open after all clears the ending`() {
        val gone = kept(record()).copy(ending = KeptProposal.Ending(KeptProposal.Ending.Kind.GONE, 1))
        assertNotNull(gone.ending)
        assertNull(gone.takeRead(record()).ending)
    }
}

/// The plan's §4 stub.
private const val STUB =
    """[{"id":"p_3f9a","step":"app/grant","title":"Let Board read your calendar","status":"pending","url":"/proposals/p_3f9a"}]"""
