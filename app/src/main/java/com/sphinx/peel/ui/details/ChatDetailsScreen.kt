package com.sphinx.peel.ui.details

import androidx.compose.ui.res.stringResource
import com.sphinx.peel.R
import com.sphinx.peel.ui.str
import android.content.Intent
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.material3.Button
import androidx.compose.runtime.rememberCoroutineScope
import com.sphinx.peel.engine.TribeIdentity
import com.sphinx.peel.ui.components.Avatar
import com.sphinx.peel.ui.components.PersonHue
import com.sphinx.peel.ui.components.prepareImageForSending
import kotlinx.coroutines.launch
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.clickable
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Switch
import androidx.compose.material3.TextButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import com.sphinx.peel.engine.ChatDetails
import com.sphinx.peel.engine.Engine
import com.sphinx.peel.engine.TimeZoneSharing
import com.sphinx.peel.engine.TimeZones
import com.sphinx.peel.engine.TribeInfo
import com.sphinx.peel.engine.TribePlace
import com.sphinx.peel.engine.deleteContact
import com.sphinx.peel.engine.deleteTribe
import com.sphinx.peel.engine.hasJoinRequest
import com.sphinx.peel.engine.jamieApprover
import com.sphinx.peel.engine.tribeOwner
import com.sphinx.peel.engine.leaveTribe
import com.sphinx.peel.engine.ownsTribe
import com.sphinx.peel.storage.ConversationRow
import com.sphinx.peel.storage.Setting
import com.sphinx.peel.storage.Storage
import com.sphinx.peel.ui.components.ConversationAvatar
import com.sphinx.peel.ui.payments.PageFrame
import com.sphinx.peel.ui.payments.QrCode
import com.sphinx.peel.ui.payments.QrCodeImage
import com.sphinx.peel.ui.theme.Theme
import com.sphinx.peel.ui.toast.LocalToast
import com.sphinx.peel.ui.toast.ToastType
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle

/// A chat's details (the iPhone's `ChatDetailsScreen`), opened by tapping
/// the conversation's header: a tribe's, or a contact's. Pushed over the
/// conversation like the other sub-pages (`PageFrame`); Back returns to it.
/// Only what Peel holds is shown, rows with nothing in them hidden; actions
/// only where Android already has the function (copy, share a link, the
/// time zone choice).
@Composable
fun ChatDetailsScreen(
    engine: Engine,
    storage: Storage,
    conversation: ConversationRow,
    onBack: () -> Unit,
    /// Called once a tribe has been left or deleted: its chat is gone, so not back to it.
    onLeftTribe: () -> Unit = onBack,
    /// Called once a contact has been removed: their chat is gone, so not back to it.
    onRemovedContact: () -> Unit = onBack,
) {
    BackHandler(onBack = onBack)
    if (conversation.isTribe) {
        TribeDetails(engine, storage, conversation, onBack, onLeftTribe)
    } else {
        ContactDetails(engine, storage, conversation, onBack, onRemovedContact)
    }
}

