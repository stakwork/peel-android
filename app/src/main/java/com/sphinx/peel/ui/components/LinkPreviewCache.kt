package com.sphinx.peel.ui.components

import android.graphics.BitmapFactory
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import com.sphinx.peel.engine.LinkMetadataParser
import com.sphinx.peel.engine.LinkPreviewRules
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.ByteArrayOutputStream
import java.net.HttpURLConnection
import java.net.URL

/// Lightweight, cookie-free in-memory cache of page titles and favicons for
/// message link blocks on Android. Someone else chose the address, so it is held to a photo's rules
/// ([LinkPreviewRules.isPublic]): a public https host only, for the page, every redirect and its icon; the first 64 KB;
/// an icon of at most [MAX_ICON_SIDE] pixels a side, decoded at the size it is drawn; nothing on disk.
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
    /// The redirects followed, each checked as the address it names.
    private const val MAX_REDIRECTS = 5
    /// The longest side an icon's picture may have; no site's needs more (iOS `ImageDecoding.iconSide`).
    const val MAX_ICON_SIDE = 2048
    /// An icon is drawn about 16 dp wide: decoded to at least this many pixels, no more than it needs.
    private const val ICON_PIXELS = 64

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val inFlight = mutableSetOf<String>()
    private val order = ArrayDeque<String>()

    val entries = mutableStateMapOf<String, Entry>()

    fun load(url: String) {
        if (!LinkPreviewRules.isPublic(url)) return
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
                val finalUrl = htmlResponse.finalUrl.takeIf(LinkPreviewRules::isPublic) ?: url
                val parsed = LinkMetadataParser.parse(html, finalUrl)
                title = parsed.title
                faviconUrl = parsed.faviconUrl ?: faviconUrl
            }
        }

        var bitmap: ImageBitmap? = null
        // The page chose it, so it is held to the same rule; an SVG is never drawn.
        val iconUrl = faviconUrl?.takeIf { LinkPreviewRules.isPublic(it) && !it.substringBefore('?').lowercase().endsWith(".svg") }
        if (iconUrl != null) {
            val iconResponse = readBounded(iconUrl, "image/*,*/*;q=0.5", MAX_FAVICON_BYTES)
            if (iconResponse != null && iconResponse.bytes.isNotEmpty()) {
                val ct = iconResponse.contentType.lowercase()
                if (!ct.contains("html") && !ct.contains("text/plain") && !ct.contains("svg")) {
                    bitmap = decodeIcon(iconResponse.bytes)?.asImageBitmap()
                }
            }
        }

        return Entry(title = title, favicon = bitmap, isLoading = false)
    }

    /// [bytes] as a small picture: none when it is no picture, or one larger than [MAX_ICON_SIDE] a side (a few compressed
    /// bytes can claim a picture too large to hold); else decoded at the power-of-two scale that still covers [ICON_PIXELS].
    internal fun decodeIcon(bytes: ByteArray): android.graphics.Bitmap? = try {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
        val side = maxOf(bounds.outWidth, bounds.outHeight)
        if (bounds.outWidth <= 0 || bounds.outHeight <= 0 || side > MAX_ICON_SIDE) {
            null
        } else {
            var sample = 1
            while (side / (sample * 2) >= ICON_PIXELS) sample *= 2
            BitmapFactory.decodeByteArray(bytes, 0, bytes.size, BitmapFactory.Options().apply { inSampleSize = sample })
        }
    } catch (_: Exception) {
        null
    }

    private data class BoundedResponse(
        val bytes: ByteArray,
        val contentType: String,
        val finalUrl: String,
    )

    /// [url]'s first [limit] bytes. Redirects are followed here, each only to a public https address
    /// ([LinkPreviewRules.isPublic]): followed by the connection, one could take the request to this device or its network.
    private fun readBounded(url: String, accept: String, limit: Int): BoundedResponse? {
        var conn: HttpURLConnection? = null
        var current = url
        return try {
            var redirects = 0
            while (true) {
                if (!LinkPreviewRules.isPublic(current)) return null
                conn?.disconnect()
                conn = (URL(current).openConnection() as? HttpURLConnection) ?: return null
                conn.requestMethod = "GET"
                conn.instanceFollowRedirects = false
                conn.connectTimeout = TIMEOUT_MS
                conn.readTimeout = TIMEOUT_MS
                conn.useCaches = false
                conn.setRequestProperty("Accept", accept)
                conn.setRequestProperty("User-Agent", "Peel/1.0")
                val code = conn.responseCode
                if (code in 300..399) {
                    val location = conn.getHeaderField("Location") ?: return null
                    if (++redirects > MAX_REDIRECTS) return null
                    current = runCatching { URL(URL(current), location).toString() }.getOrNull() ?: return null
                    continue
                }
                break
            }
            val code = conn!!.responseCode
            if (code !in 200..299) return null
            val contentType = conn.contentType.orEmpty()
            val finalUrl = current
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
