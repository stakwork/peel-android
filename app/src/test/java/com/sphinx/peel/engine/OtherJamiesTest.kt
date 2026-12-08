package com.sphinx.peel.engine

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/// One Jamie in a tribe (docs/phases/54-jamie-from-a-box.md, "One Jamie"; peel's docs/jamie-tribes.md): which members of the
/// owner's list are another Jamie beside the person's own ([TribeJamie.otherJamies]), when nothing is said at all, and the owner's
/// Remove ([BoxJamies.removeOther]): read again first, once, never unasked. Against stand-in struts ([PlacesStrut]) and a stand-in
/// tribe ([Owner]).
@RunWith(RobolectricTestRunner::class)
class OtherJamiesTest {
    private val a = BoxFixture.box("https://strut.alpha.example.com")
    private val tribe = TribePlace(PlacesStrut.TRIBE, PlacesStrut.LINK, "Builders")
    private var clock = BoxFixture.NOW_MS

    private companion object {
        val MINE = PlacesStrut.JAMIE
        val OWNER = "02" + "0e".repeat(32)
        /// Hive's Jamie, marked by the Mac when it was put in, its server no longer linked anywhere.
        val HIVE = "02" + "4e".repeat(32)
        /// A Jamie whose leave never reached the tribe: unmarked, holding Jamie's name.
        val LEFT = "03" + "1e".repeat(32)
        val BOB = "02" + "bb".repeat(32)
        val WAITING = "03" + "77".repeat(32)
    }

    /// The tribe as its owner reads it, and the owner's removals.
    private class Owner(var members: List<TribeMember>?) : TribeOwner {
        override val key = OWNER
        val removed = mutableListOf<String>()
        var refusal: Exception? = null
        override suspend fun members(tribe: String) = members
        override suspend fun remove(tribe: String, member: String) {
            refusal?.let { throw it }
            removed += member
        }
    }

    private fun member(key: String, alias: String?, marked: Boolean = false, pending: Boolean = false) =
        TribeMember(key, alias, null, pending = pending, seesSenders = marked)

    private val everyone = listOf(
        member(MINE.uppercase(), "Jamie", marked = true),
        member(LEFT, "Jamie_2"),
        member(HIVE, "Jamie", marked = true),
        member(BOB, "Bob"),
        member(OWNER, "Evan", marked = true),
        member(WAITING, "Jamie", marked = true, pending = true),
        member("not a key", "Jamie", marked = true),
    )

    private fun linked(): Pair<PlacesStrut, BoxJamies> {
        val strut = PlacesStrut(a).apply { linkAs(PlacesStrut.ADA, tribe.key) }
        return strut to boxJamies(a to strut, nowMs = { clock })
    }

    private fun others(jamies: BoxJamies, members: List<TribeMember>?) = TribeJamie.otherJamies(jamies.boxes(), tribe.key, members, OWNER)

    // Which members are another Jamie

    /// Beside the person's Jamie in the tribe (by its box's key, any case): a member sharing its name, `_2` or not, and one the
    /// owner's mark is on. Never the owner, one waiting to join, a key that is not one, or a member who is neither.
    @Test fun `a marked member and one sharing Jamie's name are another Jamie`() = runBlocking {
        val (_, jamies) = linked()
        jamies.read()
        assertEquals(listOf(LEFT, HIVE), others(jamies, everyone).map { it.pubkey })
    }

    /// With no Jamie of the person's in the tribe, no name is Jamie's to share: only a marked member is another Jamie, and the row
    /// says it is from a server not linked here. A linked box's own Jamie is never another, in the tribe or not: it is the person's,
    /// or answers there for someone else on that box (a leave that never landed, another member's place).
    @Test fun `with no Jamie picked only a marked one is another, never a linked box's`() = runBlocking {
        val strut = PlacesStrut(a)
        val jamies = boxJamies(a to strut, nowMs = { clock })
        jamies.read()
        val listed = others(jamies, everyone)
        assertEquals(listOf(HIVE), listed.map { it.pubkey })
        assertEquals(listOf(TribeJamie.OthersNote.NotLinkedHere), TribeJamie.groups(listed, TribeJamie.pick(jamies.boxes(), tribe.key)).map { it.first })
    }

    /// No box linked at all: Hive's Jamie may be the only one in the tribe, and is listed.
    @Test fun `with no box linked a marked one is listed`() = runBlocking {
        val jamies = boxJamies(nowMs = { clock })
        jamies.read()
        val owner = Owner(listOf(member(HIVE, "Jamie", marked = true), member(BOB, "Bob")))
        jamies.readMembers(tribe.key, owner)
        assertEquals(listOf(HIVE), jamies.others(tribe.key, OWNER).map { it.pubkey })
    }

