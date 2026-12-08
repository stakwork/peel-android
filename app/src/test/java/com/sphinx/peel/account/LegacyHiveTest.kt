package com.sphinx.peel.account

import androidx.test.core.app.ApplicationProvider
import com.sphinx.peel.engine.WalletConnection
import com.sphinx.peel.storage.Setting
import com.sphinx.peel.storage.Storage
import java.io.File
import java.nio.file.Files
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/// What an earlier build kept of Hive goes once the account opens ([LegacyHive.forget], docs/phases/65-stadeum-only.md): the
/// wallet's grants to the workspaces the kept pairing names, read from it first; then the pairing; then the apps pinned from Hive.
/// Never a linked box's grants, a public app's, or another workspace's; never a token read out.
@RunWith(RobolectricTestRunner::class)
class LegacyHiveTest {
    private val folder: File = Files.createTempDirectory("hive").toFile()
    private val storage = Storage(ApplicationProvider.getApplicationContext(), account = "test-${System.nanoTime()}")

    @After fun cleanUp() {
        folder.deleteRecursively()
    }

    /// A pairing as an earlier build kept it (`HiveLink.toJson`): two workspaces with their tokens, and one entry that is no peer id.
    private val pairing = """{"hive":"https://hive.sphinx.chat","credential":"hivedev_secret","deviceID":"d1","deviceName":"Phone",
        "actor":"ada","renewedAt":"2026-12-01T00:00:00Z","peers":[
        {"id":"acme","baseUrl":"https://acme.example.com","token":"strut-acme-token"},
        {"id":"globex","baseUrl":"https://globex.example.com","token":"strut-globex-token","label":"Globex"},
        {"id":"box:https://strut.peel.example.com","baseUrl":"https://x","token":"t"},
        {"baseUrl":"https://nameless.example.com","token":"t"}]}"""

    private fun kept(text: String? = pairing, wall: FakeWall = FakeWall()): Pair<LegacyHive.Kept, File> {
        val file = File(folder, "hive.default.v1")
        val aad = "peel.hive.default".toByteArray()
        text?.let { file.writeBytes(wall.wrap(it.toByteArray(), aad)) }
        return LegacyHive.Kept(file, wall, aad) to file
    }

    private fun grant(key: String) = storage.saveWalletConnection(WalletConnection(key, "board", "Board", "example.com", createdAt = 1))
    private fun grants() = storage.walletConnections().map { it.key }.toSet()

    @Test fun `the pairing names its workspaces, and nothing else of it is read`() {
        assertEquals(setOf("acme", "globex"), LegacyHive.workspaceIds(pairing))
        assertEquals(emptySet<String>(), LegacyHive.workspaceIds("not a pairing"))
        assertEquals(emptySet<String>(), LegacyHive.workspaceIds("""{"peers":"acme"}"""))
        val (kept, _) = kept()
        assertEquals(setOf("acme", "globex"), kept.workspaces())
        // Nothing kept, or a key that no longer opens it: none.
        assertEquals(emptySet<String>(), kept(text = null).first.workspaces())
        assertEquals(emptySet<String>(), kept(wall = FakeWall().apply { unwrapError = IllegalStateException("gone") }).first.workspaces())
    }

    @Test fun `what an earlier build kept of Hive goes, and nothing of a box's`() {
        val workspaces = listOf("org:acme", "org:globex")
        val others = listOf("org:initech", "org:box:https://strut.peel.example.com", "origin:https://shop.example.com", "credit:org:acme")
        (workspaces + others).forEach(::grant)
        storage.apply(Storage.Commit(settings = mapOf(Setting.PINNED_APP_RECORDS to """[{"id":"@acme/board"}]""")))
        val wall = FakeWall()
        val (kept, file) = kept(wall = wall)

        LegacyHive.forget(kept, storage)
        assertEquals(others.toSet(), grants())
        assertFalse(file.exists())
        assertNull(storage.value(Setting.PINNED_APP_RECORDS))

        // Again, with all of it gone: nothing changes.
        LegacyHive.forget(kept, storage)
        assertEquals(others.toSet(), grants())
    }

    /// A pairing whose key is gone cannot name its workspaces: it goes, and their grants stay (nothing tells them from another's).
    @Test fun `a pairing that cannot be read goes, naming nothing`() {
        grant("org:acme")
        val (kept, file) = kept(wall = FakeWall().apply { unwrapError = IllegalStateException("gone") })
        LegacyHive.forget(kept, storage)
        assertFalse(file.exists())
        assertTrue("org:acme" in grants())
    }
}
