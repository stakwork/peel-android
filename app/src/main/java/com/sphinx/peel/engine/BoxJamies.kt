package com.sphinx.peel.engine

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

// Jamie in a tribe, from a box (strut's plans/jamie-in-tribes.md §4, item 7; docs/phases/54-jamie-from-a-box.md): a tribe's owner
// picks, in the tribe's details, which of the boxes Peel is linked to answers `@jamie` there, or No Jamie. A pick links the tribe as a
// place on that box (`POST /people/places`), whose Sphinx daemon follows the list and joins; No Jamie, or another box, takes it off
// the box it was on (`DELETE`). A private tribe's join request from that box's Jamie is approved here, by the key the box answered.
// The Android side of iOS's `TribeJamiePicker`. Not ported: the "Knows who is speaking" switch (`ShowSenders`): Android marks no
// member to see senders, though it reads the mark another device put on one ([TribeMember.seesSenders]).

/// A linked box as a tribe's Jamie row reads it: its places as last read, or why they could not be.
data class JamieBox(val box: BoxLink, val read: BoxJamies.Read?) {
    val places: BoxPlaces? get() = (read as? BoxJamies.Read.Places)?.places
    val problem: String? get() = (read as? BoxJamies.Read.Failed)?.problem
}

/// What a tribe's Jamie row offers and shows picked (pure, JVM-tested in `BoxJamiesTest`).
object TribeJamie {
    /// No Jamie's id.
    const val NONE = ""

    /// A choice in the row: a box (its address) or No Jamie ("").
    data class Option(val id: String, val name: String)

    /// What the row offers: each box whose Sphinx host is ready, by name, in the order they were linked; one the tribe is linked on
    /// even when its host is not ready now, so the row says what is true; then No Jamie. Nothing at all when no box can answer.
    fun options(boxes: List<JamieBox>, tribe: String, noJamie: String): List<Option> {
        val offered = boxes.filter { b -> b.places?.let { it.jamie != null || it.place(tribe) != null } == true }
        if (offered.isEmpty()) return emptyList()
        return offered.map { Option(it.box.url, it.box.shortName) } + Option(NONE, noJamie)
    }

    /// The box the tribe is answered from (its address), or "" for none: the first box where the person linked it. Null until
    /// every box has answered, while none of those that did names it.
    fun pick(boxes: List<JamieBox>, tribe: String): String? {
        boxes.firstOrNull { it.places?.place(tribe) != null }?.let { return it.box.url }
        return if (boxes.all { it.places != null }) NONE else null
    }

    /// Whether the row shows: a box offers Jamie or holds the tribe, or one could not be read (it may).
    fun shows(boxes: List<JamieBox>, tribe: String): Boolean =
        boxes.any { b -> b.problem != null || b.places?.let { it.jamie != null || it.place(tribe) != null } == true }

    /// The keys of the boxes' Jamies that may join [tribe]: those of the boxes where the person linked it.
    fun jamies(boxes: List<JamieBox>, tribe: String): List<String> =
        boxes.mapNotNull { b -> b.places?.takeIf { it.place(tribe) != null }?.jamie }.distinct()

