package com.sphinx.peel.ui.you

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.sphinx.peel.engine.NostrNip29Group
import com.sphinx.peel.engine.NostrState
import com.sphinx.peel.ui.components.NostrBrandPurple
import com.sphinx.peel.ui.components.NostrLogoBadge

/// Pure, Robolectric-testable UI content for Connections › Nostr.
@Composable
fun NostrSettingsContent(
    peelHomeHost: String?,
    state: NostrState,
    busy: Boolean,
    error: String?,
    notice: String? = null,
    nip29Groups: List<NostrNip29Group> = emptyList(),
    onBack: () -> Unit,
    onSignInKey: (String) -> Unit,
    onGenerateKey: () -> Unit,
    onConnectBunker: (String) -> Unit,
    onStartBunkerQr: () -> Unit,
    onCopyNpub: (String) -> Unit = {},
    onSaveServers: (relays: List<String>, blossomServers: List<String>) -> Unit = { _, _ -> },
    onBrowseNip29: (relayUrl: String) -> Unit = {},
    onJoinNip29: (group: NostrNip29Group, inviteCode: String?) -> Unit = { _, _ -> },
    onSyncNow: () -> Unit,
    onRequestLogout: () -> Unit,
    qrCode: @Composable (data: String, size: Dp) -> Unit = { data, _ ->
        Text(
            text = data,
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            textAlign = TextAlign.Center,
        )
    },
    pageFrame: @Composable (title: String, onBack: () -> Unit, content: @Composable ColumnScope.() -> Unit) -> Unit = { title, back, content ->
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 16.dp, vertical = 12.dp),
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                IconButton(onClick = back) {
                    Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Back")
                }
                Text(title, style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.SemiBold)
            }
            content()
        }
    },
) {
    var keyInput by remember { mutableStateOf("") }
    var bunkerInput by remember { mutableStateOf("") }
    var relaysText by remember(state.relays) { mutableStateOf(state.relays.joinToString("\n")) }
    var blossomText by remember(state.blossomServers) { mutableStateOf(state.blossomServers.joinToString("\n")) }
    var nip29RelayInput by remember { mutableStateOf("wss://groups.0xchat.com") }
    var nip29InviteInput by remember { mutableStateOf("") }

    pageFrame("Nostr", onBack) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(top = 8.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            NostrLogoBadge(size = 56.dp)
            Text(
                text = "Nostr Messaging",
                style = MaterialTheme.typography.titleLarge,
                fontWeight = FontWeight.SemiBold,
                color = MaterialTheme.colorScheme.onSurface,
            )
            Text(
                text = "Send and receive encrypted NIP-17 DMs, private group DMs, and NIP-29 relay groups in Peel through Peel Home.",
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                textAlign = TextAlign.Center,
            )

            // Peel Home relay connection status card
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(12.dp))
                    .background(MaterialTheme.colorScheme.surfaceVariant)
                    .border(1.dp, MaterialTheme.colorScheme.outlineVariant, RoundedCornerShape(12.dp))
                    .padding(14.dp)
                    .testTag("nostr_home_status"),
                verticalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                Text(
                    text = "Peel Home Relay",
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                if (peelHomeHost != null) {
                    Text(
                        text = if (state.streamConnected) "Connected to $peelHomeHost" else "Ready on $peelHomeHost",
                        style = MaterialTheme.typography.bodyMedium,
                        fontWeight = FontWeight.Medium,
                        color = MaterialTheme.colorScheme.onSurface,
                    )
                } else {
                    Text(
                        text = "Link a Stadeum / Peel Home server first in You › Stadeum servers.",
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }

            if (!error.isNullOrBlank()) {
                Text(
                    text = error,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.error,
                    modifier = Modifier.fillMaxWidth().testTag("nostr_error"),
                )
            }

            if (!notice.isNullOrBlank()) {
                Text(
                    text = notice,
                    style = MaterialTheme.typography.bodySmall,
                    color = NostrBrandPurple,
                    modifier = Modifier.fillMaxWidth().testTag("nostr_notice"),
                )
            }

            if (!state.connected) {
                // Local key / seed / generate card
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(12.dp))
                        .background(MaterialTheme.colorScheme.surfaceVariant)
                        .border(1.dp, MaterialTheme.colorScheme.outlineVariant, RoundedCornerShape(12.dp))
                        .padding(14.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    Text(
                        text = "Sign in with nsec or 12-word seed",
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.SemiBold,
                        color = MaterialTheme.colorScheme.onSurface,
                    )
                    OutlinedTextField(
                        value = keyInput,
                        onValueChange = { keyInput = it },
                        label = { Text("nsec1…, hex key, or 12 words") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth().testTag("nostr_key_input"),
                    )
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Button(
                            onClick = { onSignInKey(keyInput) },
                            enabled = !busy && peelHomeHost != null && keyInput.isNotBlank(),
                            modifier = Modifier.weight(1f).testTag("nostr_sign_in_key"),
                        ) {
                            Text("Sign in")
                        }
                        OutlinedButton(
                            onClick = onGenerateKey,
                            enabled = !busy && peelHomeHost != null,
                            modifier = Modifier.weight(1f).testTag("nostr_generate_key"),
                        ) {
                            Text("Generate key")
                        }
                    }
                }

                // NIP-46 Nostr Connect card
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(12.dp))
                        .background(MaterialTheme.colorScheme.surfaceVariant)
                        .border(1.dp, MaterialTheme.colorScheme.outlineVariant, RoundedCornerShape(12.dp))
                        .padding(14.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    Text(
                        text = "NIP-46 Nostr Connect",
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.SemiBold,
                        color = MaterialTheme.colorScheme.onSurface,
                    )
                    OutlinedTextField(
                        value = bunkerInput,
                        onValueChange = { bunkerInput = it },
                        label = { Text("bunker://…") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth().testTag("nostr_bunker_input"),
                    )
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Button(
                            onClick = { onConnectBunker(bunkerInput) },
                            enabled = !busy && peelHomeHost != null && bunkerInput.isNotBlank(),
                            modifier = Modifier.weight(1f).testTag("nostr_connect_bunker"),
                        ) {
                            Text("Connect bunker")
                        }
                        OutlinedButton(
                            onClick = onStartBunkerQr,
                            enabled = !busy && peelHomeHost != null,
                            modifier = Modifier.weight(1f).testTag("nostr_start_qr"),
                        ) {
                            Text("Show QR")
                        }
                    }

                    if (!state.nostrConnectUri.isNullOrBlank()) {
                        Column(
                            modifier = Modifier.fillMaxWidth().testTag("nostr_qr_card"),
                            horizontalAlignment = Alignment.CenterHorizontally,
                            verticalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            Text(
                                text = "Scan with Amber, nsecBunker, or another NIP-46 signer",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                textAlign = TextAlign.Center,
                            )
                            QrCodeImage(
                                state.nostrConnectUri,
                                size = 220.dp,
                            )
                            if (state.connectingBunker) {
                                Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                                ) {
                                    CircularProgressIndicator(modifier = Modifier.size(16.dp), strokeWidth = 2.dp, color = NostrBrandPurple)
                                    Text("Waiting for signer…", style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                                }
                            }
                        }
                    }
                }
            } else {
                // Connected identity card
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(12.dp))
                        .background(MaterialTheme.colorScheme.surfaceVariant)
                        .border(1.dp, MaterialTheme.colorScheme.outlineVariant, RoundedCornerShape(12.dp))
                        .padding(14.dp)
                        .testTag("nostr_account_card"),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Text(
                        text = if (state.mode == "nip46") "Connected via NIP-46 Bunker" else "Connected (Local Key)",
                        style = MaterialTheme.typography.labelMedium,
                        color = NostrBrandPurple,
                        fontWeight = FontWeight.SemiBold,
                    )
                    val npub = state.npub ?: state.pubkey.orEmpty()
                    if (npub.isNotBlank()) {
                        Text(
                            text = npub,
                            style = MaterialTheme.typography.bodyMedium,
                            fontWeight = FontWeight.Medium,
                            color = MaterialTheme.colorScheme.onSurface,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.testTag("nostr_npub"),
                        )
                    }
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        if (npub.isNotBlank()) {
                            OutlinedButton(
                                onClick = { onCopyNpub(npub) },
                                modifier = Modifier.weight(1f),
                            ) {
                                Text("Copy npub")
                            }
                        }
                        OutlinedButton(
                            onClick = onSyncNow,
                            enabled = !busy,
                            modifier = Modifier.weight(1f).testTag("nostr_sync_now"),
                        ) {
                            Text("Sync now")
                        }
                    }
                    OutlinedButton(
                        onClick = onRequestLogout,
                        enabled = !busy,
                        modifier = Modifier.fillMaxWidth().testTag("nostr_sign_out"),
                    ) {
                        Text("Sign out", color = MaterialTheme.colorScheme.error)
                    }
                }

                // Relays & Blossom media servers card
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(12.dp))
                        .background(MaterialTheme.colorScheme.surfaceVariant)
                        .border(1.dp, MaterialTheme.colorScheme.outlineVariant, RoundedCornerShape(12.dp))
                        .padding(14.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    Text(
                        text = "Relays & Blossom Media",
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.SemiBold,
                        color = MaterialTheme.colorScheme.onSurface,
                    )
                    OutlinedTextField(
                        value = relaysText,
                        onValueChange = { relaysText = it },
                        label = { Text("Relays (one wss:// URL per line)") },
                        minLines = 2,
                        maxLines = 4,
                        modifier = Modifier.fillMaxWidth().testTag("nostr_relays_input"),
                    )
                    OutlinedTextField(
                        value = blossomText,
                        onValueChange = { blossomText = it },
                        label = { Text("Blossom servers (one https:// URL per line)") },
                        minLines = 1,
                        maxLines = 3,
                        modifier = Modifier.fillMaxWidth().testTag("nostr_blossom_input"),
                    )
                    Button(
                        onClick = {
                            val relays = relaysText.lines().map { it.trim() }.filter { it.isNotEmpty() }
                            val blossom = blossomText.lines().map { it.trim() }.filter { it.isNotEmpty() }
                            onSaveServers(relays, blossom)
                        },
                        enabled = !busy,
                        modifier = Modifier.fillMaxWidth().testTag("nostr_save_config"),
                    ) {
                        Text("Save servers")
                    }
                }

                // NIP-29 Relay Groups browse & join card
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(12.dp))
                        .background(MaterialTheme.colorScheme.surfaceVariant)
                        .border(1.dp, MaterialTheme.colorScheme.outlineVariant, RoundedCornerShape(12.dp))
                        .padding(14.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    Text(
                        text = "NIP-29 Relay Groups",
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.SemiBold,
                        color = MaterialTheme.colorScheme.onSurface,
                    )
                    OutlinedTextField(
                        value = nip29RelayInput,
                        onValueChange = { nip29RelayInput = it },
                        label = { Text("NIP-29 relay URL (wss://…)") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth().testTag("nostr_nip29_relay_input"),
                    )
                    OutlinedTextField(
                        value = nip29InviteInput,
                        onValueChange = { nip29InviteInput = it },
                        label = { Text("Invite code (optional)") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth(),
                    )
                    OutlinedButton(
                        onClick = { onBrowseNip29(nip29RelayInput) },
                        enabled = !busy && nip29RelayInput.isNotBlank(),
                        modifier = Modifier.fillMaxWidth().testTag("nostr_browse_nip29"),
                    ) {
                        Text("Browse groups")
                    }
                    if (nip29Groups.isNotEmpty()) {
                        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                        for (group in nip29Groups) {
                            Row(
                                modifier = Modifier.fillMaxWidth().padding(vertical = 4.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                            ) {
                                NostrLogoBadge(size = 20.dp)
                                Column(Modifier.weight(1f)) {
                                    Text(
                                        text = group.name,
                                        style = MaterialTheme.typography.bodyMedium,
                                        fontWeight = FontWeight.Medium,
                                        color = MaterialTheme.colorScheme.onSurface,
                                    )
                                    group.about?.takeIf { it.isNotBlank() }?.let { about ->
                                        Text(
                                            text = about,
                                            style = MaterialTheme.typography.labelSmall,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                                            maxLines = 2,
                                            overflow = TextOverflow.Ellipsis,
                                        )
                                    }
                                }
                                OutlinedButton(
                                    onClick = { onJoinNip29(group, nip29InviteInput.takeIf { it.isNotBlank() }) },
                                    enabled = !busy,
                                ) {
                                    Text("Join")
                                }
                            }
                        }
                    }
                }
            }

            Spacer(Modifier.height(16.dp))
        }
    }
}
