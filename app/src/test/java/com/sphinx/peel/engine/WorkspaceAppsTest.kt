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
    private val answer = """{"apps":[
        {"name":"b-app","title":"Beta 10","description":"does\nthings","pinned":true,"activeVersion":"v2"},
        {"name":"a-app","pinned":true},
        {"name":"hidden","title":"Hidden","pinned":false},
        {"name":"../bad","pinned":true},
        {"name":"beta2","title":"Beta 2","pinned":true},
        {"title":"nameless","pinned":true}]}"""

    @Test
    fun `listing keeps only pinned apps with valid names`() {
        val apps = WorkspaceApp.listing(answer, "w1")
        assertEquals(listOf("b-app", "a-app", "beta2"), apps.map { it.name })
        assertEquals("a-app", apps[1].title)
        assertEquals("does things", apps[0].about)
        assertEquals("v2", apps[0].version)
        assertEquals("@w1/b-app", apps[0].id)
    }

    @Test
    fun `byTitle sorts A-Z with numbers in order and ties by id`() {
        val apps = WorkspaceApp.byTitle(WorkspaceApp.listing(answer, "w1"))
        assertEquals(listOf("a-app", "Beta 2", "Beta 10").map { it }, apps.map { it.title })
        val same = listOf(WorkspaceApp("z", "x", "T"), WorkspaceApp("a", "x", "T"))
        assertEquals(listOf("a", "z"), WorkspaceApp.byTitle(same).map { it.peer })
    }

    @Test
    fun `sources and filter`() {
        val apps = WorkspaceApp.listing(answer, "w1") + WorkspaceApp.listing("""{"apps":[{"name":"q","pinned":true}]}""", "w0")
        assertEquals(listOf("@w0", "@w1"), WorkspaceApp.sources(apps))
        assertEquals(listOf("q"), WorkspaceApp.filter(apps, "", "@w0").map { it.name })
        assertEquals(listOf("b-app"), WorkspaceApp.filter(apps, "THINGS", null).map { it.name })
        assertEquals(4, WorkspaceApp.filter(apps, "@w", null).size)
    }
}

@RunWith(RobolectricTestRunner::class)
class AppsReadTest {
    @Test
    fun `only a refusal of access is lost access`() {
        assertTrue(listOf(401, 403, 404).all { AppsReadException(it).lostAccess })
        assertFalse(listOf(null, 408, 429, 500, 502).any { AppsReadException(it).lostAccess })
        assertEquals(PeerRead.Failed(null), PeerRead.failed(IOException("down")))
        assertEquals(PeerRead.Failed(403), PeerRead.failed(AppsReadException(403)))
    }
}
