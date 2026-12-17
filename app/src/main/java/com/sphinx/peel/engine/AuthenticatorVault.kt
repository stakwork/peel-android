package com.sphinx.peel.engine

import com.sphinx.peel.diagnostics.MiniJson
import com.sphinx.peel.diagnostics.int
import com.sphinx.peel.diagnostics.long
import com.sphinx.peel.diagnostics.str
import java.util.UUID

/// One 2FA authenticator entry stored in the hardware-backed local vault and
/// synced across devices via inner AES-256-GCM sealing inside `/preferences`.
/// Holds a live TOTP secret, so `toString()` never prints it.
/// Ported from PeelCore's `AuthenticatorVault.swift`.
data class AuthenticatorEntry(
    val id: String,
    val issuer: String,
    val account: String,
    /// Canonical uppercase unpadded RFC 4648 Base32 secret.
    val secret: String,
    val algorithm: TotpAlgorithm = TotpAlgorithm.SHA1,
    val digits: Int = 6,
    val period: Int = 30,
    val createdAt: Long,
    val updatedAt: Long,
) {
    val displayTitle: String get() = issuer.ifEmpty { account }
    val displaySubtitle: String? get() = if (issuer.isNotEmpty() && account.isNotEmpty()) account else null

    val isWeakSecret: Boolean
        get() {
            val decoded = runCatching { Base32.decode(secret) }.getOrNull() ?: return true
            val weak = decoded.size < TotpUri.MINIMUM_STRONG_SECRET_BYTES
            decoded.fill(0)
            return weak
        }

    val normalizedLabel: Pair<String, String>
        get() = issuer.trim().lowercase() to account.trim().lowercase()

    override fun toString(): String =
        "AuthenticatorEntry(id=$id, issuer=$issuer, account=$account, secret=[redacted])"
}

/// Tombstone for a deleted authenticator entry: carries only its id and
/// deletion timestamp so the secret is scrubbed before local save or upload.
data class AuthenticatorTombstone(
    val id: String,
    val updatedAt: Long,
)

/// Conflict state when adding a new [TotpUri] against existing live entries.
sealed class AuthenticatorConflict {
    data object None : AuthenticatorConflict()
    /// Same normalized `(issuer, account)` AND same secret: refused with notice.
    data class ExactDuplicate(val existing: AuthenticatorEntry) : AuthenticatorConflict()
    /// Same normalized `(issuer, account)` with a different secret: user must
    /// explicitly choose Keep both or Replace (never silent overwrite).
    data class SameLabelDifferentSecret(val existing: AuthenticatorEntry) : AuthenticatorConflict()
}

/// Explicit resolution when adding an entry that matches an existing label.
sealed class AuthenticatorConflictResolution {
    /// Reject any exact duplicate or same-label conflict.
    data object RejectOnConflict : AuthenticatorConflictResolution()
    /// Keep the existing entry and add the new one with a distinct UUID.
    data object KeepBoth : AuthenticatorConflictResolution()
    /// Replace the named existing entry's secret and parameters in place.
    data class Replace(val id: String) : AuthenticatorConflictResolution()
}

enum class AuthenticatorVaultError(val message: String) {
    NO_STORE_CONFIGURED("Authenticator storage isn't available for this account."),
    EXACT_DUPLICATE("This authenticator account is already saved in Peel."),
    LABEL_CONFLICT("An authenticator account with that name already exists. Choose Keep both or Replace."),
    ENTRY_NOT_FOUND("That authenticator account couldn't be found."),
    INVALID_SEALED_ENVELOPE("The encrypted authenticator item couldn't be verified."),
    INVALID_VAULT_DATA("The local authenticator vault couldn't be read."),
}

class AuthenticatorVaultException(val error: AuthenticatorVaultError) : IllegalStateException(error.message)

/// Decrypted sync payload for one `peel.totp` preferences item (version 1).
sealed class AuthenticatorSyncPayload {
    abstract val id: String

    data class Live(val entry: AuthenticatorEntry) : AuthenticatorSyncPayload() {
        override val id: String get() = entry.id
    }

    data class Deleted(override val id: String) : AuthenticatorSyncPayload()
}

/// Hardware-backed local persistence seam (implemented by `KeystoreAuthenticatorStore`
/// on Android and testable on a plain JVM with a fake `KeyWall` or in-memory store).
interface AuthenticatorStore {
    fun read(): String?
    fun write(text: String)
    fun delete()
}

