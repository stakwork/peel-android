package com.sphinx.peel.engine

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class RestoreCursorTest {
    private val counts = MessageCounts(total = 11653, firstForEachKey = 214, totalHighestIndex = 12000, firstForEachKeyHighestIndex = 900)

    @Test
    fun `a restore plans contacts first, then messages`() {
        val plan = RestoreCursor.plan(counts)!!
        assertEquals(
            RestoreCursor(RestoreCursor.Phase.CONTACTS, 0, 900, true, 12000, contactsTotal = 214, messagesTotal = 11653),
            plan,
        )
        assertEquals(214L, plan.total)
        val messages = plan.following()!!
        assertEquals(
            RestoreCursor(RestoreCursor.Phase.MESSAGES, 0, 12000, contactsTotal = 214, messagesTotal = 11653),
            messages,
        )
        assertEquals(11653L, messages.total)
        val afterContacts = plan.advanced(99, 100).advanced(199, 114).following()!!
        assertEquals(214L, afterContacts.contactsTotal)
        assertEquals(11653L, afterContacts.messagesTotal)
        assertEquals(0L, afterContacts.fetched)
        assertNull(messages.following())
    }

    @Test
    fun `plans with only one side, or none`() {
        assertEquals(
            RestoreCursor(RestoreCursor.Phase.MESSAGES, 0, 5, contactsTotal = 0, messagesTotal = 3),
            RestoreCursor.plan(MessageCounts(3, 0, 5, null)),
        )
        val contactsOnly = RestoreCursor.plan(MessageCounts(0, 2, null, 7))!!
        assertEquals(RestoreCursor.Phase.CONTACTS, contactsOnly.phase)
        assertFalse(contactsOnly.thenMessages)
        assertNull(contactsOnly.messagesTotal)
        assertNull(contactsOnly.following())
        assertNull(RestoreCursor.plan(MessageCounts(0, 0, null, null)))
    }

    @Test
    fun `encode and decode round trip, with and without unknown ends`() {
        for (c in listOf(
            RestoreCursor(RestoreCursor.Phase.CONTACTS, 42, 900, true, 12000, 214, 11653, 40),
            RestoreCursor(RestoreCursor.Phase.MESSAGES, 0, null),
            RestoreCursor(RestoreCursor.Phase.CONTACTS, 7, null, true, null),
            RestoreCursor(RestoreCursor.Phase.MESSAGES, 500, 12000, contactsTotal = 214, messagesTotal = 11653, fetched = 85),
        )) {
            assertEquals(c, RestoreCursor.decode(c.encode()))
        }
    }

    @Test
    fun `unreadable text is no cursor`() {
        for (bad in listOf(
            null, "", "garbage",
            "1|M|0||0|", "2|M|0||0|||0", "4|M|0||0||||0",
            "3|X|0||0||||0", "3|M|-1||0||||0", "3|M|a||0||||0",
            "3|M|0|b|0||||0", "3|M|0||2||||0", "3|M|0||0||||",
            "3|M|0||0||x||0", "3|M|0||0||-1||0", "3|M|0||0|||x|0",
            "3|M|0||0|||-1|0", "3|M|0||0||||-1", "3|M|0||0|||0",
        )) {
            assertNull(bad, RestoreCursor.decode(bad))
        }
    }

    @Test
    fun `advancing moves past the highest index and never backwards`() {
        val c = RestoreCursor(RestoreCursor.Phase.MESSAGES, 100, 500)
        assertEquals(200, c.advanced(199).next)
        assertEquals(100, c.advanced(50).next)
        assertEquals(100, c.advanced(99).next)
    }

    @Test
    fun `advancing counts a page's items once`() {
        val c = RestoreCursor(RestoreCursor.Phase.CONTACTS, 0, 500, contactsTotal = 300)
        val after = c.advanced(99, 100)
        assertEquals(100L, after.fetched)
        assertEquals(100L, after.advanced(99, 100).fetched) // stale page
        assertEquals(150L, after.advanced(150, 50).fetched)
    }

    @Test
    fun `restore messages progress counts items and stops on highest index`() {
        val planned = RestoreCursor.plan(MessageCounts(total = 4, firstForEachKey = 0, totalHighestIndex = 124_000, firstForEachKeyHighestIndex = null))!!
        assertEquals(RestoreCursor(RestoreCursor.Phase.MESSAGES, 0, 124_000, contactsTotal = 0, messagesTotal = 4), planned)
        assertEquals(RestoreCount(0, 4), planned.progress())

        // Sparse indices jump to 100,000, but only 2 items were fetched.
        val first = planned.advanced(reached = 100_000, items = 2)
        assertEquals(RestoreCount(2, 4), first.progress(100_000))
        assertEquals(100_001L, first.next)
        assertEquals(2L, first.fetched)
        assertFalse(first.isPastEnd)

        // Fetched (5) exceeds total (4): progress clamps to 4 of 4, yet paging
        // continues because server index `end` (124,000) has not been reached.
        val second = first.advanced(reached = 121_000, items = 3)
        assertEquals(RestoreCount(4, 4), second.progress(121_000))
        assertEquals(121_001L, second.next)
        assertEquals(5L, second.fetched)
        assertFalse(second.isPastEnd)

        // A duplicate/stale page behind `next` is ignored without changing `fetched`.
        assertEquals(PageVerdict.RETRY, RestorePage.verdict(reached = 120_000, next = second.next, end = second.end, endRequired = true))
        val stale = second.advanced(reached = 120_000, items = 2)
        assertEquals(second, stale)

        // Reaching `end` finishes the run.
        val last = second.advanced(reached = 124_000, items = 1)
        assertEquals(RestoreCount(4, 4), last.progress(124_000))
        assertEquals(124_001L, last.next)
        assertTrue(last.isPastEnd)
    }

    @Test
    fun `progress falls back to index space when total is null`() {
        val unbounded = RestoreCursor(RestoreCursor.Phase.MESSAGES, 100, null).advanced(250, 2)
        assertEquals(RestoreCount(250, null), unbounded.progress(250))

        val boundedWithoutTotal = RestoreCursor(RestoreCursor.Phase.MESSAGES, 0, 1000).advanced(500, 2)
        assertEquals(RestoreCount(500, 1000), boundedWithoutTotal.progress(500))
    }

    @Test
    fun `past the end only when the end is known and exceeded`() {
        assertFalse(RestoreCursor(RestoreCursor.Phase.MESSAGES, 500, 500).isPastEnd)
        assertTrue(RestoreCursor(RestoreCursor.Phase.MESSAGES, 501, 500).isPastEnd)
        assertFalse(RestoreCursor(RestoreCursor.Phase.MESSAGES, 10_000, null).isPastEnd)
    }

    @Test
    fun `completedProgress reaches total even when fewer items were returned`() {
        val messagesShort = RestoreCursor(
            phase = RestoreCursor.Phase.MESSAGES,
            next = 1001,
            end = 1000,
            messagesTotal = 515,
            fetched = 423,
        )
        assertEquals(RestoreCount(423, 515), messagesShort.progress(1000))
        assertEquals(RestoreCount(515, 515), messagesShort.completedProgress())

        val contactsShort = RestoreCursor(
            phase = RestoreCursor.Phase.CONTACTS,
            next = 501,
            end = 500,
            contactsTotal = 40,
            fetched = 35,
        )
        assertEquals(RestoreCount(40, 40), contactsShort.completedProgress())

        val withoutTotal = RestoreCursor(
            phase = RestoreCursor.Phase.MESSAGES,
            next = 1001,
            end = 1000,
            messagesTotal = null,
            fetched = 423,
        )
        assertEquals(RestoreCount(1000, 1000), withoutTotal.completedProgress())
    }
}
