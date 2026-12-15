package com.sphinx.peel.ui.components

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import coil3.compose.AsyncImage
import com.sphinx.peel.engine.NostrCustomEmoji
import com.sphinx.peel.ui.theme.Theme

/// Nostr's recognizable purple brand accent (matching `PeelUI`'s `NostrBrand`).
val NostrBrandPurple = Color(0xFF8B5CF6)

/// Crisp vector Nostr logo badge (purple disc with white stylized "N" / relay mark),
/// used on Nostr-only contacts, NIP-17 private group DMs, NIP-29 groups, and Nostr message indicators.
@Composable
fun NostrLogoBadge(
    size: Dp = 18.dp,
    modifier: Modifier = Modifier,
) {
    Box(
        modifier = modifier
            .size(size)
            .clip(CircleShape)
            .background(NostrBrandPurple)
            .testTag("nostr_logo_badge")
            .semantics { contentDescription = "Nostr" },
        contentAlignment = Alignment.Center,
    ) {
        Canvas(modifier = Modifier.size(size * 0.62f)) {
            val w = this.size.width
            val h = this.size.height
            val stroke = maxOf(1.4f, w * 0.16f)
            val path = Path().apply {
                moveTo(w * 0.18f, h * 0.84f)
                lineTo(w * 0.18f, h * 0.16f)
                lineTo(w * 0.82f, h * 0.84f)
                lineTo(w * 0.82f, h * 0.16f)
            }
            drawPath(
                path = path,
                color = Color.White,
                style = Stroke(width = stroke, cap = StrokeCap.Round, join = StrokeJoin.Round),
            )
            // Small crest dot at top-right evoking Nostr's ostrich/relay spark.
            drawCircle(
                color = Color.White,
                radius = maxOf(1.1f, w * 0.09f),
                center = Offset(w * 0.82f, h * 0.16f),
            )
        }
    }
}

/// Compact "Nostr" indicator shown on every Nostr message (especially visible inside merged chats).
@Composable
fun NostrMessageBadge(modifier: Modifier = Modifier) {
    Row(
        modifier = modifier
            .clip(RoundedCornerShape(999.dp))
            .background(NostrBrandPurple.copy(alpha = 0.15f))
            .padding(horizontal = 6.dp, vertical = 2.dp)
            .testTag("nostr_message_badge"),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        NostrLogoBadge(size = 12.dp)
        Text(
            text = "Nostr",
            style = MaterialTheme.typography.labelSmall.copy(fontSize = 10.sp),
            fontWeight = FontWeight.SemiBold,
            color = NostrBrandPurple,
        )
    }
}

/// NIP-30 custom emoji chips attached to a Nostr message (`message.stickerJson`).
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun NostrCustomEmojiBar(
    emojis: List<NostrCustomEmoji>,
    modifier: Modifier = Modifier,
) {
    if (emojis.isEmpty()) return
    FlowRow(
        modifier = modifier.testTag("nostr_custom_emoji_bar"),
        horizontalArrangement = Arrangement.spacedBy(6.dp),
        verticalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        for (emoji in emojis) {
            Row(
                modifier = Modifier
                    .clip(RoundedCornerShape(8.dp))
                    .background(Theme.colors.fieldFill)
                    .border(1.dp, Theme.colors.inputBorder, RoundedCornerShape(8.dp))
                    .padding(horizontal = 6.dp, vertical = 3.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                AsyncImage(
                    model = emoji.url,
                    contentDescription = ":${emoji.shortcode}:",
                    contentScale = ContentScale.Fit,
                    modifier = Modifier.size(20.dp),
                )
                Text(
                    text = ":${emoji.shortcode}:",
                    style = MaterialTheme.typography.labelSmall,
                    color = Theme.colors.secondaryText,
                )
            }
        }
    }
}
