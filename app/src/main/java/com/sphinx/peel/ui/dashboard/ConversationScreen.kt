package com.sphinx.peel.ui.dashboard

import com.sphinx.peel.ui.str
import com.sphinx.peel.engine.AgentMessages
import com.sphinx.peel.engine.StagedAttachments
import com.sphinx.peel.engine.VideoCompression
import com.sphinx.peel.engine.VideoCompressor
import com.sphinx.peel.engine.ChatSearch
import com.sphinx.peel.engine.TEXT_MESSAGE_TYPE
import com.sphinx.peel.engine.AgentExtras
import com.sphinx.peel.engine.ControlPlan
import com.sphinx.peel.ui.apps.AgentArtifactLines
import android.content.Intent
import android.webkit.MimeTypeMap
import com.sphinx.peel.R
import com.sphinx.peel.engine.TribeJamie
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.material3.OutlinedButton
import androidx.compose.foundation.clickable
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ArrowDownward
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.InsertDriveFile
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.ArrowUpward
import androidx.compose.material.icons.filled.AudioFile
import androidx.compose.material.icons.filled.Bolt
import androidx.compose.material.icons.filled.Call
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.ErrorOutline
import androidx.compose.material.icons.filled.Mic
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PictureAsPdf
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Videocam
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.res.stringResource
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntRect
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Popup
import androidx.compose.ui.window.PopupPositionProvider
import coil3.compose.AsyncImage
import com.sphinx.peel.engine.ATTACHMENT_MESSAGE_TYPE
import com.sphinx.peel.engine.AttachmentKind
import com.sphinx.peel.engine.attachmentKind
import com.sphinx.peel.engine.BOOST_MESSAGE_TYPE
import com.sphinx.peel.engine.declaredAmountMsat
import com.sphinx.peel.engine.CALL_MESSAGE_TYPE
import com.sphinx.peel.engine.CallLink
import com.sphinx.peel.engine.Boxes
import com.sphinx.peel.engine.TalkHome
import com.sphinx.peel.call.CallController
import com.sphinx.peel.engine.DELETE_MESSAGE_TYPE
import com.sphinx.peel.engine.DIRECT_PAYMENT_MESSAGE_TYPE
import com.sphinx.peel.engine.INVOICE_MESSAGE_TYPE
import com.sphinx.peel.ui.payments.ChatMoneyAction
import com.sphinx.peel.ui.payments.ChatMoneyDialog
import com.sphinx.peel.ui.payments.PaymentMessage
import com.sphinx.peel.ui.payments.RequestMessage
import com.sphinx.peel.engine.CallPresence
import com.sphinx.peel.engine.AttachmentState
import com.sphinx.peel.engine.DownloadedAttachment
import com.sphinx.peel.engine.MediaPrefetcher
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import com.sphinx.peel.engine.Engine
import com.sphinx.peel.engine.TimeZones
import com.sphinx.peel.engine.TribeInfo
import com.sphinx.peel.engine.ownsTribe
import com.sphinx.peel.engine.pinMessage
import com.sphinx.peel.engine.tribeInfo
import com.sphinx.peel.engine.SendRetry
import com.sphinx.peel.storage.MessageRow
import com.sphinx.peel.storage.Storage
import com.sphinx.peel.ui.components.Avatar
import com.sphinx.peel.ui.components.AudioPlayer
import com.sphinx.peel.ui.components.VideoAttachment
import com.sphinx.peel.ui.components.MediaAspectCache
import com.sphinx.peel.ui.components.mediaBubble
import com.sphinx.peel.ui.components.readImageSize
import com.sphinx.peel.ui.components.ZoomableImageDialog
import com.sphinx.peel.ui.components.readMediaDurationMs
import com.sphinx.peel.ui.components.AvatarShape
import com.sphinx.peel.ui.components.PeelLogo
import com.sphinx.peel.ui.call.CallScreen
import com.sphinx.peel.ui.components.PersonHue
import com.sphinx.peel.ui.components.formatDuration
import com.sphinx.peel.ui.components.prepareImageForSending
import com.sphinx.peel.ui.components.VoiceRecorder
import com.sphinx.peel.ui.theme.Theme
import com.sphinx.peel.engine.MessageMarkup
import java.text.SimpleDateFormat
import java.util.Locale
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONObject

