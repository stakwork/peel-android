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
import androidx.compose.ui.unit.dp
import com.sphinx.peel.engine.Boxes
import com.sphinx.peel.engine.Engine
import com.sphinx.peel.engine.ProtocolPlugins
import com.sphinx.peel.storage.Setting
import com.sphinx.peel.storage.Storage
import com.sphinx.peel.transport.core.EnabledProtocols
import com.sphinx.peel.transport.core.MessagingPluginDescriptor
import com.sphinx.peel.transport.core.MessagingProtocolID
import com.sphinx.peel.ui.components.NostrLogoBadge
import com.sphinx.peel.ui.components.SignalLogoBadge
import com.sphinx.peel.ui.payments.PageFrame
import com.sphinx.peel.ui.theme.Theme
import kotlinx.coroutines.launch

/// Profile › Messaging Protocols catalog screen (plan.md Work item 4 & d3 = b).
///
/// Lets the user opt into Signal and/or Nostr on demand (activating the plugin and
/// opening its setup screen), configure an added protocol, or remove it (unlinking
/// and wiping all local protocol chats, media, and credentials).
@Composable
fun MessagingProtocolsScreen(
    engine: Engine,
    storage: Storage,
    onBack: () -> Unit,
    onOpenSignal: () -> Unit,
    onOpenNostr: () -> Unit,
) {
    BackHandler(onBack = onBack)
    val scope = rememberCoroutineScope()
    val enabledVersion by storage.enabledProtocolsVersion.collectAsState()
    val enabled = remember(enabledVersion) { storage.enabledProtocols() }
    val box = Boxes.model.links.firstOrNull()
    val linkedSignalAccount = remember(enabledVersion, storage.value(Setting.SIGNAL_LINKED_ACCOUNT)) {
        storage.value(Setting.SIGNAL_LINKED_ACCOUNT)?.takeIf { it.isNotBlank() }
    }
    val connectedNostrNpub = remember(enabledVersion, storage.value(Setting.NOSTR_NPUB), storage.value(Setting.NOSTR_PUBKEY)) {
        (storage.value(Setting.NOSTR_NPUB) ?: storage.value(Setting.NOSTR_PUBKEY))?.takeIf { it.isNotBlank() }
    }

    var busyProtocol by remember { mutableStateOf<MessagingProtocolID?>(null) }
    var pendingRemoval by remember { mutableStateOf<MessagingPluginDescriptor?>(null) }
    var error by remember { mutableStateOf<String?>(null) }

    MessagingProtocolsContent(
        descriptors = MessagingPluginDescriptor.BUILT_IN,
        enabled = enabled,
        linkedSignalAccount = linkedSignalAccount,
        connectedNostrNpub = connectedNostrNpub,
        busyProtocol = busyProtocol,
        error = error,
        onBack = onBack,
        onAdd = { descriptor ->
            busyProtocol = descriptor.id
            error = null
            scope.launch {
                try {
                    ProtocolPlugins.enableProtocol(engine, storage, descriptor.id, box)
                    when (descriptor.id) {
                        MessagingProtocolID.SIGNAL -> onOpenSignal()
                        MessagingProtocolID.NOSTR -> onOpenNostr()
                    }
                } catch (e: Exception) {
                    error = e.message ?: "Could not add ${descriptor.displayName}"
                } finally {
                    busyProtocol = null
                }
            }
        },
        onConfigure = { descriptor ->
            when (descriptor.id) {
                MessagingProtocolID.SIGNAL -> onOpenSignal()
                MessagingProtocolID.NOSTR -> onOpenNostr()
            }
        },
        onRequestRemove = { descriptor ->
            pendingRemoval = descriptor
        },
    )

    pendingRemoval?.let { descriptor ->
        RemoveProtocolDialog(
            descriptor = descriptor,
            onDismiss = { pendingRemoval = null },
            onConfirm = {
                pendingRemoval = null
                busyProtocol = descriptor.id
                error = null
                scope.launch {
                    try {
                        ProtocolPlugins.disableProtocolAndWipe(engine, storage, descriptor.id)
                    } catch (e: Exception) {
                        error = e.message ?: "Could not remove ${descriptor.displayName}"
                    } finally {
                        busyProtocol = null
                    }
                }
            },
        )
    }
}

