package com.sphinx.peel.engine

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.launch
import kotlinx.coroutines.awaitCancellation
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

private class FakeConnections : WalletConnections {
    val rows = mutableMapOf<String, WalletConnection>()
    override fun connection(key: String) = rows[key]
    override fun save(connection: WalletConnection) { rows[connection.key] = connection }
}

private class FakeSigner : VisitorSigner {
    val signed = mutableListOf<Pair<VisitorChallenge, SignInKey>>()
    override suspend fun sign(challenge: VisitorChallenge, key: SignInKey): VisitorSignature {
        signed += challenge to key
        // The account's key with its address, as the engine's (iOS PR #557).
        return VisitorSignature("pub-${key.wire}", "sig-${key.wire}", if (key == SignInKey.root) ADDRESS else null)
    }

    companion object {
        const val ADDRESS = "address-of-pub-root"
    }
}

private class FakePerson : WalletPerson {
    val asks = mutableListOf<SignInAsk>()
    val notices = mutableListOf<Pair<String, SignInKey>>()
    val asked = CompletableDeferred<Unit>()
    var cancelled = false
    /// What a sheet does: answers at once with this by default.
    var answer: suspend (SignInAsk) -> SignInKey? = { it.keys.first() }
    override suspend fun connect(sheet: WalletConnectSheet): WalletConnectAnswer? {
        val offer = sheet.signIn!!
        val ask = SignInAsk(offer.host, SignInApp(sheet.app, sheet.version, sheet.title), offer.keys)
        asks += ask
        asked.complete(Unit)
        try {
            val key = answer(ask) ?: return null
            return WalletConnectAnswer.asAsked(sheet).copy(signIn = key)
        } catch (e: kotlinx.coroutines.CancellationException) {
            cancelled = true
            throw e
        }
    }
    override suspend fun pay(sheet: WalletPaymentSheet) = false
    override suspend fun buyCredit(sheet: WalletCreditSheet) = false
    override fun signedIn(host: String, key: SignInKey) { notices += host to key }
}

@RunWith(RobolectricTestRunner::class)
class WalletHostTest {
    private var now = NOW
    private val connections = FakeConnections()
    private val signer = FakeSigner()
    private val person = FakePerson()
    private fun host(sheetTimeoutMs: Long = 5000) = WalletHost(connections, ScriptedWallet(signer), { now }, sheetTimeoutMs)
    private val origin = "https://shop.example.com"
    private fun caller(acted: Boolean = true) = WalletCaller(WalletScope.Origin(origin), "shop.example.com", acted, person)
    private fun orgCaller(acted: Boolean = true) = WalletCaller(WalletScope.Org("acme"), "Acme", acted, person)
    private val scope = "origin:$origin"

    private fun signIn(challenge: String = ROOT_CHALLENGE, seller: String = origin) = JSONObject().put("v", 1).put("op", "sign_in")
        .put("seller", seller).put("challenge", challenge)
        .put("app", JSONObject().put("name", "moon-game").put("version", "v3").put("title", "Moon Game"))

    private fun JSONObject.code() = getJSONObject("error").getJSONObject("data").getString("code")
    private fun JSONObject.numeric() = getJSONObject("error").getInt("code")
    private fun message(op: String, app: JSONObject? = JSONObject().put("name", "n").put("version", "1")) =
        JSONObject().put("v", 1).put("op", op).apply { if (app != null) put("app", app) }
    private fun app(request: Boolean = true) = JSONObject().put("name", "n").put("version", "1").apply {
        if (request) put("request", JSONObject().put("request_methods", org.json.JSONArray().put("pay_keysend")))
    }
    private fun JSONObject.text() = getJSONObject("error").getString("message")

    @Test fun hostCapability() = runBlocking {
        val r = host().handle(JSONObject().put("v", 1).put("op", "host_capability"), caller())
        val result = r.getJSONObject("result")
        assertEquals(1, result.getInt("version"))
        assertEquals(JSONArray(WalletHost.VISITOR_OPS).toString(), result.getJSONArray("ops").toString())
        assertEquals("Peel", result.getString("wallet"))
        assertEquals(false, result.getBoolean("account"))
    }

