package com.sphinx.peel.ui.components

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.InsertDriveFile
import androidx.compose.material.icons.filled.Download
import androidx.compose.material.icons.filled.GraphicEq
import androidx.compose.material.icons.filled.Image
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Videocam
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import coil3.compose.AsyncImage
import com.sphinx.peel.engine.DefaultTransport
import com.sphinx.peel.engine.MessageTransport
import com.sphinx.peel.engine.SignalAttachmentRef
import com.sphinx.peel.engine.SignalQuote
import com.sphinx.peel.engine.SignalReaction
import com.sphinx.peel.engine.SignalSticker
import com.sphinx.peel.ui.theme.Theme
import java.io.File

/// Signal's recognizable brand blue.
val SignalBrandBlue = Color(0xFF3A76F0)

/// Crisp vector Signal logo badge (blue disc with dashed outer ring and white speech bubble),
/// used on Signal-only contacts/groups in the chat list and on Signal message indicators.
@Composable
fun SignalLogoBadge(
    size: Dp = 18.dp,
    modifier: Modifier = Modifier,
) {
    Box(
        modifier = modifier
            .size(size)
            .clip(CircleShape)
            .background(SignalBrandBlue)
            .testTag("signal_logo_badge")
            .semantics { contentDescription = "Signal" },
        contentAlignment = Alignment.Center,
    ) {
        Canvas(modifier = Modifier.size(size * 0.78f)) {
            val w = this.size.width
            val h = this.size.height
            val cx = w / 2f
            val cy = h / 2f
            val r = minOf(w, h) * 0.44f
            // Outer dashed ring characteristic of the Signal mark.
            drawCircle(
                color = Color.White.copy(alpha = 0.85f),
                radius = r,
                center = Offset(cx, cy),
                style = Stroke(
                    width = maxOf(1.2f, w * 0.08f),
                    cap = StrokeCap.Round,
                    pathEffect = PathEffect.dashPathEffect(floatArrayOf(w * 0.14f, w * 0.11f), 0f),
                ),
            )
            // Inner speech bubble + tail.
            val innerR = r * 0.66f
            drawCircle(
                color = Color.White,
                radius = innerR,
                center = Offset(cx, cy),
            )
            val tail = Path().apply {
                moveTo(cx - innerR * 0.55f, cy + innerR * 0.35f)
                lineTo(cx - innerR * 0.95f, cy + innerR * 0.92f)
                lineTo(cx - innerR * 0.12f, cy + innerR * 0.75f)
                close()
            }
            drawPath(tail, color = Color.White)
        }
    }
}

/// Compact "Signal" indicator shown on every Signal message (especially visible inside merged chats).
@Composable
fun SignalMessageBadge(modifier: Modifier = Modifier) {
    Row(
        modifier = modifier
            .clip(RoundedCornerShape(999.dp))
            .background(SignalBrandBlue.copy(alpha = 0.14f))
            .padding(horizontal = 6.dp, vertical = 2.dp)
            .testTag("signal_message_badge"),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        SignalLogoBadge(size = 12.dp)
        Text(
            text = "Signal",
            style = MaterialTheme.typography.labelSmall.copy(fontSize = 10.sp),
            fontWeight = FontWeight.SemiBold,
            color = SignalBrandBlue,
        )
    }
}

