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
/// wallet's grants to Hive's workspaces first, then the pairing (file and key), then the apps pinned from Hive. Never a linked
/// box's grant or a public app's.
@RunWith(RobolectricTestRunner::class)
class LegacyHiveTest {
    private val folder: File = Files.createTempDirectory("hive").toFile()
    private val storage = Storage(ApplicationProvider.getApplicationContext(), account = "test-${System.nanoTime()}")

    @After fun cleanUp() {
        folder.deleteRecursively()
    }

    /// A Keystore key that says when it is deleted.
    private class Wall : KeyWall {
        var deleted = false
        override fun wrap(plain: ByteArray, aad: ByteArray) = plain
        override fun unwrap(wrapped: ByteArray, aad: ByteArray) = wrapped
        override fun delete() { deleted = true }
    }

    private fun kept(wall: KeyWall = Wall()): Pair<LegacyHive.Kept, File> {
        val file = File(folder, "hive.default.v1").apply { writeText("wrapped pairing") }
        return LegacyHive.Kept(file, wall) to file
    }

    private fun grant(key: String) = storage.saveWalletConnection(WalletConnection(key, "board", "Board", "example.com", createdAt = 1))
    private fun grants() = storage.walletConnections().map { it.key }.toSet()

    /// A workspace's grant is `org:` and a peer id; a box's is `org:box:<address>`, a public app's `origin:…`.
    @Test fun `a grant to a workspace is told by its key`() {
        assertTrue(LegacyHive.isWorkspaceGrant("org:acme"))
        assertTrue(LegacyHive.isWorkspaceGrant("org:acme-2.dev_x"))
        for (key in listOf("org:box:https://strut.peel.example.com", "origin:https://shop.example.com", "org:", "org:a/b", "org:acme ",
            "credit:org:acme", "org:-acme")) {
            assertFalse(key, LegacyHive.isWorkspaceGrant(key))
        }
    }

    /// Every grant to a workspace goes, named by the pairing or not; the pairing's file and key go; the pinned records go. A box's
    /// and a public app's grants stay. Again, with all of it gone, nothing changes.
    @Test fun `what an earlier build kept of Hive goes, and nothing of a box's`() {
        val workspaces = listOf("org:acme", "org:globex", "org:initech")
        val others = listOf("org:box:https://strut.peel.example.com", "origin:https://shop.example.com", "credit:org:acme")
        (workspaces + others).forEach(::grant)
        storage.apply(Storage.Commit(settings = mapOf(Setting.PINNED_APP_RECORDS to """[{"id":"@acme/board"}]""")))
        val wall = Wall()
        val (kept, file) = kept(wall)

        LegacyHive.forget(kept, storage)
        assertEquals(others.toSet(), grants())
        assertFalse(file.exists())
        assertTrue(wall.deleted)
        assertNull(storage.value(Setting.PINNED_APP_RECORDS))

        LegacyHive.forget(kept, storage)
        assertEquals(others.toSet(), grants())
    }

    /// Grants that could not be removed leave the pairing, so it is all tried again at the next open.
    @Test fun `the pairing stays while the grants could not be removed`() {
        grant("org:acme")
        val wall = Wall()
        val (kept, file) = kept(wall)
        LegacyHive.forget(kept, storage) { throw IllegalStateException("database busy") }
        assertTrue(file.exists())
        assertFalse(wall.deleted)
        LegacyHive.forget(kept, storage)
        assertFalse(file.exists())
        assertFalse("org:acme" in grants())
    }
}
