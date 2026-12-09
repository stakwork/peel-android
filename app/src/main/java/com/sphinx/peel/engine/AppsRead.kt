package com.sphinx.peel.engine

import java.io.IOException

/// A server's apps could not be read: the HTTP status it answered with, or null when it never did. Ported from PeelCore's
/// `AppsReadFailure`. An [IOException], so code that only cares that the read failed is unchanged.
class AppsReadException(val status: Int?) : IOException(if (status != null) "HTTP $status" else "no answer") {
    /// The server no longer lets this device in, or no longer has the list (401, 403, 404): what was listed for it goes. A
    /// timeout, a 5xx or no network may pass, so what it listed stays.
    val lostAccess: Boolean get() = isLostAccess(status)

    companion object {
        fun isLostAccess(status: Int?): Boolean = status == 401 || status == 403 || status == 404
    }
}

/// What one server's read came to (PeelCore's `Result<[WorkspaceApp], AppsReadFailure>`).
sealed class PeerRead {
    data class Answered(val apps: List<WorkspaceApp>) : PeerRead()
    data class Failed(val status: Int?) : PeerRead() {
        val lostAccess: Boolean get() = AppsReadException.isLostAccess(status)
    }

    companion object {
        /// The failure [error] is: a refusal that carried its status, else a transient one.
        fun failed(error: Throwable): Failed = Failed((error as? AppsReadException)?.status)
    }
}
