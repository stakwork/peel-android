package com.sphinx.peel.engine

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import org.json.JSONObject

/// A Stadeum sign-in request as Peel takes it:
/// `peel://stadeum/signin?url=<stadeumOrigin>&challenge=<strut-visitor.…>`
/// (from Stadeum's QR code or "Open in Peel" button on `/signin`).
///
/// Unlike [BoxLinkOffer], approving this signs the user into Stadeum once
/// without saving the server as a linked box. One that names a person
/// ([person]) links Peel to them instead, and its answer may name a box to
/// link next ([StadeumSignInClient.verify]).
data class StadeumSignInOffer(
    /// The Stadeum server's base URL ([Seller.base]): where Peel posts `/api/signin/peel/verify`.
    val server: String,
    val challenge: VisitorChallenge,
) {
    val id: String get() = challenge.nonce

    /// The Stadeum server's lowercase host name, no port.
    val host: String get() = Seller.host(server) ?: ""

    /// Whether it links Peel to someone there, rather than signing in ([VisitorChallenge.links]).
    val links: Boolean get() = challenge.links

    /// Who it links Peel to; null when nothing of the name shows (such a link is refused, [problem]).
    val person: String? get() = challenge.person

    /// Why Peel will not sign this challenge at [nowMs], in words; null when it may ask the user.
    fun problem(nowMs: Long = System.currentTimeMillis(), allowsLoopback: Boolean): String? {
        val host = host
        if (challenge.visitorKey != SignInKey.root) {
            return "This sign-in link requests an unsupported key type for $host."
        }
        if (links && person == null) {
            return "This link doesn't show who it links Peel to, so Peel won't sign it."
        }
        if (challenge.host.lowercase() != host) {
            return "This sign-in link is for ${TextLine.clean(challenge.host, 80)}, not $host, so Peel won't sign it."
        }
        if (challenge.expiresAtMs <= nowMs) {
            return "This sign-in link has expired. Request a new one on $host."
        }
        if (!BoxLink.reachable(server, allowsLoopback)) {
            return "Peel only signs in to a Stadeum server at an https address, not $host."
        }
        return null
    }

    companion object {
        /// `peel://stadeum/signin?url=…&challenge=…` and nothing else.
        fun parse(link: String): StadeumSignInOffer? {
            val values = PeelLink.values(link, host = "stadeum", path = "/signin", names = setOf("url", "challenge")) ?: return null
            return of(values.getValue("url"), values.getValue("challenge"))
        }

        /// A Stadeum server address (https, or http on loopback) and its `strut-visitor.` challenge.
        fun of(server: String, challenge: String): StadeumSignInOffer? {
            val base = Seller.base(server) ?: return null
            return StadeumSignInOffer(base, VisitorChallenge.parse(challenge) ?: return null)
        }

        const val BROKEN = "That Stadeum sign-in link is invalid or incomplete. Request a new one from Stadeum."
    }
}

/// JSON body posted to `<server>/api/signin/peel/verify`.
object StadeumSignInPayload {
    fun toJson(challenge: VisitorChallenge, signed: VisitorSignature, name: String?): JSONObject {
        val body = JSONObject()
            .put("challenge", challenge.text)
            .put("key", signed.key)
            .put("sig", signed.sig)
        name?.let { TextLine.clean(it, 80).trim() }?.takeIf { it.isNotEmpty() }?.let { body.put("name", it) }
        signed.address?.takeIf { it.isNotEmpty() }?.let { body.put("address", it) }
        // This Peel does the link an answer names next.
        body.put("follows", true)
        return body
    }
}

/// Posts a signed Stadeum sign-in challenge to `<server>/api/signin/peel/verify`.
class StadeumSignInClient(val server: String, private val http: BoxHttp = OkHttpBox()) {
    val host: String get() = Seller.host(server) ?: "Stadeum"

