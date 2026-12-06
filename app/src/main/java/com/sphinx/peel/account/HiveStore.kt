package com.sphinx.peel.account

import android.content.Context
import java.io.File

/// One-time silent cleanup of legacy Hive pairing credentials (`hive.<account>.v1` file and
/// `peel.hive.$account` Keystore alias). Called on launch and on account wipe; never touches
/// `boxes.<account>.v1` or `peel.boxes.$account`.
object LegacyHiveCleanup {
    fun delete(context: Context, account: String = "default") {
        delete(File(context.filesDir, "hive.$account.v1"), AndroidKeyWall("peel.hive.$account"))
    }

    internal fun delete(file: File, wall: KeyWall) {
        runCatching { file.delete() }
        runCatching { wall.delete() }
    }
}
