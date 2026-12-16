package com.sphinx.peel.engine

import com.sphinx.peel.storage.MessageRow
import java.io.IOException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.runBlocking
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/// A box's proposal cards in a tribe ([BoxProposals]; docs/phases/61-box-proposal-cards.md, iOS `ProposalWatchTests` for a box): the
/// card filled and decided as the member on a stand-in box ([ProposalStrut]), a 401 renewed once, nothing sent to an address not
/// linked, the conversation check, the decider by actor, an admin-only card (accepted by a token on an admin's link, the box's word
/// held for all its cards), the decision's answers in words, and the outcome post ending it. Robolectric for `org.json`.
@RunWith(RobolectricTestRunner::class)
class BoxProposalsTest {
    private val box = BoxFixture.box("https://strut.peel.stakwork.ai")
    private val conversation = "host/sphinx/3f9a0c21b7e4"
    private val tribe = "tribe-key"

    private class Setup(val proposals: BoxProposals, val strut: ProposalStrut, val store: MemoryProposalStore, val boxes: BoxesModel)

    /// The account linked to [box] (none with [linked] false), its proposals model over [store], every box answered by [strut].
    private fun setup(
        strut: ProposalStrut = ProposalStrut(box),
        store: MemoryProposalStore = MemoryProposalStore(),
        linked: Boolean = true,
        sleeps: MutableList<Long> = mutableListOf(),
    ): Setup {
        val boxes = BoxesModel(
            clientFor = { url -> BoxClient(url, strut.http) },
            dispatcher = Dispatchers.Unconfined,
            now = { BoxFixture.now },
            sleep = { awaitCancellation() },
        ).apply { sign = { VisitorSignature("02ab", "1f") } }
        val kept = MemoryBoxStore()
        if (linked) BoxLink.write(listOf(box), kept)
        boxes.open(kept)
        val proposals = BoxProposals(
            boxes,
            clientFor = { BoxProposalsClient(it, strut.http) },
            dispatcher = Dispatchers.Unconfined,
            writeDispatcher = Dispatchers.Unconfined,
            sleep = { sleeps += it },
        )
        proposals.open(store)
        return Setup(proposals, strut, store, boxes)
    }

    /// Jamie's post in the mention's thread naming [entries] on [address].
    private fun post(
        uuid: String = "post-1", entries: String = STUB, address: String = box.url, conv: String = conversation,
        poster: String = "jamie", thread: String? = "mention-1", at: Long = 1_000,
    ): MessageRow = message(uuid, JSONObject().put("box", address).put("conversation", conv).put("proposals", JSONArray(entries)), poster, thread, at)

    private fun outcome(status: String, poster: String = "jamie", thread: String? = "mention-1", at: Long = 5_000, uuid: String = "outcome-$status-$at"): MessageRow =
        message(
            uuid,
            JSONObject().put("box", box.url).put("conversation", conversation)
                .put("proposals", JSONArray().put(JSONObject().put("id", "p_3f9a").put("step", "app/grant").put("title", "Let Board read your calendar").put("status", status))),
            poster, thread, at,
        )

    private fun message(uuid: String, strut: JSONObject, poster: String, thread: String?, at: Long) = MessageRow(
        uuid = uuid, serverIndex = null, type = TEXT_MESSAGE_TYPE, chat = tribe, fromMe = false,
        sender = JSONObject().put("alias", poster).toString(),
        body = JSONObject().put("content", "Waiting for Ada to approve in Peel or the Jamie app").put("metadata", JSONObject().put("strut", strut).toString()).toString(),
        msat = null, timestamp = at, tag = null, paymentHash = null, threadUuid = thread,
    )

    private val key get() = ProposalKey("box:${box.url}", "p_3f9a")

    private fun Setup.card() = proposals.view(proposals.kept.getValue(key))

    // Filling

