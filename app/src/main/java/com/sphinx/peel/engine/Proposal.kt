package com.sphinx.peel.engine

import org.json.JSONArray
import org.json.JSONObject
import org.json.JSONTokener

// A strut proposal (strut's plans/proposals.md, specs/API.md §12): a tool call an agent made that a person must approve. strut records it
// and runs nothing; the person's accept runs the step. Ported from `peel`'s `PeelCore/Proposal.swift` and `Storage+Proposals.swift`
// (`ProposalRecord`, `ProposalCard`, `StrutProposals`, `TribePost`, `KeptProposal`) for one use only: a linked box's Jamie's proposal
// post in a tribe (docs/phases/61-box-proposal-cards.md; peel's docs/box-proposals.md §1.1). Pure; JVM-tested (`ProposalTest`).
//
// Not ported, by the plan's D6 and D8: a workspace's tribe cards (`StrutProposals` with a `workspace`, Hive's), Peel's own strut's cards (the bridge's
// `approve` requests), a workspace's list at the end of the agent chat, the owner's answer by a reply (`TribeDecider`, `answerInTribe`),
// and the dates strut writes on a record (nothing here shows them).

/// strut's record of one proposal, as Peel reads it (iOS `ProposalRecord`). Every word in it was written by a model or another host, so
/// it is read bounded and cleaned, and nothing in it is acted on but by the person's click.
data class ProposalRecord(
    val id: String,
    /// The registry step type: `package/install`, `app/grant`.
    val step: String,
    val title: String,
    /// What the step read at proposal time, plain text with its lines.
    val summary: String? = null,
    /// The model's reason, in its own words: shown apart, never as a fact.
    val rationale: String? = null,
    /// The card as strut computed it; null on a record from before strut#404, drawn from the title, summary and input ([shownCard]).
    val card: ProposalCard? = null,
    val status: Status,
    val by: By = By(),
    /// Who may accept it (strut's `approver`): `"admin"` is only an admin's (a linked admin accepts with a fresh proposal-bound
    /// Sphinx signature; anyone else gets `403 admin_required:` and may still reject).
    val approver: String? = null,
    val decision: Decision? = null,
    val result: Outcome? = null,
    /// What will run, as JSON text; null when it is more than Peel keeps ([inputCut]), or the record had none.
    val input: String? = null,
    val inputCut: Boolean = false,
    /// The record has a `card` this Peel cannot read: the input stands in.
    val cardUnreadable: Boolean = false,
) {
    enum class Status(val raw: String) {
        PENDING("pending"),
        /// Briefly, while the step runs after an accept.
        ACCEPTED("accepted"),
        REJECTED("rejected"),
        APPLIED("applied"),
        /// The step ran and failed.
        FAILED("failed");

        /// Nothing more will happen to it.
        val isFinal: Boolean get() = this == REJECTED || this == APPLIED || this == FAILED

        /// How far along: waiting, the step running, over.
        val stage: Int get() = when (this) { PENDING -> 0; ACCEPTED -> 1; else -> 2 }

        companion object {
            fun of(raw: Any?): Status? = entries.firstOrNull { it.raw == raw }
        }
    }

    /// Who proposed it: strut writes it on its record, a post never does.
    data class By(
        val workflow: String = "",
        val runId: String = "",
        /// The person the turn ran as: only their own token decides it. As strut wrote it, compared exactly.
        val actor: String? = null,
        /// The conversation (strut thread) it was made in: a box's Jamie's tribe turns are `host/sphinx/…`. As strut wrote it.
        val conversation: String? = null,
    )

    data class Decision(val accepted: Boolean, val reason: String? = null)

    /// How the step went once accepted.
    data class Outcome(val error: String? = null)

    /// Only an admin accepts it: a non-admin sees Reject alone, while a linked admin signs a fresh proposal challenge on Accept.
    val adminOnly: Boolean get() = approver == "admin"

    /// Whether it still waits on someone, or runs.
    val isOpen: Boolean get() = !status.isFinal

    /// A tribe post's reference to it alone (the stub: id, step, title, status, url): no card and no input, so its card is the box's to give.
    val isStub: Boolean get() = card == null && !cardUnreadable && input == null && !inputCut

    /// Whether this is strut's own record, read from it: strut writes the run that proposed it, a post never does.
    val isStrutsRecord: Boolean get() = by.runId.isNotEmpty()

    /// The card drawn for it: strut's, else one from the title, the summary and the input, as strut builds a generic one.
    val shownCard: ProposalCard get() = card ?: ProposalCard.generic(title, summary, input, cut = inputCut || cardUnreadable)

    /// As Peel keeps it (`proposal.record`): strut's shape, with what was cut or unreadable said, read back by [kept].
    fun toJson(): JSONObject = JSONObject().apply {
        put("id", id); put("step", step); put("title", title); put("status", status.raw)
        summary?.let { put("summary", it) }
        rationale?.let { put("rationale", it) }
        card?.let { put("card", it.toJson()) }
        put("by", JSONObject().apply {
            put("workflow", by.workflow); put("runId", by.runId)
            by.actor?.let { put("actor", it) }
            by.conversation?.let { put("conversation", it) }
        })
        approver?.let { put("approver", it) }
        decision?.let { d -> put("decision", JSONObject().put("action", if (d.accepted) "accept" else "reject").apply { d.reason?.let { put("reason", it) } }) }
        result?.let { r -> put("result", JSONObject().apply { r.error?.let { put("error", it) } }) }
        input?.let { text -> runCatching { JSONTokener(text).nextValue() }.getOrNull()?.let { put("input", it) } }
        if (inputCut) put("inputCut", true)
        if (cardUnreadable) put("cardUnreadable", true)
    }

    companion object {
        /// The most of an input kept, as JSON text.
        const val MAX_INPUT = 64 * 1024
        /// The longest actor or conversation read: strut's are short (`host/sphinx/<12 hex>`, `<actor>/<thread>`).
        const val LONGEST_NAME = 256

        private val ID = Regex("^[A-Za-z0-9_-]{1,64}$")

        /// strut's id form: 1 to 64 of base64url's characters (`src/proposals.ts`).
        fun isId(id: String): Boolean = ID.matches(id)

        /// The record as strut answers `GET /proposals/:id`, read bounded: an id, step and status it must have, in the shapes strut
        /// gives them; a status Peel does not know is refused rather than guessed; every text cleaned; unknown keys ignored. Null for
        /// anything else.
        fun strut(fields: JSONObject?): ProposalRecord? = read(fields, kept = false)

        /// strut's record in a body; null for anything else.
        fun strut(body: String): ProposalRecord? = strut(runCatching { JSONObject(body) }.getOrNull())

        /// A record as Peel kept it ([toJson]); null for one this build cannot read.
        fun kept(text: String): ProposalRecord? = read(runCatching { JSONObject(text) }.getOrNull(), kept = true)

        private fun read(fields: JSONObject?, kept: Boolean): ProposalRecord? {
            fields ?: return null
            val id = (fields.opt("id") as? String)?.takeIf(::isId) ?: return null
            val step = (fields.opt("step") as? String)?.let { TextLine.clean(it, 128) }?.ifEmpty { null } ?: return null
            val status = Status.of(fields.opt("status")) ?: return null
            fun line(value: Any?, max: Int) = (value as? String)?.let { TextLine.clean(it, max) }?.ifEmpty { null }
            fun block(value: Any?, max: Int) = (value as? String)?.let { TextLine.block(it, max) }?.ifEmpty { null }
            // Identities compared, never shown: kept exactly as strut wrote them, or not at all.
            fun name(value: Any?) = (value as? String)?.takeIf { it.length in 1..LONGEST_NAME && it.none(Char::isISOControl) }
            // Always written by strut; read leniently, since a record with none names no actor and so is no one's to decide.
            val by = fields.optJSONObject("by")
            val decision = fields.optJSONObject("decision")?.let { d ->
                when (d.opt("action")) {
                    "accept" -> Decision(true, block(d.opt("reason"), 500))
                    "reject" -> Decision(false, block(d.opt("reason"), 500))
                    else -> null
                }
            }
            val result = fields.optJSONObject("result")?.let { Outcome(block(it.opt("error"), 1000)) }
            var input: String? = null
            var inputCut = kept && fields.optBoolean("inputCut")
            fields.opt("input")?.takeIf { it != JSONObject.NULL }?.let { value ->
                val text = if (value is String) JSONObject.quote(value) else value.toString()
                if (text.toByteArray(Charsets.UTF_8).size > MAX_INPUT) inputCut = true else input = text
            }
            val given = fields.opt("card")?.takeIf { it != JSONObject.NULL }
            val card = given?.let(ProposalCard::of)
            return ProposalRecord(
                id = id, step = step, title = line(fields.opt("title"), 200) ?: step,
                summary = block(fields.opt("summary"), 4000), rationale = block(fields.opt("rationale"), 1000),
                card = card, status = status,
                by = By(
                    workflow = line(by?.opt("workflow"), 120) ?: "", runId = line(by?.opt("runId"), 120) ?: "",
                    actor = name(by?.opt("actor")), conversation = name(by?.opt("conversation")),
                ),
                approver = line(fields.opt("approver"), 40),
                decision = decision, result = result, input = input, inputCut = inputCut,
                cardUnreadable = (given != null && card == null) || (kept && fields.optBoolean("cardUnreadable")),
            )
        }
    }
}