    /// Verifies the signed challenge with Stadeum (`POST /api/signin/peel/verify`).
    /// Succeeds when Stadeum returns HTTP 200 with `{ "ok": true }`; otherwise throws
    /// a [BoxException] carrying Stadeum's returned `message` when present.
    /// The box to link next, when the answer names one: `next`, a box's
    /// `peel://strut/link?…` as its QR code holds it.
    suspend fun verify(challenge: VisitorChallenge, signed: VisitorSignature, name: String?): BoxLinkOffer? {
        val body = StadeumSignInPayload.toJson(challenge, signed, name).toString()
        val url = "${server.trimEnd('/')}/api/signin/peel/verify"
        val r = http.call("POST", url, body, bearer = null, limit = LIMIT, timeoutSeconds = 30)
        if (r.status == 200) {
            val parsed = parseJson(r.body)
            if (parsed?.opt("ok") == true) {
                if (parsed.isNull("next")) return null
                (parsed.opt("next") as? String)?.let { BoxLinkOffer.parse(it) }?.let { return it }
            }
            throw BoxException("$host returned an unexpected response.")
        }
        throw failure(r.status, r.body)
    }

    private fun failure(status: Int, body: String): BoxException {
        val message = serverMessage(body)
        return if (message != null) BoxException(message) else BoxException("Could not sign in to $host (HTTP $status).")
    }

    companion object {
        const val LIMIT = 64 * 1024

        internal fun serverMessage(body: String): String? {
            val parsed = parseJson(body) ?: return null
            val message = (parsed.opt("message") as? String)?.trim()?.takeIf { it.isNotEmpty() }
            if (message != null) return TextLine.clean(message, 240)
            val error = (parsed.opt("error") as? String)?.trim()?.takeIf { it.isNotEmpty() }
            if (error != null) return TextLine.clean(error, 200)
            return null
        }

        private fun parseJson(text: String): JSONObject? = try { JSONObject(text) } catch (_: Exception) { null }
    }
}

sealed class StadeumSignInResult {
    data class SignedIn(val host: String) : StadeumSignInResult()
    data class Linked(val host: String) : StadeumSignInResult()
    data class Failed(val host: String?, val message: String, val linking: Boolean = false) : StadeumSignInResult()
}

