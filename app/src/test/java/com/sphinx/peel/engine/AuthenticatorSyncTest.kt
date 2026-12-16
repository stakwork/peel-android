package com.sphinx.peel.engine

import androidx.test.core.app.ApplicationProvider
import com.sphinx.peel.account.FakeWall
import com.sphinx.peel.account.KeystoreAuthenticatorStore
import com.sphinx.peel.storage.Storage
import java.io.File
import java.nio.file.Files
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/// Robolectric tests for [PreferencesFile] `peel.totp` merge, cross-device 12-word
/// recovery, tombstone sync, tamper skipping, and zero-SQLite isolation.
@RunWith(RobolectricTestRunner::class)
class AuthenticatorSyncTest {
    private val seed = "0123456789abcdef0123456789abcdef0123456789abcdef0123456789abcdef"

    private fun tempStore(wall: FakeWall = FakeWall()): Pair<KeystoreAuthenticatorStore, File> {
        val dir = Files.createTempDirectory("peel-auth-sync-").toFile()
        dir.deleteOnExit()
        val file = File(dir, "authenticator.default.v1")
        return KeystoreAuthenticatorStore(file, wall, "peel.authenticator.default".toByteArray()) to file
    }

    @Test
    fun `merge prefers strictly newer wins ties keep remote tombstones delete and corrupt items skip`() {
        val key = AuthenticatorCrypto.vaultKey(seed)

        val id1 = "11111111-1111-4111-8111-111111111111"
        val id2 = "22222222-2222-4222-8222-222222222222"
        val id3 = "33333333-3333-4333-8333-333333333333"
        val id4 = "44444444-4444-4444-8444-444444444444"
        val id5 = "55555555-5555-4555-8555-555555555555"
        val id6 = "66666666-6666-4666-8666-666666666666"

        val local1 = AuthenticatorEntry(id1, "One", "old", "JBSWY3DPEHPK3PXP", createdAt = 100, updatedAt = 100)
        val remote1 = AuthenticatorEntry(id1, "One", "new", "AAISEM2EKVTHPCEZVK54ZXPO74ABCIRT", createdAt = 100, updatedAt = 200)

        val local2 = AuthenticatorEntry(id2, "Two", "local", "JBSWY3DPEHPK3PXP", createdAt = 100, updatedAt = 150)
        val remote2 = AuthenticatorEntry(id2, "Two", "remote", "AAISEM2EKVTHPCEZVK54ZXPO74ABCIRT", createdAt = 100, updatedAt = 150)

        val local3 = AuthenticatorEntry(id3, "Three", "newer", "AAISEM2EKVTHPCEZVK54ZXPO74ABCIRT", createdAt = 100, updatedAt = 300)
        val remote3 = AuthenticatorEntry(id3, "Three", "older", "JBSWY3DPEHPK3PXP", createdAt = 100, updatedAt = 200)

        val local4 = AuthenticatorEntry(id4, "Four", "gone", "JBSWY3DPEHPK3PXP", createdAt = 100, updatedAt = 100)
        val local6 = AuthenticatorEntry(id6, "Six", "local-only", "AAISEM2EKVTHPCEZVK54ZXPO74ABCIRT", createdAt = 120, updatedAt = 120)

        val file = PreferencesFile.empty()
        file.setTipAmount(500L, 50L)
        file.setTotpItem(id1, AuthenticatorCrypto.seal(AuthenticatorSyncPayload.Live(remote1), key), 200L)
        file.setTotpItem(id2, AuthenticatorCrypto.seal(AuthenticatorSyncPayload.Live(remote2), key), 150L)
        file.setTotpItem(id3, AuthenticatorCrypto.seal(AuthenticatorSyncPayload.Live(remote3), key), 200L)
        file.setTotpItem(id4, AuthenticatorCrypto.seal(AuthenticatorSyncPayload.Deleted(id4), key), 250L)
        // Corrupt remote ciphertext must be skipped without aborting sync.
        file.setTotpItem(id5, "v1:AAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA", 999L)

        val localVault = AuthenticatorVaultData(entries = listOf(local1, local2, local3, local4, local6))
        val merge = localVault.mergeInto(file, key)

        assertTrue(merge.vaultChanged)
        assertEquals("new", merge.vault.entries.first { it.id == id1 }.account)
        assertEquals("remote", merge.vault.entries.first { it.id == id2 }.account)
        assertEquals("newer", merge.vault.entries.first { it.id == id3 }.account)
        assertNull(merge.vault.entries.firstOrNull { it.id == id4 })
        assertEquals(250L, merge.vault.tombstones.first { it.id == id4 }.updatedAt)
        assertEquals("local-only", merge.vault.entries.first { it.id == id6 }.account)
        assertEquals(listOf(id3, id6), merge.uploadedIds)

        // Other preferences survive untouched, and preferences file re-parses cleanly.
        val reparsed = PreferencesFile.parse(file.text())
        assertEquals(500L to 50L, reparsed.tipAmount())
        // Re-uploaded id3 decrypts to local3 ("newer").
        val id3Item = reparsed.totpItems().single { it.id == id3 }
        assertEquals(300L, id3Item.dateSeconds)
        val openedId3 = AuthenticatorCrypto.open(id3Item.sealedValue, id3, id3Item.dateSeconds, key)
        assertEquals(AuthenticatorSyncPayload.Live(local3), openedId3)
    }

