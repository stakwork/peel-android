package com.sphinx.peel.ui.dashboard

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Checklist
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.sphinx.peel.R
import com.sphinx.peel.engine.BoxProposalPost
import com.sphinx.peel.engine.BoxProposals
import com.sphinx.peel.engine.Boxes
import com.sphinx.peel.engine.ProposalCard
import com.sphinx.peel.engine.ProposalCardView
import com.sphinx.peel.engine.ProposalWords
import com.sphinx.peel.storage.MessageRow
import com.sphinx.peel.ui.theme.Theme

// A linked box's Jamie's proposals, as cards under its post in a tribe (docs/phases/61-box-proposal-cards.md; the Mac's
// `ProposalCardView` in a tribe, `TribeProposalCards`). Composables only; the rules are `engine/BoxProposals.kt` (JVM-tested).

/// The cards under [row], a member's post in a tribe, for the proposals it made on a box ([BoxProposals.cards]); nothing for any
/// other post.
@Composable
fun BoxProposalCards(row: MessageRow, modifier: Modifier = Modifier, proposals: BoxProposals = Boxes.proposals) {
    val post = remember(row.body) { BoxProposalPost.of(row.body) } ?: return
    val cards = proposals.cards(row.uuid, post)
    if (cards.isEmpty()) return
    Column(modifier, verticalArrangement = Arrangement.spacedBy(6.dp)) {
        for (kept in cards) {
            val view = proposals.view(kept)
            ProposalCardBox(
                view,
                onOpen = { proposals.opened(view.key) },
                onDecide = { accept -> proposals.decide(view.key, accept) },
            )
        }
    }
}

/// One card: its title, where it is from and how it stands; a tap on that opens the rest (what strut's card says, how it ended, the
/// one line the record does not say) and, for the person it waits on, its two buttons. It starts shut: the post is someone else's.
@Composable
fun ProposalCardBox(view: ProposalCardView, onOpen: () -> Unit, onDecide: (accept: Boolean) -> Unit) {
    var open by remember(view.key) { mutableStateOf(false) }
    val card = view.card
    val waiting = view.state == ProposalCardView.State.WAITING
    val shape = RoundedCornerShape(10.dp)
    Column(
        Modifier
            .fillMaxWidth()
            .background(if (waiting) Theme.colors.attention.copy(alpha = 0.07f) else Theme.colors.fieldFill, shape)
            .border(1.dp, if (waiting) Theme.colors.attention.copy(alpha = 0.28f) else Theme.colors.divider, shape)
            .padding(horizontal = 12.dp, vertical = 10.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        Row(
            Modifier
                .fillMaxWidth()
                .clickable { open = !open; if (open) onOpen() }
                .semantics {
                    role = Role.Button
                    stateDescription = if (open) "Expanded" else "Collapsed"
                },
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Icon(
                if (open) Icons.Filled.KeyboardArrowDown else Icons.AutoMirrored.Filled.KeyboardArrowRight,
                contentDescription = if (open) "Hide the details" else "Show the details",
                modifier = Modifier.size(16.dp),
                tint = Theme.colors.secondaryText,
            )
            Icon(Icons.Filled.Checklist, null, Modifier.size(16.dp), tint = if (waiting) Theme.colors.attention else Theme.colors.secondaryText)
            Column(Modifier.weight(1f)) {
                Text(card.title, style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.SemiBold, color = Theme.colors.text)
                Text(
                    view.from, style = MaterialTheme.typography.bodySmall, color = Theme.colors.secondaryText,
                    maxLines = 1, overflow = TextOverflow.Ellipsis,
                )
            }
            if (!open && waiting) {
                Text(ProposalWords.WAITING_ON_YOU, style = MaterialTheme.typography.bodySmall, color = Theme.colors.attention)
            } else {
                ProposalBadge(view.state)
            }
        }
        if (open) {
            card.summary?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = Theme.colors.secondaryText) }
            if (card.fields.isNotEmpty()) {
                Column(
                    Modifier.fillMaxWidth().background(Theme.colors.background, RoundedCornerShape(8.dp)).padding(horizontal = 10.dp, vertical = 4.dp),
                ) {
                    for (field in card.fields) ProposalFact(field)
                }
            }
            if (!card.full) Text(stringResource(R.string.dash_proposal_not_all_shown), style = MaterialTheme.typography.bodySmall, color = Theme.colors.secondaryText)
            view.kept.record.rationale?.let {
                Text(
                    "The assistant's reason: $it", style = MaterialTheme.typography.bodySmall,
                    fontStyle = androidx.compose.ui.text.font.FontStyle.Italic, color = Theme.colors.text,
                )
            }
            view.outcomeLine?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = Theme.colors.secondaryText) }
        }
        // The line the record does not say shows shut too: a decision that did not go, or why there is no Accept.
        view.note?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = Theme.colors.attention) }
        if (open && (view.canAccept || view.canReject)) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                val padding = PaddingValues(horizontal = 14.dp, vertical = 4.dp)
                if (view.canAccept) {
                    Button(
                        onClick = { onDecide(true) }, contentPadding = padding,
                        colors = ButtonDefaults.buttonColors(containerColor = Theme.colors.button, contentColor = Theme.colors.buttonText),
                    ) { Text(card.accept) }
                }
                if (view.canReject) OutlinedButton(onClick = { onDecide(false) }, contentPadding = padding) { Text(card.reject, color = Theme.colors.text) }
                if (view.canAccept) {
                    Text(ProposalWords.NOTHING_UNTIL_ACCEPTED, style = MaterialTheme.typography.bodySmall, color = Theme.colors.secondaryText, modifier = Modifier.weight(1f))
                }
            }
        }
    }
}

/// The badge at the card's top right: nothing while it waits on you, a spinner with the word while strut is told or the step runs, then
/// how it ended.
@Composable
private fun ProposalBadge(state: ProposalCardView.State) {
    val label = state.label ?: return
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
        if (state.isWorking) CircularProgressIndicator(Modifier.size(10.dp), strokeWidth = 1.5.dp, color = Theme.colors.secondaryText)
        Text(
            label,
            style = MaterialTheme.typography.labelSmall,
            color = when (state) {
                ProposalCardView.State.APPLIED -> Theme.colors.confirmed
                ProposalCardView.State.FAILED -> Theme.colors.attention
                else -> Theme.colors.secondaryText
            },
        )
    }
}

/// One field of strut's card: its name, then the value (code monospaced; a field that loses or lets loose something with a warning).
@Composable
private fun ProposalFact(field: ProposalCard.Field) {
    Row(Modifier.fillMaxWidth().padding(vertical = 5.dp), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
        Text(field.label, style = MaterialTheme.typography.bodySmall, color = Theme.colors.secondaryText, modifier = Modifier.width(96.dp))
        Row(Modifier.weight(1f), horizontalArrangement = Arrangement.spacedBy(4.dp)) {
            if (field.danger) Icon(Icons.Filled.Warning, "Warning", Modifier.size(12.dp).padding(top = 2.dp), tint = Theme.colors.destructive)
            Text(
                field.shownValue,
                style = MaterialTheme.typography.bodySmall,
                color = if (field.danger) Theme.colors.destructive else Theme.colors.text,
                fontFamily = if (field.kind == ProposalCard.Kind.CODE) FontFamily.Monospace else null,
            )
        }
    }
}
