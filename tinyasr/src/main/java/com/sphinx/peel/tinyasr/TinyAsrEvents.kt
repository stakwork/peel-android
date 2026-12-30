package com.sphinx.peel.tinyasr

import org.json.JSONArray
import org.json.JSONObject

/// One recognized word from TinyASR (`{"text":"Hello,","start":0.52,"end":0.9,"join":true?}`).
/// [join] is true when the word is written without a preceding space (e.g. Chinese characters, Khmer syllables).
data class TinyAsrWord(
    val text: String,
    val start: Float,
    val end: Float,
    val join: Boolean = false,
)

/// Events emitted by `tinyasr_session_push` and `tinyasr_session_finish`.
sealed class TinyAsrEvent {
    data class Commit(val words: List<TinyAsrWord>) : TinyAsrEvent()
    data class Replace(val words: List<TinyAsrWord>) : TinyAsrEvent()
    data class Partial(val open: List<TinyAsrWord>, val tail: List<TinyAsrWord>) : TinyAsrEvent()
    data class Eou(val at: Float, val probability: Float) : TinyAsrEvent()
}

/// Pure JSON parser and word-joining utilities for TinyASR event arrays.
object TinyAsrEvents {
    fun parse(json: String): List<TinyAsrEvent> {
        val trimmed = json.trim()
        if (trimmed.isEmpty() || trimmed == "[]") return emptyList()
        val array = runCatching { JSONArray(trimmed) }.getOrNull() ?: return emptyList()
        val out = ArrayList<TinyAsrEvent>(array.length())
        for (i in 0 until array.length()) {
            val obj = array.optJSONObject(i) ?: continue
            when (obj.optString("type")) {
                "commit" -> out.add(TinyAsrEvent.Commit(parseWords(obj.optJSONArray("words"))))
                "replace" -> out.add(TinyAsrEvent.Replace(parseWords(obj.optJSONArray("words"))))
                "partial" -> out.add(
                    TinyAsrEvent.Partial(
                        open = parseWords(obj.optJSONArray("open")),
                        tail = parseWords(obj.optJSONArray("tail")),
                    ),
                )
                "eou" -> out.add(
                    TinyAsrEvent.Eou(
                        at = obj.optDouble("at", 0.0).toFloat(),
                        probability = obj.optDouble("p", 0.0).toFloat(),
                    ),
                )
            }
        }
        return out
    }

    private fun parseWords(array: JSONArray?): List<TinyAsrWord> {
        if (array == null || array.length() == 0) return emptyList()
        val out = ArrayList<TinyAsrWord>(array.length())
        for (i in 0 until array.length()) {
            val obj: JSONObject = array.optJSONObject(i) ?: continue
            val text = obj.optString("text", "")
            if (text.isEmpty()) continue
            out.add(
                TinyAsrWord(
                    text = text,
                    start = obj.optDouble("start", 0.0).toFloat(),
                    end = obj.optDouble("end", 0.0).toFloat(),
                    join = obj.optBoolean("join", false),
                ),
            )
        }
        return out
    }

    /// Formats a sequence of [TinyAsrWord]s into readable text, respecting [TinyAsrWord.join]
    /// (no space before joined tokens such as CJK characters).
    fun formatWords(words: List<TinyAsrWord>): String {
        if (words.isEmpty()) return ""
        val sb = StringBuilder()
        for (w in words) {
            if (w.text.isEmpty()) continue
            if (sb.isNotEmpty() && !w.join) {
                sb.append(' ')
            }
            sb.append(w.text)
        }
        return sb.toString().trim()
    }
}

/// Accumulates streaming TinyASR events for one dictation session into committed + partial text.
class TinyAsrTranscript {
    private val committed = mutableListOf<TinyAsrWord>()
    private var partialOpen: List<TinyAsrWord> = emptyList()
    private var partialTail: List<TinyAsrWord> = emptyList()

    /// Applies one [event] and returns newly committed text if this event committed words.
    fun apply(event: TinyAsrEvent): String? = when (event) {
        is TinyAsrEvent.Commit -> {
            committed.addAll(event.words)
            partialOpen = emptyList()
            partialTail = emptyList()
            TinyAsrEvents.formatWords(event.words).takeIf { it.isNotEmpty() }
        }
        is TinyAsrEvent.Replace -> {
            committed.clear()
            committed.addAll(event.words)
            partialOpen = emptyList()
            partialTail = emptyList()
            null
        }
        is TinyAsrEvent.Partial -> {
            partialOpen = event.open
            partialTail = event.tail
            null
        }
        is TinyAsrEvent.Eou -> null
    }

    /// The full current transcript (committed words followed by any open/tail partial words).
    fun fullText(): String {
        val all = ArrayList<TinyAsrWord>(committed.size + partialOpen.size + partialTail.size)
        all.addAll(committed)
        all.addAll(partialOpen)
        all.addAll(partialTail)
        return TinyAsrEvents.formatWords(all)
    }

    /// Only the committed (finalized) transcript so far.
    fun committedText(): String = TinyAsrEvents.formatWords(committed)

    fun clear() {
        committed.clear()
        partialOpen = emptyList()
        partialTail = emptyList()
    }
}