    @Test fun otherOps() = runBlocking {
        val h = host()
        assertEquals("BAD_REQUEST", h.handle("x", caller()).code())
        assertEquals("BAD_REQUEST", h.handle(JSONObject().put("v", 2).put("op", "sign_in"), caller()).code())
        assertEquals("BAD_REQUEST", h.handle(message("nope"), caller()).code())
        assertEquals("That is not a wallet message Peel reads.", h.handle(JSONObject().put("v", 1), caller()).text())
    }

    @Test fun versionIsReadAsAnInteger() = runBlocking {
        val h = host()
        fun op(v: Any) = JSONObject().put("v", v).put("op", "host_capability")
        assertNotNull(h.handle(JSONObject("""{"v":1.0,"op":"host_capability"}"""), caller()).optJSONObject("result"))
        assertEquals("BAD_REQUEST", h.handle(JSONObject("""{"v":1.5,"op":"host_capability"}"""), caller()).code())
        assertEquals("BAD_REQUEST", h.handle(op("1"), caller()).code())
        assertEquals("BAD_REQUEST", h.handle(op(true), caller()).code())
    }

    @Test fun errorBodyIsStrutsShape() = runBlocking {
        val bad = host().handle("x", caller())
        assertEquals(-32602, bad.numeric())
        assertEquals("BAD_REQUEST", bad.code())
        val other = host().handle(signIn(), caller(acted = false))
        assertEquals(-32000, other.numeric())
        assertEquals("RESTRICTED", other.code())
        assertEquals(-32000, WalletErrors.body(WalletError.INTERNAL, "m").numeric())
        assertEquals("INTERNAL", WalletErrors.body(WalletError.INTERNAL, "m").code())
        assertEquals(12, WalletError.entries.size)
    }

    @Test fun capability() = runBlocking {
        val h = host()
        val cap = h.handle(message("capability", app()), caller()).getJSONObject("result")
        assertEquals(1, cap.getInt("version"))
        // The methods Peel's wallet does (not pay_lightning_address), and every notification type.
        assertEquals(WalletHost.OFFERED.map { it.wire }, List(cap.getJSONArray("methods").length()) { cap.getJSONArray("methods").getString(it) })
        assertEquals(3, cap.getJSONArray("notifications").length())
        assertEquals("sphinx", cap.getString("wallet"))
        assertFalse(cap.getBoolean("connected"))
        val none = h.handle(message("capability", app(request = false)), caller())
        assertEquals("RESTRICTED", none.code())
        assertEquals("This app asks for no wallet.", none.text())
        assertEquals("BAD_REQUEST", h.handle(message("capability", null), caller()).code())
        assertEquals("BAD_REQUEST", h.handle(message("capability", JSONObject().put("name", "").put("version", "1")), caller()).code())
        assertEquals("BAD_REQUEST", h.handle(message("capability", JSONObject().put("name", "n")), caller()).code())
        assertEquals("BAD_REQUEST", h.handle(message("capability", app().put("peer", "a/b")), caller()).code())
        assertEquals("BAD_REQUEST", h.handle(message("capability", app().put("peer", "")), caller()).code())
        assertNotNull(h.handle(message("capability", app().put("peer", JSONObject.NULL)), caller()).optJSONObject("result"))
        assertNotNull(h.handle(message("capability", app().put("peer", "alice")), caller()).optJSONObject("result"))
    }

    @Test fun calls() = runBlocking {
        val h = host()
        fun call(method: Any?) = message("call", app()).apply { if (method != null) put("method", method) }
        assertEquals("The call names no method.", h.handle(call(null), caller()).text())
        assertEquals("BAD_REQUEST", h.handle(call(5), caller()).code())
        val unknown = h.handle(call("pay\nnow"), caller())
        assertEquals("NOT_IMPLEMENTED", unknown.code())
        assertEquals("Peel's wallet has no method pay now.", unknown.text())
        assertEquals("Peel's wallet has no method ${"x".repeat(39)}….", h.handle(call("x".repeat(60)), caller()).text())
        // Params are checked first, then the methods offered: one Peel does not do (a Lightning address) is refused before any connection is looked at.
        val lightning = h.handle(call("pay_lightning_address").put("params", JSONObject().put("address", "a@b.co").put("amount", 1000)), caller())
        assertEquals("NOT_IMPLEMENTED", lightning.code())
        assertEquals("Peel's wallet cannot do pay_lightning_address yet.", lightning.text())
        assertEquals("BAD_REQUEST", h.handle(call("pay_invoice"), caller()).code())
        assertEquals("BAD_REQUEST", h.handle(message("call", null), caller()).code())
    }

