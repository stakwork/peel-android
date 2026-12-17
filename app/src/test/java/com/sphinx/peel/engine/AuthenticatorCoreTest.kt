package com.sphinx.peel.engine

import com.sphinx.peel.diagnostics.MiniJson
import com.sphinx.peel.diagnostics.bool
import com.sphinx.peel.diagnostics.int
import com.sphinx.peel.diagnostics.long
import com.sphinx.peel.diagnostics.str
import com.sphinx.peel.ui.authenticator.AuthenticatorLinkError
import com.sphinx.peel.ui.authenticator.AuthenticatorLinkOutcome
import com.sphinx.peel.ui.authenticator.parseAuthenticatorLink
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

/// Pure-JVM tests verifying byte-for-byte cross-platform parity against
/// `authenticator-vectors.json` (copied verbatim from `stakwork/peel` Item 1),
/// plus duplicate/conflict handling, tombstones, formatting, and non-leakage.
class AuthenticatorCoreTest {
    @Suppress("UNCHECKED_CAST")
    private val vectors: Map<String, Any?> = MiniJson.parseObject(
        javaClass.getResource("/authenticator-vectors.json")!!.readText(),
    )!!

    @Suppress("UNCHECKED_CAST")
    private fun obj(map: Map<String, Any?>, key: String): Map<String, Any?> = map[key] as Map<String, Any?>

    @Suppress("UNCHECKED_CAST")
    private fun list(map: Map<String, Any?>, key: String): List<Map<String, Any?>> =
        (map[key] as List<*>).map { it as Map<String, Any?> }

    private fun hexToBytes(hex: String): ByteArray =
        ByteArray(hex.length / 2) {
            ((Character.digit(hex[it * 2], 16) shl 4) + Character.digit(hex[it * 2 + 1], 16)).toByte()
        }

    private fun bytesToHex(bytes: ByteArray): String =
        bytes.joinToString("") { "%02x".format(it.toInt() and 0xFF) }

    @Test
    fun `conformance vectors file is complete`() {
        assertEquals(1, vectors.int("version"))
        assertEquals(18, list(vectors, "totp_rfc6238").size)
        assertTrue(list(vectors, "totp_standard_6digit").size >= 8)
        assertTrue(list(obj(vectors, "base32"), "valid").size >= 8)
        assertTrue(list(obj(vectors, "base32"), "invalid").size >= 10)
        assertTrue(list(obj(vectors, "otpauth_uri"), "valid").size >= 8)
        assertTrue(list(obj(vectors, "otpauth_uri"), "invalid").size >= 15)
        assertTrue(list(vectors, "hkdf_vault_key").size >= 2)
        assertTrue(list(obj(vectors, "vault_seal"), "tampered").size >= 8)
    }

    @Test
    fun `totp matches all RFC 6238 and standard 6-digit vectors`() {
        val all = list(vectors, "totp_rfc6238") + list(vectors, "totp_standard_6digit")
        for (v in all) {
            val name = v.str("name")!!
            val alg = TotpAlgorithm.fromWire(v.str("algorithm")!!)!!
            val digits = v.int("digits")!!
            val period = v.int("period")!!
            val timestamp = v.long("timestamp")!!
            val expected = v.str("expected")!!
            val secretBytes = hexToBytes(v.str("secret_hex")!!)
            val secretBase32 = v.str("secret_base32")!!

            val fromBytes = TotpGenerator.code(secretBytes, alg, digits, period, timestamp)
            val fromBase32 = TotpGenerator.code(secretBase32, alg, digits, period, timestamp)
            assertEquals("$name (raw bytes)", expected, fromBytes)
            assertEquals("$name (base32)", expected, fromBase32)
        }
    }