    /// The other Jamies in [tribe] (docs/phases/54-jamie-from-a-box.md, "One Jamie"; iOS `JamieChoices.otherJamies` and
    /// `TribeMembers.otherJamies`): on [members], the tribe's list as its owner ([owner], this account) reads it, beside the Jamies
    /// the person has there from [boxes], a member that is
    /// - marked to be told who is speaking ([TribeMember.seesSenders]): Peel on the Mac and the iPhone marks the Jamies it puts in,
    ///   so a marked one that is none of the person's is usually one never taken out, whose server is no longer linked here (Hive's,
    ///   after Peel stopped pairing with Hive); the mark is no proof, any owner's tool can set it;
    /// - listed under the name of one of the person's Jamies, with or without the `_2` the tribes server adds to the second of two
    ///   members of one name ([plainAlias]): one whose leave never reached the tribe. It may be a person who chose the name.
    /// Never one waiting to join (answered in Members), never the owner, never a key that is not one.
    ///
    /// None unless Peel knows where every Jamie of the person's is: the list read ([members] not null), and every linked box's
    /// last read answered by the box itself (none unread, failed or `404`, [BoxPlaces.answered]), each box that has the tribe
    /// saying its Jamie's key. Otherwise one of the person's own may be the one listed.
    fun otherJamies(boxes: List<JamieBox>, tribe: String, members: List<TribeMember>?, owner: String?): List<TribeMember> {
        if (members == null || boxes.any { it.places?.answered != true }) return emptyList()
        val linked = boxes.mapNotNull { it.places }.filter { it.place(tribe) != null }
        val mine = linked.map { it.jamie ?: return emptyList() }.toSet()
        val names = members.filter { it.pubkey.lowercase() in mine }.mapNotNull { it.alias?.let(::plainAlias) }.toSet()
        return members.filter { member ->
            val key = member.pubkey.lowercase()
            !member.pending && BoxPlaces.isKey(key) && key !in mine && !key.equals(owner, ignoreCase = true) &&
                (member.seesSenders || member.alias?.let { plainAlias(it) in names } == true)
        }
    }

    /// An alias without the `_2` the tribes server adds to the second of two members with one name (stakwork/sphinx
    /// `tribes/forward.rs`, `uniqueify_alias`).
    fun plainAlias(alias: String): String = if (alias.endsWith("_2") && alias.length > 2) alias.dropLast(2) else alias

    /// One other Jamie as the row lists it, so the owner sees which member its Remove takes out (iOS `TribeJamiePicker.line`):
    /// its name as the tribe lists it, on one line, and the ends of its key, since two may share a name.
    fun line(other: TribeMember): String {
        val name = TextLine.clean(other.alias ?: "", MAX_NAME).ifEmpty { "?" }
        val key = other.pubkey
        return if (key.length > 12) "$name · ${key.take(6)}…${key.takeLast(4)}" else name
    }

    /// What the row says above [others] (iOS `TribeJamiePicker.othersNote`), with [pick] the row's pick ([NONE] for none).
    fun othersNote(others: List<TribeMember>, pick: String?): OthersNote? {
        val other = others.firstOrNull() ?: return null
        if (others.none { it.seesSenders }) return OthersNote.SharedName(TextLine.clean(plainAlias(other.alias ?: ""), MAX_NAME))
        return if (pick == null || pick == NONE) OthersNote.NotLinkedHere else OthersNote.AnotherAnswers
    }

    /// The row's words above the other Jamies: of a marked one, that another Jamie answers too, or with no Jamie picked only that it
    /// is from a server not linked here (it may be one the person added on another device); of ones that only share the name, that
    /// two members do, which is why one reads `_2`: never that it is a Jamie, nor which to remove, since it may be a person.
    sealed interface OthersNote {
        data object AnotherAnswers : OthersNote
        data object NotLinkedHere : OthersNote
        data class SharedName(val name: String) : OthersNote
    }

    /// The longest name a line shows (iOS `TextLine.maxName`).
    const val MAX_NAME = 64
}

/// The owner's member list and Remove, as a tribe's Jamie row lists and removes another Jamie ([Engine.tribeOwner] in the app).
interface TribeOwner {
    /// This account's key.
    val key: String

    /// [tribe]'s members as its server lists them to the owner; null when it does not answer.
    suspend fun members(tribe: String): List<TribeMember>?

    /// Removes [member] (a key) from [tribe], as Members does (a type-16 message, at the tribe's message price).
    suspend fun remove(tribe: String, member: String)
}

/// Approves a box's Jamie waiting to join a tribe ([Engine.approveWaitingMember] in the app): true once approved, false when it is
/// not waiting (yet).
fun interface JamieApprover {
    suspend fun approve(tribe: String, key: String): Boolean
}

