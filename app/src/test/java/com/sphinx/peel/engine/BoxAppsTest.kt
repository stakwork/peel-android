package com.sphinx.peel.engine

import java.io.IOException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/// A linked box's apps in Apps (docs/phases/59-box-apps.md; stakwork/peel's docs/box-apps.md, work item 2): each box's `GET /apps`
/// read as its member ([BoxesModel.readApps], [BoxesModel.asMember]), every app but the libraries kept, pinned as a tab or not, keyed
/// apart from any workspace's, a refused token renewed once, a box that doesn't answer keeping what it listed, and a box forgotten or
/// let go taking its apps at once. Against stand-in struts ([FakeBox]) on this device's own address, as `BoxesTest` does.
@RunWith(RobolectricTestRunner::class)
class BoxAppsTest {
    private val base = "http://127.0.0.1:3400"
    private val other = "http://127.0.0.1:3401/lab"

    /// What a box lists to its member: the assistant, a pinned app, one not pinned, the library strut leaves out, a name strut would
    /// not give, and one with no name.
    private val listed = """{"apps":[
        {"name":"strut/jamie","title":"Jamie","pinned":true},
        {"name":"canvas","title":"Infinite Canvas","description":"draw\nanything","pinned":true,"activeVersion":"v3"},
        {"name":"acme/board","title":"Board"},
        {"name":"strut/views","title":"Views"},
        {"name":"../bad","title":"Bad"},
        {"title":"nameless"}]}"""

    private fun model(boxes: Map<String, FakeBox>): BoxesModel =
        BoxesModel(
            clientFor = { url -> BoxClient(url, boxes[url] ?: error("no box at $url")) },
            dispatcher = Dispatchers.Unconfined,
            now = { BoxFixture.now },
            sleep = { awaitCancellation() },
            allowsLoopback = true,
        ).apply { sign = { VisitorSignature("02ab", "1f") } }

    /// A stand-in strut: [apps] answers `GET /apps` by its bearer; a renewal's challenge is for 127.0.0.1 and [token] answers it.
    private fun strut(
        apps: (bearer: String?) -> BoxResponse = { BoxResponse(200, listed) },
        token: () -> BoxResponse = { BoxResponse(200, BoxFixture.answer(token = "strut-person.renewed")) },
    ) = FakeBox { _, url, _, bearer ->
        when {
            url.endsWith("/people/challenge") ->
                BoxResponse(200, """{"challenge":"${BoxFixture.challenge("127.0.0.1", actor = null, name = null, exp = BoxFixture.LATER)}","exp":1}""")
            url.endsWith("/people/token") -> token()
            url.endsWith("/apps") -> apps(bearer)
            else -> BoxResponse(404, """{"error":"not here"}""")
        }
    }

    private fun opened(model: BoxesModel, vararg urls: String): BoxesModel = model.apply {
        open(MemoryBoxStore().also { BoxLink.write(urls.map { BoxFixture.box(it) }, it) })
    }

    private fun names(model: BoxesModel) = model.apps.map { it.name }

    /// Read with the member's token as the bearer, at `GET <box>/apps` and nothing more (no `?pinned=1`: strut reads no query there);
    /// every app the box's own member page lists is kept, pinned or not, but the library and the names strut would not give.
    @Test fun `a box's apps are read as its member, libraries left out, unpinned kept`() = runBlocking {
        val box = strut()
        val model = opened(model(mapOf(base to box)), base)
        model.readApps()
        assertEquals(listOf("strut/jamie", "canvas", "acme/board"), names(model))
        val call = box.calls.single()
        assertEquals("GET" to "$base/apps", call.method to call.url)
        assertEquals(model.links.single().token, call.bearer)
        assertTrue(model.apps.all { it.box == base && it.peer == null && !it.isOwn && !it.refreshing })
        val canvas = model.apps.first { it.name == "canvas" }
        assertEquals("Infinite Canvas", canvas.title)
        assertEquals("draw anything", canvas.about)
        assertEquals("v3", canvas.version)
        assertEquals("127.0.0.1", canvas.source)
        assertTrue(model.unreadApps.isEmpty())
        assertFalse(model.readingApps)
        // Nothing to share: a box's app has no Hive page.
        assertNull(canvas.shareLink())
    }