    @Test
    fun `base32 matches all valid and rejects all invalid vectors`() {
        val base32 = obj(vectors, "base32")
        for (v in list(base32, "valid")) {
            val name = v.str("name")!!
            val input = v.str("input")!!
            val decoded = Base32.decode(input)
            assertEquals("$name hex", v.str("expected_hex"), bytesToHex(decoded))
            assertEquals("$name normalized", v.str("normalized"), Base32.normalize(input))
            assertEquals("$name encode round-trip", v.str("normalized"), Base32.encode(decoded))
        }
        for (v in list(base32, "invalid")) {
            val name = v.str("name")!!
            val input = v.str("input")!!
            try {
                Base32.decode(input)
                fail("Expected Base32 failure for $name ($input)")
            } catch (_: Base32.Base32Exception) {
                // expected
            }
        }
    }

    @Test
    fun `otpauth URI matches all valid and rejects all invalid vectors`() {
        val otpauth = obj(vectors, "otpauth_uri")
        for (v in list(otpauth, "valid")) {
            val name = v.str("name")!!
            val parsed = TotpUri.parse(v.str("uri")!!)
            val exp = obj(v, "expected")
            assertEquals("$name issuer", exp.str("issuer"), parsed.issuer)
            assertEquals("$name account", exp.str("account"), parsed.account)
            assertEquals("$name secret", exp.str("secret"), parsed.secret)
            assertEquals("$name algorithm", exp.str("algorithm"), parsed.algorithm.wireName)
            assertEquals("$name digits", exp.int("digits"), parsed.digits)
            assertEquals("$name period", exp.int("period"), parsed.period)
            assertEquals("$name weak_secret", exp.bool("weak_secret"), parsed.isWeakSecret)
        }
        for (v in list(otpauth, "invalid")) {
            val name = v.str("name")!!
            val expectedReason = v.str("reason")!!
            try {
                TotpUri.parse(v.str("uri")!!)
                fail("Expected TotpUriException($expectedReason) for $name")
            } catch (e: TotpUriException) {
                assertEquals(name, expectedReason, e.error.reasonCode)
                if (e.error == TotpUriError.HOTP_UNSUPPORTED) {
                    assertEquals("Counter-based (HOTP) codes aren't supported yet.", e.error.message)
                }
            }
        }
    }

    @Test
    fun `HKDF vault key matches conformance vectors and is domain separated from CallHandoff`() {
        val hkdfVectors = list(vectors, "hkdf_vault_key")
        for (v in hkdfVectors) {
            val name = v.str("name")!!
            val key = AuthenticatorCrypto.vaultKey(v.str("seed")!!)
            assertEquals(name, v.str("expected_key_hex"), bytesToHex(key))
        }
        val seed = hkdfVectors[0].str("seed")!!
        val vaultKeyHex = bytesToHex(AuthenticatorCrypto.vaultKey(seed))
        val handoffKeyHex = bytesToHex(
            CallHandoff.hkdf(seed.toByteArray(Charsets.UTF_8), "peel call handoff v1".toByteArray(Charsets.UTF_8), 32),
        )
        assertNotEquals(vaultKeyHex, handoffKeyHex)
    }