/// The open account's boxes as tribes' Jamies ([TribeJamie]; iOS `Stadeum`'s Jamie links and `TribeJamiePicker`, `AppModel+Jamie`'s
/// approval): each box's places read with its member's token ([BoxesModel.asMember]), a pick linked or unlinked at once, and a join
/// request in a tribe the person linked approved when it is that box's Jamie. Observable: its state is Compose state. Its work runs
/// on [dispatcher], the main thread in the app, as [BoxesModel]'s does.
class BoxJamies(
    private val boxes: BoxesModel,
    private val clientFor: (BoxLink) -> PlacesClient = { PlacesClient(it, sharedHttp) },
    dispatcher: CoroutineDispatcher = Dispatchers.Default,
    private val nowMs: () -> Long = System::currentTimeMillis,
    private val sleep: suspend (Long) -> Unit = { delay(it) },
) {
    /// One box's places as last read.
    sealed class Read {
        abstract val atMs: Long
        data class Places(val places: BoxPlaces, override val atMs: Long) : Read()
        data class Failed(val problem: String, override val atMs: Long) : Read()
    }

    /// Each box's last read, by [key]: its address and its member, whose places they are.
    private var reads: Map<String, Read> by mutableStateOf(emptyMap())
    /// Whether a read is under way.
    var reading: Boolean by mutableStateOf(false); private set
    /// The tribes a pick is under way in.
    var working: Set<String> by mutableStateOf(emptySet()); private set
    /// Why the last pick in a tribe, or approving its Jamie, did not go through, in words, by tribe.
    var problems: Map<String, String> by mutableStateOf(emptyMap()); private set

    private val scope = CoroutineScope(SupervisorJob() + dispatcher)
    private var current: Deferred<Unit>? = null
    /// Counts this device's links and unlinks: a read begun before one does not overwrite what it did.
    private var changes = 0
    /// The tribes a join request is being looked at in, and those a request arrived for meanwhile (looked at again).
    private val checking = mutableSetOf<String>()
    private val again = mutableSetOf<String>()
    /// Approvals sent this run of Peel, as "<tribe> <Jamie's key>": another costs the tribe's price again.
    private val approved = mutableSetOf<String>()

    /// Each tribe's members as its server last listed them to its owner ([readMembers]), by tribe (lower case).
    private var listed: Map<String, List<TribeMember>> by mutableStateOf(emptyMap())
    /// The Jamies leaving a tribe, as "<tribe> <key>" (lower case), and since when: one whose box was told to take it out by a pick
    /// here, or one the owner removed here. Its leave reaches the tribe a moment later, so for [LEAVING_MS] it is neither another
    /// Jamie nor removed again (iOS `JamieApprovals.leaving`): the tribes server counts a removal whether or not the member is there.
    private var leaving: Map<String, Long> by mutableStateOf(emptyMap())
    /// The tribes another Jamie is being removed from.
    var removing: Set<String> by mutableStateOf(emptySet()); private set
    /// Why another Jamie would not go, in words, by tribe.
    var removeProblems: Map<String, String> by mutableStateOf(emptyMap()); private set

    /// The boxes the open account is linked to ([BoxesModel.links]).
    val links: List<BoxLink> get() = boxes.links

    /// The linked boxes, each with its last read.
    fun boxes(): List<JamieBox> = boxes.links.map { JamieBox(it, reads[key(it)]) }

    /// Reads every linked box's places, unless every one was read in the last [ifOlderThanMs]; one read at a time, joined. A box that
    /// cannot be read keeps why ([JamieBox.problem]).
    suspend fun read(ifOlderThanMs: Long = 0) {
        val now = nowMs()
        if (ifOlderThanMs > 0 && boxes.links.all { b -> reads[key(b)]?.let { it is Read.Places && now - it.atMs < ifOlderThanMs } == true }) return
        val running = current?.takeIf { it.isActive } ?: scope.async { readAll() }.also { current = it }
        running.await()
    }

    private suspend fun readAll() {
        reading = true
        try {
            val links = boxes.links
            val began = changes
            val answers = coroutineScope {
                links.map { box ->
                    async {
                        try {
                            Read.Places(boxes.asMember(box) { clientFor(it).read() }, nowMs())
                        } catch (e: CancellationException) {
                            throw e
                        } catch (e: Exception) {
                            Read.Failed(BoxesModel.noted(e, "read which tribes have Jamie on ${box.shortName}"), nowMs())
                        }
                    }
                }.awaitAll()
            }
            // Linked or unlinked here while it was asked: older than what is kept, so the next look asks again.
            if (changes != began) return
            reads = links.indices.associate { key(links[it]) to answers[it] }
        } finally {
            reading = false
        }
    }

    /// [pick], run here: leaving the details meanwhile does not stop it halfway.
    fun choose(id: String, tribe: TribePlace): Job = scope.launch { pick(id, tribe) }

    /// The person picked [id] in [tribe]'s row: a box's address, or No Jamie (""). The tribe is linked on that box, then taken off
    /// every other it was on, so one Jamie answers there. What did not go through is said in [problems]; nothing is retried.
    suspend fun pick(id: String, tribe: TribePlace) {
        val all = boxes()
        if (tribe.key in working || id == TribeJamie.pick(all, tribe.key)) return
        working = working + tribe.key
        problems = problems - tribe.key
        val chosen = all.firstOrNull { it.box.url == id }
        var couldNot = if (id == TribeJamie.NONE) "remove Jamie" else "add Jamie from ${chosen?.box?.shortName ?: "that Stadeum server"}"
        try {
            if (id != TribeJamie.NONE) {
                chosen ?: throw BoxException("Peel is no longer linked to that Stadeum server.")
                val linked = boxes.asMember(chosen.box) { clientFor(it).link(tribe) }
                leaving = leaving - leavingKey(tribe.key, linked.jamie)
                changes++
                val was = (reads[key(chosen.box)] as? Read.Places)?.places ?: BoxPlaces.NONE
                reads = reads + (key(chosen.box) to Read.Places(was.linking(linked.place, "${BoxPlaces.SPHINX}:${linked.jamie}"), nowMs()))
            }
            for (other in all) {
                if (other.box.url == id) continue
                val place = other.places?.place(tribe.key) ?: continue
                couldNot = "remove Jamie from ${other.box.shortName}"
                val going = other.places?.jamie?.let { leavingKey(tribe.key, it) }
                going?.let { leaving = leaving + (it to nowMs()) }
                try {
                    boxes.asMember(other.box) { clientFor(it).unlink(place.key) }
                } catch (e: Exception) {
                    going?.let { leaving = leaving - it }
                    throw e
                }
                changes++
                reads = reads + (key(other.box) to Read.Places(other.places!!.unlinking(tribe.key), nowMs()))
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            problems = problems + (tribe.key to BoxesModel.noted(e, couldNot))
        } finally {
            working = working - tribe.key
        }
    }

    /// A request to join [tribe] arrived, or one waits there unanswered: approved, unasked, when the person linked the tribe on a
    /// box and the one waiting is that box's Jamie (iOS `AppModel.approveJamie`). The request names only an alias, so the tribes
    /// server's list of who waits is asked for the box's key ([JamieApprover]). A request that arrives while a look is under way is
    /// looked at again once it ends.
    fun requested(tribe: String, approver: JamieApprover) {
        if (boxes.links.isEmpty()) return
        if (!checking.add(tribe)) {
            again += tribe
            return
        }
        scope.launch {
            try {
                do {
                    again -= tribe
                    check(tribe, approver)
                } while (tribe in again)
            } finally {
                checking -= tribe
            }
        }
    }

    /// One look at [tribe]'s waiting members for its Jamies. The boxes are read again unless read in the last minute, and again when
    /// none names the tribe (linked on another device just now). The server may list a request a moment after it arrives, so it is
    /// asked up to three times, five seconds apart. Each approval goes once a run of Peel.
    internal suspend fun check(tribe: String, approver: JamieApprover) {
        read(ifOlderThanMs = 60_000)
        var keys = TribeJamie.jamies(boxes(), tribe)
        if (keys.isEmpty()) {
            read()
            keys = TribeJamie.jamies(boxes(), tribe)
        }
        for (jamie in keys) {
            val approval = "${tribe.lowercase()} $jamie"
            if (approval in approved) continue
            for (attempt in 0 until 3) {
                if (attempt > 0) sleep(5_000)
                try {
                    if (approver.approve(tribe, jamie)) {
                        approved += approval
                        break
                    }
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    // Still in Members to approve by hand.
                    problems = problems + (tribe to BoxesModel.noted(e, "approve Jamie"))
                    break
                }
            }
        }
    }

    // One Jamie (docs/phases/54-jamie-from-a-box.md, "One Jamie")

    /// [tribe]'s members as its server lists them to its owner, kept for [others]; one that could not be read forgets what was
    /// kept, so nothing is said from an old list. A throw is the list that could not be read.
    suspend fun readMembers(tribe: String, owner: TribeOwner) {
        val key = tribe.lowercase()
        val members = try {
            owner.members(tribe)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            listed = listed - key
            throw e
        }
        listed = if (members == null) listed - key else listed + (key to members)
        if (members == null) throw BoxException("The tribes server did not answer. Try again in a moment.")
    }

    /// The other Jamies in [tribe] beside the person's own ([TribeJamie.otherJamies]), as its member list was last read here for
    /// [owner] (this account's key): none until Peel's own links are read ([BoxesModel.readsLinks]), and never one leaving here.
    /// Never removed unasked: the row lists each, for the owner to remove ([remove]).
    fun others(tribe: String, owner: String): List<TribeMember> {
        if (!boxes.readsLinks) return emptyList()
        val now = nowMs()
        return TribeJamie.otherJamies(boxes(), tribe, listed[tribe.lowercase()], owner).filter { member ->
            leaving[leavingKey(tribe, member.pubkey)]?.let { now - it < LEAVING_MS } != true
        }
    }

    /// [removeOther], run here: leaving the details meanwhile does not stop it halfway.
    fun remove(member: TribeMember, tribe: String, owner: TribeOwner): Job = scope.launch { removeOther(member, tribe, owner) }

    /// The owner's confirmed Remove on another Jamie's line in [tribe] (iOS `AppModel.removeOtherJamie`): what the boxes and the
    /// tribe say is read again first, and only [member] goes, only while it still is another Jamie and on the list just read, and
    /// once: it is leaving from before the removal is sent, so a second tap sends nothing. The tribes server drops it, and its own
    /// service lets go of the tribe when it hears (a box drops the place). One that could not be sent is no longer leaving; why is
    /// said in [removeProblems].
    suspend fun removeOther(member: TribeMember, tribe: String, owner: TribeOwner) {
        val key = tribe.lowercase()
        if (key in removing) return
        removing = removing + key
        removeProblems = removeProblems - key
        try {
            read()
            readMembers(tribe, owner)
            val still = others(tribe, owner.key).firstOrNull { it.pubkey.equals(member.pubkey, ignoreCase = true) } ?: return
            val going = leavingKey(tribe, still.pubkey)
            leaving = leaving + (going to nowMs())
            try {
                owner.remove(tribe, still.pubkey)
            } catch (e: Exception) {
                leaving = leaving - going
                throw e
            }
            // Off the list held too: it is gone from the tribe once the server acts.
            listed[key]?.let { kept -> listed = listed + (key to kept.filter { !it.pubkey.equals(still.pubkey, ignoreCase = true) }) }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            removeProblems = removeProblems + (key to BoxesModel.noted(e, "remove ${TribeJamie.line(member)}"))
        } finally {
            removing = removing - key
        }
    }

    companion object {
        /// How long one taken out here is leaving, not another Jamie (iOS `JamieApprovals.leaving`).
        const val LEAVING_MS = 60_000L

        private fun leavingKey(tribe: String, key: String) = "${tribe.lowercase()} ${key.lowercase()}"

        /// One HTTP client for every box's places.
        private val sharedHttp: BoxHttp by lazy { OkHttpBox() }

        /// A box's reads are its member's: another account linked to the same box has its own.
        private fun key(box: BoxLink) = "${box.url} ${box.actor}"
    }
}