    @Test fun theSheetSeesTheCleanedClaims() = runBlocking {
        val m = signIn().put("app", JSONObject().put("name", "moon\u202Egame").put("version", "v".repeat(30)).put("title", "Moon\nGame <<<"))
        host().handle(m, caller())
        val shown = person.asks.single().app
        assertEquals("moongame", shown.name)
        assertEquals("v".repeat(19) + "…", shown.version)
        assertEquals("Moon Game << <", shown.title)
        assertEquals("/moongame", connections.rows.getValue(scope).app)
    }

    @Test fun judgedAgainstTheLoadedOriginNotTheClaimedSeller() = runBlocking {
        // The page claims evil.example.net as seller with evil's challenge, but Peel loaded shop.example.com.
        val r = host().handle(signIn(EVIL_CHALLENGE, "https://evil.example.net"), caller())
        assertEquals("BAD_REQUEST", r.code())
        assertTrue(r.text().startsWith("Peel does not sign that: the challenge is for evil.example.net, not shop.example.com"))
        assertTrue(person.asks.isEmpty() && signer.signed.isEmpty())
    }

    /// A challenge that links Peel to someone, not one that signs in: a page never gets it signed. Whether it links goes by
    /// what it holds (a `name`, a `keepFor`), not by whether the name shows: one that shows nothing was signed as a sign-in.
    @Test fun aChallengeThatNamesAPersonIsNeverAPages() = runBlocking {
        val names = listOf("Ada", "", " ", "\u2800", "\u3164", "\u200B", "\uFE0F")
        val cases = names.map { name -> JSONObject().put("name", name) } + JSONObject().put("keepFor", "ada-3f9a")
        for (extra in cases) {
            val claims = JSONObject().put("host", "shop.example.com").put("visitorKey", "root").put("nonce", "n").put("exp", NOW + 600_000)
            for (key in extra.keys()) claims.put(key, extra.get(key))
            val part = java.util.Base64.getUrlEncoder().withoutPadding().encodeToString(claims.toString().toByteArray())
            val r = host().handle(signIn("strut-visitor.$part.c2ln"), caller())
            assertEquals(extra.toString(), "BAD_REQUEST", r.code())
            assertTrue(extra.toString(), r.text().contains("links Peel to someone"))
            assertTrue(extra.toString(), person.asks.isEmpty() && signer.signed.isEmpty())
        }
    }

    @Test fun noSheetWithoutAGesture() = runBlocking {
        val r = host().handle(signIn(), caller(acted = false))
        assertEquals("RESTRICTED", r.code())
        assertEquals("Peel asks you to sign in only right after you click or tap in the app.", r.text())
        assertTrue(person.asks.isEmpty())
    }

    /// iOS PR #557: as you, the account's address goes with its key, from the sheet and from the connection that holds the grant;
    /// a new identity carries none, so it stays unlinkable.
    @Test fun theAddressGoesWithTheAccountKeyAlone() = runBlocking {
        val first = host().handle(signIn(), caller()).getJSONObject("result")
        assertEquals("pub-root", first.getString("key"))
        assertEquals(FakeSigner.ADDRESS, first.getString("address"))
        val again = host().handle(signIn(), caller(acted = false)).getJSONObject("result")
        assertEquals(FakeSigner.ADDRESS, again.getString("address"))
        assertEquals(1, person.asks.size)

        connections.rows.remove(scope)
        val picked = host().handle(signIn(challengeOf(claims(key = "domain"))), caller()).getJSONObject("result")
        assertEquals("pub-domain", picked.getString("key"))
        assertFalse(picked.has("address"))
    }

    @Test fun firstSignInSavesThenLaterOnesAreSilent() = runBlocking {
        val domain = challengeOf(claims(key = "domain"))
        val first = host().handle(signIn(domain), caller()).getJSONObject("result")
        assertEquals("sig-domain", first.getString("sig"))
        val saved = connections.rows.getValue(scope)
        assertEquals(SignInKey.domain, saved.signIn)
        assertTrue(saved.methods.isEmpty())
        assertEquals("shop.example.com", saved.place)
        assertEquals("Moon Game", saved.title)
        // Later, with no tap and no sheet.
        val later = host().handle(signIn(domain), caller(acted = false)).getJSONObject("result")
        assertEquals("pub-domain", later.getString("key"))
        assertEquals(1, person.asks.size)
        assertEquals(listOf("shop.example.com" to SignInKey.domain), person.notices)
    }

