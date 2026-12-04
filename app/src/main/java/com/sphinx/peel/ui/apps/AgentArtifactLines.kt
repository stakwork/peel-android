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
import com.sphinx.peel.engine.OrgPageRequest
import com.sphinx.peel.engine.UrlParts
import com.sphinx.peel.ui.theme.Theme
import com.sphinx.peel.ui.toast.LocalToast
import com.sphinx.peel.ui.toast.ToastType
import kotlinx.coroutines.launch

/// What an agent's reply points to, one quiet line each (iOS `AgentArtifactLines`): its label and title, and where it opens. A file
/// or app opens on a linked server's own strut in the page host (`OrgPageScreen`), else its https link in the browser; with
/// neither, the line says why (one on the Mac's own strut, which only the Mac reaches). In a tribe ([inTribe], Jamie's deliverables)
/// anyone could have sent it: an app asks first. A Stadeum box's deliverable (a box's Jamie) opens
/// on that box's own strut UI as its member when this account is linked to it ([BoxesModel.page]), else says it isn't linked here.
/// One a linked server's Jamie made, which the Mac handed the turn to (its first hop the server's short name, `/peers/peel/…`;
/// peel's docs/box-agent-peer.md, D5), opens on that server as its member, outside a tribe only.
@Composable
fun AgentArtifactLines(
    artifacts: List<AgentArtifact>, modifier: Modifier = Modifier, inTribe: Boolean = false,
    /// The boxes this account is linked to: the app's, outside a test.
    boxes: BoxesModel = Boxes.model,
) {
    Column(modifier, verticalArrangement = Arrangement.spacedBy(2.dp)) {
        // By position: a reply may name one thing twice.
        artifacts.forEachIndexed { index, artifact -> AgentArtifactLine(artifact, inTribe, key = index, boxes = boxes) }
    }
}

/// How one artifact line reads and what a tap on it does (iOS `AgentArtifactLine`'s `open` and `whereTo`), as plain rules.
object ArtifactOpening {
    /// Where it is: the box or server, the link's host, or why it does not open here. [links] are the boxes this account
    /// is linked to; [servers] those of them a deliverable may name by its first hop ([server]).
    fun whereTo(
        artifact: AgentArtifact, links: List<BoxLink> = emptyList(), servers: List<BoxLink> = emptyList(), inTribe: Boolean = false,
    ): String? {
        artifact.box?.let { target -> return target.on(links)?.shortName ?: artifact.url?.let(::host) ?: "${target.host} isn't linked here" }
        val handle = artifact.handle ?: return artifact.url?.let(::host)
        server(handle, servers, inTribe)?.let { return it.shortName }
        return artifact.url?.let(::host) ?: "On your Mac"
    }

    /// What a tap does: open its page when it opens on a linked server ([servers]) or a box this account is linked
    /// to ([links]), else its https link, else nothing.
    fun action(
        artifact: AgentArtifact, links: List<BoxLink> = emptyList(), servers: List<BoxLink> = emptyList(), inTribe: Boolean = false,
    ): Action? {
        artifact.handle?.let { handle ->
            server(handle, servers, inTribe)?.let { return Action.Server(it, handle, artifact.title) }
        }
        artifact.box?.let { target -> if (target.on(links) != null) return Action.Box(target, artifact.title) }
        return artifact.url?.let { Action.Link(it) }
    }

    /// The linked server a deliverable from the agent's DM is on (iOS `AgentArtifactLine.server`, `AppModel.server(of:)`): the one
    /// of [servers] (those the Mac puts on its strut, [BoxesModel.peers]) its handle's first hop
    /// names. Never in a tribe ([inTribe]), where anyone could have named the server.
    fun server(handle: AgentHandle, servers: List<BoxLink>, inTribe: Boolean): BoxLink? {
        if (inTribe) return null
        val peer = handle.peer ?: return null
        return servers.firstOrNull { it.peerId == peer }
    }

    sealed interface Action {
        /// On its box's own strut UI, as the member: the box looked up again on the tap ([BoxesModel.page]).
        data class Box(val target: BoxTarget, val title: String) : Action
        /// On a linked server's own strut UI, as the member, the hop naming it taken off: the server's link looked up again on the
        /// tap ([BoxesModel.page] of a handle).
        data class Server(val server: BoxLink, val handle: AgentHandle, val title: String) : Action
        data class Link(val url: String) : Action
    }

    private fun host(url: String) = UrlParts.parse(url)?.host
}

@Composable
private fun AgentArtifactLine(artifact: AgentArtifact, inTribe: Boolean, key: Int, boxes: BoxesModel) {
    val openPage = LocalPageOpener.current
    val linkOpener = LocalLinkOpener.current
    val talkOpener = LocalTalkOpener.current
    val context = LocalContext.current
    val toast = LocalToast.current
    val scope = rememberCoroutineScope()
    var asking by remember(artifact, key) { mutableStateOf(false) }
    // A box's or server's page being opened (its token checked first): one at a time.
    var openingBox by remember(artifact, key) { mutableStateOf(false) }
    val links = boxes.links
    // The servers a deliverable may name: none in a tribe.
    val servers = if (inTribe) emptyList() else boxes.peers()
    val place = ArtifactOpening.whereTo(artifact, links, servers, inTribe)
    val action = ArtifactOpening.action(artifact, links, servers, inTribe)
    // A page on a box or server, as its member: its token checked first, one at a time. On the Talk screen, its own page host over
    // the call (closed when the box goes); elsewhere the app's.
    fun onBox(page: suspend () -> OrgPageRequest?): () -> Unit = {
        if (!openingBox) {
            openingBox = true
            scope.launch {
                try {
                    val opened = page()
                    when {
                        opened == null -> (boxes.notice ?: boxes.problem)?.let { toast.show(it, ToastType.Error) }
                        talkOpener != null -> talkOpener.showPage(opened)
                        else -> openPage(opened)
                    }
                } finally {
                    openingBox = false
                }
            }
        }
    }
    // Made again on the tap: the tokens may have been renewed since.
    val run: (() -> Unit)? = when (action) {
        is ArtifactOpening.Action.Box -> onBox { boxes.page(action.target, action.title) }
        is ArtifactOpening.Action.Server -> onBox { boxes.page(action.server, action.handle, action.title) }
        is ArtifactOpening.Action.Link -> ({
            // On the call screen a link goes straight to the browser (iOS: `TalkSafariView`); elsewhere to the app's handler.
            if (talkOpener != null) openInBrowser(context, talkOpener.link(action.url)) else linkOpener?.open(action.url) ?: openInBrowser(context, action.url)
        })
        null -> null
    }
    val asksFirst = artifact.asksBeforeOpening(inTribe) && action != null && action !is ArtifactOpening.Action.Link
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