@Composable
private fun TribeDetails(engine: Engine, storage: Storage, conversation: ConversationRow, onBack: () -> Unit, onLeftTribe: () -> Unit) {
    val host = remember { storage.value(Setting.TRIBE_HOST)?.takeIf { it.isNotEmpty() } }
    // What the registry says now (description, owner, members); the
    // stored name, photo and prices show at once and stay if it can't be read.
    val info by produceState<TribeInfo?>(null, conversation.chat) {
        value = host?.let { h -> withContext(Dispatchers.IO) { runCatching { TribeInfo.fetch(conversation.chat, h) }.getOrNull() } }
    }
    val stored = remember(conversation.chat) { storage.contact(conversation.chat) }
    val facts = ChatDetails.tribeFacts(info, stored?.pricePerMessageMsat ?: 0, stored?.escrowMsat ?: 0)
    // Who has posted here, counted from the stored messages (iOS `knownMembers`): not the registry's count.
    val seen by produceState<Int?>(null, conversation.chat) {
        value = withContext(Dispatchers.IO) { engine.tribeSeenCount(conversation.chat) }
    }
    val link = ChatDetails.tribeLink(conversation.chat, host)
    val context = LocalContext.current
    val clipboard = LocalClipboardManager.current
    val toast = LocalToast.current
    // Only a private tribe is sent the time zone: known from an earlier look, or once the registry answers.
    var offersTimeZone by remember(conversation.chat) { mutableStateOf(engine.offersTimeZone(conversation.chat, true)) }
    LaunchedEffect(info) {
        info?.isPrivate?.let {
            engine.recordTribePrivacy(conversation.chat, it)
            offersTimeZone = it
        }
    }

    // The sub-pages a tribe's details open: edit (owner), members. System Back returns to the details.
    var page by remember(conversation.chat) { mutableStateOf(TribePage.DETAILS) }
    BackHandler(enabled = page != TribePage.DETAILS) { page = TribePage.DETAILS }
    val isOwner = engine.ownsTribe(conversation.chat, info)
    when (page) {
        TribePage.EDIT -> {
            com.sphinx.peel.ui.tribes.TribeFormScreen(
                engine, conversation.chat,
                onBack = { page = TribePage.DETAILS },
                onDone = { page = TribePage.DETAILS },
            )
            return
        }
        TribePage.MEMBERS -> {
            com.sphinx.peel.ui.tribes.TribeMembersScreen(
                engine, conversation.chat, info?.name ?: conversation.name, isOwner,
                onBack = { page = TribePage.DETAILS },
            )
            return
        }
        TribePage.DETAILS -> Unit
    }
    var confirmLeave by remember(conversation.chat) { mutableStateOf(false) }
    var leaving by remember(conversation.chat) { mutableStateOf(false) }
    var leaveProblem by remember(conversation.chat) { mutableStateOf<String?>(null) }
    val didNotGoThrough = stringResource(R.string.ppl_didnt_go_through)
    val scope = rememberCoroutineScope()

    val linkCopiedText = stringResource(R.string.ppl_link_copied)
    PageFrame(stringResource(R.string.ppl_tribe_details), onBack) {
        Hero(conversation, info?.name ?: conversation.name, ChatDetails.heroSubtitle(info))
        info?.description?.let {
            Spacer(Modifier.height(16.dp))
            SelectionContainer {
                Text(it, style = MaterialTheme.typography.bodyMedium, color = Theme.colors.text, textAlign = TextAlign.Center, modifier = Modifier.fillMaxWidth())
            }
        }
        Spacer(Modifier.height(24.dp))
        FactsCard(facts)
        Spacer(Modifier.height(12.dp))
        FactsCard(listOf(ChatDetails.Fact(stringResource(R.string.ppl_seen_here), seen?.let(ChatDetails::seenLabel) ?: "")))
        if (link != null) {
            Spacer(Modifier.height(24.dp))
            Text(
                stringResource(R.string.ppl_tribe_link),
                style = MaterialTheme.typography.labelLarge,
                fontWeight = FontWeight.SemiBold,
                color = Theme.colors.secondaryText,
                textAlign = TextAlign.Center,
                modifier = Modifier.fillMaxWidth().padding(bottom = 8.dp),
            )
            Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
                Box(Modifier.clip(RoundedCornerShape(16.dp)).background(Color.White).padding(12.dp)) {
                    QrCodeImage(link, size = 220.dp, contentDescription = stringResource(R.string.ppl_tribe_link_qr))
                }
            }
            Spacer(Modifier.height(12.dp))
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.CenterHorizontally)) {
                OutlinedButton(onClick = {
                    clipboard.setText(AnnotatedString(link))
                    toast.show(linkCopiedText, ToastType.Success)
                }) { Text(stringResource(R.string.ppl_copy_link)) }
                OutlinedButton(onClick = {
                    val send = Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, link)
                    context.startActivity(Intent.createChooser(send, context.str(R.string.ppl_share_tribe_link)))
                }) { Text(stringResource(R.string.ppl_share)) }
            }
            Spacer(Modifier.height(12.dp))
            MonoValue(link)
        }
        Spacer(Modifier.height(16.dp))
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.CenterHorizontally)) {
            OutlinedButton(onClick = { page = TribePage.MEMBERS }) { Text(stringResource(R.string.ppl_members)) }
            if (isOwner) OutlinedButton(onClick = { page = TribePage.EDIT }) { Text(stringResource(R.string.ppl_edit_tribe)) }
        }
        // Jamie, for the owner of a tribe whose link a box's Jamie can join (iOS `offersJamie`): the picker with a box ready, and any
        // other Jamie in the tribe.
        if (isOwner && link != null) {
            val name = info?.name ?: conversation.name
            TribeJamieSection(
                TribePlace(conversation.chat, link, name), name, engine.jamieApprover,
                waiting = { withContext(Dispatchers.IO) { engine.hasJoinRequest(conversation.chat) } },
                owner = engine.tribeOwner,
            )
        }
        Spacer(Modifier.height(24.dp))
        TribeIdentitySection(engine, storage, conversation.chat, info?.name ?: conversation.name)
        if (offersTimeZone) {
            Spacer(Modifier.height(24.dp))
            TimeZoneSection(engine, conversation.chat, "#${info?.name ?: conversation.name}")
        }
        Spacer(Modifier.height(24.dp))
        leaveProblem?.let {
            Text(it, color = Theme.colors.destructive, style = MaterialTheme.typography.bodySmall, modifier = Modifier.padding(bottom = 8.dp))
        }
        OutlinedButton(onClick = { confirmLeave = true }, enabled = !leaving, modifier = Modifier.fillMaxWidth()) {
            Text(stringResource(if (isOwner) R.string.ppl_delete_tribe else R.string.ppl_leave_tribe), color = Theme.colors.destructive)
        }
        Spacer(Modifier.height(24.dp))
    }

    if (confirmLeave) {
        val name = info?.name ?: conversation.name
        AlertDialog(
            onDismissRequest = { confirmLeave = false },
            title = { Text(stringResource(if (isOwner) R.string.ppl_delete_tribe_title else R.string.ppl_leave_tribe_title, name)) },
            text = { Text(stringResource(if (isOwner) R.string.ppl_delete_tribe_body else R.string.ppl_leave_tribe_body)) },
            confirmButton = {
                TextButton(onClick = {
                    confirmLeave = false
                    leaving = true
                    leaveProblem = null
                    scope.launch {
                        try {
                            if (isOwner) engine.deleteTribe(conversation.chat) else engine.leaveTribe(conversation.chat)
                            onLeftTribe()
                        } catch (e: Exception) {
                            leaveProblem = e.message ?: didNotGoThrough
                        } finally {
                            leaving = false
                        }
                    }
                }) { Text(stringResource(if (isOwner) R.string.ppl_delete else R.string.ppl_leave), color = Theme.colors.destructive) }
            },
            dismissButton = { TextButton(onClick = { confirmLeave = false }) { Text(stringResource(R.string.ppl_cancel)) } },
        )
    }
}

private enum class TribePage { DETAILS, EDIT, MEMBERS }