    @Test
    fun `AES-GCM seal open and tamper vectors match Swift byte for byte`() {
        val sealVectors = obj(vectors, "vault_seal")

        // Live entry: exact sorted-key JSON + exact fixed-nonce seal + decrypt Swift-sealed ciphertext
        val live = obj(sealVectors, "live")
        val liveKey = AuthenticatorCrypto.vaultKey(live.str("seed")!!)
        assertEquals(live.str("key_hex"), bytesToHex(liveKey))
        val liveNonce = hexToBytes(live.str("nonce_hex")!!)
        val liveEntry = AuthenticatorEntry(
            id = live.str("entry_id")!!,
            issuer = "Stadeum DevOps",
            account = "tom@stakwork.com",
            secret = "JBSWY3DPEHPK3PXP",
            algorithm = TotpAlgorithm.SHA1,
            digits = 6,
            period = 30,
            createdAt = 1_765_843_200L,
            updatedAt = 1_765_843_200L,
        )
        val encodedLive = String(AuthenticatorCrypto.encodePayload(AuthenticatorSyncPayload.Live(liveEntry)), Charsets.UTF_8)
        assertEquals(live.str("plaintext_json"), encodedLive)
        val sealedLive = AuthenticatorCrypto.seal(AuthenticatorSyncPayload.Live(liveEntry), liveKey, liveNonce)
        assertEquals(live.str("sealed_value"), sealedLive)
        val openedLive = AuthenticatorCrypto.open(
            sealed = live.str("sealed_value")!!,
            entryId = live.str("entry_id")!!,
            updatedAt = 1_765_843_200L,
            key = liveKey,
        )
        assertEquals(AuthenticatorSyncPayload.Live(liveEntry), openedLive)

        // Deleted tombstone: exact sorted-key JSON (no secret) + exact fixed-nonce seal + open Swift tombstone
        val deleted = obj(sealVectors, "deleted")
        val deletedKey = AuthenticatorCrypto.vaultKey(deleted.str("seed")!!)
        val deletedNonce = hexToBytes(deleted.str("nonce_hex")!!)
        val encodedDeleted = String(
            AuthenticatorCrypto.encodePayload(AuthenticatorSyncPayload.Deleted(deleted.str("entry_id")!!)),
            Charsets.UTF_8,
        )
        assertEquals(deleted.str("plaintext_json"), encodedDeleted)
        assertFalse(encodedDeleted.contains("secret"))
        val sealedDeleted = AuthenticatorCrypto.seal(
            AuthenticatorSyncPayload.Deleted(deleted.str("entry_id")!!),
            deletedKey,
            deletedNonce,
        )
        assertEquals(deleted.str("sealed_value"), sealedDeleted)
        val openedDeleted = AuthenticatorCrypto.open(
            sealed = deleted.str("sealed_value")!!,
            entryId = deleted.str("entry_id")!!,
            updatedAt = 1_765_843_250L,
            key = deletedKey,
        )
        assertEquals(AuthenticatorSyncPayload.Deleted(deleted.str("entry_id")!!), openedDeleted)

        // Every tampered case must fail authentication / validation
        for (bad in list(sealVectors, "tampered")) {
            val name = bad.str("name")!!
            val key = AuthenticatorCrypto.vaultKey(bad.str("seed")!!)
            try {
                AuthenticatorCrypto.open(
                    sealed = bad.str("sealed_value")!!,
                    entryId = bad.str("entry_id")!!,
                    updatedAt = 1_765_843_200L,
                    key = key,
                )
                fail("Expected tampered vector '$name' to fail open()")
            } catch (e: AuthenticatorVaultException) {
                assertEquals(name, AuthenticatorVaultError.INVALID_SEALED_ENVELOPE, e.error)
            }
        }
    }

    @Test
    fun `countdown formatting clock skew and HTTP Date parsing`() {
        assertEquals(30, TotpGenerator.remainingSeconds(0L, 30))
        assertEquals(1, TotpGenerator.remainingSeconds(29_000L, 30))
        assertEquals(30, TotpGenerator.remainingSeconds(30_000L, 30))
        assertEquals(0.5f, TotpGenerator.progress(15_000L, 30), 0.0001f)
        assertEquals("123 456", TotpGenerator.formatCode("123456"))
        assertEquals("1234 5678", TotpGenerator.formatCode("12345678"))

        val server = 1_765_843_200L
        assertFalse(TotpGenerator.hasSignificantClockSkew(server + 15L, server))
        assertTrue(TotpGenerator.hasSignificantClockSkew(server + 16L, server))
        assertTrue(TotpGenerator.hasSignificantClockSkew(server - 20L, server))

        assertEquals(1_797_408_903L, TotpGenerator.parseHttpDateEpochSeconds("Tue, 16 Dec 2026 08:15:03 GMT"))
    }

    @Test
    fun `secrets never appear in toString`() {
        val secret = "AAISEM2EKVTHPCEZVK54ZXPO74ABCIRT"
        val uri = TotpUri.create("Stadeum DevOps", "tom@stakwork.com", secret)
        val entry = AuthenticatorEntry(
            id = "550e8400-e29b-41d4-a716-446655440000",
            issuer = uri.issuer,
            account = uri.account,
            secret = uri.secret,
            createdAt = 100L,
            updatedAt = 100L,
        )
        assertFalse(uri.toString().contains(secret))
        assertFalse(entry.toString().contains(secret))
    }

