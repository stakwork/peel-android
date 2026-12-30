package com.sphinx.peel.engine

import android.content.Context
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.IOException
import java.io.InputStream
import java.security.DigestInputStream
import java.security.MessageDigest
import java.util.Locale
import java.util.concurrent.TimeUnit
import java.util.zip.GZIPInputStream

/// One downloadable TinyASR artifact (a `.tzf.gz` language pack or `silero_vad.onnx.gz`).
data class TinyAsrArtifact(
    val fileName: String,
    val gzFileName: String,
    val sha256Gz: String,
    val gzSizeBytes: Long,
) {
    fun downloadUrl(baseUrl: String = TinyAsrCatalog.BASE_URL): String = "$baseUrl$gzFileName"
}

/// A TinyASR language pack and the language codes it recognizes.
data class TinyAsrPack(
    val id: String,
    val artifact: TinyAsrArtifact,
    val languages: List<String>,
)

/// Resolved model selection for a device locale: which pack to download and which single language code to pass
/// to `tinyasr_session_new` (TinyASR requires one language per session).
data class TinyAsrSelection(
    val pack: TinyAsrPack,
    val language: String,
)

/// Pinned catalog of TinyASR models hosted on Hugging Face (`TelegramMessenger/TinyASR`, Apache-2.0).
object TinyAsrCatalog {
    const val BASE_URL = "https://huggingface.co/TelegramMessenger/TinyASR/resolve/main/models/"

    val VAD = TinyAsrArtifact(
        fileName = "silero_vad.onnx",
        gzFileName = "silero_vad.onnx.gz",
        sha256Gz = "4f4fd094f7d05a852d037c5c190c91fd2c0b87047f4f788da63ad7322e7fbc13",
        gzSizeBytes = 1_936_861L,
    )

    val EN_RU_UK = TinyAsrPack(
        id = "en-ru-uk",
        artifact = TinyAsrArtifact(
            fileName = "en-ru-uk.tzf",
            gzFileName = "en-ru-uk.tzf.gz",
            sha256Gz = "5215d4e6c90b9c119f1267862d83833ba5b6ea9c28c5df4ebefe4265e26f2f53",
            gzSizeBytes = 33_400_935L,
        ),
        languages = listOf("en", "ru", "uk"),
    )

    val EN_ES_IT_PT = TinyAsrPack(
        id = "en-es-it-pt",
        artifact = TinyAsrArtifact(
            fileName = "en-es-it-pt.tzf",
            gzFileName = "en-es-it-pt.tzf.gz",
            sha256Gz = "7f2dcfcf16abd076769291aff538afa48ae08697c1ec69b90c7b9896f28b2e20",
            gzSizeBytes = 32_201_841L,
        ),
        languages = listOf("es", "it", "pt"),
    )

    val FR_DE = TinyAsrPack(
        id = "fr-de",
        artifact = TinyAsrArtifact(
            fileName = "fr-de.tzf",
            gzFileName = "fr-de.tzf.gz",
            sha256Gz = "bad824503ae2250abab9004e36e863746e540209e01200a2294314e185a6b226",
            gzSizeBytes = 32_274_593L,
        ),
        languages = listOf("fr", "de"),
    )

    val ZH = TinyAsrPack(
        id = "zh",
        artifact = TinyAsrArtifact(
            fileName = "zh.tzf",
            gzFileName = "zh.tzf.gz",
            sha256Gz = "533cd1ccf30fc6f4e0308dfa81f80f0323bacc51a927c1850a24e7a8e176bb59",
            gzSizeBytes = 37_248_428L,
        ),
        languages = listOf("zh-Hans", "zh-Hant"),
    )

    /// Maps an Android [Locale] to the best matching TinyASR pack and language code, defaulting to English.
    fun forLocale(locale: Locale): TinyAsrSelection {
        val lang = locale.language.lowercase(Locale.ROOT)
        return when (lang) {
            "en" -> TinyAsrSelection(EN_RU_UK, "en")
            "ru" -> TinyAsrSelection(EN_RU_UK, "ru")
            "uk" -> TinyAsrSelection(EN_RU_UK, "uk")
            "es" -> TinyAsrSelection(EN_ES_IT_PT, "es")
            "it" -> TinyAsrSelection(EN_ES_IT_PT, "it")
            "pt" -> TinyAsrSelection(EN_ES_IT_PT, "pt")
            "fr" -> TinyAsrSelection(FR_DE, "fr")
            "de" -> TinyAsrSelection(FR_DE, "de")
            "zh" -> {
                val script = locale.script.lowercase(Locale.ROOT)
                val country = locale.country.uppercase(Locale.ROOT)
                val code = if (script == "hant" || country in setOf("TW", "HK", "MO")) "zh-Hant" else "zh-Hans"
                TinyAsrSelection(ZH, code)
            }
            else -> TinyAsrSelection(EN_RU_UK, "en")
        }
    }
}

/// HTTP download seam so [TinyAsrModelStore] is pure and JVM-testable without real network calls.
interface TinyAsrDownloadClient {
    fun download(url: String, dest: File, onBytes: (bytesRead: Long, totalBytes: Long) -> Unit)
}