    @Test fun `the card is filled from the box as the member, once, at the kept address`() {
        val s = setup()
        val row = post()
        s.proposals.noticed(listOf(row))
        assertEquals(listOf("GET /proposals/p_3f9a ${box.token}"), s.strut.seen)
        val card = s.card()
        assertEquals("Grant Board your calendar", card.card.title)
        assertEquals(ProposalCardView.State.WAITING, card.state)
        assertTrue(card.canAccept)
        assertEquals(listOf(card.kept), s.proposals.cards(row))
        // Kept as read, with its post and conversation.
        val stored = s.store.kept.getValue(key)
        assertEquals(TribePost(tribe, "post-1", "jamie", "mention-1"), stored.post)
        assertEquals(conversation, stored.conversation)
        assertTrue(stored.record.isStrutsRecord)

        // The same rows again (the chat reloading) read nothing; opening the card reads it again.
        s.proposals.noticed(listOf(row))
        assertEquals(1, s.strut.seen.size)
        s.proposals.opened(key)
        assertEquals(2, s.strut.seen.size)
    }

    @Test fun `a 401 is renewed once and read again, and a refused renewal stops`() {
        val strut = ProposalStrut(box, token = "strut-person.other")
        val s = setup(strut)
        s.proposals.noticed(listOf(post()))
        assertEquals(
            listOf("GET /proposals/p_3f9a ${box.token}", "GET /proposals/p_3f9a strut-person.renewed"),
            strut.seen,
        )
        assertEquals(1, strut.renewals)
        assertEquals("strut-person.renewed", s.boxes.links.single().token)
        assertTrue(s.card().kept.record.isStrutsRecord)

        // A box that refuses even the renewed token: one renewal, no third try.
        val stubborn = ProposalStrut(box, token = "strut-person.never", renews = false)
        val t = setup(stubborn)
        t.proposals.noticed(listOf(post()))
        assertEquals(2, stubborn.seen.size)
        assertEquals(1, stubborn.renewals)
        assertTrue(t.card().kept.record.isStub)
    }

    @Test fun `nothing is sent for a box not linked here, or a lookalike of the linked one`() {
        val unlinked = setup(linked = false)
        unlinked.proposals.noticed(listOf(post()))
        unlinked.proposals.opened(key)
        assertTrue(unlinked.strut.calls.isEmpty())
        assertEquals("strut.peel.stakwork.ai isn't linked here", unlinked.card().from)
        assertFalse(unlinked.card().canReject)
        runBlocking { unlinked.proposals.decideNow(key, accept = false) }
        assertTrue(unlinked.strut.calls.isEmpty())

        val s = setup()
        val forged = post(address = "https://strut.peel.stakwork.ai.evil.example")
        s.proposals.noticed(listOf(forged))
        val forgedKey = ProposalKey("box:https://strut.peel.stakwork.ai.evil.example", "p_3f9a")
        s.proposals.opened(forgedKey)
        runBlocking { s.proposals.decideNow(forgedKey, accept = true) }
        assertTrue(s.strut.calls.isEmpty())
        assertEquals("strut.peel.stakwork.ai.evil.example isn't linked here", s.proposals.view(s.proposals.kept.getValue(forgedKey)).from)
    }

    @Test fun `a record from another conversation stays the posts title and offers nothing`() {
        val strut = ProposalStrut(box, conversation = "ada-3f9a/jamie-app")
        val s = setup(strut)
        s.proposals.noticed(listOf(post()))
        assertEquals(1, strut.seen.size)
        val card = s.card()
        assertTrue(card.kept.record.isStub)
        assertEquals("Let Board read your calendar", card.card.title)
        assertFalse(card.canReject)
        // Not read again as the chat reloads.
        s.proposals.noticed(listOf(post()))
        assertEquals(1, strut.seen.size)
    }

    @Test fun `a box that answers 404 or 403 leaves the title, and a silent one is tried a few times, longer apart`() {
        val strut = ProposalStrut(box).apply { readStatus = 404 }
        val s = setup(strut)
        s.proposals.noticed(listOf(post()))
        assertTrue(s.card().kept.record.isStub)
        s.proposals.noticed(listOf(post()))
        assertEquals(1, strut.seen.size)

        val sleeps = mutableListOf<Long>()
        val silent = ProposalStrut(box).apply { silent = true }
        val t = setup(silent, sleeps = sleeps)
        t.proposals.noticed(listOf(post()))
        assertEquals(BoxProposals.GIVEN_UP_AFTER, silent.calls.size)
        assertEquals(listOf(5_000L, 10_000L, 20_000L), sleeps)
        assertTrue(t.card().kept.record.isStub)
    }

