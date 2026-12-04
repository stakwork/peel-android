package com.sphinx.peel.engine

/// What the Apps list decides from the boxes linked (iOS `AppsScreen`): what a tap opens, the words for an empty list and the note of
/// a box that did not answer. Pure, so the rules are tested without the screen.
object AppsOpenDecision {
    /// What a tap on a listed app does.
    sealed interface Tap {
        /// A box's app: opened on its box as the member ([BoxesModel.page], which checks the token first, so it is made on the tap).
        data class OnBox(val app: WorkspaceApp) : Tap
    }

    /// A box's app goes to its box; an app with no box opens nothing and says nothing: null.
    fun tap(app: WorkspaceApp): Tap? = if (app.box != null) Tap.OnBox(app) else null

    /// The short names of the boxes that did not answer ([BoxesModel.unreadApps], only boxes still linked).
    fun unreadNames(boxes: List<BoxLink>): List<String> = boxes.map { it.shortName }

    const val LINK_STADEUM = "Link Peel to a Stadeum server (Connect › Link Peel in its Jamie app) to open the apps it lists."
    const val NO_APPS = "Apps your Stadeum servers list show here."

    /// The words under the Talk rows when the apps are empty (iOS footer). [nothingRead]: no box linked, so nothing is read.
    fun emptyText(nothingRead: Boolean, unread: List<String>): String = when {
        nothingRead -> LINK_STADEUM
        unread.isEmpty() -> NO_APPS
        else -> didNotAnswer(unread)
    }

    fun didNotAnswer(unread: List<String>) = "${unread.joinToString(", ")} did not answer. Pull to try again."

    /// iOS `UnreadNote`: shown under the apps when some are listed.
    fun unreadNote(unread: List<String>) = "Couldn't read ${unread.joinToString(", ")} just now. Pull to try again."
}
