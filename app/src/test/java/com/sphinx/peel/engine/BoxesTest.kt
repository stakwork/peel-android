package com.sphinx.peel.engine

import com.sphinx.peel.ui.page.PublicPageRouter
import java.time.Instant
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/// The strut boxes of the open account ([BoxesModel]; iOS `BoxesTests`, PR #574): a link signed only on the person's yes and kept,
/// renewed when due, let go when its member removed it, and a refused token renewed once before a box opens. Each against a
/// stand-in strut ([FakeBox]) on this device's own address, as a debug build may link one.
@RunWith(RobolectricTestRunner::class)
class BoxesTest {
    private var signs = 0

    /// A model whose account signs as `02ab`, counting its signatures; the boxes' answers by address from [boxes].
    private fun model(boxes: Map<String, FakeBox>, now: Instant = BoxFixture.now): BoxesModel =
        BoxesModel(
            clientFor = { url -> BoxClient(url, boxes[url] ?: error("no box at $url")) },
            dispatcher = Dispatchers.Unconfined,
            now = { now },
            sleep = { awaitCancellation() },
            allowsLoopback = true,
        ).apply {
            sign = { signs++; VisitorSignature("02ab", "1f") }
            accountName = { "Ada on Sphinx" }
        }

    /// A stand-in strut: a renewal's challenge for 127.0.0.1, [token]'s answer to `POST /people/token`, [apps]' to `GET /apps`,
    /// [link]'s to `POST /people/link`, and [photo]'s to `PUT /people/photo`.
    private fun strut(
        token: (bearer: String?) -> BoxResponse = { BoxResponse(200, BoxFixture.answer(token = "strut-person.renewed")) },
        apps: (bearer: String?) -> BoxResponse = { BoxResponse(200, """{"apps":[]}""") },
        link: () -> BoxResponse = { BoxResponse(200, BoxFixture.answer()) },
        photo: (json: String?, bearer: String?) -> BoxResponse = { _, _ -> BoxResponse(404, """{"error":"not here"}""") },
    ) = FakeBox { method, url, json, bearer ->
        when {
            url.endsWith("/people/challenge") ->
                BoxResponse(200, """{"challenge":"${BoxFixture.challenge("127.0.0.1", actor = null, name = null, exp = BoxFixture.LATER)}","exp":1}""")
            url.endsWith("/people/token") -> token(bearer)
            url.endsWith("/people/link") && method == "POST" -> link()
            url.endsWith("/people/photo") && method == "PUT" -> photo(json, bearer)
            url.endsWith("/apps") -> apps(bearer)
            else -> BoxResponse(404, """{"error":"not here"}""")
        }
    }

    private fun offer(box: String = "http://127.0.0.1:3400", host: String = "127.0.0.1") =
        BoxLinkOffer.of(box, BoxFixture.challenge(host, exp = BoxFixture.LATER))!!

    private fun tokens(store: MemoryBoxStore) = BoxLink.read(store).map { it.token }

    /// No signs nothing and asks nothing; yes signs once, posts the link with the account's name, and keeps the box the answer names.
    @Test fun `a box is linked only on the yes`() {
        val box = strut()
        val store = MemoryBoxStore()
        val model = model(mapOf("http://127.0.0.1:3400" to box))
        model.open(store)
        val offer = offer()
        model.take(offer)
        assertEquals(offer, model.asking)
        model.decline()
        assertNull(model.asking)
        assertNull(model.accept())
        assertEquals(0, signs)
        assertTrue(box.calls.isEmpty())

        model.take(offer)
        val job = model.accept()
        assertNotNull(job)
        runBlocking { job!!.join() }
        assertNull(model.asking)
        assertNull(model.linking)
        assertNull(model.problem)
        assertEquals(1, signs)
        assertEquals("Ada on Sphinx", JSONObject(box.calls.single().json!!).getString("name"))
        assertEquals(listOf("ada-3f9a"), model.links.map { it.actor })
        assertEquals(offer.box, model.links.single().url)
        assertEquals(model.links.map { it.token }, tokens(store))
    }

