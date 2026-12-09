package com.sphinx.peel.engine

import java.io.IOException
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class WorkspaceAppsTest {
    private val box = "https://strut.one.example.com"
    private val answer = """{"apps":[
        {"name":"b-app","title":"Beta 10","description":"does\nthings","pinned":true,"activeVersion":"v2"},
        {"name":"a-app","pinned":true},
        {"name":"hidden","title":"Hidden","pinned":false},
        {"name":"../bad","pinned":true},
        {"name":"beta2","title":"Beta 2","pinned":true},
        {"title":"nameless","pinned":true}]}"""

    @Test
    fun `a box's listing keeps every app with a valid name but the libraries`() {
        val apps = WorkspaceApp.boxListing(answer, box)
        assertEquals(listOf("b-app", "a-app", "hidden", "beta2"), apps.map { it.name })
        assertEquals("a-app", apps[1].title)
        assertEquals("does things", apps[0].about)
        assertEquals("v2", apps[0].version)
        assertEquals("box:$box#b-app", apps[0].id)
        assertTrue(WorkspaceApp.boxListing("""{"apps":[{"name":"strut/views"}]}""", box).isEmpty())
    }

    @Test
    fun `byTitle sorts A-Z with numbers in order and ties by id`() {
        val apps = WorkspaceApp.byTitle(WorkspaceApp.boxListing(answer, box))
        assertEquals(listOf("a-app", "Beta 2", "Beta 10", "Hidden"), apps.map { it.title })
        val same = listOf(WorkspaceApp("z", "x", "T"), WorkspaceApp("a", "x", "T"))
        assertEquals(listOf("a", "z"), WorkspaceApp.byTitle(same).map { it.peer })
    }

    @Test
    fun `sources and filter`() {
        val other = "https://strut.zero.example.com"
        val apps = WorkspaceApp.boxListing(answer, box) + WorkspaceApp.boxListing("""{"apps":[{"name":"q"}]}""", other)
        assertEquals(listOf(BoxLink.shortName(box), BoxLink.shortName(other)).sorted(), WorkspaceApp.sources(apps))
        assertEquals(listOf("q"), WorkspaceApp.filter(apps, "", BoxLink.shortName(other)).map { it.name })
        assertEquals(listOf("b-app"), WorkspaceApp.filter(apps, "THINGS", null).map { it.name })
    }
}

/// A server's apps that could not be read ([AppsReadException], [PeerRead]): only a refusal of access drops what it listed.
class AppsReadTest {
    @Test
    fun `only a refusal of access is lost access`() {
        assertTrue(listOf(401, 403, 404).all { AppsReadException(it).lostAccess })
        assertFalse(listOf(null, 408, 429, 500, 502).any { AppsReadException(it).lostAccess })
        assertEquals(PeerRead.Failed(null), PeerRead.failed(IOException("down")))
        assertEquals(PeerRead.Failed(403), PeerRead.failed(AppsReadException(403)))
    }
}
