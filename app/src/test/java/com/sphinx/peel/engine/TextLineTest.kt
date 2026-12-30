package com.sphinx.peel.engine

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class TextLineTest {
    @Test fun controlsAndSeparatorsBecomeSpaces() {
        assertEquals("a b c d", TextLine.clean("a\nb\tc\u2028d", 80))
        assertEquals("a b", TextLine.clean("a\u2029b", 80))
    }

    @Test fun hiddenCharactersAreDropped() {
        assertEquals("abc", TextLine.clean("a\u200Eb\u202E\u2066\u200B\uFEFF\u00AD\u061Cc\u2060\u200F", 80))
        assertEquals("ab", TextLine.clean("a" + String(Character.toChars(0xE0041)) + "b", 80))
    }

    @Test fun whitespaceIsOneSpaceAndTrimmed() {
        assertEquals("a b c", TextLine.clean("  a   b \u00A0 c  ", 80))
        assertEquals("", TextLine.clean(" \n ", 80))
    }

    @Test fun markupOpenerIsBrokenUp() {
        assertEquals("<< <", TextLine.clean("<<<", 80))
        assertEquals("<< <<", TextLine.clean("<<<<", 80))
        assertEquals("<< <<", TextLine.clean("<<<<<", 80).take(5))
    }

    @Test fun longTextIsCutWithAnEllipsis() {
        assertEquals("abcd", TextLine.clean("abcd", 4))
        assertEquals("abc…", TextLine.clean("abcde", 4))
        assertEquals("😀😀…", TextLine.clean("😀😀😀😀", 3))
    }

    /// What shows nothing names no one the person can see (iOS `TextLine.isBlank`).
    @Test fun `a name of characters that draw nothing is blank`() {
        for (blank in listOf("", " ", "\u00A0\u3000", "\u2800", "\u3164", "\u115F\u1160", "\u200B\u200D", "\uFE0F", "\uFFFC", "\uE000", "\u202E", "\u2063")) {
            assertTrue(blank.codePoints().toArray().joinToString { "U+%04X".format(it) }, TextLine.isBlank(blank))
        }
        for (shown in listOf("Ada", "a\u2800", "\u00E9", "李", "😀", "\u0301a")) {
            assertFalse(shown, TextLine.isBlank(shown))
        }
    }
}