    /// Linking the same box again (as another member) replaces the kept one; another box is kept beside it.
    @Test fun `one link per box address`() {
        var name = "Ada Lovelace"
        val first = strut(link = { BoxResponse(200, BoxFixture.answer(name = name, token = "strut-person.$name".replace(' ', '-'))) })
        val second = FakeBox { _, _, _, _ -> BoxResponse(200, BoxFixture.answer(token = "strut-person.two")) }
        val store = MemoryBoxStore()
        val model = model(mapOf("http://127.0.0.1:3400" to first, "http://127.0.0.1:3401" to second))
        model.open(store)
        model.take(offer()); model.accept()
        name = "Grace Hopper"
        model.take(offer()); model.accept()
        model.take(offer("http://127.0.0.1:3401")); model.accept()
        assertEquals(listOf("Grace Hopper", "Ada Lovelace"), model.links.map { it.name })
        assertEquals(listOf("strut-person.Grace-Hopper", "strut-person.two"), tokens(store))
    }

    /// What the account kept that cannot be read is never written over: a link is refused rather than kept in place of every box
    /// there, and Forget changes nothing (iOS's review found a failed read later erasing the kept boxes).
    @Test fun `boxes that cannot be read are never written over`() {
        val box = strut()
        val store = MemoryBoxStore("not what Peel keeps")
        val model = model(mapOf("http://127.0.0.1:3400" to box))
        model.open(store)
        assertTrue(model.links.isEmpty())
        assertNotNull(model.problem)
        model.take(offer())
        assertNull(model.accept())
        assertTrue(model.problem!!.contains("couldn't read"))
        assertEquals(0, signs)
        assertTrue(box.calls.isEmpty())
        model.forget(BoxFixture.box("http://127.0.0.1:3400"))
        assertEquals("not what Peel keeps", store.text)
        assertTrue(model.problem!!.contains("couldn't read"))
        // Read again (the account opened again) and now readable: kept as it is.
        store.text = null
        model.open(store)
        assertNull(model.problem)
    }

    /// A link Peel will not sign is said, and never asked.
    @Test fun `a link for another host is never asked`() {
        val model = model(emptyMap())
        model.open(MemoryBoxStore())
        model.take(BoxLinkOffer.of("https://box.example.com", BoxFixture.challenge("evil.example.com", exp = BoxFixture.LATER))!!)
        assertNull(model.asking)
        assertTrue(model.problem!!.contains("evil.example.com"))
        // A link that is no box's link at all: said, nothing asked.
        model.takeBroken()
        assertNull(model.asking)
        assertEquals(BoxLinkOffer.BROKEN, model.problem)
    }

    /// A link opened while Peel was locked waits for its yes across the lock, and is linked once the account opens; a yes with no
    /// account open signs nothing.
    @Test fun `a link opened while locked waits for the account`() {
        val box = strut()
        val model = model(mapOf("http://127.0.0.1:3400" to box))
        model.take(offer())
        model.close()
        assertNotNull(model.asking)
        val noAccount = model(emptyMap())
        noAccount.take(offer())
        assertNull(noAccount.accept())
        assertTrue(noAccount.problem!!.contains("Unlock Peel"))
        assertTrue(box.calls.isEmpty())

        val store = MemoryBoxStore()
        model.open(store)
        assertNotNull(model.asking)
        model.accept()
        assertEquals(1, model.links.size)
        assertEquals(1, tokens(store).size)
    }

    /// As the account opens, a box due is renewed and kept with its new token; one whose member removed the link there
    /// (`403 not_linked`) is let go and said, and gone from what is kept.
    @Test fun `a due box is renewed and an unlinked one let go`() {
        val renews = strut()
        val unlinked = strut(token = { BoxResponse(403, """{"error":"not_linked: sphinx:02ab is not linked"}""") })
        val store = MemoryBoxStore()
        val dayAgo = BoxFixture.now.minusSeconds(90_000)
        BoxLink.write(
            listOf(BoxFixture.box("http://127.0.0.1:3400", renewedAt = dayAgo), BoxFixture.box("http://127.0.0.1:3401", renewedAt = dayAgo)), store,
        )
        val model = model(mapOf("http://127.0.0.1:3400" to renews, "http://127.0.0.1:3401" to unlinked))
        model.open(store)
        assertEquals(listOf("http://127.0.0.1:3400"), model.links.map { it.url })
        assertEquals("strut-person.renewed", model.links.single().token)
        assertTrue(model.notice!!.contains("removed Peel's link"))
        assertEquals(listOf("strut-person.renewed"), tokens(store))
        assertEquals(2, signs)
    }

