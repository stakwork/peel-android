package com.sphinx.peel.ui.you

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import androidx.activity.compose.BackHandler
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import com.sphinx.peel.engine.Boxes
import com.sphinx.peel.engine.NostrNip29Group
import com.sphinx.peel.engine.NostrRuntime
import com.sphinx.peel.engine.NostrState
import com.sphinx.peel.storage.Storage
import com.sphinx.peel.ui.payments.PageFrame
import com.sphinx.peel.ui.payments.QrCodeImage
import com.sphinx.peel.ui.theme.Theme
import kotlinx.coroutines.launch

/// Connections › Nostr screen: thin `:app` host around `:transport-nostr`'s [NostrSettingsContent].
@Composable
fun NostrSettingsScreen(
    storage: Storage,
    onBack: () -> Unit,
) {
    BackHandler(onBack = onBack)
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val box = Boxes.model.links.firstOrNull()
    val nostrEngine = remember(storage, box?.url, box?.token) {
        NostrRuntime.connectIfAvailable(storage, box?.url, box?.token)
    }
    val state by (nostrEngine?.state?.collectAsState() ?: remember { mutableStateOf(NostrState()) })
    var busy by remember { mutableStateOf(false) }
    var localError by remember { mutableStateOf<String?>(null) }
    var notice by remember { mutableStateOf<String?>(null) }
    var confirmLogout by remember { mutableStateOf(false) }
    var nip29Groups by remember { mutableStateOf<List<NostrNip29Group>>(emptyList()) }

    LaunchedEffect(nostrEngine) {
        if (nostrEngine != null) {
            runCatching { nostrEngine.refreshStatus() }
                .onFailure { localError = it.message }
        }
    }

    NostrSettingsContent(
        peelHomeHost = box?.shortName,
        state = state,
        busy = busy,
        error = localError ?: state.error,
        notice = notice,
        nip29Groups = nip29Groups,
        onBack = onBack,
        onSignInKey = { raw ->
            val engine = nostrEngine ?: return@NostrSettingsContent
            val trimmed = raw.trim()
            if (trimmed.isEmpty()) return@NostrSettingsContent
            busy = true
            localError = null
            notice = null
            scope.launch {
                try {
                    when {
                        trimmed.startsWith("nsec1", ignoreCase = true) -> engine.signInWithKey(nsec = trimmed)
                        trimmed.contains(" ") -> engine.signInWithKey(mnemonic = trimmed)
                        else -> engine.signInWithKey(hex = trimmed)
                    }
                    notice = "Signed in to Nostr"
                } catch (e: Exception) {
                    localError = e.message ?: "Could not sign in to Nostr"
                } finally {
                    busy = false
                }
            }
        },
        onGenerateKey = {
            val engine = nostrEngine ?: return@NostrSettingsContent
            busy = true
            localError = null
            notice = null
            scope.launch {
                try {
                    engine.signInWithKey(generate = true)
                    notice = "Generated a new Nostr key on Peel Home"
                } catch (e: Exception) {
                    localError = e.message ?: "Could not generate Nostr key"
                } finally {
                    busy = false
                }
            }
        },
        onConnectBunker = { uri ->
            val engine = nostrEngine ?: return@NostrSettingsContent
            val trimmed = uri.trim()
            if (trimmed.isEmpty()) return@NostrSettingsContent
            busy = true
            localError = null
            notice = null
            scope.launch {
                try {
                    engine.signInWithBunkerUri(trimmed)
                    notice = "Connected via NIP-46 bunker"
                } catch (e: Exception) {
                    localError = e.message ?: "Could not connect NIP-46 bunker"
                } finally {
                    busy = false
                }
            }
        },
        onStartBunkerQr = {
            val engine = nostrEngine ?: return@NostrSettingsContent
            busy = true
            localError = null
            notice = null
            scope.launch {
                try {
                    engine.startBunkerQr()
                } catch (e: Exception) {
                    localError = e.message ?: "Could not start NIP-46 QR"
                } finally {
                    busy = false
                }
            }
        },
        onCopyNpub = { npub ->
            val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
            cm?.setPrimaryClip(ClipData.newPlainText("Nostr npub", npub))
            notice = "Copied npub to clipboard"
        },
        onSaveServers = { relays, blossom ->
            val engine = nostrEngine ?: return@NostrSettingsContent
            busy = true
            localError = null
            notice = null
            scope.launch {
                try {
                    engine.updateConfig(relays = relays, blossomServers = blossom)
                    notice = "Saved relays & Blossom servers"
                } catch (e: Exception) {
                    localError = e.message ?: "Could not save Nostr config"
                } finally {
                    busy = false
                }
            }
        },
        onBrowseNip29 = { relayUrl ->
            val engine = nostrEngine ?: return@NostrSettingsContent
            busy = true
            localError = null
            notice = null
            scope.launch {
                try {
                    val res = engine.listNip29Groups(relayUrl)
                    nip29Groups = res.groups
                    if (res.groups.isEmpty()) notice = "No NIP-29 groups found on $relayUrl"
                } catch (e: Exception) {
                    localError = e.message ?: "Could not load NIP-29 groups"
                } finally {
                    busy = false
                }
            }
        },
        onJoinNip29 = { group, inviteCode ->
            val engine = nostrEngine ?: return@NostrSettingsContent
            busy = true
            localError = null
            notice = null
            scope.launch {
                try {
                    engine.joinNip29Group(
                        relay = group.relay,
                        groupId = group.groupId,
                        inviteCode = inviteCode?.takeIf { it.isNotBlank() },
                        name = group.name,
                    )
                    notice = "Joined ${group.name}"
                } catch (e: Exception) {
                    localError = e.message ?: "Could not join NIP-29 group"
                } finally {
                    busy = false
                }
            }
        },
        onSyncNow = {
            val engine = nostrEngine ?: return@NostrSettingsContent
            busy = true
            localError = null
            notice = null
            scope.launch {
                try {
                    engine.refreshStatus()
                    notice = "Synced Nostr chats"
                } catch (e: Exception) {
                    localError = e.message ?: "Could not sync Nostr"
                } finally {
                    busy = false
                }
            }
        },
        onRequestLogout = { confirmLogout = true },
        qrCode = { data, size -> QrCodeImage(data, size = size) },
        pageFrame = { title, back, body -> PageFrame(title, back, body) },
    )

    if (confirmLogout) {
        AlertDialog(
            onDismissRequest = { confirmLogout = false },
            title = { Text("Sign out of Nostr?") },
            text = { Text("Peel Home will clear your Nostr session and stop listening on Nostr relays.") },
            confirmButton = {
                TextButton(onClick = {
                    confirmLogout = false
                    val engine = nostrEngine ?: return@TextButton
                    busy = true
                    localError = null
                    scope.launch {
                        try {
                            engine.logout()
                            notice = "Signed out of Nostr"
                        } catch (e: Exception) {
                            localError = e.message ?: "Could not sign out of Nostr"
                        } finally {
                            busy = false
                        }
                    }
                }) {
                    Text("Sign out", color = Theme.colors.destructive)
                }
            },
            dismissButton = {
                TextButton(onClick = { confirmLogout = false }) { Text("Cancel") }
            },
        )
    }
}
