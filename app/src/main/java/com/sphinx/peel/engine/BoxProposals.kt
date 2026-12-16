package com.sphinx.peel.engine

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.sphinx.peel.storage.MessageRow
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import org.json.JSONObject

// A linked box's Jamie's proposals in a tribe (docs/phases/61-box-proposal-cards.md; peel's docs/box-proposals.md §1.1 and §2, work
// item 4): the card under the post, filled from the box's own record read with the reader's own token, and decided on the box by the
// person the turn ran as. The Android side of iOS's `ProposalWatch` (`noticed`, `fillCard`, `decide`) for a box's tribe cards only.

/// strut's proposal routes for a person (specs/API.md §12), on one linked box with the token Peel holds there (iOS: the shared
/// proposals client over a box's address and token). Pure (the HTTP is behind [BoxHttp]); a 401 is [BoxTokenRefused], which
/// [BoxesModel.asMember] renews once.
class BoxProposalsClient(private val box: BoxLink, private val http: BoxHttp) {
    /// The box as its words name it.
    private val name: String get() = box.shortName

    /// One proposal on the box, by id (strut lets a person token read any proposal by id).
    suspend fun proposal(id: String): ProposalRead {
        require(ProposalRecord.isId(id)) { "not a proposal id" }
        val r = http.call("GET", "${box.url}/proposals/$id", null, box.token, LIMIT, 30)
        return when (r.status) {
            200 -> ProposalRead.Record(checked(ProposalRecord.strut(r.body), id))
            401 -> throw BoxTokenRefused(name)
            403 -> ProposalRead.Forbidden
            404 -> ProposalRead.Gone
            else -> throw ProposalUnanswered(r.status)
        }
    }

    /// Decides proposal [id] on the box as the person: an accept runs the step there and then, so this waits up to two minutes.
    /// Never with an edit to the input: what the card showed is what runs.
    suspend fun decide(id: String, accept: Boolean): ProposalDecided {
        require(ProposalRecord.isId(id)) { "not a proposal id" }
        val body = JSONObject().put("action", if (accept) "accept" else "reject").toString()
        val r = http.call("POST", "${box.url}/proposals/$id/decide", body, box.token, LIMIT, DECIDE_SECONDS)
        val json = runCatching { JSONObject(r.body) }.getOrNull()
        val said = (json?.opt("error") as? String)?.let { TextLine.clean(it, 300) }?.ifEmpty { null }
        return when (r.status) {
            200 -> ProposalDecided.Decided(checked(ProposalRecord.strut(r.body), id))
            409 -> ProposalDecided.AlreadyDecided(ProposalRecord.strut(json?.optJSONObject("proposal"))?.takeIf { it.id == id }, said ?: "HTTP 409")
            401 -> throw BoxTokenRefused(name)
            403 -> ProposalDecided.NotYours(adminOnly = said?.startsWith("admin_required:") == true)
            400 -> ProposalDecided.Invalid(said ?: "HTTP 400")
            404 -> ProposalDecided.Gone
            else -> throw ProposalUnanswered(r.status)
        }
    }

    /// [record] when it is strut's record of [id]: an answer for another, or one that can't be read, is no answer.
    private fun checked(record: ProposalRecord?, id: String): ProposalRecord {
        record ?: throw BoxException("$name's record of this could not be read.")
        if (record.id != id) throw BoxException("$name answered for another proposal.")
        return record
    }

    companion object {
        /// The most a proposals answer may be: a record carries its input.
        const val LIMIT = 4 * 1024 * 1024
        /// How long a decision waits: an accept runs the step before strut answers.
        const val DECIDE_SECONDS = 120L
    }
}