    /// A box not yet due is left alone; one whose renewal fails is said and kept, to be tried again.
    @Test fun `a failed renewal is said and the box kept`() {
        val down = strut(token = { BoxResponse(502, "") })
        val fresh = strut()
        val store = MemoryBoxStore()
        BoxLink.write(
            listOf(
                BoxFixture.box("http://127.0.0.1:3400", renewedAt = BoxFixture.now.minusSeconds(90_000)),
                BoxFixture.box("http://127.0.0.1:3401"),
            ),
            store,
        )
        val model = model(mapOf("http://127.0.0.1:3400" to down, "http://127.0.0.1:3401" to fresh))
        model.open(store)
        assertEquals(2, model.links.size)
        assertTrue(model.problem!!.startsWith("Could not renew Peel's link to 127.0.0.1."))
        assertTrue(fresh.calls.isEmpty())
    }

    /// A box that refuses the token kept (401) is renewed once and opens with the new one, as the first request's bearer; one whose
    /// renewal says the link is gone does not open and is let go, and its page is no longer kept open.
    @Test fun `a refused token is renewed once before the box opens`() = runBlocking {
        var linked = true
        val box = strut(
            token = { if (linked) BoxResponse(200, BoxFixture.answer(token = "strut-person.renewed")) else BoxResponse(403, """{"error":"not_linked: gone"}""") },
            apps = { bearer -> if (bearer == "strut-person.renewed") BoxResponse(200, """{"apps":[]}""") else BoxResponse(401, """{"error":"no longer linked"}""") },
        )
        val base = "http://127.0.0.1:3400/lab"
        val store = MemoryBoxStore()
        BoxLink.write(listOf(BoxFixture.box(base)), store)
        val model = model(mapOf(base to box))
        model.open(store)
        val page = model.home(model.links.single())
        assertEquals(base + "/", page.url)
        assertEquals(mapOf("Authorization" to "Bearer strut-person.renewed"), page.request.headers)
        assertTrue(model.shows(page))
        assertEquals("strut-person.renewed", model.links.single().token)
        val router = PublicPageRouter()
        router.openOrg(page)
        router.boxesChanged(model::shows)
        assertEquals(page, router.orgPage)

        linked = false
        BoxLink.write(listOf(BoxFixture.box(base)), store)
        model.open(store)
        assertNull(model.page(model.links.single()))
        assertTrue(model.links.isEmpty())
        assertTrue(model.notice!!.contains("removed Peel's link"))
        assertFalse(model.shows(page))
        router.boxesChanged(model::shows)
        assertNull(router.orgPage)
    }

    /// A box's deliverable in a tribe (strut's plans/tribe-cards-from-a-box.md §3) opens alone on that box's own strut UI, under its
    /// mount, with the member's token as the first request's bearer and never in the address, renewed once on a 401. A target on any
    /// other address, a lookalike included, is never sent a token: no request at all.
    @Test fun `a box's deliverable opens alone on that box as its member`() = runBlocking {
        val box = strut(apps = { bearer -> if (bearer == "strut-person.renewed") BoxResponse(200, """{"apps":[]}""") else BoxResponse(401, "{}") })
        val base = "http://127.0.0.1:3400/lab"
        val store = MemoryBoxStore()
        BoxLink.write(listOf(BoxFixture.box(base)), store)
        val model = model(mapOf(base to box))
        model.open(store)

        val plan = model.page(BoxTarget("$base/", AgentHandle.File("/peers/openlaw/jobs/j9/files/brief.md")), "Brief")!!
        assertEquals("$base/?artifact=%2Fpeers%2Fopenlaw%2Fjobs%2Fj9%2Ffiles%2Fbrief.md&solo=1", plan.url)
        assertEquals(mapOf("Authorization" to "Bearer strut-person.renewed"), plan.request.headers)
        assertEquals("Brief", plan.title)
        assertTrue(model.shows(plan))
        assertFalse(plan.url.contains("strut-person"))
        val board = model.page(BoxTarget(base, AgentHandle.App("acme/board@v3")), "Board")!!
        assertEquals("$base/?app=acme%2Fboard%40v3&solo=1", board.url)

        val asked = box.calls.size
        for (other in listOf("http://127.0.0.1:3400", "http://127.0.0.1:3401/lab", "http://127.0.0.1:3400/lab/x", "https://127.0.0.1:3400/lab")) {
            assertNull(other, model.page(BoxTarget(other, AgentHandle.File("/jobs/j/files/x.md")), "X"))
        }
        assertEquals(asked, box.calls.size)
    }

