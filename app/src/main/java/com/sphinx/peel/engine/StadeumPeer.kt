package com.sphinx.peel.engine

/// A strut Peel puts on file as a peer (a linked Stadeum server's; the iOS `StadeumPeer`, trimmed to what
/// Apps needs). [baseUrl] is that strut.
data class StadeumPeer(val id: String, val baseUrl: String, val token: String, val label: String?) {
    /// What the person reads: its label, or its id.
    val name: String get() = WorkspaceApp.clean(label ?: "", 64).ifEmpty { WorkspaceApp.clean(id, 64) }

    override fun toString() = "StadeumPeer(id=$id, baseUrl=$baseUrl, token=<redacted>)"
}