/// A box's proposal card as drawn (pure, JVM-tested): its record as kept, the box it is on (null when not linked here), where the
/// line says it is from, how it stands, the one line the record does not say, and which buttons it offers.
data class ProposalCardView(
    val kept: KeptProposal,
    val state: State,
    /// "From <short name> · <step>", or "<host> isn't linked here".
    val from: String,
    /// What the last read or decision said, or why there is no Accept; null for nothing.
    val note: String?,
    val canAccept: Boolean,
    val canReject: Boolean,
) {
    /// What the card shows of where the proposal stands (iOS `ProposalCardView.State`, a box's cases).
    enum class State(val label: String?) {
        /// Pending and this reader's to decide: the buttons say it.
        WAITING(null),
        /// Pending, and someone else's, or this reader is not linked here.
        PENDING("Pending"),
        ACCEPTING("Accepting…"),
        REJECTING("Rejecting…"),
        /// Accepted: the step runs.
        RUNNING("Running…"),
        APPLIED("Applied"),
        REJECTED("Rejected"),
        FAILED("Failed"),
        /// The box no longer has it.
        GONE("Gone");

        /// Something is under way.
        val isWorking: Boolean get() = this == ACCEPTING || this == REJECTING || this == RUNNING
    }

    val key: ProposalKey get() = kept.key
    val card: ProposalCard get() = kept.record.shownCard

    /// The line under the details once it is over (iOS `outcomeLine`); none while it waits: the post above says who decides.
    val outcomeLine: String?
        get() = when (state) {
            State.APPLIED -> "Done."
            State.REJECTED -> kept.record.decision?.reason?.let { "Not done: $it" } ?: "Not done."
            State.FAILED -> kept.record.result?.error?.let { "The step did not work: $it" } ?: "The step did not work."
            else -> null
        }

    companion object {
        /// [kept] as a reader linked to [links] sees it, with a decision under way ([deciding], true for an accept) and [note].
        fun of(kept: KeptProposal, links: List<BoxLink>, deciding: Boolean? = null, note: String? = null): ProposalCardView {
            val box = BoxProposals.linkOf(kept, links)
            val record = kept.record
            val decider = box != null && BoxProposals.decides(kept, box)
            val state = when {
                kept.ending?.kind == KeptProposal.Ending.Kind.GONE -> State.GONE
                record.status == ProposalRecord.Status.APPLIED -> State.APPLIED
                record.status == ProposalRecord.Status.REJECTED -> State.REJECTED
                record.status == ProposalRecord.Status.FAILED -> State.FAILED
                record.status == ProposalRecord.Status.ACCEPTED -> State.RUNNING
                deciding != null -> if (deciding) State.ACCEPTING else State.REJECTING
                decider && !kept.isOver -> State.WAITING
                else -> State.PENDING
            }
            val waiting = state == State.WAITING
            // A card only an admin accepts is this reader's to accept too when the box last said the token Peel holds there is on a
            // link made as an admin's.
            val accepts = !record.adminOnly || record.viewerAdmin
            val from = box?.let { "From ${it.shortName} · ${record.step}" }
                ?: "${kept.box?.let { Seller.host(it) ?: it } ?: "This server"} isn't linked here"
            val adminLine = box?.takeIf { waiting && !accepts }?.let { ProposalWords.adminOnly(it.shortName) }
            return ProposalCardView(
                kept, state, from, note ?: adminLine,
                canAccept = waiting && accepts, canReject = waiting,
            )
        }
    }
}

/// What a decision's answer says, in the Mac's words (peel's docs/box-proposals.md §2); [name] is the server's short name.
object ProposalWords {
    fun adminOnly(name: String) = "Only an admin of $name can accept this."
    const val NOT_YOURS = "You can't decide this one here."
    fun refused(name: String, words: String) = "$name refused: $words"
    fun gone(name: String) = "$name no longer has this proposal."
    fun unreachable(name: String) = "$name could not be reached, so nothing was decided. Try again in a moment."
    const val NOTHING_UNTIL_ACCEPTED = "Nothing changes until you accept."
    const val WAITING_ON_YOU = "Waiting on you"
}

