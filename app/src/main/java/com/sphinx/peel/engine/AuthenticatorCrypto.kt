package com.sphinx.peel.engine

import com.sphinx.peel.diagnostics.MiniJson
import com.sphinx.peel.diagnostics.bool
import com.sphinx.peel.diagnostics.int
import com.sphinx.peel.diagnostics.long
import com.sphinx.peel.diagnostics.str
import java.security.SecureRandom
import java.util.Base64
import javax.crypto.Cipher
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec

/// Domain-separated vault key derivation (HKDF-SHA256) and per-entry
/// AES-256-GCM sealing/opening matching Section 3 of the Peel Authenticator
/// Phase 1 contract and PeelCore's `AuthenticatorCrypto` byte-for-byte.
object AuthenticatorCrypto {
    const val PREFERENCE_KEY = "peel.totp"
    const val HKDF_INFO = "peel authenticator vault v1"
    const val ENVELOPE_PREFIX = "v1:"
    const val AAD_PREFIX = "peel.totp.v1:"

    private const val NONCE_LENGTH = 12
    private const val TAG_LENGTH_BYTES = 16
    private const val TAG_LENGTH_BITS = 128

    private val random = SecureRandom()

    /// Derives the 256-bit Authenticator vault key from `Engine.seed` (the
    /// 64-char lowercase hex string from `mnemonicToSeed`), with empty salt
    /// and info `"peel authenticator vault v1"`.
    /// Callers should zero the returned key bytes after use.
    fun vaultKey(seed: String): ByteArray {
        val ikm = seed.toByteArray(Charsets.UTF_8)
        return try {
            CallHandoff.hkdf(ikm, HKDF_INFO.toByteArray(Charsets.UTF_8), 32)
        } finally {
            ikm.fill(0)
        }
    }

    /// Additional authenticated data binding the ciphertext to its version and entry id.
    fun aad(entryId: String): ByteArray = "$AAD_PREFIX$entryId".toByteArray(Charsets.UTF_8)

    /// Encodes a live entry or tombstone into canonical sorted-key compact JSON
    /// (matching Swift `JSONEncoder` with `[.sortedKeys, .withoutEscapingSlashes]`).
    fun encodePayload(payload: AuthenticatorSyncPayload): ByteArray {
        val map: Map<String, Any?> = when (payload) {
            is AuthenticatorSyncPayload.Live -> {
                val e = payload.entry
                mapOf(
                    "v" to 1,
                    "id" to e.id,
                    "issuer" to e.issuer,
                    "account" to e.account,
                    "secret" to e.secret,
                    "algorithm" to e.algorithm.wireName,
                    "digits" to e.digits,
                    "period" to e.period,
                    "createdAt" to e.createdAt,
                    "deleted" to false,
                )
            }
            is AuthenticatorSyncPayload.Deleted -> mapOf(
                "v" to 1,
                "id" to payload.id,
                "deleted" to true,
            )
        }
        return MiniJson.write(map).toByteArray(Charsets.UTF_8)
    }

    /// Seals `payload` with AES-256-GCM and formats `"v1:" + base64url_nopad(nonce || ct || tag)`.
    /// `nonce` is null in production (fresh random 12-byte nonce per write) and
    /// injectable for cross-platform conformance vector testing.
    fun seal(
        payload: AuthenticatorSyncPayload,
        key: ByteArray,
        nonce: ByteArray? = null,
    ): String {
        val plaintext = encodePayload(payload)
        return try {
            sealRaw(plaintext, payload.id, key, nonce)
        } finally {
            plaintext.fill(0)
        }
    }

