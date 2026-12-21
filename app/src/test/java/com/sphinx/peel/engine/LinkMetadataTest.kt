package com.sphinx.peel.engine

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class LinkMetadataTest {
    @Test fun parsesOgTitleAndFaviconFromHtml() {
        val base = "https://github.com/stakwork/peel/pull/418"
        val html = """
            <!doctype html>
            <html>
            <head>
              <meta property="og:title" content="stakwork/peel &mdash; WebPane link handling">
              <title>Fallback Title</title>
              <link rel="icon" type="image/png" href="/fluidicon.png">
            </head>
            <body></body>
            </html>
        """.trimIndent()
        val meta = LinkMetadataParser.parse(html, base)
        assertEquals("github.com", meta.host)
        assertEquals("stakwork/peel — WebPane link handling", meta.title)
        assertEquals("https://github.com/fluidicon.png", meta.faviconUrl)
    }

    @Test fun fallsBackToTitleTagAndDefaultFavicon() {
        val base = "https://docs.swift.org/swift-book/concurrency"
        val html = "<html><head><title>  Concurrency &amp; Actors  </title></head></html>"
        val meta = LinkMetadataParser.parse(html, base)
        assertEquals("docs.swift.org", meta.host)
        assertEquals("Concurrency & Actors", meta.title)
        assertEquals("https://docs.swift.org/favicon.ico", meta.faviconUrl)
    }

    @Test fun ignoresDataUriFaviconAndUsesAppleTouchIcon() {
        val base = "https://example.com/posts/1"
        val html = """
            <html><head>
              <link rel="icon" href="data:image/png;base64,AAAA">
              <link rel="apple-touch-icon" href="https://cdn.example.com/apple-icon.png">
            </head></html>
        """.trimIndent()
        val meta = LinkMetadataParser.parse(html, base)
        assertEquals("https://cdn.example.com/apple-icon.png", meta.faviconUrl)
    }

    @Test fun shortensLongTitleWithEllipsis() {
        val long = "How we cut edge metadata fetch latency by 64% across global PoPs in production"
        val short = LinkMetadataParser.shortenedTitle(long, limit = 30)
        assertTrue(short.length <= 30)
        assertTrue(short.endsWith("…"))
    }

    @Test fun fallbackPathOmitsRootAndShortensDeepPaths() {
        assertNull(LinkMetadataParser.fallbackPath("https://status.sphinx.chat/"))
        assertEquals("/stakwork/peel/pull/418", LinkMetadataParser.fallbackPath("https://github.com/stakwork/peel/pull/418"))
    }

    @Test fun rejectsNonWebOrCredentialedUrls() {
        assertTrue(LinkMetadataParser.isWebUrl("https://github.com/stakwork/peel"))
        assertFalse(LinkMetadataParser.isWebUrl("peel://open?url=https://example.com"))
        assertFalse(LinkMetadataParser.isWebUrl("https://google.com@evil.example/"))
    }

    @Test fun decodesNumericAndNamedEntities() {
        assertEquals("Tom's & Maya—Notes", LinkMetadataParser.decodeEntities("Tom&#39;s &amp; Maya&#x2014;Notes"))
    }
}
