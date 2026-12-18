package com.sphinx.peel.engine

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import org.json.JSONObject

// Jamie from a box in a group call (stadeum plans/group-calls.md §2, §5, §7 and plans/call-canvas.md §4;
// docs/phases/56-box-group-calls.md). A box's own voice service joins a Peel call, end-to-end encrypted with the call's key, and
// hears and speaks with the box's own models. A chat's call menu offers each linked box ([BoxLink]) whose strut says it can join a
// group call now on the call server's LiveKit (`GET /voice/calls`). Choosing one makes a room and a key, asks the box in first
// (`POST /voice/calls`), then posts the link with the key after `#` and joins encrypted. Anyone linked to the box that is in a call
// joins with their own ticket from it (`POST /voice/calls/ticket`), so what they ask Jamie runs as them. Pure but for the HTTP
// (behind [BoxHttp]), JVM-tested (`BoxCallsTest`).
//
// The same read says whether a box takes a Talk call (docs/phases/60-box-talk.md, peel's docs/box-talk.md): any box whose
// `GET /voice/calls` answers 200 has a voice service, and its strut forwards a 1:1 `POST /voice/calls` (no `mode`) from the person's
// token to it. Talk to Jamie then lists the box ([BoxCalls.talkHomes]) and starts its call as the box's member ([BoxCalls.talk]).

/// What a box says of its group calls (`GET /voice/calls`): whether its Jamie can join one now (true once strut's streaming
/// recognizer has answered), the LiveKit server it joins, and whether it can record a call on the canvas ([record]: false when no
/// package says what a call records onto, plans/call-canvas.md §8; null from a voice service before that, which always could).
/// [talk]: whether it takes a Talk call, true for any answer read from a 200 (it has a voice service, whatever [group] says: the 1:1
/// call uses strut's recognizer for each turn and does not wait for the streaming one); false for [NONE].
data class BoxCallStatus(val group: Boolean, val livekit: String, val record: Boolean? = null, val talk: Boolean = true) {
    /// Whether "Record on the canvas" is offered with this box: unless it says it can't.
    val records: Boolean get() = record != false

    companion object {
        /// A box that can't join group calls or take a Talk call: a strut from before the routes, one with no voice service, or
        /// one whose voice service is from before group calls.
        val NONE = BoxCallStatus(false, "", talk = false)

        /// `{ group, livekit, record? }`; null when it is not that. A `record` that is not true or false is as if absent.
        fun parse(body: String): BoxCallStatus? {
            val json = runCatching { JSONObject(body) }.getOrNull() ?: return null
            val group = json.opt("group") as? Boolean ?: return null
            val livekit = json.opt("livekit") as? String ?: return null
            return BoxCallStatus(group, livekit, json.opt("record") as? Boolean)
        }
    }
}

/// The person's own way into a call a box's Jamie is in (`POST /voice/calls/ticket`, group-calls.md §7): the box minted the token
/// under an identity it records against the person for the call, so a turn from it runs as them. In memory for one join, never
/// stored, logged or described with its token.
data class BoxTicket(
    /// The box's address.
    val box: String,
    /// The LiveKit server the box joined.
    val url: String,
    val room: String,
    /// The LiveKit access token (a JWT) for [room].
    val token: String,
    /// `box_` and 32 hex.
    val identity: String,
) {
    override fun toString() = "BoxTicket(${Seller.host(box) ?: box}, room $room, identity $identity, token not shown)"

    /// As a ticket into the call on the call server [callServer]: the LiveKit it names must be one of the call server's
    /// ([CallServer.ticketOn], where everyone else joins), and the token for [room], for [identity] and not yet expired. Throws
    /// [CallServer.TicketException] for anything else.
    fun callTicket(callServer: String, name: String, now: Long = System.currentTimeMillis()): CallTicket {
        val ticket = CallServer.ticketOn(callServer, url, token, room, name, now)
        if (ticket.identity != identity) throw CallServer.TicketException.MalformedToken
        return ticket
    }

    companion object {
        /// What the box's voice service mints: meet's identities always hold `__`, so nobody joining there can take one.
        private val IDENTITY = Regex("^box_[0-9a-f]{32}$")

        /// `{ url, room, token, identity }` for [room] from [box]; null when it is not that.
        fun parse(body: String, room: String, box: String): BoxTicket? {
            val json = runCatching { JSONObject(body) }.getOrNull() ?: return null
            fun text(name: String) = json.opt(name) as? String
            val url = text("url")?.takeIf { it.isNotEmpty() } ?: return null
            if (text("room") != room) return null
            val token = text("token")?.takeIf { it.length in 1..4096 && it.none(Char::isWhitespace) } ?: return null
            val identity = text("identity")?.takeIf { IDENTITY.matches(it) } ?: return null
            return BoxTicket(box, url, room, token, identity)
        }
    }
}

