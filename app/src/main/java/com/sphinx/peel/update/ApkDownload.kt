package com.sphinx.peel.update

import java.io.File
import java.io.IOException
import java.io.InputStream
import kotlin.coroutines.cancellation.CancellationException

/// An open download: the bytes, and how many the server says there are (-1 unknown). Closing it ends the request.
interface ApkStream : AutoCloseable {
    val length: Long
    val input: InputStream
}

/// The seam over OkHttp. Throws [IOException] for no answer or a non-200 one.
fun interface ApkFetch {
    fun open(url: String): ApkStream
}

/// Where updates are kept (`cacheDir/updates/`, shared through file_paths.xml's `updates` entry).
object UpdateFiles {
    const val DIR = "updates"
    const val PART = ".part"
    /// A v4 signature's suffix: Android pairs `<apk>.idsig` with `<apk>` in an install session, by name.
    const val SIGNATURE = ".idsig"

    fun apkName(version: ReleaseVersion) = "peel-${version.name}.apk"

    /// The asset name on GitHub and the entry name in a PackageInstaller session (`<apk>.idsig`).
    fun signatureName(apkName: String) = apkName + SIGNATURE

    /// The file name on disk in `cacheDir/updates/` (`peel-X.Y.Z.idsig`, not `<apk>.idsig`): Android's
    /// `getPackageArchiveInfo` (`ApkSignatureSchemeV4Verifier.extractSignature`) probes `<apkPath>.idsig` on disk and
    /// fails with `SecurityException("The APK does not have fs-verity")` when a sibling `.apk.idsig` exists next to an
    /// un-installed APK. Keeping a different local name avoids that while `installSession` still writes the session
    /// entry under [signatureName].
    fun localSignatureName(version: ReleaseVersion) = "peel-${version.name}$SIGNATURE"

    /// Names to delete at launch: every partial file, and any APK (or its signature) not newer than the installed build
    /// (installed, or never will be). Only we write here, so an unknown name is ours to delete too.
    fun stale(names: List<String>, installedCode: Int): List<String> = names.filter { name ->
        if (name.endsWith(PART)) return@filter true
        val v = Regex("""^peel-(.+)\.(apk|idsig)$""").matchEntire(name)?.groupValues?.get(1)?.let { ReleaseVersion.parseTag("v$it") }
        v == null || v.code <= installedCode
    }

    fun clean(dir: File, installedCode: Int) {
        val names = dir.list()?.toList() ?: return
        stale(names, installedCode).forEach { File(dir, it).delete() }
    }

    fun clearAll(dir: File) { dir.listFiles()?.forEach { it.delete() } }
}

/// A downloaded update: the APK, and its v4 signature beside it (`<apk>.idsig`) when the release has one.
data class UpdateDownload(val apk: File, val signature: File? = null) {
    fun delete() { apk.delete(); signature?.delete() }
}

/// Fetches an APK into `<dir>/peel-X.Y.Z.apk`, and its signature into `<dir>/peel-X.Y.Z.idsig` when the release
/// lists one, each through a `.part` file, so a half-finished download never has an installable name. Whatever goes
/// wrong (error, cancel, wrong size) leaves nothing behind.
class ApkDownloader(private val fetch: ApkFetch) {
    sealed class Outcome {
        data class Done(val download: UpdateDownload) : Outcome()
        data class Failed(val failure: UpdateFailure) : Outcome()
    }

    /// [onProgress] gets (bytes so far, total or -1) for the APK. To cancel, throw [CancellationException] from
    /// [checkCancelled]; the partial files are removed and it propagates.
    fun download(
        release: ReleaseInfo, dir: File,
        onProgress: (Long, Long) -> Unit = { _, _ -> },
        checkCancelled: () -> Unit = {},
    ): Outcome {
        val assets = listOfNotNull(release.apk, release.signature)
        if (assets.any { !it.url.startsWith("https://") }) return Outcome.Failed(UpdateFailure.Insecure)
        if (!dir.exists() && !dir.mkdirs()) return Outcome.Failed(UpdateFailure.Storage("mkdirs"))
        UpdateFiles.clearAll(dir)
        val apk = File(dir, UpdateFiles.apkName(release.version))
        fetchTo(release.apk, apk, onProgress, checkCancelled)?.let { return Outcome.Failed(it) }
        val signature = release.signature?.let { asset ->
            val target = File(dir, UpdateFiles.localSignatureName(release.version))
            val failure = try { fetchTo(asset, target, { _, _ -> }, checkCancelled) } catch (e: CancellationException) { apk.delete(); throw e }
            if (failure != null) { apk.delete(); return Outcome.Failed(failure) }
            target
        }
        return Outcome.Done(UpdateDownload(apk, signature))
    }

    /// One asset into [target]; null when it arrived whole, else why not (with nothing left behind).
    private fun fetchTo(asset: ReleaseAsset, target: File, onProgress: (Long, Long) -> Unit, checkCancelled: () -> Unit): UpdateFailure? {
        val part = File(target.path + UpdateFiles.PART)
        try {
            fetch.open(asset.url).use { stream ->
                val total = if (asset.size > 0) asset.size else stream.length
                var done = 0L
                val buffer = ByteArray(64 * 1024)
                part.outputStream().use { out ->
                    onProgress(0, total)
                    while (true) {
                        checkCancelled()
                        val n = stream.input.read(buffer)
                        if (n < 0) break
                        out.write(buffer, 0, n)
                        done += n
                        onProgress(done, total)
                    }
                }
            }
            // The size GitHub lists is the integrity check we have without a published digest.
            if ((asset.size > 0 && part.length() != asset.size) || part.length() == 0L) {
                part.delete()
                return UpdateFailure.SizeMismatch
            }
            if (!part.renameTo(target)) { part.delete(); return UpdateFailure.Storage("rename") }
            return null
        } catch (e: CancellationException) {
            part.delete()
            throw e
        } catch (e: IOException) {
            part.delete()
            return if (e.message?.contains("ENOSPC") == true) UpdateFailure.Storage(e.message) else UpdateFailure.Offline
        } catch (e: Exception) {
            part.delete()
            return UpdateFailure.Storage(e.javaClass.simpleName)
        }
    }
}

/// What the system reads from an APK file (or the installed app): package, version code, signing certs (hex SHA-256).
data class PackageFacts(val packageName: String, val versionCode: Long, val signers: Set<String>)

/// Refuses early what the system installer would refuse late (after the person went through its screens): another
/// package, another signing key, not newer.
object ArchiveCheck {
    fun verdict(installed: PackageFacts, archive: PackageFacts?): UpdateFailure? = when {
        archive == null || archive.signers.isEmpty() -> UpdateFailure.UnreadableApk
        archive.packageName != installed.packageName -> UpdateFailure.UnreadableApk
        archive.signers != installed.signers -> UpdateFailure.WrongSignature
        archive.versionCode <= installed.versionCode -> UpdateFailure.NotNewer
        else -> null
    }
}