/// One chat (docs/design/iphone.md, screen 2 — `ConversationScreen.swift`):
/// a header with the back arrow and the chat's name, its messages flat
/// (not bubbles — a run's first row carries the avatar and name in the
/// sender's colour, the rest of the run under it, same as the Mac/iPhone),
/// and the composer at the bottom. Long-press a message to reply to it.
/// No thread, calls, pinned message, mentions or boosts yet — see
/// `docs/phases/05-conversation.md`/`docs/phases/07-reply.md`.
@Composable
fun ConversationScreen(
    engine: Engine,
    storage: Storage,
    chat: String,
    onBack: () -> Unit,
    onJoinCall: (chat: String, title: String, link: CallLink, camera: Boolean) -> Unit,
    /// A message to scroll to and flash once its chat has loaded — what the
    /// Mentions list opens (`AppModel.focus(on:)`). `focusThreadUuid` is that
    /// message's thread root, when it has one: the thread opens instead.
    focusMessageUuid: String? = null,
    focusThreadUuid: String? = null,
    /// A thread's root uuid to open straight into (the Threads list) —
    /// closing the thread shows the chat as usual.
    initialThreadRoot: String? = null,
    /// Called once this chat's contact has been removed, after the chat is gone: the host leaves a
    /// call in it and clears its notifications (PeelUI `AppModel.deleteContact`), then closes it.
    onContactRemoved: () -> Unit = onBack,
) {
    val isAgent = chat == engine.agentPubkey
    var conversation by remember(chat) { mutableStateOf<com.sphinx.peel.storage.ConversationRow?>(null) }
    var messages by remember(chat) { mutableStateOf(emptyList<MessageRow>()) }
    var draft by remember(chat) { mutableStateOf("") }
    var replyTo by remember(chat) { mutableStateOf<MessageRow?>(null) }
    var openThreadRoot by remember(chat, initialThreadRoot, focusThreadUuid) { mutableStateOf<String?>(focusThreadUuid ?: initialThreadRoot) }
    // Cleared once the scroll has happened, so the 3s reload never repeats it.
    var pendingFocus by remember(chat) { mutableStateOf(focusMessageUuid) }
    val highlight = remember(chat) { MessageHighlight() }
    // In-chat search (docs/phases/05-conversation.md, "In-chat search"): non-null while the chat is in search mode. Keyed on the chat, so it
    // is gone when the chat changes; the composer's draft is a separate state and is kept. `searchJump` is a match to show, taken by the
    // effect below once the thread summaries are known.
    var search by remember(chat) { mutableStateOf<ChatSearch?>(null) }
    var searchJump by remember(chat) { mutableStateOf<MessageRow?>(null) }
    var error by remember(chat) { mutableStateOf<String?>(null) }
    var showDetails by remember(chat) { mutableStateOf(false) }
    var moneyAction by remember(chat) { mutableStateOf<ChatMoneyAction?>(null) }
    val scope = rememberCoroutineScope()
    val restoreProgress by engine.restoreProgress.collectAsState()
    val enabledProtocolsVersion by storage.enabledProtocolsVersion.collectAsState()
    val enabledProtocols = remember(enabledProtocolsVersion) { storage.enabledProtocols() }
    val enabledTransports = remember(enabledProtocolsVersion) { storage.enabledTransports() }
    val signalEngine by com.sphinx.peel.engine.SignalRuntime.engineFlow.collectAsState()
    val signalState by (signalEngine?.state?.collectAsState() ?: remember { mutableStateOf(com.sphinx.peel.engine.SignalState()) })
    val nostrEngine by com.sphinx.peel.engine.NostrRuntime.engineFlow.collectAsState()
    val nostrState by (nostrEngine?.state?.collectAsState() ?: remember { mutableStateOf(com.sphinx.peel.engine.NostrState()) })
    var contactLink by remember(chat) { mutableStateOf(storage.contactLink(chat)) }
    var composerOverride by remember(chat) { mutableStateOf<com.sphinx.peel.engine.MessageTransport?>(null) }
    var editingSignalRow by remember(chat) { mutableStateOf<MessageRow?>(null) }
    val activeTransport = remember(chat, contactLink, messages, composerOverride) {
        com.sphinx.peel.engine.TransportRouter.resolve(chat, contactLink, messages, composerOverride)
    }
    val targetSignalChat = remember(chat, contactLink) {
        com.sphinx.peel.engine.TransportRouter.targetChatId(chat, contactLink, com.sphinx.peel.engine.MessageTransport.SIGNAL)
    }
    val targetNostrChat = remember(chat, contactLink) {
        com.sphinx.peel.engine.TransportRouter.targetChatId(chat, contactLink, com.sphinx.peel.engine.MessageTransport.NOSTR)
    }
    val audioPlayer = remember(chat) { AudioPlayer() }
    DisposableEffect(chat) { onDispose { audioPlayer.release() } }
    // MediaPlayer has no position-changed callback of its own; polled
    // while something is actually playing, not continuously.
    LaunchedEffect(audioPlayer.isPlaying) {
        while (audioPlayer.isPlaying) {
            audioPlayer.refreshPosition()
            delay(200)
        }
    }

    // Where "new messages" starts, captured once as the screen opens -
    // PeelCore's own `AppModel.newMessages`, the read marker as it stood
    // right before this chat's `markRead` moves it, kept only if there
    // was anything unread to mark the boundary of (otherwise no line).
    var newAfterCaptured by remember(chat) { mutableStateOf(false) }
    var newAfterIndex by remember(chat) { mutableStateOf<Long?>(null) }

    suspend fun reload() {
        val activeTransports = storage.enabledTransports()
        contactLink = withContext(Dispatchers.Default) { storage.contactLink(chat) }
        conversation = withContext(Dispatchers.Default) { storage.conversations(enabledTransports = activeTransports).firstOrNull { it.chat == chat } }
        messages = withContext(Dispatchers.Default) { storage.messages(chat, enabledTransports = activeTransports) }
        if (!newAfterCaptured) {
            newAfterCaptured = true
            newAfterIndex = if ((conversation?.unread ?: 0L) > 0L) {
                withContext(Dispatchers.Default) { storage.lastRead(chat) } ?: -1L
            } else null
        }
        // Viewing a chat marks it read, here and on the server — every
        // reload, not only the first, so a message that arrives while
        // this screen is still open is caught too. Cheap when there is
        // nothing new: `markRead` is a no-op past the first call for the
        // same marker (`Storage.setRead`'s own "did anything change" check).
        if (!com.sphinx.peel.engine.SignalChatId.isSignal(chat) && !com.sphinx.peel.engine.NostrChatId.isNostr(chat)) {
            engine.markRead(chat)
        }
        val link = contactLink
        val sigChat = link?.signalChatId ?: chat.takeIf { com.sphinx.peel.engine.SignalChatId.isSignal(it) }
        if (sigChat != null) {
            signalEngine?.let { se -> runCatching { se.markRead(sigChat) } }
        }
        val nostrChat = link?.nostrChatId ?: chat.takeIf { com.sphinx.peel.engine.NostrChatId.isNostr(it) }
        if (nostrChat != null) {
            nostrEngine?.let { ne -> runCatching { ne.markRead(nostrChat) } }
        }
    }
    LaunchedEffect(chat, restoreProgress, signalState.version, nostrState.version) { reload() }
    // Entering a chat: ask the server what became of its unconfirmed sends,
    // so their bolts settle (PeelCore's `AppModel.selectedChat` didSet). The
    // engine also asks on foreground, reconnect and history pages via `openChat`.
    DisposableEffect(chat) {
        engine.openChat = chat
        onDispose { if (engine.openChat == chat) engine.openChat = null }
    }
    LaunchedEffect(chat) { engine.checkOwnMessageStatus(chat) }
    LaunchedEffect(chat) {
        while (true) {
            delay(3_000)
            reload()
        }
    }

    val isTribe = conversation?.isTribe ?: false
    // A box's Jamie's proposal posts and their outcomes, taken up as the tribe's messages load (docs/phases/61-box-proposal-cards.md):
    // the cards under them, and their thread's outcomes, wherever the post is drawn (the chat or its thread).
    LaunchedEffect(messages, isTribe) { if (isTribe) com.sphinx.peel.engine.Boxes.proposals.noticed(messages) }
    val title = if (isAgent) "Peel" else (conversation?.name ?: chat.take(12))
    // In a tribe, how this account appears there (its own name and photo), else the account's (iOS `me(in:)`).
    val tribeIdentity = if (isTribe) engine.tribeIdentity(chat) else null
    val myAlias = tribeIdentity?.alias ?: storage.value(com.sphinx.peel.storage.Setting.ALIAS)?.takeIf { it.isNotEmpty() } ?: "You"
    val myPhotoUrl = tribeIdentity?.photoUrl ?: storage.value(com.sphinx.peel.storage.Setting.PHOTO_URL)?.takeIf { it.isNotEmpty() }
    val mentionMembers = remember(messages, conversation, isTribe, isAgent, myAlias, myPhotoUrl) {
        val peer = conversation?.takeIf { !isTribe && !isAgent }?.let { MentionMember(it.alias ?: title, it.photoUrl, it.chat) }
        chatMentionMembers(messages, myAlias, myPhotoUrl, isTribe, peer)
    }

    val context = androidx.compose.ui.platform.LocalContext.current
    var sendingLabel by remember(chat) { mutableStateOf<String?>(null) }
    var cameraOutputUri by remember(chat) { mutableStateOf<android.net.Uri?>(null) }

    // Every chat holds picked pictures until Send (`PendingAttachments`); the agent's DM also holds files, other chats send files on pick.
    val pending = remember(chat) { PendingAttachments(context, agent = isAgent) }
    DisposableEffect(chat) { onDispose { pending.clear() } }

    // An oversized video compressing for this chat; Send queues it, it goes when compression is done.
    val videoScope = rememberCoroutineScope()
    val videoOutbox = remember(chat) { VideoOutbox(context, engine, videoScope) }
    DisposableEffect(chat) { onDispose { videoOutbox.cancel() } }
    videoOutbox.deliver = { file, name, q ->
        val bytes = withContext(Dispatchers.IO) { file.readBytes() }
        engine.sendFileAttachment(chat, bytes, name, "video/mp4", q.caption, isTribe, q.replyUuid, q.inThread)
        reload()
    }
    videoOutbox.onFailed = { q, reason ->
        error = reason
        if (q != null && draft.isBlank()) draft = q.caption
    }

    fun addPending(uri: android.net.Uri, picture: Boolean) {
        scope.launch {
            error = null
            val refused = if (picture) pending.addPicture(uri) else pending.addFile(uri)
            if (refused != null) error = refused
        }
    }

    // Every chat stages pictures (gallery, camera) until Send; "Files" stay agent-staged / immediate elsewhere.
    fun stagePictures(uris: List<android.net.Uri>) {
        scope.launch {
            error = null
            val room = StagedAttachments.room(pending.files.size)
            for (uri in uris.take(room)) {
                pending.addPicture(uri)?.let { error = it }
            }
            if (uris.size > room) error = context.str(R.string.dash_attach_too_many, StagedAttachments.MAX_PICTURES)
        }
    }

    val galleryLauncher = rememberLauncherForActivityResult(ActivityResultContracts.PickMultipleVisualMedia(StagedAttachments.MAX_PICTURES)) { uris ->
        if (uris.isNotEmpty()) stagePictures(uris)
    }
    val cameraLauncher = rememberLauncherForActivityResult(ActivityResultContracts.TakePicture()) { success ->
        val uri = cameraOutputUri
        if (success && uri != null) stagePictures(listOf(uri))
    }

    // "Files" — any file, the one attach option that isn't image/camera
    // specific: a video reaches `sendFileAttachment` through here too,
    // the same way it does on PeelCore's own iPhone app (no dedicated
    // video picker there either — see `Engine.sendFileAttachment`).
    fun sendFile(uri: android.net.Uri) {
        if (isAgent) { addPending(uri, picture = false); return }
        scope.launch {
            error = null
            // A video over the limit is compressed first (VideoOutbox), unless the setting is off.
            val picked = withContext(Dispatchers.IO) { pickedFile(context, uri) }
            if (VideoCompression.isVideo(picked.mediaType) && VideoCompression.needsCompression(picked.size)) {
                if (!engine.compressesVideos()) { error = VideoCompression.TOO_LARGE; return@launch }
                if (videoOutbox.active) { error = context.str(R.string.video_busy); return@launch }
                videoOutbox.start(uri, picked.name)
                return@launch
            }
            sendingLabel = context.str(R.string.conv_sending_file)
            try {
                val (bytes, pickedName, mediaType) = withContext(Dispatchers.Default) {
                    val resolver = context.contentResolver
                    val name = resolver.query(uri, null, null, null, null)?.use { cursor ->
                        val index = cursor.getColumnIndex(android.provider.OpenableColumns.DISPLAY_NAME)
                        if (index >= 0 && cursor.moveToFirst()) cursor.getString(index) else null
                    } ?: uri.lastPathSegment ?: "file"
                    val data = resolver.openInputStream(uri)?.use { it.readBytes() }
                        ?: throw IllegalStateException(context.str(R.string.conv_file_unreadable))
                    Triple(data, name, resolver.getType(uri))
                }
                val caption = draft
                val replyTarget = replyTo
                val replyUuid = replyTarget?.uuid
                val inThread = replyTarget?.let { threadRoot(it) }
                draft = ""
                replyTo = null
                if (activeTransport == com.sphinx.peel.engine.MessageTransport.SIGNAL) {
                    val se = signalEngine ?: throw IllegalStateException("Signal is not connected")
                    val quote = replyTarget?.takeIf { it.transport == com.sphinx.peel.engine.MessageTransport.SIGNAL.raw }?.let {
                        com.sphinx.peel.engine.SignalQuote(
                            id = it.signalTimestamp ?: it.timestamp,
                            author = it.sender,
                            text = previewContent(it).takeIf { t -> t.isNotBlank() },
                        )
                    }
                    se.sendMessage(
                        chatId = targetSignalChat,
                        text = caption.takeIf { it.isNotBlank() },
                        quote = quote,
                        localAttachments = listOf(
                            com.sphinx.peel.transport.core.LocalAttachment(
                                bytes = bytes,
                                mimeType = mediaType ?: "application/octet-stream",
                                filename = pickedName,
                            ),
                        ),
                    )
                    composerOverride = null
                } else if (activeTransport == com.sphinx.peel.engine.MessageTransport.NOSTR) {
                    val ne = nostrEngine ?: throw IllegalStateException("Nostr is not connected")
                    val replyEventId = replyTarget?.takeIf { it.transport == com.sphinx.peel.engine.MessageTransport.NOSTR.raw }?.nostrEventId
                    ne.sendMessage(
                        chatId = targetNostrChat,
                        text = caption.takeIf { it.isNotBlank() },
                        replyTo = replyEventId,
                        localAttachments = listOf(
                            com.sphinx.peel.transport.core.LocalAttachment(
                                bytes = bytes,
                                mimeType = mediaType ?: "application/octet-stream",
                                filename = pickedName,
                            ),
                        ),
                    )
                    composerOverride = null
                } else {
                    engine.sendFileAttachment(chat, bytes, pickedName, mediaType, caption, isTribe, replyUuid, inThread)
                }
                reload()
            } catch (e: Exception) {
                error = e.message ?: context.str(R.string.conv_err_file)
            } finally {
                sendingLabel = null
            }
        }
    }

    val fileLauncher = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) sendFile(uri)
    }

    val voiceRecorder = remember(chat) { VoiceRecorder() }
    DisposableEffect(chat) { onDispose { voiceRecorder.cancel() } }

    fun sendVoice(wav: ByteArray) {
        scope.launch {
            sendingLabel = context.str(R.string.conv_sending_voice)
            error = null
            try {
                val replyTarget = replyTo
                val replyUuid = replyTarget?.uuid
                val inThread = replyTarget?.let { threadRoot(it) }
                replyTo = null
                if (activeTransport == com.sphinx.peel.engine.MessageTransport.SIGNAL) {
                    val se = signalEngine ?: throw IllegalStateException("Signal is not connected")
                    se.sendMessage(
                        chatId = targetSignalChat,
                        localAttachments = listOf(
                            com.sphinx.peel.transport.core.LocalAttachment(
                                bytes = wav,
                                mimeType = "audio/wav",
                                filename = "voice-note.wav",
                            ),
                        ),
                    )
                    composerOverride = null
                } else if (activeTransport == com.sphinx.peel.engine.MessageTransport.NOSTR) {
                    val ne = nostrEngine ?: throw IllegalStateException("Nostr is not connected")
                    val replyEventId = replyTarget?.takeIf { it.transport == com.sphinx.peel.engine.MessageTransport.NOSTR.raw }?.nostrEventId
                    ne.sendMessage(
                        chatId = targetNostrChat,
                        replyTo = replyEventId,
                        localAttachments = listOf(
                            com.sphinx.peel.transport.core.LocalAttachment(
                                bytes = wav,
                                mimeType = "audio/wav",
                                filename = "voice-note.wav",
                            ),
                        ),
                    )
                    composerOverride = null
                } else {
                    engine.sendVoiceMessage(chat, wav, isTribe, replyUuid, inThread)
                }
                reload()
            } catch (e: Exception) {
                error = e.message ?: context.str(R.string.conv_err_voice)
            } finally {
                sendingLabel = null
            }
        }
    }

    fun startRecording() {
        voiceRecorder.start(scope) { wav -> if (wav != null) sendVoice(wav) }
    }

    val recordPermissionLauncher = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        if (granted) startRecording()
    }

    fun onPressRecord() {
        val granted = androidx.core.content.ContextCompat.checkSelfPermission(context, android.Manifest.permission.RECORD_AUDIO) ==
            android.content.pm.PackageManager.PERMISSION_GRANTED
        if (granted) startRecording() else recordPermissionLauncher.launch(android.Manifest.permission.RECORD_AUDIO)
    }

    fun sendBoost(target: MessageRow) {
        val targetUuid = target.uuid ?: return
        scope.launch {
            error = null
            try {
                engine.sendBoost(chat, targetUuid, isTribe)
                reload()
            } catch (e: Exception) {
                error = e.message ?: context.str(R.string.conv_err_boost)
            }
        }
    }

    fun deleteMessage(target: MessageRow) {
        val targetUuid = target.uuid ?: return
        scope.launch {
            error = null
            try {
                if (target.transport == com.sphinx.peel.engine.MessageTransport.SIGNAL.raw) {
                    val se = signalEngine ?: throw IllegalStateException("Signal is not connected")
                    val ts = target.signalTimestamp ?: target.timestamp ?: throw IllegalStateException("Missing Signal timestamp")
                    se.deleteMessage(target.chat, ts)
                } else if (target.transport == com.sphinx.peel.engine.MessageTransport.NOSTR.raw) {
                    val ne = nostrEngine ?: throw IllegalStateException("Nostr is not connected")
                    val eid = target.nostrEventId ?: throw IllegalStateException("Missing Nostr event ID")
                    ne.deleteMessage(target.chat, eid)
                } else {
                    engine.deleteMessage(chat, targetUuid, isTribe)
                }
                reload()
            } catch (e: Exception) {
                error = e.message ?: context.str(R.string.conv_err_delete)
            }
        }
    }

    fun reactSignalMessage(target: MessageRow, emoji: String) {
        scope.launch {
            error = null
            try {
                val se = signalEngine ?: throw IllegalStateException("Signal is not connected")
                val ts = target.signalTimestamp ?: target.timestamp ?: return@launch
                val author = target.sender ?: if (target.fromMe) (signalState.aci ?: signalState.account ?: "me") else (com.sphinx.peel.engine.SignalChatId.identifier(target.chat) ?: "")
                val myId = signalState.aci ?: signalState.account ?: "me"
                val existing = com.sphinx.peel.engine.SignalReaction.decodeList(target.reactionsJson)
                val remove = existing.any { it.emoji == emoji && (it.sender == myId || it.sender == signalState.account) }
                se.sendReaction(target.chat, emoji, author, ts, remove = remove)
                reload()
            } catch (e: Exception) {
                error = e.message ?: "Could not send reaction"
            }
        }
    }

    fun downloadSignalAttachment(row: MessageRow, ref: com.sphinx.peel.engine.SignalAttachmentRef) {
        val id = ref.id ?: return
        scope.launch {
            error = null
            try {
                val se = signalEngine ?: throw IllegalStateException("Signal is not connected")
                se.downloadAttachment(row.id, id, ref.filename)
                reload()
            } catch (e: Exception) {
                error = e.message ?: "Could not download attachment"
            }
        }
    }

    fun reactNostrMessage(target: MessageRow, emoji: String) {
        val eid = target.nostrEventId ?: return
        scope.launch {
            error = null
            try {
                val ne = nostrEngine ?: throw IllegalStateException("Nostr is not connected")
                ne.sendReaction(target.chat, eid, emoji, target.sender)
                reload()
            } catch (e: Exception) {
                error = e.message ?: "Could not send Nostr reaction"
            }
        }
    }

    fun downloadNostrAttachment(row: MessageRow, ref: com.sphinx.peel.engine.SignalAttachmentRef) {
        val id = ref.id ?: return
        scope.launch {
            error = null
            try {
                val ne = nostrEngine ?: throw IllegalStateException("Nostr is not connected")
                ne.downloadAttachment(row.id, id, ref.filename)
                reload()
            } catch (e: Exception) {
                error = e.message ?: "Could not download Nostr attachment"
            }
        }
    }

    // Starts a call, posts its message, then hands off to whatever's
    // holding the actual call above this screen (`MainTabs`) to join it
    // in-app — the same `onJoinCall` a received call card's own Join
    // already calls.
    //
    // With a box's Jamie picked in the call menu (docs/phases/56-box-group-calls.md), or, with none picked there, the box a tribe's
    // Jamie answers from ("Answers from" in its details), the call is end-to-end encrypted: a new room
    // and key, the box asked in first, then the link posted with the key after `#`. A box that can't join posts nothing and says why.
    var startingCall by remember(chat) { mutableStateOf(false) }
    // A tribe's "Answers from" (iOS: calls default to it, the call menu's pick overrides it), once the boxes' places are read.
    fun callAnswersFrom(): String? = if (isTribe) TribeJamie.pick(Boxes.jamies.boxes(), chat) else null
    fun startCall(audioOnly: Boolean) {
        scope.launch {
            startingCall = true
            error = null
            try {
                val made = engine.callServer()?.let { server ->
                    val answersFrom = callAnswersFrom()
                    val box = Boxes.calls.pick(chat, server, answersFrom) ?: return@let null
                    // One call at a time: never a Jamie waiting in a call this device then won't join.
                    if (CallController.talk.isOn) throw IllegalStateException(context.str(R.string.call_hang_up_jamie_first))
                    sendingLabel = context.str(R.string.conv_call_bringing_jamie)
                    CallLink.new(server, audioOnly, TalkHome.newKey()).also { Boxes.calls.bring(box, it, Boxes.calls.records(chat, answersFrom)) }
                }
                sendingLabel = null
                val row = engine.startCall(chat, isTribe, audioOnly, made)
                reload()
                val server = engine.callServer()
                val link = server?.let { CallLink.inMessage(previewContent(row), isCallType = true, server = it) }
                if (link != null) onJoinCall(chat, title, link, !audioOnly) else error = context.str(R.string.conv_err_call)
            } catch (e: Exception) {
                error = e.message ?: context.str(R.string.conv_err_call)
            } finally {
                sendingLabel = null
                startingCall = false
            }
        }
    }

    val listState = rememberLazyListState()
    // Hidden until the first load is positioned at the bottom (no
    // visible scroll); afterwards only follow a new message when the
    // user is already at the bottom or sent it themselves.
    var positioned by remember(chat) { mutableStateOf(false) }
    var previousLast by remember(chat) { mutableStateOf(-1) }

    val openRoot = openThreadRoot
    if (openRoot != null) {
        ThreadScreen(
            engine = engine, chat = chat, isTribe = isTribe, isAgent = isAgent, myAlias = myAlias, myPhotoUrl = myPhotoUrl, audioPlayer = audioPlayer,
            chatName = title, threadRootUuid = openRoot, messages = messages,
            onBack = { openThreadRoot = null },
            focusUuid = pendingFocus, onFocusConsumed = { pendingFocus = null },
            onSent = { scope.launch { reload() } },
            onJoinCall = { link -> onJoinCall(chat, title, link, false) },
        )
        return
    }

    // System back closes the search before it leaves the chat (not inside a thread or the details, which return above).
    BackHandler(enabled = search != null) { search = null }

    val detailsConversation = conversation
    if (showDetails && detailsConversation != null) {
        com.sphinx.peel.ui.details.ChatDetailsScreen(engine, storage, detailsConversation, onBack = { showDetails = false }, onLeftTribe = onBack, onRemovedContact = onContactRemoved)
        return
    }

    // A tribe's registry entry: who owns it (the owner can pin) and which message is pinned.
    val registry by produceState<TribeInfo?>(null, chat, isTribe) {
        value = if (isTribe) withContext(Dispatchers.IO) { runCatching { engine.tribeInfo(chat) }.getOrNull() } else null
    }
    val isTribeOwner = isTribe && engine.ownsTribe(chat, registry)
    var pinned by remember(chat) { mutableStateOf<String?>(null) }
    LaunchedEffect(registry) { registry?.let { pinned = it.pin } }
    fun setPin(uuid: String?) {
        scope.launch {
            error = null
            try {
                engine.pinMessage(chat, uuid)
                pinned = uuid
            } catch (e: Exception) {
                error = e.message ?: context.str(R.string.conv_err_pin)
            }
        }
    }

    Column(Modifier.fillMaxSize()) {
        Row(
            Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            IconButton(onClick = onBack) {
                Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = stringResource(R.string.conv_back), tint = Theme.colors.text)
            }
            // The name opens the chat's details: a tribe's or a contact's.
            val detailsLabel = if (isTribe) stringResource(R.string.conv_tribe_details) else stringResource(R.string.conv_contact_details)
            val detailsDescription = stringResource(R.string.conv_details_description, title, detailsLabel)
            Row(
                Modifier.weight(1f)
                    .clickable(enabled = detailsConversation != null, onClickLabel = detailsLabel) { showDetails = true }
                    .semantics { contentDescription = detailsDescription },
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column(Modifier.weight(1f, fill = false)) {
                    Text(
                        title,
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.Bold,
                        color = Theme.colors.text,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    // A contact's local time, when they shared a zone and it is not yours.
                    val theirZone by produceState<java.time.ZoneId?>(null, chat, messages.size) {
                        value = if (isTribe || isAgent) null else withContext(Dispatchers.IO) { engine.theirTimeZone(chat) }
                    }
                    theirZone?.let { zone ->
                        val mine = java.time.ZoneId.systemDefault()
                        TimeZones.localTimeLine(zone, java.time.Instant.now(), mine) { at, z ->
                            java.time.format.DateTimeFormatter.ofLocalizedTime(java.time.format.FormatStyle.SHORT).withZone(z).format(at)
                        }?.let {
                            Text(it, style = MaterialTheme.typography.bodySmall, color = Theme.colors.secondaryText, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        }
                    }
                }
                if (isAgent) {
                    Spacer(Modifier.width(8.dp))
                    AgentTag()
                }
                Spacer(Modifier.weight(1f))
            }
            var chatMenuOpen by remember { mutableStateOf(false) }
            Box {
                IconButton(onClick = { chatMenuOpen = true }) {
                    Icon(Icons.Filled.MoreVert, contentDescription = stringResource(R.string.conv_more), tint = Theme.colors.text)
                }
                DropdownMenu(expanded = chatMenuOpen, onDismissRequest = { chatMenuOpen = false }) {
                    DropdownMenuItem(
                        text = { Text(stringResource(R.string.conv_search)) },
                        onClick = {
                            chatMenuOpen = false
                            // Already searching: focus the field again.
                            val open = search
                            if (open == null) search = ChatSearch(chat) else open.requestFocus()
                        },
                    )
                }
            }
            // Only when this account has a call server at all (`callServer()`'s
            // own doc comment: null on a local test server, never configured) -
            // on an account with none, calling is off, not merely unreachable.
            val callServer = engine.callServer()
            if (callServer != null) {
                var callMenuOpen by remember { mutableStateOf(false) }
                // Which linked boxes can bring Jamie into a call, and in a tribe which box its Jamie answers from: asked as the chat
                // opens and again as the menu does.
                LaunchedEffect(chat, callMenuOpen, isTribe) {
                    if (Boxes.model.links.isEmpty()) return@LaunchedEffect
                    val ifOlderThanMs = if (callMenuOpen) 60_000L else 5 * 60_000L
                    if (isTribe) launch { Boxes.jamies.read(ifOlderThanMs) }
                    Boxes.calls.read(ifOlderThanMs)
                }
                Box {
                    IconButton(onClick = { callMenuOpen = true }, enabled = !startingCall) {
                        Icon(Icons.Filled.Call, contentDescription = stringResource(R.string.conv_start_call), tint = Theme.colors.text)
                    }
                    DropdownMenu(expanded = callMenuOpen, onDismissRequest = { callMenuOpen = false }) {
                        DropdownMenuItem(
                            text = { Text(stringResource(R.string.conv_start_audio_call)) },
                            onClick = { callMenuOpen = false; startCall(audioOnly = true) },
                        )
                        DropdownMenuItem(
                            text = { Text(stringResource(R.string.conv_start_video_call)) },
                            onClick = { callMenuOpen = false; startCall(audioOnly = false) },
                        )
                        CallJamieItems(chat, callServer, callAnswersFrom())
                    }
                }
            }
        }

        TransferBar(engine)

        search?.let { open ->
            ChatSearchBar(
                search = open, storage = storage, engine = engine,
                display = { senderDisplay(it, myAlias, myPhotoUrl, isTribe) },
                onJump = { searchJump = it },
                onClose = { search = null },
            )
        }

        // A tribe's pinned message, when it is among the messages loaded here.
        val pinnedRow = pinned?.takeIf { it.isNotEmpty() }?.let { uuid -> messages.firstOrNull { it.uuid == uuid && !it.deleted } }
        if (pinnedRow != null) {
            Row(
                Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 6.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    stringResource(R.string.conv_pinned, previewContent(pinnedRow).ifBlank { stringResource(R.string.conv_message_word) }),
                    style = MaterialTheme.typography.bodySmall,
                    color = Theme.colors.secondaryText,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f),
                )
                if (isTribeOwner) {
                    TextButton(onClick = { setPin(null) }) { Text(stringResource(R.string.conv_unpin), color = Theme.colors.accent) }
                }
            }
        }

        // Boosts are never a row of their own (PeelCore's own `BoostLineView`
        // shows them as a chip under the message they boost, by its own
        // `replyUuid`) - summed once per `messages` change, not per row.
        val boosts = remember(messages, myAlias, myPhotoUrl, isTribe) { boostSummaries(messages, myAlias, myPhotoUrl, isTribe) }
        // Nor is a thread's own reply ever shown inline, once it's really
        // a thread - PeelCore's own `rows(...)` collapses every message
        // that carries a `threadUuid` behind its root's "N replies" row,
        // but only in a tribe (a DM's timeline never builds the summary
        // dictionary at all - `Storage+Threads.swift`'s `timeline(in:)`
        // guards it `if isTribe`) and only once a thread has a second
        // message (`threadsSQL`'s own `HAVING COUNT(*) >= 2` for a tribe -
        // one reply alone still renders as an ordinary reply, quote box
        // and all). The root keeps its own content but moves to its
        // newest reply's chronological spot - PeelCore's `row.date =
        // message.date`, where `message` is the thread's latest
        // surviving message, not the root itself - so a thread that just
        // got a reply jumps to where that reply would sit, same as an
        // active chat bumping to the bottom.
        val attachmentLabel = stringResource(R.string.conv_attachment)
        val threads = remember(messages, isTribe, myAlias, myPhotoUrl, attachmentLabel) { if (isTribe) threadSummaries(messages, myAlias, myPhotoUrl, attachmentLabel) else emptyMap() }
        val sortedMessages = remember(messages, threads) {
            messages.filter { it.type != BOOST_MESSAGE_TYPE && it.type != DELETE_MESSAGE_TYPE && it.type !in HIDDEN_MONEY_TYPES && it.threadUuid?.let { root -> !threads.containsKey(root) } ?: true }
                .sortedBy { row -> rowSortKey(row, threads) }
        }
        // Control messages in a direct message (docs/phases/40-control-messages.md; iOS `ChatRow.rows`): a quiet line, a request's one row or
        // nothing at all, never a bubble.
        val youLabel = stringResource(R.string.conv_you)
        val controlPlan = remember(sortedMessages, isTribe, isAgent, title, youLabel) {
            ControlPlan.of(sortedMessages, inTribe = isTribe, agentDM = isAgent) { if (it.fromMe) youLabel else title }
        }
        val displayedMessages = remember(sortedMessages, controlPlan) { sortedMessages.filter { it.id !in controlPlan.hidden } }

        // Only our own first crossing into "new" gets the line - PeelCore's
        // own `rows(...)` clears `newAfter` the moment one row claims it.
        val newMessageIndex = remember(displayedMessages, newAfterIndex, controlPlan) {
            newMessagesIndex(displayedMessages, newAfterIndex, BOOST_MESSAGE_TYPE, controlPlan::isControl)
        }

        // Re-keyed on MediaAspectCache.version too: a handful of
        // attachments at the bottom, freshly opened, each resolve their
        // real height a little after the first scroll lands (the file
        // read is async) - without re-settling, every one of those
        // resizes left the list that much further short of the true
        // bottom, never caught up on its own.
        LaunchedEffect(displayedMessages.size, MediaAspectCache.version) {
            val last = displayedMessages.size - 1
            if (last < 0) return@LaunchedEffect
            if (!positioned) {
                // A pending focus positions the list itself, below.
                if (pendingFocus == null) {
                    listState.scrollToItem(last)
                    positioned = true
                }
            } else {
                val atBottom = (listState.layoutInfo.visibleItemsInfo.lastOrNull()?.index ?: -1) >= previousLast
                if (last > previousLast && (atBottom || displayedMessages[last].fromMe)) {
                    listState.animateScrollToItem(last)
                } else if (last == previousLast && atBottom) {
                    // Not a new message, already at the bottom: an
                    // attachment's height just settled, re-snap rather
                    // than animate.
                    listState.scrollToItem(last)
                }
            }
            previousLast = last
        }
        // Scroll the focus target to the middle and flash it, once messages
        // have loaded; not found (older than anything stored, or hidden),
        // the chat just opens at the newest.
        val focusTarget = pendingFocus
        LaunchedEffect(focusTarget, messages.isNotEmpty()) {
            if (focusTarget == null || messages.isEmpty()) return@LaunchedEffect
            val index = displayedMessages.indexOfFirst { it.uuid == focusTarget }
            if (index >= 0) {
                highlight.show(focusTarget)
                positioned = true
                listState.animateScrollToCenter(index)
                previousLast = displayedMessages.size - 1
                pendingFocus = null
                scope.launch { highlight.fade() }
            } else {
                if (displayedMessages.isNotEmpty()) listState.scrollToItem(displayedMessages.size - 1)
                positioned = true
                previousLast = displayedMessages.size - 1
                pendingFocus = null
            }
        }
        // A search match to show: this screen holds the chat's whole stored history (`storage.messages`), so an old match is already
        // here. A tribe's thread summarised behind its root opens that thread on the match; anything else scrolls to it and flashes
        // (the same focus a Mentions row uses).
        val jump = searchJump
        LaunchedEffect(jump) {
            if (jump == null) return@LaunchedEffect
            searchJump = null
            val uuid = jump.uuid ?: return@LaunchedEffect
            val root = jump.threadUuid
            if (isTribe && root != null && threads.containsKey(root)) openThreadRoot = root
            pendingFocus = uuid
        }
        KeepAtBottomOnKeyboard(listState, displayedMessages.size - 1)
        LazyColumn(
            state = listState,
            modifier = Modifier.weight(1f).alpha(if (positioned) 1f else 0f),
            contentPadding = PaddingValues(vertical = 8.dp),
        ) {
            itemsIndexed(displayedMessages, key = { _, row -> row.id.takeIf { it != 0L } ?: (row.uuid ?: row.hashCode()) }) { index, row ->
                val previous = displayedMessages.getOrNull(index - 1)
                // Runs: one sender, a few minutes apart, on one day -
                // PeelCore's own rule (`ChatRow.swift`'s run-break check),
                // not sender identity alone.
                val startsDay = previous == null || !isSameDay(previous.timestamp, row.timestamp)
                val controlRow = controlPlan.rows[row.id]
                // A control line or transport switch ends the run before it and starts the next.
                val startsRun = startsDay || runSenderKey(previous) != runSenderKey(row) ||
                    previous?.transport != row.transport ||
                    ((row.timestamp ?: 0L) - (previous.timestamp ?: 0L) > 5 * 60 * 1000L) || controlRow != null || (previous != null && controlPlan.isControl(previous))
                if (startsDay && row.timestamp != null) DayDivider(row.timestamp)
                if (index == newMessageIndex) NewMessagesDivider()
                if (controlRow != null) {
                    ControlRowView(controlRow)
                    return@itemsIndexed
                }
                // The agent's replies answer the message just above: no quote (iOS), and never a quote of a control line.
                val parentRow = row.replyUuid?.let { uuid -> messages.firstOrNull { it.uuid == uuid } }
                val replyUuid = row.replyUuid.takeIf { !(isAgent && !row.fromMe) && !(parentRow != null && controlPlan.isControl(parentRow)) }
                val parent = parentRow.takeIf { replyUuid != null }
                if (isAgent && !row.fromMe) {
                    // The tools an agent's reply ran, above it (iOS hides the bridge's own `sphinx…` tools, which its device requests show).
                    val tools = remember(row.body) { AgentExtras.tools(row.type, row.deleted, row.body).filter { !it.name.startsWith("sphinx") } }
                    if (tools.isNotEmpty()) AgentToolLines(tools)
                }
                val next = displayedMessages.getOrNull(index + 1)
                val endsRun = next == null || !isSameDay(row.timestamp, next.timestamp) || controlPlan.isControl(next) ||
                    runSenderKey(row) != runSenderKey(next) ||
                    row.transport != next.transport ||
                    ((next.timestamp ?: 0L) - (row.timestamp ?: 0L) > 5 * 60 * 1000L)
                val isSignalRow = row.transport == com.sphinx.peel.engine.MessageTransport.SIGNAL.raw
                val isNostrRow = row.transport == com.sphinx.peel.engine.MessageTransport.NOSTR.raw
                val rowBoosts = row.uuid?.let { boosts[it] }
                MessageRowView(
                    row = row, startsRun = startsRun, endsRun = endsRun, isAgent = isAgent, isTribe = isTribe, myAlias = myAlias, myPhotoUrl = myPhotoUrl,
                    replyUuid = replyUuid, parent = parent, engine = engine, audioPlayer = audioPlayer,
                    boosts = rowBoosts,
                    threadSummary = row.uuid?.let { threads[it] },
                    onOpenThread = { row.uuid?.let { openThreadRoot = it } },
                    onReply = { replyTo = row },
                    onBoost = { sendBoost(row) }.takeIf { !isSignalRow && !isNostrRow && canBoost(row, rowBoosts) },
                    onJoinCall = { link -> onJoinCall(chat, title, link, false) },
                    onDelete = { deleteMessage(row) },
                    onSignalReact = when {
                        isSignalRow -> ({ emoji -> reactSignalMessage(row, emoji) })
                        isNostrRow && row.nostrEventId != null -> ({ emoji -> reactNostrMessage(row, emoji) })
                        else -> null
                    },
                    onSignalEdit = if (isSignalRow && row.fromMe && row.type == 0) ({
                        editingSignalRow = row
                        draft = previewContent(row)
                    }) else null,
                    onSignalDownloadAttachment = when {
                        isSignalRow -> ({ ref -> downloadSignalAttachment(row, ref) })
                        isNostrRow -> ({ ref -> downloadNostrAttachment(row, ref) })
                        else -> null
                    },
                    pinned = row.uuid != null && row.uuid == pinned,
                    onPin = if (isTribeOwner && !isSignalRow && !isNostrRow && row.type == 0) ({ setPin(if (row.uuid == pinned) null else row.uuid) }) else null,
                    onMoneyError = { error = it },
                    highlight = highlight.alphaFor(row.uuid),
                )
            }
        }

        error?.let {
            Text(
                it,
                style = MaterialTheme.typography.bodySmall,
                color = Theme.colors.destructive,
                modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 4.dp),
            )
        }

        val isSendingSignal = activeTransport == com.sphinx.peel.engine.MessageTransport.SIGNAL
        val isSendingNostr = activeTransport == com.sphinx.peel.engine.MessageTransport.NOSTR
        val isSendingNonSphinx = isSendingSignal || isSendingNostr
        // Hidden while searching; `draft` is kept and the composer comes back with it.
        if (search == null) Composer(
            text = draft,
            onTextChange = { draft = it },
            members = mentionMembers,
            placeholder = if (isAgent) stringResource(R.string.conv_ask_peel) else stringResource(R.string.conv_message_to, title),
            replyTarget = replyTo?.let { target -> (if (target.fromMe) myAlias else senderAlias(target)) to MessageMarkup.plainText(previewContent(target)) },
            onCancelReply = { replyTo = null },
            onPickPhoto = { galleryLauncher.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly)) },
            onTakePhoto = {
                val file = java.io.File(context.cacheDir, "outgoing/camera-${System.currentTimeMillis()}.jpg")
                file.parentFile?.mkdirs()
                val uri = androidx.core.content.FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", file)
                cameraOutputUri = uri
                cameraLauncher.launch(uri)
            },
            onPickFile = { fileLauncher.launch(arrayOf("*/*")) },
            recorder = voiceRecorder,
            onPressRecord = { onPressRecord() },
            onReleaseRecord = { voiceRecorder.release() },
            onCancelRecord = { voiceRecorder.cancel() },
            sendingLabel = sendingLabel,
            onSendSats = { moneyAction = ChatMoneyAction.SEND }.takeIf { !isTribe && !isAgent && !isSendingNonSphinx },
            onRequestSats = { moneyAction = ChatMoneyAction.REQUEST }.takeIf { !isTribe && !isAgent && !isSendingNonSphinx },
            transportPill = if (com.sphinx.peel.engine.ProtocolPlugins.showsComposerTransportPill(enabledProtocols, contactLink)) ({
                val linked = contactLink?.linkedTransports.orEmpty().filter { it in enabledTransports }
                com.sphinx.peel.ui.components.ComposerTransportPill(
                    active = activeTransport,
                    isOverride = composerOverride != null,
                    onToggle = {
                        if (linked.size >= 2) {
                            val idx = linked.indexOf(activeTransport).coerceAtLeast(0)
                            composerOverride = linked[(idx + 1) % linked.size]
                        }
                    },
                )
            }) else null,
            editingBanner = editingSignalRow?.let {
                {
                    Row(
                        Modifier.fillMaxWidth().padding(bottom = 6.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(
                            "Editing Signal message",
                            style = MaterialTheme.typography.labelSmall,
                            fontWeight = FontWeight.SemiBold,
                            color = com.sphinx.peel.ui.components.SignalBrandBlue,
                            modifier = Modifier.weight(1f),
                        )
                        IconButton(onClick = { editingSignalRow = null; draft = "" }, modifier = Modifier.size(28.dp)) {
                            Icon(Icons.Filled.Close, contentDescription = "Cancel edit", tint = Theme.colors.secondaryText)
                        }
                    }
                }
            },
            tray = ({
                VideoChip(videoOutbox, Modifier.padding(bottom = 6.dp))
                PendingTray(pending, Modifier.padding(bottom = 6.dp), agent = isAgent)
            }),
            hasPending = pending.files.isNotEmpty() || videoOutbox.active,
            onSend = {
                val toSend = draft
                val editingTarget = editingSignalRow
                if (editingTarget != null) {
                    val trimmed = toSend.trim()
                    if (trimmed.isEmpty()) return@Composer
                    draft = ""
                    editingSignalRow = null
                    error = null
                    scope.launch {
                        try {
                            val se = signalEngine ?: throw IllegalStateException("Signal is not connected")
                            val ts = editingTarget.signalTimestamp ?: editingTarget.timestamp ?: throw IllegalStateException("Missing Signal timestamp")
                            se.editMessage(editingTarget.chat, ts, trimmed)
                            reload()
                        } catch (e: Exception) {
                            draft = toSend
                            editingSignalRow = editingTarget
                            error = e.message ?: "Could not edit Signal message"
                        }
                    }
                    return@Composer
                }
                if (isSendingSignal) {
                    val repliedTo = replyTo
                    val staged = pending.files.toList()
                    draft = ""
                    replyTo = null
                    error = null
                    newAfterIndex = null
                    scope.launch {
                        sendingLabel = if (staged.isNotEmpty()) context.str(R.string.conv_sending) else null
                        try {
                            val se = signalEngine ?: throw IllegalStateException("Signal is not connected")
                            val quote = repliedTo?.takeIf { it.transport == com.sphinx.peel.engine.MessageTransport.SIGNAL.raw }?.let {
                                com.sphinx.peel.engine.SignalQuote(
                                    id = it.signalTimestamp ?: it.timestamp,
                                    author = it.sender,
                                    text = previewContent(it).takeIf { t -> t.isNotBlank() },
                                )
                            }
                            val localFiles = withContext(Dispatchers.IO) {
                                staged.mapNotNull { item ->
                                    if (!item.file.exists()) return@mapNotNull null
                                    val bytes = item.file.readBytes()
                                    com.sphinx.peel.transport.core.LocalAttachment(
                                        bytes = bytes,
                                        mimeType = item.mediaType,
                                        filename = item.name,
                                    )
                                }
                            }
                            se.sendMessage(
                                chatId = targetSignalChat,
                                text = toSend.takeIf { it.isNotBlank() },
                                quote = quote,
                                localAttachments = localFiles,
                            )
                            staged.forEach { pending.remove(it) }
                            composerOverride = null
                            reload()
                        } catch (e: Exception) {
                            draft = toSend
                            if (replyTo == null) replyTo = repliedTo
                            error = e.message ?: context.str(R.string.conv_err_send)
                        } finally {
                            sendingLabel = null
                        }
                    }
                    return@Composer
                }
                if (isSendingNostr) {
                    val repliedTo = replyTo
                    val staged = pending.files.toList()
                    draft = ""
                    replyTo = null
                    error = null
                    newAfterIndex = null
                    scope.launch {
                        sendingLabel = if (staged.isNotEmpty()) context.str(R.string.conv_sending) else null
                        try {
                            val ne = nostrEngine ?: throw IllegalStateException("Nostr is not connected")
                            val replyEventId = repliedTo?.takeIf { it.transport == com.sphinx.peel.engine.MessageTransport.NOSTR.raw }?.nostrEventId
                            val localFiles = withContext(Dispatchers.IO) {
                                staged.mapNotNull { item ->
                                    if (!item.file.exists()) return@mapNotNull null
                                    val bytes = item.file.readBytes()
                                    com.sphinx.peel.transport.core.LocalAttachment(
                                        bytes = bytes,
                                        mimeType = item.mediaType,
                                        filename = item.name,
                                    )
                                }
                            }
                            ne.sendMessage(
                                chatId = targetNostrChat,
                                text = toSend.takeIf { it.isNotBlank() },
                                replyTo = replyEventId,
                                localAttachments = localFiles,
                            )
                            staged.forEach { pending.remove(it) }
                            composerOverride = null
                            reload()
                        } catch (e: Exception) {
                            draft = toSend
                            if (replyTo == null) replyTo = repliedTo
                            error = e.message ?: context.str(R.string.conv_err_send)
                        } finally {
                            sendingLabel = null
                        }
                    }
                    return@Composer
                }
                val replyUuid = replyTo?.uuid
                if (videoOutbox.active && pending.files.isEmpty()) {
                    val request = VideoOutbox.Queued(toSend, replyUuid, replyTo?.let { threadRoot(it) })
                    draft = ""
                    replyTo = null
                    error = null
                    newAfterIndex = null
                    videoOutbox.send(request)
                    return@Composer
                }
                if (pending.files.isNotEmpty()) {
                    val repliedTo = replyTo
                    val inThreadOfReply = replyTo?.let { threadRoot(it) }
                    draft = ""
                    replyTo = null
                    error = null
                    newAfterIndex = null
                    scope.launch {
                        sendingLabel = context.str(R.string.conv_sending)
                        try {
                            val outcome = pending.sendAll(engine, chat, toSend, isTribe, replyUuid, inThreadOfReply) { reload() }
                            if (!outcome.captionSent && !isAgent) {
                                // Staged photos failed: the text did not go either, so it stays in the box (photos stay staged).
                                draft = toSend
                                if (replyTo == null) replyTo = repliedTo
                            } else if (!outcome.captionSent) {
                                // A refused first file leaves the text on its own, as the Mac does (agent DM).
                                try {
                                    engine.sendMessage(chat, toSend, isTribe, replyUuid, inThreadOfReply)
                                } catch (e: Exception) {
                                    draft = toSend
                                    throw e
                                }
                            }
                            outcome.errors.firstOrNull()?.let { error = it }
                            reload()
                        } catch (e: Exception) {
                            error = e.message ?: context.str(R.string.conv_err_send)
                        } finally {
                            sendingLabel = null
                        }
                    }
                    return@Composer
                }
                // A reply always lands in a thread, the same thread its
                // own parent is already in (or starts a new one at the
                // parent, if it isn't in one yet) — PeelCore's `threadRoot`.
                val inThread = replyTo?.let { threadRoot(it) }
                draft = ""
                replyTo = null
                error = null
                // Sending reads the chat: "New messages" has done its job.
                newAfterIndex = null
                scope.launch {
                    try {
                        engine.sendMessage(chat, toSend, isTribe, replyUuid, inThread)
                        reload()
                    } catch (e: Exception) {
                        error = e.message ?: context.str(R.string.conv_err_send)
                    }
                }
            },
        )
        moneyAction?.let { action ->
            ChatMoneyDialog(
                action, engine, chat, title,
                onDismiss = { moneyAction = null },
                onDone = { moneyAction = null; scope.launch { reload() } },
            )
        }
    }
}