@Composable
private fun ContactDetails(engine: Engine, storage: Storage, conversation: ConversationRow, onBack: () -> Unit, onRemoved: () -> Unit) {
    val clipboard = LocalClipboardManager.current
    val context = LocalContext.current
    val toast = LocalToast.current
    val since = remember(conversation.chat) { storage.firstMessageTime(conversation.chat) }
    val theirZone by produceState<ZoneId?>(null, conversation.chat) {
        value = withContext(Dispatchers.IO) { engine.theirTimeZone(conversation.chat) }
    }
    // Their time moves on while the page is open: read again each minute (iOS `TimelineView(.everyMinute)`).
    val now by produceState(Instant.now()) {
        while (true) {
            kotlinx.coroutines.delay(60_000 - System.currentTimeMillis() % 60_000)
            value = Instant.now()
        }
    }
    var confirmRemove by remember(conversation.chat) { mutableStateOf(false) }
    var removing by remember(conversation.chat) { mutableStateOf(false) }
    var removeProblem by remember(conversation.chat) { mutableStateOf<String?>(null) }
    val didNotGoThroughContact = stringResource(R.string.ppl_didnt_go_through)
    val keyCopiedText = stringResource(R.string.ppl_key_copied)
    val scope = rememberCoroutineScope()
    PageFrame(stringResource(R.string.ppl_details), onBack) {
        Hero(conversation, conversation.name, null)
        // Under the name, like the iPhone: since when, and their time when it is not yours.
        Column(Modifier.fillMaxWidth().padding(top = 4.dp), horizontalAlignment = Alignment.CenterHorizontally) {
            since?.let {
                val day = DateTimeFormatter.ofLocalizedDate(FormatStyle.MEDIUM).format(Instant.ofEpochMilli(it).atZone(ZoneId.systemDefault()))
                HeroLine(stringResource(R.string.ppl_contact_since, day))
            }
            theirZone?.let { zone ->
                TimeZones.localTimeLine(zone, now, ZoneId.systemDefault(), ::localTime)?.let { HeroLine(it) }
            }
        }
        Spacer(Modifier.height(24.dp))
        Text(
            stringResource(R.string.ppl_public_key),
            style = MaterialTheme.typography.labelLarge,
            fontWeight = FontWeight.SemiBold,
            color = Theme.colors.secondaryText,
            textAlign = TextAlign.Center,
            modifier = Modifier.fillMaxWidth().padding(bottom = 6.dp),
        )
        Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
            QrCodeImage(conversation.chat, 220.dp, stringResource(R.string.ppl_public_key_qr))
        }
        Spacer(Modifier.height(12.dp))
        MonoValue(conversation.chat)
        Spacer(Modifier.height(8.dp))
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.CenterHorizontally)) {
            OutlinedButton(onClick = {
                clipboard.setText(AnnotatedString(conversation.chat))
                toast.show(keyCopiedText, ToastType.Success)
            }) { Text(stringResource(R.string.ppl_copy_key)) }
            OutlinedButton(onClick = {
                val send = Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, conversation.chat)
                context.startActivity(Intent.createChooser(send, context.str(R.string.ppl_share_public_key)))
            }) { Text(stringResource(R.string.ppl_share)) }
            OutlinedButton(onClick = { shareQr(context, conversation.chat) }) { Text(stringResource(R.string.ppl_qr)) }
        }
        Spacer(Modifier.height(24.dp))
        val enabledProtocolsVersion by storage.enabledProtocolsVersion.collectAsState()
        val enabledProtocols = remember(enabledProtocolsVersion) { storage.enabledProtocols() }
        if (!conversation.isTribe && com.sphinx.peel.engine.ProtocolPlugins.showsContactTransportControls(enabledProtocols)) {
            MultiTransportMergeSection(engine, storage, conversation.chat)
            Spacer(Modifier.height(24.dp))
        }
        if (
            enabledProtocols.isEnabled(com.sphinx.peel.transport.core.MessagingProtocolID.NOSTR) &&
            com.sphinx.peel.engine.NostrChatId.isNip29(conversation.chat)
        ) {
            val nostrEngine = com.sphinx.peel.engine.NostrRuntime.engine
            val scope = rememberCoroutineScope()
            OutlinedButton(
                onClick = {
                    scope.launch {
                        runCatching { nostrEngine?.leaveNip29Group(conversation.chat) }
                    }
                },
                enabled = nostrEngine != null,
                modifier = Modifier.fillMaxWidth(),
            ) {
                Text("Leave NIP-29 group", color = Theme.colors.destructive)
            }
            Spacer(Modifier.height(24.dp))
        }
        TimeZoneSection(engine, conversation.chat, conversation.name)
        Spacer(Modifier.height(24.dp))
        removeProblem?.let {
            Text(it, color = Theme.colors.destructive, style = MaterialTheme.typography.bodySmall, modifier = Modifier.padding(bottom = 8.dp))
        }
        OutlinedButton(onClick = { confirmRemove = true }, enabled = !removing, modifier = Modifier.fillMaxWidth()) {
            Text(stringResource(if (removing) R.string.ppl_removing else R.string.ppl_remove_contact), color = Theme.colors.destructive)
        }
        Spacer(Modifier.height(24.dp))
    }

    if (confirmRemove) {
        AlertDialog(
            onDismissRequest = { confirmRemove = false },
            title = { Text(stringResource(R.string.ppl_remove_contact_title, conversation.name)) },
            text = { Text(stringResource(R.string.ppl_remove_contact_body)) },
            confirmButton = {
                TextButton(onClick = {
                    confirmRemove = false
                    removing = true
                    removeProblem = null
                    scope.launch {
                        try {
                            withContext(Dispatchers.IO) { engine.deleteContact(conversation.chat) }
                            onRemoved()
                        } catch (e: Exception) {
                            removeProblem = e.message ?: didNotGoThroughContact
                        } finally {
                            removing = false
                        }
                    }
                }) { Text(stringResource(R.string.ppl_remove), color = Theme.colors.destructive) }
            },
            dismissButton = { TextButton(onClick = { confirmRemove = false }) { Text(stringResource(R.string.ppl_cancel)) } },
        )
    }
}

