package com.sphinx.peel.ui.apps

import androidx.compose.foundation.clickable
import com.sphinx.peel.R
import androidx.compose.ui.res.stringResource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Description
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.sphinx.peel.engine.AgentArtifact
import com.sphinx.peel.engine.AgentHandle
import com.sphinx.peel.engine.BoxLink
import com.sphinx.peel.engine.BoxTarget
import com.sphinx.peel.engine.Boxes
import com.sphinx.peel.engine.BoxesModel
import com.sphinx.peel.engine.Opening
import com.sphinx.peel.engine.Openings
import com.sphinx.peel.engine.Stadeum
import com.sphinx.peel.engine.UrlParts
import com.sphinx.peel.ui.theme.Theme
import com.sphinx.peel.ui.toast.LocalToast
import com.sphinx.peel.ui.toast.ToastType
import kotlinx.coroutines.launch

/// What an agent's reply points to, one quiet line each (iOS `AgentArtifactLines`): its label and title, and where it opens. An org's file
/// or app opens on that org's own strut in the page host (`Stadeum.openings`, `OrgPageScreen`), else its https link in the browser; with
/// neither, the line says why (one on the Mac's own strut, which only the Mac reaches). In a tribe ([inTribe], Jamie's deliverables,
/// docs/hive-tribes.md) the same, but anyone could have sent it: an app asks first. A Stadeum box's deliverable (a box's Jamie) opens
/// on that box's own strut UI as its member when this account is linked to it ([BoxesModel.page]), else says it isn't linked here.
@Composable
fun AgentArtifactLines(
    artifacts: List<AgentArtifact>, modifier: Modifier = Modifier, inTribe: Boolean = false,
    /// Where the openings come from: Stadeum's, always, outside a test (a seam so the line can be driven with fakes).
    openings: () -> Openings = { Stadeum.openings },
    /// The boxes this account is linked to: the app's, outside a test.
    boxes: BoxesModel = Boxes.model,
) {
    Column(modifier, verticalArrangement = Arrangement.spacedBy(2.dp)) {
        // By position: a reply may name one thing twice.
        artifacts.forEachIndexed { index, artifact -> AgentArtifactLine(artifact, inTribe, key = index, openings = openings, boxes = boxes) }
    }
}

/// How one artifact line reads and what a tap on it does (iOS `AgentArtifactLine`'s `open` and `whereTo`), as plain rules.
object ArtifactOpening {
    /// Where it is: the workspace or box, the link's host, or why it does not open here. [links] are the boxes this account is linked to.
    fun whereTo(artifact: AgentArtifact, links: List<BoxLink> = emptyList(), opening: (AgentHandle) -> Opening): String? {
        artifact.box?.let { target -> return target.on(links)?.shortName ?: artifact.url?.let(::host) ?: "${target.host} isn't linked here" }
        val handle = artifact.handle ?: return artifact.url?.let(::host)
        return when (val opened = opening(handle)) {
            is Opening.Page -> opened.request.workspace
            else -> when {
                artifact.url != null -> host(artifact.url)
                opened == Opening.ConnectFirst -> "Connect Hive in You to open"
                opened is Opening.NotPaired -> "@${opened.peer} isn't connected here"
                else -> "On your Mac"
            }
        }
    }

    /// What a tap does: open its page when it opens on an org's strut or a box this account is linked to ([links]), else its https
    /// link, else nothing.
    fun action(artifact: AgentArtifact, links: List<BoxLink> = emptyList(), opening: (AgentHandle, String) -> Opening): Action? {
        artifact.handle?.let { handle -> if (opening(handle, artifact.title) is Opening.Page) return Action.Page(handle, artifact.title) }
        artifact.box?.let { target -> if (target.on(links) != null) return Action.Box(target, artifact.title) }
        return artifact.url?.let { Action.Link(it) }
    }

