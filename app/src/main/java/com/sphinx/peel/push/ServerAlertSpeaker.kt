package com.sphinx.peel.push

import android.content.Context
import android.speech.tts.TextToSpeech
import java.util.Locale
import java.util.UUID

/// Reusable spoken voice-readout helper over Android's [TextToSpeech] for
/// Stadeum server alerts (`delivery-methods`, wave one). Lazily initializes
/// [TextToSpeech] on the first [speak] call, buffers queued utterances until
/// synthesis is ready, and cleans up via [shutdown].
class ServerAlertSpeaker(context: Context) {
    private val appContext = context.applicationContext
    private var tts: TextToSpeech? = null
    private var ready = false
    private var closed = false
    private val pending = ArrayDeque<String>()

    @Synchronized
    fun speak(text: String) {
        val trimmed = text.trim()
        if (closed || trimmed.isEmpty()) return
        if (tts == null) {
            pending.addLast(trimmed)
            var created: TextToSpeech? = null
            created = TextToSpeech(appContext) { status ->
                onEngineInit(created, status)
            }
            tts = created
            return
        }
        if (!ready) {
            pending.addLast(trimmed)
            return
        }
        speakNow(trimmed)
    }

    @Synchronized
    private fun onEngineInit(engine: TextToSpeech?, status: Int) {
        if (closed || engine == null || engine !== tts) {
            runCatching { engine?.shutdown() }
            return
        }
        if (status != TextToSpeech.SUCCESS) {
            runCatching { engine.shutdown() }
            tts = null
            ready = false
            pending.clear()
            return
        }
        runCatching { engine.language = Locale.getDefault() }
        ready = true
        while (pending.isNotEmpty()) {
            speakNow(pending.removeFirst())
        }
    }

    private fun speakNow(text: String) {
        val engine = tts ?: return
        runCatching {
            engine.speak(
                text,
                TextToSpeech.QUEUE_ADD,
                null,
                "server-alert-${UUID.randomUUID()}",
            )
        }
    }

    @Synchronized
    fun stop() {
        pending.clear()
        runCatching { tts?.stop() }
    }

    @Synchronized
    fun shutdown() {
        closed = true
        ready = false
        pending.clear()
        val engine = tts
        tts = null
        runCatching {
            engine?.stop()
            engine?.shutdown()
        }
    }
}