    @Test
    fun `duplicate and conflict resolution never silently overwrites`() {
        var vault = AuthenticatorVaultData()
        val first = TotpUri.create("GitHub", "alice@example.com", "JBSWY3DPEHPK3PXP")
        val (v1, saved) = vault.adding(first, nowSeconds = 1_000L)
        vault = v1

        // Exact duplicate (case-insensitive label + same secret) is refused even with KeepBoth.
        val sameDiffCase = TotpUri.create("github", "ALICE@example.com", "jbswy3dpehpk3pxp")
        assertEquals(AuthenticatorConflict.ExactDuplicate(saved), vault.conflictFor(sameDiffCase))
        for (res in listOf(AuthenticatorConflictResolution.RejectOnConflict, AuthenticatorConflictResolution.KeepBoth)) {
            try {
                vault.adding(sameDiffCase, resolution = res)
                fail("Expected ExactDuplicate for $res")
            } catch (e: AuthenticatorVaultException) {
                assertEquals(AuthenticatorVaultError.EXACT_DUPLICATE, e.error)
            }
        }

        // Same label, different secret: refused by default (never silent overwrite).
        val rotated = TotpUri.create("GitHub", "alice@example.com", "AAISEM2EKVTHPCEZVK54ZXPO74ABCIRT")
        assertEquals(AuthenticatorConflict.SameLabelDifferentSecret(saved), vault.conflictFor(rotated))
        try {
            vault.adding(rotated, resolution = AuthenticatorConflictResolution.RejectOnConflict)
            fail("Expected LabelConflict")
        } catch (e: AuthenticatorVaultException) {
            assertEquals(AuthenticatorVaultError.LABEL_CONFLICT, e.error)
        }
        assertEquals(1, vault.entries.size)
        assertEquals(first.secret, vault.entries[0].secret)

        // KeepBoth adds a second entry with a new UUID.
        val (v2, kept) = vault.adding(rotated, resolution = AuthenticatorConflictResolution.KeepBoth, nowSeconds = 1_010L)
        vault = v2
        assertEquals(2, vault.entries.size)
        assertNotEquals(saved.id, kept.id)

        // Replace updates the target entry in place and bumps updatedAt monotonically.
        val third = TotpUri.create("GitHub", "alice@example.com", "GEZDGNBVGY3TQOJQGEZDGNBVGY3TQOJQ")
        val (v3, replaced) = vault.adding(third, resolution = AuthenticatorConflictResolution.Replace(saved.id), nowSeconds = 999L)
        vault = v3
        assertEquals(saved.id, replaced.id)
        assertEquals(third.secret, replaced.secret)
        assertEquals(1_001L, replaced.updatedAt)

        // Delete records a secret-free tombstone with monotonically bumped updatedAt.
        val v4 = vault.deleting(saved.id, nowSeconds = 500L)
        assertTrue(v4.entries.none { it.id == saved.id })
        assertEquals(1_002L, v4.tombstones.single { it.id == saved.id }.updatedAt)
        assertFalse(v4.encodeJson().contains(third.secret))
    }

    @Test
    fun `parseAuthenticatorLink handles valid totp migration refusal and hotp refusal without leaking`() {
        val valid = parseAuthenticatorLink(
            "otpauth://totp/Stadeum%20DevOps:tom%40stakwork.com?secret=JBSWY3DPEHPK3PXP&issuer=Stadeum%20DevOps",
        )
        assertTrue(valid is AuthenticatorLinkOutcome.Parsed)

        val migration = parseAuthenticatorLink("otpauth-migration://offline?data=CjEKCkhlbGxvSECRET")
        assertEquals(AuthenticatorLinkOutcome.Refused(AuthenticatorLinkError.MigrationUnsupported), migration)

        val hotp = parseAuthenticatorLink("otpauth://hotp/GitHub:alice?secret=JBSWY3DPEHPK3PXP&counter=1")
        assertEquals(AuthenticatorLinkOutcome.Refused(AuthenticatorLinkError.UriError(TotpUriError.HOTP_UNSUPPORTED)), hotp)
    }
}