/// A thread (docs/design/iphone.md — `ThreadSheet.swift`): the root
/// message, then everything that replies to it, newest at the bottom,
/// and its own composer — always replying to the root, PeelCore's own
/// "a thread is flat" shape (a reply within a thread doesn't start a
/// nested one). The same shared `Composer` the main screen uses, so a
/// thread reply can carry a photo, a file or a voice message too — just
/// always addressed at the root, whatever `replyTo`/`inThread` a reply
/// from the main screen would otherwise carry.
@Composable
private fun ThreadScreen(
    engine: Engine,
    chat: String,
    isTribe: Boolean,
    isAgent: Boolean,
    myAlias: String,
    myPhotoUrl: String?,
    audioPlayer: AudioPlayer,
    chatName: String,
    threadRootUuid: String,
    messages: List<MessageRow>,
    onBack: () -> Unit,
    onSent: () -> Unit,
    onJoinCall: (CallLink) -> Unit,
    focusUuid: String? = null,
    onFocusConsumed: () -> Unit = {},
) {
    val highlight = remember(threadRootUuid) { MessageHighlight() }
    var draft by remember(threadRootUuid) { mutableStateOf("") }
    var error by remember(threadRootUuid) { mutableStateOf<String?>(null) }
    var sendingLabel by remember(threadRootUuid) { mutableStateOf<String?>(null) }
    var cameraOutputUri by remember(threadRootUuid) { mutableStateOf<android.net.Uri?>(null) }
    val scope = rememberCoroutineScope()
    val context = androidx.compose.ui.platform.LocalContext.current

    val mentionMembers = remember(messages, myAlias, myPhotoUrl, isTribe) { chatMentionMembers(messages, myAlias, myPhotoUrl, isTribe, null) }
    val root = messages.firstOrNull { it.uuid == threadRootUuid }
    val replies = remember(messages, threadRootUuid) {
        messages.filter { it.threadUuid == threadRootUuid }.sortedBy { it.timestamp ?: 0L }
    }

    // A reply sent from inside a thread always targets the thread's own
    // root (`replyTo = inThread = threadRootUuid`) — this screen keeps
    // every thread flat, no nesting (Phase 9's own "Decided"). Every
    // attach path here is otherwise the main composer's own
    // `sendImage`/`sendFile`/`sendVoice`, just always addressed at the
    // root instead of whatever `replyTo` the main screen's own reply
    // state happens to hold.
    // Pictures are staged until Send, as in the main composer (`PendingAttachments`); files and voice notes send on pick.
    val pending = remember(threadRootUuid) { PendingAttachments(context, agent = isAgent) }
    DisposableEffect(threadRootUuid) { onDispose { pending.clear() } }

    fun stagePictures(uris: List<android.net.Uri>) {
        scope.launch {
            error = null
            val room = StagedAttachments.room(pending.files.size)
            for (uri in uris.take(room)) {
                pending.addPicture(uri)?.let { error = it }
            }
            if (uris.size > room) error = context.str(R.string.dash_attach_too_many, StagedAttachments.MAX_PICTURES)
        }
    }

    val galleryLauncher = rememberLauncherForActivityResult(ActivityResultContracts.PickMultipleVisualMedia(StagedAttachments.MAX_PICTURES)) { uris ->
        if (uris.isNotEmpty()) stagePictures(uris)
    }
    val cameraLauncher = rememberLauncherForActivityResult(ActivityResultContracts.TakePicture()) { success ->
        val uri = cameraOutputUri
        if (success && uri != null) stagePictures(listOf(uri))
    }

    fun sendFile(uri: android.net.Uri) {
        scope.launch {
            sendingLabel = context.str(R.string.conv_sending_file)
            error = null
            try {
                // An oversized video is compressed first and sent when done (the thread has no early-send chip).
                val picked = withContext(Dispatchers.IO) { pickedFile(context, uri) }
                if (VideoCompression.isVideo(picked.mediaType) && VideoCompression.needsCompression(picked.size)) {
                    if (!engine.compressesVideos()) throw IllegalStateException(VideoCompression.TOO_LARGE)
                    val out = java.io.File(context.cacheDir, "outgoing/compressed-${System.currentTimeMillis()}.mp4")
                    try {
                        engine.transfer.compressing(0f)
                        VideoCompressor(context).compress(uri, out) { engine.transfer.compressing(it) }
                        engine.transfer.idle()
                        val bytes = withContext(Dispatchers.IO) { out.readBytes() }
                        val caption = draft
                        draft = ""
                        engine.sendFileAttachment(chat, bytes, picked.name, "video/mp4", caption, isTribe, replyTo = threadRootUuid, inThread = threadRootUuid)
                        onSent()
                    } catch (e: kotlinx.coroutines.CancellationException) {
                        engine.transfer.idle()
                        throw e
                    } catch (e: Exception) {
                        engine.transfer.failed(e.message ?: "Couldn't compress this video.")
                        throw e
                    } finally {
                        out.delete()
                    }
                    return@launch
                }
                val (bytes, pickedName, mediaType) = withContext(Dispatchers.Default) {
                    val resolver = context.contentResolver
                    val name = resolver.query(uri, null, null, null, null)?.use { cursor ->
                        val index = cursor.getColumnIndex(android.provider.OpenableColumns.DISPLAY_NAME)
                        if (index >= 0 && cursor.moveToFirst()) cursor.getString(index) else null
                    } ?: uri.lastPathSegment ?: "file"
                    val data = resolver.openInputStream(uri)?.use { it.readBytes() }
                        ?: throw IllegalStateException(context.str(R.string.conv_file_unreadable))
                    Triple(data, name, resolver.getType(uri))
                }
                val caption = draft
                draft = ""
                engine.sendFileAttachment(chat, bytes, pickedName, mediaType, caption, isTribe, replyTo = threadRootUuid, inThread = threadRootUuid)
                onSent()
            } catch (e: Exception) {
                error = e.message ?: context.str(R.string.conv_err_file)
            } finally {
                sendingLabel = null
            }
        }
    }

    val fileLauncher = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) sendFile(uri)
    }

    val voiceRecorder = remember(threadRootUuid) { VoiceRecorder() }
    DisposableEffect(threadRootUuid) { onDispose { voiceRecorder.cancel() } }

    fun sendVoice(wav: ByteArray) {
        scope.launch {
            sendingLabel = context.str(R.string.conv_sending_voice)
            error = null
            try {
                engine.sendVoiceMessage(chat, wav, isTribe, replyTo = threadRootUuid, inThread = threadRootUuid)
                onSent()
            } catch (e: Exception) {
                error = e.message ?: context.str(R.string.conv_err_voice)
            } finally {
                sendingLabel = null
            }
        }
    }

    fun startRecording() {
        voiceRecorder.start(scope) { wav -> if (wav != null) sendVoice(wav) }
    }

    val recordPermissionLauncher = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        if (granted) startRecording()
    }

    fun onPressRecord() {
        val granted = androidx.core.content.ContextCompat.checkSelfPermission(context, android.Manifest.permission.RECORD_AUDIO) ==
            android.content.pm.PackageManager.PERMISSION_GRANTED
        if (granted) startRecording() else recordPermissionLauncher.launch(android.Manifest.permission.RECORD_AUDIO)
    }

    // Boosts show and can be sent inside a thread too - a boostable
    // message doesn't stop being one just because it's shown here
    // rather than the main list.
    val boosts = remember(messages, myAlias, myPhotoUrl, isTribe) { boostSummaries(messages, myAlias, myPhotoUrl, isTribe) }

    fun sendBoost(target: MessageRow) {
        val targetUuid = target.uuid ?: return
        scope.launch {
            error = null
            try {
                engine.sendBoost(chat, targetUuid, isTribe)
                onSent()
            } catch (e: Exception) {
                error = e.message ?: context.str(R.string.conv_err_boost)
            }
        }
    }

    fun deleteMessage(target: MessageRow) {
        val targetUuid = target.uuid ?: return
        scope.launch {
            error = null
            try {
                engine.deleteMessage(chat, targetUuid, isTribe)
                onSent()
            } catch (e: Exception) {
                error = e.message ?: context.str(R.string.conv_err_delete)
            }
        }
    }

    Column(Modifier.fillMaxSize()) {
        Row(
            Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(Modifier.weight(1f)) {
                Text(stringResource(R.string.conv_thread), style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold, color = Theme.colors.text)
                Text("#$chatName", style = MaterialTheme.typography.labelSmall, color = Theme.colors.secondaryText, maxLines = 1)
            }
            IconButton(onClick = onBack) {
                Icon(Icons.Filled.Close, contentDescription = stringResource(R.string.conv_close), tint = Theme.colors.secondaryText)
            }
        }

        val listState = rememberLazyListState()
        var positioned by remember(threadRootUuid) { mutableStateOf(false) }
        var previousLast by remember(threadRootUuid) { mutableStateOf(-1) }
        LaunchedEffect(replies.size, MediaAspectCache.version) {
            val last = replies.size
            if (replies.isEmpty()) return@LaunchedEffect
            if (!positioned) {
                // A pending focus positions the list itself, below.
                if (focusUuid == null) {
                    listState.scrollToItem(last)
                    positioned = true
                }
            } else {
                val atBottom = (listState.layoutInfo.visibleItemsInfo.lastOrNull()?.index ?: -1) >= previousLast
                if (last > previousLast && (atBottom || replies[last - 1].fromMe)) {
                    listState.animateScrollToItem(last)
                } else if (last == previousLast && atBottom) {
                    listState.scrollToItem(last)
                }
            }
            previousLast = last
        }
        // The root is item 0, replies follow it.
        LaunchedEffect(focusUuid, messages.isNotEmpty()) {
            if (focusUuid == null || messages.isEmpty()) return@LaunchedEffect
            val index = if (focusUuid == threadRootUuid) 0 else replies.indexOfFirst { it.uuid == focusUuid }.let { if (it >= 0) it + 1 else -1 }
            if (index >= 0) {
                highlight.show(focusUuid)
                positioned = true
                listState.animateScrollToCenter(index)
                previousLast = replies.size
                onFocusConsumed()
                scope.launch { highlight.fade() }
            } else {
                listState.scrollToItem(replies.size)
                positioned = true
                previousLast = replies.size
                onFocusConsumed()
            }
        }
        KeepAtBottomOnKeyboard(listState, replies.size)
        LazyColumn(
            state = listState,
            modifier = Modifier.weight(1f).alpha(if (positioned) 1f else 0f),
            contentPadding = PaddingValues(vertical = 8.dp),
        ) {
            if (root != null) {
                item(key = "root") {
                    val rootBoosts = root.uuid?.let { boosts[it] }
                    // `threadSummary` here is only ever read by `canDelete`
                    // for its own `replyCount` — a real one (participant
                    // avatars, "N replies" text) would be this root's own
                    // collapsed row in the *main* list, not itself, inside
                    // the thread sheet that's already open because of it.
                    MessageRowView(
                        row = root, startsRun = true, endsRun = replies.firstOrNull()?.let { runSenderKey(root) != runSenderKey(it) } ?: true, isAgent = isAgent, isTribe = isTribe, myAlias = myAlias, myPhotoUrl = myPhotoUrl,
                        replyUuid = null, parent = null, engine = engine, audioPlayer = audioPlayer,
                        boosts = rootBoosts, threadSummary = null, deleteReplyCount = replies.size,
                        onOpenThread = {}, onReply = {},
                        onBoost = { sendBoost(root) }.takeIf { canBoost(root, rootBoosts) },
                        onJoinCall = onJoinCall,
                        onDelete = { deleteMessage(root) },
                        highlight = highlight.alphaFor(root.uuid),
                    )
                    HorizontalDivider(color = Theme.colors.divider, modifier = Modifier.padding(vertical = 8.dp, horizontal = 16.dp))
                }
            } else {
                item(key = "root-missing") {
                    Text(
                        stringResource(R.string.conv_original_unavailable),
                        style = MaterialTheme.typography.bodyMedium,
                        color = Theme.colors.secondaryText,
                        modifier = Modifier.padding(vertical = 8.dp, horizontal = 16.dp),
                    )
                }
            }
            itemsIndexed(replies, key = { _, row -> row.id.takeIf { it != 0L } ?: (row.uuid ?: row.hashCode()) }) { index, row ->
                val previous = replies.getOrNull(index - 1) ?: root
                val startsRun = previous == null || runSenderKey(previous) != runSenderKey(row)
                val next = replies.getOrNull(index + 1)
                val endsRun = next == null || runSenderKey(row) != runSenderKey(next)
                val rowBoosts = row.uuid?.let { boosts[it] }
                MessageRowView(
                    row = row, startsRun = startsRun, endsRun = endsRun, isAgent = isAgent, isTribe = isTribe, myAlias = myAlias, myPhotoUrl = myPhotoUrl,
                    replyUuid = null, parent = null, engine = engine, audioPlayer = audioPlayer,
                    boosts = rowBoosts, threadSummary = null, onOpenThread = {}, onReply = {},
                    onBoost = { sendBoost(row) }.takeIf { canBoost(row, rowBoosts) },
                    onJoinCall = onJoinCall,
                    onDelete = { deleteMessage(row) },
                    highlight = highlight.alphaFor(row.uuid),
                )
            }
        }

        error?.let {
            Text(
                it,
                style = MaterialTheme.typography.bodySmall,
                color = Theme.colors.destructive,
                modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 4.dp),
            )
        }

        Composer(
            text = draft,
            onTextChange = { draft = it },
            members = mentionMembers,
            placeholder = stringResource(R.string.conv_reply),
            replyTarget = null,
            onCancelReply = {},
            onPickPhoto = { galleryLauncher.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly)) },
            onTakePhoto = {
                val file = java.io.File(context.cacheDir, "outgoing/camera-${System.currentTimeMillis()}.jpg")
                file.parentFile?.mkdirs()
                val uri = androidx.core.content.FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", file)
                cameraOutputUri = uri
                cameraLauncher.launch(uri)
            },
            onPickFile = { fileLauncher.launch(arrayOf("*/*")) },
            recorder = voiceRecorder,
            onPressRecord = { onPressRecord() },
            onReleaseRecord = { voiceRecorder.release() },
            onCancelRecord = { voiceRecorder.cancel() },
            sendingLabel = sendingLabel,
            tray = ({ PendingTray(pending, Modifier.padding(bottom = 6.dp), agent = isAgent) }),
            hasPending = pending.files.isNotEmpty(),
            onSend = {
                val toSend = draft
                draft = ""
                error = null
                if (pending.files.isNotEmpty()) {
                    scope.launch {
                        sendingLabel = context.str(R.string.conv_sending)
                        try {
                            val outcome = pending.sendAll(engine, chat, toSend, isTribe, threadRootUuid, threadRootUuid) { onSent() }
                            if (!outcome.captionSent) draft = toSend
                            outcome.errors.firstOrNull()?.let { error = it }
                            onSent()
                        } catch (e: Exception) {
                            draft = toSend
                            error = e.message ?: context.str(R.string.conv_err_send)
                        } finally {
                            sendingLabel = null
                        }
                    }
                    return@Composer
                }
                scope.launch {
                    try {
                        engine.sendMessage(chat, toSend, isTribe, replyTo = threadRootUuid, inThread = threadRootUuid)
                        onSent()
                    } catch (e: Exception) {
                        error = e.message ?: context.str(R.string.conv_err_send)
                    }
                }
            },
        )
    }
}