    /// The server asks for the account's key (strut's default): that alone is offered, even where Peel can sign per domain, so nobody new
    /// to Peel has to choose, and the account's address goes with it (a new identity is never paid).
    @Test fun aRootChallengeOffersTheAccountKeyAlone() = runBlocking {
        val r = host().handle(signIn(), caller()).getJSONObject("result")
        assertEquals(listOf(SignInKey.root), person.asks.single().keys)
        assertEquals(SignInKey.root, signer.signed.single().second)
        assertEquals("pub-root", r.getString("key"))
        assertEquals(FakeSigner.ADDRESS, r.getString("address"))
        // A domain key the sheet never offered is no answer.
        connections.rows.remove(scope)
        person.answer = { SignInKey.domain }
        assertEquals("USER_REJECTED", host().handle(signIn(), caller()).code())
        assertEquals(1, signer.signed.size)
    }

    // A worker's invite link's `a=`: the employer's Tasks page (docs/phases/49-invite-signs-in.md).
    private val tasks = InviteLink.appOf("sphinx.chat://?action=i&d=abc&c=def&a=https%3A%2F%2Fshop.example.com%2F%3Fapp%3Dstrut%252Fworker%26solo%3D1%26public%3D1")!!

    @Test fun theInviteGrantIsTheSheetsKeyAndPlace() {
        assertTrue(WalletHost.grantInvitePage(tasks, connections, 7))
        val grant = connections.rows.getValue(caller().scope.key)
        assertEquals(scope, grant.key)
        assertEquals(caller().place, grant.place)
        assertEquals("/strut/worker", grant.app)
        assertEquals(SignInKey.root, grant.signIn)
        assertTrue(grant.methods.isEmpty())
        assertEquals(7, grant.createdAt)
    }

    /// The invite's page signs in at once: no sheet, no tap, only the toast; the first sign-in names the connection as the sheet would have.
    @Test fun theInvitesPageSignsInWithNoSheetAndNoTap() = runBlocking {
        WalletHost.grantInvitePage(tasks, connections, 7)
        assertEquals("shop.example.com", connections.rows.getValue(scope).title)
        val r = host().handle(signIn(), caller(acted = false)).getJSONObject("result")
        assertEquals("pub-root", r.getString("key"))
        assertEquals(FakeSigner.ADDRESS, r.getString("address"))
        assertTrue(person.asks.isEmpty())
        assertEquals(listOf("shop.example.com" to SignInKey.root), person.notices)
        val named = connections.rows.getValue(scope)
        assertEquals("Moon Game", named.title)
        assertEquals("/moon-game", named.app)
        assertEquals(SignInKey.root, named.signIn)
        assertEquals(7, named.createdAt)
        // Named once: another app of the origin signing in later leaves it be.
        host().handle(signIn().put("app", JSONObject().put("name", "sun-game").put("version", "v1").put("title", "Sun Game")), caller(acted = false))
        assertEquals("Moon Game", connections.rows.getValue(scope).title)
    }

    /// A connection already at the origin keeps what it holds: its wallet grant gains the sign-in, and a sign-in the person chose stays theirs.
    @Test fun theInviteGrantKeepsWhatIsHeld() {
        val wallet = WalletConnection(scope, "/strut/worker", "Tasks", "shop.example.com", methods = listOf(WalletMethod.PAY_INVOICE), maxAmountMsat = 5000, createdAt = 3)
        connections.save(wallet)
        assertTrue(WalletHost.grantInvitePage(tasks, connections, 7))
        assertEquals(wallet.copy(signIn = SignInKey.root), connections.rows.getValue(scope))

        val chosen = WalletConnection(scope, "/moon-game", "Moon Game", "shop.example.com", signIn = SignInKey.domain, createdAt = 3)
        connections.save(chosen)
        assertFalse(WalletHost.grantInvitePage(tasks, connections, 7))
        assertEquals(chosen, connections.rows.getValue(scope))

        // An expired one is none: the grant replaces it.
        connections.save(wallet.copy(expiresAt = 5))
        assertTrue(WalletHost.grantInvitePage(tasks, connections, 7))
        assertEquals(listOf<WalletMethod>(), connections.rows.getValue(scope).methods)
        assertEquals(SignInKey.root, connections.rows.getValue(scope).signIn)
    }

