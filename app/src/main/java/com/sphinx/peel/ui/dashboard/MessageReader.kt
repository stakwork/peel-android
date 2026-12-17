package com.sphinx.peel.ui.dashboard

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.sphinx.peel.R
import com.sphinx.peel.engine.MessageMarkup
import com.sphinx.peel.ui.components.MessageText
import com.sphinx.peel.ui.theme.Theme
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/// "Show more" under a long message's preview ([MessageMarkup.preview]), with how much is left (iOS `ShowMoreButton`). It opens
/// the whole text in the reader; the list row never grows to hold it.
@Composable
fun ShowMoreRow(preview: MessageMarkup.Preview, onClick: () -> Unit) {
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
        TextButton(onClick = onClick, contentPadding = PaddingValues(horizontal = 0.dp, vertical = 0.dp)) {
            Text(stringResource(R.string.conv_show_more), color = Theme.colors.accent)
        }
        val left = when {
            preview.remainingLines >= 2 -> pluralStringResource(R.plurals.conv_more_lines, preview.remainingLines, preview.remainingLines)
            preview.remainingCharacters > 0 ->
                pluralStringResource(R.plurals.conv_more_characters, preview.remainingCharacters, preview.remainingCharacters)
            else -> null
        }
        if (left != null) Text(left, style = MaterialTheme.typography.labelSmall, color = Theme.colors.secondaryText)
    }
}

/// A long message whole, over the chat (iOS `MessageReaderSheet`): who sent it and when, Copy and Close, then its text in a lazy
/// list of bounded pieces ([MessageMarkup.pieces]), so only what is on screen is laid out however long the message. Each piece
/// draws its markup and links as the row does, and its text can be selected.
@Composable
fun MessageReaderDialog(sender: String, time: String?, text: String, onClose: () -> Unit) {
    val context = LocalContext.current
    val pieces by produceState<List<String>?>(null, text) { value = withContext(Dispatchers.Default) { MessageMarkup.pieces(text) } }
    Dialog(onDismissRequest = onClose, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        Column(Modifier.fillMaxSize().background(Theme.colors.background).safeDrawingPadding()) {
            Row(Modifier.fillMaxWidth().padding(start = 16.dp, end = 4.dp, top = 4.dp, bottom = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text(sender, style = MaterialTheme.typography.titleMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    if (time != null) Text(time, style = MaterialTheme.typography.labelSmall, color = Theme.colors.secondaryText)
                }
                IconButton(onClick = { com.sphinx.peel.ClipboardUtil.copySensitive(context, "message", text) }) {
                    Icon(Icons.Filled.ContentCopy, contentDescription = stringResource(R.string.conv_copy), tint = Theme.colors.secondaryText)
                }
                IconButton(onClick = onClose) {
                    Icon(Icons.Filled.Close, contentDescription = stringResource(R.string.conv_close), tint = Theme.colors.secondaryText)
                }
            }
            HorizontalDivider()
            LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(16.dp)) {
                itemsIndexed(pieces.orEmpty()) { _, piece ->
                    SelectionContainer { MessageText(piece, modifier = Modifier.padding(bottom = 4.dp)) }
                }
            }
        }
    }
}