    // When nothing is said

    /// Nothing until Peel knows where every Jamie of the person's is: the list read; every linked box read, and answered by the box
    /// itself (not a failure, not a 404); each box that has the tribe saying its Jamie's key; and Peel's own links read.
    @Test fun `nothing is said until every box has itself answered`() = runBlocking {
        val (strut, jamies) = linked()
        // Not read yet.
        assertEquals(emptyList<TribeMember>(), others(jamies, everyone))
        jamies.read()
        // No list.
        assertEquals(emptyList<TribeMember>(), others(jamies, null))
        // The box has the tribe but has not said its Jamie's key.
        strut.jamie = null
        jamies.read()
        assertEquals(emptyList<TribeMember>(), others(jamies, everyone))
        // Nor without the tribe: its Jamie may still be in it (a leave not landed, someone else's place on that box).
        val keyless = PlacesStrut(a, jamie = null)
        val quiet = boxJamies(a to keyless, nowMs = { clock })
        quiet.read()
        assertEquals(emptyList<TribeMember>(), others(quiet, everyone))

        // A box that answers 404 (a strut from before places, or a proxy) or fails says nothing about where its Jamie is.
        for (status in listOf(404, 500)) {
            val down = FakeBox { _, _, _, _ -> BoxResponse(status, """{"error":"no"}""") }
            val unanswered = BoxJamies(
                BoxesModel(clientFor = { BoxClient(it, down) }, dispatcher = Dispatchers.Unconfined, now = { BoxFixture.now }, sleep = { awaitCancellation() })
                    .apply { open(MemoryBoxStore().also { BoxLink.write(listOf(a), it) }) },
                clientFor = { PlacesClient(it, down) },
                dispatcher = Dispatchers.Unconfined,
            )
            unanswered.read()
            assertEquals("status $status", emptyList<TribeMember>(), TribeJamie.otherJamies(unanswered.boxes(), tribe.key, everyone, OWNER))
        }
    }

    /// Before the account's kept links are read, a box of the person's may be missing: its Jamie would look like another.
    @Test fun `nothing is said before Peel's own links are read`() = runBlocking {
        val closed = BoxJamies(
            BoxesModel(dispatcher = Dispatchers.Unconfined, now = { BoxFixture.now }, sleep = { awaitCancellation() }),
            dispatcher = Dispatchers.Unconfined,
        )
        closed.read()
        closed.readMembers(tribe.key, Owner(everyone))
        assertEquals(emptyList<TribeMember>(), closed.others(tribe.key, OWNER))
    }

    /// The Jamie a pick here takes out is its box's, still linked: never another, while it leaves or after.
    @Test fun `the Jamie a pick takes out is never another`() = runBlocking {
        val (_, jamies) = linked()
        jamies.read()
        val owner = Owner(listOf(member(MINE, "Jamie", marked = true)))
        jamies.readMembers(tribe.key, owner)
        jamies.pick(TribeJamie.NONE, tribe)
        assertNull(jamies.problems[tribe.key])
        assertEquals(emptyList<TribeMember>(), jamies.others(tribe.key, OWNER))
        clock += BoxJamies.LEAVING_MS
        assertEquals(emptyList<TribeMember>(), jamies.others(tribe.key, OWNER))
    }

    // The owner's Remove

    /// The owner's confirmed Remove: the boxes and the list read again, then only that member removed, once. A second tap within
    /// the minute sends nothing; past it, one the tribe still lists is listed, and removable, again.
    @Test fun `the owner removes another Jamie once`() = runBlocking {
        val (_, jamies) = linked()
        jamies.read()
        val owner = Owner(everyone)
        jamies.readMembers(tribe.key, owner)
        val hive = jamies.others(tribe.key, OWNER).first { it.pubkey == HIVE }

        jamies.removeOther(hive, tribe.key, owner)
        assertEquals(listOf(HIVE), owner.removed)
        assertEquals(listOf(LEFT), jamies.others(tribe.key, OWNER).map { it.pubkey })
        assertNull(jamies.removeProblems[tribe.key.lowercase()])
        jamies.removeOther(hive, tribe.key, owner)
        assertEquals(listOf(HIVE), owner.removed)

        clock += BoxJamies.LEAVING_MS
        jamies.readMembers(tribe.key, owner)
        assertEquals(listOf(LEFT, HIVE), jamies.others(tribe.key, OWNER).map { it.pubkey })
    }