    /// A deliverable from a linked server's Jamie in the agent's DM (peel's docs/box-agent-peer.md, D5; iOS
    /// `BoxesTests.aServersLinkIsFollowedAndItsJamiesDeliverableOpensOnIt`): its first hop names the server by its short name, as the
    /// Mac's strut has it, and it opens alone on that server's own strut UI as its member, that hop taken off and a second kept for
    /// the server's own read-through; the token checked first and renewed once on a 401, never in the address. A handle naming
    /// another, or none, opens nothing and asks no server. Two servers of one short name: the first linked is the one; a workspace
    /// with that id comes before both.
    @Test fun `a server's deliverable from the agent opens on it as its member`() = runBlocking {
        val box = strut(apps = { bearer -> if (bearer == "strut-person.renewed") BoxResponse(200, """{"apps":[]}""") else BoxResponse(401, "{}") })
        val base = "http://127.0.0.1:3400/lab"
        val store = MemoryBoxStore()
        BoxLink.write(listOf(BoxFixture.box(base), BoxFixture.box("http://127.0.0.1:3401")), store)
        val model = model(mapOf(base to box))
        model.open(store)

        assertEquals(listOf(base), model.peers().map { it.url })
        val server = model.peers().single()
        assertEquals("127.0.0.1", server.peerId)

        val plan = model.page(server, AgentHandle.file("/peers/127.0.0.1/jobs/j7/files/plan.md")!!, "Plan")!!
        assertEquals("$base/?artifact=%2Fjobs%2Fj7%2Ffiles%2Fplan.md&solo=1", plan.url)
        assertEquals(mapOf("Authorization" to "Bearer strut-person.renewed"), plan.request.headers)
        assertEquals("Plan", plan.title)
        assertFalse(plan.url.contains("strut-person"))
        assertTrue(model.shows(plan))
        val board = model.page(server, AgentHandle.app("@127.0.0.1/board@v3")!!, "Board")!!
        assertEquals("$base/?app=board%40v3&solo=1", board.url)
        assertEquals(mapOf("Authorization" to "Bearer strut-person.renewed"), board.request.headers)
        // A file its Jamie read from another server keeps that hop, for the server's own read-through.
        val report = model.page(server, AgentHandle.file("/peers/127.0.0.1/peers/lab/jobs/j2/files/report.md")!!, "Report")!!
        assertEquals("$base/?artifact=%2Fpeers%2Flab%2Fjobs%2Fj2%2Ffiles%2Freport.md&solo=1", report.url)

        val asked = box.calls.size
        assertNull(model.page(server, AgentHandle.file("/peers/acme/jobs/j7/files/plan.md")!!, "Plan"))
        assertNull(model.page(server, AgentHandle.app("@acme/board")!!, "Board"))
        assertNull(model.page(server, AgentHandle.file("/jobs/j7/files/plan.md")!!, "Plan"))
        assertNull(model.page(server, AgentHandle.app("board")!!, "Board"))
        assertEquals(asked, box.calls.size)
    }