/// Coordinates `peel://stadeum/signin` on Android: validates the offer, asks the
/// person to confirm signing in to `<host>`, signs with the root Sphinx key, posts
/// to `/api/signin/peel/verify`, and surfaces success or Stadeum's error message.
///
/// A link that names a person asks to link Peel to them, and the server may name its box to link next
/// (docs/phases/45-box-link.md, "One yes for two servers"): that yes covers a box at the same host or under it ([link]); any other
/// is asked about on its own ([ask]).
class StadeumSignInModel(
    private val dispatcher: CoroutineDispatcher = Dispatchers.Main.immediate,
    private val allowsLoopback: Boolean = false,
    private val nowMs: () -> Long = { System.currentTimeMillis() },
    private val clientFor: (String) -> StadeumSignInClient = { StadeumSignInClient(it, sharedHttp) },
) {
    var asking: StadeumSignInOffer? by mutableStateOf(null); private set
    var signing: StadeumSignInOffer? by mutableStateOf(null); private set
    var result: StadeumSignInResult? by mutableStateOf(null); private set

    var sign: (suspend (VisitorChallenge) -> VisitorSignature)? = null
    var accountName: (() -> String?)? = null
    /// Links to a box this yes covers, and answers why it couldn't, in words ([BoxesModel.link]).
    var link: (suspend (BoxLinkOffer) -> String?)? = null
    /// Asks about a box this yes doesn't cover ([BoxesModel.take]).
    var ask: ((BoxLinkOffer) -> Unit)? = null

    /// The box to ask about once the outcome is dismissed.
    private var next: BoxLinkOffer? = null
    private var generation = 0
    private val scope = CoroutineScope(SupervisorJob() + dispatcher)

    val isPresented: Boolean get() = asking != null || signing != null || result != null

    fun take(offer: StadeumSignInOffer) {
        result = null
        next = null
        val refusal = offer.problem(nowMs = nowMs(), allowsLoopback = allowsLoopback)
        if (refusal != null) {
            asking = null
            result = StadeumSignInResult.Failed(offer.host, refusal, linking = offer.links)
            return
        }
        asking = offer
    }

    fun takeBroken() {
        asking = null
        result = StadeumSignInResult.Failed(null, StadeumSignInOffer.BROKEN)
    }

    fun decline() {
        asking = null
    }

    fun dismissResult() {
        result = null
        val offer = next ?: return
        next = null
        ask?.invoke(offer)
    }

    fun dismiss() {
        if (signing != null) return
        asking = null
        result = null
    }

    fun close() {
        generation += 1
        signing = null
        result = null
        next = null
    }

    fun accept(): Job? {
        val offer = asking ?: return null
        asking = null
        val linking = offer.links
        val busy = signing
        if (busy != null) {
            result = StadeumSignInResult.Failed(offer.host, "Peel is still signing in to ${busy.host}. Try again once it finishes.", linking)
            return null
        }
        val signer = sign
        if (signer == null) {
            result = StadeumSignInResult.Failed(offer.host, "Unlock Peel to ${if (linking) "link it" else "sign in"} to ${offer.host}.", linking)
            return null
        }
        val refusal = offer.problem(nowMs = nowMs(), allowsLoopback = allowsLoopback)
        if (refusal != null) {
            result = StadeumSignInResult.Failed(offer.host, refusal, linking)
            return null
        }
        val gen = generation
        signing = offer
        result = null
        val name = accountName?.invoke()
        return scope.launch {
            try {
                val signed = signer(offer.challenge)
                val box = clientFor(offer.server).verify(offer.challenge, signed, name)
                if (gen != generation) return@launch
                if (box != null) {
                    val covered = linking && box.isCoveredBy(offer.host)
                    // One Peel won't sign is said here: asked about later, it would only be dropped.
                    val problem = if (covered) link?.invoke(box) else box.problem(nowMs = nowMs(), allowsLoopback = allowsLoopback)
                    if (gen != generation) return@launch
                    if (problem != null) {
                        result = StadeumSignInResult.Failed(box.host, problem, linking = true)
                        return@launch
                    }
                    if (!covered) next = box
                }
                result = if (linking) StadeumSignInResult.Linked(offer.host) else StadeumSignInResult.SignedIn(offer.host)
            } catch (e: BoxException) {
                if (gen != generation) return@launch
                result = StadeumSignInResult.Failed(offer.host, e.message ?: "Sign-in failed.", linking)
            } catch (e: Exception) {
                if (gen != generation) return@launch
                result = StadeumSignInResult.Failed(offer.host, BoxesModel.noted(e, "${if (linking) "link Peel" else "sign in"} to ${offer.host}"), linking)
            } finally {
                if (gen == generation) signing = null
            }
        }
    }

    companion object {
        private val sharedHttp: BoxHttp by lazy { OkHttpBox() }
    }
}

/// What the dialogs say of the link, which signs in or, naming a person, links Peel to them (iOS `StadeumSignInOffer`'s words).
object StadeumSignInWords {
    fun question(offer: StadeumSignInOffer): String =
        if (offer.links) "Link Peel to ${offer.host} as ${offer.person}?" else "Sign in to ${offer.host}?"

    fun detail(offer: StadeumSignInOffer): String =
        if (offer.links) "Link only if you just asked for this there."
        else "The browser that asked will be signed in as you. Sign in only if you just asked for this."

    fun yes(offer: StadeumSignInOffer): String = if (offer.links) "Link" else "Sign in"

    fun progress(offer: StadeumSignInOffer): String =
        if (offer.links) "Linking to ${offer.host}…" else "Signing in to ${offer.host}…"

    fun title(result: StadeumSignInResult): String = when (result) {
        is StadeumSignInResult.SignedIn -> "Signed in to ${result.host}"
        is StadeumSignInResult.Linked -> "Linked to ${result.host}"
        is StadeumSignInResult.Failed -> if (result.linking) "Couldn't link Peel" else "Sign-in failed"
    }

    fun detail(result: StadeumSignInResult): String =
        if (result is StadeumSignInResult.Failed) result.message else "You can return to your browser."
}

object StadeumSignIn {
    val model: StadeumSignInModel by lazy {
        StadeumSignInModel(
            dispatcher = Dispatchers.Main.immediate,
            allowsLoopback = NetworkPolicy.plainLoopbackAllowed(com.sphinx.peel.BuildConfig.DEBUG),
        )
    }
}