/// "How you appear in #tribe" (iOS `TribeIdentity`, `TribeIdentityDraft`): a name and a photo sent
/// with your messages there in place of your account's. The photo is picked, never typed; Save sends
/// neither until it is tapped. Kept on this device, as iOS keeps it.
@Composable
private fun TribeIdentitySection(engine: Engine, storage: Storage, chat: String, tribeName: String) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val youWord = stringResource(R.string.ppl_you_lower)
    val chooseDescription = stringResource(R.string.ppl_choose_photo_desc)
    val saved = remember(chat) { mutableStateOf(engine.tribeIdentity(chat)) }
    var alias by remember(chat) { mutableStateOf(saved.value.alias ?: "") }
    var photo by remember(chat) { mutableStateOf(saved.value.photoUrl) }
    var uploading by remember { mutableStateOf(false) }
    var problem by remember { mutableStateOf<String?>(null) }
    val accountName = remember { storage.value(Setting.ALIAS)?.takeIf { it.isNotEmpty() } ?: youWord }
    val accountPhoto = remember { storage.value(Setting.PHOTO_URL)?.takeIf { it.isNotEmpty() } }
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.PickVisualMedia()) { uri ->
        if (uri == null) return@rememberLauncherForActivityResult
        uploading = true
        problem = null
        scope.launch {
            try {
                // A JPEG at quality 0.5, at most 1024 px on the long side, as iOS `ProfilePhoto.jpeg`.
                val jpeg = withContext(Dispatchers.IO) { prepareImageForSending(context, uri, maxDimension = 1024, quality = 50) }
                    ?: throw IllegalStateException(context.str(R.string.ppl_not_a_picture))
                photo = engine.uploadPicture(jpeg)
            } catch (e: Exception) {
                problem = context.str(R.string.ppl_photo_upload_failed, e.message ?: context.str(R.string.ppl_try_again))
            } finally {
                uploading = false
            }
        }
    }
    val typed = alias.trim().takeIf { it.isNotEmpty() }
    val changed = typed != saved.value.alias || photo != saved.value.photoUrl
    SectionLabel(stringResource(R.string.ppl_how_you_appear, tribeName))
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        Avatar(typed ?: accountName, photo ?: accountPhoto, 56.dp, PersonHue.of(storage.value(Setting.ALIAS) ?: chat))
        OutlinedButton(
            onClick = { picker.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly)) },
            enabled = !uploading,
            modifier = Modifier.semantics { contentDescription = chooseDescription },
        ) { Text(stringResource(if (uploading) R.string.ppl_uploading else R.string.ppl_photo)) }
        if (photo != null) TextButton(onClick = { photo = null }) { Text(stringResource(R.string.ppl_use_mine)) }
    }
    Spacer(Modifier.height(12.dp))
    OutlinedTextField(
        value = alias,
        onValueChange = { alias = it; problem = null },
        singleLine = true,
        label = { Text(stringResource(R.string.ppl_name)) },
        placeholder = { Text(accountName) },
        modifier = Modifier.fillMaxWidth(),
    )
    (problem ?: TribeIdentity.aliasNote(alias))?.let {
        Text(it, style = MaterialTheme.typography.bodySmall, color = if (problem != null) Theme.colors.destructive else Theme.colors.secondaryText, modifier = Modifier.padding(top = 4.dp))
    }
    if (changed) {
        Spacer(Modifier.height(12.dp))
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            TextButton(onClick = {
                alias = saved.value.alias ?: ""
                photo = saved.value.photoUrl
                problem = null
            }, modifier = Modifier.weight(1f)) { Text(stringResource(R.string.ppl_revert)) }
            Button(onClick = {
                try {
                    engine.setTribeIdentity(chat, alias, photo)
                    saved.value = engine.tribeIdentity(chat)
                    alias = saved.value.alias ?: ""
                } catch (e: Exception) {
                    problem = context.str(R.string.ppl_save_appear_failed, e.message ?: context.str(R.string.ppl_try_again))
                }
            }, enabled = !uploading, modifier = Modifier.weight(1f)) { Text(stringResource(R.string.ppl_save)) }
        }
    }
}

private fun localTime(at: Instant, zone: ZoneId): String =
    DateTimeFormatter.ofLocalizedTime(FormatStyle.SHORT).withZone(zone).format(at)

/// The QR as a PNG in the shared cache folder, handed to the share sheet.
private fun shareQr(context: android.content.Context, text: String) {
    val bitmap = QrCode.bitmap(text) ?: return
    val file = java.io.File(context.cacheDir, "outgoing/key-qr.png")
    file.parentFile?.mkdirs()
    file.outputStream().use { bitmap.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, it) }
    val uri = androidx.core.content.FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", file)
    val send = Intent(Intent.ACTION_SEND).setType("image/png").putExtra(Intent.EXTRA_STREAM, uri)
        .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
    context.startActivity(Intent.createChooser(send, context.str(R.string.ppl_share_qr)))
}