    // Deciding

    @Test fun `the member decides on the box with their token, and the card moves at once`() {
        val s = setup()
        s.proposals.noticed(listOf(post()))
        runBlocking { s.proposals.decideNow(key, accept = true) }
        assertEquals("POST /proposals/p_3f9a/decide ${box.token}", s.strut.seen.last())
        assertEquals("accept", JSONObject(s.strut.calls.last().json!!).getString("action"))
        assertEquals(setOf("action"), JSONObject(s.strut.calls.last().json!!).keys().asSequence().toSet())
        assertEquals(ProposalCardView.State.APPLIED, s.card().state)
        assertTrue(s.store.kept.getValue(key).isOver)
        assertTrue(s.proposals.deciding.isEmpty())

        val r = setup()
        r.proposals.noticed(listOf(post()))
        runBlocking { r.proposals.decideNow(key, accept = false) }
        assertEquals("reject", JSONObject(r.strut.calls.last().json!!).getString("action"))
        assertEquals(ProposalCardView.State.REJECTED, r.card().state)
    }

    @Test fun `a decision's refused token is renewed once and posted again`() {
        val s = setup()
        s.proposals.noticed(listOf(post()))
        s.strut.token = "strut-person.moved"
        runBlocking { s.proposals.decideNow(key, accept = true) }
        assertEquals(
            listOf("POST /proposals/p_3f9a/decide ${box.token}", "POST /proposals/p_3f9a/decide strut-person.renewed"),
            s.strut.seen.filter { it.startsWith("POST") },
        )
        assertEquals(ProposalCardView.State.APPLIED, s.card().state)
    }

    @Test fun `only the reader the turn ran as gets the buttons, and no one else's decision is sent`() {
        val strut = ProposalStrut(box, actor = "grace-7c1e")
        val s = setup(strut)
        s.proposals.noticed(listOf(post()))
        val card = s.card()
        assertEquals(ProposalCardView.State.PENDING, card.state)
        assertFalse(card.canAccept || card.canReject)
        runBlocking { s.proposals.decideNow(key, accept = true) }
        assertTrue(strut.seen.none { it.startsWith("POST") })
    }

    @Test fun `an admin-only proposal is rejected but never accepted from here by a member's token`() {
        // A strut from before (no `viewer`), and one that says the token is a member's.
        for (said in listOf(null, false)) {
            val strut = ProposalStrut(box, approver = "admin").apply { admin = said }
            val s = setup(strut)
            s.proposals.noticed(listOf(post()))
            assertEquals("Only an admin of peel can accept this.", s.card().note)
            assertFalse(s.card().canAccept)
            runBlocking { s.proposals.decideNow(key, accept = true) }
            assertTrue(strut.seen.none { it.startsWith("POST") })
            runBlocking { s.proposals.decideNow(key, accept = false) }
            assertEquals(ProposalCardView.State.REJECTED, s.card().state)
        }
    }

    @Test fun `a token on an admin's link accepts an admin-only card, and a restart draws its Accept`() {
        val store = MemoryProposalStore()
        val strut = ProposalStrut(box, approver = "admin").apply { admin = true }
        val s = setup(strut, store = store)
        s.proposals.noticed(listOf(post()))
        val card = s.card()
        assertEquals(ProposalCardView.State.WAITING, card.state)
        assertTrue(card.canAccept && card.canReject)
        assertNull(card.note)
        assertTrue(store.kept.getValue(key).record.viewerAdmin)

        // Kept as the box said it: a restart draws the Accept with nothing read.
        val again = setup(ProposalStrut(box), store = store)
        assertTrue(again.card().canAccept)
        assertTrue(again.strut.calls.isEmpty())

        // A 409 that leaves it open says nothing of the reader: the Accept stays.
        strut.decideAnswer = 409 to JSONObject().put("error", "waiting on p_0 first")
            .put("proposal", ProposalStrut.record(box, conversation, "pending", approver = "admin")).toString()
        runBlocking { s.proposals.decideNow(key, accept = true) }
        assertEquals("waiting on p_0 first", s.proposals.notes[key])
        assertTrue(s.card().canAccept)

        strut.decideAnswer = null
        runBlocking { s.proposals.decideNow(key, accept = true) }
        assertEquals("POST /proposals/p_3f9a/decide ${box.token}", strut.seen.last())
        assertEquals("accept", JSONObject(strut.calls.last().json!!).getString("action"))
        assertEquals(ProposalCardView.State.APPLIED, s.card().state)
    }

