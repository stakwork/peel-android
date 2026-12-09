package com.sphinx.peel.engine

import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class LinkedTribeCacheTest {
    private val key = "0220788a5e7bde55db81956010a8251b3a0e3cd120fab82fdc15ea693b68b020d0"
    private val host = "tribes.v2.sphinx.chat"

    private fun sampleInfo(deleted: Boolean = false) = TribeInfo(
        pubkey = key,
        name = "Builders",
        img = "https://example.com/tribe.png",
        pricePerMessageMsat = 3_000,
        escrowMsat = 0,
        description = "Building things",
        priceToJoinMsat = 1_000,
        deleted = deleted,
    )

    @Test
    fun `fetches only from the account's own tribes host and caches the result`() = runBlocking {
        var calls = 0
        val cache = LinkedTribeCache(
            ownHost = { host },
            fetch = { _, _ -> calls++; sampleInfo() },
        )
        val link = TribeLinks.Named(key, host)
        cache.load(link)
        cache.load(link)
        assertEquals(1, calls)
        assertEquals(LinkedTribe.Loaded(sampleInfo()), cache[link])
    }

    @Test
    fun `marks links to another tribes host as Elsewhere without fetching`() = runBlocking {
        var calls = 0
        val cache = LinkedTribeCache(
            ownHost = { host },
            fetch = { _, _ -> calls++; sampleInfo() },
        )
        val other = TribeLinks.Named(key, "other.tribes.example")
        cache.load(other)
        assertEquals(0, calls)
        assertEquals(LinkedTribe.Elsewhere, cache[other])
    }

    @Test
    fun `marks deleted tribes as Deleted and allows retry after failure`() = runBlocking {
        var fail = true
        val cache = LinkedTribeCache(
            ownHost = { host },
            fetch = { _, _ -> if (fail) throw RuntimeException("offline") else sampleInfo(deleted = true) },
        )
        val link = TribeLinks.Named(key, host)
        cache.load(link)
        assertTrue(cache[link] is LinkedTribe.Failed)
        fail = false
        cache.load(link, again = false)
        assertTrue(cache[link] is LinkedTribe.Failed)
        cache.load(link, again = true)
        assertEquals(LinkedTribe.Deleted, cache[link])
    }
}