    /// A box's app's key is `box:<box url>#<name>`: never a workspace's (`@<peer>/<name>`), the person's own (`<name>`) or another
    /// box's, whatever the names. The same app on Hive and on a box is listed twice, each under its own source; nothing is kept of a
    /// box's app to show at launch.
    @Test fun `a box's app's key is never a workspace's`() {
        val onBox = WorkspaceApp(null, "canvas", "Infinite Canvas", box = "https://peel.stakwork.ai")
        val onHive = WorkspaceApp("hive", "canvas", "Infinite Canvas")
        val own = WorkspaceApp(null, "canvas", "Infinite Canvas")
        val onAnother = WorkspaceApp(null, "canvas", "Infinite Canvas", box = "https://peel.stakwork.ai/lab")
        assertEquals("box:https://peel.stakwork.ai#canvas", onBox.id)
        assertEquals(4, listOf(onBox, onHive, own, onAnother).map { it.id }.toSet().size)
        assertTrue(WorkspaceApp.isBoxKey(onBox.id))
        assertFalse(WorkspaceApp.isBoxKey(onHive.id))
        assertFalse(WorkspaceApp.isBoxKey(own.id))
        assertTrue(own.isOwn)
        assertFalse(onHive.isOwn)
        assertFalse(onBox.isOwn)
        // The box's short name, no `@`; Hive's stays `@hive`.
        assertEquals("peel", onBox.source)
        assertEquals("@hive", onHive.source)
        assertEquals(listOf(onHive, onBox), AppsListing.apps(listOf(onHive), listOf(onBox)))
        // A pin of a box's app keeps no record: it shows once the box answers.
        assertNull(PinnedAppRecord.of(onBox))
        assertEquals(emptyList<PinnedAppRecord>(), PinnedAppRecord.following(listOf(onBox.id), emptyList(), listOf(onHive, onBox)))
        // A workspace app with a name like a box key's still has a workspace's key.
        assertNotEquals(onBox.id, WorkspaceApp("hive", "box", "Box").id)
    }

    /// A token the box refuses (401) is renewed once and the list read again with the new one.
    @Test fun `a 401 is renewed once and read again`() = runBlocking {
        val box = strut(apps = { bearer -> if (bearer == "strut-person.renewed") BoxResponse(200, listed) else BoxResponse(401, """{"error":"expired"}""") })
        val model = opened(model(mapOf(base to box)), base)
        model.readApps()
        assertEquals(listOf("strut/jamie", "canvas", "acme/board"), names(model))
        assertEquals("strut-person.renewed", model.links.single().token)
        assertEquals(1, box.calls.count { it.url.endsWith("/people/token") })
        assertEquals(listOf(BoxFixture.box(base).token, "strut-person.renewed"), box.calls.filter { it.url.endsWith("/apps") }.map { it.bearer })
        assertTrue(model.unreadApps.isEmpty())
        assertNull(model.notice)
    }

    /// A box that refuses even a renewed token is let go and said once, as one whose renewal says the link is gone; its apps go.
    @Test fun `a box that refuses a renewed token, or whose link is gone, is let go with its apps`() = runBlocking {
        val refusing = strut(apps = { BoxResponse(401, "{}") })
        val model = opened(model(mapOf(base to refusing)), base)
        model.readApps()
        assertTrue(model.links.isEmpty())
        assertTrue(model.apps.isEmpty())
        assertTrue(model.unreadApps.isEmpty())
        assertTrue(model.notice!!.contains("removed Peel's link"))
        assertEquals(2, refusing.calls.count { it.url.endsWith("/apps") })

        var linked = true
        val unlinking = strut(
            apps = { bearer -> if (linked || bearer == "strut-person.renewed") BoxResponse(200, listed) else BoxResponse(401, "{}") },
            token = { BoxResponse(403, """{"error":"not_linked: gone"}""") },
        )
        val again = opened(model(mapOf(base to unlinking)), base)
        again.readApps()
        assertEquals(3, again.apps.size)
        linked = false
        again.readApps()
        assertTrue(again.links.isEmpty())
        assertTrue(again.apps.isEmpty())
        assertTrue(again.notice!!.contains("removed Peel's link"))
    }

