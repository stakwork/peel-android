package com.sphinx.peel.ui.you

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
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
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import com.sphinx.peel.engine.Boxes
import com.sphinx.peel.engine.SignalRuntime
import com.sphinx.peel.engine.SignalState
import com.sphinx.peel.storage.Storage
import com.sphinx.peel.ui.components.SignalBrandBlue
import com.sphinx.peel.ui.components.SignalLogoBadge
import com.sphinx.peel.ui.payments.PageFrame
import com.sphinx.peel.ui.payments.QrCodeImage
import com.sphinx.peel.ui.theme.Theme
import kotlinx.coroutines.launch

/// Connections › Signal screen: links Peel to your Signal account via Peel Home's `/signal/*`
/// relay using Signal's Linked Device QR-code flow, shows Peel Home connection status,
/// and lets you sync or unlink.
@Composable
fun SignalSettingsScreen(
    storage: Storage,
    onBack: () -> Unit,
) {
    BackHandler(onBack = onBack)
    val scope = rememberCoroutineScope()
    val box = Boxes.model.links.firstOrNull()
    val signalEngine = remember(storage, box) { SignalRuntime.connectIfAvailable(storage, box) }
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

/// Pure, Robolectric-testable UI content for Connections › Signal.
@Composable
fun SignalSettingsContent(
    peelHomeHost: String?,
    state: SignalState,
    busy: Boolean,
    error: String?,
    onBack: () -> Unit,
    onStartLink: () -> Unit,
    onSyncNow: () -> Unit,
    onRequestUnlink: () -> Unit,
) {
    PageFrame("Signal", onBack) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(top = 8.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            SignalLogoBadge(size = 56.dp)
            Text(
                text = "Signal Messaging",
                style = MaterialTheme.typography.titleLarge,
                fontWeight = FontWeight.SemiBold,
                color = Theme.colors.text,
            )
            Text(
                text = "Send and receive end-to-end encrypted Signal messages in Peel through your Peel Home linked device.",
                style = MaterialTheme.typography.bodyMedium,
                color = Theme.colors.secondaryText,
                textAlign = TextAlign.Center,
            )

            // Peel Home relay connection status card
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(12.dp))
                    .background(Theme.colors.fieldFill)
                    .border(1.dp, Theme.colors.inputBorder, RoundedCornerShape(12.dp))
                    .padding(14.dp)
                    .testTag("signal_home_status"),
                verticalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                Text(
                    text = "Peel Home Relay",
                    style = MaterialTheme.typography.labelMedium,
                    color = Theme.colors.secondaryText,
                )
                if (peelHomeHost != null) {
                    Text(
                        text = if (state.connected) "Connected to $peelHomeHost" else "Ready on $peelHomeHost",
                        style = MaterialTheme.typography.bodyMedium,
                        fontWeight = FontWeight.Medium,
                        color = Theme.colors.text,
                    )
                } else {
                    Text(
                        text = "Link a Stadeum / Peel Home server first in You › Stadeum servers.",
                        style = MaterialTheme.typography.bodyMedium,
                        color = Theme.colors.secondaryText,
                    )
                }
            }

            if (state.linked) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(12.dp))
                        .background(SignalBrandBlue.copy(alpha = 0.08f))
                        .border(1.dp, SignalBrandBlue.copy(alpha = 0.35f), RoundedCornerShape(12.dp))
                        .padding(14.dp)
                        .testTag("signal_linked_card"),
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    Text(
                        text = "Linked Account",
                        style = MaterialTheme.typography.labelMedium,
                        color = SignalBrandBlue,
                    )
                    Text(
                        text = state.account ?: "Signal device linked",
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.SemiBold,
                        color = Theme.colors.text,
                    )
                    state.aci?.let { aci ->
                        Text(
                            text = "ACI: $aci",
                            style = MaterialTheme.typography.bodySmall,
                            color = Theme.colors.secondaryText,
                        )
                    }
                }

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    OutlinedButton(
                        onClick = onSyncNow,
                        enabled = !busy && peelHomeHost != null,
                        modifier = Modifier.weight(1f),
                    ) {
                        Text("Sync now")
                    }
                    OutlinedButton(
                        onClick = onRequestUnlink,
                        enabled = !busy && peelHomeHost != null,
                        modifier = Modifier
                            .weight(1f)
                            .testTag("signal_unlink_button"),
                    ) {
                        Text("Unlink Signal", color = Theme.colors.destructive)
                    }
                }
            } else {
                val qrUri = state.deviceLinkUri
                if (!qrUri.isNullOrBlank()) {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(12.dp))
                            .background(Theme.colors.fieldFill)
                            .border(1.dp, Theme.colors.inputBorder, RoundedCornerShape(12.dp))
                            .padding(16.dp)
                            .testTag("signal_qr_card"),
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        QrCodeImage(qrUri, size = 220.dp)
                        Text(
                            text = "Open Signal on your phone → Settings → Linked Devices → Link New Device and scan this QR code.",
                            style = MaterialTheme.typography.bodySmall,
                            color = Theme.colors.secondaryText,
                            textAlign = TextAlign.Center,
                        )
                        if (state.linking) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                            ) {
                                CircularProgressIndicator(modifier = Modifier.size(16.dp), strokeWidth = 2.dp)
                                Text(
                                    text = "Waiting for Signal phone confirmation…",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = Theme.colors.secondaryText,
                                )
                            }
                        }
                    }
                }

                Button(
                    onClick = onStartLink,
                    enabled = !busy && peelHomeHost != null,
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("signal_link_button"),
                ) {
                    Text(if (qrUri.isNullOrBlank()) "Link Signal Account" else "Generate New QR Code")
                }
            }

            error?.takeIf { it.isNotBlank() }?.let { msg ->
                Spacer(Modifier.height(4.dp))
                Text(
                    text = msg,
                    style = MaterialTheme.typography.bodySmall,
                    color = Theme.colors.destructive,
                    textAlign = TextAlign.Center,
                    modifier = Modifier.testTag("signal_error_text"),
                )
            }
        }
    }
}
