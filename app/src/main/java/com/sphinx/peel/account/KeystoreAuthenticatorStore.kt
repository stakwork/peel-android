package com.sphinx.peel.account

import android.content.Context
import com.sphinx.peel.engine.AuthenticatorStore
import java.io.File

/// An [AuthenticatorStore] in an owner-only atomic file (`authenticator.<account>.v1`),
/// wrapped by a per-account hardware-backed Keystore key (`AndroidKeyWall("peel.authenticator.$account")`,
/// StrongBox-first with TEE fallback): the Android counterpart of iOS's `Profile.authenticator`
/// Keychain item (`dev.peel.authenticator`).
///
/// Plaintext TOTP secrets and tombstones live exclusively here and never touch SQLite.
class KeystoreAuthenticatorStore internal constructor(
    private val file: File,
    private val wall: KeyWall,
    private val aad: ByteArray,
) : AuthenticatorStore {
    constructor(context: Context, account: String = "default") : this(
        File(context.filesDir, "authenticator.$account.v1"),
        AndroidKeyWall("peel.authenticator.$account"),
        "peel.authenticator.$account".toByteArray(Charsets.UTF_8),
    )

    @Synchronized
    override fun read(): String? {
        if (!file.exists()) return null
        val plain = wall.unwrap(file.readBytes(), aad)
        return try {
            String(plain, Charsets.UTF_8)
        } finally {
            plain.fill(0)
        }
    }

    @Synchronized
    override fun write(text: String) {
        val plain = text.toByteArray(Charsets.UTF_8)
        val wrapped = try {
            wall.wrap(plain, aad)
        } finally {
            plain.fill(0)
        }
        FileSecretStore.writeOwnerOnly(file, wrapped)
    }

    @Synchronized
    override fun delete() {
        file.delete()
        runCatching { wall.delete() }
    }
}
