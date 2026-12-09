package com.sphinx.peel.ui.tribes

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Groups
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.sphinx.peel.R
import com.sphinx.peel.engine.ChatDetails
import com.sphinx.peel.engine.Engine
import com.sphinx.peel.engine.LinkedTribe
import com.sphinx.peel.engine.TribeLinks
import com.sphinx.peel.ui.apps.LocalLinkOpener
import com.sphinx.peel.ui.components.Avatar
import com.sphinx.peel.ui.components.AvatarShape
import com.sphinx.peel.ui.components.PersonHue
import com.sphinx.peel.ui.theme.Theme
import kotlinx.coroutines.launch

/// A tribe link in a message (Mac/iOS `TribeLinkCard`): the tribe's image,
/// name, description and price when the account's own tribes host lists it,
/// and Open (when already a member) or Join (opening `JoinTribeScreen` with
/// the link filled in).
@Composable
fun TribeLinkCard(
    card: TribeLinks.Card,
    engine: Engine,
    modifier: Modifier = Modifier,
) {
    val link = card.link
    val contactsVersion by engine.storage.contactsVersion.collectAsState()
    val known = remember(link.pubkey, contactsVersion) { engine.storage.contact(link.pubkey) }
    val entries by engine.linkedTribes.entries.collectAsState()
    val read = entries[link]
    val info = (read as? LinkedTribe.Loaded)?.info
    val name = info?.name?.trim()?.takeIf { it.isNotEmpty() }
        ?: known?.alias?.trim()?.takeIf { it.isNotEmpty() }
    val member = known != null && known.isTribe && known.ready
    val deleted = read is LinkedTribe.Deleted
    val loading = read == null || read is LinkedTribe.Loading
    val linkOpener = LocalLinkOpener.current
    val scope = rememberCoroutineScope()

    LaunchedEffect(link) {
        engine.linkedTribes.load(link)
    }

    val title = name ?: when {
        loading -> stringResource(R.string.conv_tribe_loading)
        link.host != null -> stringResource(R.string.conv_tribe_on_host, link.host)
        else -> stringResource(R.string.conv_tribe_fallback)
    }
    val detail = when {
        deleted -> stringResource(R.string.conv_tribe_deleted)
        // The reason stays in `Failed.message`: an exception's own words are English and often technical.
        read is LinkedTribe.Failed -> stringResource(R.string.conv_tribe_could_not_load)
        !info?.description.isNullOrBlank() -> info?.description?.trim().orEmpty()
        loading -> stringResource(R.string.conv_tribe_loading_detail)
        link.host != null -> link.host
        else -> ""
    }

    Row(
        modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(12.dp))
            .background(Theme.colors.fieldFill)
            .padding(horizontal = 12.dp, vertical = 12.dp),
        verticalAlignment = Alignment.Top,
    ) {
        val iconModifier = Modifier.alpha(if (deleted) 0.5f else 1f)
        if (name != null) {
            Avatar(
                name = name,
                url = info?.img ?: known?.photoUrl,
                size = 40.dp,
                hue = PersonHue.of(link.pubkey),
                shape = AvatarShape.ROUNDED_SQUARE,
                modifier = iconModifier,
            )
        } else {
            Box(
                iconModifier
                    .size(40.dp)
                    .clip(RoundedCornerShape(10.dp))
                    .background(Theme.colors.inputBorder),
                contentAlignment = Alignment.Center,
            ) {
                Icon(
                    Icons.Filled.Groups,
                    contentDescription = null,
                    tint = Theme.colors.secondaryText,
                    modifier = Modifier.size(20.dp),
                )
            }
        }
        Spacer(Modifier.width(12.dp))
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
            Text(
                title,
                style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.SemiBold),
                color = if (deleted) Theme.colors.secondaryText else Theme.colors.text,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Text(
                detail.ifEmpty { " " },
                style = MaterialTheme.typography.bodySmall,
                color = Theme.colors.secondaryText,
                minLines = 2,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
            Row(
                Modifier
                    .fillMaxWidth()
                    .padding(top = 4.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Box(Modifier.weight(1f)) {
                    when {
                        deleted -> {}
                        member -> Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(4.dp),
                        ) {
                            Icon(
                                Icons.Filled.CheckCircle,
                                contentDescription = null,
                                tint = Theme.colors.confirmed,
                                modifier = Modifier.size(14.dp),
                            )
                            Text(
                                stringResource(R.string.conv_tribe_joined),
                                style = MaterialTheme.typography.labelSmall,
                                color = Theme.colors.secondaryText,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                        info != null -> {
                            val price = stringResource(
                                R.string.conv_tribe_price_to_join,
                                ChatDetails.joinPrice(info.priceToJoinMsat).text,
                            )
                            val facts = if (info.isPrivate == true) {
                                "${stringResource(R.string.conv_tribe_private)} · $price"
                            } else {
                                price
                            }
                            Text(
                                facts,
                                style = MaterialTheme.typography.labelSmall,
                                color = Theme.colors.secondaryText,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                        read is LinkedTribe.Failed -> Text(
                            stringResource(R.string.conv_tribe_try_again),
                            style = MaterialTheme.typography.labelSmall,
                            color = Theme.colors.link,
                            modifier = Modifier.clickable {
                                scope.launch { engine.linkedTribes.load(link, again = true) }
                            },
                        )
                        read is LinkedTribe.Elsewhere -> Text(
                            shortPubkey(link.pubkey),
                            style = MaterialTheme.typography.labelSmall,
                            color = Theme.colors.secondaryText,
                            maxLines = 1,
                        )
                    }
                }
                if (member) {
                    OutlinedButton(
                        onClick = { linkOpener?.open(card.openUrl) },
                        shape = RoundedCornerShape(8.dp),
                        border = BorderStroke(1.dp, Theme.colors.inputBorder),
                        contentPadding = PaddingValues(horizontal = 14.dp, vertical = 6.dp),
                        modifier = Modifier.defaultMinSize(minWidth = 1.dp, minHeight = 34.dp),
                    ) {
                        Text(
                            stringResource(R.string.conv_tribe_open),
                            style = MaterialTheme.typography.labelMedium,
                            color = Theme.colors.text,
                        )
                    }
                } else if (!deleted) {
                    Button(
                        onClick = { linkOpener?.open(card.openUrl) },
                        shape = RoundedCornerShape(8.dp),
                        colors = ButtonDefaults.buttonColors(
                            containerColor = Theme.colors.button,
                            contentColor = Theme.colors.buttonText,
                        ),
                        contentPadding = PaddingValues(horizontal = 14.dp, vertical = 6.dp),
                        modifier = Modifier.defaultMinSize(minWidth = 1.dp, minHeight = 34.dp),
                    ) {
                        Text(
                            stringResource(R.string.conv_tribe_join),
                            style = MaterialTheme.typography.labelMedium,
                        )
                    }
                }
            }
        }
    }
}

private fun shortPubkey(key: String): String =
    if (key.length > 12) "${key.take(6)}…${key.takeLast(4)}" else key
