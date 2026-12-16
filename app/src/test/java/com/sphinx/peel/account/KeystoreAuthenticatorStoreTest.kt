package com.sphinx.peel.account

import com.sphinx.peel.engine.AuthenticatorVaultData
import com.sphinx.peel.engine.TotpUri
import java.io.File
import java.nio.file.Files
import java.nio.file.attribute.PosixFilePermissions
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

/// Pure-JVM tests for [KeystoreAuthenticatorStore] behind a fake [KeyWall]:
/// encryption on disk, AAD binding, owner-only file permissions, error propagation,
/// and complete wipe on account delete.
class KeystoreAuthenticatorStoreTest {
    private fun tempFile(): File {
        val dir = Files.createTempDirectory("peel-auth-store-").toFile()
        dir.deleteOnExit()
        return File(dir, "authenticator.default.v1")
    }

    @Test
    fun `round trips encrypted vault never writes plaintext secrets and enforces owner only permissions`() {
        val file = tempFile()
        val wall = FakeWall()
        val aad = "peel.authenticator.default".toByteArray(Charsets.UTF_8)
        val store = KeystoreAuthenticatorStore(file, wall, aad)

        assertNull(store.read())
        assertTrue(AuthenticatorVaultData.load(store).entries.isEmpty())

        val secret = "AAISEM2EKVTHPCEZVK54ZXPO74ABCIRT"
        val (vault, saved) = AuthenticatorVaultData().adding(
            TotpUri.create("Stadeum DevOps", "tom@stakwork.com", secret),
            nowSeconds = 1_765_843_200L,
        )
        vault.save(store)

        assertTrue(file.exists())
        val rawOnDisk = String(file.readBytes(), Charsets.ISO_8859_1)
        assertFalse("plaintext secret must never appear on disk", rawOnDisk.contains(secret))
        assertFalse("plaintext issuer must never appear on disk", rawOnDisk.contains("Stadeum DevOps"))

        val perms = PosixFilePermissions.toString(Files.getPosixFilePermissions(file.toPath()))
        assertEquals("rw-------", perms)

        val reloaded = AuthenticatorVaultData.load(store)
        assertEquals(listOf(saved), reloaded.entries)
    }

    @Test
    fun `wrong AAD or unavailable keystore fails unwrap`() {
        val file = tempFile()
        val wall = FakeWall()
        val storeA = KeystoreAuthenticatorStore(file, wall, "peel.authenticator.a".toByteArray(Charsets.UTF_8))
        val storeB = KeystoreAuthenticatorStore(file, wall, "peel.authenticator.b".toByteArray(Charsets.UTF_8))

        val (vault, _) = AuthenticatorVaultData().adding(
            TotpUri.create("GitHub", "alice", "JBSWY3DPEHPK3PXP"),
            nowSeconds = 100L,
        )
        vault.save(storeA)

        try {
            storeB.read()
            fail("Expected AAD mismatch failure")
        } catch (_: Exception) {
            // expected
        }

        wall.broken = true
        try {
            storeA.read()
            fail("Expected keystore failure")
        } catch (_: Exception) {
            // expected
        }
    }

    @Test
    fun `delete wipes file and keystore key`() {
        val file = tempFile()
        val wall = FakeWall()
        val aad = "peel.authenticator.default".toByteArray(Charsets.UTF_8)
        val store = KeystoreAuthenticatorStore(file, wall, aad)

        val (vault, _) = AuthenticatorVaultData().adding(
            TotpUri.create("GitHub", "alice", "JBSWY3DPEHPK3PXP"),
            nowSeconds = 100L,
        )
        vault.save(store)
        assertTrue(file.exists())

        val ciphertextBeforeDelete = file.readBytes()
        store.delete()

        assertFalse(file.exists())
        assertNull(store.read())

        // Even if the old ciphertext were restored to disk, deleting the key makes it unreadable.
        file.writeBytes(ciphertextBeforeDelete)
        try {
            store.read()
            fail("Old ciphertext must not unwrap after key deletion")
        } catch (_: Exception) {
            // expected
        }
    }
}
