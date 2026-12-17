package com.sphinx.peel.ui.apps

import com.sphinx.peel.R
import androidx.compose.ui.res.stringResource
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Apps
import androidx.compose.material.icons.filled.FilterList
import androidx.compose.material.icons.filled.GraphicEq
import androidx.compose.material.icons.filled.History
import androidx.compose.material.icons.filled.Mic
import androidx.compose.material.icons.filled.Public
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.pulltorefresh.PullToRefreshBox
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.sphinx.peel.engine.AppsOpenDecision
import com.sphinx.peel.engine.Boxes
import com.sphinx.peel.engine.OpenedApp
import com.sphinx.peel.engine.PublicAppLink
import com.sphinx.peel.engine.TalkHome
import com.sphinx.peel.engine.AppsListing
import com.sphinx.peel.engine.WorkspaceApp
import com.sphinx.peel.storage.Storage
import com.sphinx.peel.ui.components.CapsuleChip
import com.sphinx.peel.ui.dashboard.SidebarLayoutState
import com.sphinx.peel.ui.theme.Theme

/// Apps tab: Talk to Jamie on each linked Stadeum server that supports it, Recent (the apps opened last, newest first,
/// one tap each; shown only with no search or filter, the list then headed All apps; docs/phases/64-chats-one-list.md),
/// then each linked Stadeum server's apps, and every public app opened here (`Storage.openedApps`, an employer's Tasks
/// page too, last opened first; `AppsListing`). Long-press removes a public app, and Disconnect in You › Connected apps
/// removes an origin's. [onBack] null: in the tab, with no Back.
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun AppsScreen(
    storage: Storage, onBack: (() -> Unit)?, onTalk: (TalkHome) -> Unit, onOpenPublic: (PublicAppLink) -> Unit,
    modifier: Modifier = Modifier,
    onReuseBoxApp: (WorkspaceApp) -> Boolean = { false },
    onForgetPublic: (PublicAppLink) -> Unit = {},
) {
    var query by remember { mutableStateOf("") }
    var source by remember { mutableStateOf<String?>(null) }
    val boxes = Boxes.model
    val boxUrls = boxes.links.map { it.url }
    val reading = boxes.readingApps
    // Recent is the layout's `recentApps`, shared with Chats' holder.
    val layoutState = remember(storage) { SidebarLayoutState.of(storage) }
    val openBoxApp = rememberAppOpener(boxes)
    val publicVersion by storage.publicAppsVersion.collectAsState()
    // The connection titles move too (a first sign-in names the app).
    val connectionsVersion by storage.walletConnectionsVersion.collectAsState()
    val opened = remember(publicVersion, connectionsVersion) { storage.openedApps() }
    var refresh by remember { mutableStateOf(0) }
    var historyHome by remember { mutableStateOf<TalkHome?>(null) }
    val context = LocalContext.current
    val history = remember { com.sphinx.peel.engine.TalkHistoryStore(java.io.File(context.filesDir, "talk_history")) }

    // Read linked servers' apps on opening, when links change, or on Refresh.
    LaunchedEffect(boxUrls, refresh) { boxes.readApps() }
    // Whether each linked box takes a Talk call: unless read in the last minute, and again on a pull.
    LaunchedEffect(boxUrls, refresh) { if (boxUrls.isNotEmpty()) Boxes.calls.read(ifOlderThanMs = if (refresh == 0) 60_000 else 0) }

    if (onBack != null) BackHandler(onBack = onBack)
    // Conversations: a screen over the list (iOS pushes `TalkHistoryScreen`); Back returns to the list.
    historyHome?.let { home ->
        com.sphinx.peel.ui.talk.TalkHistoryScreen(home, history, onBack = { historyHome = null }, onTalk = onTalk, modifier = modifier)
        return
    }

    val apps = AppsListing.apps(boxes.apps)
    val unread = AppsOpenDecision.unreadNames(boxes.unreadApps)
    // Nothing to read: no Stadeum server linked.
    val nothingRead = boxUrls.isEmpty()
    val several = AppsListing.several(apps)
    val sources = AppsListing.sources(apps, opened)
    val shownSource = if (sources.size > 1 && source in sources) source else null
    val rows = AppsListing.merged(apps, opened, query, shownSource)
    val shown = rows.mapNotNull { (it as? AppsListing.Row.Workspace)?.app }
    val openedShown = rows.mapNotNull { (it as? AppsListing.Row.Opened)?.app }
    // Not while searching: the search is of the apps.
    val homes = if (query.isEmpty()) Boxes.calls.talkHomes else emptyList()
    // The apps opened last that are still listed; not while searching or filtering (the iPhone's `AppsScreen`).
    val recent = if (query.isEmpty() && shownSource == null) layoutState.layout.recent(apps) else emptyList()
    // An app opened is kept for Recent; a live kept page opens at once without reloading.
    fun openApp(app: WorkspaceApp) {
        layoutState.change(layoutState.layout.withOpened(app.id))
        if (!onReuseBoxApp(app)) openBoxApp(app)
    }

    Column(modifier.fillMaxSize()) {
        Row(Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
            if (onBack != null) {
                Box(Modifier.size(40.dp).clip(CircleShape).background(Theme.colors.fieldFill), contentAlignment = Alignment.Center) {
                    IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Filled.ArrowBack, stringResource(R.string.misc_back), tint = Theme.colors.text) }
                }
                Spacer(Modifier.width(12.dp))
            } else {
                Spacer(Modifier.width(8.dp))
            }
            Text(stringResource(R.string.misc_apps_title), Modifier.weight(1f), style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.SemiBold, color = Theme.colors.text)
            if (sources.size > 1) {
                var open by remember { mutableStateOf(false) }
                Box {
                    IconButton(onClick = { open = true }) { Icon(Icons.Filled.FilterList, stringResource(R.string.misc_apps_filter), tint = if (shownSource == null) Theme.colors.secondaryText else Theme.colors.accent) }
                    DropdownMenu(open, { open = false }) {
                        DropdownMenuItem(text = { Text(stringResource(R.string.misc_apps_all)) }, onClick = { source = null; open = false })
                        sources.forEach { s -> DropdownMenuItem(text = { Text(s) }, onClick = { source = s; open = false }) }
                    }
                }
            }
            // Off while a read is under way: another would cut it short. None with no workspace or box to read (a worker's Apps
            // holds only the public apps opened here, which nothing reads).
            if (!nothingRead) {
                IconButton(onClick = { refresh++ }, enabled = !reading) {
                    Icon(Icons.Filled.Refresh, stringResource(R.string.misc_apps_refresh), tint = Theme.colors.secondaryText)
                }
            }
        }
        OutlinedTextField(
            query, { query = it }, Modifier.fillMaxWidth().padding(horizontal = 16.dp), singleLine = true,
            placeholder = { Text(stringResource(R.string.misc_apps_search)) },
        )
        // Pulling reads again, as Refresh does, and waits for the read (`reading`).
        PullToRefreshBox(
            isRefreshing = reading,
            onRefresh = { if (!reading) refresh++ },
            modifier = Modifier.weight(1f).fillMaxWidth(),
        ) {
            LazyColumn(Modifier.fillMaxSize(), contentPadding = androidx.compose.foundation.layout.PaddingValues(horizontal = 20.dp, vertical = 8.dp)) {
                if (homes.isNotEmpty()) {
                    item { Header(stringResource(R.string.misc_apps_talk_header)) }
                    items(homes, key = { "talk-${it.id}" }) { home ->
                        TalkRow(home, onClick = { onTalk(home) }, onHistory = { historyHome = home })
                    }
                    item { Spacer(Modifier.size(12.dp)) }
                }
                if (recent.isNotEmpty()) {
                    item(key = "section:recent-header") { Header(stringResource(R.string.misc_apps_recent)) }
                    item(key = "section:recent") { RecentApps(recent, onOpen = { openApp(it) }) }
                    item(key = "section:all-header") { Header(stringResource(R.string.misc_apps_all_apps)) }
                }
                items(shown, key = { it.id }) { app ->
                    AppRow(app, several, onOpen = { openApp(app) })
                }
                items(openedShown, key = { "opened-${it.link.seller} ${it.link.app ?: ""}" }) { app ->
                    OpenedAppRow(app, onOpen = { onOpenPublic(app.link) }, onRemove = { onForgetPublic(app.link); storage.forgetPublicApp(app.link) })
                }
                if (unread.isNotEmpty() && apps.isNotEmpty() && !reading) {
                    item { Note(noteText(AppsOpenDecision.unreadNote(unread))) }
                } else if (apps.isEmpty() && homes.isNotEmpty() && !reading) {
                    item { Note(noteText(AppsOpenDecision.emptyNote(nothingRead, unread))) }
                }
            }
            when {
                openedShown.isNotEmpty() -> {}
                apps.isNotEmpty() && shown.isEmpty() -> Centered(stringResource(R.string.misc_apps_no_results), stringResource(R.string.misc_apps_nothing_matches, query.trim()))
                opened.isNotEmpty() && shown.isEmpty() && query.isNotBlank() -> Centered(stringResource(R.string.misc_apps_no_results), stringResource(R.string.misc_apps_nothing_matches, query.trim()))
                apps.isEmpty() && homes.isNotEmpty() -> if (reading) Spinner()
                apps.isEmpty() && nothingRead -> Centered(stringResource(R.string.misc_apps_no_servers), noteText(AppsOpenDecision.Note.LinkServer))
                apps.isEmpty() && reading -> Spinner()
                apps.isEmpty() && unread.isNotEmpty() -> Centered(stringResource(R.string.misc_apps_unreadable), noteText(AppsOpenDecision.didNotAnswer(unread)))
                apps.isEmpty() -> Centered(stringResource(R.string.misc_apps_none_yet), noteText(AppsOpenDecision.Note.NoApps))
            }
        }
    }
}

