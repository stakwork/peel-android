package com.sphinx.peel.account

import android.content.Context
import com.sphinx.peel.engine.AgentHandle
import com.sphinx.peel.storage.Setting
import com.sphinx.peel.storage.Storage
import java.io.File

/// What an earlier build kept of Peel's pairing with Hive, which Peel no longer has (docs/phases/65-stadeum-only.md; peel's
/// `Profile.legacyHive`): the pairing itself, an owner-only file per account (`hive.<account>.v1`) wrapped under a Keystore key of its
/// own (`peel.hive.<account>`), and what the account's database kept for Hive's workspaces. All of it goes, unsaid, once the account
/// is open ([forget]); the pairing alone when the account is forgotten ([Kept.delete]). Never the boxes' links (`boxes.<account>.v1`,
/// `peel.boxes.<account>`), a file and a key of their own. Nothing of the pairing is read.
object LegacyHive {
    /// The pairing an earlier build kept for an account.
    class Kept internal constructor(private val file: File, private val wall: KeyWall) {
        constructor(context: Context, account: String = "default") : this(
            File(context.filesDir, "hive.$account.v1"),
            AndroidKeyWall("peel.hive.$account"),
        )

        /// Whether a pairing is still kept.
        val exists: Boolean get() = file.exists()

        /// The file and its key, each tried.
        fun delete() {
            runCatching { file.delete() }
            runCatching { wall.delete() }
        }
    }

    /// What an earlier build kept of Hive goes, unsaid (peel's `AppModel` as an account loads): first the wallet's grants to Hive's
    /// workspaces ([forgetWorkspaceGrants]), so if they cannot be removed the pairing stays and this is tried again at the next
    /// open; then the pairing, while it is there; then the apps pinned from Hive (`Setting.PINNED_APP_RECORDS`). Once all of it is
    /// gone, a file check and two reads. Off the main thread: it reads the database.
    fun forget(kept: Kept, storage: Storage) = forget(kept, storage, ::forgetWorkspaceGrants)

    internal fun forget(kept: Kept, storage: Storage, forgetGrants: (Storage) -> Unit) {
        if (runCatching { forgetGrants(storage) }.isSuccess && kept.exists) kept.delete()
        runCatching {
            if (storage.value(Setting.PINNED_APP_RECORDS) != null) {
                storage.apply(Storage.Commit(deleteSettings = listOf(Setting.PINNED_APP_RECORDS)))
            }
        }
    }

    /// The wallet's grants to Hive's workspaces removed: each one whose key is `org:<peer id>` (`WalletScope.Org` of a workspace's
    /// slug). Every page Peel opens now is a linked box's, whose grant is `org:box:<address>`, or a stranger's public app's,
    /// `origin:<origin>`: neither names a peer id, so neither is ever one of these, and no page can ask under such a key again.
    /// Found by their key, not from the pairing, so grants it no longer named (a workspace dropped at a renewal, Hive disconnected
    /// before the upgrade) and grants of a pairing whose key is gone go too.
    fun forgetWorkspaceGrants(storage: Storage) {
        for (connection in storage.walletConnections()) {
            if (isWorkspaceGrant(connection.key)) storage.deleteWalletConnection(connection.key)
        }
    }

    /// Whether [key] is a grant to one of Hive's workspaces: `org:` and a peer id.
    fun isWorkspaceGrant(key: String): Boolean = key.startsWith(ORG) && AgentHandle.isPeerId(key.removePrefix(ORG))

    private const val ORG = "org:"
}