/// Pure, Robolectric-testable UI content for Profile › Messaging Protocols.
@Composable
fun MessagingProtocolsContent(
    descriptors: List<MessagingPluginDescriptor>,
    enabled: EnabledProtocols,
    linkedSignalAccount: String? = null,
    connectedNostrNpub: String? = null,
    busyProtocol: MessagingProtocolID? = null,
    error: String? = null,
    onBack: () -> Unit,
    onAdd: (MessagingPluginDescriptor) -> Unit,
    onConfigure: (MessagingPluginDescriptor) -> Unit,
    onRequestRemove: (MessagingPluginDescriptor) -> Unit,
) {
    PageFrame("Messaging Protocols", onBack) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(top = 8.dp)
                .testTag("messaging_protocols_screen"),
            verticalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            Text(
                text = "Add optional messaging protocols to Peel. Disabled protocols stay completely unloaded with zero background connections.",
                style = MaterialTheme.typography.bodyMedium,
                color = Theme.colors.secondaryText,
            )

            for (descriptor in descriptors) {
                val isAdded = enabled.isEnabled(descriptor.id)
                val isBusy = busyProtocol == descriptor.id
                val statusText = when (descriptor.id) {
                    MessagingProtocolID.SIGNAL -> when {
                        !isAdded -> "Not added"
                        !linkedSignalAccount.isNullOrBlank() -> "Linked: $linkedSignalAccount"
                        else -> "Added · Not linked yet"
                    }
                    MessagingProtocolID.NOSTR -> when {
                        !isAdded -> "Not added"
                        !connectedNostrNpub.isNullOrBlank() -> {
                            val short = if (connectedNostrNpub.length > 18) "${connectedNostrNpub.take(16)}…" else connectedNostrNpub
                            "Connected: $short"
                        }
                        else -> "Added · Not connected yet"
                    }
                }

                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(16.dp))
                        .background(Theme.colors.fieldFill)
                        .border(1.dp, Theme.colors.inputBorder, RoundedCornerShape(16.dp))
                        .padding(16.dp)
                        .testTag("protocol_card_${descriptor.id.raw}"),
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(12.dp),
                    ) {
                        when (descriptor.id) {
                            MessagingProtocolID.SIGNAL -> SignalLogoBadge(size = 36.dp)
                            MessagingProtocolID.NOSTR -> NostrLogoBadge(size = 36.dp)
                        }
                        Column(Modifier.weight(1f)) {
                            Text(
                                text = descriptor.displayName,
                                style = MaterialTheme.typography.titleMedium,
                                fontWeight = FontWeight.SemiBold,
                                color = Theme.colors.text,
                            )
                            Text(
                                text = statusText,
                                style = MaterialTheme.typography.labelMedium,
                                color = Theme.colors.secondaryText,
                                modifier = Modifier.testTag("protocol_status_${descriptor.id.raw}"),
                            )
                        }
                        if (isBusy) {
                            CircularProgressIndicator(modifier = Modifier.size(18.dp), strokeWidth = 2.dp)
                        }
                    }

                    Text(
                        text = descriptor.tagline,
                        style = MaterialTheme.typography.bodySmall,
                        color = Theme.colors.secondaryText,
                    )

                    if (!isAdded) {
                        Button(
                            onClick = { onAdd(descriptor) },
                            enabled = busyProtocol == null,
                            modifier = Modifier
                                .fillMaxWidth()
                                .testTag("protocol_add_${descriptor.id.raw}"),
                        ) {
                            Text("Add ${descriptor.displayName}")
                        }
                    } else {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(10.dp),
                        ) {
                            OutlinedButton(
                                onClick = { onConfigure(descriptor) },
                                enabled = busyProtocol == null,
                                modifier = Modifier
                                    .weight(1f)
                                    .testTag("protocol_configure_${descriptor.id.raw}"),
                            ) {
                                Text("Configure")
                            }
                            OutlinedButton(
                                onClick = { onRequestRemove(descriptor) },
                                enabled = busyProtocol == null,
                                modifier = Modifier
                                    .weight(1f)
                                    .testTag("protocol_remove_${descriptor.id.raw}"),
                            ) {
                                Text("Remove", color = Theme.colors.destructive)
                            }
                        }
                    }
                }
            }

            error?.takeIf { it.isNotBlank() }?.let { msg ->
                Spacer(Modifier.height(4.dp))
                Text(
                    text = msg,
                    style = MaterialTheme.typography.bodySmall,
                    color = Theme.colors.destructive,
                    modifier = Modifier.testTag("messaging_protocols_error"),
                )
            }
        }
    }
}

/// Confirmation dialog shown before removing an enabled protocol (plan.md `d3 = b`):
/// clearly explains that removing unlinks the account and wipes local protocol data.
@Composable
fun RemoveProtocolDialog(
    descriptor: MessagingPluginDescriptor,
    onDismiss: () -> Unit,
    onConfirm: () -> Unit,
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        modifier = Modifier.testTag("protocol_remove_dialog"),
        title = { Text("Remove ${descriptor.displayName}?") },
        text = {
            Text(
                "Removing ${descriptor.displayName} will unlink your ${descriptor.displayName} session and delete all local ${descriptor.displayName} chats, messages, cached media, and credentials from this device.",
            )
        },
        confirmButton = {
            TextButton(
                onClick = onConfirm,
                modifier = Modifier.testTag("protocol_remove_confirm"),
            ) {
                Text("Remove & Wipe", color = Theme.colors.destructive)
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text("Cancel")
            }
        },
    )
}