    /// A box the box still refuses after a fresh token is let go too; a box that answers neither is said and kept.
    @Test fun `a box that refuses a fresh token is let go`() = runBlocking {
        val refuses = strut(apps = { BoxResponse(401, "{}") })
        val store = MemoryBoxStore()
        BoxLink.write(listOf(BoxFixture.box("http://127.0.0.1:3400")), store)
        val model = model(mapOf("http://127.0.0.1:3400" to refuses))
        model.open(store)
        assertNull(model.page(model.links.single()))
        assertTrue(model.links.isEmpty())
        assertTrue(model.notice!!.contains("removed Peel's link"))

        val down = strut(apps = { BoxResponse(503, "") })
        BoxLink.write(listOf(BoxFixture.box("http://127.0.0.1:3401")), store)
        val other = model(mapOf("http://127.0.0.1:3401" to down))
        other.open(store)
        assertNull(other.page(other.links.single()))
        assertEquals(1, other.links.size)
        assertEquals("Could not open 127.0.0.1. 127.0.0.1 could not check Peel's link: HTTP 503.", other.problem)
    }

    /// A renewal that started before the box was linked again (as another member) never replaces the new link.
    @Test fun `a renewal never replaces a box linked again meanwhile`() = runBlocking {
        val store = MemoryBoxStore()
        val old = BoxFixture.box("http://127.0.0.1:3400", renewedAt = BoxFixture.now.minusSeconds(90_000))
        BoxLink.write(listOf(old), store)
        lateinit var model: BoxesModel
        val box = strut(token = {
            // While this renewal is out, the person links the box again as bob.
            model.take(offer()); model.accept()
            BoxResponse(200, BoxFixture.answer(actor = "ada-3f9a", token = "strut-person.renewed"))
        }, link = { BoxResponse(200, BoxFixture.answer(actor = "bob", name = "Bob", token = "strut-person.bob")) })
        model = model(mapOf("http://127.0.0.1:3400" to box))
        model.open(store)
        assertEquals(listOf("bob"), model.links.map { it.actor })
        assertEquals(listOf("strut-person.bob"), tokens(store))
    }

    /// Forget lets one box go from this device; the account forgotten takes every box with it, and a waiting question.
    @Test fun `forget and the account forgotten`() {
        val store = MemoryBoxStore()
        BoxLink.write(listOf(BoxFixture.box("http://127.0.0.1:3400"), BoxFixture.box("http://127.0.0.1:3401")), store)
        val model = model(emptyMap())
        model.open(store)
        model.forget(model.links.first())
        assertEquals(listOf("http://127.0.0.1:3401"), model.links.map { it.url })
        assertEquals(listOf("http://127.0.0.1:3401"), BoxLink.read(store).map { it.url })
        model.take(offer())
        model.forgetAll()
        assertNull(store.text)
        assertNull(model.asking)
        assertTrue(model.links.isEmpty())
        assertFalse(model.isOpen)
    }

    /// Closing (a lock) lets the boxes go here; what was under way keeps nothing and says nothing.
    @Test fun `closing lets the boxes go`() {
        val store = MemoryBoxStore()
        BoxLink.write(listOf(BoxFixture.box("http://127.0.0.1:3400")), store)
        val model = model(emptyMap())
        model.open(store)
        assertEquals(1, model.links.size)
        model.close()
        assertTrue(model.links.isEmpty())
        assertFalse(model.isOpen)
        assertEquals(1, BoxLink.read(store).size)
    }

    /// The words of an error, as iOS's `PeelError.noted` puts them.
    @Test fun `errors are said as sentences`() {
        assertEquals("Could not open a.example.com. a.example.com is busy.", BoxesModel.noted(BoxException("a.example.com is busy"), "open a.example.com"))
        assertEquals("Could not link Peel. Failed to connect.", BoxesModel.noted(java.io.IOException("failed to connect:"), "link Peel"))
    }