/// What separates one run of messages from the next: the account itself
/// for anything `fromMe` (one voice, whoever is actually signed in), or
/// the member's own alias for a tribe's other messages — the chat's own
/// pubkey is shared by every member there, so it cannot tell them apart
/// (`Engine.contactHint`'s own comment on why).
private fun runSenderKey(row: MessageRow): String {
    if (row.fromMe) return "me"
    val sender = row.sender?.let { runCatching { JSONObject(it) }.getOrNull() }
    return sender?.optString("alias")?.takeIf { it.isNotEmpty() } ?: row.chat
}

private fun senderJson(row: MessageRow): JSONObject? = row.sender?.let { runCatching { JSONObject(it) }.getOrNull() }

private fun senderAlias(row: MessageRow): String = senderJson(row)?.optString("alias")?.takeIf { it.isNotEmpty() } ?: "Someone"

/// A row's name, photo and avatar-colour key, one place instead of
/// derived at each of its call sites (`MessageRowView`'s own rendering,
/// a thread summary's participant avatars). A tribe member's hue is
/// keyed on their alias, never their pubkey — PeelCore's own
/// `PersonHue.colourKey` ignores pubkey for a tribe member on purpose
/// (`Sender.init(member:)`), because a tribe's forwarded messages often
/// carry the tribe's own shared pubkey as `sender.pubkey`, not the
/// member's — keying on it here would make two different members land
/// on the same colour.
internal fun senderDisplay(row: MessageRow, myAlias: String, myPhotoUrl: String?, isTribe: Boolean): Triple<String, String?, String> {
    val sender = senderJson(row)
    val name = if (row.fromMe) myAlias else senderAlias(row)
    val photoUrl = if (row.fromMe) myPhotoUrl else sender?.optString("photo_url")?.takeIf { it.isNotEmpty() }
    val hueKey = if (isTribe && !row.fromMe) name else (sender?.optString("pubkey")?.takeIf { it.isNotEmpty() } ?: row.chat)
    return Triple(name, photoUrl, hueKey)
}