/// strut's group-call routes on one box (strut#881, forwarded to its voice service's `/calls`), with the token Peel holds there
/// ([BoxLink.token]): strut takes the person from it, as the starter or as whom a ticket is minted for.
class BoxCallsClient(private val box: BoxLink, private val http: BoxHttp) {
    /// The box as its messages name it.
    private val name: String get() = box.shortName

    /// Whether the box's Jamie can join a group call now, and on which LiveKit, and whether it takes a Talk call. A strut without
    /// the route (`404`), one with no voice service or whose voice service is down (`503`), and a voice service from before group
    /// calls, which has no `GET /calls` (`405`), can do neither.
    suspend fun status(): BoxCallStatus {
        val r = http.call("GET", "${box.url}/voice/calls", null, box.token, LIMIT, STATUS_SECONDS)
        if (r.status in NO_VOICE) return BoxCallStatus.NONE
        refused(r, "say whether Jamie can join a call")?.let { throw it }
        return BoxCallStatus.parse(r.body) ?: throw BoxException("$name's answer about calls could not be read.")
    }

    /// Brings the box's Jamie into [room] with the call's [key], recording it on the canvas with [record]
    /// (`POST /voice/calls { mode: "group", room, key, record? }`). Jamie's identity in the room. Throws why not, in words.
    suspend fun join(room: String, key: String, record: Boolean): String {
        val body = JSONObject().put("mode", "group").put("room", room).put("key", key)
        if (record) body.put("record", true)
        val r = http.call("POST", "${box.url}/voice/calls", body.toString(), box.token, LIMIT, JOIN_SECONDS)
        when (r.status) {
            409 -> throw BoxException("Jamie from $name is already in this call.")
            503 -> throw BoxException("Jamie from $name can't join a call right now" + (said(r.body)?.let { ": $it." } ?: "."))
        }
        refused(r, "bring Jamie into the call")?.let { throw it }
        val json = runCatching { JSONObject(r.body) }.getOrNull() ?: throw BoxException("$name's answer about the call could not be read.")
        // Never a call in the clear: a voice service that did not take the key is refused.
        if (json.opt("encrypted") != true) throw BoxException("$name can't join an encrypted call yet: its voice service needs an update.")
        return (json.opt("agent") as? String)?.takeIf { CallServer.isIdentity(it) }
            ?: throw BoxException("$name's answer about the call could not be read.")
    }

    /// The person's own ticket into [room], seen there as [name]; null when the box's Jamie is not in that call (`404`).
    suspend fun ticket(room: String, name: String): BoxTicket? {
        val body = JSONObject().put("room", room).put("name", name).toString()
        val r = http.call("POST", "${box.url}/voice/calls/ticket", body, box.token, LIMIT, TICKET_SECONDS)
        if (r.status == 404) return null
        refused(r, "let you into the call")?.let { throw it }
        return BoxTicket.parse(r.body, room, box.url) ?: throw BoxException("$name's answer about the call could not be read.")
    }

    /// A Talk call with the box's Jamie (docs/phases/60-box-talk.md): `POST /voice/calls` with an org's home's very body
    /// ([TalkHome.callBody]: the call's [key], [voice], `artifacts`; no `mode`, so strut's voice service makes a 1:1 call), its answer
    /// read with the same checks ([TalkTicket.parse]: `wss://`, the token for the room named, `encrypted: true`), and a refusal in the
    /// box's words ([TalkRefusal]). A 401 is the token's own ([BoxTokenRefused]), which [BoxesModel.asMember] renews once.
    suspend fun talk(voice: TalkVoice?, key: String): TalkTicket {
        val r = http.call("POST", "${box.url}/voice/calls", TalkHome.callBody(key, voice), box.token, TalkHome.REPLY_LIMIT, TalkHome.TIMEOUT_SECONDS)
        if (r.status == 401) throw BoxTokenRefused(name)
        if (r.status != 200) throw TalkRefusal.of(r.status, r.body, name)
        return TalkTicket.parse(r.body, name, key)
    }

