package com.sphinx.peel.engine

import com.sphinx.peel.tinyasr.TinyAsrEvent
import com.sphinx.peel.tinyasr.TinyAsrEvents
import com.sphinx.peel.tinyasr.TinyAsrTranscript
import com.sphinx.peel.tinyasr.TinyAsrWord
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.security.MessageDigest
import java.util.Locale
import java.util.zip.GZIPOutputStream

@RunWith(RobolectricTestRunner::class)
class TinyAsrTest {
    @get:Rule
    val tempDir = TemporaryFolder()

    @Test
    fun `parses commit, partial, replace, and eou events`() {
        val json = """
            [
              {"type":"partial","open":[{"text":"Hello","start":0.1,"end":0.4}],"tail":[{"text":"world","start":0.4,"end":0.7}]},
              {"type":"commit","words":[{"text":"Hello,","start":0.1,"end":0.4},{"text":"world.","start":0.4,"end":0.7}]},
              {"type":"eou","at":1.25,"p":0.94},
              {"type":"replace","words":[{"text":"Hello,","start":0.1,"end":0.4},{"text":"world!","start":0.4,"end":0.7}]}
            ]
        """.trimIndent()
        val events = TinyAsrEvents.parse(json)
        assertEquals(4, events.size)

        val partial = events[0] as TinyAsrEvent.Partial
        assertEquals(listOf(TinyAsrWord("Hello", 0.1f, 0.4f, false)), partial.open)
        assertEquals(listOf(TinyAsrWord("world", 0.4f, 0.7f, false)), partial.tail)

        val commit = events[1] as TinyAsrEvent.Commit
        assertEquals("Hello, world.", TinyAsrEvents.formatWords(commit.words))

        val eou = events[2] as TinyAsrEvent.Eou
        assertEquals(1.25f, eou.at, 0.001f)
        assertEquals(0.94f, eou.probability, 0.001f)

        val replace = events[3] as TinyAsrEvent.Replace
        assertEquals("Hello, world!", TinyAsrEvents.formatWords(replace.words))
    }

    @Test
    fun `formats joined CJK words without inserting spaces`() {
        val json = """
            [{"type":"commit","words":[
              {"text":"你","start":0.1,"end":0.2,"join":true},
              {"text":"好","start":0.2,"end":0.3,"join":true},
              {"text":"世界","start":0.3,"end":0.5,"join":true}
            ]}]
        """.trimIndent()
        val events = TinyAsrEvents.parse(json)
        val commit = events.single() as TinyAsrEvent.Commit
        assertEquals("你好世界", TinyAsrEvents.formatWords(commit.words))
    }

    @Test
    fun `transcript accumulates committed and partial text`() {
        val transcript = TinyAsrTranscript()
        assertNull(
            transcript.apply(
                TinyAsrEvent.Partial(
                    open = listOf(TinyAsrWord("Check", 0f, 0.2f)),
                    tail = listOf(TinyAsrWord("the", 0.2f, 0.3f)),
                ),
            ),
        )
        assertEquals("Check the", transcript.fullText())
        assertEquals("", transcript.committedText())

        assertEquals(
            "Check the balance.",
            transcript.apply(
                TinyAsrEvent.Commit(
                    listOf(
                        TinyAsrWord("Check", 0f, 0.2f),
                        TinyAsrWord("the", 0.2f, 0.3f),
                        TinyAsrWord("balance.", 0.3f, 0.6f),
                    ),
                ),
            ),
        )
        assertEquals("Check the balance.", transcript.fullText())
        assertEquals("Check the balance.", transcript.committedText())

        transcript.apply(
            TinyAsrEvent.Partial(
                open = listOf(TinyAsrWord("Then", 0.7f, 0.9f)),
                tail = listOf(TinyAsrWord("send", 0.9f, 1.1f)),
            ),
        )
        assertEquals("Check the balance. Then send", transcript.fullText())

        transcript.clear()
        assertEquals("", transcript.fullText())
    }

