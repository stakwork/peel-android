package com.sphinx.peel.ui.components

import android.content.Intent
import android.net.Uri
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.LinkAnnotation
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextLinkStyles
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.withLink
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.sphinx.peel.ClipboardUtil
import com.sphinx.peel.R
import com.sphinx.peel.engine.LinkMetadataParser
import com.sphinx.peel.engine.Mentions
import com.sphinx.peel.engine.MessageMarkup
import com.sphinx.peel.engine.MessageMarkup.Block
import com.sphinx.peel.engine.MessageMarkup.Emphasis
import com.sphinx.peel.engine.MessageMarkup.Inline
import com.sphinx.peel.engine.MessageMarkup.Kind
import com.sphinx.peel.engine.PublicAppLink
import com.sphinx.peel.ui.apps.LocalLinkOpener
import com.sphinx.peel.ui.apps.LocalWebSheetOpener
import com.sphinx.peel.ui.apps.openInBrowser
import com.sphinx.peel.ui.theme.Theme
import com.sphinx.peel.ui.toast.LocalToast
import com.sphinx.peel.ui.toast.ToastType
import kotlinx.coroutines.delay

/// Message text as `MessageMarkup` reads it: links, mentions, inline code and
/// emphasis marked, list items with a hanging indent, headings larger, quotes
/// behind a bar, ``` blocks as code. Drawn like peel's `Apps/Shared/MessageText.swift`.
/// `myAliases` are what a mention of you looks like (`Mentions.ownAliases`);
/// empty in the agent chat. `maxLines` caps each paragraph (a list row's preview).
/// In full messages (`maxLines == Int.MAX_VALUE`), web links render as tinted link
/// object blocks (favicon, hostname, shortened page title, sidebar/in-app icon,
/// browser-tab arrow, and copy-link icon).
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun MessageText(
    text: String,
    modifier: Modifier = Modifier,
    myAliases: Set<String> = emptySet(),
    style: TextStyle = MaterialTheme.typography.bodyMedium,
    color: Color = Theme.colors.text,
    maxLines: Int = Int.MAX_VALUE,
    /// Whether its links show their pages' titles and icons unasked ([com.sphinx.peel.engine.LinkPreviewRules.loads]);
    /// off, a link shows its host and path, and nothing is read.
    loadsPreviews: Boolean = false,
) {
    val blocks = remember(text) { MessageMarkup.blocks(MessageMarkup.preview(text)?.text ?: text) }
    val palette = Theme.colors
    val context = LocalContext.current
    val toast = LocalToast.current
    val linkCopiedText = stringResource(R.string.ppl_link_copied)
    val linkOpener = LocalLinkOpener.current
    val webSheetOpener = LocalWebSheetOpener.current
    val openLink = remember(context, linkOpener) {
        { url: String ->
            if (linkOpener != null) {
                linkOpener.open(url)
            } else {
                try {
                    context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url)).addCategory(Intent.CATEGORY_BROWSABLE))
                } catch (_: Exception) {
                    // No browser to open it: nothing to do.
                }
            }
        }
    }
    val openExternal = remember(context) { { url: String -> openInBrowser(context, url) } }
    val copyLink = remember(context, toast, linkCopiedText) {
        { url: String ->
            ClipboardUtil.copySensitive(context, "link", url)
            toast.show(linkCopiedText, ToastType.Success)
        }
    }
    val openInSidebar = remember(webSheetOpener, openLink) {
        { url: String ->
            if (webSheetOpener != null) {
                webSheetOpener(url)
            } else {
                openLink(url)
            }
        }
    }
    val base = style.fontSize.takeIf { it != TextUnit.Unspecified } ?: 14.sp
    val body = style.copy(color = color, lineHeight = (base.value * 1.4f).sp)
    val useLinkBlocks = maxLines == Int.MAX_VALUE

    @Composable
    fun line(source: String, size: TextUnit = base, weight: FontWeight? = null, modifier: Modifier = Modifier) {
        val segments = remember(source, useLinkBlocks) {
            if (useLinkBlocks) splitLinkSegments(MessageMarkup.inlines(source)) else null
        }
        val hasLinkBlocks = segments != null && segments.any { it is LineSegment.Links }
        if (!hasLinkBlocks) {
            val annotated = remember(source, myAliases, palette, base) {
                attributed(source, myAliases, palette, base, openLink)
            }
            Text(
                annotated,
                style = body.copy(fontSize = size, fontWeight = weight, lineHeight = (size.value * 1.4f).sp),
                maxLines = maxLines,
                overflow = TextOverflow.Ellipsis,
                modifier = modifier,
            )
        } else {
            Column(modifier, verticalArrangement = Arrangement.spacedBy(5.dp)) {
                for (segment in segments) {
                    when (segment) {
                        is LineSegment.TextRun -> {
                            val annotated = remember(segment.inlines, myAliases, palette, base) {
                                attributedInlines(segment.inlines, myAliases, palette, base, openLink)
                            }
                            Text(
                                annotated,
                                style = body.copy(fontSize = size, fontWeight = weight, lineHeight = (size.value * 1.4f).sp),
                            )
                        }
                        is LineSegment.Links -> {
                            FlowRow(
                                horizontalArrangement = Arrangement.spacedBy(6.dp),
                                verticalArrangement = Arrangement.spacedBy(6.dp),
                            ) {
                                for (item in segment.items) {
                                    LinkObjectBlock(
                                        url = item.url,
                                        customLabel = item.label,
                                        loadsPreview = loadsPreviews,
                                        onOpenSidebar = { openInSidebar(item.url) },
                                        onOpenExternal = { openExternal(item.url) },
                                        onCopyLink = { copyLink(item.url) },
                                    )
                                }
                            }
                        }
                    }
                }
            }
        }
    }

    Column(modifier, verticalArrangement = Arrangement.spacedBy(4.dp)) {
        for (block in blocks) {
            when (block) {
                is Block.Paragraph -> line(block.text)
                is Block.Item -> Row(Modifier.padding(start = 4.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("•", style = body, color = palette.secondaryText)
                    line(block.text, modifier = Modifier.weight(1f))
                }
                is Block.Numbered -> Row(Modifier.padding(start = 4.dp), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text(
                        "${block.number}.",
                        style = body.copy(fontFeatureSettings = "tnum"),
                        color = palette.secondaryText,
                    )
                    line(block.text, modifier = Modifier.weight(1f))
                }
                is Block.Heading -> line(
                    block.text,
                    size = (base.value + (if (block.level == 1) 6 else if (block.level == 2) 3 else 1)).sp,
                    weight = FontWeight.SemiBold,
                    modifier = Modifier.padding(top = 2.dp),
                )
                is Block.Quote -> Row(Modifier.height(IntrinsicSize.Min)) {
                    Box(
                        Modifier
                            .width(3.dp)
                            .fillMaxHeight()
                            .clip(RoundedCornerShape(50))
                            .background(palette.secondaryText.copy(alpha = 0.4f)),
                    )
                    line(block.text, modifier = Modifier.weight(1f).padding(start = 9.dp))
                }
                is Block.Code -> Text(
                    block.text,
                    style = body.copy(fontFamily = FontFamily.Monospace, fontSize = (base.value - 1).sp, lineHeight = ((base.value - 1) * 1.4f).sp),
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(8.dp))
                        .background(palette.codeFill)
                        .padding(horizontal = 10.dp, vertical = 8.dp),
                )
            }
        }
    }
}