    sealed interface Action {
        data class Page(val handle: AgentHandle, val title: String) : Action
        /// On its box's own strut UI, as the member: the box looked up again on the tap ([BoxesModel.page]).
        data class Box(val target: BoxTarget, val title: String) : Action
        data class Link(val url: String) : Action
    }

    private fun host(url: String) = UrlParts.parse(url)?.host
}

@Composable
private fun AgentArtifactLine(artifact: AgentArtifact, inTribe: Boolean, key: Int, openings: () -> Openings, boxes: BoxesModel) {
    val current = openings()
    val openPage = LocalPageOpener.current
    val linkOpener = LocalLinkOpener.current
    val talkOpener = LocalTalkOpener.current
    val context = LocalContext.current
    val toast = LocalToast.current
    val scope = rememberCoroutineScope()
    var asking by remember(artifact, key) { mutableStateOf(false) }
    // A box's page being opened (its token checked first): one at a time.
    var openingBox by remember(artifact, key) { mutableStateOf(false) }
    val links = boxes.links
    val place = ArtifactOpening.whereTo(artifact, links) { current.opening(it) }
    val action = ArtifactOpening.action(artifact, links) { handle, title -> current.opening(handle, title) }
    // Made again on the tap: the tokens may have been renewed since.
    val run: (() -> Unit)? = when (action) {
        is ArtifactOpening.Action.Page -> ({
            (openings().opening(action.handle, action.title) as? Opening.Page)?.let { if (talkOpener != null) talkOpener.showPage(it.request) else openPage(it.request) }
        })
        is ArtifactOpening.Action.Box -> ({
            if (!openingBox) {
                openingBox = true
                scope.launch {
                    try {
                        val page = boxes.page(action.target, action.title)
                        // On the Talk screen, its own page host over the call (closed when the box goes); elsewhere the app's.
                        when {
                            page == null -> (boxes.notice ?: boxes.problem)?.let { toast.show(it, ToastType.Error) }
                            talkOpener != null -> talkOpener.showPage(page)
                            else -> openPage(page)
                        }
                    } finally {
                        openingBox = false
                    }
                }
            }
        })
        is ArtifactOpening.Action.Link -> ({
            // On the call screen a link goes straight to the browser (iOS: `TalkSafariView`, no Hive handling); elsewhere to the app's handler.
            if (talkOpener != null) openInBrowser(context, talkOpener.link(action.url)) else linkOpener?.open(action.url) ?: openInBrowser(context, action.url)
        })
        null -> null
    }
    val asksFirst = artifact.asksBeforeOpening(inTribe) && (action is ArtifactOpening.Action.Page || action is ArtifactOpening.Action.Box)
    Row(
        Modifier
            .then(if (run != null) Modifier.clickable(onClick = if (asksFirst) ({ asking = true }) else run).semantics { role = Role.Button } else Modifier)
            .padding(vertical = 2.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        Icon(Icons.Filled.Description, null, Modifier.size(12.dp), tint = Theme.colors.secondaryText)
        Text(
            artifact.label?.let { stringResource(R.string.misc_apps_label_title, it, artifact.title) } ?: artifact.title,
            style = MaterialTheme.typography.bodySmall, color = Theme.colors.text, maxLines = 1, overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f, fill = false),
        )
        place?.let { Text("· $it", style = MaterialTheme.typography.bodySmall, color = Theme.colors.secondaryText, maxLines = 1, overflow = TextOverflow.Ellipsis) }
        if (run != null) Text(stringResource(R.string.misc_apps_open), style = MaterialTheme.typography.bodySmall, color = Theme.colors.link, maxLines = 1)
    }
    if (asking && run != null) {
        AlertDialog(
            onDismissRequest = { asking = false },
            text = { Text(artifact.tribeAppQuestion(place ?: "")) },
            confirmButton = { TextButton(onClick = { asking = false; run() }) { Text(stringResource(R.string.misc_apps_open_app)) } },
            dismissButton = { TextButton(onClick = { asking = false }) { Text(stringResource(R.string.common_cancel)) } },
        )
    }
}