    /// Profile picture sync: linking with sync enabled sends `photoUrl`, toggling per-server sync on pushes immediately,
    /// profile updates push changes and clears (`null`) with 401 token renewal, 403 drops the box, 404 (older server) leaves
    /// the link intact, and offline failures catch up on the next sync or foreground resume.
    @Test fun `profile picture syncs on link toggle update and catch up`() = runBlocking {
        var photoStatus = 200
        var photoError = ""
        var needsRenewal = false
        val receivedPhotos = mutableListOf<String>()
        val box = strut(
            token = { BoxResponse(200, BoxFixture.answer(token = "strut-person.renewed", exp = BoxFixture.LATER)) },
            photo = { json, bearer ->
                if (needsRenewal && bearer != "strut-person.renewed") {
                    BoxResponse(401, """{"error":"unauthorized"}""")
                } else if (photoStatus == 200) {
                    receivedPhotos += json.orEmpty()
                    BoxResponse(200, """{"ok":true,"photoUrl":null}""")
                } else {
                    BoxResponse(photoStatus, """{"error":"${photoError.ifEmpty { "status $photoStatus" }}"}""")
                }
            },
        )
        val store = MemoryBoxStore()
        var currentPhoto: String? = "https://memes.example.com/public/v1.jpg"
        val model = model(mapOf("http://127.0.0.1:3400" to box))
        model.accountPhotoUrl = { currentPhoto }
        model.open(store)

        // 1. Link with syncPhoto = true sends photoUrl and records syncedPhotoUrl.
        model.take(offer())
        model.accept(syncPhoto = true)!!.join()
        val linked = model.links.single()
        assertTrue(linked.syncPhoto)
        assertEquals(currentPhoto, linked.syncedPhotoUrl)
        val linkCall = box.calls.first { it.method == "POST" && it.url.endsWith("/people/link") }
        assertEquals(currentPhoto, JSONObject(linkCall.json!!).getString("photoUrl"))

        // 2. Profile photo change with 401 renews once and pushes v2.
        needsRenewal = true
        currentPhoto = "https://memes.example.com/public/v2.jpg"
        model.syncPhotosIfNeeded().join()
        assertEquals("strut-person.renewed", model.links.single().token)
        assertEquals(currentPhoto, model.links.single().syncedPhotoUrl)
        assertEquals(currentPhoto, JSONObject(receivedPhotos.last()).getString("photoUrl"))

        // 3. Clearing profile photo sends {"photoUrl":null} and clears syncedPhotoUrl.
        currentPhoto = null
        model.syncPhotosIfNeeded().join()
        assertNull(model.links.single().syncedPhotoUrl)
        assertTrue(JSONObject(receivedPhotos.last()).isNull("photoUrl"))

        // 4. Offline failure leaves syncedPhotoUrl stale without surfacing problem; cameToFront catches up.
        photoStatus = 503
        currentPhoto = "https://memes.example.com/public/v3.jpg"
        model.syncPhotosIfNeeded().join()
        assertNull(model.links.single().syncedPhotoUrl)
        assertNull(model.problem)

        photoStatus = 200
        model.cameToFront()
        assertEquals(currentPhoto, model.links.single().syncedPhotoUrl)

        // 5. Turning sync off stops pushes; turning it back on pushes immediately.
        model.setSyncPhoto(false, model.links.single())
        assertFalse(model.links.single().syncPhoto)
        val beforeOff = receivedPhotos.size
        currentPhoto = "https://memes.example.com/public/v4.jpg"
        model.syncPhotosIfNeeded().join()
        assertEquals(beforeOff, receivedPhotos.size)

        model.setSyncPhoto(true, model.links.single())!!.join()
        assertTrue(model.links.single().syncPhoto)
        assertEquals(currentPhoto, model.links.single().syncedPhotoUrl)
        assertEquals(beforeOff + 1, receivedPhotos.size)

        // 6. Older server (404) is handled gracefully without dropping the link.
        photoStatus = 404
        currentPhoto = "https://memes.example.com/public/v5.jpg"
        model.syncPhotosIfNeeded().join()
        assertEquals(1, model.links.size)
        assertNull(model.notice)
        assertNull(model.problem)

        // 7. A strut from before the route refuses a person's token (403 forbidden): the link stays.
        photoStatus = 403
        photoError = "forbidden: a peer may read, launch a run"
        model.syncPhotosIfNeeded().join()
        assertEquals(1, model.links.size)
        assertNull(model.notice)

        // 8. Unlinked server (403 not_linked) lets the box go.
        photoError = "not_linked: sphinx:02ab is no longer linked to ada-3f9a here"
        model.syncPhotosIfNeeded().join()
        assertTrue(model.links.isEmpty())
        assertTrue(model.notice!!.contains("removed Peel's link"))
    }
}