/// What a person decides on, as data a host draws without knowing the step (strut's `src/proposal-card.ts`, version 1; iOS
/// `ProposalCard`): a title, a summary, up to twelve labelled values, the two buttons' words, and whether the fields cover all that runs.
data class ProposalCard(
    val title: String,
    val summary: String? = null,
    val fields: List<Field> = emptyList(),
    /// The buttons' words: "Install" and "Don't install", else Accept and Reject.
    val accept: String = ACCEPT,
    val reject: String = REJECT,
    /// False when the fields leave out part of what will run.
    val full: Boolean = true,
) {
    data class Field(val label: String, val value: String, val kind: Kind = Kind.TEXT, val danger: Boolean = false) {
        /// The value as shown: a value strut cut ([CUT_MARKER]) ends in "…".
        val shownValue: String get() = if (value.endsWith(CUT_MARKER)) value.dropLast(CUT_MARKER.length) + "…" else value
    }

    /// `markdown` and `ref` read as text for now; `code` is monospaced.
    enum class Kind(val raw: String) {
        TEXT("text"), CODE("code"), MARKDOWN("markdown"), REF("ref");

        companion object {
            fun of(raw: Any?): Kind = entries.firstOrNull { it.raw == raw } ?: TEXT
        }
    }

    /// Whether any field warns.
    val hasDanger: Boolean get() = fields.any { it.danger }

    /// strut's shape, as [of] reads it.
    fun toJson(): JSONObject = JSONObject().apply {
        put("v", VERSION); put("title", title); summary?.let { put("summary", it) }
        put("fields", JSONArray(fields.map { f -> JSONObject().put("label", f.label).put("value", f.value).put("kind", f.kind.raw).put("danger", f.danger) }))
        put("actions", JSONObject().put("accept", accept).put("reject", reject))
        put("full", full)
    }

    companion object {
        const val VERSION = 1
        const val MAX_FIELDS = 12
        const val MAX_VALUE = 500
        /// What strut appends to a value it cut.
        const val CUT_MARKER = "… (see full input)"
        const val ACCEPT = "Accept"
        const val REJECT = "Reject"

        /// strut's `card`: null for another version or shape, so the record's title, summary and input stand in. Fields that are not a
        /// label and a value are skipped, a kind not known reads as text, extras are ignored.
        fun of(value: Any?): ProposalCard? {
            val card = value as? JSONObject ?: return null
            if (WalletProtocol.integer(card.opt("v")) != VERSION.toLong()) return null
            val title = (card.opt("title") as? String)?.let { TextLine.clean(it, 200) }?.ifEmpty { null } ?: return null
            val given = card.optJSONArray("fields") ?: JSONArray()
            val fields = (0 until minOf(given.length(), MAX_FIELDS)).mapNotNull { i ->
                val field = given.optJSONObject(i) ?: return@mapNotNull null
                val label = field.opt("label") as? String ?: return@mapNotNull null
                val text = field.opt("value") as? String ?: return@mapNotNull null
                Field(TextLine.clean(label, 120), TextLine.block(text, MAX_VALUE), Kind.of(field.opt("kind")), field.opt("danger") == true)
            }
            fun word(value: Any?, fallback: String) = (value as? String)?.let { TextLine.clean(it, 40) }?.ifEmpty { null } ?: fallback
            val actions = card.optJSONObject("actions")
            return ProposalCard(
                title, (card.opt("summary") as? String)?.let { TextLine.block(it, 4000) }?.ifEmpty { null }, fields,
                word(actions?.opt("accept"), ACCEPT), word(actions?.opt("reject"), REJECT), card.opt("full") == true,
            )
        }

        /// A card for a record with none (strut before #404), as strut builds its generic one: one field per top-level key of the input
        /// (A–Z: a parsed object keeps no order), strings as they are, anything else as JSON; a value over the cap cut with the marker;
        /// the first twelve keys; `full` false when anything was cut or left out.
        fun generic(title: String, summary: String?, input: String?, cut: Boolean = false): ProposalCard {
            var full = !cut
            fun field(label: String, value: Any, kind: Kind? = null): Field {
                var text = if (value is String) value else value.toString()
                var shown = kind ?: if (value is String) Kind.TEXT else Kind.CODE
                if (text.length > MAX_VALUE) {
                    text = text.take(MAX_VALUE - CUT_MARKER.length).trim() + CUT_MARKER
                    full = false
                }
                if (kind != null) shown = kind
                return Field(TextLine.clean(label, 120), TextLine.block(text, MAX_VALUE), shown)
            }
            val fields = mutableListOf<Field>()
            when (val value = input?.let { runCatching { JSONTokener(it).nextValue() }.getOrNull() }) {
                null, JSONObject.NULL -> Unit
                is JSONObject -> {
                    val keys = value.keys().asSequence().toList().sorted()
                    for (key in keys.take(MAX_FIELDS)) value.opt(key)?.takeIf { it != JSONObject.NULL }?.let { fields += field(key, it) }
                    if (keys.size > MAX_FIELDS) full = false
                }
                // Not an object: the whole input as one field, as code, as strut shows it.
                else -> fields += field("input", value, Kind.CODE)
            }
            return ProposalCard(title, summary, fields, full = full)
        }
    }
}