    /// Null for a 200; else strut's refusal in words, the token's own ([BoxTokenRefused]) for a 401, which
    /// [BoxesModel.asMember] renews once.
    private fun refused(r: BoxResponse, couldNot: String): BoxException? = when (r.status) {
        200 -> null
        401 -> BoxTokenRefused(name)
        429 -> BoxException("$name is busy. Try again in a minute.")
        else -> BoxException("$name could not $couldNot: ${said(r.body) ?: "HTTP ${r.status}"}.")
    }

    companion object {
        /// The most an answer may be: a few short strings and a JWT.
        const val LIMIT = 64 * 1024
        const val STATUS_SECONDS = 20L
        /// strut gives the voice service 15 s to answer, and Jamie joins the room before it does.
        const val JOIN_SECONDS = 30L
        /// Short: joining any encrypted call asks every linked box first.
        const val TICKET_SECONDS = 10L
        /// `GET /voice/calls`'s answers that mean no voice service to call: no route, no (or no answering) voice service, or one from
        /// before group calls.
        private val NO_VOICE = setOf(404, 405, 503)

        private fun said(body: String): String? =
            (runCatching { JSONObject(body) }.getOrNull()?.opt("error") as? String)?.let { TextLine.clean(it, 200) }?.ifEmpty { null }
    }
}

