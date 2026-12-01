package com.sphinx.peel.engine

import org.junit.Assert.assertEquals
import org.junit.Test

class AppsListingTest {
    private fun ws(name: String, peer: String? = "w1") = WorkspaceApp(peer, name, name.replaceFirstChar { it.uppercase() })
    private fun link(url: String) = PublicAppLink.of(url)!!
    private val tasks = OpenedApp(link("https://acme.example.com/?app=strut%2Fworker&public=1"), 3, "Acme Tasks")
    private val board = OpenedApp(link("https://board.example.com/?app=board&public=1"), 2)
    private val second = OpenedApp(link("https://acme.example.com/?app=shop&public=1"), 1)
    private val opened = listOf(tasks, board, second)
    private val workspace = listOf(ws("zeta"), ws("alpha"))

    @Test fun workspaceAppsFirstThenOpenedLastOpenedFirst() {
        val rows = AppsListing.merged(workspace, opened, "", null)
        assertEquals(
            listOf(AppsListing.Row.Workspace(workspace[1]), AppsListing.Row.Workspace(workspace[0])) + opened.map { AppsListing.Row.Opened(it) },
            rows,
        )
    }

    @Test fun sourcesIncludeEachHostOnce() {
        assertEquals(listOf("@w1", "acme.example.com", "board.example.com"), AppsListing.sources(workspace, opened))
        assertEquals(listOf("acme.example.com", "board.example.com"), AppsListing.sources(emptyList(), opened))
    }

    @Test fun filterByHost() {
        assertEquals(listOf(tasks, second).map { AppsListing.Row.Opened(it) }, AppsListing.merged(workspace, opened, "", "acme.example.com"))
        assertEquals(workspace.sortedBy { it.title }.map { AppsListing.Row.Workspace(it) }, AppsListing.merged(workspace, opened, "", "@w1"))
    }

    private fun onBox(name: String, box: String) = WorkspaceApp(null, name, name.replaceFirstChar { it.uppercase() }, box = box)
    private val peel = "https://peel.stakwork.ai"
    private val alpha = "https://strut.alpha.example.com/lab"

    /// docs/phases/59-box-apps.md: the workspaces' apps A–Z as before, then each box's, boxes A–Z by short name, each box's apps A–Z;
    /// the same app on Hive and on a box listed twice. Only boxes' apps are taken from the boxes' list.
    @Test fun boxesAfterWorkspacesEachBoxAToZ() {
        val boxes = listOf(onBox("canvas", peel), onBox("zebra", alpha), onBox("canvas", alpha), onBox("board", peel))
        val listed = AppsListing.apps(listOf(ws("canvas", "hive"), ws("alpha")), boxes + ws("stray", "w9"))
        assertEquals(
            listOf("@w1/alpha", "@hive/canvas", "box:$alpha#canvas", "box:$alpha#zebra", "box:$peel#board", "box:$peel#canvas"),
            listed.map { it.id },
        )
        assertEquals(listOf("@hive", "@w1", "alpha", "peel"), WorkspaceApp.sources(listed))
        assertEquals(listOf("@hive", "@w1", "alpha", "peel", "acme.example.com", "board.example.com"), AppsListing.sources(listed, opened))
        assertEquals(listOf("box:$peel#board", "box:$peel#canvas"), AppsListing.merged(listed, emptyList(), "", "peel").map { (it as AppsListing.Row.Workspace).app.id })
        // A search finds a box's apps by its name too.
        assertEquals(2, AppsListing.merged(listed, emptyList(), "peel", null).size)
        assertEquals(listed.map { AppsListing.Row.Workspace(it) } + opened.map { AppsListing.Row.Opened(it) }, AppsListing.merged(listed, opened, "", null))
    }

    /// Each app shows its source once the apps come from more than one place: one workspace and one box are two.
    @Test fun severalSources() {
        assertEquals(false, AppsListing.several(listOf(ws("a"), ws("b"))))
        assertEquals(false, AppsListing.several(listOf(onBox("a", peel), onBox("b", peel))))
        assertEquals(true, AppsListing.several(listOf(ws("a"), onBox("a", peel))))
        assertEquals(true, AppsListing.several(listOf(onBox("a", alpha), onBox("a", peel))))
        assertEquals("peel · v3", onBox("canvas", peel).copy(version = "v3").caption(true))
        assertEquals("@w1", ws("a").caption(true))
    }

    @Test fun queryMatchesBoth() {
        assertEquals(listOf(AppsListing.Row.Workspace(workspace[1])), AppsListing.merged(workspace, opened, "alph", null))
        assertEquals(listOf(AppsListing.Row.Opened(board)), AppsListing.merged(workspace, opened, "board", null))
        assertEquals(listOf(AppsListing.Row.Opened(tasks)), AppsListing.merged(workspace, opened, "Acme Tasks", null))
    }
}
