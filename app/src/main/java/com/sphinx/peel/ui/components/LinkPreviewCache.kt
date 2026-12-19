package com.sphinx.peel.ui.components

import android.graphics.BitmapFactory
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import com.sphinx.peel.engine.LinkMetadataParser
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.ByteArrayOutputStream
import java.net.HttpURLConnection
import java.net.URL

/// Lightweight, cookie-free in-memory cache of page titles and favicons for
/// message link blocks on Android.
object LinkPreviewCache {
    data class Entry(
        val title: String? = null,
        val favicon: ImageBitmap? = null,
        val isLoading: Boolean = false,
    )

    private const val MAX_ENTRIES = 200
    private const val MAX_HTML_BYTES = 65_536
    private const val MAX_FAVICON_BYTES = 131_072
    private const val TIMEOUT_MS = 6_000

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val inFlight = mutableSetOf<String>()
    private val order = ArrayDeque<String>()

    val entries = mutableStateMapOf<String, Entry>()

    fun load(url: String) {
        if (!LinkMetadataParser.isWebUrl(url)) return
        if (entries.containsKey(url) || !inFlight.add(url)) return
        put(url, Entry(isLoading = true))

        scope.launch {
            val fetched = fetch(url)
            withContext(Dispatchers.Main) {
                inFlight.remove(url)
                put(url, fetched)
            }
        }
    }

    private fun put(url: String, entry: Entry) {
        if (!entries.containsKey(url)) {
            order.addLast(url)
            if (order.size > MAX_ENTRIES) {
                val evicted = order.removeFirst()
                entries.remove(evicted)
            }
        }
        entries[url] = entry
    }

    private fun fetch(url: String): Entry {
        var title: String? = null
        var faviconUrl = LinkMetadataParser.defaultFaviconUrl(url)

        val htmlResponse = readBounded(url, "text/html,application/xhtml+xml;q=0.9,*/*;q=0.1", MAX_HTML_BYTES)
        if (htmlResponse != null) {
            val ct = htmlResponse.contentType.lowercase()
            if (ct.isEmpty() || ct.contains("html") || ct.contains("xhtml")) {
                val html = htmlResponse.bytes.toString(Charsets.UTF_8)
                val finalUrl = htmlResponse.finalUrl.takeIf(LinkMetadataParser::isWebUrl) ?: url
                val parsed = LinkMetadataParser.parse(html, finalUrl)
                title = parsed.title
                faviconUrl = parsed.faviconUrl ?: faviconUrl
            }
        }

        var bitmap: ImageBitmap? = null
        if (faviconUrl != null) {
            val iconResponse = readBounded(faviconUrl, "image/*,*/*;q=0.5", MAX_FAVICON_BYTES)
            if (iconResponse != null && iconResponse.bytes.isNotEmpty()) {
                val ct = iconResponse.contentType.lowercase()
                if (!ct.contains("html") && !ct.contains("text/plain")) {
                    bitmap = try {
                        BitmapFactory.decodeByteArray(iconResponse.bytes, 0, iconResponse.bytes.size)?.asImageBitmap()
                    } catch (_: Exception) {
                        null
                    }
                }
            }
        }

        return Entry(title = title, favicon = bitmap, isLoading = false)
    }

    private data class BoundedResponse(
        val bytes: ByteArray,
        val contentType: String,
        val finalUrl: String,
    )

    private fun readBounded(url: String, accept: String, limit: Int): BoundedResponse? {
        var conn: HttpURLConnection? = null
        return try {
            conn = (URL(url).openConnection() as? HttpURLConnection) ?: return null
            conn.requestMethod = "GET"
            conn.instanceFollowRedirects = true
            conn.connectTimeout = TIMEOUT_MS
            conn.readTimeout = TIMEOUT_MS
            conn.useCaches = false
            conn.setRequestProperty("Accept", accept)
            conn.setRequestProperty("User-Agent", "Peel/1.0")
            val code = conn.responseCode
            if (code !in 200..399) return null
            val contentType = conn.contentType.orEmpty()
            val finalUrl = conn.url?.toString() ?: url
            val out = ByteArrayOutputStream(minOf(limit, 8192))
            conn.inputStream.use { input ->
                val buf = ByteArray(4096)
                var total = 0
                while (total < limit) {
                    val n = input.read(buf, 0, minOf(buf.size, limit - total))
                    if (n <= 0) break
                    out.write(buf, 0, n)
                    total += n
                }
            }
            BoundedResponse(out.toByteArray(), contentType, finalUrl)
        } catch (_: Exception) {
            null
        } finally {
            conn?.disconnect()
        }
    }
}