/// The open account's boxes in group calls ([BoxCallsClient]): which can bring Jamie into a call now ([offered]), the box and the
/// "Record on the canvas" choice in each chat's call menu (kept while Peel runs, not stored), and the person's own ticket from a box
/// that is in a call. Observable: its state is Compose state. Its work runs on [dispatcher], the main thread in the app, as
/// [BoxesModel]'s does.
class BoxCalls(
    private val boxes: BoxesModel,
    private val clientFor: (BoxLink) -> BoxCallsClient = { BoxCallsClient(it, sharedHttp) },
    dispatcher: CoroutineDispatcher = Dispatchers.Default,
    private val nowMs: () -> Long = System::currentTimeMillis,
) {
    /// One box's last answer: what it said, or null when it could not be asked; and whether it takes a Talk call, as it last said
    /// (a read that fails keeps what was read before: a box down at that moment says so when the call starts).
    private data class Read(val status: BoxCallStatus?, val atMs: Long, val talk: Boolean)

    /// Each box's last answer, by [key]: its address and its member.
    private var reads: Map<String, Read> by mutableStateOf(emptyMap())
    /// Whether the boxes are being asked.
    var reading: Boolean by mutableStateOf(false); private set
    /// The call menu's options for each chat (iOS `CallStartSettings`), keyed by chat, as the last call in that chat left them or
    /// as changed since: kept with the account ([open]) as they change and as a call starts.
    var start: Map<String, StartSettings> by mutableStateOf(emptyMap()); private set
    /// Where [start] is kept: the open account's ([open]); none while no account is open.
    private var keep: ((String) -> Unit)? = null

    /// The start-call options kept for [chat], or the defaults if none yet.
    fun start(chat: String): StartSettings = start[chat] ?: StartSettings()

    private val scope = CoroutineScope(SupervisorJob() + dispatcher)
    private var current: Deferred<Unit>? = null

    /// The boxes that can bring Jamie into a call on [callServer] now, in the order they were linked.
    fun offered(callServer: String): List<BoxLink> = boxes.links.filter { offers(reads[key(it)]?.status, callServer) }

    /// Asks every linked box whether its Jamie can join a call, unless every one was asked in the last [ifOlderThanMs]; one ask at
    /// a time, joined. A box that can't be asked is not offered.
    suspend fun read(ifOlderThanMs: Long = 0) {
        val now = nowMs()
        if (ifOlderThanMs > 0 && boxes.links.all { b -> reads[key(b)]?.let { now - it.atMs < ifOlderThanMs } == true }) return
        val running = current?.takeIf { it.isActive } ?: scope.async { readAll() }.also { current = it }
        running.await()
    }

    private suspend fun readAll() {
        reading = true
        try {
            val links = boxes.links
            val answers = coroutineScope {
                links.map { box ->
                    async {
                        try {
                            boxes.asMember(box) { clientFor(it).status() }.let { Read(it, nowMs(), it.talk) }
                        } catch (e: CancellationException) {
                            throw e
                        } catch (e: Exception) {
                            Read(null, nowMs(), reads[key(box)]?.talk ?: false)
                        }
                    }
                }.awaitAll()
            }
            reads = links.indices.associate { key(links[it]) to answers[it] }
        } finally {
            reading = false
        }
    }

    /// One Talk to Jamie row per linked box that takes a Talk call ([BoxCallStatus.talk]), in the order they were linked (You ›
    /// Stadeum servers'). A box not read yet has none, so no row shows and then goes; a box forgotten or let go loses its row at
    /// once.
    val talkHomes: List<TalkHome> get() = boxes.links.filter { reads[key(it)]?.talk == true }.map(TalkHome::of)

    /// Starts a Talk call with [home]'s Jamie, a linked box's ([TalkHome.of]): as the box's member, with the token kept for it now
    /// ([BoxesModel.asMember]: a token the box refused is renewed once and the call asked again, each time with a fresh key). The
    /// room to join; throws why not, in words. A box no longer linked is never asked.
    suspend fun talk(home: TalkHome, voice: TalkVoice?): TalkTicket {
        val box = boxes.links.firstOrNull { home.isBox && it.peer == home.id } ?: throw BoxException("Peel is no longer linked to ${home.name}.")
        return boxes.asMember(box) { clientFor(it).talk(voice, TalkHome.newKey()) }
    }

    /// The open account's kept [start] ([StartSettings.decodeMap] of [saved]), and where changes to it go.
    fun open(saved: String?, keep: (String) -> Unit) {
        start = StartSettings.decodeMap(saved)
        this.keep = keep
    }

    /// The account closed: nothing kept here.
    fun close() {
        start = emptyMap()
        keep = null
    }

    private fun save(chat: String, change: (StartSettings) -> StartSettings) {
        val next = change(start(chat))
        if (next == start[chat]) return
        val updated = start + (chat to next)
        start = updated
        keep?.invoke(StartSettings.encodeMap(updated))
    }

    /// The box a call in [chat] brings Jamie from ([source]: the one chosen in [chat]'s call menu, No Jamie included, else
    /// [answersFrom], the tribe's "Answers from" as [TribeJamie.pick] gives it), while it is offered on [callServer]; else none.
    fun pick(chat: String, callServer: String, answersFrom: String? = null): BoxLink? =
        source(start(chat).jamie, answersFrom)?.let { url -> offered(callServer).firstOrNull { it.url == url } }

    /// Calls in [chat] bring Jamie from [box], or none, whatever the tribe answers from. Also what a call that starts keeps.
    fun choose(chat: String, box: BoxLink?) = save(chat) { it.copy(jamie = box?.url ?: TribeJamie.NONE) }

    /// A call started in [chat] bringing Jamie from [box], or none: kept for the next call in [chat]. A call that went without the
    /// box chosen because it could not come now (not ready, not read yet) leaves the choice as it was; before any was made in
    /// [chat], a call without Jamie keeps No Jamie.
    fun started(chat: String, box: BoxLink?) {
        if (box != null || start(chat).jamie == null) choose(chat, box)
    }

    /// Whether [box] can record a call on the canvas, as it last said ([BoxCallStatus.records]): "Record on the canvas" is offered
    /// with it only then.
    fun recordable(box: BoxLink): Boolean = reads[key(box)]?.status?.records ?: false

    /// Whether calls in [chat] with Jamie are recorded on the canvas: chosen ([StartSettings.record]), with a box that can
    /// ([answersFrom] as for [pick]).
    fun records(chat: String, answersFrom: String? = null): Boolean =
        start(chat).record && source(start(chat).jamie, answersFrom)?.let { url -> boxes.links.firstOrNull { it.url == url } }?.let(::recordable) == true

    /// "Record on the canvas", on or off for [chat].
    fun record(chat: String, on: Boolean) = save(chat) { it.copy(record = on) }

    /// Brings Jamie from [box] into [link]'s call, before the link is posted (group-calls.md §5): the box's token makes the room.
    /// [link] must be encrypted; a box never joins a call in the clear. Jamie's identity there; throws why not, in words.
    suspend fun bring(box: BoxLink, link: CallLink, record: Boolean): String {
        val key = link.encryptionKey ?: throw BoxException("Peel brings Jamie from ${box.shortName} only into an encrypted call.")
        return boxes.asMember(box) { clientFor(it).join(link.room, key, record) }
    }

    /// The person's own ticket into [link]'s call as [name], from the linked box whose Jamie is in it (group-calls.md §7): every
    /// box is asked at once, and the first in link order that is in the call answers. Null when none is, one could not be asked, or
    /// [link] is not encrypted (no box's Jamie is in a call in the clear, so no box is told of one).
    suspend fun ticket(link: CallLink, name: String): BoxTicket? {
        if (!link.isEncrypted) return null
        val links = boxes.links
        if (links.isEmpty()) return null
        val shown = ticketName(name)
        val answers = coroutineScope {
            links.map { box ->
                async {
                    try {
                        boxes.asMember(box) { clientFor(it).ticket(link.room, shown) }
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        null
                    }
                }
            }.awaitAll()
        }
        return answers.firstOrNull { it != null }
    }

    companion object {
        /// One HTTP client for every box's calls.
        private val sharedHttp: BoxHttp by lazy { OkHttpBox() }

        /// A box's answers are its member's: another account linked to the same box has its own.
        private fun key(box: BoxLink) = "${box.url} ${box.actor}"

        /// Whether a box that said [status] is offered for a call on [callServer]: its Jamie can join a group call now, on a
        /// LiveKit of that call server's (the one the call's other people join; group-calls.md §2).
        fun offers(status: BoxCallStatus?, callServer: String): Boolean =
            status != null && status.group && CallServer.isMediaServer(callServer, status.livekit)

        /// The box a chat's calls bring Jamie from, by its address (iOS `AppModel.callSource`): the call menu's [pick] whenever one
        /// was made ("" for No Jamie), else the tribe Jamie's [answersFrom] when it names a box (not while the boxes are still
        /// being read, nor for No Jamie); null for none.
        fun source(pick: String?, answersFrom: String?): String? = (pick ?: answersFrom)?.ifEmpty { null }

        /// What the others see the person as on a box's ticket: one line the voice service takes (1 to 128 UTF-16 units), so at
        /// most 64 characters, any of which may take two.
        fun ticketName(name: String): String = TextLine.clean(name, 64).trim().ifEmpty { "Peel user" }
    }
}

