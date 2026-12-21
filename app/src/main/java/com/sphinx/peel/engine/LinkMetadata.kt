package com.sphinx.peel.engine

import java.net.URI

/// Metadata extracted from a web page for displaying compact link blocks in
/// messages: the honest hostname, a shortened page title, and an optional
/// favicon URL. Pure logic, no networking.
data class LinkMetadata(
    val host: String,
    val title: String?,
    val faviconUrl: String?,
)

object LinkMetadataParser {
    private val titleTagRegex = Regex("(?is)<title\\b[^>]*>(.*?)</title>")
    private val metaTagRegex = Regex("(?is)<meta\\b[^>]*>")
    private val linkTagRegex = Regex("(?is)<link\\b[^>]*>")
    private val numericEntityRegex = Regex("&#(?:x([0-9a-fA-F]+)|([0-9]+));")
    private val whitespaceRegex = Regex("\\s+")

    /// Whether `url` is an http or https web address with a host and no userInfo.
    fun isWebUrl(url: String): Boolean {
        val uri = parseUri(url) ?: return false
        val scheme = uri.scheme?.lowercase() ?: return false
        if (scheme != "http" && scheme != "https") return false
        val host = uri.host ?: return false
        if (host.isEmpty()) return false
        return uri.rawUserInfo == null
    }

    /// Honest host name for `url`, never disguised by non-ASCII look-alikes.
    fun displayHost(url: String): String {
        MessageMarkup.destination(url)?.let { if (it.isNotEmpty()) return it }
        return parseUri(url)?.host ?: url
    }

    /// Shortened path (and query, if present) used as a fallback label before a
    /// page title arrives or when a site has none. Null for a bare root `/`.
    fun fallbackPath(url: String, limit: Int = 36): String? {
        if (!isWebUrl(url)) return null
        val uri = parseUri(url) ?: return null
        val path = uri.rawPath.orEmpty()
        val query = uri.rawQuery?.takeIf { it.isNotEmpty() }
        val combined = buildString {
            append(path)
            if (query != null) {
                append('?')
                append(query)
            }
        }.trim()
        if (combined.isEmpty() || combined == "/") return null
        val cleaned = if (combined.endsWith("/")) combined.dropLast(1) else combined
        if (cleaned.isEmpty()) return null
        return shortenedTitle(cleaned, limit)
    }

    /// Collapses whitespace and truncates `text` to `limit` characters with an
    /// ellipsis when longer.
    fun shortenedTitle(text: String, limit: Int = 48): String {
        val collapsed = text.trim().replace(whitespaceRegex, " ")
        if (collapsed.length <= limit || limit <= 1) return collapsed
        val prefix = collapsed.substring(0, limit - 1).trimEnd()
        return "$prefix…"
    }

    /// Default `/favicon.ico` address for a web URL, or null for non-web URLs.
    fun defaultFaviconUrl(url: String): String? {
        if (!isWebUrl(url)) return null
        val uri = parseUri(url) ?: return null
        val port = if (uri.port != -1) ":${uri.port}" else ""
        val candidate = "${uri.scheme.lowercase()}://${uri.host}$port/favicon.ico"
        return candidate.takeIf { isWebUrl(it) }
    }

    /// Extracts page title and favicon URL from an HTML document's prefix.
    /// Falls back to `/favicon.ico` when no `<link rel="icon">` is declared.
    fun parse(html: String, baseUrl: String): LinkMetadata {
        val host = displayHost(baseUrl)
        val rawTitle = extractMetaContent(html, "og:title")
            ?: extractMetaContent(html, "twitter:title")
            ?: extractTitleTag(html)
        val cleanedTitle = rawTitle
            ?.let(::decodeEntities)
            ?.trim()
            ?.replace(whitespaceRegex, " ")
            ?.takeIf { it.isNotEmpty() }

        val declaredFavicon = extractFaviconHref(html)
            ?.let { resolveRelative(baseUrl, it) }
            ?.takeIf(::isWebUrl)

        return LinkMetadata(
            host = host,
            title = cleanedTitle,
            faviconUrl = declaredFavicon ?: defaultFaviconUrl(baseUrl),
        )
    }

    /// Decodes common named and numeric HTML entities.
    fun decodeEntities(text: String): String {
        if (!text.contains('&')) return text
        var out = numericEntityRegex.replace(text) { match ->
            val hex = match.groupValues[1]
            val dec = match.groupValues[2]
            val code = if (hex.isNotEmpty()) hex.toIntOrNull(16) else dec.toIntOrNull(10)
            if (code != null && Character.isValidCodePoint(code)) {
                String(Character.toChars(code))
            } else {
                match.value
            }
        }
        val named = listOf(
            "&amp;" to "&",
            "&lt;" to "<",
            "&gt;" to ">",
            "&quot;" to "\"",
            "&#39;" to "'",
            "&apos;" to "'",
            "&nbsp;" to " ",
            "&mdash;" to "—",
            "&ndash;" to "–",
            "&middot;" to "·",
            "&bull;" to "•",
            "&hellip;" to "…",
            "&rsquo;" to "’",
            "&lsquo;" to "‘",
            "&rdquo;" to "”",
            "&ldquo;" to "“",
        )
        for ((entity, replacement) in named) {
            out = out.replace(entity, replacement)
        }
        return out
    }

    private fun extractTitleTag(html: String): String? =
        titleTagRegex.find(html)?.groupValues?.getOrNull(1)?.trim()?.takeIf { it.isNotEmpty() }

    private fun extractMetaContent(html: String, key: String): String? {
        for (match in metaTagRegex.findAll(html)) {
            val tag = match.value
            val prop = attributeValue("property", tag)?.lowercase()
            val name = attributeValue("name", tag)?.lowercase()
            if (prop == key || name == key) {
                val content = attributeValue("content", tag)?.trim()
                if (!content.isNullOrEmpty()) return content
            }
        }
        return null
    }

    private fun extractFaviconHref(html: String): String? {
        var appleFallback: String? = null
        for (match in linkTagRegex.findAll(html)) {
            val tag = match.value
            val rel = attributeValue("rel", tag)?.lowercase() ?: continue
            val href = attributeValue("href", tag)?.trim() ?: continue
            if (href.isEmpty() || href.lowercase().startsWith("data:")) continue
            val tokens = rel.split(whitespaceRegex)
            if ("icon" in tokens) return decodeEntities(href)
            if (appleFallback == null && ("apple-touch-icon" in tokens || "apple-touch-icon-precomposed" in tokens)) {
                appleFallback = decodeEntities(href)
            }
        }
        return appleFallback
    }

    private fun attributeValue(name: String, tag: String): String? {
        val pattern = Regex("(?i)\\b${Regex.escape(name)}\\s*=\\s*(?:\"([^\"]*)\"|'([^']*)'|([^\\s\"'=<>`]+))")
        val match = pattern.find(tag) ?: return null
        return match.groupValues.drop(1).firstOrNull { it.isNotEmpty() }
    }

    private fun resolveRelative(baseUrl: String, href: String): String? =
        try {
            URI(baseUrl).resolve(href).toString()
        } catch (_: Exception) {
            null
        }

    private fun parseUri(url: String): URI? =
        try {
            URI(url)
        } catch (_: Exception) {
            null
        }
}