    /// A box that doesn't answer (no network, a 5xx) keeps what it listed this session and is named ("Couldn't read … just now"); one
    /// that refuses otherwise (403, 404) lists none for it, as a workspace that lost access. Another box still answers beside it.
    @Test fun `a box that does not answer keeps what it listed`() = runBlocking {
        var answer: () -> BoxResponse = { BoxResponse(200, listed) }
        val box = strut(apps = { answer() })
        val beside = strut(apps = { BoxResponse(200, """{"apps":[{"name":"wiki","title":"Wiki"}]}""") })
        val model = opened(model(mapOf(base to box, other to beside)), base, other)
        model.readApps()
        assertEquals(listOf("strut/jamie", "canvas", "acme/board", "wiki"), names(model))

        answer = { throw IOException("timed out") }
        model.readApps()
        assertEquals(listOf("strut/jamie", "canvas", "acme/board", "wiki"), names(model))
        assertEquals(listOf(base), model.unreadApps.map { it.url })
        // Named beside the workspaces that didn't answer, by its short name.
        assertEquals(listOf("Hive", "127.0.0.1"), AppsOpenDecision.unreadNames(listOf("hive"), listOf(StadeumPeer("hive", "https://hive.example.com", "t", "Hive")), model.unreadApps))
        assertEquals("Couldn't read 127.0.0.1 just now. Pull to try again.", AppsOpenDecision.unreadNote(AppsOpenDecision.unreadNames(emptyList(), emptyList(), model.unreadApps)))

        answer = { BoxResponse(503, "{}") }
        model.readApps()
        assertEquals(4, model.apps.size)
        assertEquals(listOf(base), model.unreadApps.map { it.url })

        answer = { BoxResponse(403, """{"error":"forbidden"}""") }
        model.readApps()
        assertEquals(listOf("wiki"), names(model))
        assertEquals(listOf(base), model.unreadApps.map { it.url })
        assertEquals(2, model.links.size)

        answer = { BoxResponse(200, listed) }
        model.readApps()
        assertEquals(4, model.apps.size)
        assertTrue(model.unreadApps.isEmpty())
    }

    /// A box forgotten takes its apps at once, before any read; closing (a lock) and the account forgotten take them all.
    @Test fun `a forgotten box's apps go at once`() = runBlocking {
        val model = opened(model(mapOf(base to strut(), other to strut(apps = { throw IOException("down") }))), base, other)
        model.readApps()
        assertEquals(3, model.apps.size)
        assertEquals(listOf(other), model.unreadApps.map { it.url })
        model.forget(model.links.first { it.url == base })
        assertTrue(model.apps.isEmpty())
        model.forget(model.links.single())
        assertTrue(model.unreadApps.isEmpty())

        val locked = opened(model(mapOf(base to strut())), base)
        locked.readApps()
        assertEquals(3, locked.apps.size)
        locked.close()
        assertTrue(locked.apps.isEmpty())

        val gone = opened(model(mapOf(base to strut())), base)
        gone.readApps()
        gone.forgetAll()
        assertTrue(gone.apps.isEmpty())
        // No box linked: a read asks nothing and lists nothing.
        gone.readApps()
        assertTrue(gone.apps.isEmpty())
    }

    /// A tap on a box's app opens that app alone on its box's own strut UI (`?app=<name>&solo=1`, under its mount), as its member: the
    /// token checked first and renewed once on a 401, the first request's bearer, never in the address. It never goes through
    /// `Stadeum.openings`; an app of a box no longer linked opens nothing and asks nothing.
    @Test fun `a box's app opens alone on its box as its member`() = runBlocking {
        val box = strut(apps = { bearer -> if (bearer == "strut-person.renewed") BoxResponse(200, listed) else BoxResponse(401, "{}") })
        val model = opened(model(mapOf(other to box)), other)
        model.readApps()
        val board = model.apps.first { it.name == "acme/board" }

        var asked = false
        val tap = AppsOpenDecision.tap(board) { asked = true; Openings(emptyList(), false) }
        assertEquals(AppsOpenDecision.Tap.OnBox(board), tap)
        assertFalse(asked)

        val page = model.page(board)!!
        assertEquals("$other/?app=acme%2Fboard&solo=1", page.url)
        assertEquals(mapOf("Authorization" to "Bearer strut-person.renewed"), page.request.headers)
        assertEquals("Board", page.title)
        assertEquals("box:$other", page.peer)
        assertTrue(model.shows(page))
        assertFalse(page.url.contains("strut-person"))

        val calls = box.calls.size
        assertNull(model.page(board.copy(box = "http://127.0.0.1:3401")))
        assertNull(model.page(board.copy(box = null)))
        assertEquals(calls, box.calls.size)
        model.forget(model.links.single())
        assertFalse(model.shows(page))
    }
}
