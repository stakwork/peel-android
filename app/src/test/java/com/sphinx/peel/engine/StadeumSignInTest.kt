package com.sphinx.peel.engine

import java.net.URLEncoder
import java.util.Base64
import kotlinx.coroutines.ExperimentalCoroutinesApi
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
    ): String {
        val json = """{"host":"$host","visitorKey":"$visitorKey","nonce":"$nonce","exp":$exp}"""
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

        val minimal = StadeumSignInPayload.toJson(ch, VisitorSignature(key, sig, null), "   ")
        assertEquals(ch.text, minimal.getString("challenge"))
        assertEquals(key, minimal.getString("key"))
        assertEquals(sig, minimal.getString("sig"))
        assertFalse(minimal.has("name"))
        assertFalse(minimal.has("address"))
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
}
