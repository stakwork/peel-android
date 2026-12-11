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
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.sphinx.peel.engine.SignalState
import com.sphinx.peel.ui.components.SignalBrandBlue
import com.sphinx.peel.ui.components.SignalLogoBadge

/// Pure, Robolectric-testable UI content for Signal settings inside `:transport-signal`.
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
    qrCode: @Composable (data: String, size: Dp) -> Unit = { data, _ ->
        Text(
            text = data,
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            textAlign = TextAlign.Center,
        )
    },
    pageFrame: @Composable (title: String, onBack: () -> Unit, content: @Composable ColumnScope.() -> Unit) -> Unit = { title, back, body ->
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
            body()
        }
    },
) {
    val colors = MaterialTheme.colorScheme
    pageFrame("Signal", onBack) {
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
                color = colors.onSurface,
            )
            Text(
                text = "Send and receive end-to-end encrypted Signal messages in Peel through your Peel Home linked device.",
                style = MaterialTheme.typography.bodyMedium,
                color = colors.onSurfaceVariant,
                textAlign = TextAlign.Center,
            )

            // Peel Home relay connection status card
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(12.dp))
                    .background(colors.surfaceVariant)
                    .border(1.dp, colors.outlineVariant, RoundedCornerShape(12.dp))
                    .padding(14.dp)
                    .testTag("signal_home_status"),
                verticalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                Text(
                    text = "Peel Home Relay",
                    style = MaterialTheme.typography.labelMedium,
                    color = colors.onSurfaceVariant,
                )
                if (peelHomeHost != null) {
                    Text(
                        text = if (state.connected) "Connected to $peelHomeHost" else "Ready on $peelHomeHost",
                        style = MaterialTheme.typography.bodyMedium,
                        fontWeight = FontWeight.Medium,
                        color = colors.onSurface,
                    )
                } else {
                    Text(
                        text = "Link a Stadeum / Peel Home server first in You › Stadeum servers.",
                        style = MaterialTheme.typography.bodyMedium,
                        color = colors.onSurfaceVariant,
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
                        color = colors.onSurface,
                    )
                    state.aci?.let { aci ->
                        Text(
                            text = "ACI: $aci",
                            style = MaterialTheme.typography.bodySmall,
                            color = colors.onSurfaceVariant,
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
                        Text("Unlink Signal", color = colors.error)
                    }
                }
            } else {
                val qrUri = state.deviceLinkUri
                if (!qrUri.isNullOrBlank()) {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(12.dp))
                            .background(colors.surfaceVariant)
                            .border(1.dp, colors.outlineVariant, RoundedCornerShape(12.dp))
                            .padding(16.dp)
                            .testTag("signal_qr_card"),
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        qrCode(qrUri, 220.dp)
                        Text(
                            text = "Open Signal on your phone → Settings → Linked Devices → Link New Device and scan this QR code.",
                            style = MaterialTheme.typography.bodySmall,
                            color = colors.onSurfaceVariant,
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
                                    color = colors.onSurfaceVariant,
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
                    color = colors.error,
                    textAlign = TextAlign.Center,
                    modifier = Modifier.testTag("signal_error_text"),
                )
            }
        }
    }
}