private data class WebLinkItem(val url: String, val label: String?)

private sealed interface LineSegment {
    data class TextRun(val inlines: List<Inline>) : LineSegment
    data class Links(val items: List<WebLinkItem>) : LineSegment
}

private fun splitLinkSegments(inlines: List<Inline>): List<LineSegment> {
    val result = mutableListOf<LineSegment>()
    val textBuffer = mutableListOf<Inline>()
    val linkBuffer = mutableListOf<WebLinkItem>()

    fun flushText() {
        val trimmed = trimEdgeWhitespace(textBuffer)
        if (trimmed.isNotEmpty()) result.add(LineSegment.TextRun(trimmed))
        textBuffer.clear()
    }

    fun flushLinks() {
        if (linkBuffer.isNotEmpty()) {
            result.add(LineSegment.Links(linkBuffer.toList()))
            linkBuffer.clear()
        }
    }

    for (inline in inlines) {
        val item = webLinkItem(inline)
        if (item != null) {
            if (textBuffer.isNotEmpty()) {
                val onlySpace = textBuffer.all { it.kind == null && it.text.isBlank() }
                if (onlySpace && linkBuffer.isNotEmpty()) {
                    textBuffer.clear()
                } else {
                    flushLinks()
                    flushText()
                }
            }
            linkBuffer.add(item)
        } else {
            if (linkBuffer.isNotEmpty()) {
                if (inline.kind == null && inline.text.isBlank()) {
                    textBuffer.add(inline)
                    continue
                }
                flushLinks()
            }
            textBuffer.add(inline)
        }
    }
    flushLinks()
    flushText()
    return result
}