    /// A page no invite named (a `peel://open` link to the same address, the Apps list) is granted nothing: its page asks after a tap.
    @Test fun aPeelOpenLinkGetsNoGrant() = runBlocking {
        val router = com.sphinx.peel.ui.page.PublicPageRouter(opened = { link, invited ->
            if (invited) WalletHost.grantInvitePage(link, connections, 7)
        })
        router.open(PublicAppLink.parse("peel://open?url=https%3A%2F%2Fshop.example.com%2F%3Fapp%3Dstrut%252Fworker")!!, ready = true)
        assertTrue(connections.rows.isEmpty())
        assertEquals("RESTRICTED", host().handle(signIn(), caller(acted = false)).code())
        assertTrue(signer.signed.isEmpty())
        // An invite link with no signup behind it (an account already on the phone) is granted nothing either.
        router.open(tasks, ready = true, invited = true)
        assertTrue(connections.rows.isEmpty())
        // After the signup that invite made, its page is.
        router.signedUp(tasks)
        router.open(tasks, ready = true, invited = true)
        assertEquals(SignInKey.root, connections.rows.getValue(scope).signIn)
    }

    /// The grant is for its origin alone: a challenge for another host is still refused, and a page on another origin still asks.
    @Test fun theInviteGrantSignsNothingElse() = runBlocking {
        WalletHost.grantInvitePage(tasks, connections, 7)
        val evil = host().handle(signIn(EVIL_CHALLENGE, "https://evil.example.net"), caller(acted = false))
        assertEquals("BAD_REQUEST", evil.code())
        val elsewhere = WalletCaller(WalletScope.Origin("https://evil.example.net"), "evil.example.net", false, person)
        assertEquals("RESTRICTED", host().handle(signIn(EVIL_CHALLENGE, "https://evil.example.net"), elsewhere).code())
        assertTrue(signer.signed.isEmpty() && person.notices.isEmpty())
    }

    @Test fun aHeldRootKeyDoesNotSignADomainChallenge() = runBlocking {
        connections.save(WalletConnection(scope, "a", "A", "shop.example.com", signIn = SignInKey.root, createdAt = 1))
        val domain = challengeOf(claims(key = "domain"))
        val r = host().handle(signIn(domain), caller(acted = false))
        assertEquals("RESTRICTED", r.code())
        assertTrue(signer.signed.isEmpty())
    }

    @Test fun domainChallengeOffersOnlyDomain() = runBlocking {
        host().handle(signIn(challengeOf(claims(key = "domain"))), caller())
        assertEquals(listOf(SignInKey.domain), person.asks.single().keys)
        assertEquals(SignInKey.domain, signer.signed.single().second)
    }

    @Test fun revokingBringsTheSheetBack() = runBlocking {
        val h = host()
        h.handle(signIn(), caller())
        connections.rows.remove(scope)
        assertEquals("RESTRICTED", h.handle(signIn(), caller(acted = false)).code())
        h.handle(signIn(), caller())
        assertEquals(2, person.asks.size)
    }

    @Test fun declining() = runBlocking {
        person.answer = { null }
        val r = host().handle(signIn(), caller())
        assertEquals("USER_REJECTED", r.code())
        assertEquals("You declined to sign in.", r.text())
        assertTrue(connections.rows.isEmpty() && signer.signed.isEmpty())
    }

    @Test fun onlyOneSheetAtATime() = runBlocking {
        val gate = CompletableDeferred<SignInKey?>()
        person.answer = { gate.await() }
        val h = host()
        val first = async(Dispatchers.Default) { h.handle(signIn(), caller()) }
        person.asked.await()
        val second = h.handle(signIn(), caller())
        assertEquals("RATE_LIMITED", second.code())
        assertEquals("Peel is already asking you something; answer that first.", second.text())
        gate.complete(SignInKey.root)
        assertNotNull(first.await().optJSONObject("result"))
    }

    @Test fun theSheetTimesOutWhenTheChallengeEnds() = runBlocking {
        person.answer = { awaitCancellation() }
        // The challenge ends 40 ms from now; the sheet's own limit is far longer.
        now = 1793800060000L - 40
        val r = host(sheetTimeoutMs = 60_000).handle(signIn(), caller())
        assertEquals("RESTRICTED", r.code())
        assertEquals("You did not answer in time.", r.text())
        assertTrue(person.cancelled)
        assertTrue(connections.rows.isEmpty())
        // The slot is free again.
        person.answer = { null }
        now = NOW
        assertEquals("USER_REJECTED", host().handle(signIn(), caller()).code())
    }