/// Grouped emoji reaction chips under a Signal message.
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun SignalReactionsBar(
    reactions: List<SignalReaction>,
    modifier: Modifier = Modifier,
    onToggle: ((String) -> Unit)? = null,
) {
    if (reactions.isEmpty()) return
    val grouped = reactions.groupBy { it.emoji }
    FlowRow(
        modifier = modifier.testTag("signal_reactions_bar"),
        horizontalArrangement = Arrangement.spacedBy(4.dp),
        verticalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        for ((emoji, list) in grouped) {
            Row(
                modifier = Modifier
                    .clip(RoundedCornerShape(999.dp))
                    .background(Theme.colors.fieldFill)
                    .border(1.dp, Theme.colors.inputBorder, RoundedCornerShape(999.dp))
                    .let { m -> if (onToggle != null) m.clickable { onToggle(emoji) } else m }
                    .padding(horizontal = 8.dp, vertical = 3.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(3.dp),
            ) {
                Text(emoji, fontSize = 13.sp)
                if (list.size > 1) {
                    Text(
                        text = list.size.toString(),
                        style = MaterialTheme.typography.labelSmall,
                        color = Theme.colors.secondaryText,
                    )
                }
            }
        }
    }
}

/// Quick reaction picker row for Signal message context menus.
@Composable
fun SignalQuickReactionsRow(
    onSelect: (String) -> Unit,
    modifier: Modifier = Modifier,
) {
    val emojis = listOf("👍", "❤️", "😂", "😮", "😢", "🙏")
    Row(
        modifier = modifier
            .fillMaxWidth()
            .padding(horizontal = 8.dp, vertical = 4.dp),
        horizontalArrangement = Arrangement.SpaceEvenly,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        for (emoji in emojis) {
            Text(
                text = emoji,
                fontSize = 22.sp,
                modifier = Modifier
                    .clip(CircleShape)
                    .clickable { onSelect(emoji) }
                    .padding(6.dp),
            )
        }
    }
}

/// Compact quoted reply block above a Signal message.
@Composable
fun SignalQuotePreview(
    quote: SignalQuote,
    modifier: Modifier = Modifier,
) {
    val quoteText = quote.text?.takeIf { it.isNotBlank() } ?: return
    Row(
        modifier = modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(8.dp))
            .background(SignalBrandBlue.copy(alpha = 0.08f))
            .padding(horizontal = 8.dp, vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(
            Modifier
                .width(3.dp)
                .height(26.dp)
                .clip(RoundedCornerShape(2.dp))
                .background(SignalBrandBlue),
        )
        Spacer(Modifier.width(8.dp))
        Column(Modifier.weight(1f)) {
            quote.author?.takeIf { it.isNotBlank() }?.let { author ->
                Text(
                    text = author,
                    style = MaterialTheme.typography.labelSmall,
                    fontWeight = FontWeight.SemiBold,
                    color = SignalBrandBlue,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            Text(
                text = quoteText,
                style = MaterialTheme.typography.bodySmall,
                color = Theme.colors.secondaryText,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

/// Signal sticker message card.
@Composable
fun SignalStickerCard(
    sticker: SignalSticker,
    modifier: Modifier = Modifier,
) {
    Row(
        modifier = modifier
            .clip(RoundedCornerShape(12.dp))
            .background(Theme.colors.fieldFill)
            .border(1.dp, Theme.colors.inputBorder, RoundedCornerShape(12.dp))
            .padding(horizontal = 12.dp, vertical = 10.dp)
            .testTag("signal_sticker_card"),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        SignalLogoBadge(size = 20.dp)
        Column {
            Text(
                text = "Sticker #${sticker.stickerId}",
                style = MaterialTheme.typography.bodyMedium,
                fontWeight = FontWeight.Medium,
                color = Theme.colors.text,
            )
            Text(
                text = sticker.packId.take(12),
                style = MaterialTheme.typography.labelSmall,
                color = Theme.colors.secondaryText,
            )
        }
    }
}

/// Renders a Signal or Nostr attachment (photo, video, voice note, or document/file).
@Composable
fun SignalAttachmentCard(
    attachment: SignalAttachmentRef,
    modifier: Modifier = Modifier,
    accentColor: Color = SignalBrandBlue,
    onDownload: (() -> Unit)? = null,
    onOpen: ((File) -> Unit)? = null,
) {
    val localFile = attachment.localPath?.let(::File)?.takeIf { it.exists() }
    Column(
        modifier = modifier
            .clip(RoundedCornerShape(12.dp))
            .background(Theme.colors.fieldFill)
            .border(1.dp, Theme.colors.inputBorder, RoundedCornerShape(12.dp))
            .testTag("signal_attachment_card"),
    ) {
        if (attachment.isImage && localFile != null) {
            AsyncImage(
                model = localFile,
                contentDescription = attachment.caption ?: attachment.filename ?: "Photo",
                contentScale = ContentScale.Crop,
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(max = 220.dp)
                    .clickable(enabled = onOpen != null) { onOpen?.invoke(localFile) },
            )
        } else {
            val icon = when {
                attachment.isImage -> Icons.Filled.Image
                attachment.isVideo -> Icons.Filled.Videocam
                attachment.isAudio -> Icons.Filled.GraphicEq
                else -> Icons.AutoMirrored.Filled.InsertDriveFile
            }
            val label = when {
                attachment.voiceNote -> "Voice note"
                attachment.isAudio -> attachment.filename ?: "Audio"
                attachment.isVideo -> attachment.filename ?: "Video"
                attachment.isImage -> attachment.filename ?: "Photo"
                else -> attachment.filename ?: "Document"
            }
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clickable(enabled = localFile != null && onOpen != null || localFile == null && onDownload != null) {
                        if (localFile != null) onOpen?.invoke(localFile) else onDownload?.invoke()
                    }
                    .padding(horizontal = 12.dp, vertical = 10.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Icon(icon, contentDescription = label, tint = accentColor, modifier = Modifier.size(22.dp))
                Column(Modifier.weight(1f)) {
                    Text(
                        text = label,
                        style = MaterialTheme.typography.bodyMedium,
                        fontWeight = FontWeight.Medium,
                        color = Theme.colors.text,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    val subtitle = buildString {
                        attachment.size?.let { append(formatByteSize(it)) }
                        if (localFile == null && attachment.id != null) {
                            if (isNotEmpty()) append(" · ")
                            append("Tap to download")
                        }
                    }
                    if (subtitle.isNotEmpty()) {
                        Text(
                            text = subtitle,
                            style = MaterialTheme.typography.labelSmall,
                            color = Theme.colors.secondaryText,
                        )
                    }
                }
                if (localFile == null && attachment.id != null) {
                    Icon(Icons.Filled.Download, contentDescription = "Download", tint = accentColor, modifier = Modifier.size(18.dp))
                } else if (attachment.isAudio || attachment.isVideo) {
                    Icon(Icons.Filled.PlayArrow, contentDescription = "Play", tint = accentColor, modifier = Modifier.size(20.dp))
                }
            }
        }
        attachment.caption?.takeIf { it.isNotBlank() }?.let { caption ->
            Text(
                text = caption,
                style = MaterialTheme.typography.bodySmall,
                color = Theme.colors.text,
                modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp),
            )
        }
    }
}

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

/// Human-readable label for a concrete `MessageTransport`.
fun MessageTransport.displayLabel(): String = when (this) {
    MessageTransport.SPHINX -> "Peel"
    MessageTransport.SIGNAL -> "Signal"
    MessageTransport.NOSTR -> "Nostr"
}

/// Human-readable label for a merged contact's `DefaultTransport`.
fun DefaultTransport.displayLabel(): String = when (this) {
    DefaultTransport.SPHINX -> "Peel"
    DefaultTransport.SIGNAL -> "Signal"
    DefaultTransport.NOSTR -> "Nostr"
    DefaultTransport.LAST_USED -> "Reply via last app"
}

private fun formatByteSize(bytes: Long): String = when {
    bytes < 1024L -> "$bytes B"
    bytes < 1024L * 1024L -> "${bytes / 1024L} KB"
    else -> String.format(java.util.Locale.US, "%.1f MB", bytes / (1024.0 * 1024.0))
}