/// A message's own text, from `body`'s `content` field — the same body
/// `Engine.sendMessage` writes, and the one `mapMessage` stores as is.
internal fun previewContent(row: MessageRow): String =
    row.body?.let { runCatching { JSONObject(it).optString("content") }.getOrNull() }.orEmpty()

/// Whether `row` counts toward a thread at all — PeelCore's own
/// `threadMessage` SQL filter (`type IN contentSQL AND noWords = 0`),
/// used for both the 2+-threshold check and the list of replies a
/// thread actually shows. A control message or payment carrying a
/// `threadUuid` (not something this port's own send paths produce, but
/// reachable from any other Sphinx client sharing the chat) shouldn't
/// count toward whether something is a thread at all, show up inside
/// the open thread sheet, or be a candidate for the "N replies" row's
/// participant avatars — same content-type check `canBoost` already
/// uses, plus a text reply must actually have words (an attachment
/// always counts, caption or not).
private fun isThreadContent(row: MessageRow): Boolean {
    if (row.deleted || (row.type != 0 && row.type != ATTACHMENT_MESSAGE_TYPE)) return false
    return row.type == ATTACHMENT_MESSAGE_TYPE || previewContent(row).isNotBlank()
}

/// How far (in dp) a finger may slide left or up from where the mic
/// was pressed before releasing cancels — PeelCore's own
/// `VoiceMessage.cancelDistance` (80 points).
private const val VOICE_CANCEL_DISTANCE_DP = 80

/// Money messages that are bookkeeping, not a row: the type-3 note a payer's
/// app sends once a request is paid (it flips the request to Paid), and the
/// paid-attachment purchase messages (7, 8, 9: not supported here,
/// `docs/money-parity.md`). PeelCore's `shownInChats` leaves them out too.
/// Also the protocol messages no one wrote, which PeelCore's `shownInChats`
/// leaves out as well: the key exchange (10, 11: the first message from
/// someone who used an invite arrives with no content), a contact record
/// for this account's other devices (33), and a tribes server's own words
/// (35 to 38).
private val HIDDEN_MONEY_TYPES = setOf(3, 7, 8, 9, 10, 11, 33, 35, 36, 37, 38)

/// One distinct boost sender, as `senderDisplay` describes them.
internal data class BoostSender(val name: String, val photoUrl: String?, val hueKey: String)

internal data class BoostSummary(val count: Int, val totalMsat: Long, val boostedByMe: Boolean, val senders: List<BoostSender> = emptyList(), val boosts: List<BoostEntry> = emptyList())

/// One boost, for the "Boosts" popup: who sent it and how much (msat).
internal data class BoostEntry(val sender: BoostSender, val amountMsat: Long)

/// "<total> sats from N boosts" — the popup's summary line.
internal fun boostSummaryLine(summary: BoostSummary): String =
    "%,d sats from %d %s".format(java.util.Locale.US, summary.totalMsat / 1000, summary.count, if (summary.count == 1) "boost" else "boosts")

/// Every boost in `messages`, summed per message it boosts — PeelCore's
/// `BoostSummary`, trimmed: no pending/unsettled/failed tracking — a
/// boost is a single send-or-fail message, same as a text send, not
/// something with its own multi-step delivery state to track.
///
/// `senders` lists each distinct booster (by `hueKey`/name), first-seen
/// order, for the avatars at the chip's right end.
internal fun boostSummaries(messages: List<MessageRow>, myAlias: String, myPhotoUrl: String?, isTribe: Boolean): Map<String, BoostSummary> {
    val byTarget = mutableMapOf<String, MutableList<MessageRow>>()
    for (row in messages) {
        if (row.type != BOOST_MESSAGE_TYPE) continue
        val target = row.replyUuid ?: continue
        byTarget.getOrPut(target) { mutableListOf() }.add(row)
    }
    return byTarget.mapValues { (_, unsorted) ->
        val boosts = unsorted.sortedBy { it.timestamp } // oldest first (stable)
        BoostSummary(count = boosts.size, totalMsat = boosts.sumOf { it.msat ?: declaredAmountMsat(it.body) ?: 0L }, boostedByMe = boosts.any { it.fromMe },
            senders = boosts
                .map { senderDisplay(it, myAlias, myPhotoUrl, isTribe).let { (name, photoUrl, hueKey) -> BoostSender(name, photoUrl, hueKey) } }
                .distinctBy { it.hueKey to it.name },
            boosts = boosts.map {
                val (name, photoUrl, hueKey) = senderDisplay(it, myAlias, myPhotoUrl, isTribe)
                BoostEntry(BoostSender(name, photoUrl, hueKey), it.msat ?: declaredAmountMsat(it.body) ?: 0L)
            },
        )
    }
}

/// Someone else's content message, not yet boosted by this account —
/// PeelCore's own `Message.isBoostable`/`ChatRow.canBoost`, trimmed:
/// no `deleted` flag to check (this port tracks none, Phase 9's own
/// "Open"), and no call-link exclusion (this port has no calls at all
/// yet to produce one).
private fun canBoost(row: MessageRow, boosts: BoostSummary?): Boolean =
    !row.fromMe && !row.deleted && row.uuid != null && (row.type == 0 || row.type == ATTACHMENT_MESSAGE_TYPE) &&
        boosts?.boostedByMe != true

/// Whether Delete is offered — PeelCore's own `Message.isDeletable`
/// (`(fromMe || ownsTribe) && isLinkable(inTribe:) && threadCount < 2`),
/// trimmed: no `ownsTribe` bypass (this port tracks no tribe roles/
/// membership at all yet, so a tribe owner deleting someone else's
/// message doesn't work here — `docs/phases/14-message-menu.md`'s own
/// "Open"). `isLinkable`'s own delivery check: an undelivered send of
/// your own can't be deleted either (nothing has reached anyone else to
/// delete yet — Retry or just let it go, not this). `replyCount` is the
/// caller's own job to get right: the main list's own `threadSummaries`
/// map for a row shown there, `ThreadScreen`'s own `replies.size` for
/// the root row shown *inside* the thread it starts (whose own
/// `threadSummary` there is always null — that's the "N replies" chip
/// for the main list's collapsed row, not something to show a second
/// time on the very screen those replies are already listed on).
private fun canDelete(row: MessageRow, replyCount: Int): Boolean {
    if (!row.fromMe) return false
    if (row.deleted || row.uuid == null || (row.type != 0 && row.type != ATTACHMENT_MESSAGE_TYPE)) return false
    if (row.status == "PENDING" || row.status == "FAILED") return false
    return replyCount < 2
}

/// The people in this chat who can be `@mentioned`: everyone whose message
/// carries a sender here (this port keeps no tribe member table), plus the
/// DM `peer` when known. Never the account itself.
private fun chatMentionMembers(
    messages: List<MessageRow>,
    myAlias: String,
    myPhotoUrl: String?,
    isTribe: Boolean,
    peer: MentionMember?,
): List<MentionMember> {
    val byName = linkedMapOf<String, MentionMember>()
    peer?.let { byName[it.name] = it }
    for (row in messages) {
        if (row.fromMe || senderJson(row) == null) continue
        val (name, photoUrl, hueKey) = senderDisplay(row, myAlias, myPhotoUrl, isTribe)
        if (name == "Someone" || name == myAlias) continue
        val existing = byName[name]
        if (existing == null || (existing.photoUrl == null && photoUrl != null)) byName[name] = MentionMember(name, photoUrl, hueKey)
    }
    return byName.values.toList()
}

/// The thread a reply to `row` belongs in — PeelCore's own `threadRoot`
/// (`threadUuid ?? replyUuid ?? uuid`): a message already in a thread
/// keeps it going; one that's itself a plain reply starts a thread at
/// what it replies to; anything else starts a thread at itself. This is
/// why *every* reply ends up collapsed behind "N replies" once there's
/// a second one — not a separate "make this a thread" action, the same
/// way PeelCore's own `links(replyTo:inThread:in:)` works it out.
private fun threadRoot(row: MessageRow): String = row.threadUuid ?: row.replyUuid ?: row.uuid ?: ""

/// One of up to three people shown as a small overlapping avatar on a
/// thread's "N replies" row — PeelCore's own `ThreadSummary`'s
/// participant avatars.
private data class ThreadParticipant(val name: String, val photoUrl: String?, val hueKey: String)

private data class ThreadLastReply(val senderName: String, val hueKey: String, val text: String)

private data class ThreadSummaryData(
    val replyCount: Int,
    val lastTimestamp: Long?,
    val participants: List<ThreadParticipant>,
    val lastReply: ThreadLastReply? = null,
)

/// Every REAL thread among `messages` (2+ messages), by its root's uuid
/// — PeelCore's own `ThreadSummary`, trimmed: no unread count (Phase
/// 6's own read-state doesn't distinguish a thread's messages from the
/// chat's). A single reply isn't a thread yet — PeelCore's own
/// `threadsSQL` only builds a summary from `HAVING COUNT(*) >= 2`; one
/// reply alone still renders as an ordinary reply, not a collapsed "1
/// reply" row. Call only for a tribe: a DM's timeline never collapses
/// at all (PeelCore's `timeline(in:)` builds this dictionary `if
/// isTribe` only), so callers pass an empty map for a DM instead of
/// calling this — which is also why `senderDisplay` is always called
/// with `isTribe = true` here, never `false`.
private fun threadSummaries(messages: List<MessageRow>, myAlias: String, myPhotoUrl: String?, attachmentLabel: String): Map<String, ThreadSummaryData> {
    val byRoot = mutableMapOf<String, MutableList<MessageRow>>()
    for (row in messages) {
        val root = row.threadUuid ?: continue
        if (!isThreadContent(row)) continue
        byRoot.getOrPut(root) { mutableListOf() }.add(row)
    }
    return byRoot.filterValues { it.size >= 2 }.mapValues { (_, replies) ->
        // Newest repliers first, each person once — PeelCore's own
        // avatar row shows who's *recently* replied, not whoever
        // replied first.
        val participants = mutableListOf<ThreadParticipant>()
        val seen = mutableSetOf<String>()
        for (row in replies.sortedByDescending { it.timestamp ?: 0L }) {
            val (name, photoUrl, hueKey) = senderDisplay(row, myAlias, myPhotoUrl, isTribe = true)
            if (seen.add(if (row.fromMe) "me" else hueKey)) {
                participants.add(ThreadParticipant(name, photoUrl, hueKey))
                if (participants.size == 3) break
            }
        }
        val last = replies.maxByOrNull { it.timestamp ?: 0L }
        val lastReply = last?.let {
            val (name, _, hueKey) = senderDisplay(it, myAlias, myPhotoUrl, isTribe = true)
            val text = MessageMarkup.plainText(previewContent(it)).ifBlank { if (it.type == ATTACHMENT_MESSAGE_TYPE) attachmentLabel else "" }
            ThreadLastReply(name, hueKey, text)
        }
        ThreadSummaryData(
            lastReply = lastReply,
            replyCount = replies.size,
            lastTimestamp = replies.mapNotNull { it.timestamp }.maxOrNull(),
            participants = participants,
        )
    }
}

/// Where a row sits once threads are collapsed — its own timestamp,
/// unless it's a thread's root and that thread's latest reply is newer,
/// in which case the root is sorted as if it happened then. Mirrors
/// PeelCore's `ChatRow.rows`, which overwrites the collapsed row's
/// `date` with the thread's newest surviving message's date rather than
/// the root's own.
private fun rowSortKey(row: MessageRow, threads: Map<String, ThreadSummaryData>): Long {
    val own = row.timestamp ?: 0L
    val latestReply = row.uuid?.let { threads[it]?.lastTimestamp } ?: return own
    return maxOf(own, latestReply)
}

