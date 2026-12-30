package com.sphinx.peel.engine

// Page-supplied text made safe to show (iOS `TextLine.clean`). Pure, JVM-tested.

object TextLine {
    /// Characters that draw nothing but reorder or hide the text around them: bidi marks and embeddings, zero-width
    /// and soft-hyphen characters, the BOM and the tag block.
    private fun hidden(cp: Int): Boolean = when (cp) {
        0x200E, 0x200F, 0x061C, 0x200B, 0x2060, 0xFEFF, 0x00AD -> true
        in 0x202A..0x202E, in 0x2066..0x2069, in 0xE0000..0xE007F -> true
        else -> false
    }

    private fun space(cp: Int): Boolean =
        Character.isWhitespace(cp) || Character.isSpaceChar(cp) || cp == 0x85

    /// [text] on one line: control characters and line/paragraph separators are spaces, hidden characters are
    /// dropped, runs of whitespace are one space (and the ends are trimmed), `<<<` (which a transcript could read as
    /// its own markup) is broken up, and more than [max] characters is cut to `max - 1` and an ellipsis.
    fun clean(text: String, max: Int): String {
        val spaced = StringBuilder()
        text.codePoints().forEach { cp ->
            val type = Character.getType(cp)
            when {
                type == Character.CONTROL.toInt() || type == Character.LINE_SEPARATOR.toInt() ||
                    type == Character.PARAGRAPH_SEPARATOR.toInt() -> spaced.append(' ')
                hidden(cp) -> Unit
                else -> spaced.appendCodePoint(cp)
            }
        }
        // Split on any whitespace by code point, then join with single spaces.
        val words = mutableListOf<String>()
        val word = StringBuilder()
        spaced.codePoints().forEach { cp ->
            if (space(cp)) {
                if (word.isNotEmpty()) { words += word.toString(); word.setLength(0) }
            } else {
                word.appendCodePoint(cp)
            }
        }
        if (word.isNotEmpty()) words += word.toString()
        var line = words.joinToString(" ")
        while (line.contains("<<<")) line = line.replace("<<<", "<< <")
        return cut(line, max)
    }

    /// [text] as a block of at most [max] characters that keeps its line breaks, tabs and indentation (iOS `TextLine.block`):
    /// every other control character dropped, line and paragraph separators as line breaks, the hidden characters [clean] drops
    /// dropped too, each line's trailing whitespace gone, a run of blank lines cut to one, and no run of three `<` left. For words
    /// someone else wrote that are read in full (a proposal's summary, a field's value), where one line would lose their shape.
    fun block(text: String, max: Int): String {
        val kept = StringBuilder()
        text.codePoints().forEach { cp ->
            val type = Character.getType(cp)
            when {
                cp == '\n'.code || cp == '\t'.code -> kept.appendCodePoint(cp)
                type == Character.LINE_SEPARATOR.toInt() || type == Character.PARAGRAPH_SEPARATOR.toInt() -> kept.append('\n')
                type == Character.CONTROL.toInt() || hidden(cp) -> Unit
                else -> kept.appendCodePoint(cp)
            }
        }
        var block = kept.split('\n').joinToString("\n") { it.trimEnd() }
        while (block.contains("\n\n\n")) block = block.replace("\n\n\n", "\n\n")
        while (block.contains("<<<")) block = block.replace("<<<", "<< <")
        return cut(block.trim(), max)
    }

    /// Whether [text] shows nothing at all (iOS `TextLine.isBlank`): empty, or only spaces of any kind, the hidden
    /// characters [clean] drops, format characters, the fillers and selectors that draw nothing (U+2800, the Hangul
    /// fillers, variation selectors), U+FFFC, and private-use or unassigned code points, which a font may draw as nothing.
    /// What a name made of them names is no one the person can see.
    fun isBlank(text: String): Boolean = text.codePoints().allMatch { cp ->
        val type = Character.getType(cp)
        space(cp) || hidden(cp) || cp == 0xFFFC ||
            type == Character.FORMAT.toInt() || type == Character.CONTROL.toInt() ||
            type == Character.PRIVATE_USE.toInt() || type == Character.UNASSIGNED.toInt() ||
            when (cp) {
                0x034F, 0x115F, 0x1160, 0x17B4, 0x17B5, 0x2800, 0x3164, 0xFFA0 -> true
                in 0x180B..0x180F, in 0xFE00..0xFE0F, in 0xE0100..0xE01EF, in 0x1D173..0x1D17A -> true
                else -> false
            }
    }

    /// [text] cut to `max - 1` characters and an ellipsis when longer than [max].
    private fun cut(text: String, max: Int): String {
        if (text.codePointCount(0, text.length) <= max) return text
        val keep = (max - 1).coerceAtLeast(0)
        return text.substring(0, text.offsetByCodePoints(0, keep)) + "…"
    }
}
