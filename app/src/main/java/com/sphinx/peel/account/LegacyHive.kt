package com.sphinx.peel.account

import android.content.Context

/// What an earlier build kept of a pairing with Hive, which Peel no longer has: one wrapped file per account in the files
/// directory (`hive.<account>.v1`) and the Keystore key that wrapped it (`peel.hive.<account>`). Removed at every launch (a no-op once
/// they are gone) and when an account is forgotten; never read. The boxes' links (`boxes.<account>.v1`) are not touched.
object LegacyHive {
    private const val FILE_PREFIX = "hive."
    private const val FILE_SUFFIX = ".v1"
    private const val KEY_PREFIX = "peel.hive."

    fun forget(context: Context) {
        runCatching {
            context.filesDir.listFiles { file -> file.name.startsWith(FILE_PREFIX) && file.name.endsWith(FILE_SUFFIX) }
                ?.forEach { it.delete() }
        }
        runCatching {
            val aliases = Keystore.store().aliases().toList().filter { it.startsWith(KEY_PREFIX) }
            aliases.forEach { Keystore.delete(it) }
        }
    }
}