@Composable
private fun MessageRowView(
    row: MessageRow,
    startsRun: Boolean,
    endsRun: Boolean,
    isAgent: Boolean,
    isTribe: Boolean,
    myAlias: String,
    myPhotoUrl: String?,
    replyUuid: String?,
    parent: MessageRow?,
    engine: Engine,
    audioPlayer: AudioPlayer,
    boosts: BoostSummary?,
    threadSummary: ThreadSummaryData?,
    onOpenThread: () -> Unit,
    onReply: () -> Unit,
    onBoost: (() -> Unit)? = null,
    onJoinCall: (CallLink) -> Unit = {},
    onDelete: (() -> Unit)? = null,
    onSignalReact: ((String) -> Unit)? = null,
    onSignalEdit: (() -> Unit)? = null,
    onSignalDownloadAttachment: ((com.sphinx.peel.engine.SignalAttachmentRef) -> Unit)? = null,
    /// Pin / Unpin in a tribe this account owns; `pinned` is whether this row is the pinned one.
    pinned: Boolean = false,
    onPin: (() -> Unit)? = null,
    onMoneyError: (String) -> Unit = {},
    deleteReplyCount: Int = threadSummary?.replyCount ?: 0,
    /// Alpha of the focus flash drawn behind the row; 0 for none.
    highlight: Float = 0f,
) {
    val (name, photoUrl, hueKey) = senderDisplay(row, myAlias, myPhotoUrl, isTribe)
    val content = previewContent(row)
    // A call message (type 32), or - the Mac app's own convention, no
    // `call::` wrapper there - plain text that is only a call link.
    // `content` is already `previewContent`'s own unwrapped "content"
    // field, exactly what `CallLink.inMessage` expects.
    val callLink = remember(content, row.type) {
        engine.callServer()?.let { CallLink.inMessage(content, isCallType = row.type == CALL_MESSAGE_TYPE, server = it) }
    }
    val tribeCard = remember(content, callLink, row.deleted) {
        if (callLink == null && !row.deleted) com.sphinx.peel.engine.TribeLinks.card(content) else null
    }
    val shownContent = tribeCard?.text ?: content
    // The device's own 12/24-hour setting, not a hardcoded format -
    // PeelCore's `Formatting.time` honors `Date.FormatStyle`'s locale
    // the same way; `SimpleDateFormat("HH:mm", ...)` ignored it outright.
    val timeContext = androidx.compose.ui.platform.LocalContext.current
    val time = row.timestamp?.let { android.text.format.DateFormat.getTimeFormat(timeContext).format(it) }
    val sendNow by rememberSendClock(row)
    var menuOpen by remember { mutableStateOf(false) }
    val clipboardContext = androidx.compose.ui.platform.LocalContext.current

    Box {
        Row(
            Modifier
                .fillMaxWidth()
                .then(if (highlight > 0f) Modifier.background(Theme.colors.accent.copy(alpha = highlight)) else Modifier)
                .background(if (row.fromMe) Theme.colors.accent.copy(alpha = 0.07f) else androidx.compose.ui.graphics.Color.Transparent)
                .combinedClickable(onClick = {}, onLongClick = { if (row.uuid != null && !row.deleted) menuOpen = true })
                .padding(horizontal = 16.dp)
                .padding(top = if (startsRun) 8.dp else 1.dp, bottom = if (endsRun) 2.dp else 7.dp),
        ) {
        Box(Modifier.width(32.dp)) {
            if (startsRun) {
                if (isAgent && row.fromMe.not()) {
                    PeelLogo(size = 32.dp)
                } else {
                    Avatar(name = name, url = photoUrl, size = 32.dp, hue = PersonHue.of(hueKey), shape = AvatarShape.CIRCLE)
                }
            }
        }
        Spacer(Modifier.width(10.dp))
        Column(Modifier.weight(1f)) {
            if (startsRun) {
                Row(verticalAlignment = Alignment.Bottom) {
                    Text(
                        name,
                        style = MaterialTheme.typography.labelMedium,
                        fontWeight = FontWeight.SemiBold,
                        color = PersonHue.of(hueKey).fill,
                        maxLines = 1,
                    )
                    if (time != null) {
                        Spacer(Modifier.width(6.dp))
                        // Time and bolt share a centred row so the bolt sits on the text's middle.
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Text(time, style = MaterialTheme.typography.labelSmall, color = Theme.colors.secondaryText)
                            if (row.fromMe && row.status == "DELIVERED" && row.transport == com.sphinx.peel.engine.MessageTransport.SPHINX.raw) {
                                Spacer(Modifier.width(2.dp))
                                Icon(
                                    Icons.Filled.Bolt,
                                    contentDescription = stringResource(R.string.conv_delivered),
                                    tint = Theme.colors.confirmed,
                                    modifier = Modifier.size(14.dp),
                                )
                            }
                            if (row.transport == com.sphinx.peel.engine.MessageTransport.SIGNAL.raw) {
                                Spacer(Modifier.width(6.dp))
                                com.sphinx.peel.ui.components.SignalMessageBadge()
                            } else if (row.transport == com.sphinx.peel.engine.MessageTransport.NOSTR.raw) {
                                Spacer(Modifier.width(6.dp))
                                com.sphinx.peel.ui.components.NostrMessageBadge()
                            }
                        }
                    }
                }
            }
            val isSignalMessage = row.transport == com.sphinx.peel.engine.MessageTransport.SIGNAL.raw
            val isNostrMessage = row.transport == com.sphinx.peel.engine.MessageTransport.NOSTR.raw
            val signalQuote = remember(row.body, isSignalMessage) {
                if (!isSignalMessage || row.body.isNullOrBlank()) null
                else runCatching { org.json.JSONObject(row.body).optJSONObject("signalQuote")?.let(com.sphinx.peel.engine.SignalQuote::fromJson) }.getOrNull()
            }
            val signalSticker = remember(row.stickerJson, isSignalMessage) {
                if (!isSignalMessage) null else com.sphinx.peel.engine.SignalSticker.decode(row.stickerJson)
            }
            val nostrCustomEmojis = remember(row.stickerJson, isNostrMessage) {
                if (!isNostrMessage) emptyList() else com.sphinx.peel.engine.NostrCustomEmoji.decodeList(row.stickerJson)
            }
            val transportAttachments = remember(row.signalAttachmentsJson, isSignalMessage, isNostrMessage) {
                if (!isSignalMessage && !isNostrMessage) emptyList() else com.sphinx.peel.engine.SignalAttachmentRef.decodeList(row.signalAttachmentsJson)
            }
            val transportReactions = remember(row.reactionsJson, isSignalMessage, isNostrMessage) {
                if (!isSignalMessage && !isNostrMessage) emptyList() else com.sphinx.peel.engine.SignalReaction.decodeList(row.reactionsJson)
            }
            if (signalQuote != null) {
                Spacer(Modifier.height(2.dp))
                com.sphinx.peel.ui.components.SignalQuotePreview(signalQuote)
                Spacer(Modifier.height(2.dp))
            } else if (replyUuid != null) {
                Spacer(Modifier.height(2.dp))
                QuoteBox(parent = parent, myAlias = myAlias)
                Spacer(Modifier.height(2.dp))
            }
            if (row.deleted) {
                Text(
                    stringResource(R.string.conv_message_deleted),
                    style = MaterialTheme.typography.bodyMedium.copy(fontStyle = androidx.compose.ui.text.font.FontStyle.Italic),
                    color = Theme.colors.secondaryText,
                )
            } else if (isSignalMessage || isNostrMessage) {
                if (signalSticker != null) {
                    com.sphinx.peel.ui.components.SignalStickerCard(signalSticker)
                    if (content.isNotEmpty()) Spacer(Modifier.height(4.dp))
                }
                for (att in transportAttachments) {
                    com.sphinx.peel.ui.components.SignalAttachmentCard(
                        attachment = att,
                        accentColor = if (isNostrMessage) com.sphinx.peel.ui.components.NostrBrandPurple else com.sphinx.peel.ui.components.SignalBrandBlue,
                        onDownload = onSignalDownloadAttachment?.let { dl -> { dl(att) } },
                    )
                    Spacer(Modifier.height(4.dp))
                }
                if (nostrCustomEmojis.isNotEmpty()) {
                    com.sphinx.peel.ui.components.NostrCustomEmojiBar(nostrCustomEmojis)
                    if (content.isNotEmpty()) Spacer(Modifier.height(4.dp))
                }
            } else if (row.type == ATTACHMENT_MESSAGE_TYPE) {
                AttachmentView(row, engine, audioPlayer)
                if (content.isNotEmpty()) Spacer(Modifier.height(4.dp))
            }
            if (!row.deleted && row.type == DIRECT_PAYMENT_MESSAGE_TYPE) {
                PaymentMessage(row, name)
            } else if (!row.deleted && row.type == INVOICE_MESSAGE_TYPE) {
                RequestMessage(row, name, engine, engine.storage, onError = onMoneyError)
            } else if (!row.deleted && callLink != null) {
                CallBlock(callLink, engine, row.timestamp, onJoinCall)
            } else if (!row.deleted && (shownContent.isNotEmpty() || (tribeCard == null && row.type != ATTACHMENT_MESSAGE_TYPE))) {
                // Markdown as the iOS app reads it; an @mention of this
                // account (or @all) lights up. None in the agent chat.
                val mentionAliases = remember(myAlias, isAgent) {
                    if (isAgent) emptySet() else com.sphinx.peel.engine.Mentions.ownAliases(myAlias)
                }
                com.sphinx.peel.ui.components.MessageText(
                    shownContent,
                    myAliases = mentionAliases,
                    modifier = Modifier.alpha(if (SendRetry.isSending(row, sendNow)) 0.6f else 1f),
                )
            }
            if (!row.deleted && tribeCard != null) {
                com.sphinx.peel.ui.tribes.TribeLinkCard(
                    card = tribeCard,
                    engine = engine,
                    modifier = Modifier.padding(top = if (shownContent.isNotEmpty()) 6.dp else 0.dp),
                )
            }
            // What an agent's reply points to (the agent's DM: `metadata.peel.artifacts`), or what a member's post points to from
            // strut's own entries (a tribe: `metadata.strut`, Jamie's deliverables from a box, an app asking first): one quiet line each.
            // Whoever sent it wrote it: never yours, never a deleted message.
            if (!row.fromMe && !row.deleted && row.type == TEXT_MESSAGE_TYPE && (isAgent || isTribe)) {
                val artifacts = remember(row.body, isAgent, isTribe) {
                    if (isAgent) AgentMessages.artifacts(row.body) else AgentMessages.strutArtifacts(row.body)
                }
                if (artifacts.isNotEmpty()) AgentArtifactLines(artifacts, Modifier.padding(top = 2.dp), inTribe = !isAgent)
            }
            // A linked box's Jamie's proposals, as cards under its post (docs/phases/61-box-proposal-cards.md): filled from the box and
            // decided there by the person its turn ran as. Only someone else's text post in a tribe.
            if (isTribe && !row.fromMe && !row.deleted && row.type == TEXT_MESSAGE_TYPE) {
                com.sphinx.peel.ui.dashboard.BoxProposalCards(row, Modifier.padding(top = 4.dp))
            }
            // Failed, or pending past the 30 s confirmation timeout and
            // unable to have paid: Retry and Discard (`SendRetry`).
            if (row.fromMe && !row.deleted && (row.status == "FAILED" || SendRetry.isRetryable(row, sendNow))) {
                UndeliveredLine(row, engine, sendNow)
            }
            if (!row.deleted && row.editedAt != null) {
                Text(
                    "(edited)",
                    style = MaterialTheme.typography.labelSmall,
                    color = Theme.colors.secondaryText,
                )
            }
            if (!row.deleted && transportReactions.isNotEmpty()) {
                Spacer(Modifier.height(4.dp))
                com.sphinx.peel.ui.components.SignalReactionsBar(
                    reactions = transportReactions,
                    onToggle = onSignalReact,
                )
            }
            if (boosts != null && boosts.count > 0) {
                Spacer(Modifier.height(2.dp))
                BoostChip(boosts)
            }
            if (threadSummary != null) {
                Spacer(Modifier.height(2.dp))
                ThreadSummaryRow(threadSummary, onClick = onOpenThread)
            }
        }
        }
        // Long-press: Reply, Boost (someone else's content message this
        // account hasn't boosted yet), Copy, Copy link, Delete (your own
        // deletable content) — PeelCore's own `MessageMenu`. Opens only
        // for a content row with a uuid at all (the `combinedClickable`
        // above), so nothing here needs to re-check that.
        val linkToCopy = callLink?.url ?: MessageMarkup.firstLink(content)
        DropdownMenu(expanded = menuOpen, onDismissRequest = { menuOpen = false }) {
            if (onSignalReact != null) {
                com.sphinx.peel.ui.components.SignalQuickReactionsRow(
                    onSelect = { emoji -> menuOpen = false; onSignalReact(emoji) },
                )
            }
            DropdownMenuItem(text = { Text(stringResource(R.string.conv_reply)) }, onClick = { menuOpen = false; onReply() })
            if (onSignalEdit != null) {
                DropdownMenuItem(text = { Text("Edit") }, onClick = { menuOpen = false; onSignalEdit() })
            }
            if (onBoost != null) {
                // Just "Boost", not "Boost N sats" — the user's own
                // choice, unlike PeelCore's own menu
                // (`model.quickBoostLabel`), which does name the amount.
                DropdownMenuItem(text = { Text(stringResource(R.string.conv_boost)) }, onClick = { menuOpen = false; onBoost() })
            }
            if (content.isNotBlank()) {
                DropdownMenuItem(
                    text = { Text(stringResource(R.string.conv_copy)) },
                    onClick = { menuOpen = false; com.sphinx.peel.ClipboardUtil.copySensitive(clipboardContext, "message", content) },
                )
            }
            if (linkToCopy != null) {
                DropdownMenuItem(
                    text = { Text(stringResource(R.string.conv_copy_link)) },
                    onClick = { menuOpen = false; com.sphinx.peel.ClipboardUtil.copySensitive(clipboardContext, "link", linkToCopy) },
                )
            }
            if (onPin != null) {
                DropdownMenuItem(text = { Text(if (pinned) stringResource(R.string.conv_unpin) else stringResource(R.string.conv_pin)) }, onClick = { menuOpen = false; onPin() })
            }
            if (onDelete != null && canDelete(row, deleteReplyCount)) {
                DropdownMenuItem(
                    text = { Text(stringResource(R.string.conv_delete), color = Theme.colors.destructive) },
                    onClick = { menuOpen = false; onDelete() },
                )
            }
        }
    }
}

/// A call message: the call card's words, and Join through CallScreen —
/// PeelCore's own `CallBlock`, trimmed: no "Open" in place of "Join" (this
/// screen is fully replaced by CallScreen while you're on a call, so its
/// own call card is never visible to ask that of in the first place — see
/// `CallScreen`'s own doc comment on why there's no persistent background
/// call yet to need that distinction for). The live participant count is
/// new here, not something PeelCore's own card shows inline — a
/// reasonable use for presence given there's no sidebar indicator or call
/// banner to spend it on yet.
@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun CallBlock(link: CallLink, engine: Engine, timestamp: Long?, onJoinCall: (CallLink) -> Unit) {
    // PeelCore's `CallLink.isRecent`: a call message older than 12 hours is
    // history, not a way in — it stays a card, without Join.
    val recent = CallLink.isRecent(timestamp)
    var presence by remember(link.room) { mutableStateOf<CallPresence>(CallPresence.Unknown) }
    LaunchedEffect(link.room, recent) {
        if (recent) engine.callPresence(link).collect { presence = it }
    }
    val people = if (recent) presence.people().orEmpty() else emptyList()
    val showParticipantsDescription = stringResource(R.string.conv_on_call_show, people.size)
    var showParticipants by remember(link.room) { mutableStateOf(false) }
    if (showParticipants && people.isNotEmpty()) {
        ModalBottomSheet(
            onDismissRequest = { showParticipants = false },
            sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
        ) {
            Text(
                stringResource(R.string.conv_on_call, people.size),
                style = MaterialTheme.typography.titleMedium,
                color = Theme.colors.text,
                modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
            )
            LazyColumn(contentPadding = PaddingValues(horizontal = 16.dp, vertical = 8.dp)) {
                items(people.size) { i ->
                    val person = people[i]
                    val name = person.nickname.ifEmpty { stringResource(R.string.conv_guest) }
                    Row(
                        Modifier.fillMaxWidth().padding(vertical = 6.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Avatar(name = name, url = person.avatarUrl, size = 32.dp, hue = PersonHue.of(person.identity))
                        Spacer(Modifier.width(12.dp))
                        Text(name, style = MaterialTheme.typography.bodyLarge, color = Theme.colors.text)
                    }
                }
            }
        }
    }
    Row(
        Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(12.dp))
            .background(Theme.colors.fieldFill)
            .padding(horizontal = 12.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(
                    if (link.audioOnly) Icons.Filled.Call else Icons.Filled.Videocam,
                    contentDescription = null, tint = Theme.colors.secondaryText, modifier = Modifier.size(18.dp),
                )
                Spacer(Modifier.width(8.dp))
                Text(if (link.audioOnly) stringResource(R.string.conv_audio_call) else stringResource(R.string.conv_video_call), style = MaterialTheme.typography.bodyLarge, color = Theme.colors.text)
            }
            when {
                !recent -> Text(stringResource(R.string.conv_call_ended), style = MaterialTheme.typography.bodySmall, color = Theme.colors.secondaryText)
                people.isNotEmpty() -> Row(
                    Modifier
                        .clip(RoundedCornerShape(8.dp))
                        .clickable { showParticipants = true }
                        .semantics { contentDescription = showParticipantsDescription },
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Box(Modifier.width((26 + (minOf(people.size, 3) - 1) * 19).dp).height(26.dp)) {
                        people.take(3).forEachIndexed { i, person ->
                            Avatar(
                                name = person.nickname.ifEmpty { stringResource(R.string.conv_guest) },
                                url = person.avatarUrl,
                                size = 22.dp,
                                hue = PersonHue.of(person.identity),
                                modifier = Modifier
                                    .offset(x = (i * 19).dp)
                                    .align(Alignment.CenterStart)
                                    .border(2.dp, Theme.colors.fieldFill, CircleShape),
                            )
                        }
                    }
                    if (people.size > 3) {
                        Spacer(Modifier.width(4.dp))
                        Text("+${people.size - 3}", style = MaterialTheme.typography.labelSmall, color = Theme.colors.secondaryText)
                    }
                    Spacer(Modifier.width(8.dp))
                    Box(Modifier.size(8.dp).clip(CircleShape).background(Theme.colors.confirmed))
                    Spacer(Modifier.width(6.dp))
                    Text(stringResource(R.string.conv_on_call, people.size), style = MaterialTheme.typography.bodySmall, color = Theme.colors.text)
                }
                presence is CallPresence.Live ->
                    Text(stringResource(R.string.conv_no_one_on_call), style = MaterialTheme.typography.bodySmall, color = Theme.colors.secondaryText)
                presence is CallPresence.Ended ->
                    Text(stringResource(R.string.conv_call_ended), style = MaterialTheme.typography.bodySmall, color = Theme.colors.secondaryText)
                else -> {}
            }
        }
        if (recent) OutlinedButton(onClick = { onJoinCall(link) }) { Text(stringResource(R.string.conv_join)) }
    }
}

