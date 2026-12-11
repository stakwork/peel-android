package com.sphinx.peel.ui.you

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
import com.sphinx.peel.engine.Boxes
import com.sphinx.peel.engine.SignalRuntime
import com.sphinx.peel.engine.SignalState
import com.sphinx.peel.storage.Storage
import com.sphinx.peel.ui.payments.PageFrame
import com.sphinx.peel.ui.payments.QrCodeImage
import com.sphinx.peel.ui.theme.Theme
import kotlinx.coroutines.launch

/// Connections › Signal screen: thin `:app` host around `:transport-signal`'s [SignalSettingsContent].
@Composable
fun SignalSettingsScreen(
    storage: Storage,
    onBack: () -> Unit,
) {
    BackHandler(onBack = onBack)
    val scope = rememberCoroutineScope()
    val box = Boxes.model.links.firstOrNull()
    val signalEngine = remember(storage, box?.url, box?.token) {
        SignalRuntime.connectIfAvailable(storage, box?.url, box?.token)
    }
    val state by (signalEngine?.state?.collectAsState() ?: remember { mutableStateOf(SignalState()) })
    var busy by remember { mutableStateOf(false) }
    var localError by remember { mutableStateOf<String?>(null) }
    var confirmUnlink by remember { mutableStateOf(false) }

    LaunchedEffect(signalEngine) {
        if (signalEngine != null) {
            runCatching { signalEngine.refreshStatus() }
                .onFailure { localError = it.message }
        }
    }

    SignalSettingsContent(
        peelHomeHost = box?.shortName,
        state = state,
        busy = busy,
        error = localError ?: state.error,
        onBack = onBack,
        onStartLink = {
            val engine = signalEngine ?: return@SignalSettingsContent
            busy = true
            localError = null
            scope.launch {
                try {
                    engine.startLink()
                } catch (e: Exception) {
                    localError = e.message ?: "Could not start Signal linking"
                } finally {
                    busy = false
                }
            }
        },
        onSyncNow = {
            val engine = signalEngine ?: return@SignalSettingsContent
            busy = true
            localError = null
            scope.launch {
                try {
                    engine.refreshStatus()
                } catch (e: Exception) {
                    localError = e.message ?: "Could not sync Signal"
                } finally {
                    busy = false
                }
            }
        },
        onRequestUnlink = { confirmUnlink = true },
        qrCode = { data, size -> QrCodeImage(data, size = size) },
        pageFrame = { title, back, body -> PageFrame(title, back, body) },
    )

    if (confirmUnlink) {
        AlertDialog(
            onDismissRequest = { confirmUnlink = false },
            title = { Text("Unlink Signal?") },
            text = { Text("Peel Home will unlink this Signal secondary device. Your primary Signal phone app is unaffected.") },
            confirmButton = {
                TextButton(onClick = {
                    confirmUnlink = false
                    val engine = signalEngine ?: return@TextButton
                    busy = true
                    localError = null
                    scope.launch {
                        try {
                            engine.unlink()
                        } catch (e: Exception) {
                            localError = e.message ?: "Could not unlink Signal"
                        } finally {
                            busy = false
                        }
                    }
                }) {
                    Text("Unlink", color = Theme.colors.destructive)
                }
            },
            dismissButton = {
                TextButton(onClick = { confirmUnlink = false }) { Text("Cancel") }
            },
        )
    }
}