    @Test fun `the box's word is the link's - one card's read says it for every card, a refused accept takes it back from all`() {
        // Another of the box's cards, read before, when the token was a member's.
        val store = MemoryProposalStore()
        val earlier = ProposalRecord.strut(ProposalStrut.record(box, conversation, "pending", approver = "admin").put("id", "p_0b1c"))!!
        val other = KeptProposal("box:${box.url}", earlier, 500, post = TribePost(tribe, "post-0", "jamie", "mention-0"), conversation = conversation)
        store.keepProposal(other)
        val strut = ProposalStrut(box, approver = "admin").apply { admin = true }
        val s = setup(strut, store = store)
        fun otherCard() = s.proposals.view(s.proposals.kept.getValue(other.key))
        assertFalse(otherCard().canAccept)

        s.proposals.noticed(listOf(post()))
        assertTrue(s.card().canAccept)
        assertTrue(otherCard().canAccept)
        assertNull(otherCard().note)
        assertTrue(store.kept.getValue(other.key).record.viewerAdmin)

        // Linked again as a member's: the next accept is refused as an admin's, and no card of the box offers Accept.
        strut.admin = false
        runBlocking { s.proposals.decideNow(key, accept = true) }
        assertEquals(ProposalCardView.State.WAITING, s.card().state)
        assertEquals("Only an admin of peel can accept this.", s.card().note)
        assertFalse(s.card().canAccept)
        assertTrue(s.card().canReject)
        assertFalse(otherCard().canAccept)
        assertEquals("Only an admin of peel can accept this.", otherCard().note)
        assertFalse(store.kept.getValue(key).record.viewerAdmin)
        assertFalse(store.kept.getValue(other.key).record.viewerAdmin)

        // A refusal that is not an admin's leaves the box's word alone.
        val t = setup(ProposalStrut(box, approver = "admin").apply { admin = true })
        t.proposals.noticed(listOf(post()))
        t.strut.decideAnswer = 403 to """{"error":"not yours"}"""
        runBlocking { t.proposals.decideNow(key, accept = true) }
        assertEquals("You can't decide this one here.", t.card().note)
        assertTrue(t.card().canAccept)
    }

    @Test fun `each refusal is said in the plans words`() {
        fun said(status: Int, body: String): Setup {
            val s = setup()
            s.proposals.noticed(listOf(post()))
            s.strut.decideAnswer = status to body
            runBlocking { s.proposals.decideNow(key, accept = true) }
            return s
        }
        assertEquals("Only an admin of peel can accept this.", said(403, """{"error":"admin_required: an admin accepts this"}""").proposals.notes[key])
        assertEquals("You can't decide this one here.", said(403, """{"error":"not yours"}""").proposals.notes[key])
        assertEquals("peel refused: input no longer valid", said(400, """{"error":"input no longer valid"}""").proposals.notes[key])
        val gone = said(404, """{"error":"no such proposal"}""")
        assertEquals("peel no longer has this proposal.", gone.proposals.notes[key])
        assertEquals(ProposalCardView.State.GONE, gone.card().state)
        assertEquals("peel could not be reached, so nothing was decided. Try again in a moment.", said(502, "bad gateway").proposals.notes[key])

        // 409: the record as it stands; still open, strut's words say why.
        val waits = said(409, JSONObject().put("error", "waiting on p_0 first").put("proposal", ProposalStrut.record(box, conversation, "pending")).toString())
        assertEquals("waiting on p_0 first", waits.proposals.notes[key])
        val decided = said(409, JSONObject().put("error", "already decided").put("proposal", ProposalStrut.record(box, conversation, "rejected")).toString())
        assertEquals(ProposalCardView.State.REJECTED, decided.card().state)
        assertNull(decided.proposals.notes[key])

        // No answer at all.
        val s = setup()
        s.proposals.noticed(listOf(post()))
        s.strut.silent = true
        runBlocking { s.proposals.decideNow(key, accept = true) }
        assertEquals("peel could not be reached, so nothing was decided. Try again in a moment.", s.proposals.notes[key])
        assertEquals(ProposalCardView.State.WAITING, s.card().state)
    }

