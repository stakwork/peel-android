package com.sphinx.peel.engine

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import java.time.Instant
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/// The strut boxes this account is linked to (strut's plans/people-and-hosts.md §2.1; [BoxLink]; iOS `PeelUI/Boxes.swift`,
/// docs/phases/45-box-link.md): a box's `peel://strut/link` waits for the person's yes ("Link Peel to <host> as <name>?"), is signed
/// with the account's key and kept ([BoxStore]), its token renewed by signing again about daily while the
/// account is open. A box whose member removed the link (`403 not_linked`) is let go and said once. Opening one shows its own strut
/// UI as the member, where its apps are listed and opened ([home]); its apps are also listed in Apps, read as its member
/// ([readApps], [apps]) and each opened alone on the box ([page] of an app; docs/phases/59-box-apps.md). Observable: its state is
/// Compose state.
///
/// [dispatcher] is where its work runs and its state changes: the main thread in the app (iOS's `@MainActor`), so nothing here
/// races the screens that read it.
class BoxesModel(
    private val clientFor: (String) -> BoxClient = { BoxClient(it, sharedHttp) },
    private val dispatcher: CoroutineDispatcher = Dispatchers.Default,
    private val now: () -> Instant = { Instant.now() },
    /// How long the renewal loop waits (milliseconds).
    private val sleep: suspend (Long) -> Unit = { delay(it) },
    /// Whether a box on this device's own address may be linked and sent a token: a debug build's local strut (iOS: a
    /// development profile).
    private val allowsLoopback: Boolean = false,
) {
    /// The boxes linked, in the order they were linked.
    var links: List<BoxLink> by mutableStateOf(emptyList()); private set
    /// A box's link waiting for the person's yes ([take]).
    var asking: BoxLinkOffer? by mutableStateOf(null); private set
    /// The link being signed and posted, after the person's yes ([accept]).
    var linking: BoxLinkOffer? by mutableStateOf(null); private set
    /// The last thing that went wrong, in words; null once something works.
    var problem: String? by mutableStateOf(null)
    /// A box let go because its member removed the link there: said once.
    var notice: String? by mutableStateOf(null)

    /// Each box's apps as last read ([readApps]), by its address. In memory only, never kept: a box answers directly, so its apps
    /// show once it does.
    private var appsByBox: Map<String, List<WorkspaceApp>> by mutableStateOf(emptyMap())
    /// The boxes (their addresses) that did not answer the last read.
    private var unreadAppBoxes: Set<String> by mutableStateOf(emptySet())
    /// Whether a read of the boxes' apps is under way.
    var readingApps: Boolean by mutableStateOf(false); private set
    private val appsReading = Mutex()

    /// The linked boxes' apps as last read, in the order the boxes were linked: listed in Apps beside the workspaces' and pinned
    /// under Chats' Apps row (docs/phases/59-box-apps.md). A box forgotten or let go takes its apps at once.
    val apps: List<WorkspaceApp> get() = links.flatMap { appsByBox[it.url].orEmpty() }

    /// The linked boxes that did not answer the last read of their apps: Apps names them ("Couldn't read … just now").
    val unreadApps: List<BoxLink> get() = links.filter { it.url in unreadAppBoxes }

    /// Signs a box's challenge with the open account's key ([Engine.signBoxLink]); null while no account is open.
    var sign: (suspend (BoxChallenge) -> VisitorSignature)? = null
    /// The open account's own name (its alias), sent with a link.
    var accountName: (() -> String?)? = null
    /// The open account's own profile picture URL, synced to boxes with `syncPhoto` enabled.
    var accountPhotoUrl: (() -> String?)? = null

    private val scope = CoroutineScope(SupervisorJob() + dispatcher)
    private var store: BoxStore? = null
    /// What the account kept could not be read: nothing is written over it (a new link would replace every box kept) until it is
    /// read again.
    private var unreadable = false
    private var renewing: Job? = null
    /// The profile picture sync under way for each box ([pushPhoto]).
    private val photoSyncing = mutableMapOf<String, Job>()
    /// Whether the renewal loop is renewing right now (not sleeping): Peel coming to the front leaves it be.
    private var renewingNow = false
    /// Counts closes: what was begun before the last one keeps and says nothing.
    private var generation = 0

    /// Whether an account is open ([open]): linking needs one.
    val isOpen: Boolean get() = store != null

    /// Whether [links] are what the open account kept: it is open and its kept links could be read. Until then a box of the
    /// person's may be missing from them.
    val readsLinks: Boolean get() = store != null && !unreadable

    /// The account opened: what it kept, renewed whenever due while it stays open.
    fun open(store: BoxStore) {
        // Why a link opened before the account did was refused, still said.
        val said = if (this.store == null) problem else null
        close()
        this.store = store
        problem = said
        try {
            links = BoxLink.read(store)
        } catch (e: Exception) {
            unreadable = true
            problem = noted(e, "read your linked Stadeum servers")
        }
        keepRenewed()
    }

    /// The account closed (or locked): its boxes let go here, read again when it opens. A link waiting for a yes stays: one opened
    /// while Peel was locked waits for it.
    fun close() {
        generation++
        renewing?.cancel()
        renewing = null
        renewingNow = false
        photoSyncing.values.forEach { it.cancel() }
        photoSyncing.clear()
        store = null
        unreadable = false
        links = emptyList()
        linking = null
        problem = null
        notice = null
        appsByBox = emptyMap()
        unreadAppBoxes = emptySet()
    }

    /// The account is forgotten: its boxes go with it, since the links are its key's (iOS `Profile.delete`). A restore links again
    /// from the box.
    fun forgetAll() {
        val store = store
        close()
        asking = null
        try { store?.delete() } catch (e: Exception) { problem = noted(e, "forget your linked Stadeum servers") }
    }

    // Linking

    /// A box's `peel://strut/link?…`: it waits for the person's yes, unless Peel will not sign it ([BoxLinkOffer.problem]), which is
    /// said instead.
    fun take(offer: BoxLinkOffer) {
        problem = null
        notice = null
        val refusal = offer.problem(now().toEpochMilli(), allowsLoopback)
        if (refusal != null) {
            asking = null
            problem = refusal
            return
        }
        asking = offer
    }

    /// A `peel://strut/…` link that is not a box's link: said, nothing asked.
    fun takeBroken() {
        asking = null
        notice = null
        problem = BoxLinkOffer.BROKEN
    }

    /// No to the waiting link: nothing is signed.
    fun decline() {
        asking = null
    }

    /// Yes to the waiting link, taken at once ([asking] is null from here): signed with the account's key and posted to the box,
    /// and the link it answers kept. A challenge is good once, so a refused one is not offered again: the box's Connect makes
    /// another. The work, for a caller that waits for it; null when there was nothing to link.
    fun accept(syncPhoto: Boolean = true): Job? {
        val offer = asking ?: return null
        asking = null
        problem = refusal(offer)
        if (problem != null) return null
        notice = null
        return scope.launch { link(offer, syncPhoto)?.let { problem = it } }
    }

    /// Why Peel can't link to a box now, in words; null when it can.
    private fun refusal(offer: BoxLinkOffer): String? {
        linking?.let { busy -> return "Peel is still linking to ${busy.host}. Open the link from ${offer.host} again once it's done." }
        if (store == null || sign == null) return "Unlock Peel to link it to ${offer.host}."
        if (unreadable) return "Peel couldn't read the Stadeum servers it keeps, so it won't change them now. Quit and reopen Peel, then link again."
        return offer.problem(now().toEpochMilli(), allowsLoopback)
    }

    /// Links to a box the person said yes to: the one asked about ([accept]), or the one a Stadeum server they just linked names
    /// next ([StadeumSignInModel]). Why not, in words; null once it's kept.
    suspend fun link(offer: BoxLinkOffer, syncPhoto: Boolean = true): String? {
        refusal(offer)?.let { return it }
        val sign = sign ?: return null
        val gen = generation
        linking = offer
        val photoUrl = currentPhotoUrl
        return try {
            val signed = sign(offer.challenge)
            val link = clientFor(offer.box).link(
                offer.challenge, signed, accountName?.invoke(), now(), photoUrl = photoUrl, syncPhoto = syncPhoto,
            )
            if (gen == generation) keep(link)
            null
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            if (gen == generation) noted(e, "link Peel to ${offer.host}") else null
        } finally {
            if (gen == generation) linking = null
        }
    }

    // Profile picture sync

    private val currentPhotoUrl: String? get() = BoxLink.validPhotoUrl(accountPhotoUrl?.invoke())

    /// Enables or disables profile picture sync for [box]. Turning it on immediately pushes the current profile picture in the
    /// background.
    fun setSyncPhoto(enabled: Boolean, box: BoxLink): Job? {
        if (store == null || unreadable) return null
        val current = links.firstOrNull { it.url == box.url } ?: return null
        val wasEnabled = current.syncPhoto
        val updated = current.copy(syncPhoto = enabled)
        try {
            keep(updated)
        } catch (e: Exception) {
            problem = noted(e, "update profile picture sync for ${box.shortName}")
            return null
        }
        if (!enabled) {
            photoSyncing.remove(box.url)?.cancel()
            return null
        }
        val target = currentPhotoUrl
        if (!wasEnabled || updated.syncedPhotoUrl != target) {
            return pushPhoto(updated, target)
        }
        return null
    }

    /// Pushes the account's current profile picture (or `null` when removed) to every linked box where `syncPhoto` is enabled
    /// and `syncedPhotoUrl` differs from the current URL. Safe to call from any thread.
    fun syncPhotosIfNeeded(): Job = scope.launch {
        val target = currentPhotoUrl
        val jobs = links.mapNotNull { box ->
            if (!box.syncPhoto || box.syncedPhotoUrl == target) null
            else pushPhoto(box, target)
        }
        jobs.forEach { it.join() }
    }

    private fun pushPhoto(box: BoxLink, photoUrl: String?): Job {
        photoSyncing.remove(box.url)?.cancel()
        val gen = generation
        val normalized = BoxLink.validPhotoUrl(photoUrl)
        var job: Job? = null
        job = scope.launch {
            try {
                val outcome = asMember(box) { link ->
                    clientFor(link.url).setPhoto(link, normalized)
                }
                if (gen != generation) return@launch
                val current = links.firstOrNull { it.url == box.url } ?: return@launch
                when (outcome) {
                    BoxClient.PhotoUpdate.Updated -> {
                        if (!current.syncPhoto) return@launch
                        runCatching { keep(current.copy(syncedPhotoUrl = normalized)) }
                    }
                    BoxClient.PhotoUpdate.Unlinked -> drop(current)
                    BoxClient.PhotoUpdate.Unsupported -> Unit
                }
            } catch (e: CancellationException) {
                throw e
            } catch (_: BoxTokenRefused) {
                // Refused even a renewed token: let go, as [home] and [readApps] do.
                if (gen == generation) links.firstOrNull { it.url == box.url }?.let { drop(it) }
            } catch (e: Exception) {
                if (gen == generation) {
                    com.sphinx.peel.diagnostics.Diagnostics.note(com.sphinx.peel.diagnostics.ErrorKinds.of(e))
                }
            } finally {
                if (gen == generation && photoSyncing[box.url] === job) photoSyncing.remove(box.url)
            }
        }
        if (job.isActive) photoSyncing[box.url] = job
        return job
    }

    /// Forget: the box's link and token gone from this device. The box keeps the link until its member removes it in Connect there.
    fun forget(box: BoxLink) {
        val store = store ?: return
        if (unreadable) {
            problem = "Peel couldn't read the Stadeum servers it keeps, so it won't change them now. Quit and reopen Peel, then try again."
            return
        }
        val kept = links.filter { it.url != box.url }
        try {
            BoxLink.write(kept, store)
            links = kept
            forgetApps(box.url)
            problem = null
        } catch (e: Exception) {
            problem = noted(e, "forget ${box.shortName}")
        }
    }

    // Opening

    /// The box's own strut UI as its member, to open ([BoxLink.home]): its token checked first. One the box no longer takes (a 401)
    /// is renewed once; a box that no longer links the key is let go ([notice]), as is one that refuses even a renewed token.
    /// Throws why it does not open.
    suspend fun home(box: BoxLink): OrgPageRequest {
        val kept = links.firstOrNull { it.url == box.url } ?: throw BoxException("Peel is no longer linked to ${box.shortName}.")
        if (clientFor(kept.url).accepts(kept)) return kept.home
        val renewed = renew(kept) ?: throw BoxException(unlinked(kept))
        if (!clientFor(renewed.url).accepts(renewed)) {
            drop(renewed)
            throw BoxException(unlinked(renewed))
        }
        return renewed.home
    }

    /// [home], or null with why it does not open in [problem] (or [notice], a box let go).
    suspend fun page(box: BoxLink): OrgPageRequest? {
        val gen = generation
        return try {
            val page = home(box)
            // Closed meanwhile: its token is not handed on.
            if (gen == generation) page else null
        } catch (e: CancellationException) {
            throw e
        } catch (e: Superseded) {
            null
        } catch (e: Exception) {
            if (gen == generation && links.any { it.url == box.url }) problem = noted(e, "open ${box.shortName}")
            null
        }
    }

    /// [target] alone on its box's own strut UI as the member (a box's deliverable in a tribe; strut's plans/tribe-cards-from-a-box.md
    /// §3), titled [title]: through [page], so its token is checked first and renewed once on a 401. Only on a box this account is
    /// linked to at exactly the target's address ([BoxTarget.on]); null for any other, or with why in [problem] (or [notice]).
    suspend fun page(target: BoxTarget, title: String?): OrgPageRequest? {
        val box = target.on(links) ?: return null
        return page(box)?.alone(target.query, target.value, title)
    }

    /// [app], one of a linked box's apps ([WorkspaceApp.box]), alone on that box's own strut UI as its member (`?app=<name>&solo=1`),
    /// titled with its title (docs/phases/59-box-apps.md): through [page], so its token is checked first and renewed once on a 401,
    /// and never in the address. Null for an app of no box linked here, or with why in [problem] (or [notice]).
    suspend fun page(app: WorkspaceApp): OrgPageRequest? {
        val box = links.firstOrNull { it.url == app.box } ?: return null
        return page(box)?.alone("app", app.name, app.title)
    }

    // A server's Jamie from the agent (peel's docs/box-agent-peer.md, D5)

    /// The linked servers the Mac puts on its strut as peers ([BoxLink.peers]): the ones the agent hands a
    /// turn to, and whose deliverables in the agent's DM open on them ([page] of a handle).
    fun peers(): List<BoxLink> = BoxLink.peers(links, allowsLoopback)

    /// A deliverable from [server]'s Jamie in the agent's DM, its handle naming the server by its id on the Mac's strut
    /// (`/peers/peel/…`, `@peel/<app>`; iOS `Boxes.page(on:showing:title:)`): alone on the server's own strut UI as its member,
    /// titled [title], that hop taken off ([AgentHandle.onOrg]) and a second kept for the server's own read-through. Through [page],
    /// so its token is checked first and renewed once on a 401, and never in the address. Null for a handle naming another, or
    /// with why in [problem] (or [notice]).
    suspend fun page(server: BoxLink, handle: AgentHandle, title: String?): OrgPageRequest? {
        val shown = handle.onOrg?.takeIf { it.peer == server.peerId } ?: return null
        return page(server)?.alone(shown.query, shown.value, title)
    }

    /// The linked box [url] points at and the app it names there ([BoxLink.appLink]): a box's app link tapped in a message (a
    /// tribe alert's "Chat with Jamie"), to open as its member rather than in the browser. Null for any other link.
    fun appLink(url: String): Pair<BoxLink, StrutAppLink>? =
        links.firstNotNullOfOrNull { box -> box.appLink(url)?.let { box to it } }

    /// [link]'s app on [box]'s own strut UI as its member, at the view it names (its `input`): through [page], so its token is
    /// checked first and renewed once on a 401, and never in the address. Null with why in [problem] (or [notice]).
    suspend fun page(box: BoxLink, link: StrutAppLink): OrgPageRequest? = page(box)?.app(link, title = link.app.app)

    /// Whether [page] is a box's this account is linked to: it stays open while the box does.
    fun shows(page: OrgPageRequest): Boolean = links.any { it.peer == page.peer }

    /// [call] as [box]'s member, with the link kept for it now (its places, [PlacesClient]): a token the box refused
    /// ([BoxTokenRefused]) is renewed once and [call] made again, as [home] does; a box that no longer links the key is let go
    /// ([notice]) and that is thrown in words.
    suspend fun <T> asMember(box: BoxLink, call: suspend (BoxLink) -> T): T {
        val gone = BoxException("Peel is no longer linked to ${box.shortName}.")
        val kept = links.firstOrNull { it.url == box.url } ?: throw gone
        try {
            return call(kept)
        } catch (_: BoxTokenRefused) {
            // Renewed below.
        }
        val renewed = try {
            renew(kept)
        } catch (_: Superseded) {
            throw gone
        } ?: throw BoxException(unlinked(kept))
        return call(renewed)
    }

    // A box's apps (docs/phases/59-box-apps.md)

    /// Reads each linked box's apps as its member (`GET /apps`, [asMember]: a refused token renewed once), together, each box's
    /// published as it answers. One that does not answer (no network, a timeout, a 5xx) keeps what it listed and is named
    /// ([unreadApps]); one that refuses otherwise (403, 404) lists none; one whose link is gone, or that refuses even a renewed
    /// token, is let go ([notice]) and its apps go with it. One read at a time: a second waits for the first, then reads again
    /// (Refresh). Runs on the model's thread, whoever calls it; cancelled with its caller, what answered stays.
    suspend fun readApps() = withContext(dispatcher) {
        appsReading.withLock {
            val gen = generation
            val boxes = links
            // Boxes no longer linked take their apps.
            appsByBox = appsByBox.filterKeys { url -> boxes.any { it.url == url } }
            if (boxes.isEmpty()) {
                unreadAppBoxes = emptySet()
                return@withLock
            }
            readingApps = true
            try {
                val unread = coroutineScope {
                    boxes.map { box -> async { box.url.takeIf { !readApps(box, gen) } } }.awaitAll().filterNotNull()
                }
                if (gen == generation) unreadAppBoxes = unread.toSet()
            } finally {
                readingApps = false
            }
        }
    }

    /// [box]'s apps read as its member and published; false when it did not answer, or refused.
    private suspend fun readApps(box: BoxLink, gen: Int): Boolean {
        val read: PeerRead = try {
            PeerRead.Answered(asMember(box) { clientFor(it.url).apps(it) })
        } catch (e: CancellationException) {
            throw e
        } catch (e: BoxTokenRefused) {
            // Refused even a renewed token: let go, as [home] lets one go (iOS `asMember`).
            if (gen == generation) links.firstOrNull { it.url == box.url }?.let { drop(it) }
            PeerRead.Failed(401)
        } catch (e: Exception) {
            PeerRead.failed(e)
        }
        // The account closed, or the box was forgotten or let go, meanwhile: nothing is published for it.
        if (gen != generation || links.none { it.url == box.url }) return read is PeerRead.Answered
        when (read) {
            is PeerRead.Answered -> appsByBox = appsByBox + (box.url to read.apps)
            is PeerRead.Failed -> if (read.lostAccess) appsByBox = appsByBox - box.url
        }
        return read is PeerRead.Answered
    }

    /// [url]'s apps gone: its box forgotten, let go, or linked again as another member.
    private fun forgetApps(url: String) {
        photoSyncing.remove(url)?.cancel()
        appsByBox = appsByBox - url
        unreadAppBoxes = unreadAppBoxes - url
    }

    // Renewing

    /// Peel came back to the front: a box due is renewed now, where the hourly look may have slept through its turn (Android's own),
    /// and any unsynced profile picture changes catch up.
    fun cameToFront() {
        if (store == null || renewingNow) return
        if (links.any { it.due(now()) }) {
            keepRenewed()
        } else {
            val target = currentPhotoUrl
            if (links.any { it.syncPhoto && it.syncedPhotoUrl != target }) {
                syncPhotosIfNeeded()
            }
        }
    }

    /// Renews each box when due, looking every hour while the account is open, and catches up any pending profile picture syncs.
    private fun keepRenewed() {
        renewing?.cancel()
        val gen = generation
        renewing = scope.launch {
            while (isActive && gen == generation) {
                renewingNow = true
                try {
                    renewDue()
                    if (gen == generation) syncPhotosIfNeeded().join()
                } finally {
                    if (gen == generation) renewingNow = false
                }
                sleep(3_600_000)
            }
        }
    }

    /// Renews every box that is due ([BoxLink.due]). A failure is said and tried again within the hour: the token lasts a week, and
    /// the key, which renews it, lasts.
    internal suspend fun renewDue(at: Instant = now()) {
        val gen = generation
        for (box in links.filter { it.due(at) }) {
            try {
                renew(box, at)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Superseded) {
                // Forgotten meanwhile: the others are still renewed.
                if (gen != generation) return
            } catch (e: Exception) {
                if (gen != generation) return
                problem = noted(e, "renew Peel's link to ${box.shortName}")
            }
        }
    }

    /// A new token for [box], kept; null when the box no longer links the key (`403 not_linked`): it is let go and [notice] says so.
    /// Throws [Superseded] when the account closed, or the box was forgotten or linked again (another member, another token)
    /// meanwhile: what is kept now is never replaced by a renewal of what was.
    internal suspend fun renew(box: BoxLink, at: Instant = now()): BoxLink? {
        val sign = sign ?: throw BoxException("Peel's account is not open.")
        val gen = generation
        val renewal = clientFor(box.url).renew(box, at, sign)
        if (gen != generation || links.none { it.url == box.url && it.token == box.token }) throw Superseded()
        return when (renewal) {
            is BoxClient.Renewal.Renewed -> { keep(renewal.link); renewal.link }
            BoxClient.Renewal.Unlinked -> { drop(box); null }
        }
    }

    /// Keeps [link] (the store first), in place of the box's earlier one.
    private fun keep(link: BoxLink) {
        val store = store ?: return
        if (unreadable) return
        val kept = links.toMutableList()
        val at = kept.indexOfFirst { it.url == link.url }
        // Linked again as another member: what the box listed to the one before is not theirs.
        val another = at >= 0 && kept[at].actor != link.actor
        if (at >= 0) kept[at] = link else kept += link
        BoxLink.write(kept, store)
        links = kept
        if (another) forgetApps(link.url)
        problem = null
    }

    /// Lets [box] go: its member removed the link there.
    private fun drop(box: BoxLink) {
        val store = store ?: return
        if (unreadable) return
        val kept = links.filter { it.url != box.url }
        runCatching { BoxLink.write(kept, store) }
        links = kept
        forgetApps(box.url)
        notice = unlinked(box)
    }

    /// What began before the account closed, or for a box forgotten since: it keeps and says nothing.
    internal class Superseded : Exception("superseded")

    companion object {
        /// What is said of a box that no longer links the key.
        fun unlinked(box: BoxLink): String = "${box.shortName} removed Peel's link, so Peel let it go. Link it again from Connect there."

        /// One HTTP client for every box: its connections and threads shared, as one `URLSession` is on iOS.
        private val sharedHttp: BoxHttp by lazy { OkHttpBox() }

        /// An error in words (iOS `PeelError.noted(_:couldNot:)`): noted in Diagnostics by its kind, never its text, and said as
        /// what could not be done, then why, as a sentence.
        internal fun noted(e: Exception, couldNot: String): String {
            com.sphinx.peel.diagnostics.Diagnostics.note(com.sphinx.peel.diagnostics.ErrorKinds.of(e))
            val why = sentence(e.message ?: e.javaClass.simpleName)
            return if (why.isEmpty()) "Could not $couldNot." else "Could not $couldNot. $why"
        }

        /// Words as a sentence (iOS `PeelError.sentence`): a capital first letter unless the first word is a name, and a full stop.
        internal fun sentence(words: String): String {
            var text = words.trim().trimEnd(',', ';', ':')
            if (text.isEmpty()) return ""
            val first = text.takeWhile { !it.isWhitespace() }.trim { !it.isLetterOrDigit() }
            if (first.isNotEmpty() && first.all { it.isLowerCase() || it in "'’-" }) text = text.substring(0, 1).uppercase() + text.substring(1)
            val ends = text.last() in ".!?…" || listOf(".)", "!)", "?)", ".\"", ".”").any { text.endsWith(it) }
            return if (ends) text else "$text."
        }
    }
}

