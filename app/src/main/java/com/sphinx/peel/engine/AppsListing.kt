package com.sphinx.peel.engine

/// The Apps tab's one list (docs/phases/48-tasks-tab.md): the workspace apps (Stadeum, A–Z), then each linked box's apps (boxes A–Z,
/// docs/phases/59-box-apps.md), then every public app opened here (`Storage.openedApps`, an employer's Tasks page too), last opened
/// first. An opened app's source is its host. Pure, JVM-tested. iOS's `AppsListing`.
object AppsListing {
    sealed interface Row {
        data class Workspace(val app: WorkspaceApp) : Row
        data class Opened(val app: OpenedApp) : Row
    }

    /// The apps Apps lists, Chats' Apps row pins and a search finds: the [workspace] apps of the workspaces in use
    /// (`AppsOpenDecision.visible`), then the [boxes]' (`BoxesModel.apps`, only those of boxes linked now), in Apps' order
    /// ([WorkspaceApp.ordered]).
    fun apps(workspace: List<WorkspaceApp>, boxes: List<WorkspaceApp>): List<WorkspaceApp> =
        WorkspaceApp.ordered(workspace.filter { it.box == null } + boxes.filter { it.box != null })

    /// Whether the apps come from more than one place: each then shows its source.
    fun several(apps: List<WorkspaceApp>): Boolean = WorkspaceApp.sources(apps).size > 1

    /// The sources the filter offers: the workspaces' and boxes' (`WorkspaceApp.sources`), then each opened app's host once, in list
    /// order.
    fun sources(workspace: List<WorkspaceApp>, opened: List<OpenedApp>): List<String> =
        (WorkspaceApp.sources(workspace) + opened.map { it.link.host }).distinct()

    /// The rows [query] finds from [source] (all when null): workspace and box apps in Apps' order, then opened apps in their given
    /// order.
    fun merged(workspace: List<WorkspaceApp>, opened: List<OpenedApp>, query: String, source: String?): List<Row> =
        WorkspaceApp.ordered(WorkspaceApp.filter(workspace, query, source)).map { Row.Workspace(it) } +
            opened.filter { (source == null || it.link.host == source) && it.matches(query) }.map { Row.Opened(it) }
}