/// "N replies" in the accent colour, with up to three small overlapping
/// avatars of who's recently replied — PeelCore's own
/// `ThreadSummaryButton`.
@Composable
private fun ThreadSummaryRow(summary: ThreadSummaryData, onClick: () -> Unit) {
    val timeContext = androidx.compose.ui.platform.LocalContext.current
    val time = summary.lastTimestamp?.let { android.text.format.DateFormat.getTimeFormat(timeContext).format(it) }
    Column(Modifier.clickable(onClick = onClick).padding(vertical = 2.dp)) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        if (summary.participants.isNotEmpty()) {
            Row(horizontalArrangement = Arrangement.spacedBy((-6).dp)) {
                summary.participants.forEach { participant ->
                    Avatar(
                        name = participant.name, url = participant.photoUrl, size = 16.dp,
                        hue = PersonHue.of(participant.hueKey), shape = AvatarShape.CIRCLE,
                    )
                }
            }
            Spacer(Modifier.width(6.dp))
        }
        Text(
            LocalContext.current.resources.getQuantityString(R.plurals.conv_replies, summary.replyCount, summary.replyCount),
            style = MaterialTheme.typography.labelSmall,
            fontWeight = FontWeight.SemiBold,
            color = Theme.colors.accent,
        )
        if (time != null) {
            Spacer(Modifier.width(6.dp))
            Text(time, style = MaterialTheme.typography.labelSmall, color = Theme.colors.secondaryText)
        }
    }
    summary.lastReply?.takeIf { it.text.isNotEmpty() }?.let { last ->
        Text(
            androidx.compose.ui.text.buildAnnotatedString {
                pushStyle(androidx.compose.ui.text.SpanStyle(color = PersonHue.of(last.hueKey).fill, fontWeight = FontWeight.Bold))
                append("${last.senderName}: ")
                pop()
                append(last.text)
            },
            style = MaterialTheme.typography.labelSmall,
            color = Theme.colors.secondaryText,
            maxLines = 2,
            overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis,
        )
    }
    }
}

/// Two messages on the same device-local calendar day, by `Calendar`
/// (not a raw 24h-bucket division) — PeelCore's own `startsDay` check,
/// `Calendar.current.isDate(_:inSameDayAs:)`.
private fun isSameDay(a: Long?, b: Long?): Boolean {
    if (a == null || b == null) return false
    val ca = java.util.Calendar.getInstance().apply { timeInMillis = a }
    val cb = java.util.Calendar.getInstance().apply { timeInMillis = b }
    return ca.get(java.util.Calendar.YEAR) == cb.get(java.util.Calendar.YEAR) &&
        ca.get(java.util.Calendar.DAY_OF_YEAR) == cb.get(java.util.Calendar.DAY_OF_YEAR)
}

/// "Today", "Yesterday", else a weekday and date — PeelCore's own
/// `Formatting.dayHeading`.
private fun dayHeading(timestamp: Long, today: String, yesterday: String): String {
    val now = java.util.Calendar.getInstance()
    val then = java.util.Calendar.getInstance().apply { timeInMillis = timestamp }
    if (isSameDay(now.timeInMillis, timestamp)) return today
    now.add(java.util.Calendar.DAY_OF_YEAR, -1)
    if (isSameDay(now.timeInMillis, timestamp)) return yesterday
    return SimpleDateFormat("EEEE, d MMMM", Locale.getDefault()).format(then.time)
}