@Composable
private fun HeroLine(text: String) {
    Text(text, style = MaterialTheme.typography.bodySmall, color = Theme.colors.secondaryText, textAlign = TextAlign.Center)
}

/// The top of a details page: the picture at 64 dp, the name and a line under it, centred.
@Composable
private fun Hero(conversation: ConversationRow, name: String, subtitle: String?) {
    Column(Modifier.fillMaxWidth().padding(top = 8.dp), horizontalAlignment = Alignment.CenterHorizontally) {
        ConversationAvatar(conversation, 64.dp)
        Spacer(Modifier.height(12.dp))
        Text(
            name,
            style = MaterialTheme.typography.titleLarge,
            fontWeight = FontWeight.SemiBold,
            color = Theme.colors.text,
            textAlign = TextAlign.Center,
            modifier = Modifier.semantics { contentDescription = name },
        )
        subtitle?.let {
            Spacer(Modifier.height(4.dp))
            Text(it, style = MaterialTheme.typography.bodySmall, color = Theme.colors.secondaryText, textAlign = TextAlign.Center)
        }
    }
}

/// "Time zone": the switch "Share my time zone with <chat>" and the picker row, always both
/// shown (the picker stays when the switch is off). Each change is saved at once
/// (`Engine.setTimeZoneChoice`, synced as the preferences file's `timezone` item).
@Composable
private fun TimeZoneSection(engine: Engine, chat: String, title: String) {
    var choice by remember(chat) { mutableStateOf(engine.timeZoneChoice(chat)) }
    var picking by remember { mutableStateOf(false) }
    val deviceId = remember { java.util.TimeZone.getDefault().id }
    val now = System.currentTimeMillis()
    val zoneText = (if (choice.identifier.isEmpty()) stringResource(R.string.ppl_automatic_zone, deviceId) else choice.identifier.replace('_', ' ')) +
        " (" + TimeZoneSharing.offsetLabel(choice.identifier, now) + ")"
    SectionLabel(stringResource(R.string.ppl_time_zone))
    Column(Modifier.fillMaxWidth().border(1.dp, Theme.colors.inputBorder, RoundedCornerShape(12.dp)).padding(horizontal = 16.dp)) {
        Row(Modifier.fillMaxWidth().padding(vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
            Text(stringResource(R.string.ppl_share_time_zone, title), style = MaterialTheme.typography.bodyMedium, color = Theme.colors.text, modifier = Modifier.weight(1f))
            Switch(checked = choice.enabled, onCheckedChange = {
                engine.setTimeZoneChoice(chat, it, choice.identifier)
                choice = engine.timeZoneChoice(chat)
            })
        }
        HorizontalDivider(color = Theme.colors.divider)
        Row(Modifier.fillMaxWidth().clickable { picking = true }.padding(vertical = 12.dp), verticalAlignment = Alignment.CenterVertically) {
            Text(stringResource(R.string.ppl_time_zone), style = MaterialTheme.typography.bodyMedium, color = Theme.colors.secondaryText, modifier = Modifier.weight(1f))
            Text(zoneText, style = MaterialTheme.typography.bodyMedium, color = Theme.colors.text, textAlign = TextAlign.End, modifier = Modifier.widthIn(max = 220.dp))
        }
    }
    if (picking) {
        TimeZonePicker(deviceId, now, onDismiss = { picking = false }) { identifier ->
            engine.setTimeZoneChoice(chat, choice.enabled, identifier)
            choice = engine.timeZoneChoice(chat)
            picking = false
        }
    }
}

/// The searchable list: "Automatic · <device zone>" first, then every zone the device knows.
@Composable
private fun TimeZonePicker(deviceId: String, now: Long, onDismiss: () -> Unit, onPick: (String) -> Unit) {
    var query by remember { mutableStateOf("") }
    val options = remember(query) { TimeZoneSharing.options(query, deviceId) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.ppl_time_zone)) },
        text = {
            Column {
                OutlinedTextField(value = query, onValueChange = { query = it }, singleLine = true, placeholder = { Text(stringResource(R.string.ppl_search)) }, modifier = Modifier.fillMaxWidth())
                LazyColumn(Modifier.fillMaxWidth().heightIn(max = 360.dp)) {
                    items(options, key = { it.identifier }) { option ->
                        Row(Modifier.fillMaxWidth().clickable { onPick(option.identifier) }.padding(vertical = 10.dp), verticalAlignment = Alignment.CenterVertically) {
                            Text(option.title, style = MaterialTheme.typography.bodyMedium, color = Theme.colors.text, modifier = Modifier.weight(1f))
                            Text(TimeZoneSharing.offsetLabel(option.identifier, now), style = MaterialTheme.typography.bodySmall, color = Theme.colors.secondaryText)
                        }
                    }
                }
            }
        },
        confirmButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.ppl_cancel)) } },
    )
}

@Composable
internal fun SectionLabel(text: String) {
    Text(text, style = MaterialTheme.typography.labelLarge, fontWeight = FontWeight.SemiBold, color = Theme.colors.secondaryText, modifier = Modifier.padding(bottom = 6.dp))
}

@Composable
private fun MonoValue(text: String) {
    SelectionContainer {
        Text(
            text,
            style = MaterialTheme.typography.bodySmall,
            fontFamily = androidx.compose.ui.text.font.FontFamily.Monospace,
            color = Theme.colors.text,
            modifier = Modifier.fillMaxWidth().background(Theme.colors.fieldFill, RoundedCornerShape(12.dp)).padding(12.dp),
        )
    }
}