    /// One removed in Members is leaving too: not listed in the row for a minute, so it is not removed twice.
    @Test fun `one removed in Members is leaving in the row`() = runBlocking {
        val (_, jamies) = linked()
        jamies.read()
        jamies.readMembers(tribe.key, Owner(everyone))
        jamies.removed(tribe.key, HIVE.uppercase())
        assertTrue(jamies.isLeaving(tribe.key.uppercase(), HIVE))
        assertEquals(listOf(LEFT), jamies.others(tribe.key, OWNER).map { it.pubkey })
        clock += BoxJamies.LEAVING_MS
        assertEquals(listOf(LEFT, HIVE), jamies.others(tribe.key, OWNER).map { it.pubkey })
    }

    /// Nothing is removed that is no longer another Jamie when it is read again: one gone from the list, or one a box now says is
    /// its own Jamie. Nothing is said either.
    @Test fun `nothing is removed that is no longer another Jamie`() = runBlocking {
        val (strut, jamies) = linked()
        jamies.read()
        val owner = Owner(everyone)
        jamies.readMembers(tribe.key, owner)
        val hive = jamies.others(tribe.key, OWNER).first { it.pubkey == HIVE }

        owner.members = everyone.filter { it.pubkey != HIVE }
        jamies.removeOther(hive, tribe.key, owner)
        owner.members = everyone
        strut.jamie = HIVE
        jamies.removeOther(hive, tribe.key, owner)
        assertEquals(emptyList<String>(), owner.removed)
        assertNull(jamies.removeProblems[tribe.key.lowercase()])
    }

    /// A list that cannot be read again, or a removal that could not be sent, is said; the one that did not go is listed still.
    @Test fun `a removal that did not go is said`() = runBlocking {
        val (_, jamies) = linked()
        jamies.read()
        val owner = Owner(everyone)
        jamies.readMembers(tribe.key, owner)
        val hive = jamies.others(tribe.key, OWNER).first { it.pubkey == HIVE }

        owner.refusal = BoxException("The tribe could not be reached.")
        jamies.removeOther(hive, tribe.key, owner)
        assertEquals(emptyList<String>(), owner.removed)
        assertTrue(jamies.removeProblems[tribe.key.lowercase()]!!.startsWith("Could not remove Jamie · 024e4e…4e4e."))
        assertEquals(listOf(LEFT, HIVE), jamies.others(tribe.key, OWNER).map { it.pubkey })

        owner.refusal = null
        owner.members = null
        jamies.removeOther(hive, tribe.key, owner)
        assertEquals(emptyList<String>(), owner.removed)
        assertTrue(jamies.removeProblems[tribe.key.lowercase()]!!.contains("The tribes server did not answer"))
        // The list read before stays, so the row still lists them, with why the removal did not go.
        assertEquals(listOf(LEFT, HIVE), jamies.others(tribe.key, OWNER).map { it.pubkey })
    }

    // What the row says

    /// Each one by its name as the tribe lists it, on one line with hidden and reordering characters out, and the ends of its key;
    /// the marked ones under what is said of a Jamie, those only sharing a name under that name, never called a Jamie.
    @Test fun `what the row says`() {
        assertEquals("Jamie_2 · 024e4e…4e4e", TribeMembers.line(member(HIVE, "Jamie_2")))
        assertEquals("Ja mie · 024e4e…4e4e", TribeMembers.line(member(HIVE, "Ja\nmie")))
        assertEquals("Jamie · 024e4e…4e4e", TribeMembers.line(member(HIVE, "Ja\u200Bmie\u202E")))
        assertEquals("? · 024e4e…4e4e", TribeMembers.line(member(HIVE, null)))
        assertEquals("Jamie", TribeMembers.line(member("02ab", "Jamie")))

        val left = member(LEFT, "Jamie_2")
        val hive = member(HIVE, "Jamie", marked = true)
        val ada = member(BOB, "Ada_2")
        assertEquals(
            listOf(TribeJamie.OthersNote.AnotherAnswers to listOf(hive), TribeJamie.OthersNote.SharedName("Jamie") to listOf(left),
                TribeJamie.OthersNote.SharedName("Ada") to listOf(ada)),
            TribeJamie.groups(listOf(left, hive, ada), a.url),
        )
        assertEquals(TribeJamie.OthersNote.NotLinkedHere, TribeJamie.groups(listOf(hive), TribeJamie.NONE).single().first)
        assertTrue(TribeJamie.groups(emptyList(), a.url).isEmpty())
        assertEquals("Jamie", TribeJamie.plainAlias("Jamie_2"))
        assertEquals("_2", TribeJamie.plainAlias("_2"))
        assertEquals("Jamie_3", TribeJamie.plainAlias("Jamie_3"))
    }
}
