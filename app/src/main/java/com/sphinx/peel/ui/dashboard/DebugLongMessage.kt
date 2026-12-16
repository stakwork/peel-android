package com.sphinx.peel.ui.dashboard

import android.content.Context
import com.sphinx.peel.storage.MessageRow
import org.json.JSONObject
import java.io.File

/// A very long message for trying the long-message preview and reader on a phone that has none (iOS `DebugLongMessage`): shown
/// at the end of the open chat, in memory only and never stored, in debug builds while the file `peel-debug-long-message` is in
/// the app's external files folder (`adb shell touch /sdcard/Android/data/com.sphinx.peel.dev/files/peel-debug-long-message`;
/// `rm` it to stop).
object DebugLongMessage {
    private const val FLAG = "peel-debug-long-message"
    private const val UUID = "peel-debug-long-message"

    /// The message after [last] in [chat], from the other side, when switched on; else null.
    fun row(context: Context, chat: String, last: MessageRow?): MessageRow? {
        val dir = context.getExternalFilesDir(null) ?: return null
        if (!File(dir, FLAG).exists()) return null
        val timestamp = (last?.timestamp ?: System.currentTimeMillis()) + 1
        return MessageRow(
            uuid = UUID, serverIndex = null, type = 0, chat = chat, fromMe = false, sender = null,
            body = JSONObject().put("content", TEXT).toString(), msat = null, timestamp = timestamp, tag = null, paymentHash = null,
        )
    }

    /// About 3,400 lines and 230K characters, like the tribe catalogue that froze the list: a heading, items, a few links, a code
    /// block, and one very long line at the end.
    val TEXT: String by lazy {
        val lines = mutableListOf("# Nightly inventory report", "", "Every task the box tracks, with its status:", "")
        for (item in 1..3_400) {
            var line = "- Item $item: catalogue description for task #$item, owner team-${item % 17}, status ${if (item % 5 == 0) "**blocked**" else "open"}"
            if (item % 250 == 0) line += " · details https://example.com/tasks/$item"
            lines.add(line)
        }
        lines += listOf("", "```", "summary --all --since yesterday")
        lines += (1..40).map { "  task-$it: ok" }
        lines += listOf("```", "")
        lines.add((1..4_000).joinToString(" ") { "word$it" })
        lines += listOf("", "End of report.")
        lines.joinToString("\n")
    }
}
