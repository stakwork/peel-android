package com.sphinx.peel.account

import android.content.Context
import com.sphinx.peel.engine.AgentHandle
import com.sphinx.peel.engine.WalletScope
import com.sphinx.peel.storage.Setting
import com.sphinx.peel.storage.Storage
import java.io.File
import org.json.JSONObject

/// What an earlier build kept of Peel's pairing with Hive, which Peel no longer has (docs/phases/65-stadeum-only.md; peel's
/// `Profile.legacyHive`): the pairing itself, an owner-only file per account (`hive.<account>.v1`) wrapped under a Keystore key of its
/// own (`peel.hive.<account>`), and what the account's database kept for Hive's workspaces. All of it goes, unsaid, once the account
/// is open ([forget]); the pairing alone when the account is forgotten ([Kept.delete]). Never the boxes' links (`boxes.<account>.v1`,
/// `peel.boxes.<account>`), a file and a key of their own.
object LegacyHive {
    /// The pairing an earlier build kept for an account. Nothing reads it but [workspaces].
    class Kept internal constructor(private val file: File, private val wall: KeyWall, private val aad: ByteArray) {
        constructor(context: Context, account: String = "default") : this(
            File(context.filesDir, "hive.$account.v1"),
            AndroidKeyWall("peel.hive.$account"),
            "peel.hive.$account".toByteArray(),
        )

        /// The ids of the workspaces the pairing names ([workspaceIds]), read only to let go of what was granted to them before
        /// the pairing goes. None when nothing is kept, or what is kept cannot be read (its key is gone, as after a restore from a
        /// backup).
        fun workspaces(): Set<String> = runCatching {
            if (!file.exists()) emptySet() else workspaceIds(String(wall.unwrap(file.readBytes(), aad), Charsets.UTF_8))
        }.getOrDefault(emptySet())

        /// The file and its key, each tried: a key can outlive its file.
        fun delete() {
            runCatching { file.delete() }
            runCatching { wall.delete() }
        }
    }

    /// The workspace ids in a kept pairing's text (`HiveLink`'s `peers[].id`): only those that are a peer id, so none is a box's
    /// (`box:<address>`) or anything else. Never a token. None for text that is not a pairing.
    fun workspaceIds(text: String): Set<String> {
        val peers = runCatching { JSONObject(text).optJSONArray("peers") }.getOrNull() ?: return emptySet()
        return (0 until peers.length()).mapNotNull { i -> (peers.optJSONObject(i)?.opt("id") as? String)?.takeIf(AgentHandle::isPeerId) }.toSet()
    }

    /// What an earlier build kept of Hive goes, unsaid (peel's `AppModel` as an account loads): first the wallet's grants to the
    /// pairing's workspaces ([forgetWalletConnections]), read from the pairing before it goes, so grants that could not be removed
    /// are tried again at the next open with the pairing still there to name them; then the pairing; then the apps pinned from its
    /// workspaces (`Setting.PINNED_APP_RECORDS`). Nothing is written once all of it is gone. Off the main thread: it reads the
    /// Keystore and the database.
    fun forget(kept: Kept, storage: Storage) {
        if (runCatching { forgetWalletConnections(storage, kept.workspaces()) }.isSuccess) kept.delete()
        runCatching {
            if (storage.value(Setting.PINNED_APP_RECORDS) != null) {
                storage.apply(Storage.Commit(deleteSettings = listOf(Setting.PINNED_APP_RECORDS)))
            }
        }
    }

    /// The wallet's grants to [workspaces] removed (`org:<id>`, [WalletScope.Org]): what a page of one of Hive's workspaces was
    /// allowed. A linked box's grants are its own (`org:box:<address>`) and a stranger's public app's its origin's (`origin:…`):
    /// neither names a peer id, so neither is ever one of these.
    fun forgetWalletConnections(storage: Storage, workspaces: Set<String>) {
        for (id in workspaces) {
            if (AgentHandle.isPeerId(id)) storage.deleteWalletConnection(WalletScope.Org(id).key)
        }
    }
}
