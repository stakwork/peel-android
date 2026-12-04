package com.sphinx.peel.engine

/// What the Apps list decides from the workspaces in use and the boxes linked (iOS `AppsScreen`): which apps show, what a tap opens,
/// the words for an empty list and the note of a workspace or box that did not answer. Pure, so the rules are tested without the
/// screen.
object AppsOpenDecision {
    /// iOS: `if case .page(let page) = stadeum.opening(app) { router.orgPage = page }`. A tap on an app whose workspace is not
    /// connected (connect-first, not paired, Mac only) opens nothing and says nothing: null.
    fun page(opening: Opening): OrgPageRequest? = (opening as? Opening.Page)?.request

    /// What a tap on a listed app does.
    sealed interface Tap {
        /// A box's app: opened on its box as the member ([BoxesModel.page], which checks the token first, so it is made on the tap).
        data class OnBox(val app: WorkspaceApp) : Tap
        /// A workspace's app: its page on the workspace's own strut.
        data class Page(val request: OrgPageRequest) : Tap
    }

    /// A box's app goes to its box, never through [openings] (which answers `OnMac` for an app with no workspace, docs/phases/59-box-apps.md);
    /// a workspace's opens as [page] says, null when it opens nothing.
    fun tap(app: WorkspaceApp, openings: () -> Openings): Tap? =
        if (app.box != null) Tap.OnBox(app) else page(openings().opening(app))?.let { Tap.Page(it) }

    /// iOS: `stadeum.apps.filter { $0.peer.map(live.contains) ?? false }` - only apps of workspaces still in use.
    fun visible(apps: List<WorkspaceApp>, liveIds: Set<String>): List<WorkspaceApp> = apps.filter { app -> app.peer?.let { it in liveIds } ?: false }

    /// iOS: `unreadApps.compactMap { id in live.first { $0.id == id }?.name }` - the names of the workspaces that did not answer, as far as
    /// they are still in use.
    fun unreadNames(unreadIds: List<String>, live: List<StadeumPeer>): List<String> = unreadIds.mapNotNull { id -> live.firstOrNull { it.id == id }?.name }

    /// [unreadNames], then the short names of the boxes that did not answer ([BoxesModel.unreadApps], only boxes still linked).
    fun unreadNames(unreadIds: List<String>, live: List<StadeumPeer>, boxes: List<BoxLink>): List<String> =
        unreadNames(unreadIds, live) + boxes.map { it.shortName }

    const val CONNECT_STADEUM = "Connect Hive under You to open the apps your workspaces pin."
    const val NO_APPS = "Apps your Hive workspaces pin show here."

    /// The words under the Talk rows when the apps are empty (iOS footer). [liveEmpty]: no workspace in use and no box linked, so
    /// nothing is read.
    fun emptyText(liveEmpty: Boolean, unread: List<String>): String = when {
        liveEmpty -> CONNECT_STADEUM
        unread.isEmpty() -> NO_APPS
        else -> didNotAnswer(unread)
    }

    fun didNotAnswer(unread: List<String>) = "${unread.joinToString(", ")} did not answer. Pull to try again."

    /// iOS `UnreadNote`: shown under the apps when some are listed.
    fun unreadNote(unread: List<String>) = "Couldn't read ${unread.joinToString(", ")} just now. Pull to try again."
}