    @Test
    fun `locale selection maps supported languages and falls back to English`() {
        assertEquals(TinyAsrSelection(TinyAsrCatalog.EN_RU_UK, "en"), TinyAsrCatalog.forLocale(Locale.US))
        assertEquals(TinyAsrSelection(TinyAsrCatalog.EN_RU_UK, "ru"), TinyAsrCatalog.forLocale(Locale.forLanguageTag("ru-RU")))
        assertEquals(TinyAsrSelection(TinyAsrCatalog.EN_ES_IT_PT, "es"), TinyAsrCatalog.forLocale(Locale.forLanguageTag("es-MX")))
        assertEquals(TinyAsrSelection(TinyAsrCatalog.FR_DE, "de"), TinyAsrCatalog.forLocale(Locale.GERMANY))
        assertEquals(TinyAsrSelection(TinyAsrCatalog.ZH, "zh-Hans"), TinyAsrCatalog.forLocale(Locale.SIMPLIFIED_CHINESE))
        assertEquals(TinyAsrSelection(TinyAsrCatalog.ZH, "zh-Hant"), TinyAsrCatalog.forLocale(Locale.TRADITIONAL_CHINESE))
        assertEquals(TinyAsrSelection(TinyAsrCatalog.EN_RU_UK, "en"), TinyAsrCatalog.forLocale(Locale.forLanguageTag("sw-KE")))
    }

    @Test
    fun `model store downloads, verifies sha256, gunzips, and caches`() {
        val vadPlain = "fake-silero-vad-onnx-bytes".toByteArray()
        val asrPlain = "fake-tinyasr-tzf-bytes".toByteArray()
        val vadGz = gzip(vadPlain)
        val asrGz = gzip(asrPlain)

        val customPack = TinyAsrPack(
            id = "test-pack",
            artifact = TinyAsrArtifact(
                fileName = "test.tzf",
                gzFileName = "test.tzf.gz",
                sha256Gz = sha256(asrGz),
                gzSizeBytes = asrGz.size.toLong(),
            ),
            languages = listOf("en"),
        )
        // Pre-populate VAD so we can test downloading only the missing pack with its real SHA-256.
        val root = tempDir.newFolder("tinyasr-models")
        val store = TinyAsrModelStore(root, baseUrl = "https://example.invalid/models/")
        File(root, TinyAsrCatalog.VAD.fileName).writeBytes(vadPlain)

        assertFalse(store.isReady(customPack))
        val requestedUrls = mutableListOf<String>()
        val progressSeen = mutableListOf<Int>()
        val fakeClient = object : TinyAsrDownloadClient {
            override fun download(url: String, dest: File, onBytes: (Long, Long) -> Unit) {
                requestedUrls.add(url)
                dest.writeBytes(asrGz)
                onBytes(asrGz.size.toLong(), asrGz.size.toLong())
            }
        }

        val paths = store.ensureReady(TinyAsrSelection(customPack, "en"), fakeClient) { progressSeen.add(it) }
        assertTrue(store.isReady(customPack))
        assertEquals(listOf("https://example.invalid/models/test.tzf.gz"), requestedUrls)
        assertEquals("fake-tinyasr-tzf-bytes", paths.asrFile.readText())
        assertEquals("fake-silero-vad-onnx-bytes", paths.vadFile.readText())
        assertEquals("en", paths.language)
        assertTrue(progressSeen.contains(100))

        // Second call does not re-download.
        requestedUrls.clear()
        store.ensureReady(TinyAsrSelection(customPack, "en"), fakeClient)
        assertTrue(requestedUrls.isEmpty())
    }

    @Test
    fun `model store rejects sha256 mismatch and leaves no partial file`() {
        val root = tempDir.newFolder("tinyasr-bad")
        val store = TinyAsrModelStore(root, baseUrl = "https://example.invalid/models/")
        File(root, TinyAsrCatalog.VAD.fileName).writeBytes("ok".toByteArray())

        val badPack = TinyAsrPack(
            id = "bad-pack",
            artifact = TinyAsrArtifact(
                fileName = "bad.tzf",
                gzFileName = "bad.tzf.gz",
                sha256Gz = "0".repeat(64),
                gzSizeBytes = 10L,
            ),
            languages = listOf("en"),
        )
        val fakeClient = object : TinyAsrDownloadClient {
            override fun download(url: String, dest: File, onBytes: (Long, Long) -> Unit) {
                dest.writeBytes(gzip("corrupted".toByteArray()))
                onBytes(10L, 10L)
            }
        }

        try {
            store.ensureReady(TinyAsrSelection(badPack, "en"), fakeClient)
            fail("Expected IOException on SHA-256 mismatch")
        } catch (e: IOException) {
            assertTrue(e.message.orEmpty().contains("SHA-256 mismatch"))
        }
        assertFalse(store.isReady(badPack))
        assertFalse(File(root, "bad.tzf").exists())
        assertFalse(File(root, "bad.tzf.gz.tmp").exists())
    }

    private fun gzip(bytes: ByteArray): ByteArray {
        val out = ByteArrayOutputStream()
        GZIPOutputStream(out).use { it.write(bytes) }
        return out.toByteArray()
    }

    private fun sha256(bytes: ByteArray): String =
        MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }
}
