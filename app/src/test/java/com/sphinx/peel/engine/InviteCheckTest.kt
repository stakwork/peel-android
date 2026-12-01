package com.sphinx.peel.engine

import java.net.SocketTimeoutException
import java.net.UnknownHostException
import javax.net.ssl.SSLHandshakeException
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

// org.json needs Robolectric on a plain JVM test, as in ServerConfigTest.
@RunWith(RobolectricTestRunner::class)
class InviteCheckTest {
    private val code = "ab".repeat(32)
    private val broker = "mqtt-broker.v2.sphinx.chat:8883"

    @Test
    fun `a broker host maps to its mixer`() {
        assertEquals("https://mixer.v2.sphinx.chat/api/invite/check", InviteCheck.checkUrl(broker))
        assertEquals("https://mixer.v2two.sphinx.chat/api/invite/check", InviteCheck.checkUrl("mqtt-broker.v2two.sphinx.chat:8883"))
        assertEquals("https://mixer.v2.sphinx.chat/api/invite/check", InviteCheck.checkUrl("MQTT-Broker.v2.sphinx.chat"))
    }

    @Test
    fun `any other host has no url`() {
        for (server in listOf("127.0.0.1:1883", "localhost:8883", "10.0.0.5:8883", "broker.example.com:8883",
            "mqtt-broker.", "mqtt-broker", "mqttbroker.v2.sphinx.chat", "")) {
            assertNull(server, InviteCheck.checkUrl(server))
        }
    }

    private fun answer(status: Int, body: String = "") =
        InviteCheck.check(code, broker) { _, _ -> status to body }

    @Test
    fun `answers map to results`() {
        assertEquals(InviteCheck.Result.Valid, answer(200, """{"valid":true}"""))
        assertEquals(InviteCheck.Result.Invalid, answer(200, """{"valid":false}"""))
        assertEquals(InviteCheck.Result.RateLimited, answer(429))
        assertEquals(InviteCheck.Result.Unavailable("no route"), answer(404))
        assertEquals(InviteCheck.Result.Unavailable("no route"), answer(405))
        assertEquals(InviteCheck.Result.Unavailable("status 500"), answer(500))
        assertEquals(InviteCheck.Result.Unavailable("unreadable answer"), answer(200, "<html>"))
        assertEquals(InviteCheck.Result.Unavailable("unreadable answer"), answer(200, """{"valid":"yes"}"""))
    }

    @Test
    fun `the code goes in the body only`() {
        var url = ""
        var body = ""
        InviteCheck.check(code, broker) { u, b -> url = u; body = b; 200 to """{"valid":true}""" }
        assertFalse(url.contains(code))
        assertEquals("""{"code":"$code"}""", body)
    }

    @Test
    fun `transport failures fail open with a reason`() {
        fun failing(e: Exception) = InviteCheck.check(code, broker) { _, _ -> throw e }
        assertEquals(InviteCheck.Result.Unavailable("timeout"), failing(SocketTimeoutException()))
        assertEquals(InviteCheck.Result.Unavailable("dns"), failing(UnknownHostException()))
        assertEquals(InviteCheck.Result.Unavailable("tls"), failing(SSLHandshakeException("x")))
        assertEquals(InviteCheck.Result.Unavailable("network"), failing(java.io.IOException()))
    }

    @Test
    fun `nothing is sent without a mixer or for a bad code`() {
        val never = InviteCheck.Post { _, _ -> throw AssertionError("must not be called") }
        assertEquals(InviteCheck.Result.Unavailable("no mixer for this server"), InviteCheck.check(code, "127.0.0.1:1883", never))
        assertEquals(InviteCheck.Result.Unavailable("code format"), InviteCheck.check("nothex", broker, never))
    }

    @Test
    fun `log lines hold no code`() {
        assertEquals("invite check: valid", InviteCheck.Result.Valid.logLine)
        assertEquals("invite check: invalid", InviteCheck.Result.Invalid.logLine)
        assertEquals("invite check: unavailable(no route)", InviteCheck.Result.Unavailable("no route").logLine)
        assertTrue(InviteCheck.Result.Offline.logLine.startsWith("invite check: unavailable("))
    }
}