/// A section's heading in the list: Talk to Jamie, Recent, All apps.
@Composable
private fun Header(text: String) =
    Text(text, Modifier.padding(vertical = 8.dp), style = MaterialTheme.typography.titleSmall, color = Theme.colors.secondaryText)

/// The apps opened last, newest first, in one row that scrolls sideways (the iPhone's `RecentApps`): each its icon and title, a tap
/// to open it.
@Composable
private fun RecentApps(apps: List<WorkspaceApp>, onOpen: (WorkspaceApp) -> Unit) {
    LazyRow(Modifier.fillMaxWidth().padding(bottom = 12.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        items(apps, key = { it.id }) { app ->
            CapsuleChip(app.title, onClick = { onOpen(app) }) {
                WorkspaceAppIcon(app.icon, Theme.colors.secondaryText, size = 15.dp)
            }
        }
    }
}

@Composable
internal fun AppRow(app: WorkspaceApp, showsSource: Boolean, onOpen: () -> Unit) {
    Row(
        Modifier.fillMaxWidth().clickable(onClick = onOpen).padding(vertical = 10.dp),
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        WorkspaceAppIcon(app.icon, Theme.colors.secondaryText, Modifier.size(26.dp), 20.dp)
        Column(Modifier.weight(1f)) {
            Text(app.title, maxLines = 1, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.bodyLarge, color = Theme.colors.text)
            app.about?.let { Text(it, maxLines = 2, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.bodyMedium, color = Theme.colors.secondaryText) }
            app.caption(showsSource)?.let { Text(it, maxLines = 1, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.bodySmall, color = Theme.colors.secondaryText) }
        }
    }
}

/// A stranger's public app opened here: a tap opens it again (`PublicPageRouter`), long-press offers to take it off the list.
@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun OpenedAppRow(app: OpenedApp, onOpen: () -> Unit, onRemove: () -> Unit) {
    var menu by remember { mutableStateOf(false) }
    Box {
        Row(
            Modifier.fillMaxWidth().combinedClickable(onClick = onOpen, onLongClick = { menu = true }).padding(vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Icon(Icons.Filled.Public, null, Modifier.size(26.dp), tint = Theme.colors.secondaryText)
            Column(Modifier.weight(1f)) {
                Text(app.title, maxLines = 1, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.bodyLarge, color = Theme.colors.text)
                Text(app.caption, maxLines = 1, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.bodySmall, color = Theme.colors.secondaryText)
            }
        }
        DropdownMenu(menu, { menu = false }) {
            // Only off this list: a sign-in it holds stays in You › Connected apps.
            DropdownMenuItem(text = { Text(stringResource(R.string.misc_apps_remove)) }, onClick = { menu = false; onRemove() })
        }
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
internal fun TalkRow(home: TalkHome, onClick: () -> Unit, onHistory: () -> Unit) {
    var menu by remember { mutableStateOf(false) }
    Box {
    Row(
        Modifier.fillMaxWidth().combinedClickable(onClick = onClick, onLongClick = { menu = true }).padding(vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Icon(Icons.Filled.GraphicEq, null, Modifier.size(26.dp), tint = Theme.colors.secondaryText)
        Column(Modifier.weight(1f)) {
            Text(home.name, maxLines = 1, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.bodyLarge, color = Theme.colors.text)
            Text(home.caption, maxLines = 1, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.bodySmall, color = Theme.colors.secondaryText)
        }
        Icon(Icons.Filled.Mic, stringResource(R.string.misc_apps_talk_on, home.name), tint = Theme.colors.accent)
    }
    DropdownMenu(menu, { menu = false }) {
        DropdownMenuItem(text = { Text(stringResource(R.string.misc_apps_new_conversation)) }, leadingIcon = { Icon(Icons.Filled.Mic, null) }, onClick = { menu = false; onClick() })
        DropdownMenuItem(text = { Text(stringResource(R.string.misc_apps_history)) }, leadingIcon = { Icon(Icons.Filled.History, null) }, onClick = { menu = false; onHistory() })
    }
    }
}

@Composable
private fun Spinner() = Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) { CircularProgressIndicator() }

@Composable
private fun Note(text: String) = Text(text, Modifier.padding(vertical = 8.dp), style = MaterialTheme.typography.bodySmall, color = Theme.colors.secondaryText)

@Composable
private fun Centered(title: String, body: String) = Box(Modifier.fillMaxSize().padding(32.dp), contentAlignment = Alignment.Center) {
    Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text(title, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold, color = Theme.colors.text)
        Text(body, style = MaterialTheme.typography.bodyMedium, color = Theme.colors.secondaryText)
    }
}

/// [note] in the device language.
@Composable
private fun noteText(note: AppsOpenDecision.Note): String = when (note) {
    AppsOpenDecision.Note.LinkServer -> stringResource(R.string.misc_how_to_link_server)
    AppsOpenDecision.Note.NoApps -> stringResource(R.string.misc_apps_from_servers)
    is AppsOpenDecision.Note.DidNotAnswer -> stringResource(R.string.misc_apps_did_not_answer, note.names)
    is AppsOpenDecision.Note.Unread -> stringResource(R.string.misc_apps_unread_note, note.names)
}
