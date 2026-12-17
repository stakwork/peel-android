package com.sphinx.peel.engine

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/// A message too long for a list row (a tribe's 183K-character catalogue froze the chat): a bounded preview for the row, and the
/// whole text in bounded pieces for the reader (iOS `MessageMarkupTests`' long-message cases).
class LongMessageTest {
    private val catalogue = (1..3_446).joinToString("\n") { "Item $it: catalogue description for task #$it, status open" }

    @Test fun ordinaryMessagesAreNotCollapsed() {
        assertFalse(MessageMarkup.isLong("hello"))
        assertNull(MessageMarkup.preview((1..59).joinToString("\n") { "line $it" }))
        assertNull(MessageMarkup.preview("x".repeat(3_999)))
    }

    @Test fun aHugeCatalogueCollapsesToABoundedPreview() {
        assertTrue(MessageMarkup.isLong(catalogue))
        val preview = MessageMarkup.preview(catalogue)!!
        val lines = preview.text.split('\n')
        assertTrue(lines.size <= MessageMarkup.LongText.PREVIEW_LINES)
        assertTrue(preview.text.length <= MessageMarkup.LongText.PREVIEW_CHARACTERS)
        assertEquals(3_446 - lines.size, preview.remainingLines)
        assertTrue(catalogue.startsWith(preview.text))
    }

    @Test fun oneHugeLineCutsAtAWordAndAnUnbrokenTokenAtACharacter() {
        val words = (1..20_000).joinToString(" ") { "word$it" }
        val preview = MessageMarkup.preview(words)!!
        assertEquals(0, preview.remainingLines)
        assertTrue(preview.text.length <= MessageMarkup.LongText.PREVIEW_CHARACTERS)
        assertTrue(words.startsWith(preview.text) && preview.text.last().isDigit())
        val unbroken = "x".repeat(10_000)
        val cut = MessageMarkup.preview(unbroken)!!
        assertEquals(unbroken.length, cut.text.length + cut.remainingCharacters)
    }

    @Test fun aPreviewCutInsideACodeBlockClosesIt() {
        val text = "Intro line\n```\n" + (1..120).joinToString("\n") { "let value$it = $it" } + "\n```\nClosing line"
        val preview = MessageMarkup.preview(text)!!
        assertTrue(preview.text.endsWith("\n```"))
        assertTrue(MessageMarkup.blocks(preview.text).last() is MessageMarkup.Block.Code)
    }

    @Test fun theReaderGetsEveryLineInBoundedPieces() {
        val pieces = MessageMarkup.pieces(catalogue)
        assertTrue(pieces.size > 1)
        for (piece in pieces) {
            assertTrue(piece.split('\n').size <= 40)
            assertTrue(piece.length <= 2_500)
        }
        assertEquals(catalogue.split('\n'), pieces.flatMap { it.split('\n') })
    }

    @Test fun aCodeBlockAcrossPiecesStaysCode() {
        val text = "Intro\n```\n" + (1..100).joinToString("\n") { "code $it" } + "\n```\nOutro"
        val pieces = MessageMarkup.pieces(text)
        assertTrue(pieces.size >= 3)
        assertTrue(MessageMarkup.blocks(pieces[1]).all { it is MessageMarkup.Block.Code })
        assertEquals("Outro", (MessageMarkup.blocks(pieces.last()).last() as MessageMarkup.Block.Paragraph).text)
    }
}