/// Persisted snapshot of the local hardware-backed authenticator vault
/// (`authenticator.<account>.v1` wrapped by `AndroidKeyWall`; never written to SQLite).
data class AuthenticatorVaultData(
    val version: Int = 1,
    val entries: List<AuthenticatorEntry> = emptyList(),
    val tombstones: List<AuthenticatorTombstone> = emptyList(),
) {
    /// Live entries in stable user-facing order (issuer/title, then account, then createdAt, then id).
    val sortedEntries: List<AuthenticatorEntry>
        get() = entries.sortedWith(
            compareBy<AuthenticatorEntry>(
                { it.displayTitle.lowercase() },
                { it.account.lowercase() },
                { it.createdAt },
                { it.id },
            ),
        )

    /// Checks whether adding `uri` conflicts with any existing live entry.
    fun conflictFor(uri: TotpUri): AuthenticatorConflict {
        val target = uri.issuer.trim().lowercase() to uri.account.trim().lowercase()
        val matchingLabel = entries.filter { it.normalizedLabel == target }
        matchingLabel.firstOrNull { it.secret == uri.secret }?.let {
            return AuthenticatorConflict.ExactDuplicate(it)
        }
        matchingLabel.firstOrNull()?.let {
            return AuthenticatorConflict.SameLabelDifferentSecret(it)
        }
        return AuthenticatorConflict.None
    }

    /// Returns updated vault + saved entry according to `resolution`.
    fun adding(
        uri: TotpUri,
        resolution: AuthenticatorConflictResolution = AuthenticatorConflictResolution.RejectOnConflict,
        id: String = UUID.randomUUID().toString().lowercase(),
        nowSeconds: Long = System.currentTimeMillis() / 1000L,
    ): Pair<AuthenticatorVaultData, AuthenticatorEntry> {
        when (conflictFor(uri)) {
            is AuthenticatorConflict.ExactDuplicate ->
                throw AuthenticatorVaultException(AuthenticatorVaultError.EXACT_DUPLICATE)
            is AuthenticatorConflict.SameLabelDifferentSecret -> when (resolution) {
                AuthenticatorConflictResolution.RejectOnConflict ->
                    throw AuthenticatorVaultException(AuthenticatorVaultError.LABEL_CONFLICT)
                AuthenticatorConflictResolution.KeepBoth -> Unit
                is AuthenticatorConflictResolution.Replace ->
                    return replacing(resolution.id, uri, nowSeconds)
            }
            AuthenticatorConflict.None -> if (resolution is AuthenticatorConflictResolution.Replace) {
                return replacing(resolution.id, uri, nowSeconds)
            }
        }

        val entry = AuthenticatorEntry(
            id = id.lowercase(),
            issuer = uri.issuer,
            account = uri.account,
            secret = uri.secret,
            algorithm = uri.algorithm,
            digits = uri.digits,
            period = uri.period,
            createdAt = nowSeconds,
            updatedAt = nowSeconds,
        )
        val next = copy(
            entries = entries + entry,
            tombstones = tombstones.filterNot { it.id == entry.id },
        )
        return next to entry
    }

    private fun replacing(
        existingId: String,
        uri: TotpUri,
        nowSeconds: Long,
    ): Pair<AuthenticatorVaultData, AuthenticatorEntry> {
        val index = entries.indexOfFirst { it.id == existingId }
        if (index < 0) throw AuthenticatorVaultException(AuthenticatorVaultError.ENTRY_NOT_FOUND)
        val previous = entries[index]
        val bumped = maxOf(nowSeconds, previous.updatedAt + 1L)
        val updated = AuthenticatorEntry(
            id = previous.id,
            issuer = uri.issuer,
            account = uri.account,
            secret = uri.secret,
            algorithm = uri.algorithm,
            digits = uri.digits,
            period = uri.period,
            createdAt = previous.createdAt,
            updatedAt = bumped,
        )
        val nextEntries = entries.toMutableList().apply { this[index] = updated }
        val next = copy(
            entries = nextEntries,
            tombstones = tombstones.filterNot { it.id == updated.id },
        )
        return next to updated
    }

    /// Deletes a live entry and records a secret-free tombstone with a
    /// monotonically bumped timestamp so deletion syncs across devices.
    fun deleting(id: String, nowSeconds: Long = System.currentTimeMillis() / 1000L): AuthenticatorVaultData {
        val existing = entries.firstOrNull { it.id == id }
            ?: throw AuthenticatorVaultException(AuthenticatorVaultError.ENTRY_NOT_FOUND)
        val previousTombstone = tombstones.firstOrNull { it.id == id }?.updatedAt ?: 0L
        val bumped = maxOf(nowSeconds, maxOf(existing.updatedAt, previousTombstone) + 1L)
        return copy(
            entries = entries.filterNot { it.id == id },
            tombstones = tombstones.filterNot { it.id == id } + AuthenticatorTombstone(id, bumped),
        )
    }

    /// Encodes the local vault snapshot to sorted-key compact JSON.
    fun encodeJson(): String {
        val root = mapOf(
            "version" to version,
            "entries" to entries.map { e ->
                mapOf(
                    "id" to e.id,
                    "issuer" to e.issuer,
                    "account" to e.account,
                    "secret" to e.secret,
                    "algorithm" to e.algorithm.wireName,
                    "digits" to e.digits,
                    "period" to e.period,
                    "createdAt" to e.createdAt,
                    "updatedAt" to e.updatedAt,
                )
            },
            "tombstones" to tombstones.map { t ->
                mapOf(
                    "id" to t.id,
                    "updatedAt" to t.updatedAt,
                )
            },
        )
        return MiniJson.write(root)
    }

    /// Saves the vault snapshot to an [AuthenticatorStore].
    fun save(store: AuthenticatorStore) {
        store.write(encodeJson())
    }

    private fun syncPayload(id: String): Pair<AuthenticatorSyncPayload, Long>? {
        entries.firstOrNull { it.id == id }?.let { return AuthenticatorSyncPayload.Live(it) to it.updatedAt }
        tombstones.firstOrNull { it.id == id }?.let { return AuthenticatorSyncPayload.Deleted(it.id) to it.updatedAt }
        return null
    }

    private fun allRecordIds(): List<String> =
        (entries.map { it.id } + tombstones.map { it.id }).distinct().sorted()

    private fun applyingRemote(payload: AuthenticatorSyncPayload, remoteDate: Long): Pair<AuthenticatorVaultData, Boolean> =
        when (payload) {
            is AuthenticatorSyncPayload.Live -> {
                val remote = payload.entry
                val existing = entries.firstOrNull { it.id == remote.id }
                if (existing == remote) {
                    this to false
                } else {
                    copy(
                        entries = entries.filterNot { it.id == remote.id } + remote,
                        tombstones = tombstones.filterNot { it.id == remote.id },
                    ) to true
                }
            }
            is AuthenticatorSyncPayload.Deleted -> {
                val id = payload.id
                val hadLive = entries.any { it.id == id }
                val existingTomb = tombstones.firstOrNull { it.id == id }
                if (!hadLive && existingTomb?.updatedAt == remoteDate) {
                    this to false
                } else {
                    copy(
                        entries = entries.filterNot { it.id == id },
                        tombstones = tombstones.filterNot { it.id == id } + AuthenticatorTombstone(id, remoteDate),
                    ) to true
                }
            }
        }

    /// Outcome of merging the local vault against [PreferencesFile]'s `peel.totp` items.
    data class SyncMerge(
        val vault: AuthenticatorVaultData,
        val vaultChanged: Boolean,
        val appliedIds: List<String>,
        val uploadedIds: List<String>,
    )

    /// Merges `this` with all `peel.totp` items in [file] under [key]:
    /// - Per `entry_id`, strictly newer `updatedAt` wins (ties keep remote).
    /// - Unreadable or unauthenticated remote items are skipped without
    ///   aborting sync of other entries or other preferences.
    /// - Local records absent from [file] with a positive timestamp are sealed
    ///   and appended.
    fun mergeInto(file: PreferencesFile, key: ByteArray): SyncMerge {
        var next = this
        var vaultChanged = false
        val applied = mutableListOf<String>()
        val uploaded = mutableListOf<String>()
        val handled = mutableSetOf<String>()

        // 1. Walk all remote peel.totp items in first-seen file order.
        for (remote in file.totpItems()) {
            handled += remote.id
            val decodedRemote = try {
                AuthenticatorCrypto.open(
                    sealed = remote.sealedValue,
                    entryId = remote.id,
                    updatedAt = remote.dateSeconds,
                    key = key,
                )
            } catch (_: Exception) {
                // Skip unreadable/unauthenticated item without aborting sync.
                continue
            }

            val local = next.syncPayload(remote.id)
            if (local != null && local.second > remote.dateSeconds) {
                // Strictly newer locally -> seal and replace all copies in the file.
                val resealed = runCatching { AuthenticatorCrypto.seal(local.first, key) }.getOrNull()
                if (resealed != null) {
                    file.setTotpItem(remote.id, resealed, local.second)
                    uploaded += remote.id
                }
            } else {
                // Remote is newer or tied -> remote wins.
                val (updated, changed) = next.applyingRemote(decodedRemote, remote.dateSeconds)
                if (changed) {
                    next = updated
                    vaultChanged = true
                    applied += remote.id
                }
            }
        }

        // 2. Upload local records absent from the remote file.
        for (id in next.allRecordIds()) {
            if (id in handled) continue
            val local = next.syncPayload(id) ?: continue
            if (local.second <= 0L) continue
            val sealed = runCatching { AuthenticatorCrypto.seal(local.first, key) }.getOrNull() ?: continue
            file.setTotpItem(id, sealed, local.second)
            uploaded += id
        }

        return SyncMerge(next, vaultChanged, applied, uploaded)
    }

    companion object {
        /// Reads the vault from an [AuthenticatorStore]; returns an empty vault if none exists yet.
        fun load(store: AuthenticatorStore): AuthenticatorVaultData {
            val text = store.read() ?: return AuthenticatorVaultData()
            return decodeJson(text)
        }

        @Suppress("UNCHECKED_CAST")
        fun decodeJson(text: String): AuthenticatorVaultData {
            val root = MiniJson.parseObject(text)
                ?: throw AuthenticatorVaultException(AuthenticatorVaultError.INVALID_VAULT_DATA)
            val version = root.int("version")
                ?: throw AuthenticatorVaultException(AuthenticatorVaultError.INVALID_VAULT_DATA)
            if (version != 1) throw AuthenticatorVaultException(AuthenticatorVaultError.INVALID_VAULT_DATA)

            val rawEntries = (root["entries"] as? List<*>) ?: emptyList<Any?>()
            val entries = rawEntries.map { raw ->
                val obj = (raw as? Map<String, Any?>)
                    ?: throw AuthenticatorVaultException(AuthenticatorVaultError.INVALID_VAULT_DATA)
                val id = obj.str("id")?.takeIf { it.isNotEmpty() }
                    ?: throw AuthenticatorVaultException(AuthenticatorVaultError.INVALID_VAULT_DATA)
                val secret = obj.str("secret")?.takeIf { it.isNotEmpty() }
                    ?: throw AuthenticatorVaultException(AuthenticatorVaultError.INVALID_VAULT_DATA)
                val algorithm = obj.str("algorithm")?.let(TotpAlgorithm::fromWire)
                    ?: throw AuthenticatorVaultException(AuthenticatorVaultError.INVALID_VAULT_DATA)
                val digits = obj.int("digits")?.takeIf { it in TotpUri.VALID_DIGITS }
                    ?: throw AuthenticatorVaultException(AuthenticatorVaultError.INVALID_VAULT_DATA)
                val period = obj.int("period")?.takeIf { it in TotpUri.VALID_PERIOD_RANGE }
                    ?: throw AuthenticatorVaultException(AuthenticatorVaultError.INVALID_VAULT_DATA)
                val createdAt = obj.long("createdAt")
                    ?: throw AuthenticatorVaultException(AuthenticatorVaultError.INVALID_VAULT_DATA)
                val updatedAt = obj.long("updatedAt")
                    ?: throw AuthenticatorVaultException(AuthenticatorVaultError.INVALID_VAULT_DATA)
                AuthenticatorEntry(
                    id = id,
                    issuer = obj.str("issuer") ?: "",
                    account = obj.str("account") ?: "",
                    secret = secret,
                    algorithm = algorithm,
                    digits = digits,
                    period = period,
                    createdAt = createdAt,
                    updatedAt = updatedAt,
                )
            }

            val rawTombstones = (root["tombstones"] as? List<*>) ?: emptyList<Any?>()
            val tombstones = rawTombstones.map { raw ->
                val obj = (raw as? Map<String, Any?>)
                    ?: throw AuthenticatorVaultException(AuthenticatorVaultError.INVALID_VAULT_DATA)
                val id = obj.str("id")?.takeIf { it.isNotEmpty() }
                    ?: throw AuthenticatorVaultException(AuthenticatorVaultError.INVALID_VAULT_DATA)
                val updatedAt = obj.long("updatedAt")
                    ?: throw AuthenticatorVaultException(AuthenticatorVaultError.INVALID_VAULT_DATA)
                AuthenticatorTombstone(id, updatedAt)
            }

            return AuthenticatorVaultData(version = version, entries = entries, tombstones = tombstones)
        }
    }
}
