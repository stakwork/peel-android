package com.sphinx.peel.engine

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

class KeptAppsTest {
    private val boxA = "https://peel.stakwork.ai"
    private val boxB = "https://other.stakwork.ai"

    private fun boxPage(box: String, app: String, title: String = app): OrgPageRequest =
        OrgPageRequest(
            url = "$box/?app=$app&solo=1",
            token = "tok",
            peer = "box:$box",
            workspace = BoxLink.shortName(box),
            title = title,
        )

    private fun publicLink(url: String): PublicAppLink = PublicAppLink.of(url)!!

    @Test fun keyDerivationMatchesBoxAndPublicApps() {
        val canvas = WorkspaceApp(peer = null, name = "stadeum/canvas", title = "Infinite Canvas", box = boxA)
        val fromApp = KeptAppKey.of(canvas)!!
        assertEquals(KeptAppKey.Box(boxA, "stadeum/canvas"), fromApp)
        assertEquals(canvas.id, fromApp.owner)

        val encodedPage = OrgPageRequest(
            url = "$boxA/?app=stadeum%2Fcanvas&solo=1",
            token = "tok",
            peer = "box:$boxA",
            workspace = "peel",
            title = "Infinite Canvas",
        )
        assertEquals(fromApp, KeptAppKey.of(encodedPage))

        val mountedBox = "https://swarm.example:3355/lab"
        val mountedApp = WorkspaceApp(peer = null, name = "stadeum/canvas", title = "Infinite Canvas", box = mountedBox)
        val mountedPage = OrgPageRequest(
            url = "$mountedBox/?app=stadeum%2Fcanvas&solo=1",
            token = "tok",
            peer = "box:$mountedBox",
            workspace = "swarm",
            title = "Infinite Canvas",
        )
        assertEquals(KeptAppKey.of(mountedApp), KeptAppKey.of(mountedPage))

        val link = publicLink("https://worker.example/?app=strut%2Fworker&solo=1&public=1")
        assertEquals(KeptAppKey.Public(link.url), KeptAppKey.of(link))
    }

    @Test fun hideKeepsPageAliveAndShowRestoresIt() {
        val store = KeptAppStore(limit = 3)
        val page = boxPage(boxA, "canvas", "Infinite Canvas")
        val key = KeptAppKey.Box(boxA, "canvas")

        store.open(key, page, "Infinite Canvas")
        assertEquals(key, store.activeKey)
        assertSame(page, store.activeEntry?.page)

        store.hide()
        assertNull(store.activeKey)
        assertEquals(1, store.entries.size)

        assertTrue(store.show(key))
        assertEquals(key, store.activeKey)
        assertSame(page, store.activeEntry?.page)
    }

    @Test fun lruEvictionKeepsInsertionOrderStableAndDropsLeastRecentlyUsed() {
        val store = KeptAppStore(limit = 2)
        val keyA = KeptAppKey.Box(boxA, "a")
        val keyB = KeptAppKey.Box(boxA, "b")
        val keyC = KeptAppKey.Box(boxA, "c")
        val pageA = boxPage(boxA, "a")
        val pageB = boxPage(boxA, "b")
        val pageC = boxPage(boxA, "c")

        store.open(keyA, pageA, "A")
        store.open(keyB, pageB, "B")
        // Touch A so B becomes least recently used; insertion order [A, B] stays stable.
        assertTrue(store.show(keyA))
        assertEquals(listOf(keyA, keyB), store.entries.map { it.key })

        // Opening C evicts B (LRU), keeping A and C.
        store.open(keyC, pageC, "C")
        assertEquals(listOf(keyA, keyC), store.entries.map { it.key })
        assertFalse(store.show(keyB))
        assertTrue(store.show(keyA))
        assertSame(pageA, store.activeEntry?.page)
    }

    @Test fun failedPageIsEvictedOnHideOrReopenSoItReloadsFresh() {
        val store = KeptAppStore(limit = 3)
        val key = KeptAppKey.Box(boxA, "canvas")
        val first = boxPage(boxA, "canvas")

        store.open(key, first, "Canvas")
        store.setFailed(key, true)
        store.hide()
        assertTrue(store.entries.isEmpty())
        assertFalse(store.show(key))

        val second = boxPage(boxA, "canvas")
        store.open(key, second, "Canvas")
        store.setFailed(key, true)
        assertFalse(store.show(key))
        assertTrue(store.entries.isEmpty())
    }

    @Test fun unlinkingBoxUnlistingAppAndRemovingPublicAppEvictOnlyMatchingPages() {
        val store = KeptAppStore(limit = 3)
        val keyA = KeptAppKey.Box(boxA, "canvas")
        val keyB = KeptAppKey.Box(boxB, "notes")
        val pubLink = publicLink("https://worker.example/?app=tasks")
        val keyPub = KeptAppKey.of(pubLink)

        store.open(keyA, boxPage(boxA, "canvas"), "Canvas")
        store.open(keyB, boxPage(boxB, "notes"), "Notes")
        store.open(keyPub, PublicPage(pubLink), "Tasks")

        // Unlinking boxB drops only keyB; keyA and keyPub stay.
        store.evictUnlinkedBoxes { it.peer == "box:$boxA" }
        assertEquals(listOf(keyA, keyPub), store.entries.map { it.key })

        // Removing keyA from the listed apps drops only keyA; keyPub stays.
        store.evictUnlistedBoxApps(emptySet())
        assertEquals(listOf(keyPub), store.entries.map { it.key })

        // Removing the public app drops keyPub and clears activeKey.
        store.evictPublic(pubLink)
        assertTrue(store.entries.isEmpty())
        assertNull(store.activeKey)
    }
}
