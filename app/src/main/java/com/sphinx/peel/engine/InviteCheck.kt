package com.sphinx.peel.engine

import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import java.net.HttpURLConnection
import java.net.SocketTimeoutException
import java.net.URL
import java.net.UnknownHostException
import javax.net.ssl.SSLException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject

/// Asks the mixer whether an invite's code can still be used, on the invite screen, so a used or
/// cancelled invite is found before a name and two PINs are typed. It never redeems the code (that
/// stays `Signup`'s register), and it fails open: a mixer without the route, or one that cannot be
/// reached, lets the user go on, and the register stays the final word. Mirrors PeelCore's `InviteCheck`.
///
/// The code is a secret: it is only in the POST body, never in a URL, a log line or an event.
object InviteCheck {
    sealed interface Result {
        data object Valid : Result
        data object Invalid : Result
        data object RateLimited : Result
        /// No connection on this device: the user may try again.
        data object Offline : Result
        /// The endpoint could not answer; the reason names no code.
        data class Unavailable(val reason: String) : Result

        /// The one log line for this result.
        val logLine: String
            get() = when (this) {
                Valid -> "invite check: valid"
                Invalid -> "invite check: invalid"
                RateLimited -> "invite check: unavailable(rate limited)"
                Offline -> "invite check: unavailable(offline)"
                is Unavailable -> "invite check: unavailable($reason)"
            }
    }

    /// One POST of a JSON body: the status and body of whatever answered.
    fun interface Post {
        fun send(url: String, body: String): Pair<Int, String>
    }

    private const val TIMEOUT_MS = 10_000
    private const val MAX_REPLY = 10_000
    private const val PREFIX = "mqtt-broker."
    private val hexCode = Regex("[0-9a-fA-F]{64}")
    private val plainHost = Regex("[a-z0-9]([a-z0-9-]*[a-z0-9])?(\\.[a-z0-9]([a-z0-9-]*[a-z0-9])?)+")

    /// The mixer's HTTPS endpoint for an invite's server (the MQTT broker, `host[:port]`):
    /// `mqtt-broker.<rest>` is served by `https://mixer.<rest>`, port dropped. Any other host
    /// (loopback, an IP, another naming) has no URL, and the server check is skipped.
    fun checkUrl(server: String): String? {
        var host = server.trim().lowercase()
        if (!host.endsWith("]")) host = host.substringBefore(":")
        host = host.trimEnd('.')
        if (!host.startsWith(PREFIX)) return null
        val rest = host.removePrefix(PREFIX)
        if (!plainHost.matches(rest)) return null
        return "https://mixer.$rest/api/invite/check"
    }

    /// What an answer means: 200 with `{"valid": bool}`; 429 rate-limited; 404/405 an older mixer
    /// without the route; the rest cannot be used.
    fun result(status: Int, body: String): Result = when (status) {
        200 -> {
            val valid = try {
                JSONObject(body).get("valid") as? Boolean
            } catch (e: Exception) {
                null
            }
            when (valid) {
                true -> Result.Valid
                false -> Result.Invalid
                null -> Result.Unavailable("unreadable answer")
            }
        }
        429 -> Result.RateLimited
        404, 405 -> Result.Unavailable("no route")
        else -> Result.Unavailable("status $status")
    }

    /// Whether the mixer says `code` can still be used. Nothing is sent for a server with no mixer
    /// URL or a code that is not 64 hex characters. `post` is the HTTP call, replaceable in a test.
    /// Blocking: call it off the main thread (`checkOffMain`).
    fun check(code: String, server: String, post: Post = defaultPost): Result {
        val url = checkUrl(server) ?: return Result.Unavailable("no mixer for this server")
        if (!hexCode.matches(code)) return Result.Unavailable("code format")
        return try {
            val (status, body) = post.send(url, """{"code":"$code"}""")
            result(status, body)
        } catch (e: SocketTimeoutException) {
            Result.Unavailable("timeout")
        } catch (e: UnknownHostException) {
            Result.Unavailable("dns")
        } catch (e: SSLException) {
            Result.Unavailable("tls")
        } catch (e: Exception) {
            Result.Unavailable("network")
        }
    }

    suspend fun checkOffMain(code: String, server: String, post: Post = defaultPost): Result =
        withContext(Dispatchers.IO) { check(code, server, post) }

    /// The real POST: 10 s timeouts, no redirect, a small reply.
    private val defaultPost = Post { url, body ->
        val connection = URL(url).openConnection() as HttpURLConnection
        try {
            connection.requestMethod = "POST"
            connection.connectTimeout = TIMEOUT_MS
            connection.readTimeout = TIMEOUT_MS
            connection.instanceFollowRedirects = false
            connection.doOutput = true
            connection.setRequestProperty("Content-Type", "application/json")
            connection.outputStream.use { it.write(body.toByteArray(Charsets.UTF_8)) }
            val status = connection.responseCode
            val stream = if (status in 200..299) connection.inputStream else connection.errorStream
            val text = stream?.use { s ->
                val buffer = ByteArray(MAX_REPLY + 1)
                var length = 0
                while (length < buffer.size) {
                    val n = s.read(buffer, length, buffer.size - length)
                    if (n < 0) break
                    length += n
                }
                if (length > MAX_REPLY) "" else String(buffer, 0, length, Charsets.UTF_8)
            } ?: ""
            status to text
        } finally {
            connection.disconnect()
        }
    }

    /// Whether the device has an active network that can reach the internet.
    fun isOnline(context: Context): Boolean {
        val manager = context.getSystemService(ConnectivityManager::class.java) ?: return true
        val capabilities = manager.getNetworkCapabilities(manager.activeNetwork ?: return false) ?: return false
        return capabilities.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
    }
}