    // The outcome

    @Test fun `an outcome from the same poster in the posts thread ends the card for everyone, and is read again`() {
        val strut = ProposalStrut(box, actor = "grace-7c1e")
        val s = setup(strut)
        s.proposals.noticed(listOf(post()))
        assertEquals(1, strut.seen.size)
        strut.status = "applied"
        s.proposals.noticed(listOf(post(), outcome("applied")))
        assertEquals(ProposalCardView.State.APPLIED, s.card().state)
        assertEquals(2, strut.seen.size)
        // The same rows again: nothing more.
        s.proposals.noticed(listOf(post(), outcome("applied")))
        assertEquals(2, strut.seen.size)
    }

    @Test fun `a strangers outcome, one outside the thread or an older one never moves the card`() {
        val s = setup(ProposalStrut(box, actor = "grace-7c1e"))
        s.proposals.noticed(listOf(post()))
        s.proposals.noticed(listOf(post(), outcome("rejected", poster = "mallory")))
        assertEquals(ProposalCardView.State.PENDING, s.card().state)
        s.proposals.noticed(listOf(post(), outcome("rejected", thread = "elsewhere")))
        s.proposals.noticed(listOf(post(), outcome("rejected", thread = null)))
        s.proposals.noticed(listOf(post(), outcome("rejected", at = 500)))
        assertEquals(ProposalCardView.State.PENDING, s.card().state)

        // Once it ended, a later "accepted" (the step running) never reopens it.
        s.strut.status = "rejected"
        s.proposals.noticed(listOf(post(), outcome("rejected", at = 6_000)))
        assertEquals(ProposalCardView.State.REJECTED, s.card().state)
        s.proposals.noticed(listOf(post(), outcome("rejected", at = 6_000), outcome("accepted", at = 7_000)))
        assertEquals(ProposalCardView.State.REJECTED, s.card().state)
    }

    @Test fun `the first post naming a proposal keeps its card, and a restart draws it as it stood`() {
        val store = MemoryProposalStore()
        val s = setup(store = store)
        val first = post()
        val copy = post(uuid = "post-2", at = 2_000)
        s.proposals.noticed(listOf(first, copy))
        assertEquals(1, s.proposals.cards(first).size)
        assertTrue(s.proposals.cards(copy).isEmpty())
        runBlocking { s.proposals.decideNow(key, accept = false) }

        val again = setup(store = store)
        assertEquals(ProposalCardView.State.REJECTED, again.card().state)
        again.proposals.noticed(listOf(first, copy))
        assertTrue(again.strut.calls.isEmpty())
    }

    @Test fun `own posts, deleted ones and other messages are not taken up`() {
        val s = setup()
        s.proposals.noticed(listOf(post().copy(fromMe = true), post(uuid = "p2").copy(deleted = true), post(uuid = "p3").copy(type = 6)))
        assertTrue(s.proposals.kept.isEmpty())
        assertTrue(s.strut.calls.isEmpty())
    }
}

/// The plan's §4 stub.
private const val STUB =
    """[{"id":"p_3f9a","step":"app/grant","title":"Let Board read your calendar","status":"pending","url":"/proposals/p_3f9a"}]"""

/// A [ProposalStore] in memory.
class MemoryProposalStore : ProposalStore {
    val kept = mutableMapOf<ProposalKey, KeptProposal>()
    override fun proposals(): List<KeptProposal> = kept.values.toList()
    override fun keepProposal(proposal: KeptProposal) { kept[proposal.key] = proposal }
}