/// Where a proposal is, as kept (`proposal.source`): a box's, `box:<address>` (iOS `ProposalSource.box`), which no peer id can be.
object ProposalSource {
    private const val BOX = "box:"

    /// A box's source: its address, trailing `/` aside, as [BoxLink.peer] names a linked one.
    fun box(address: String): String = BOX + address.trimEnd('/')

    /// The box's address of a box's source; null for any other.
    fun address(source: String): String? = source.takeIf { it.startsWith(BOX) }?.removePrefix(BOX)?.ifEmpty { null }
}

/// One proposal and where it is.
data class ProposalKey(val source: String, val id: String)

/// A post in a tribe whose card a proposal is (iOS `TribePost`): Jamie's, in that tribe, by the member who posted it (their alias as
/// sent, which the tribes server keeps unique in the tribe). The card stays on that post, and only a post in its thread from the same
/// member says how it ended.
data class TribePost(
    /// The tribe, by its key.
    val tribe: String,
    /// The post's uuid.
    val uuid: String,
    /// Who posted it, by alias.
    val poster: String? = null,
    /// The thread the post is in when it is not its own: Jamie's post replies to the mention, so it is the mention's, where its
    /// outcome comes too. Null for a post that starts its thread.
    val thread: String? = null,
) {
    /// The thread its outcome comes in.
    val threadRoot: String get() = thread ?: uuid
}