/// The open account's linked boxes' proposals in its tribes (iOS `ProposalWatch`, a box's tribe cards only): what Jamie's posts say of
/// them, taken up as a tribe's messages are shown ([noticed]), kept ([ProposalStore]), filled from the box at three moments (the post
/// taken up, the card opened, an outcome arriving; never on a timer), and decided on the box by the person the turn ran as ([decide]).
/// Observable: its state is Compose state. Its work runs on [dispatcher], the main thread in the app, as [BoxesModel]'s does; the store
/// is written on [writeDispatcher], in order.
class BoxProposals(
    private val boxes: BoxesModel,
    private val clientFor: (BoxLink) -> BoxProposalsClient = { BoxProposalsClient(it, sharedHttp) },
    dispatcher: CoroutineDispatcher = Dispatchers.Default,
    private val writeDispatcher: CoroutineDispatcher = Dispatchers.IO,
    private val sleep: suspend (Long) -> Unit = { delay(it) },
) {
    /// Every proposal kept, by where it is and its id.
    var kept: Map<ProposalKey, KeptProposal> by mutableStateOf(emptyMap()); private set
    /// Decisions under way, and which way (true: accept).
    var deciding: Map<ProposalKey, Boolean> by mutableStateOf(emptyMap()); private set
    /// What the last decision said that the record does not, one line a card shows.
    var notes: Map<ProposalKey, String> by mutableStateOf(emptyMap()); private set

    private val scope = CoroutineScope(SupervisorJob() + dispatcher)
    private var store: ProposalStore? = null
    private var writes: Job? = null
    /// Counts closes: what was begun before the last one keeps and says nothing.
    private var generation = 0
    /// Cards being filled now.
    private val filling = mutableSetOf<ProposalKey>()
    /// Cards the box did not fill at the last read here: it would not show this person the record (404, 403), the record was made in
    /// another conversation, or it did not answer. A copy of the post coming round again does not read them again; opening the card or
    /// an outcome does.
    private val unreadHere = mutableSetOf<ProposalKey>()

    /// The account opened: what it kept.
    fun open(store: ProposalStore) {
        close()
        this.store = store
        kept = try {
            store.proposals().associateBy { it.key }
        } catch (e: Exception) {
            com.sphinx.peel.diagnostics.Diagnostics.note(com.sphinx.peel.diagnostics.ErrorKinds.of(e))
            emptyMap()
        }
    }

    /// The account closed (or locked): nothing begun before keeps or says anything.
    fun close() {
        generation++
        store = null
        kept = emptyMap()
        deciding = emptyMap()
        notes = emptyMap()
        filling.clear()
        unreadHere.clear()
    }

    /// A tribe's stored messages, oldest first ([rows], from one tribe): what they say of a box's proposals is kept. A post that made
    /// one gives its card, dated as the post is, under that post, and its stub is read from the box (the first moment). Then a post in
    /// a card's thread saying how it ended moves it, only from the member who posted the card (any member can write the field: a
    /// stranger's word never ends a card), and the card is read again (the third). Nothing from your own posts or deleted ones.
    /// Idempotent: the same rows again change nothing and read nothing.
    fun noticed(rows: List<MessageRow>) {
        if (store == null) return
        val posts = rows.mapNotNull { row ->
            if (row.fromMe || row.deleted || row.type != TEXT_MESSAGE_TYPE) return@mapNotNull null
            val uuid = row.uuid ?: return@mapNotNull null
            BoxProposalPost.of(row.body)?.let { Triple(row, uuid, it) }
        }
        for ((row, uuid, post) in posts) {
            val on = TribePost(row.chat, uuid, poster(row), row.threadUuid?.takeIf { it != uuid })
            for (record in post.proposed) {
                val key = ProposalKey(post.source, record.id)
                val current = kept[key]
                // Another post naming the same proposal is not its card: the first keeps it.
                if (current?.post != null && current.post.uuid != uuid) continue
                val proposal = current?.takeCarrier(record, on, row.timestamp ?: 0)
                    ?: KeptProposal(post.source, record, row.timestamp ?: 0, post = on, conversation = post.conversation)
                keep(proposal)
                // Read once: a copy of the post coming round again reads nothing the box already answered here.
                if (proposal.record.isStub && key !in unreadHere) fill(key)
            }
        }
        for ((row, uuid, post) in posts) {
            val thread = row.threadUuid?.takeIf { it != uuid } ?: continue
            val poster = poster(row) ?: continue
            for (record in post.outcomes) {
                val key = ProposalKey(post.source, record.id)
                val current = kept[key] ?: continue
                val on = current.post ?: continue
                if (on.tribe != row.chat || on.threadRoot != thread || on.poster != poster) continue
                val moved = current.takeOutcome(record, row.timestamp ?: 0)
                if (moved == current) continue
                keep(moved)
                fill(key)
            }
        }
    }

    /// The cards under [row], in the order its post names them: only those it made and keeps (the first post naming one keeps it).
    fun cards(row: MessageRow): List<KeptProposal> = cards(row.uuid, BoxProposalPost.of(row.body))

    /// The cards under the post [uuid], which says [post] (its body read once by the caller).
    fun cards(uuid: String?, post: BoxProposalPost?): List<KeptProposal> {
        if (uuid == null || post == null) return emptyList()
        return post.proposed.mapNotNull { kept[ProposalKey(post.source, it.id)]?.takeIf { p -> p.post?.uuid == uuid } }
    }

    /// The card as this reader sees it.
    fun view(proposal: KeptProposal): ProposalCardView =
        ProposalCardView.of(proposal, boxes.links, deciding[proposal.key], notes[proposal.key])

    /// A card was opened (the second moment): it is read from the box again, even one the box did not fill before.
    fun opened(key: ProposalKey) {
        unreadHere -= key
        fill(key)
    }

    /// [decideNow], run here: leaving the chat meanwhile does not stop it halfway.
    fun decide(key: ProposalKey, accept: Boolean): Job = scope.launch { decideNow(key, accept) }

    /// Decides the proposal on its box as the person, with their token ([BoxesModel.asMember]: a 401 renewed once), never by a reply:
    /// only the reader whose link's actor is the record's `by.actor`, only while it waits, and an accept of a card only an admin
    /// accepts only where the box last said the token is an admin's. strut is the gate; this is the courtesy. The answer moves the
    /// card or is said on it.
    suspend fun decideNow(key: ProposalKey, accept: Boolean) {
        val proposal = kept[key] ?: return
        val box = linkOf(proposal, boxes.links) ?: return
        val shown = ProposalCardView.of(proposal, boxes.links, deciding[key])
        if (!(if (accept) shown.canAccept else shown.canReject)) return
        val gen = generation
        deciding = deciding + (key to accept)
        notes = notes - key
        try {
            val outcome = boxes.asMember(box) { clientFor(it).decide(key.id, accept) }
            if (gen == generation) took(key, outcome, box.shortName)
        } catch (e: CancellationException) {
            throw e
        } catch (e: BoxException) {
            if (gen == generation) notes = notes + (key to (e.message ?: ProposalWords.unreachable(box.shortName)))
        } catch (e: Exception) {
            if (gen == generation) notes = notes + (key to ProposalWords.unreachable(box.shortName))
        } finally {
            if (gen == generation) deciding = deciding - key
        }
    }

    /// What a decision answered, kept or said.
    private fun took(key: ProposalKey, outcome: ProposalDecided, name: String) {
        val current = kept[key] ?: return
        // A decision's answer says nothing of the reader (strut sends `viewer` on a read alone): the box's last word stands.
        fun asSaid(record: ProposalRecord) = record.copy(viewerAdmin = current.record.viewerAdmin)
        when (outcome) {
            is ProposalDecided.Decided -> take(current, asSaid(outcome.record))
            is ProposalDecided.AlreadyDecided -> {
                val record = outcome.record
                if (record == null) {
                    opened(key)
                } else {
                    // Still open (it waits on another proposal first): strut's words say why.
                    if (record.isOpen) notes = notes + (key to outcome.words)
                    take(current, asSaid(record))
                }
            }
            is ProposalDecided.NotYours -> {
                // `admin_required:` answers an accept alone: the token is no admin's after all (the link made again as a member's).
                if (outcome.adminOnly) boxSaid(current.source, admin = false)
                notes = notes + (key to if (outcome.adminOnly) ProposalWords.adminOnly(name) else ProposalWords.NOT_YOURS)
            }
            is ProposalDecided.Invalid -> notes = notes + (key to ProposalWords.refused(name, outcome.words))
            ProposalDecided.Gone -> {
                notes = notes + (key to ProposalWords.gone(name))
                keep(current.copy(ending = KeptProposal.Ending(KeptProposal.Ending.Kind.GONE, current.readAtMs)))
            }
        }
    }

    /// The box's [record] as the card, only when it was made in the post's conversation; false when it was not.
    private fun take(current: KeptProposal, record: ProposalRecord): Boolean {
        if (current.conversation == null || record.by.conversation != current.conversation) return false
        keep(current.takeRead(record))
        return true
    }

    /// Reads [key]'s card from its box with the person's token, when this account is linked to the box at exactly the post's address:
    /// strut's record fills it and says how it stands, if it was made in the post's conversation. Not linked: nothing is requested.
    /// A 404 or 403, or a record from another conversation, leaves the card the post's title. A box that does not answer is tried again
    /// a few times, longer apart, then left until the next moment that reads it.
    private fun fill(key: ProposalKey) {
        val proposal = kept[key] ?: return
        if (!proposal.cardFromBox) return
        val box = linkOf(proposal, boxes.links) ?: return
        if (!filling.add(key)) return
        val gen = generation
        scope.launch {
            try {
                var failed = 0
                while (true) {
                    val read: ProposalRead? = try {
                        boxes.asMember(box) { clientFor(it).proposal(key.id) }
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: BoxException) {
                        // No longer linked, the link let go, or an answer that can't be read: nothing to try again.
                        if (gen == generation) unreadHere += key
                        return@launch
                    } catch (e: Exception) {
                        null
                    }
                    if (gen != generation) return@launch
                    val current = kept[key] ?: return@launch
                    when (read) {
                        is ProposalRead.Record -> {
                            if (take(current, read.record)) unreadHere -= key else unreadHere += key
                            // Said of the reader, so it holds even when the record is not the card.
                            boxSaid(current.source, read.record.viewerAdmin)
                            return@launch
                        }
                        ProposalRead.Gone, ProposalRead.Forbidden -> {
                            unreadHere += key
                            return@launch
                        }
                        null -> {
                            unreadHere += key
                            if (++failed >= GIVEN_UP_AFTER) return@launch
                            sleep(backoff(failed))
                            if (gen != generation) return@launch
                        }
                    }
                }
            } finally {
                if (gen == generation) filling -= key
            }
        }
    }

    /// The box at [source] said whether the token Peel holds there is on an admin's link ([ProposalRecord.viewerAdmin]): its last read
    /// (`viewer.admin`, none for no), or an accept refused as an admin's (false). The word is the link's, not one proposal's, so every
    /// card of the box read from it takes it, and a restart draws them as the box last said.
    private fun boxSaid(source: String, admin: Boolean) {
        for (proposal in kept.values) {
            val record = proposal.record
            if (proposal.source != source || !record.isStrutsRecord || record.viewerAdmin == admin) continue
            keep(proposal.copy(record = record.copy(viewerAdmin = admin)))
        }
    }

    /// Keeps [proposal] in memory and, in order, in the store; the same again writes nothing.
    private fun keep(proposal: KeptProposal) {
        if (kept[proposal.key] == proposal) return
        kept = kept + (proposal.key to proposal)
        val store = store ?: return
        val previous = writes
        writes = scope.launch(writeDispatcher) {
            previous?.join()
            try {
                store.keepProposal(proposal)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                com.sphinx.peel.diagnostics.Diagnostics.note(com.sphinx.peel.diagnostics.ErrorKinds.of(e))
            }
        }
    }

    companion object {
        /// How many reads in a row with no answer before a card is left until its next moment.
        const val GIVEN_UP_AFTER = 4

        /// One HTTP client for every box's proposals.
        private val sharedHttp: BoxHttp by lazy { OkHttpBox() }

        /// How long a read waits after [failed] reads in a row got no answer (ms): 5 s, then twice as long, at most a minute.
        internal fun backoff(failed: Int): Long = minOf(60_000L, 5_000L shl (failed - 1).coerceIn(0, 4))

        /// The box [proposal] is on, of [links]: the one at exactly its post's address, trailing `/` aside (phase 58's rule). Null for
        /// any other: a box this account isn't linked to, or a forged address, gets no token.
        fun linkOf(proposal: KeptProposal, links: List<BoxLink>): BoxLink? {
            val address = proposal.box ?: return null
            return links.firstOrNull { it.url.trimEnd('/') == address.trimEnd('/') }
        }

        /// Whether the reader linked to [box] decides [proposal]: strut's record of it, made in the post's conversation, names that
        /// link's actor as the person its turn ran as. A post's own word never makes anyone the decider.
        fun decides(proposal: KeptProposal, box: BoxLink): Boolean {
            val record = proposal.record
            return record.isStrutsRecord && record.by.actor != null && record.by.actor == box.actor &&
                proposal.conversation != null && record.by.conversation == proposal.conversation
        }

        /// Who posted [row], by the alias it was sent with.
        internal fun poster(row: MessageRow): String? =
            row.sender?.let { runCatching { JSONObject(it).optString("alias") }.getOrNull() }?.ifEmpty { null }
    }
}