private fun webLinkItem(inline: Inline): WebLinkItem? = when (val kind = inline.kind) {
    is Kind.Link -> {
        if (LinkMetadataParser.isWebUrl(kind.url) && PublicAppLink.parse(kind.url) == null) {
            WebLinkItem(kind.url, null)
        } else {
            null
        }
    }
    is Kind.NamedLink -> {
        if (LinkMetadataParser.isWebUrl(kind.url) && PublicAppLink.parse(kind.url) == null) {
            WebLinkItem(kind.url, inline.text.trim().takeIf { it.isNotEmpty() })
        } else {
            null
        }
    }
    else -> null
}

private fun trimEdgeWhitespace(inlines: List<Inline>): List<Inline> {
    val items = inlines.toMutableList()
    while (items.isNotEmpty() && items.first().kind == null) {
        val first = items.first()
        val trimmed = first.text.trimStart()
        if (trimmed.isEmpty()) {
            items.removeAt(0)
        } else {
            items[0] = first.copy(text = trimmed)
            break
        }
    }
    while (items.isNotEmpty() && items.last().kind == null) {
        val last = items.last()
        val trimmed = last.text.trimEnd()
        if (trimmed.isEmpty()) {
            items.removeAt(items.lastIndex)
        } else {
            items[items.lastIndex] = last.copy(text = trimmed)
            break
        }
    }
    return items
}