/// A box's link in words (iOS `BoxWords`).
object BoxWords {
    /// The question: "Link Peel to <host> as <name>?".
    fun title(offer: BoxLinkOffer): String = "Link Peel to ${offer.host} as ${offer.challenge.person ?: "you"}?"

    /// Under it: what the yes does.
    fun question(offer: BoxLinkOffer): String {
        val who = offer.challenge.person ?: "you"
        return "${offer.host} will know your Sphinx account as $who: your @jamie in its tribes runs as $who, " +
            "and Peel opens its apps as $who. Link only if you just asked for this there."
    }
}

/// The boxes of the open account: one [BoxesModel] (iOS `AppModel.boxes`). Its work runs on the
/// main thread, and a box on this device's own address is linked only in a debug build ([NetworkPolicy.plainLoopbackAllowed]).
object Boxes {
    val model: BoxesModel by lazy {
        BoxesModel(
            dispatcher = Dispatchers.Main.immediate,
            allowsLoopback = NetworkPolicy.plainLoopbackAllowed(com.sphinx.peel.BuildConfig.DEBUG),
        )
    }

    /// The boxes as tribes' Jamies ([BoxJamies]): the tribe details' Jamie row, and Jamie's join requests approved.
    val jamies: BoxJamies by lazy { BoxJamies(model, dispatcher = Dispatchers.Main.immediate) }

    /// The boxes in group calls ([BoxCalls]): Jamie in a chat's call menu, and the person's own ticket into a call one is in.
    val calls: BoxCalls by lazy { BoxCalls(model, dispatcher = Dispatchers.Main.immediate) }

    /// The boxes' Jamies' proposals in tribes ([BoxProposals]): the cards under their posts, filled and decided on the box.
    val proposals: BoxProposals by lazy { BoxProposals(model, dispatcher = Dispatchers.Main.immediate) }
}
