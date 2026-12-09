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

    /// What the Apps list says about itself; the screen puts each in words (`AppsScreen`'s string resources).
    sealed interface Note {
        /// No server linked: how to link one.
        data object LinkServer : Note
        /// Linked servers that answered with no apps.
        data object NoApps : Note
        /// No apps, and [names] (the servers' short names) did not answer.
        data class DidNotAnswer(val names: String) : Note
        /// Some apps are listed, but [names] could not be read (iOS `UnreadNote`).
        data class Unread(val names: String) : Note
    }

    /// The words under the Talk rows when the apps are empty (iOS footer). [liveEmpty]: no box linked, so
    /// nothing is read.
    fun emptyNote(liveEmpty: Boolean, unread: List<String>): Note = when {
        liveEmpty -> Note.LinkServer
        unread.isEmpty() -> Note.NoApps
        else -> didNotAnswer(unread)
    }

    fun didNotAnswer(unread: List<String>) = Note.DidNotAnswer(unread.joinToString(", "))

    /// iOS `UnreadNote`: shown under the apps when some are listed.
    fun unreadNote(unread: List<String>) = Note.Unread(unread.joinToString(", "))
}