    @Test
    fun `two devices with same seed sync add and tombstone delete with zero secrets in SQLite`() {
        val secret = "AAISEM2EKVTHPCEZVK54ZXPO74ABCIRT"
        val key = AuthenticatorCrypto.vaultKey(seed)
        val (storeA, _) = tempStore()
        val (storeB, _) = tempStore()

        val uri = TotpUri.create("Stadeum DevOps", "tom@stakwork.com", secret)
        val (vaultA1, added) = AuthenticatorVaultData.load(storeA).adding(uri, nowSeconds = 1_765_843_200L)
        vaultA1.save(storeA)

        // Device A uploads to shared encrypted preferences file.
        val sharedFile = PreferencesFile.empty()
        val mergeA1 = AuthenticatorVaultData.load(storeA).mergeInto(sharedFile, key)
        assertEquals(listOf(added.id), mergeA1.uploadedIds)
        assertFalse("preferences file must not contain plaintext secret", sharedFile.text().contains(secret))

        // Device B restores from the preferences file using the same seed.
        val parsedOnB = PreferencesFile.parse(sharedFile.text())
        val mergeB1 = AuthenticatorVaultData.load(storeB).mergeInto(parsedOnB, key)
        assertTrue(mergeB1.vaultChanged)
        assertEquals(listOf(added.id), mergeB1.appliedIds)
        assertTrue(mergeB1.uploadedIds.isEmpty())
        mergeB1.vault.save(storeB)

        val restoredEntries = AuthenticatorVaultData.load(storeB).sortedEntries
        assertEquals(1, restoredEntries.size)
        assertEquals(added, restoredEntries[0])
        assertEquals(
            TotpGenerator.code(added, 1_765_843_200L),
            TotpGenerator.code(restoredEntries[0], 1_765_843_200L),
        )

        // Device A deletes entry -> tombstone syncs -> Device B removes it.
        val vaultA2 = AuthenticatorVaultData.load(storeA).deleting(added.id, nowSeconds = 1_765_843_250L)
        vaultA2.save(storeA)
        val fileAfterDelete = PreferencesFile.parse(sharedFile.text())
        val mergeA2 = vaultA2.mergeInto(fileAfterDelete, key)
        assertEquals(listOf(added.id), mergeA2.uploadedIds)

        val mergeB2 = AuthenticatorVaultData.load(storeB).mergeInto(PreferencesFile.parse(fileAfterDelete.text()), key)
        assertTrue(mergeB2.vaultChanged)
        mergeB2.vault.save(storeB)
        assertTrue(AuthenticatorVaultData.load(storeB).entries.isEmpty())
        assertEquals(1, AuthenticatorVaultData.load(storeB).tombstones.size)

        // Verify a real Robolectric Storage SQLite database has zero peel.totp rows or secrets.
        val storage = Storage(ApplicationProvider.getApplicationContext(), account = "auth-iso-${System.nanoTime()}")
        val db = storage.readableDatabase
        val cursor = db.rawQuery("SELECT key, value FROM setting", null)
        cursor.use {
            while (it.moveToNext()) {
                val k = it.getString(0) ?: ""
                val v = it.getString(1) ?: ""
                assertFalse(k.contains("totp", ignoreCase = true))
                assertFalse(v.contains(secret))
            }
        }
        storage.close()
    }
}