    internal fun sealRaw(
        plaintext: ByteArray,
        entryId: String,
        key: ByteArray,
        nonce: ByteArray? = null,
    ): String {
        val iv = if (nonce != null) {
            require(nonce.size == NONCE_LENGTH) { "GCM nonce must be $NONCE_LENGTH bytes" }
            nonce.copyOf()
        } else {
            ByteArray(NONCE_LENGTH).also { random.nextBytes(it) }
        }
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE, SecretKeySpec(key, "AES"), GCMParameterSpec(TAG_LENGTH_BITS, iv))
        cipher.updateAAD(aad(entryId))
        val ctAndTag = cipher.doFinal(plaintext)
        val combined = ByteArray(NONCE_LENGTH + ctAndTag.size)
        iv.copyInto(combined, 0)
        ctAndTag.copyInto(combined, NONCE_LENGTH)
        return ENVELOPE_PREFIX + base64UrlEncodeNoPad(combined)
    }

    /// Opens and verifies a `"v1:..."` sealed string for `entryId` at item timestamp `updatedAt`.
    fun open(
        sealed: String,
        entryId: String,
        updatedAt: Long,
        key: ByteArray,
    ): AuthenticatorSyncPayload {
        val plaintext = openRaw(sealed, entryId, key)
        val json = try {
            MiniJson.parseObject(String(plaintext, Charsets.UTF_8))
        } finally {
            plaintext.fill(0)
        } ?: throw AuthenticatorVaultException(AuthenticatorVaultError.INVALID_SEALED_ENVELOPE)

        val v = json.int("v")
        val id = json.str("id")
        val deleted = json.bool("deleted")
        if (v != 1 || id != entryId || deleted == null) {
            throw AuthenticatorVaultException(AuthenticatorVaultError.INVALID_SEALED_ENVELOPE)
        }
        if (deleted) return AuthenticatorSyncPayload.Deleted(id)

        val rawSecret = json.str("secret") ?: throw AuthenticatorVaultException(AuthenticatorVaultError.INVALID_SEALED_ENVELOPE)
        val rawAlg = json.str("algorithm") ?: throw AuthenticatorVaultException(AuthenticatorVaultError.INVALID_SEALED_ENVELOPE)
        val algorithm = TotpAlgorithm.fromWire(rawAlg) ?: throw AuthenticatorVaultException(AuthenticatorVaultError.INVALID_SEALED_ENVELOPE)
        val digits = json.int("digits") ?: throw AuthenticatorVaultException(AuthenticatorVaultError.INVALID_SEALED_ENVELOPE)
        val period = json.int("period") ?: throw AuthenticatorVaultException(AuthenticatorVaultError.INVALID_SEALED_ENVELOPE)
        val validated = try {
            TotpUri.create(
                issuer = json.str("issuer") ?: "",
                account = json.str("account") ?: "",
                secret = rawSecret,
                algorithm = algorithm,
                digits = digits,
                period = period,
            )
        } catch (_: Exception) {
            throw AuthenticatorVaultException(AuthenticatorVaultError.INVALID_SEALED_ENVELOPE)
        }
        val entry = AuthenticatorEntry(
            id = id,
            issuer = validated.issuer,
            account = validated.account,
            secret = validated.secret,
            algorithm = validated.algorithm,
            digits = validated.digits,
            period = validated.period,
            createdAt = json.long("createdAt") ?: updatedAt,
            updatedAt = updatedAt,
        )
        return AuthenticatorSyncPayload.Live(entry)
    }

    internal fun openRaw(sealed: String, entryId: String, key: ByteArray): ByteArray {
        if (!sealed.startsWith(ENVELOPE_PREFIX)) {
            throw AuthenticatorVaultException(AuthenticatorVaultError.INVALID_SEALED_ENVELOPE)
        }
        val encoded = sealed.substring(ENVELOPE_PREFIX.length)
        val combined = base64UrlDecodeNoPad(encoded)
            ?: throw AuthenticatorVaultException(AuthenticatorVaultError.INVALID_SEALED_ENVELOPE)
        if (combined.size < NONCE_LENGTH + TAG_LENGTH_BYTES) {
            throw AuthenticatorVaultException(AuthenticatorVaultError.INVALID_SEALED_ENVELOPE)
        }
        return try {
            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            cipher.init(
                Cipher.DECRYPT_MODE,
                SecretKeySpec(key, "AES"),
                GCMParameterSpec(TAG_LENGTH_BITS, combined, 0, NONCE_LENGTH),
            )
            cipher.updateAAD(aad(entryId))
            cipher.doFinal(combined, NONCE_LENGTH, combined.size - NONCE_LENGTH)
        } catch (_: Exception) {
            throw AuthenticatorVaultException(AuthenticatorVaultError.INVALID_SEALED_ENVELOPE)
        }
    }

    internal fun base64UrlEncodeNoPad(data: ByteArray): String =
        Base64.getUrlEncoder().withoutPadding().encodeToString(data)

    internal fun base64UrlDecodeNoPad(text: String): ByteArray? {
        if (text.isEmpty() || text.length % 4 == 1) return null
        for (c in text) {
            val valid = c in 'A'..'Z' || c in 'a'..'z' || c in '0'..'9' || c == '-' || c == '_'
            if (!valid) return null
        }
        return runCatching { Base64.getUrlDecoder().decode(text) }.getOrNull()
    }
}