@Composable
private fun FactsCard(facts: List<ChatDetails.Fact>) {
    Column(Modifier.fillMaxWidth().border(1.dp, Theme.colors.inputBorder, RoundedCornerShape(12.dp)).padding(horizontal = 16.dp)) {
        facts.forEachIndexed { i, fact ->
            if (i > 0) HorizontalDivider(color = Theme.colors.divider)
            Row(Modifier.fillMaxWidth().padding(vertical = 12.dp), verticalAlignment = Alignment.CenterVertically) {
                Text(fact.label, style = MaterialTheme.typography.bodyMedium, color = Theme.colors.secondaryText, modifier = Modifier.weight(1f))
                Text(fact.value, style = MaterialTheme.typography.bodyMedium, color = Theme.colors.text, textAlign = TextAlign.End, modifier = Modifier.widthIn(max = 220.dp))
            }
        }
    }
}

/// Generalized 3-transport (Peel + Signal + Nostr) merge / unmerge & default send app section
/// inside Contact Details (plan.md Work item 4 & Contracts §2).
@Composable
private fun MultiTransportMergeSection(engine: Engine, storage: Storage, chatId: String) {
    var link by remember(chatId) { mutableStateOf(storage.contactLink(chatId)) }
    val ownTransport = remember(chatId) { com.sphinx.peel.engine.TransportRouter.unmergedTransport(chatId) }
    val linkedTransports = remember(link, ownTransport) {
        link?.linkedTransports ?: listOf(ownTransport)
    }
    val enabledTransports = remember(storage.enabledProtocols()) { storage.enabledTransports() }
    val candidates = remember(chatId, link, enabledTransports) {
        buildList {
            if (com.sphinx.peel.engine.MessageTransport.SPHINX in enabledTransports && com.sphinx.peel.engine.MessageTransport.SPHINX !in linkedTransports) {
                addAll(storage.sphinxContacts(unlinkedOnly = true))
            }
            if (com.sphinx.peel.engine.MessageTransport.SIGNAL in enabledTransports && com.sphinx.peel.engine.MessageTransport.SIGNAL !in linkedTransports) {
                addAll(storage.signalContacts(unlinkedOnly = true))
            }
            if (com.sphinx.peel.engine.MessageTransport.NOSTR in enabledTransports && com.sphinx.peel.engine.MessageTransport.NOSTR !in linkedTransports) {
                addAll(storage.nostrContacts(unlinkedOnly = true))
            }
        }
    }
    val linkedNames = remember(link) {
        buildMap<com.sphinx.peel.engine.MessageTransport, String> {
            link?.sphinxPubkey?.let { id -> put(com.sphinx.peel.engine.MessageTransport.SPHINX, storage.contact(id)?.alias ?: id.take(12)) }
            link?.signalChatId?.let { id ->
                put(
                    com.sphinx.peel.engine.MessageTransport.SIGNAL,
                    storage.contact(id)?.alias ?: com.sphinx.peel.engine.SignalChatId.identifier(id) ?: id,
                )
            }
            link?.nostrChatId?.let { id ->
                put(
                    com.sphinx.peel.engine.MessageTransport.NOSTR,
                    storage.contact(id)?.alias ?: com.sphinx.peel.engine.NostrChatId.pubkey(id)?.take(12) ?: id,
                )
            }
        }
    }
    MultiTransportMergeSectionContent(
        link = link,
        linkedNames = linkedNames,
        candidates = candidates,
        onMerge = { otherChatId ->
            link = engine.mergeContacts(chatId, otherChatId)
        },
        onUnmerge = { transport ->
            link = engine.unmergeContact(link?.unifiedId ?: chatId, transport = transport)
        },
        onSelectDefault = { mode ->
            link = engine.setDefaultTransport(link?.unifiedId ?: chatId, mode)
        },
    )
}

