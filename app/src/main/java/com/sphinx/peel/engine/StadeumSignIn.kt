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
/// without saving the server as a linked box.
data class StadeumSignInOffer(
    /// The Stadeum server's base URL ([Seller.base]): where Peel posts `/api/signin/peel/verify`.
    val server: String,
    val challenge: VisitorChallenge,
) {
    val id: String get() = challenge.nonce

    /// The Stadeum server's lowercase host name, no port.
    val host: String get() = Seller.host(server) ?: ""

    /// Why Peel will not sign this challenge at [nowMs], in words; null when it may ask the user.
    fun problem(nowMs: Long = System.currentTimeMillis(), allowsLoopback: Boolean): String? {
        val host = host
        if (challenge.visitorKey != SignInKey.root) {
            return "This sign-in link requests an unsupported key type for $host."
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
        return body
    }
}

/// Posts a signed Stadeum sign-in challenge to `<server>/api/signin/peel/verify`.
class StadeumSignInClient(val server: String, private val http: BoxHttp = OkHttpBox()) {
    val host: String get() = Seller.host(server) ?: "Stadeum"

    /// Verifies the signed challenge with Stadeum (`POST /api/signin/peel/verify`).
    /// Succeeds when Stadeum returns HTTP 200 with `{ "ok": true }`; otherwise throws
    /// a [BoxException] carrying Stadeum's returned `message` when present.
    suspend fun verify(challenge: VisitorChallenge, signed: VisitorSignature, name: String?) {
        val body = StadeumSignInPayload.toJson(challenge, signed, name).toString()
        val url = "${server.trimEnd('/')}/api/signin/peel/verify"
        val r = http.call("POST", url, body, bearer = null, limit = LIMIT, timeoutSeconds = 30)
        if (r.status == 200) {
            val parsed = parseJson(r.body)
            if (parsed?.opt("ok") == true) return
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
    data class Failed(val host: String?, val message: String) : StadeumSignInResult()
}

/// Coordinates `peel://stadeum/signin` on Android: validates the offer, asks the
/// person to confirm signing in to `<host>`, signs with the root Sphinx key, posts
/// to `/api/signin/peel/verify`, and surfaces success or Stadeum's error message.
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

    private var generation = 0
    private val scope = CoroutineScope(SupervisorJob() + dispatcher)

    val isPresented: Boolean get() = asking != null || signing != null || result != null

    fun take(offer: StadeumSignInOffer) {
        result = null
        val refusal = offer.problem(nowMs = nowMs(), allowsLoopback = allowsLoopback)
        if (refusal != null) {
            asking = null
            result = StadeumSignInResult.Failed(offer.host, refusal)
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
    }

    fun accept(): Job? {
        val offer = asking ?: return null
        asking = null
        val busy = signing
        if (busy != null) {
            result = StadeumSignInResult.Failed(offer.host, "Peel is still signing in to ${busy.host}. Try again once it finishes.")
            return null
        }
        val signer = sign
        if (signer == null) {
            result = StadeumSignInResult.Failed(offer.host, "Unlock Peel to sign in to ${offer.host}.")
            return null
        }
        val refusal = offer.problem(nowMs = nowMs(), allowsLoopback = allowsLoopback)
        if (refusal != null) {
            result = StadeumSignInResult.Failed(offer.host, refusal)
            return null
        }
        val gen = generation
        signing = offer
        result = null
        val name = accountName?.invoke()
        return scope.launch {
            try {
                val signed = signer(offer.challenge)
                clientFor(offer.server).verify(offer.challenge, signed, name)
                if (gen != generation) return@launch
                result = StadeumSignInResult.SignedIn(offer.host)
            } catch (e: BoxException) {
                if (gen != generation) return@launch
                result = StadeumSignInResult.Failed(offer.host, e.message ?: "Sign-in failed.")
            } catch (e: Exception) {
                if (gen != generation) return@launch
                result = StadeumSignInResult.Failed(offer.host, BoxesModel.noted(e, "sign in to ${offer.host}"))
            } finally {
                if (gen == generation) signing = null
            }
        }
    }

    companion object {
        private val sharedHttp: BoxHttp by lazy { OkHttpBox() }
    }
}

object StadeumSignIn {
    val model: StadeumSignInModel by lazy {
        StadeumSignInModel(
            dispatcher = Dispatchers.Main.immediate,
            allowsLoopback = NetworkPolicy.plainLoopbackAllowed(com.sphinx.peel.BuildConfig.DEBUG),
        )
    }
}