/// The call menu's options for one chat (iOS `CallStartSettings`; docs/phases/56-box-group-calls.md): the Jamie calls
/// bring ([jamie]: a box's address, or [TribeJamie.NONE] for No Jamie; null before any was chosen in that chat, when a tribe's
/// "Answers from" decides), and whether a call with a box's Jamie is recorded on the canvas. Kept per chat as
/// `Setting.CALL_START_SETTINGS`.
data class StartSettings(val jamie: String? = null, val record: Boolean = false) {
    fun toJson(): org.json.JSONObject = org.json.JSONObject().apply {
        jamie?.let { put("jamie", it) }
        put("record", record)
    }

    fun encode(): String = toJson().toString()

    companion object {
        private fun fromJson(json: org.json.JSONObject): StartSettings = StartSettings(
            jamie = if (json.has("jamie") && !json.isNull("jamie")) json.optString("jamie") else null,
            record = json.optBoolean("record"),
        )

        /// What [encode] wrote; none, or what can't be read, is the defaults.
        fun decode(text: String?): StartSettings {
            val json = text?.let { runCatching { org.json.JSONObject(it) }.getOrNull() } ?: return StartSettings()
            return fromJson(json)
        }

        fun encodeMap(byChat: Map<String, StartSettings>): String = org.json.JSONObject().apply {
            for ((chat, settings) in byChat.toSortedMap()) put(chat, settings.toJson())
        }.toString()

        /// What [encodeMap] wrote; none, a legacy flat object, or what can't be read is empty.
        fun decodeMap(text: String?): Map<String, StartSettings> {
            val json = text?.let { runCatching { org.json.JSONObject(it) }.getOrNull() } ?: return emptyMap()
            val out = LinkedHashMap<String, StartSettings>()
            val keys = json.keys()
            while (keys.hasNext()) {
                val chat = keys.next()
                val entry = json.optJSONObject(chat) ?: continue
                out[chat] = fromJson(entry)
            }
            return out
        }
    }
}
