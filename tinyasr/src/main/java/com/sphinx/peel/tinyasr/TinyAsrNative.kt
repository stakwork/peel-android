package com.sphinx.peel.tinyasr

import java.io.Closeable
import java.io.File

/// Low-level JNI bridge to `libtinyasr_jni.so` (wrapping Telegram's TinyASR C API).
///
/// The native library is loaded lazily on first call so JVM unit tests that only exercise
/// pure Kotlin types in this module do not require Android native libraries on the host.
object TinyAsrNative {
    @Volatile
    private var loaded = false

    fun ensureLoaded() {
        if (loaded) return
        synchronized(this) {
            if (!loaded) {
                System.loadLibrary("tinyasr_jni")
                loaded = true
            }
        }
    }

    fun version(): Int {
        ensureLoaded()
        return nativeVersion()
    }

    /// Pins the calling thread to the device's big CPU cores (when `/sys/devices/system/cpu/cpu*/cpu_capacity`
    /// is readable) and returns the number of big cores found (0 if unknown / not pinned).
    fun pinToBigCores(): Int {
        ensureLoaded()
        return nativePinToBigCores()
    }

    @JvmStatic private external fun nativeVersion(): Int
    @JvmStatic private external fun nativePinToBigCores(): Int
    @JvmStatic internal external fun nativeLoadFile(asrPath: String, vadPath: String, threads: Int, errorOut: Array<String?>): Long
    @JvmStatic internal external fun nativeFreeModels(handle: Long)
    @JvmStatic internal external fun nativeLangs(handle: Long): Array<String>
    @JvmStatic internal external fun nativeSessionNew(modelsHandle: Long, lang: String, beam: Int, lowCpu: Boolean, errorOut: Array<String?>): Long
    @JvmStatic internal external fun nativeSessionPush(sessionHandle: Long, pcm: FloatArray, offset: Int, length: Int): String?
    @JvmStatic internal external fun nativeSessionFinish(sessionHandle: Long): String?
    @JvmStatic internal external fun nativeSessionFree(sessionHandle: Long)
}

/// Loaded TinyASR recognizer + Silero VAD models. Read-only once loaded; close when no longer needed.
class TinyAsrModels private constructor(
    @Volatile private var handle: Long,
) : Closeable {

    val languages: List<String>
        get() {
            val h = handle
            if (h == 0L) return emptyList()
            return TinyAsrNative.nativeLangs(h).toList()
        }

    fun newSession(lang: String, beam: Int = 0, lowCpu: Boolean = false): TinyAsrSession {
        val h = handle
        check(h != 0L) { "TinyAsrModels is closed" }
        val err = arrayOfNulls<String>(1)
        val sessionHandle = TinyAsrNative.nativeSessionNew(h, lang, beam, lowCpu, err)
        if (sessionHandle == 0L) {
            throw IllegalStateException(err[0] ?: "Failed to create TinyASR session for '$lang'")
        }
        return TinyAsrSession(sessionHandle)
    }

    override fun close() {
        val h = handle
        if (h != 0L) {
            handle = 0L
            TinyAsrNative.nativeFreeModels(h)
        }
    }

    companion object {
        const val SAMPLE_RATE = 16_000

        fun load(asrFile: File, vadFile: File, threads: Int = 1): TinyAsrModels {
            TinyAsrNative.ensureLoaded()
            val err = arrayOfNulls<String>(1)
            val h = TinyAsrNative.nativeLoadFile(asrFile.absolutePath, vadFile.absolutePath, threads, err)
            if (h == 0L) {
                throw IllegalStateException(err[0] ?: "Failed to load TinyASR models")
            }
            return TinyAsrModels(h)
        }
    }
}

/// Live streaming recognition session. Not thread-safe: call from a single audio/worker thread.
class TinyAsrSession internal constructor(
    @Volatile private var handle: Long,
) : Closeable {

    fun push(pcm: FloatArray, offset: Int = 0, length: Int = pcm.size - offset): List<TinyAsrEvent> {
        val h = handle
        if (h == 0L || length <= 0) return emptyList()
        val json = TinyAsrNative.nativeSessionPush(h, pcm, offset, length) ?: return emptyList()
        return TinyAsrEvents.parse(json)
    }

    fun finish(): List<TinyAsrEvent> {
        val h = handle
        if (h == 0L) return emptyList()
        val json = TinyAsrNative.nativeSessionFinish(h) ?: return emptyList()
        return TinyAsrEvents.parse(json)
    }

    override fun close() {
        val h = handle
        if (h != 0L) {
            handle = 0L
            TinyAsrNative.nativeSessionFree(h)
        }
    }
}
