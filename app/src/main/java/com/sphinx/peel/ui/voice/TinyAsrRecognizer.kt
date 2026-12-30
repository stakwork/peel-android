package com.sphinx.peel.ui.voice

import android.annotation.SuppressLint
import android.content.Context
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaRecorder
import android.media.audiofx.AcousticEchoCanceler
import android.os.Handler
import android.os.Looper
import com.sphinx.peel.engine.OkHttpTinyAsrDownloadClient
import com.sphinx.peel.engine.TinyAsrCatalog
import com.sphinx.peel.engine.TinyAsrDownloadClient
import com.sphinx.peel.engine.TinyAsrModelPaths
import com.sphinx.peel.engine.TinyAsrModelStore
import com.sphinx.peel.engine.VoiceModeText
import com.sphinx.peel.tinyasr.TinyAsrEvent
import com.sphinx.peel.tinyasr.TinyAsrModels
import com.sphinx.peel.tinyasr.TinyAsrNative
import com.sphinx.peel.tinyasr.TinyAsrTranscript
import java.util.Locale
import java.util.concurrent.atomic.AtomicBoolean

/// On-device continuous speech recognizer powered by Telegram's TinyASR (`:tinyasr`) and Android's `AudioRecord`.
///
/// Replaces Android's one-shot `SpeechRecognizer` so Voice Mode works 100% offline with zero dependency on
/// Google Speech Services (including GrapheneOS), supports continuous streaming without session-restart gaps,
/// and attaches hardware `AcousticEchoCanceler` when available.
internal class TinyAsrRecognizer(
    private val context: Context,
    private val modelStore: TinyAsrModelStore = TinyAsrModelStore.of(context),
    private val downloadClient: TinyAsrDownloadClient = OkHttpTinyAsrDownloadClient(),
    private val localeProvider: () -> Locale = { Locale.getDefault() },
) {
    private val mainHandler = Handler(Looper.getMainLooper())
    private val running = AtomicBoolean(false)
    private val destroyed = AtomicBoolean(false)

    @Volatile private var workerThread: Thread? = null
    @Volatile private var cachedModels: TinyAsrModels? = null
    @Volatile private var cachedAsrPath: String? = null

    /// Starts continuous on-device capture and recognition.
    ///
    /// - [onDownloading]: called with 0..100 when the model pack needs a one-time download.
    /// - [onLoading]: called while the model is being loaded into memory.
    /// - [onListening]: called once the microphone is actively streaming into TinyASR.
    /// - [onPartial]: called with the live growing transcript (committed + partial).
    /// - [onCommit]: called whenever TinyASR commits a finalized phrase; return `true` to stop the session
    ///   immediately (e.g. a voice command such as "peel send" or "peel mute" was recognized).
    /// - [onFinished]: called once capture stops, with the final accumulated transcript (or null if empty).
    /// - [onError]: called on download, model-load, or audio-capture failure.
    fun start(
        onDownloading: (percent: Int) -> Unit,
        onLoading: () -> Unit,
        onListening: () -> Unit,
        onPartial: (fullText: String) -> Unit,
        onCommit: (segment: String, fullText: String) -> Boolean,
        onFinished: (finalText: String?) -> Unit,
        onError: (TinyAsrError) -> Unit,
    ) {
        if (destroyed.get()) return
        if (!running.compareAndSet(false, true)) return

        val thread = Thread({
            runSession(
                onDownloading = onDownloading,
                onLoading = onLoading,
                onListening = onListening,
                onPartial = onPartial,
                onCommit = onCommit,
                onFinished = onFinished,
                onError = onError,
            )
        }, "peel-tinyasr")
        workerThread = thread
        thread.start()
    }

    /// Requests the active capture loop to stop cleanly and flush the final transcript via `onFinished`.
    fun stop() {
        running.set(false)
    }

    /// Stops any active session and releases loaded native models.
    fun destroy() {
        destroyed.set(true)
        running.set(false)
        val t = workerThread
        workerThread = null
        if (t != null && t != Thread.currentThread()) {
            runCatching { t.join(2_000L) }
        }
        synchronized(this) {
            cachedModels?.close()
            cachedModels = null
            cachedAsrPath = null
        }
    }

    @SuppressLint("MissingPermission")
    private fun runSession(
        onDownloading: (percent: Int) -> Unit,
        onLoading: () -> Unit,
        onListening: () -> Unit,
        onPartial: (fullText: String) -> Unit,
        onCommit: (segment: String, fullText: String) -> Boolean,
        onFinished: (finalText: String?) -> Unit,
        onError: (TinyAsrError) -> Unit,
    ) {
        var audioRecord: AudioRecord? = null
        var aec: AcousticEchoCanceler? = null
        try {
            val selection = TinyAsrCatalog.forLocale(localeProvider())
            val paths: TinyAsrModelPaths = try {
                if (!modelStore.isReady(selection.pack)) {
                    post { onDownloading(0) }
                }
                modelStore.ensureReady(selection, downloadClient) { pct ->
                    post { onDownloading(pct) }
                }
            } catch (e: Exception) {
                running.set(false)
                if (!destroyed.get()) post { onError(TinyAsrError.DownloadFailed(e.message)) }
                return
            }

            if (!running.get() || destroyed.get()) {
                post { onFinished(null) }
                return
            }

            val models = loadOrReuseModels(paths, onLoading)
            if (!running.get() || destroyed.get()) {
                post { onFinished(null) }
                return
            }

            val minBufBytes = AudioRecord.getMinBufferSize(
                TinyAsrModels.SAMPLE_RATE,
                AudioFormat.CHANNEL_IN_MONO,
                AudioFormat.ENCODING_PCM_16BIT,
            )
            if (minBufBytes <= 0) {
                throw IllegalStateException("AudioRecord.getMinBufferSize failed ($minBufBytes)")
            }
            val chunkSamples = 1600 // 100 ms at 16 kHz
            val bufferBytes = maxOf(minBufBytes * 2, chunkSamples * 2 * 4)

            audioRecord = AudioRecord(
                MediaRecorder.AudioSource.VOICE_RECOGNITION,
                TinyAsrModels.SAMPLE_RATE,
                AudioFormat.CHANNEL_IN_MONO,
                AudioFormat.ENCODING_PCM_16BIT,
                bufferBytes,
            )
            if (audioRecord.state != AudioRecord.STATE_INITIALIZED) {
                throw IllegalStateException("AudioRecord failed to initialize")
            }

            if (AcousticEchoCanceler.isAvailable()) {
                aec = runCatching {
                    AcousticEchoCanceler.create(audioRecord.audioSessionId)?.apply { enabled = true }
                }.getOrNull()
            }

            val transcript = TinyAsrTranscript()
            val shortBuf = ShortArray(chunkSamples)
            val floatBuf = FloatArray(chunkSamples)
            var stoppedByCommand = false

            models.newSession(paths.language).use { session ->
                audioRecord.startRecording()
                post { onListening() }

                while (running.get() && !destroyed.get()) {
                    val read = audioRecord.read(shortBuf, 0, shortBuf.size)
                    if (read <= 0) {
                        if (read < 0) break
                        continue
                    }
                    for (i in 0 until read) {
                        floatBuf[i] = shortBuf[i] / 32768f
                    }
                    val events = session.push(floatBuf, 0, read)
                    if (dispatchEvents(events, transcript, onPartial, onCommit)) {
                        stoppedByCommand = true
                        running.set(false)
                        break
                    }
                }

                runCatching { audioRecord.stop() }

                if (!destroyed.get() && !stoppedByCommand) {
                    val finalEvents = session.finish()
                    if (dispatchEvents(finalEvents, transcript, onPartial, onCommit)) {
                        stoppedByCommand = true
                    }
                }
            }

            if (!destroyed.get() && !stoppedByCommand) {
                val finalText = VoiceModeText.clean(transcript.fullText())
                post { onFinished(finalText) }
            }
        } catch (e: Exception) {
            if (!destroyed.get()) {
                post { onError(TinyAsrError.RecognitionFailed(e.message)) }
            }
        } finally {
            running.set(false)
            runCatching { aec?.release() }
            runCatching { audioRecord?.release() }
        }
    }

    private fun dispatchEvents(
        events: List<TinyAsrEvent>,
        transcript: TinyAsrTranscript,
        onPartial: (String) -> Unit,
        onCommit: (String, String) -> Boolean,
    ): Boolean {
        for (event in events) {
            val committedSegment = transcript.apply(event)
            val full = transcript.fullText()
            when (event) {
                is TinyAsrEvent.Partial -> {
                    VoiceModeText.clean(full)?.let { text -> post { onPartial(text) } }
                }
                is TinyAsrEvent.Commit -> {
                    if (committedSegment != null) {
                        val shouldStop = callOnMainSync { onCommit(committedSegment, full) }
                        if (shouldStop) return true
                    }
                }
                is TinyAsrEvent.Replace -> {
                    VoiceModeText.clean(full)?.let { text -> post { onPartial(text) } }
                }
                is TinyAsrEvent.Eou -> {}
            }
        }
        return false
    }

    private fun loadOrReuseModels(paths: TinyAsrModelPaths, onLoading: () -> Unit): TinyAsrModels {
        synchronized(this) {
            val existing = cachedModels
            if (existing != null && cachedAsrPath == paths.asrFile.absolutePath) {
                return existing
            }
        }
        post { onLoading() }
        val bigCores = runCatching { TinyAsrNative.pinToBigCores() }.getOrDefault(0)
        val threads = if (bigCores > 0) bigCores else 2
        val loaded = TinyAsrModels.load(paths.asrFile, paths.vadFile, threads = threads)
        synchronized(this) {
            if (destroyed.get()) {
                loaded.close()
                throw IllegalStateException("Recognizer destroyed while loading models")
            }
            cachedModels?.close()
            cachedModels = loaded
            cachedAsrPath = paths.asrFile.absolutePath
        }
        return loaded
    }

    private fun post(block: () -> Unit) {
        if (!destroyed.get()) mainHandler.post(block)
    }

    private fun callOnMainSync(block: () -> Boolean): Boolean {
        if (Looper.myLooper() == Looper.getMainLooper()) return block()
        val latch = java.util.concurrent.CountDownLatch(1)
        var result = false
        mainHandler.post {
            try {
                if (!destroyed.get()) result = block()
            } finally {
                latch.countDown()
            }
        }
        runCatching { latch.await() }
        return result
    }
}

internal sealed class TinyAsrError {
    data class DownloadFailed(val detail: String?) : TinyAsrError()
    data class RecognitionFailed(val detail: String?) : TinyAsrError()
}