@Composable
private fun DayDivider(timestamp: Long) {
    Row(
        Modifier
            .fillMaxWidth()
            .padding(vertical = 8.dp, horizontal = 28.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        HorizontalDivider(Modifier.weight(1f), thickness = 0.5.dp, color = Theme.colors.divider)
        Text(
            dayHeading(timestamp, stringResource(R.string.conv_today), stringResource(R.string.conv_yesterday)),
            style = MaterialTheme.typography.labelSmall,
            fontWeight = FontWeight.SemiBold,
            color = Theme.colors.secondaryText,
            modifier = Modifier
                .padding(horizontal = 10.dp)
                .border(0.5.dp, Theme.colors.divider, RoundedCornerShape(50))
                .background(Theme.colors.background, RoundedCornerShape(50))
                .padding(horizontal = 12.dp, vertical = 4.dp),
        )
        HorizontalDivider(Modifier.weight(1f), thickness = 0.5.dp, color = Theme.colors.divider)
    }
}

/// The one-time boundary where this chat's unread messages began, the
/// moment this screen opened — PeelCore's own `NewMessagesLine`.
@Composable
private fun NewMessagesDivider() {
    Row(Modifier.fillMaxWidth().padding(vertical = 6.dp, horizontal = 16.dp), verticalAlignment = Alignment.CenterVertically) {
        HorizontalDivider(modifier = Modifier.weight(1f), color = Theme.colors.accent)
        Text(
            stringResource(R.string.new_messages),
            style = MaterialTheme.typography.labelSmall,
            fontWeight = FontWeight.Bold,
            color = Theme.colors.accent,
            modifier = Modifier.padding(start = 10.dp),
        )
    }
}

/// One attachment, shown from the engine's `MediaPrefetcher` state (`Engine.media`): the
/// download itself (and its automatic retries) is the engine's, so it survives leaving this
/// screen, and a transient failure shows a tap-to-retry card rather than an error. An image
/// inline (Coil, from the decrypted file on disk), anything else as a named row that opens in
/// whatever app the person has for it. What downloads unasked is `AutoDownloadPolicy`'s call
/// (the Auto download media setting, as state: a row reacts when it changes).
@Composable
private fun AttachmentView(row: MessageRow, engine: Engine, audioPlayer: AudioPlayer) {
    val declaredKind = remember(row.body) {
        attachmentKind(com.sphinx.peel.engine.AttachmentFields.decode(row.body)?.mediaType)
    }
    val key = remember(row.id, row.uuid, row.body) { MediaPrefetcher.keyFor(row) }
    val state by remember(key) { engine.media.states.map { it[key] }.distinctUntilChanged() }
        .collectAsState(initial = null)
    val autoDownload by engine.autoDownloadFlow.collectAsState()
    LaunchedEffect(key, autoDownload) { engine.media.request(row) }
    val startDownload = { engine.media.tap(row) }
    when (val current = state) {
        null -> AttachmentPlaceholder {
            CircularProgressIndicator(modifier = Modifier.size(20.dp), strokeWidth = 2.dp, color = Theme.colors.secondaryText)
        }
        is AttachmentState.AwaitsDownload -> DownloadMediaTile(declaredKind, startDownload)
        is AttachmentState.Retryable -> DownloadMediaTile(declaredKind, startDownload, stringResource(R.string.conv_download_retry))
        is AttachmentState.Waiting -> AttachmentPlaceholder {
            Text(stringResource(R.string.conv_waiting_download), style = MaterialTheme.typography.labelSmall, color = Theme.colors.secondaryText)
        }
        is AttachmentState.Loading -> AttachmentPlaceholder {
            CircularProgressIndicator(modifier = Modifier.size(20.dp), strokeWidth = 2.dp, color = Theme.colors.secondaryText)
            Spacer(Modifier.width(8.dp))
            Text(
                current.fraction?.let { stringResource(R.string.conv_downloading_pct, (it * 100).toInt()) } ?: stringResource(R.string.conv_downloading),
                style = MaterialTheme.typography.labelSmall, color = Theme.colors.secondaryText,
            )
        }
        is AttachmentState.Failed -> AttachmentPlaceholder(isError = true) {
            Icon(Icons.Filled.ErrorOutline, contentDescription = null, tint = Theme.colors.destructive, modifier = Modifier.size(20.dp))
            Spacer(Modifier.width(8.dp))
            Column {
                Text(
                    when (declaredKind) {
                        AttachmentKind.VIDEO -> stringResource(R.string.conv_video_unavailable)
                        AttachmentKind.IMAGE -> stringResource(R.string.conv_image_unavailable)
                        else -> stringResource(R.string.conv_unavailable)
                    },
                    style = MaterialTheme.typography.labelSmall, color = Theme.colors.destructive,
                )
                Text(current.cause, style = MaterialTheme.typography.labelSmall, color = Theme.colors.secondaryText)
            }
        }
        is AttachmentState.Loaded -> AttachmentContent(current.attachment, audioPlayer)
    }
}

/// The stand-in for an attachment that was not downloaded unasked (or whose download needs
/// a retry): a rounded dark card, a circled download arrow and "Download image" / "Download video".
@Composable
private fun DownloadMediaTile(kind: AttachmentKind, onClick: () -> Unit, labelOverride: String? = null) {
    val label = labelOverride ?: when (kind) {
        AttachmentKind.VIDEO -> stringResource(R.string.conv_download_video)
        AttachmentKind.IMAGE -> stringResource(R.string.conv_download_image)
        else -> stringResource(R.string.conv_download)
    }
    Column(
        Modifier
            .mediaBubble(4f / 3f)
            .clip(RoundedCornerShape(10.dp))
            .background(Color(0xFF2A2A2E))
            .clickable(onClick = onClick),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center,
    ) {
        Box(
            Modifier.size(48.dp).border(2.dp, Color.White, CircleShape),
            contentAlignment = Alignment.Center,
        ) {
            Icon(Icons.Filled.ArrowDownward, contentDescription = null, tint = Color.White, modifier = Modifier.size(26.dp))
        }
        Spacer(Modifier.height(8.dp))
        Text(label, style = MaterialTheme.typography.bodyMedium, color = Color.White)
    }
}

@Composable
private fun AttachmentPlaceholder(isError: Boolean = false, content: @Composable RowScope.() -> Unit) {
    Row(
        Modifier
            .fillMaxWidth()
            .heightIn(min = 44.dp)
            .clip(RoundedCornerShape(10.dp))
            .background(if (isError) Theme.colors.destructive.copy(alpha = 0.08f) else Theme.colors.fieldFill)
            .padding(horizontal = 12.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
        content = content,
    )
}

@Composable
private fun AttachmentContent(attachment: DownloadedAttachment, audioPlayer: AudioPlayer) {
    if (attachment.kind == AttachmentKind.IMAGE) {
        var zoomed by remember(attachment.file) { mutableStateOf(false) }
        if (zoomed) ZoomableImageDialog(attachment.file) { zoomed = false }
        // Cached aspect first (a row scrolled past before, this session):
        // no placeholder-then-resize at all. Otherwise 4:3 until the real
        // one is read, same as before, but only once per file ever.
        val path = attachment.file.path
        var aspect by remember(path) { mutableStateOf(MediaAspectCache.get(path) ?: (4f / 3f)) }
        LaunchedEffect(path) {
            if (MediaAspectCache.get(path) != null) return@LaunchedEffect
            val size = readImageSize(attachment.file) ?: return@LaunchedEffect
            val a = size.first.toFloat() / size.second
            MediaAspectCache.put(path, a)
            aspect = a
        }
        AsyncImage(
            model = attachment.file,
            contentDescription = attachment.fileName ?: stringResource(R.string.conv_image),
            contentScale = ContentScale.Crop,
            modifier = Modifier
                .mediaBubble(aspect)
                .clip(RoundedCornerShape(10.dp))
                .background(Theme.colors.fieldFill)
                .clickable { zoomed = true },
        )
        return
    }
    if (attachment.kind == AttachmentKind.VIDEO) {
        VideoAttachment(attachment.file)
        return
    }
    if (attachment.kind == AttachmentKind.AUDIO) {
        AudioAttachmentRow(attachment, audioPlayer)
        return
    }
    val context = LocalContext.current
    Row(
        Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(10.dp))
            .background(Theme.colors.fieldFill)
            .clickable { openAttachment(context, attachment) }
            .padding(horizontal = 12.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(attachmentIcon(attachment.kind), contentDescription = null, tint = Theme.colors.secondaryText, modifier = Modifier.size(24.dp))
        Spacer(Modifier.width(10.dp))
        Column(Modifier.weight(1f)) {
            Text(
                attachment.fileName ?: fallbackFileName(attachment.kind),
                style = MaterialTheme.typography.bodyMedium,
                color = Theme.colors.text,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Text(formattedSize(attachment.size), style = MaterialTheme.typography.labelSmall, color = Theme.colors.secondaryText)
        }
    }
}

/// A voice message: Play/Pause and a draggable progress bar, in place
/// of the generic named row every other attachment kind gets — the one
/// kind worth playing in place rather than handing to another app.
@Composable
private fun AudioAttachmentRow(attachment: DownloadedAttachment, audioPlayer: AudioPlayer) {
    val scope = rememberCoroutineScope()
    val isThis = audioPlayer.playingFile == attachment.file
    val playing = isThis && audioPlayer.isPlaying
    val position = if (isThis) audioPlayer.positionMs else 0
    val fileDuration by produceState(0, attachment.file) { value = readMediaDurationMs(attachment.file) }
    val duration = if (isThis && audioPlayer.durationMs > 0) audioPlayer.durationMs else fileDuration
    // Dragging sets this so the thumb follows the finger instead of
    // snapping back to the player's own (slower-to-update) position
    // until the drag lands.
    var dragPosition by remember(attachment.file) { mutableStateOf<Float?>(null) }
    val shown = dragPosition?.let { (it * duration).toInt() } ?: position

    Row(
        Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(16.dp))
            .background(Theme.colors.fieldFill)
            .padding(horizontal = 12.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(
            Modifier
                .size(40.dp)
                .clip(CircleShape)
                .background(Theme.colors.accent)
                .clickable { scope.launch { audioPlayer.toggle(attachment.file) } },
            contentAlignment = Alignment.Center,
        ) {
            Icon(
                if (playing) Icons.Filled.Pause else Icons.Filled.PlayArrow,
                contentDescription = if (playing) stringResource(R.string.conv_pause) else stringResource(R.string.conv_play),
                tint = Color.White,
            )
        }
        Spacer(Modifier.width(12.dp))
        Column(Modifier.weight(1f)) {
            Slider(
                value = dragPosition ?: (if (duration > 0) position.toFloat() / duration else 0f),
                onValueChange = { dragPosition = it },
                onValueChangeFinished = {
                    val target = dragPosition
                    if (target != null && duration > 0) {
                        if (!isThis) scope.launch { audioPlayer.toggle(attachment.file); audioPlayer.seekTo((target * duration).toInt()) }
                        else audioPlayer.seekTo((target * duration).toInt())
                    }
                    dragPosition = null
                },
                modifier = Modifier.fillMaxWidth().height(24.dp),
                colors = SliderDefaults.colors(
                    thumbColor = Theme.colors.accent,
                    activeTrackColor = Theme.colors.accent,
                    inactiveTrackColor = Theme.colors.inputBorder,
                ),
            )
            Text(
                "${formatDuration(shown)} / ${formatDuration(duration)}",
                style = MaterialTheme.typography.labelSmall,
                color = Theme.colors.secondaryText,
            )
        }
    }
}

private fun attachmentIcon(kind: AttachmentKind) = when (kind) {
    AttachmentKind.VIDEO -> Icons.Filled.Videocam
    AttachmentKind.AUDIO -> Icons.Filled.AudioFile
    AttachmentKind.PDF -> Icons.Filled.PictureAsPdf
    AttachmentKind.IMAGE, AttachmentKind.FILE -> Icons.AutoMirrored.Filled.InsertDriveFile
}

private fun fallbackFileName(kind: AttachmentKind) = when (kind) {
    AttachmentKind.VIDEO -> "video"
    AttachmentKind.AUDIO -> "audio"
    AttachmentKind.PDF -> "file.pdf"
    AttachmentKind.IMAGE, AttachmentKind.FILE -> "file"
}

private fun formattedSize(bytes: Int): String = when {
    bytes >= 1_000_000 -> "%.1f MB".format(bytes / 1_000_000.0)
    bytes >= 1_000 -> "%.0f KB".format(bytes / 1_000.0)
    else -> "$bytes B"
}

/// Hands the file to whatever app the person has for it, as a
/// `content://` URI (`FileProvider`, declared in the manifest) — never
/// a raw `file://` path, which apps on recent Android refuse to open.
private fun openAttachment(context: android.content.Context, attachment: DownloadedAttachment) {
    val uri = androidx.core.content.FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", attachment.file)
    val mimeType = attachment.fileName
        ?.substringAfterLast('.', "")
        ?.takeIf { it.isNotEmpty() }
        ?.let { MimeTypeMap.getSingleton().getMimeTypeFromExtension(it) }
        ?: when (attachment.kind) {
            AttachmentKind.VIDEO -> "video/*"
            AttachmentKind.AUDIO -> "audio/*"
            AttachmentKind.PDF -> "application/pdf"
            AttachmentKind.IMAGE, AttachmentKind.FILE -> "*/*"
        }
    val intent = Intent(Intent.ACTION_VIEW).apply {
        setDataAndType(uri, mimeType)
        addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
    }
    runCatching { context.startActivity(intent) }
}

/// The message a reply answers: who and a one-line preview — PeelCore's
/// `QuoteBox`, minus "tap to go to it" (no scroll-to-message here yet).
/// `parent` null is "Original message not available" (not stored, or
/// too far back to have loaded) — PeelCore's `Quote.missing`.
@Composable
private fun QuoteBox(parent: MessageRow?, myAlias: String) {
    val shape = RoundedCornerShape(8.dp)
    if (parent == null) {
        Text(
            stringResource(R.string.conv_original_unavailable),
            style = MaterialTheme.typography.labelSmall,
            color = Theme.colors.secondaryText,
            modifier = Modifier
                .fillMaxWidth()
                .clip(shape)
                .background(Theme.colors.fieldFill)
                .padding(horizontal = 10.dp, vertical = 6.dp),
        )
        return
    }
    val name = if (parent.fromMe) myAlias else senderAlias(parent)
    val hueKey = senderJson(parent)?.optString("pubkey")?.takeIf { it.isNotEmpty() } ?: parent.chat
    Column(
        Modifier
            .fillMaxWidth()
            .clip(shape)
            .background(Theme.colors.fieldFill)
            .padding(horizontal = 10.dp, vertical = 6.dp),
    ) {
        Text(name, style = MaterialTheme.typography.labelSmall, fontWeight = FontWeight.SemiBold, color = PersonHue.of(hueKey).fill)
        Text(
            if (parent.deleted) stringResource(R.string.conv_message_deleted_short) else MessageMarkup.plainText(previewContent(parent)),
            style = MaterialTheme.typography.labelSmall,
            color = Theme.colors.secondaryText,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

/// A bolt and a sats total, on `fieldFill` — PeelCore's own `BoostChipView`,
/// lit (the accent colour) when this device's own history has a boost on
/// it, plain otherwise. No pending/failed states: this port never sends
/// a new boost yet, so everything shown here already reached its final
/// state before this device ever saw it. Ends with the booster's small
/// circular avatar (up to 3, overlapping, each ringed in `fieldFill`
/// when there are several distinct boosters), as on iOS.
@Composable
private fun BoostChip(boosts: BoostSummary) {
    var showing by remember { mutableStateOf(false) }
    if (showing) BoostersDialog(boosts) { showing = false }
    Row(
        Modifier
            .clip(RoundedCornerShape(10.dp))
            .background(Theme.colors.fieldFill)
            .clickable(onClickLabel = stringResource(R.string.conv_show_boosters)) { showing = true }
            .padding(horizontal = 8.dp, vertical = 3.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(Icons.Filled.Bolt, contentDescription = null, tint = Theme.colors.attention, modifier = Modifier.size(12.dp))
        Spacer(Modifier.width(4.dp))
        Text(
            buildAnnotatedString {
                withStyle(SpanStyle(fontWeight = FontWeight.Bold)) { append(formattedSats(boosts.totalMsat)) }
                append(" sats")
            },
            style = MaterialTheme.typography.labelSmall,
            color = if (boosts.boostedByMe) Theme.colors.accent else Theme.colors.text,
        )
        if (boosts.senders.isNotEmpty()) {
            Spacer(Modifier.width(4.dp))
            Row(horizontalArrangement = Arrangement.spacedBy((-4).dp)) {
                for (sender in boosts.senders.take(3)) {
                    Box(Modifier.clip(CircleShape).background(Theme.colors.fieldFill).padding(1.dp)) {
                        Avatar(
                            name = sender.name.ifBlank { "?" },
                            url = sender.photoUrl,
                            size = 16.dp,
                            hue = PersonHue.of(sender.hueKey),
                            shape = AvatarShape.CIRCLE,
                        )
                    }
                }
            }
        }
    }
}

/// The "Boosts" popup: summary line, then every boost oldest first.
@Composable
private fun BoostersDialog(boosts: BoostSummary, onDismiss: () -> Unit) {
    androidx.compose.material3.AlertDialog(
        onDismissRequest = onDismiss,
        title = {
            Column {
                Text(stringResource(R.string.conv_boosts))
                Text(LocalContext.current.resources.getQuantityString(R.plurals.conv_boosts_summary, boosts.count, formattedSats(boosts.totalMsat), boosts.count), style = MaterialTheme.typography.bodySmall, color = Theme.colors.secondaryText)
            }
        },
        text = {
            Column(Modifier.heightIn(max = 320.dp).verticalScroll(rememberScrollState())) {
                for (entry in boosts.boosts) {
                    Row(Modifier.fillMaxWidth().padding(vertical = 6.dp), verticalAlignment = Alignment.CenterVertically) {
                        Avatar(
                            name = entry.sender.name.ifBlank { "?" }, url = entry.sender.photoUrl, size = 32.dp,
                            hue = PersonHue.of(entry.sender.hueKey), shape = AvatarShape.CIRCLE,
                        )
                        Spacer(Modifier.width(10.dp))
                        Text(
                            entry.sender.name, Modifier.weight(1f), color = PersonHue.of(entry.sender.hueKey).fill,
                            fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis,
                        )
                        Text("${formattedSats(entry.amountMsat)} sats", color = Theme.colors.secondaryText, style = MaterialTheme.typography.bodyMedium)
                    }
                }
            }
        },
        confirmButton = { androidx.compose.material3.TextButton(onClick = onDismiss) { Text(stringResource(R.string.conv_done)) } },
    )
}

/// "1,200" — msat to whole sats, thousands-grouped, as PeelCore's own
/// `Sats.number` shows a boost's total.
private fun formattedSats(msat: Long): String =
    "%,d".format(Locale.US, msat / 1000)

@Composable
private fun AgentTag() {
    Text(
        stringResource(R.string.conv_agent_tag),
        style = MaterialTheme.typography.labelSmall,
        color = Theme.colors.secondaryText,
        modifier = Modifier
            .clip(RoundedCornerShape(4.dp))
            .background(Theme.colors.fieldFill)
            .padding(horizontal = 6.dp, vertical = 2.dp),
    )
}

/// The card of `@mention` matches floating above the composer's capsule —
/// rounded, scrollable, capped at about four and a half rows.
@Composable
private fun MentionPopup(suggestions: List<MentionMember>, onPick: (MentionMember) -> Unit) {
    val gapPx = with(androidx.compose.ui.platform.LocalDensity.current) { 8.dp.roundToPx() }
    val above = remember(gapPx) {
        object : PopupPositionProvider {
            override fun calculatePosition(
                anchorBounds: IntRect, windowSize: IntSize, layoutDirection: LayoutDirection, popupContentSize: IntSize,
            ) = IntOffset(anchorBounds.left, (anchorBounds.top - popupContentSize.height - gapPx).coerceAtLeast(0))
        }
    }
    Popup(popupPositionProvider = above) {
        LazyColumn(
            Modifier
                .width(280.dp)
                .heightIn(max = 216.dp)
                .clip(RoundedCornerShape(16.dp))
                .background(Theme.colors.fieldFill),
        ) {
            items(suggestions, key = { it.name }) { member ->
                Row(
                    Modifier.fillMaxWidth().height(48.dp).clickable { onPick(member) }.padding(horizontal = 12.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Avatar(name = member.name, url = member.photoUrl, size = 28.dp, hue = PersonHue.of(member.hueKey), shape = AvatarShape.CIRCLE)
                    Spacer(Modifier.width(10.dp))
                    Text(
                        member.name,
                        style = MaterialTheme.typography.bodyMedium,
                        fontWeight = FontWeight.SemiBold,
                        color = Theme.colors.text,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f, fill = false),
                    )
                    Spacer(Modifier.width(8.dp))
                    Text(
                        mentionHandle(member.name),
                        style = MaterialTheme.typography.bodySmall,
                        color = Theme.colors.secondaryText,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
        }
    }
}

/// The capsule text field, attach menu, mic and send button —
/// PeelCore's `PhoneComposer`, trimmed: no sats bolt.
/// Typing `@` shows `members` matching what's typed in a card above the
/// capsule; tapping one swaps the `@query` for `@Handle ` (PeelCore's
/// `MentionQuery`).
/// `replyTarget` (name, preview) shows PeelCore's `ReplyingTo` above the
/// capsule, with its own dismiss; long-pressing a row sets it. Shared by
/// the main screen and `ThreadScreen` alike, each supplying its own
/// send/record/attach callbacks addressed wherever that screen's own
/// reply belongs.
@Composable
private fun Composer(
    text: String,
    onTextChange: (String) -> Unit,
    placeholder: String,
    members: List<MentionMember> = emptyList(),
    replyTarget: Pair<String, String>?,
    onCancelReply: () -> Unit,
    onPickPhoto: () -> Unit,
    onTakePhoto: () -> Unit,
    onPickFile: () -> Unit,
    recorder: VoiceRecorder,
    onPressRecord: () -> Unit,
    onReleaseRecord: () -> Unit,
    onCancelRecord: () -> Unit,
    sendingLabel: String?,
    onSend: () -> Unit,
    /// The agent DM's pending files, drawn above the field; [hasPending] lets Send go with no text.
    tray: (@Composable () -> Unit)? = null,
    hasPending: Boolean = false,
    /// Sats to a person (a DM, not a tribe or the agent): the attach menu's
    /// "Send sats" and "Request sats". Null hides them.
    onSendSats: (() -> Unit)? = null,
    onRequestSats: (() -> Unit)? = null,
    /// Optional merged-chat transport pill (Peel / Signal) shown above/beside the composer.
    transportPill: (@Composable () -> Unit)? = null,
    /// Optional banner when editing a sent Signal message.
    editingBanner: (@Composable () -> Unit)? = null,
) {
    Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 10.dp)) {
        editingBanner?.invoke()
        if (transportPill != null) {
            Row(
                Modifier.fillMaxWidth().padding(bottom = 6.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                transportPill()
            }
        }
        if (replyTarget != null) {
            val (name, preview) = replyTarget
            Row(
                Modifier.fillMaxWidth().padding(bottom = 6.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column(Modifier.weight(1f)) {
                    Text(
                        stringResource(R.string.conv_replying_to, name),
                        style = MaterialTheme.typography.labelSmall,
                        fontWeight = FontWeight.SemiBold,
                        color = Theme.colors.text,
                    )
                    Text(
                        preview,
                        style = MaterialTheme.typography.labelSmall,
                        color = Theme.colors.secondaryText,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                IconButton(onClick = onCancelReply, modifier = Modifier.size(28.dp)) {
                    Icon(Icons.Filled.Close, contentDescription = stringResource(R.string.conv_stop_replying), tint = Theme.colors.secondaryText)
                }
            }
        }
        if (sendingLabel != null) {
            Text(
                sendingLabel,
                style = MaterialTheme.typography.labelSmall,
                color = Theme.colors.secondaryText,
                modifier = Modifier.padding(bottom = 6.dp),
            )
        }
        tray?.invoke()
        Row(verticalAlignment = Alignment.Bottom, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            var attachMenuOpen by remember { mutableStateOf(false) }
            // The field's selection lives here (the cursor decides which
            // `@word` is being typed); `text` stays the source of truth, so
            // an outside reset (cleared after send) replaces this too.
            var field by remember { mutableStateOf(TextFieldValue(text, TextRange(text.length))) }
            if (field.text != text) field = TextFieldValue(text, TextRange(text.length))
            Box {
                IconButton(onClick = { attachMenuOpen = true }, modifier = Modifier.size(36.dp)) {
                    Icon(Icons.Filled.Add, contentDescription = stringResource(R.string.conv_attach), tint = Theme.colors.secondaryText)
                }
                DropdownMenu(expanded = attachMenuOpen, onDismissRequest = { attachMenuOpen = false }) {
                    DropdownMenuItem(text = { Text(stringResource(R.string.conv_photo)) }, onClick = { attachMenuOpen = false; onPickPhoto() })
                    DropdownMenuItem(text = { Text(stringResource(R.string.conv_camera)) }, onClick = { attachMenuOpen = false; onTakePhoto() })
                    // Any file, including a video — PeelCore's own iPhone
                    // app has no dedicated video picker either; a video
                    // reaches the send path through this same option there.
                    DropdownMenuItem(text = { Text(stringResource(R.string.conv_file)) }, onClick = { attachMenuOpen = false; onPickFile() })
                    if (onSendSats != null) DropdownMenuItem(text = { Text(stringResource(R.string.conv_send_sats)) }, onClick = { attachMenuOpen = false; onSendSats() })
                    if (onRequestSats != null) DropdownMenuItem(text = { Text(stringResource(R.string.conv_request_sats)) }, onClick = { attachMenuOpen = false; onRequestSats() })
                }
            }
            Box(
                Modifier
                    .weight(1f)
                    .heightIn(min = 44.dp)
                    .clip(RoundedCornerShape(22.dp))
                    .background(Theme.colors.fieldFill)
                    .padding(horizontal = 16.dp, vertical = 11.dp),
                contentAlignment = Alignment.CenterStart,
            ) {
                if (recorder.isRecording) {
                    // A red dot, the clock and the way to cancel —
                    // PeelCore's own `VoiceRecordingIndicator`.
                    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                        Box(Modifier.size(10.dp).clip(CircleShape).background(Theme.colors.destructive))
                        Spacer(Modifier.width(8.dp))
                        Text(
                            formatDuration(recorder.elapsedMs.toInt()),
                            style = MaterialTheme.typography.bodyLarge,
                            color = Theme.colors.text,
                        )
                        Spacer(Modifier.weight(1f))
                        Text(
                            if (recorder.isCancelling) stringResource(R.string.conv_release_to_cancel) else stringResource(R.string.conv_slide_to_cancel),
                            style = MaterialTheme.typography.labelSmall,
                            color = if (recorder.isCancelling) Theme.colors.destructive else Theme.colors.secondaryText,
                        )
                    }
                } else {
                    if (text.isEmpty()) {
                        Text(placeholder, style = MaterialTheme.typography.bodyLarge, color = Theme.colors.secondaryText)
                    }
                    val word = if (field.selection.collapsed) mentionWord(field.text, field.selection.end) else null
                    val suggestions = if (word != null) mentionSuggestions(members, word.query) else emptyList()
                    if (word != null && suggestions.isNotEmpty()) {
                        MentionPopup(suggestions) { member ->
                            val (newText, cursor) = insertMention(field.text, word, member)
                            field = TextFieldValue(newText, TextRange(cursor))
                            onTextChange(newText)
                        }
                    }
                    BasicTextField(
                        value = field,
                        onValueChange = {
                            field = it
                            if (it.text != text) onTextChange(it.text)
                        },
                        textStyle = MaterialTheme.typography.bodyLarge.copy(color = Theme.colors.text),
                        cursorBrush = androidx.compose.ui.graphics.SolidColor(Theme.colors.accent),
                        modifier = Modifier.fillMaxWidth(),
                    )
                }
            }
            val canSend = StagedAttachments.canSend(text, if (hasPending) 1 else 0)
            if (canSend) {
                Box(
                    Modifier
                        .size(36.dp)
                        .clip(CircleShape)
                        .background(Theme.colors.button)
                        .clickable(onClick = onSend),
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(Icons.Filled.ArrowUpward, contentDescription = stringResource(R.string.conv_send), tint = Theme.colors.buttonText)
                }
            } else {
                // Press and hold to record, release to send, slide left
                // or up to cancel — PeelCore's own `HoldToRecordButton`/
                // `cancelDistance`. A custom pointer loop, not
                // `detectTapGestures`: that gives a press and a release,
                // nothing about where the finger moved in between, which
                // the slide-to-cancel distance needs live.
                Box(
                    Modifier
                        .size(36.dp)
                        .clip(CircleShape)
                        .background(if (recorder.isRecording) Theme.colors.destructive else Theme.colors.fieldFill)
                        .pointerInput(Unit) {
                            val cancelDistancePx = VOICE_CANCEL_DISTANCE_DP.dp.toPx()
                            awaitEachGesture {
                                val down = awaitFirstDown()
                                onPressRecord()
                                recorder.updateCancelling(false)
                                try {
                                    while (true) {
                                        val event = awaitPointerEvent()
                                        val change = event.changes.firstOrNull { it.id == down.id }
                                        if (change == null || !change.pressed) break
                                        val drag = change.position - down.position
                                        recorder.updateCancelling(-drag.x > cancelDistancePx || -drag.y > cancelDistancePx)
                                        change.consume()
                                    }
                                } finally {
                                    if (recorder.isCancelling) onCancelRecord() else onReleaseRecord()
                                }
                            }
                        },
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(
                        Icons.Filled.Mic,
                        contentDescription = stringResource(R.string.conv_record_voice),
                        tint = if (recorder.isRecording) Theme.colors.buttonText else Theme.colors.secondaryText,
                    )
                }
            }
        }
    }
}