/// A tinted link object block: site favicon (with clean globe fallback), hostname,
/// shortened page title, sidebar/in-app icon, external browser-tab arrow, and copy-link icon.
@Composable
private fun LinkObjectBlock(
    url: String,
    customLabel: String?,
    loadsPreview: Boolean,
    onOpenSidebar: () -> Unit,
    onOpenExternal: () -> Unit,
    onCopyLink: () -> Unit,
) {
    val palette = Theme.colors
    LaunchedEffect(url, loadsPreview) { if (loadsPreview) LinkPreviewCache.load(url) }
    // Not even what another message's link read: one that may not load shows only its address.
    val entry = if (loadsPreview) LinkPreviewCache.entries[url] else null
    val host = remember(url) { LinkMetadataParser.displayHost(url) }
    val fallbackPath = remember(url) { LinkMetadataParser.fallbackPath(url) }
    val rawTitle = customLabel ?: entry?.title ?: fallbackPath
    val shownTitle = rawTitle?.let { LinkMetadataParser.shortenedTitle(it, limit = 44) }
    val isFallbackPath = customLabel == null && entry?.title == null && shownTitle != null
    val shape = RoundedCornerShape(7.dp)
    var copyTrigger by remember(url) { mutableIntStateOf(0) }
    var copied by remember(url) { mutableStateOf(false) }
    LaunchedEffect(copyTrigger) {
        if (copyTrigger > 0) {
            copied = true
            delay(1_500L)
            copied = false
        }
    }

    Row(
        modifier = Modifier
            .clip(shape)
            .background(palette.linkBlockFill)
            .border(1.dp, palette.linkBlockBorder, shape),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Row(
            modifier = Modifier
                .clickable(role = Role.Button, onClick = onOpenSidebar)
                .padding(horizontal = 8.dp, vertical = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            val favicon = entry?.favicon
            if (favicon != null) {
                Image(
                    bitmap = favicon,
                    contentDescription = null,
                    contentScale = ContentScale.Fit,
                    modifier = Modifier
                        .size(14.dp)
                        .clip(RoundedCornerShape(3.dp)),
                )
            } else {
                GlobeGlyph(color = palette.secondaryText)
            }
            Text(
                text = host,
                color = palette.link,
                fontSize = 13.sp,
                fontWeight = FontWeight.SemiBold,
                maxLines = 1,
                softWrap = false,
            )
            if (!shownTitle.isNullOrEmpty()) {
                Text(
                    text = "·",
                    color = palette.secondaryText.copy(alpha = 0.6f),
                    fontSize = 13.sp,
                    maxLines = 1,
                )
                Text(
                    text = shownTitle,
                    color = if (isFallbackPath) palette.secondaryText else palette.text,
                    fontSize = 13.sp,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.widthIn(max = 165.dp),
                )
            }
        }
        Box(
            Modifier
                .width(1.dp)
                .height(16.dp)
                .background(palette.linkBlockDivider),
        )
        Row(
            modifier = Modifier.padding(horizontal = 3.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Box(
                modifier = Modifier
                    .size(28.dp)
                    .clip(RoundedCornerShape(5.dp))
                    .clickable(role = Role.Button, onClick = onOpenSidebar)
                    .semantics { contentDescription = "Open $host in sidebar" },
                contentAlignment = Alignment.Center,
            ) {
                SidebarGlyph(color = palette.secondaryText)
            }
            Box(
                modifier = Modifier
                    .size(28.dp)
                    .clip(RoundedCornerShape(5.dp))
                    .clickable(role = Role.Button, onClick = onOpenExternal)
                    .semantics { contentDescription = "Open $host in browser tab" },
                contentAlignment = Alignment.Center,
            ) {
                ExternalArrowGlyph(color = palette.secondaryText)
            }
            Box(
                modifier = Modifier
                    .size(28.dp)
                    .clip(RoundedCornerShape(5.dp))
                    .clickable(role = Role.Button, onClick = {
                        onCopyLink()
                        copyTrigger += 1
                    })
                    .semantics { contentDescription = if (copied) "Copied $host link" else "Copy $host link" },
                contentAlignment = Alignment.Center,
            ) {
                if (copied) {
                    CheckGlyph(color = palette.confirmed)
                } else {
                    CopyGlyph(color = palette.secondaryText)
                }
            }
        }
    }
}

@Composable
private fun GlobeGlyph(color: Color) {
    Canvas(Modifier.size(13.dp)) {
        val stroke = Stroke(width = 1.25.dp.toPx(), cap = StrokeCap.Round, join = StrokeJoin.Round)
        val r = size.minDimension / 2f - 1f
        val c = Offset(size.width / 2f, size.height / 2f)
        drawCircle(color = color, radius = r, center = c, style = stroke)
        drawLine(color = color, start = Offset(c.x - r, c.y), end = Offset(c.x + r, c.y), strokeWidth = 1.1.dp.toPx())
        drawOval(
            color = color,
            topLeft = Offset(c.x - r * 0.45f, c.y - r),
            size = Size(r * 0.9f, r * 2f),
            style = stroke,
        )
    }
}

@Composable
private fun SidebarGlyph(color: Color) {
    Canvas(Modifier.size(13.dp)) {
        val w = size.width
        val h = size.height
        val inset = 1.dp.toPx()
        val stroke = Stroke(width = 1.3.dp.toPx(), cap = StrokeCap.Round, join = StrokeJoin.Round)
        drawRoundRect(
            color = color,
            topLeft = Offset(inset, inset),
            size = Size(w - inset * 2, h - inset * 2),
            cornerRadius = CornerRadius(2.dp.toPx()),
            style = stroke,
        )
        val splitX = inset + (w - inset * 2) * 0.65f
        drawLine(
            color = color,
            start = Offset(splitX, inset),
            end = Offset(splitX, h - inset),
            strokeWidth = 1.3.dp.toPx(),
        )
    }
}

@Composable
private fun ExternalArrowGlyph(color: Color) {
    Canvas(Modifier.size(13.dp)) {
        val w = size.width
        val h = size.height
        val pad = 2.5.dp.toPx()
        val sw = 1.4.dp.toPx()
        drawLine(color, Offset(pad, h - pad), Offset(w - pad, pad), strokeWidth = sw, cap = StrokeCap.Round)
        drawLine(color, Offset(w * 0.38f, pad), Offset(w - pad, pad), strokeWidth = sw, cap = StrokeCap.Round)
        drawLine(color, Offset(w - pad, pad), Offset(w - pad, h * 0.62f), strokeWidth = sw, cap = StrokeCap.Round)
    }
}

@Composable
private fun CopyGlyph(color: Color) {
    Canvas(Modifier.size(13.dp)) {
        val w = size.width
        val h = size.height
        val inset = 1.2.dp.toPx()
        val stroke = Stroke(width = 1.3.dp.toPx(), cap = StrokeCap.Round, join = StrokeJoin.Round)
        val radius = 1.5.dp.toPx()
        val backPath = Path().apply {
            moveTo(inset, h * 0.64f)
            lineTo(inset, inset + radius)
            quadraticTo(inset, inset, inset + radius, inset)
            lineTo(w * 0.64f, inset)
        }
        drawPath(path = backPath, color = color, style = stroke)
        val frontLeft = w * 0.34f
        val frontTop = h * 0.34f
        drawRoundRect(
            color = color,
            topLeft = Offset(frontLeft, frontTop),
            size = Size(w - frontLeft - inset, h - frontTop - inset),
            cornerRadius = CornerRadius(radius),
            style = stroke,
        )
    }
}

@Composable
private fun CheckGlyph(color: Color) {
    Canvas(Modifier.size(13.dp)) {
        val w = size.width
        val h = size.height
        val path = Path().apply {
            moveTo(w * 0.18f, h * 0.54f)
            lineTo(w * 0.42f, h * 0.76f)
            lineTo(w * 0.84f, h * 0.28f)
        }
        drawPath(
            path = path,
            color = color,
            style = Stroke(width = 1.5.dp.toPx(), cap = StrokeCap.Round, join = StrokeJoin.Round),
        )
    }
}

/// One line of block text with its inline markup styled
/// (`MessageMarkup.inlines`): https links in the link colour, as
/// `linkLabel` words them, mentions as a soft chip (gold for you and @all),
/// inline code monospaced on a soft fill, a named link as its text with its
/// host beside it so where it goes is never hidden, emphasis bold, italic or
/// struck through. Anything else stays plain text.
internal fun attributed(
    text: String,
    myAliases: Set<String>,
    palette: com.sphinx.peel.ui.theme.PeelPalette,
    size: TextUnit,
    openLink: (String) -> Unit,
): AnnotatedString = attributedInlines(MessageMarkup.inlines(text), myAliases, palette, size, openLink)

internal fun attributedInlines(
    inlines: List<Inline>,
    myAliases: Set<String>,
    palette: com.sphinx.peel.ui.theme.PeelPalette,
    size: TextUnit,
    openLink: (String) -> Unit,
): AnnotatedString = buildAnnotatedString {
    fun link(url: String) = LinkAnnotation.Url(
        url,
        TextLinkStyles(SpanStyle(color = palette.link)),
    ) { openLink(url) }
    for (inline in inlines) {
        val emphasis = SpanStyle(
            fontWeight = if (Emphasis.BOLD in inline.emphasis) FontWeight.Bold else null,
            fontStyle = if (Emphasis.ITALIC in inline.emphasis) FontStyle.Italic else null,
            textDecoration = if (Emphasis.STRIKETHROUGH in inline.emphasis) TextDecoration.LineThrough else null,
        )
        withStyle(emphasis) {
            when (val kind = inline.kind) {
                null -> append(inline.text)
                Kind.Mention -> {
                    val you = Mentions.mentions(inline.text, myAliases)
                    withStyle(
                        SpanStyle(
                            fontWeight = if (you) FontWeight.SemiBold else FontWeight.Medium,
                            color = if (you) palette.mentionYouText else palette.mentionText,
                            background = if (you) palette.mentionYouFill else palette.mentionFill,
                        ),
                    ) { append(inline.text) }
                }
                Kind.Code -> withStyle(SpanStyle(fontFamily = FontFamily.Monospace, fontSize = (size.value - 1).sp, background = palette.codeFill)) {
                    append(inline.text)
                }
                is Kind.Link -> withLink(link(kind.url)) { append(MessageMarkup.linkLabel(inline.text, kind.url)) }
                is Kind.NamedLink -> withLink(link(kind.url)) {
                    append(inline.text)
                    // Isolated left to right, so a direction override in the
                    // text before it cannot turn the host around.
                    withStyle(SpanStyle(color = palette.secondaryText)) {
                        append(" (\u2066${MessageMarkup.destination(kind.url) ?: kind.url}\u2069)")
                    }
                }
            }
        }
    }
}