/// What a post in a tribe says of a box's proposals (`metadata.strut`, peel's docs/box-proposals.md §1.1 and §4): its box, the
/// conversation its turn ran in, the proposals it made (each with a `url`: a card under it) and how others ended (no `url`). Whoever
/// posted wrote it, and in a tribe that is anyone: its box is only an address to match against the reader's own links, its entries
/// only ids to read from that box, never by themselves.
data class BoxProposalPost(
    /// The box's address as the post names it ([BoxTarget.address]).
    val box: String,
    /// The conversation the post's turn ran in: a record is the card only when it was made there.
    val conversation: String,
    val proposed: List<ProposalRecord>,
    val outcomes: List<ProposalRecord> = emptyList(),
) {
    /// Where its proposals are.
    val source: String get() = ProposalSource.box(box)

    companion object {
        /// The most entries read from one post.
        const val MOST = 10

        /// A text message's body, if its metadata names a box's proposals.
        fun of(body: String?): BoxProposalPost? {
            if (body == null || !(body.contains("proposals") || body.contains("\\u"))) return null
            return of(AgentMessages.metadata(body)?.opt("strut"))
        }

        /// What a post's entry is read for: the stub (`{ id, step, title, status, url }`) and an outcome's `error`. Nothing else: who
        /// proposed it, who may accept it, its card and its input are strut's record's to say, never a post's.
        private val STUB_KEYS = listOf("id", "step", "title", "status", "url")

        /// `metadata.strut`, read where there is no `workspace` (Hive's, which Android draws no card for, D8): `box` through phase
        /// 58's reader, `conversation` a string, then up to [MOST] entries. One with a `url` is a proposal the post made; one without is
        /// an outcome, kept only when it says something (not "pending"). Each entry is read as a stub ([STUB_KEYS]). Null when it names
        /// no box, no conversation, or no entry Peel can read: today's daemon's post (`{ conversation, proposals: [{ id, title }] }`)
        /// among them.
        fun of(strut: Any?): BoxProposalPost? {
            val fields = strut as? JSONObject ?: return null
            if (fields.has("workspace")) return null
            val box = BoxTarget.address(fields.opt("box")) ?: return null
            val conversation = (fields.opt("conversation") as? String)
                ?.takeIf { it.length in 1..ProposalRecord.LONGEST_NAME && it.none(Char::isISOControl) } ?: return null
            val entries = fields.opt("proposals") as? JSONArray ?: return null
            val proposed = mutableListOf<ProposalRecord>()
            val outcomes = mutableListOf<ProposalRecord>()
            val ids = mutableSetOf<String>()
            for (i in 0 until minOf(entries.length(), MOST)) {
                val given = entries.optJSONObject(i) ?: continue
                val entry = JSONObject()
                for (key in STUB_KEYS) given.opt(key)?.let { entry.put(key, it) }
                val carried = entry.opt("url") is String
                if (!carried && given.has("error")) entry.put("result", JSONObject().put("error", given.opt("error")))
                val record = ProposalRecord.strut(entry) ?: continue
                if (!ids.add(record.id)) continue
                if (carried) proposed += record else if (record.status != ProposalRecord.Status.PENDING) outcomes += record
            }
            if (proposed.isEmpty() && outcomes.isEmpty()) return null
            return BoxProposalPost(box, conversation, proposed, outcomes)
        }
    }
}