/// Pure, Robolectric-testable 3-transport Merge / Unmerge + Default app picker UI.
@Composable
fun MultiTransportMergeSectionContent(
    link: com.sphinx.peel.engine.ContactLink?,
    linkedNames: Map<com.sphinx.peel.engine.MessageTransport, String>,
    candidates: List<com.sphinx.peel.storage.ContactRow>,
    onMerge: (String) -> Unit,
    onUnmerge: (com.sphinx.peel.engine.MessageTransport?) -> Unit,
    onSelectDefault: (com.sphinx.peel.engine.DefaultTransport) -> Unit,
) {
    var pickingCandidate by remember { mutableStateOf(false) }
    var pickingDefault by remember { mutableStateOf(false) }

    SectionLabel("Linked apps")
    Column(
        Modifier
            .fillMaxWidth()
            .border(1.dp, Theme.colors.inputBorder, RoundedCornerShape(12.dp))
            .padding(horizontal = 16.dp, vertical = 12.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        if (link == null) {
            Text(
                "Merge this contact with Peel, Nostr, or Signal to view all linked apps in one timeline.",
                style = MaterialTheme.typography.bodySmall,
                color = Theme.colors.secondaryText,
            )
            OutlinedButton(
                onClick = { pickingCandidate = true },
                enabled = candidates.isNotEmpty(),
                modifier = Modifier.fillMaxWidth(),
            ) {
                Text(if (candidates.isNotEmpty()) "Merge with another app…" else "No unlinked contacts")
            }
        } else {
            for (transport in link.linkedTransports) {
                val label = when (transport) {
                    com.sphinx.peel.engine.MessageTransport.SPHINX -> "Peel"
                    com.sphinx.peel.engine.MessageTransport.SIGNAL -> "Signal"
                    com.sphinx.peel.engine.MessageTransport.NOSTR -> "Nostr"
                }
                val name = linkedNames[transport] ?: link.chatId(transport).orEmpty()
                Row(
                    Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    when (transport) {
                        com.sphinx.peel.engine.MessageTransport.SIGNAL -> com.sphinx.peel.ui.components.SignalLogoBadge(size = 20.dp)
                        com.sphinx.peel.engine.MessageTransport.NOSTR -> com.sphinx.peel.ui.components.NostrLogoBadge(size = 20.dp)
                        com.sphinx.peel.engine.MessageTransport.SPHINX -> com.sphinx.peel.ui.components.PeelLogo(size = 20.dp)
                    }
                    Column(Modifier.weight(1f)) {
                        Text(label, style = MaterialTheme.typography.labelSmall, color = Theme.colors.secondaryText)
                        Text(
                            name,
                            style = MaterialTheme.typography.bodyMedium,
                            fontWeight = FontWeight.Medium,
                            color = Theme.colors.text,
                        )
                    }
                    if (link.endpointCount > 2) {
                        TextButton(onClick = { onUnmerge(transport) }) {
                            Text("Unlink", color = Theme.colors.destructive)
                        }
                    }
                }
            }
            if (link.endpointCount < 3 && candidates.isNotEmpty()) {
                OutlinedButton(
                    onClick = { pickingCandidate = true },
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Text("Merge with another app…")
                }
            }
            HorizontalDivider(color = Theme.colors.divider)
            Row(
                Modifier
                    .fillMaxWidth()
                    .clickable { pickingDefault = true }
                    .padding(vertical = 4.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text("Default app", style = MaterialTheme.typography.bodyMedium, color = Theme.colors.text, modifier = Modifier.weight(1f))
                Text(
                    when (link.defaultTransport) {
                        com.sphinx.peel.engine.DefaultTransport.SPHINX -> "Peel"
                        com.sphinx.peel.engine.DefaultTransport.SIGNAL -> "Signal"
                        com.sphinx.peel.engine.DefaultTransport.NOSTR -> "Nostr"
                        com.sphinx.peel.engine.DefaultTransport.LAST_USED -> "Reply via last app"
                    },
                    style = MaterialTheme.typography.bodyMedium,
                    color = Theme.colors.secondaryText,
                )
            }
            HorizontalDivider(color = Theme.colors.divider)
            OutlinedButton(
                onClick = { onUnmerge(null) },
                modifier = Modifier.fillMaxWidth(),
            ) {
                Text("Unmerge", color = Theme.colors.destructive)
            }
        }
    }

    if (pickingCandidate) {
        AlertDialog(
            onDismissRequest = { pickingCandidate = false },
            title = { Text("Merge with another app") },
            text = {
                LazyColumn(Modifier.fillMaxWidth().heightIn(max = 320.dp)) {
                    items(candidates, key = { it.pubkey }) { candidate ->
                        val transport = com.sphinx.peel.engine.MessageTransport.fromRaw(candidate.transport)
                        val label = candidate.alias?.takeIf { it.isNotBlank() }
                            ?: com.sphinx.peel.engine.SignalChatId.identifier(candidate.pubkey)
                            ?: com.sphinx.peel.engine.NostrChatId.pubkey(candidate.pubkey)?.take(12)
                            ?: candidate.pubkey
                        Row(
                            Modifier
                                .fillMaxWidth()
                                .clickable {
                                    pickingCandidate = false
                                    onMerge(candidate.pubkey)
                                }
                                .padding(vertical = 10.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(10.dp),
                        ) {
                            when (transport) {
                                com.sphinx.peel.engine.MessageTransport.SIGNAL -> com.sphinx.peel.ui.components.SignalLogoBadge(size = 20.dp)
                                com.sphinx.peel.engine.MessageTransport.NOSTR -> com.sphinx.peel.ui.components.NostrLogoBadge(size = 20.dp)
                                com.sphinx.peel.engine.MessageTransport.SPHINX -> com.sphinx.peel.ui.components.PeelLogo(size = 20.dp)
                            }
                            Text(label, style = MaterialTheme.typography.bodyMedium, color = Theme.colors.text)
                        }
                    }
                }
            },
            confirmButton = { TextButton(onClick = { pickingCandidate = false }) { Text("Cancel") } },
        )
    }

    if (pickingDefault && link != null) {
        AlertDialog(
            onDismissRequest = { pickingDefault = false },
            title = { Text("Default app") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    val options = buildList {
                        add(com.sphinx.peel.engine.DefaultTransport.LAST_USED to "Reply via last app")
                        if (link.supports(com.sphinx.peel.engine.MessageTransport.SPHINX)) {
                            add(com.sphinx.peel.engine.DefaultTransport.SPHINX to "Peel")
                        }
                        if (link.supports(com.sphinx.peel.engine.MessageTransport.NOSTR)) {
                            add(com.sphinx.peel.engine.DefaultTransport.NOSTR to "Nostr")
                        }
                        if (link.supports(com.sphinx.peel.engine.MessageTransport.SIGNAL)) {
                            add(com.sphinx.peel.engine.DefaultTransport.SIGNAL to "Signal")
                        }
                    }
                    for ((mode, label) in options) {
                        Row(
                            Modifier
                                .fillMaxWidth()
                                .clickable {
                                    pickingDefault = false
                                    onSelectDefault(mode)
                                }
                                .padding(vertical = 10.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Text(
                                label,
                                style = MaterialTheme.typography.bodyMedium,
                                fontWeight = if (link.defaultTransport == mode) FontWeight.SemiBold else FontWeight.Normal,
                                color = if (link.defaultTransport == mode) Theme.colors.accent else Theme.colors.text,
                                modifier = Modifier.weight(1f),
                            )
                        }
                    }
                }
            },
            confirmButton = { TextButton(onClick = { pickingDefault = false }) { Text("Cancel") } },
        )
    }
}

/// Signal merge / unmerge & default send app section inside Contact Details
/// (retained for backward compatibility with SignalUiTest).
@Composable
fun SignalMergeSectionContent(
    link: com.sphinx.peel.engine.ContactLink?,
    linkedSignalName: String?,
    candidates: List<com.sphinx.peel.storage.ContactRow>,
    onMerge: (String) -> Unit,
    onUnmerge: () -> Unit,
    onSelectDefault: (com.sphinx.peel.engine.DefaultTransport) -> Unit,
) {
    var pickingCandidate by remember { mutableStateOf(false) }
    var pickingDefault by remember { mutableStateOf(false) }

    SectionLabel("Signal")
    Column(
        Modifier
            .fillMaxWidth()
            .border(1.dp, Theme.colors.inputBorder, RoundedCornerShape(12.dp))
            .padding(horizontal = 16.dp, vertical = 12.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        if (link == null) {
            Text(
                "Merge this contact with a Signal contact to view both apps in one timeline.",
                style = MaterialTheme.typography.bodySmall,
                color = Theme.colors.secondaryText,
            )
            OutlinedButton(
                onClick = { pickingCandidate = true },
                enabled = candidates.isNotEmpty(),
                modifier = Modifier.fillMaxWidth(),
            ) {
                Text(if (candidates.isNotEmpty()) "Merge with Signal contact…" else "No unlinked Signal contacts")
            }
        } else {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                com.sphinx.peel.ui.components.SignalLogoBadge(size = 20.dp)
                Column(Modifier.weight(1f)) {
                    Text("Merged with Signal", style = MaterialTheme.typography.labelSmall, color = Theme.colors.secondaryText)
                    Text(
                        linkedSignalName ?: link.signalChatId.orEmpty(),
                        style = MaterialTheme.typography.bodyMedium,
                        fontWeight = FontWeight.Medium,
                        color = Theme.colors.text,
                    )
                }
            }
            HorizontalDivider(color = Theme.colors.divider)
            Row(
                Modifier
                    .fillMaxWidth()
                    .clickable { pickingDefault = true }
                    .padding(vertical = 4.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text("Default app", style = MaterialTheme.typography.bodyMedium, color = Theme.colors.text, modifier = Modifier.weight(1f))
                Text(
                    when (link.defaultTransport) {
                        com.sphinx.peel.engine.DefaultTransport.SPHINX -> "Peel"
                        com.sphinx.peel.engine.DefaultTransport.SIGNAL -> "Signal"
                        com.sphinx.peel.engine.DefaultTransport.NOSTR -> "Nostr"
                        com.sphinx.peel.engine.DefaultTransport.LAST_USED -> "Reply via last app"
                    },
                    style = MaterialTheme.typography.bodyMedium,
                    color = Theme.colors.secondaryText,
                )
            }
            HorizontalDivider(color = Theme.colors.divider)
            OutlinedButton(
                onClick = onUnmerge,
                modifier = Modifier.fillMaxWidth(),
            ) {
                Text("Unmerge", color = Theme.colors.destructive)
            }
        }
    }

    if (pickingCandidate) {
        AlertDialog(
            onDismissRequest = { pickingCandidate = false },
            title = { Text("Merge with Signal contact") },
            text = {
                LazyColumn(Modifier.fillMaxWidth().heightIn(max = 320.dp)) {
                    items(candidates, key = { it.pubkey }) { candidate ->
                        val label = candidate.alias?.takeIf { it.isNotBlank() }
                            ?: com.sphinx.peel.engine.SignalChatId.identifier(candidate.pubkey)
                            ?: candidate.pubkey
                        Row(
                            Modifier
                                .fillMaxWidth()
                                .clickable {
                                    pickingCandidate = false
                                    onMerge(candidate.pubkey)
                                }
                                .padding(vertical = 10.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(10.dp),
                        ) {
                            com.sphinx.peel.ui.components.SignalLogoBadge(size = 20.dp)
                            Text(label, style = MaterialTheme.typography.bodyMedium, color = Theme.colors.text)
                        }
                    }
                }
            },
            confirmButton = { TextButton(onClick = { pickingCandidate = false }) { Text("Cancel") } },
        )
    }

    if (pickingDefault && link != null) {
        AlertDialog(
            onDismissRequest = { pickingDefault = false },
            title = { Text("Default app") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    val options = listOf(
                        com.sphinx.peel.engine.DefaultTransport.LAST_USED to "Reply via last app",
                        com.sphinx.peel.engine.DefaultTransport.SPHINX to "Peel",
                        com.sphinx.peel.engine.DefaultTransport.SIGNAL to "Signal",
                    )
                    for ((mode, label) in options) {
                        Row(
                            Modifier
                                .fillMaxWidth()
                                .clickable {
                                    pickingDefault = false
                                    onSelectDefault(mode)
                                }
                                .padding(vertical = 10.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Text(
                                label,
                                style = MaterialTheme.typography.bodyMedium,
                                fontWeight = if (link.defaultTransport == mode) FontWeight.SemiBold else FontWeight.Normal,
                                color = if (link.defaultTransport == mode) Theme.colors.accent else Theme.colors.text,
                                modifier = Modifier.weight(1f),
                            )
                        }
                    }
                }
            },
            confirmButton = { TextButton(onClick = { pickingDefault = false }) { Text("Cancel") } },
        )
    }
}