/// A stand-in box's strut for proposal `p_3f9a` (specs/API.md §12): `GET /proposals/:id` and `POST /proposals/:id/decide` with the
/// person token, which only [actor]'s token decides and only an admin accepts with [approver] "admin" (the token on an admin's link,
/// [admin]); a renewal's challenge and token; every call recorded.
class ProposalStrut(
    private val box: BoxLink,
    /// The token the box takes now; another is a 401.
    var token: String = box.token,
    private val actor: String = box.actor,
    private val conversation: String = "host/sphinx/3f9a0c21b7e4",
    private val approver: String? = null,
    /// Whether a renewal gives [token] a new value.
    private val renews: Boolean = true,
) {
    var status = "pending"
    /// Whether the token is on a link made as an admin's (strut#1362): a read answers `viewer: { admin }`, and an admin's accept of
    /// an admin-only card goes through. Null: a strut from before, which sends no `viewer` and takes no person token as an admin's.
    var admin: Boolean? = null
    /// `GET /proposals/:id`'s status, when not 200.
    var readStatus = 200
    /// `POST …/decide`'s answer, when set; else strut's own.
    var decideAnswer: Pair<Int, String>? = null
    /// No answer at all.
    var silent = false
    var renewals = 0
    /// Each proposal call, as "<method> <path> <bearer>".
    val seen = mutableListOf<String>()
    val calls = mutableListOf<FakeBox.Call>()

    val http = FakeBox { method, url, json, bearer ->
        val path = url.removePrefix(box.url)
        if (path.startsWith("/proposals")) {
            calls += FakeBox.Call(method, url, json, bearer)
            if (silent) throw IOException("no answer")
            seen += "$method $path $bearer"
        }
        when {
            path == "/people/challenge" ->
                BoxResponse(200, """{"challenge":"${BoxFixture.challenge(box.host, actor = null, name = null, exp = BoxFixture.LATER)}","exp":1}""")
            path == "/people/token" -> {
                renewals++
                val renewed = if (renews) "strut-person.renewed" else "strut-person.renewed-but-refused"
                if (renews) token = renewed
                BoxResponse(200, BoxFixture.answer(token = renewed, exp = BoxFixture.LATER))
            }
            bearer != token -> BoxResponse(401, """{"error":"unauthorized"}""")
            path == "/proposals/p_3f9a" && method == "GET" ->
                if (readStatus != 200) BoxResponse(readStatus, """{"error":"no"}""")
                else BoxResponse(200, record(box, conversation, status, actor, approver).apply { admin?.let { put("viewer", JSONObject().put("admin", it)) } }.toString())
            path == "/proposals/p_3f9a/decide" && method == "POST" -> {
                decideAnswer?.let { (code, body) -> return@FakeBox BoxResponse(code, body) }
                val accept = JSONObject(json!!).getString("action") == "accept"
                when {
                    box.actor != actor -> BoxResponse(403, """{"error":"not yours"}""")
                    accept && approver == "admin" && admin != true -> BoxResponse(403, """{"error":"admin_required: an admin accepts this"}""")
                    status != "pending" -> BoxResponse(409, JSONObject().put("error", "already decided").put("proposal", record(box, conversation, status, actor, approver)).toString())
                    else -> {
                        status = if (accept) "applied" else "rejected"
                        BoxResponse(200, record(box, conversation, status, actor, approver).toString())
                    }
                }
            }
            else -> BoxResponse(404, """{"error":"not found"}""")
        }
    }

    companion object {
        /// strut's record of `p_3f9a`, made in [conversation] as [actor].
        fun record(box: BoxLink, conversation: String, status: String, actor: String = box.actor, approver: String? = null): JSONObject =
            JSONObject().put("id", "p_3f9a").put("step", "app/grant").put("title", "Let Board read your calendar").put("status", status)
                .put("by", JSONObject().put("workflow", "jamie").put("runId", "r_1").put("actor", actor).put("conversation", conversation))
                .put("card", JSONObject().put("v", 1).put("title", "Grant Board your calendar")
                    .put("fields", JSONArray().put(JSONObject().put("label", "Scope").put("value", "calendar:read").put("danger", true)))
                    .put("actions", JSONObject().put("accept", "Grant").put("reject", "Don't grant")).put("full", true))
                .apply { approver?.let { put("approver", it) } }
    }
}
