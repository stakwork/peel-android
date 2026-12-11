package com.sphinx.peel.ui.components

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.sphinx.peel.engine.MessageTransport
import com.sphinx.peel.ui.theme.Theme

/// Composer transport pill for merged contacts: shows the active send app (*Peel*, *Signal*, or *Nostr*)
/// and cycles through linked transports as a one-tap per-message override when tapped.
@Composable
fun ComposerTransportPill(
    active: MessageTransport,
    isOverride: Boolean,
    onToggle: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val accent = when (active) {
        MessageTransport.SIGNAL -> SignalBrandBlue
        MessageTransport.NOSTR -> NostrBrandPurple
        MessageTransport.SPHINX -> Theme.colors.accent
    }
    val bg = when (active) {
        MessageTransport.SIGNAL -> SignalBrandBlue.copy(alpha = 0.14f)
        MessageTransport.NOSTR -> NostrBrandPurple.copy(alpha = 0.15f)
        MessageTransport.SPHINX -> Theme.colors.fieldFill
    }
    val border = if (isOverride) accent else Theme.colors.inputBorder
    val label = active.displayLabel()
    Row(
        modifier = modifier
            .clip(RoundedCornerShape(999.dp))
            .background(bg)
            .border(1.dp, border, RoundedCornerShape(999.dp))
            .clickable(onClick = onToggle)
            .padding(horizontal = 10.dp, vertical = 5.dp)
            .testTag("composer_transport_pill")
            .semantics { contentDescription = "Send via $label" },
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(5.dp),
    ) {
        when (active) {
            MessageTransport.SIGNAL -> SignalLogoBadge(size = 14.dp)
            MessageTransport.NOSTR -> NostrLogoBadge(size = 14.dp)
            MessageTransport.SPHINX -> PeelLogo(size = 14.dp)
        }
        Text(
            text = label,
            style = MaterialTheme.typography.labelMedium,
            fontWeight = FontWeight.SemiBold,
            color = when (active) {
                MessageTransport.SIGNAL -> SignalBrandBlue
                MessageTransport.NOSTR -> NostrBrandPurple
                MessageTransport.SPHINX -> Theme.colors.text
            },
        )
    }
}