/// A proposal as Peel last read it (iOS `KeptProposal`, `proposal` v20): its record, where it is, the post whose card it is and that
/// post's conversation, when it was read, and how it ended for Peel. Kept so a restart draws every card as it last stood.
data class KeptProposal(
    val source: String,
    val record: ProposalRecord,
    /// When it was last read: the post's or an outcome's time (ms), which the posts' order goes by.
    val readAtMs: Long,
    /// How it ended for Peel; null while it is open.
    val ending: Ending? = if (record.status.isFinal) Ending(Ending.Kind.FINAL, readAtMs) else null,
    /// The post whose card it is.
    val post: TribePost? = null,
    /// The post's conversation: strut's record is the card only when made there.
    val conversation: String? = null,
) {
    /// How a proposal ended for Peel: strut said it is final, or the box no longer has it.
    data class Ending(val kind: Kind, val atMs: Long) {
        enum class Kind(val word: String) {
            FINAL("final"), GONE("gone");

            companion object {
                fun of(word: String?): Kind? = entries.firstOrNull { it.word == word }
            }
        }
    }

    val key: ProposalKey get() = ProposalKey(source, record.id)

    /// Whether Peel is done with it, one way or another.
    val isOver: Boolean get() = ending != null

    /// The box's address it is on.
    val box: String? get() = ProposalSource.address(source)

    /// Whether its card comes from the box: still the post's stub, or the box's record read in its place.
    val cardFromBox: Boolean get() = post != null && (record.isStub || record.isStrutsRecord)

    /// [record] in place of what was read before: the ending set once, the first time a read finds it final, and cleared should strut
    /// say it is open after all: strut's word wins.
    fun updated(record: ProposalRecord, atMs: Long): KeptProposal = copy(
        record = record, readAtMs = atMs,
        ending = if (!record.status.isFinal) null else ending ?: Ending(Ending.Kind.FINAL, atMs),
    )

    /// The post that made it ([carrier], its stub, dated [atMs]) again: the status stays the latest word's (a copy of the post coming
    /// round again never reopens a decided one), and once the box's record is read it stands: a post's stub never writes over it.
    fun takeCarrier(carrier: ProposalRecord, on: TribePost, atMs: Long): KeptProposal {
        var next = this
        if (post == null) next = next.copy(post = on, readAtMs = atMs)
        else if (post.uuid == on.uuid && post.thread == null && on.thread != null) next = next.copy(post = post.copy(thread = on.thread))
        if (record.isStrutsRecord) return next
        return next.copy(record = carrier.copy(status = record.status, decision = record.decision ?: carrier.decision, result = record.result ?: carrier.result))
    }

    /// The box's record of it, read with the person's token in place of a stub: its card, words, input and who proposed it, and
    /// strut's word on how it stands, newer than a post's; but never taken back behind the posts (a read that left before Jamie's word
    /// came back after it). It stays on its post and the posts' clock.
    fun takeRead(read: ProposalRecord): KeptProposal {
        var taken = read
        if (read.status.stage < record.status.stage) {
            taken = read.copy(status = record.status, decision = record.decision ?: read.decision, result = record.result ?: read.result)
        }
        return updated(taken, readAtMs)
    }

    /// A post in the card's thread saying how it ended, or that the step runs, dated [atMs]: the later word wins, and nothing reopens
    /// a decided one.
    fun takeOutcome(outcome: ProposalRecord, atMs: Long): KeptProposal {
        if (atMs < readAtMs || (isOver && !outcome.status.isFinal) || outcome.status.stage < record.status.stage) return this
        val settled = record.copy(status = outcome.status, decision = outcome.decision ?: record.decision, result = outcome.result ?: record.result)
        return updated(settled, atMs)
    }
}

