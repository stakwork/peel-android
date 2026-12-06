package com.sphinx.peel.engine

/// What the Apps list decides from the Stadeum servers linked (iOS `AppsScreen`): what a tap opens,
/// the words for an empty list and the note of a server that did not answer. Pure, so the rules are tested without the
/// screen.
object AppsOpenDecision {
    /// What a tap on a listed app does.
    sealed interface Tap {
        /// A box's app: opened on its box as the member ([BoxesModel.page], which checks the token first, so it is made on the tap).
        data class OnBox(val app: WorkspaceApp) : Tap
    }

    /// A box's app goes to its box; anything else opens nothing.
    fun tap(app: WorkspaceApp): Tap? = if (app.box != null) Tap.OnBox(app) else null

    /// The short names of the boxes that did not answer ([BoxesModel.unreadApps], only boxes still linked).
    fun unreadNames(boxes: List<BoxLink>): List<String> = boxes.map { it.shortName }

    const val LINK_SERVER = BoxWords.HOW_TO_LINK
    const val NO_APPS = "Apps from your Stadeum servers show here."

    /// The words under the Talk rows when the apps are empty (iOS footer). [liveEmpty]: no box linked, so
    /// nothing is read.
    fun emptyText(liveEmpty: Boolean, unread: List<String>): String = when {
        liveEmpty -> LINK_SERVER
        unread.isEmpty() -> NO_APPS
        else -> didNotAnswer(unread)
    }

    fun didNotAnswer(unread: List<String>) = "${unread.joinToString(", ")} did not answer. Pull to try again."

    /// iOS `UnreadNote`: shown under the apps when some are listed.
    fun unreadNote(unread: List<String>) = "Couldn't read ${unread.joinToString(", ")} just now. Pull to try again."
}
