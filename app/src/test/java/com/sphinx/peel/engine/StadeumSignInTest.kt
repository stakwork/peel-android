package com.sphinx.peel.engine

import java.net.URLEncoder
import java.util.Base64
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class StadeumSignInTest {
    private val nowMs = 1_750_000_000_000L

    private fun visitorChallenge(
        host: String,
        visitorKey: String = "root",
        nonce: String = "nonce-1234",
        exp: Long = nowMs + 600_000L,
        name: String? = null,
    ): String {
        val named = name?.let { ""","name":"$it"""" }.orEmpty()
        val json = """{"host":"$host","visitorKey":"$visitorKey","nonce":"$nonce","exp":$exp$named}"""
        val claims = Base64.getUrlEncoder().withoutPadding().encodeToString(json.toByteArray(Charsets.UTF_8))
        return "strut-visitor.$claims.dGVzdGhtYWM"
    }

    private fun link(base: String, challenge: String): String {
        fun enc(s: String) = URLEncoder.encode(s, "UTF-8").replace("+", "%20")
        return "peel://stadeum/signin?url=${enc(base)}&challenge=${enc(challenge)}"
    }

    @Test
    fun `parses valid peel stadeum signin links`() {
        val cases = listOf(
            Triple("https://stadeum.example.com", "https://stadeum.example.com", "stadeum.example.com"),
            Triple("https://Stadeum.Example.com:8443/", "https://stadeum.example.com:8443", "stadeum.example.com"),
            Triple("https://box.example.com/sub", "https://box.example.com/sub", "box.example.com"),
        )
        for ((base, server, host) in cases) {
            val ch = visitorChallenge(host)
            val offer = StadeumSignInOffer.parse(link(base, ch))
            assertNotNull(base, offer)
            assertEquals(server, offer!!.server)
            assertEquals(host, offer.host)
            assertEquals(ch, offer.challenge.text)
            assertEquals(SignInKey.root, offer.challenge.visitorKey)
            assertNull(offer.problem(nowMs = nowMs, allowsLoopback = false))
        }
    }

    @Test
    fun `rejects malformed or wrong-scheme stadeum signin links`() {
        val ch = visitorChallenge("box.example.com")
        val enc = URLEncoder.encode(ch, "UTF-8")
        val bad = listOf(
            "https://stadeum/signin?url=https%3A%2F%2Fbox.example.com&challenge=$enc",
            "peel://stadeum/other?url=https%3A%2F%2Fbox.example.com&challenge=$enc",
            "peel://strut/link?url=https%3A%2F%2Fbox.example.com&challenge=$enc",
            "peel://stadeum/signin?url=https%3A%2F%2Fbox.example.com",
            "peel://stadeum/signin?url=https%3A%2F%2Fbox.example.com&challenge=$enc&extra=1",
            "peel://stadeum/signin?url=https%3A%2F%2Fbox.example.com&challenge=$enc#frag",
            "peel://stadeum/signin?url=http%3A%2F%2Fbox.example.com&challenge=$enc",
            "peel://stadeum/signin?url=https%3A%2F%2Fu%3Ap%40box.example.com&challenge=$enc",
            "peel://stadeum/signin?url=ftp%3A%2F%2Fbox.example.com&challenge=$enc",
            "peel://stadeum/signin?url=https%3A%2F%2Fbox.example.com&challenge=strut-link.eyJ9.abc",
            "peel://stadeum/signin?url=https%3A%2F%2Fbox.example.com&challenge=strut-visitor.notbase64!.abc",
        )
        for (url in bad) {
            assertNull(url, StadeumSignInOffer.parse(url))
        }
    }

    @Test
    fun `rejects host mismatch, expiry, domain key, and non-dev loopback`() {
        val wrongHost = StadeumSignInOffer.of("https://box.example.com", visitorChallenge("evil.example.com"))!!
        assertTrue(wrongHost.problem(nowMs = nowMs, allowsLoopback = true)!!.contains("not box.example.com"))

        val expired = StadeumSignInOffer.of("https://box.example.com", visitorChallenge("box.example.com", exp = nowMs - 1))!!
        assertTrue(expired.problem(nowMs = nowMs, allowsLoopback = true)!!.contains("expired"))

        val domainKey = StadeumSignInOffer.of("https://box.example.com", visitorChallenge("box.example.com", visitorKey = "domain"))!!
        assertNotNull(domainKey.problem(nowMs = nowMs, allowsLoopback = true))

        for (local in listOf("http://127.0.0.1:3000", "http://localhost:3000", "http://[::1]:3000")) {
            val host = Seller.host(local)!!
            val offer = StadeumSignInOffer.of(local, visitorChallenge(host))!!
            assertTrue(local, offer.problem(nowMs = nowMs, allowsLoopback = false)!!.contains("https"))
            assertNull(local, offer.problem(nowMs = nowMs, allowsLoopback = true))
        }
    }

    @Test
    fun `serializes verify payload with optional name and address`() {
        val ch = VisitorChallenge.parse(visitorChallenge("box.example.com"))!!
        val key = "02" + "ab".repeat(32)
        val sig = "1f".repeat(65)
        val addr = "${key}_03${"cd".repeat(32)}_42"

        val full = StadeumSignInPayload.toJson(ch, VisitorSignature(key, sig, addr), "Ada\nLovelace")
        assertEquals(ch.text, full.getString("challenge"))
        assertEquals(key, full.getString("key"))
        assertEquals(sig, full.getString("sig"))
        assertEquals("Ada Lovelace", full.getString("name"))
        assertEquals(addr, full.getString("address"))
        assertTrue(full.getBoolean("follows"))

        val minimal = StadeumSignInPayload.toJson(ch, VisitorSignature(key, sig, null), "   ")
        assertEquals(ch.text, minimal.getString("challenge"))
        assertEquals(key, minimal.getString("key"))
        assertEquals(sig, minimal.getString("sig"))
        assertFalse(minimal.has("name"))
        assertFalse(minimal.has("address"))
    }

    @Test
    fun `a yes covers the host and what is under it, and nothing else`() {
        val cases = mapOf(
            "https://box.example.com:8443" to true,
            "https://strut.box.example.com" to true,
            "https://example.com" to false,
            "https://notbox.example.com" to false,
            "https://strut-box.example.com" to false,
            "https://box.example.com.evil.com" to false,
        )
        for ((box, covered) in cases) {
            val offer = BoxLinkOffer.of(box, BoxFixture.challenge(Seller.host(box)!!))!!
            assertEquals(box, covered, offer.isCoveredBy("box.example.com"))
        }
    }

    /// The models as `MainActivity` wires them, on one stand-in for both servers. Stadeum names the box at [boxHost] to link next
    /// (or answers [next] as it is), and the box answers a link with [linked].
    private class Servers(boxHost: String, next: String? = null, linked: BoxResponse = BoxResponse(200, BoxFixture.answer())) {
        val posts = mutableListOf<String>()
        private val http = BoxHttp { method, url, _, _, _, _ ->
            if (method == "POST") posts += url
            when {
                url.endsWith("/api/signin/peel/verify") -> {
                    val link = "peel://strut/link?url=https%3A%2F%2F$boxHost&challenge=${BoxFixture.challenge(boxHost)}"
                    BoxResponse(200, """{"ok":true,"next":${next ?: "\"$link\""}}""")
                }
                url.endsWith("/people/link") -> linked
                else -> BoxResponse(200, """{"apps":[]}""")
            }
        }
        val boxes = BoxesModel(
            clientFor = { BoxClient(it, http) },
            dispatcher = Dispatchers.Unconfined,
            now = { BoxFixture.now },
            sleep = { awaitCancellation() },
        ).apply {
            sign = { VisitorSignature("02ab", "1f") }
            open(MemoryBoxStore())
        }
        val signIn = StadeumSignInModel(
            dispatcher = Dispatchers.Unconfined,
            nowMs = { BoxFixture.now.toEpochMilli() },
            clientFor = { StadeumSignInClient(it, http) },
        ).apply {
            sign = { VisitorSignature("02ab", "1f") }
            link = { boxes.link(it) }
            ask = { boxes.take(it) }
        }
    }

    private fun offer(name: String?) =
        StadeumSignInOffer.of("https://box.example.com", visitorChallenge("box.example.com", exp = BoxFixture.LATER, name = name))!!

    @Test
    fun `one yes links the server and its box`() = runBlocking {
        val servers = Servers("strut.box.example.com")
        val offer = offer("Ada")
        assertEquals("Link Peel to box.example.com as Ada?", StadeumSignInWords.question(offer))
        servers.signIn.take(offer)
        assertTrue(servers.posts.isEmpty())
        servers.signIn.accept()?.join()
        assertEquals(StadeumSignInResult.Linked("box.example.com"), servers.signIn.result)
        assertEquals(listOf("https://box.example.com/api/signin/peel/verify", "https://strut.box.example.com/people/link"), servers.posts)
        assertEquals(listOf("https://strut.box.example.com"), servers.boxes.links.map { it.url })
        assertNull(servers.boxes.asking)
    }

    @Test
    fun `a box the yes does not cover is asked about once the outcome is dismissed`() = runBlocking {
        for ((host, name) in listOf("strut.evil.com" to "Ada", "strut.box.example.com" to null)) {
            val servers = Servers(host)
            servers.signIn.take(offer(name))
            servers.signIn.accept()?.join()
            assertEquals(1, servers.posts.size)
            assertNull(host, servers.boxes.asking)
            servers.signIn.dismissResult()
            assertEquals(host, servers.boxes.asking?.host)
            assertTrue(servers.boxes.links.isEmpty())
        }
    }

    @Test
    fun `a box that refuses, or a next link that can't be read, is said`() = runBlocking {
        val refused = Servers("strut.box.example.com", linked = BoxResponse(409, """{"error":"linked_elsewhere"}"""))
        refused.signIn.take(offer("Ada"))
        refused.signIn.accept()?.join()
        assertEquals("Couldn't link Peel", StadeumSignInWords.title(refused.signIn.result!!))
        assertTrue(StadeumSignInWords.detail(refused.signIn.result!!).contains("already linked to someone else"))

        val mismatched = "peel://strut/link?url=https%3A%2F%2Fstrut.evil.com&challenge=${BoxFixture.challenge("other.example.com")}"
        val unsigned = Servers("strut.evil.com", next = "\"$mismatched\"")
        unsigned.signIn.take(offer("Ada"))
        unsigned.signIn.accept()?.join()
        assertTrue(StadeumSignInWords.detail(unsigned.signIn.result!!).contains("other.example.com"))
        unsigned.signIn.dismissResult()
        assertNull(unsigned.boxes.asking)

        val unread = Servers("strut.box.example.com", next = "\"peel://open?url=https%3A%2F%2Fbox.example.com\"")
        unread.signIn.take(offer("Ada"))
        unread.signIn.accept()?.join()
        assertTrue(StadeumSignInWords.detail(unread.signIn.result!!).contains("unexpected response"))
        assertEquals(1, unread.posts.size)
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun `model confirms, posts to verify endpoint, and surfaces success or server error`() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val calls = mutableListOf<Triple<String, String, String?>>()
        var nextResponse = BoxResponse(200, """{"ok":true,"ticket":"t_123"}""")
        val fakeHttp = BoxHttp { method, url, json, _, _, _ ->
            calls.add(Triple(method, url, json))
            nextResponse
        }
        val model = StadeumSignInModel(
            dispatcher = dispatcher,
            allowsLoopback = false,
            nowMs = { nowMs },
            clientFor = { StadeumSignInClient(it, fakeHttp) },
        )
        val key = "02" + "ab".repeat(32)
        val sig = "1f".repeat(65)
        val addr = "${key}_03${"cd".repeat(32)}_9"
        model.sign = { VisitorSignature(key, sig, addr) }
        model.accountName = { "Ada" }

        val offer = StadeumSignInOffer.of("https://box.example.com", visitorChallenge("box.example.com"))!!
        model.take(offer)
        assertEquals(offer, model.asking)

        model.accept()
        advanceUntilIdle()

        assertEquals(StadeumSignInResult.SignedIn("box.example.com"), model.result)
        assertEquals(1, calls.size)
        assertEquals("POST", calls[0].first)
        assertEquals("https://box.example.com/api/signin/peel/verify", calls[0].second)
        val body = JSONObject(calls[0].third!!)
        assertEquals(offer.challenge.text, body.getString("challenge"))
        assertEquals(key, body.getString("key"))
        assertEquals(sig, body.getString("sig"))
        assertEquals("Ada", body.getString("name"))
        assertEquals(addr, body.getString("address"))

        // Error response surfaces Stadeum's returned message without crashing.
        nextResponse = BoxResponse(
            403,
            """{"error":"not_invited","message":"This Peel account isn't linked or invited here."}""",
        )
        model.take(offer)
        model.accept()
        advanceUntilIdle()
        val failed = model.result as? StadeumSignInResult.Failed
        assertNotNull(failed)
        assertEquals("This Peel account isn't linked or invited here.", failed!!.message)

        // 409 linked_elsewhere surfaces its message too.
        nextResponse = BoxResponse(
            409,
            """{"error":"linked_elsewhere","message":"This Peel account is already linked to another person here."}""",
        )
        model.take(offer)
        model.accept()
        advanceUntilIdle()
        val conflict = model.result as? StadeumSignInResult.Failed
        assertNotNull(conflict)
        assertEquals("This Peel account is already linked to another person here.", conflict!!.message)
    }

    /// Whether a challenge links or signs in goes by what it holds: a `name` makes it a link whatever it shows, and one
    /// whose name shows nothing is refused, never asked as a sign-in.
    @Test
    fun `a link whose name shows nothing is refused not taken for a sign in`() {
        val named = StadeumSignInOffer.parse(link("https://box.example.com", visitorChallenge("box.example.com", name = "Ada")))!!
        assertTrue(named.links)
        assertEquals("Ada", named.person)
        assertNull(named.problem(nowMs = nowMs, allowsLoopback = false))
        for (name in listOf("", "\u2800", "\u3164\u3164", "\u200B")) {
            val offer = StadeumSignInOffer.parse(link("https://box.example.com", visitorChallenge("box.example.com", name = name)))!!
            assertTrue(name, offer.links)
            assertNull(name, offer.person)
            assertEquals(name, "This link doesn't show who it links Peel to, so Peel won't sign it.", offer.problem(nowMs = nowMs, allowsLoopback = false))
        }
        val signIn = StadeumSignInOffer.parse(link("https://box.example.com", visitorChallenge("box.example.com")))!!
        assertFalse(signIn.links)
        assertEquals("Sign in", StadeumSignInWords.yes(signIn))
    }
}