class OkHttpTinyAsrDownloadClient(
    private val client: OkHttpClient = OkHttpClient.Builder()
        .connectTimeout(30, TimeUnit.SECONDS)
        .readTimeout(60, TimeUnit.SECONDS)
        .followRedirects(true)
        .followSslRedirects(true)
        .build(),
) : TinyAsrDownloadClient {
    override fun download(url: String, dest: File, onBytes: (bytesRead: Long, totalBytes: Long) -> Unit) {
        val request = Request.Builder().url(url).get().build()
        client.newCall(request).execute().use { response ->
            if (!response.isSuccessful) {
                throw IOException("HTTP ${response.code} downloading $url")
            }
            val body = response.body ?: throw IOException("Empty response body for $url")
            val total = body.contentLength()
            body.byteStream().use { input ->
                FileOutputStream(dest).use { output ->
                    val buffer = ByteArray(32 * 1024)
                    var readTotal = 0L
                    while (true) {
                        val n = input.read(buffer)
                        if (n < 0) break
                        output.write(buffer, 0, n)
                        readTotal += n
                        onBytes(readTotal, total)
                    }
                }
            }
        }
    }
}

/// Paths to the unpacked model files ready to pass to `TinyAsrModels.load`.
data class TinyAsrModelPaths(
    val asrFile: File,
    val vadFile: File,
    val language: String,
)

/// Manages on-device storage and SHA-256-verified, gzip-decompressed downloads of TinyASR models.
class TinyAsrModelStore(
    private val dir: File,
    private val baseUrl: String = TinyAsrCatalog.BASE_URL,
) {
    fun vadFile(): File = File(dir, TinyAsrCatalog.VAD.fileName)
    fun asrFile(pack: TinyAsrPack): File = File(dir, pack.artifact.fileName)

    fun isReady(pack: TinyAsrPack): Boolean =
        vadFile().let { it.isFile && it.length() > 0L } &&
            asrFile(pack).let { it.isFile && it.length() > 0L }

    /// Ensures both `silero_vad.onnx` and [selection]'s `.tzf` model are present on disk, downloading
    /// and verifying any missing file. [onProgress] receives 0..100 overall download progress.
    fun ensureReady(
        selection: TinyAsrSelection,
        client: TinyAsrDownloadClient,
        onProgress: (percent: Int) -> Unit = {},
    ): TinyAsrModelPaths {
        if (!dir.exists() && !dir.mkdirs()) {
            throw IOException("Cannot create TinyASR model directory: ${dir.absolutePath}")
        }

        val pending = buildList {
            if (!vadFile().let { it.isFile && it.length() > 0L }) add(TinyAsrCatalog.VAD)
            if (!asrFile(selection.pack).let { it.isFile && it.length() > 0L }) add(selection.pack.artifact)
        }

        if (pending.isNotEmpty()) {
            val totalExpected = pending.sumOf { it.gzSizeBytes }.coerceAtLeast(1L)
            var completedBytes = 0L
            for (artifact in pending) {
                downloadVerifyAndUnpack(artifact, client) { readBytes, _ ->
                    val pct = (((completedBytes + readBytes).coerceAtMost(totalExpected) * 100L) / totalExpected)
                        .toInt()
                        .coerceIn(0, 100)
                    onProgress(pct)
                }
                completedBytes += artifact.gzSizeBytes
            }
            onProgress(100)
        }

        return TinyAsrModelPaths(
            asrFile = asrFile(selection.pack),
            vadFile = vadFile(),
            language = selection.language,
        )
    }

    private fun downloadVerifyAndUnpack(
        artifact: TinyAsrArtifact,
        client: TinyAsrDownloadClient,
        onBytes: (Long, Long) -> Unit,
    ) {
        val gzTmp = File(dir, "${artifact.gzFileName}.tmp")
        val outTmp = File(dir, "${artifact.fileName}.tmp")
        val outFinal = File(dir, artifact.fileName)
        try {
            client.download(artifact.downloadUrl(baseUrl), gzTmp, onBytes)
            val actualSha = sha256Hex(gzTmp)
            if (!actualSha.equals(artifact.sha256Gz, ignoreCase = true)) {
                throw IOException("SHA-256 mismatch for ${artifact.gzFileName}: expected ${artifact.sha256Gz}, got $actualSha")
            }
            gunzip(gzTmp, outTmp)
            if (outFinal.exists()) outFinal.delete()
            if (!outTmp.renameTo(outFinal)) {
                throw IOException("Failed to move unpacked model into place: ${outFinal.absolutePath}")
            }
        } finally {
            if (gzTmp.exists()) gzTmp.delete()
            if (outTmp.exists()) outTmp.delete()
        }
    }

    companion object {
        fun of(context: Context): TinyAsrModelStore =
            TinyAsrModelStore(File(context.applicationContext.filesDir, "tinyasr"))

        internal fun sha256Hex(file: File): String {
            val digest = MessageDigest.getInstance("SHA-256")
            DigestInputStream(FileInputStream(file), digest).use { input ->
                val buf = ByteArray(32 * 1024)
                while (input.read(buf) >= 0) {
                    // digest updates as stream is consumed
                }
            }
            return digest.digest().joinToString("") { "%02x".format(it) }
        }

        internal fun gunzip(srcGz: File, dest: File) {
            GZIPInputStream(FileInputStream(srcGz)).use { input: InputStream ->
                FileOutputStream(dest).use { output ->
                    val buf = ByteArray(32 * 1024)
                    while (true) {
                        val n = input.read(buf)
                        if (n < 0) break
                        output.write(buf, 0, n)
                    }
                }
            }
        }
    }
}