    @Test fun theSheetTimesOutAtItsOwnLimit() = runBlocking {
        person.answer = { awaitCancellation() }
        val r = host(sheetTimeoutMs = 40).handle(signIn(), caller())
        assertEquals("You did not answer in time.", r.text())
    }

    @Test fun aConnectionRevokedWhileTheSheetIsUpStaysRevoked() = runBlocking {
        connections.save(WalletConnection(scope, "old", "Old", "shop.example.com", methods = listOf(WalletMethod.PAY_KEYSEND), createdAt = 1))
        person.answer = { connections.rows.remove(scope); SignInKey.root }
        val r = host().handle(signIn(), caller())
        assertNotNull(r.optJSONObject("result"))
        val saved = connections.rows.getValue(scope)
        assertTrue(saved.methods.isEmpty())
        assertEquals("/moon-game", saved.app)
        assertEquals(SignInKey.root, saved.signIn)
    }

    @Test fun aHeldConnectionKeepsItsMethods() = runBlocking {
        connections.save(WalletConnection(scope, "old", "Old", "shop.example.com", methods = listOf(WalletMethod.PAY_KEYSEND), createdAt = 1))
        host().handle(signIn(), caller())
        assertEquals(listOf(WalletMethod.PAY_KEYSEND), connections.rows.getValue(scope).methods)
        assertEquals(SignInKey.root, connections.rows.getValue(scope).signIn)
    }

    @Test fun expiredWhileAskedKeepsTheConnectionButDoesNotSign() = runBlocking {
        person.answer = { now = 1793800060001L; SignInKey.root }
        val r = host().handle(signIn(), caller())
        assertEquals("RESTRICTED", r.code())
        assertEquals("The sign-in ran out of time while you were asked. Sign in again.", r.text())
        assertEquals(SignInKey.root, connections.rows.getValue(scope).signIn)
        assertTrue(signer.signed.isEmpty())
    }

    @Test fun anUnexpectedFailureIsInternal() = runBlocking {
        val failing = WalletHost(connections, ScriptedWallet(VisitorSigner { _, _ -> throw IllegalStateException("no key") }), { now })
        val r = failing.handle(signIn(), caller())
        assertEquals("INTERNAL", r.code())
        assertEquals("no key", r.text())
        assertNull(r.optJSONObject("result"))
    }

    // MARK: Scopes (iOS `WalletScope`, `WalletCaller`; an org's page)

    @Test fun scopeKeysAndVisitorHosts() {
        assertEquals("org:acme", WalletScope.Org("acme").key)
        assertEquals("origin:https://shop.example.com", WalletScope.Origin("https://shop.example.com").key)
        assertNull(WalletScope.Org("acme").visitorHost)
        assertEquals("shop.example.com", WalletScope.Origin("https://shop.example.com:8443").visitorHost)
        assertEquals("127.0.0.1", WalletScope.Origin("http://127.0.0.1:3000").visitorHost)
        // The page's address, not what it says: an origin that is no address has no host.
        assertNull(WalletScope.Origin("not an origin").visitorHost)
        // An org's page and a box Peel loaded are both named by the page rather than known to Peel.
        assertTrue(WalletScope.Org("acme").byOrg)
        assertTrue(WalletScope.Origin("https://x.example").byOrg)
        assertEquals(WalletScope.Org("acme"), WalletScope.Org("acme"))
        assertFalse(WalletScope.Org("acme") == WalletScope.Org("globex"))
    }

    @Test fun hostCapabilityIsPerScope() = runBlocking {
        val ask = JSONObject().put("v", 1).put("op", "host_capability")
        val org = host().handle(ask, orgCaller()).getJSONObject("result")
        assertEquals(1, org.getInt("version"))
        assertEquals(0, org.getJSONArray("ops").length())
        assertEquals("Peel", org.getString("wallet"))
        val origin = host().handle(ask, caller()).getJSONObject("result")
        assertEquals(JSONArray(listOf("buy_credit", "buy_credit_status", "buy_credit_cancel", "sign_in")).toString(), origin.getJSONArray("ops").toString())
        assertEquals("Peel", origin.getString("wallet"))
    }