/// Where the kept proposals live (`Storage`'s `proposal` table); a test's stand-in keeps them in memory.
interface ProposalStore {
    /// Every proposal kept.
    fun proposals(): List<KeptProposal>

    /// Keeps [proposal] as it stands, in place of what was kept of it.
    fun keepProposal(proposal: KeptProposal)
}

/// A fresh proposal-bound Sphinx key signature for accepting an admin-only proposal on a linked box (`POST /proposals/:id/decide`,
/// strut's specs/API.md §12; iOS `ProposalSignature`).
data class ProposalSignature(
    val challenge: String,
    val key: String,
    val sig: String,
) {
    constructor(challenge: BoxChallenge, signed: VisitorSignature) : this(challenge.text, signed.key, signed.sig)
}

/// How a read of one proposal on a box ended (iOS `ProposalRead`).
sealed class ProposalRead {
    /// Live `viewer.admin` when strut answered 200; null on 403/404, which carry no viewer standing.
    open val viewerAdmin: Boolean? get() = null

    data class Record(
        val record: ProposalRecord,
        /// Whether strut reported `viewer.admin == true` on this live read; false when absent (older strut) or non-boolean.
        override val viewerAdmin: Boolean = false,
    ) : ProposalRead()
    /// The box has no such proposal (404).
    data object Gone : ProposalRead()
    /// Not this person's to see (403).
    data object Forbidden : ProposalRead()
}

/// How a decision on a box ended (iOS `ProposalDecided`).
sealed class ProposalDecided {
    /// 200: the record after the decision (the step has run on an accept).
    data class Decided(val record: ProposalRecord) : ProposalDecided()
    /// 409: not to be decided now, with strut's words; the record as it stands, if strut sent it.
    data class AlreadyDecided(val record: ProposalRecord?, val words: String) : ProposalDecided()
    /// 403 `admin_signature_required:`: accepting an admin-only proposal with a linked-account person token requires a fresh
    /// proposal-bound Sphinx key signature.
    data object AdminSignatureRequired : ProposalDecided()
    /// 403: not this person's to decide; [adminOnly] for an accept only an admin gives (`admin_required:`).
    data class NotYours(val adminOnly: Boolean) : ProposalDecided()
    /// 400: strut refused the decision; it stays pending.
    data class Invalid(val words: String) : ProposalDecided()
    /// 404.
    data object Gone : ProposalDecided()
}

/// A box answered a proposals route with a status Peel does not take as an answer (a 5xx, say): read as no answer.
class ProposalUnanswered(val status: Int) : java.io.IOException("HTTP $status")