    @Test fun anOrgPageIsNeverSignedIn() = runBlocking {
        val r = host().handle(signIn(seller = "https://acme.example.com"), orgCaller())
        assertEquals("RESTRICTED", r.code())
        assertEquals(-32000, r.numeric())
        assertEquals("Peel signs you in only to a public app it opened itself.", r.text())
        // Not even for a held connection, a tap, or a challenge that names the org's own host; no sheet, no signature, nothing kept.
        connections.save(WalletConnection("org:acme", "x", "X", "Acme", signIn = SignInKey.root, createdAt = 1))
        assertEquals("RESTRICTED", host().handle(signIn(), orgCaller(acted = true)).code())
        assertTrue(person.asks.isEmpty())
        assertTrue(signer.signed.isEmpty())
        assertTrue(person.notices.isEmpty())
    }

    @Test fun creditIsNotBoughtForAnOrg() = runBlocking {
        for (op in listOf("buy_credit", "buy_credit_status")) {
            val r = host().handle(message(op), orgCaller())
            assertEquals(op, "RESTRICTED", r.code())
            assertEquals("Peel buys credit only for a public app it opened itself.", r.text())
        }
    }

    @Test fun anOrgPageCancelsNothing() = runBlocking {
        // `buy_credit_cancel` can only take down the asking page's own sheet: for an org it is `{}`, as iOS answers.
        assertEquals("{\"result\":{}}", host().handle(message("buy_credit_cancel").put("payment_hash", "a".repeat(64)), orgCaller()).toString())
    }

    @Test fun anOrgPageAsksTheSameWalletQuestions() = runBlocking {
        val cap = host().handle(message("capability", app()), orgCaller()).getJSONObject("result")
        assertEquals(WalletHost.OFFERED.size, cap.getJSONArray("methods").length())
        assertEquals("RESTRICTED", host().handle(message("capability", app(request = false)), orgCaller()).code())
        // get_info needs no connection: connect and itself, nothing else, and the network.
        val info = host().handle(message("call", app()).put("method", "get_info"), orgCaller()).getJSONObject("result")
        assertEquals("bitcoin", info.getString("network"))
        assertEquals(listOf("connect", "get_info"), List(info.getJSONArray("methods").length()) { info.getJSONArray("methods").getString(it) })
        // Not connected: a payment is UNAUTHORIZED.
        val call = host().handle(message("call", app()).put("method", "get_balance"), orgCaller())
        assertEquals("UNAUTHORIZED", call.code())
        assertEquals("BAD_REQUEST", host().handle("x", orgCaller()).code())
    }

    @Test fun theCallersPersonIsTheOneAsked() = runBlocking {
        val other = FakePerson()
        val r = host().handle(signIn(), WalletCaller(WalletScope.Origin(origin), "shop.example.com", true, other))
        assertNotNull(r.optJSONObject("result"))
        assertEquals(1, other.asks.size)
        assertTrue(person.asks.isEmpty())
        // The sheet names the host from the scope, the connection the place from the caller's own record.
        assertEquals("shop.example.com", other.asks.single().host)
        assertEquals("shop.example.com", connections.rows.getValue(scope).place)
    }

    @Test fun aConnectionIsKeptUnderItsScopesKey() = runBlocking {
        host().handle(signIn(), caller())
        assertEquals(setOf(scope), connections.rows.keys)
        // A silent sign-in reads the same key, and tells the person by the scope's host.
        host().handle(signIn(), caller(acted = false))
        assertEquals(listOf("shop.example.com" to SignInKey.root), person.notices)
    }

    @Test fun notificationsReachEveryListenerAndOnlyTheirOwnIsForAPage() = runBlocking {
        val h = host()
        val first = mutableListOf<WalletPush>()
        val second = mutableListOf<WalletPush>()
        val job1 = kotlinx.coroutines.GlobalScope.launch(Dispatchers.Unconfined) { h.notifications.collect { first += it } }
        val job2 = kotlinx.coroutines.GlobalScope.launch(Dispatchers.Unconfined) { h.notifications.collect { second += it } }
        val push = WalletPush("org:acme", "acme/board", JSONObject().put("v", 1))
        assertTrue(h.publish(push))
        assertEquals(listOf(push), first)
        assertEquals(listOf(push), second)
        job1.cancel(); job2.cancel()
        // Nobody listening: nothing is lost that anyone wanted, and it is no failure.
        assertTrue(h.publish(push))
    }
}
