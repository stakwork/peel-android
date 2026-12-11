package com.sphinx.peel.engine

import com.sphinx.peel.transport.core.LocalAttachment
import com.sphinx.peel.transport.core.MessagingPlugin
import com.sphinx.peel.transport.core.MessagingPluginContext
import com.sphinx.peel.transport.core.MessagingPluginDescriptor
import com.sphinx.peel.transport.core.TransportMessageRecord
import java.io.File
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONObject

/// Observable UI state for the Signal relay connection and linked device.
data class SignalState(
    val configured: Boolean = false,
    val linked: Boolean = false,
    val account: String? = null,
    val aci: String? = null,
    val connected: Boolean = false,
    val linking: Boolean = false,
    val deviceLinkUri: String? = null,
    val error: String? = null,
    val lastSeq: Long = 0L,
    val typingChats: Set<String> = emptySet(),
    val version: Long = 0L,
)

/// Manages Signal linked-device sync, live WebSocket streaming, and all-format
/// messaging against Peel Home's `/signal/*` relay, writing through [SignalStoragePort].
class SignalEngine(
    private val storage: SignalStoragePort,
    private val transport: SignalRelayTransport,
    private val scope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.IO),
    private val sleep: suspend (Long) -> Unit = { delay(it) },
) {
    private val _state = MutableStateFlow(
        SignalState(
            configured = true,
            linked = storage.signalLinkedAccount() != null,
            account = storage.signalLinkedAccount(),
            aci = storage.signalLinkedAci(),
            lastSeq = storage.signalCursor(),
        ),
    )
    val state: StateFlow<SignalState> = _state.asStateFlow()

    private var streamJob: Job? = null
    private var linkPollJob: Job? = null

    /// Refreshes link status from the relay, syncing chats and events if linked.
    suspend fun refreshStatus(): SignalLinkStatus {
        val status = transport.linkStatus()
        applyLinkStatus(status)
        if (status.linked) {
            runCatching { syncChats() }
            runCatching { catchUp() }
            startStream()
        }
        return status
    }

    /// Starts QR-code linked-device provisioning and polls until linked (or cancelled).
    suspend fun startLink(deviceName: String? = "Peel Android"): String {
        linkPollJob?.cancel()
        _state.update { it.copy(linking = true, error = null) }
        return try {
            val started = transport.startLink(deviceName)
            _state.update { it.copy(deviceLinkUri = started.deviceLinkUri, linking = true, error = null) }
            linkPollJob = scope.launch {
                val deadline = System.currentTimeMillis() + 180_000L
                while (isActive && System.currentTimeMillis() < deadline) {
                    sleep(2_000L)
                    val status = runCatching { transport.linkStatus() }.getOrNull() ?: continue
                    applyLinkStatus(status)
                    if (status.linked) {
                        _state.update { it.copy(linking = false, deviceLinkUri = null) }
                        runCatching { syncChats() }
                        runCatching { catchUp() }
                        startStream()
                        return@launch
                    }
                    if (!status.error.isNullOrBlank()) {
                        _state.update { it.copy(linking = false, error = status.error) }
                        return@launch
                    }
                }
                _state.update { it.copy(linking = false) }
            }
            started.deviceLinkUri
        } catch (e: Exception) {
            _state.update { it.copy(linking = false, error = e.message ?: "Could not start Signal linking") }
            throw e
        }
    }

    /// Unlinks the Peel Signal linked device on Peel Home.
    suspend fun unlink() {
        linkPollJob?.cancel()
        stopStream()
        transport.unlink()
        storage.clearSignalIdentity()
        _state.update {
            it.copy(
                linked = false,
                account = null,
                aci = null,
                connected = false,
                linking = false,
                deviceLinkUri = null,
                error = null,
                version = it.version + 1,
            )
        }
    }

    /// Fetches all Signal contacts and groups from `/signal/chats` and upserts them into storage.
    suspend fun syncChats(): List<SignalChatSummary> {
        val chats = transport.listChats()
        for (chat in chats) {
            storage.upsertSignalContact(
                chatId = chat.id,
                alias = chat.name,
                isGroup = chat.isGroup,
            )
        }
        bumpVersion()
        return chats
    }

    /// Catches up all missed events since the saved cursor, advancing after each page.
    suspend fun catchUp(pageSize: Int = 200): Int {
        var applied = 0
        var cursor = currentCursor()
        while (true) {
            val page = transport.fetchEvents(after = cursor, limit = pageSize)
            for (event in page.events) {
                applyEvent(event)
                applied++
            }
            if (page.nextSeq > cursor) {
                cursor = page.nextSeq
                saveCursor(cursor)
            }
            if (!page.hasMore || page.events.isEmpty()) break
        }
        if (applied > 0) bumpVersion()
        return applied
    }

    /// Starts the live WebSocket event stream (`WSS /signal/stream?after=<cursor>`) with exponential backoff.
    fun startStream() {
        if (streamJob?.isActive == true) return
        streamJob = scope.launch {
            var backoffMs = 1_000L
            while (isActive) {
                val after = currentCursor()
                try {
                    transport.openStream(after).collect { frame ->
                        backoffMs = 1_000L
                        when (frame) {
                            is SignalStreamFrame.Ready -> {
                                _state.update { it.copy(connected = true, linked = frame.linked, error = null) }
                                if (frame.lastSeq > currentCursor()) {
                                    runCatching { catchUp() }
                                }
                            }
                            is SignalStreamFrame.LinkStatus -> {
                                applyLinkStatus(frame.status)
                            }
                            is SignalStreamFrame.Event -> {
                                applyEvent(frame.event)
                                if (frame.event.seq > currentCursor()) {
                                    saveCursor(frame.event.seq)
                                }
                                bumpVersion()
                            }
                        }
                    }
                } catch (c: CancellationException) {
                    throw c
                } catch (e: Exception) {
                    _state.update { it.copy(connected = false, error = e.message) }
                }
                _state.update { it.copy(connected = false) }
                if (!isActive) break
                sleep(backoffMs)
                backoffMs = (backoffMs * 2L).coerceAtMost(30_000L)
            }
        }
    }

    fun stopStream() {
        linkPollJob?.cancel()
        linkPollJob = null
        streamJob?.cancel()
        streamJob = null
        _state.update { it.copy(connected = false) }
    }

    /// Sends a Signal message (text, reply quote, local attachment files, or sticker) and stores the returned event.
    suspend fun sendMessage(
        chatId: String,
        text: String? = null,
        quote: SignalQuote? = null,
        localAttachments: List<LocalAttachment> = emptyList(),
        sticker: SignalSticker? = null,
    ): SignalActionResult {
        val uploadedIds = mutableListOf<String>()
        for (att in localAttachments) {
            val uploaded = transport.uploadAttachment(att.bytes, att.mimeType, att.filename)
            uploadedIds.add(uploaded.id)
        }
        val result = transport.sendMessage(
            chatId = chatId,
            text = text,
            quote = quote,
            attachments = uploadedIds,
            sticker = sticker,
        )
        applyEvent(result.event)
        if (result.seq > currentCursor()) saveCursor(result.seq)
        bumpVersion()
        return result
    }

    /// Sends an emoji reaction (add or remove) on a Signal message.
    suspend fun sendReaction(
        chatId: String,
        emoji: String,
        targetAuthor: String,
        targetTimestamp: Long,
        remove: Boolean = false,
    ): SignalActionResult {
        val result = transport.sendReaction(chatId, emoji, targetAuthor, targetTimestamp, remove)
        applyEvent(result.event)
        if (result.seq > currentCursor()) saveCursor(result.seq)
        bumpVersion()
        return result
    }

    /// Edits a sent Signal message.
    suspend fun editMessage(chatId: String, targetTimestamp: Long, text: String): SignalActionResult {
        val result = transport.editMessage(chatId, targetTimestamp, text)
        applyEvent(result.event)
        if (result.seq > currentCursor()) saveCursor(result.seq)
        bumpVersion()
        return result
    }

    /// Remotely deletes a sent Signal message.
    suspend fun deleteMessage(chatId: String, targetTimestamp: Long): SignalActionResult {
        val result = transport.deleteMessage(chatId, targetTimestamp)
        applyEvent(result.event)
        if (result.seq > currentCursor()) saveCursor(result.seq)
        bumpVersion()
        return result
    }

    /// Sends a read receipt or typing indicator to Signal.
    suspend fun sendReceipt(
        chatId: String,
        type: String,
        targetTimestamps: List<Long> = emptyList(),
        stop: Boolean = false,
    ) {
        transport.sendReceipt(chatId, type, targetTimestamps, stop)
    }

    /// Marks a Signal chat read locally and sends read receipts for recent incoming messages.
    suspend fun markRead(chatId: String) {
        val highest = storage.highestSignalIndex(chatId)
        if (highest != null) {
            storage.markSignalRead(chatId, highest)
        }
        val recentIncoming = storage.recentIncomingSignalTimestamps(chatId, limit = 20)
        if (recentIncoming.isNotEmpty()) {
            runCatching { transport.sendReceipt(chatId, type = "read", targetTimestamps = recentIncoming) }
        }
        bumpVersion()
    }

    /// Downloads a Signal attachment from the relay into `storage.signalMediaDir()` and updates the message row.
    suspend fun downloadAttachment(
        messageId: Long,
        attachmentId: String,
        suggestedFilename: String? = null,
    ): File = withContext(Dispatchers.IO) {
        require(SignalClient.isValidAttachmentId(attachmentId)) { "invalid Signal attachment ID" }
        val dir = storage.signalMediaDir()
        val downloaded = transport.downloadAttachment(attachmentId)
        val ext = (downloaded.filename ?: suggestedFilename)
            ?.substringAfterLast('.', "")
            ?.takeIf { it.isNotEmpty() && it.length <= 10 && it.all(Char::isLetterOrDigit) }
        val fileName = if (ext != null) "$attachmentId.$ext" else attachmentId
        val target = File(dir, fileName)
        target.writeBytes(downloaded.bytes)
        storage.updateSignalAttachmentLocalPath(messageId, attachmentId, target.absolutePath)
        bumpVersion()
        target
    }

    /// Applies one canonical [SignalEvent] to storage. Public for direct unit testing.
    fun applyEvent(event: SignalEvent) {
        when (event.kind) {
            "message" -> {
                storage.upsertSignalContact(
                    chatId = event.chatId,
                    alias = null,
                    isGroup = SignalChatId.isGroup(event.chatId),
                    addedAt = event.timestamp,
                )
                val hasAttachments = !event.attachments.isNullOrEmpty()
                val msgType = if (hasAttachments) 6 else 0
                val bodyJson = JSONObject().apply {
                    if (!event.text.isNullOrEmpty()) put("content", event.text)
                    val quote = event.quote
                    if (quote != null) {
                        put("signalQuote", quote.toJson())
                        if (quote.id != null) put("replyUuid", "signal:${event.chatId}:${quote.id}")
                    }
                    if (!event.sender.isNullOrEmpty()) put("sender", event.sender)
                }.toString()
                val replyUuid = event.quote?.id?.let { "signal:${event.chatId}:$it" }
                val record = TransportMessageRecord(
                    uuid = "signal:${event.chatId}:${event.timestamp}",
                    serverIndex = event.seq,
                    type = msgType,
                    chat = event.chatId,
                    fromMe = event.fromMe,
                    sender = event.sender,
                    body = bodyJson,
                    content = event.text,
                    timestamp = event.timestamp,
                    status = if (event.fromMe) "DELIVERED" else null,
                    replyUuid = replyUuid,
                    deleted = false,
                    transport = MessageTransport.SIGNAL.raw,
                    reactionsJson = null,
                    stickerJson = event.sticker?.encode(),
                    signalAttachmentsJson = event.attachments?.let(SignalAttachmentRef::encodeList),
                    signalTimestamp = event.timestamp,
                    expiresInSeconds = event.expiresInSeconds,
                )
                storage.upsertSignalMessageRecord(record)
            }
            "reaction" -> {
                val targetTs = event.targetTimestamp ?: return
                val emoji = event.emoji ?: return
                val sender = event.sender ?: if (event.fromMe) (_state.value.aci ?: _state.value.account ?: "me") else "unknown"
                storage.applySignalReaction(
                    chatId = event.chatId,
                    targetTimestamp = targetTs,
                    emoji = emoji,
                    sender = sender,
                    timestamp = event.timestamp,
                    remove = event.isRemove == true,
                )
            }
            "edit" -> {
                val targetTs = event.targetTimestamp ?: return
                val newText = event.text ?: return
                storage.applySignalEdit(
                    chatId = event.chatId,
                    targetTimestamp = targetTs,
                    newText = newText,
                    editedAt = event.timestamp,
                )
            }
            "delete" -> {
                val targetTs = event.targetTimestamp ?: return
                storage.applySignalDelete(
                    chatId = event.chatId,
                    targetTimestamp = targetTs,
                )
            }
            "typing" -> {
                val started = event.action.equals("STARTED", ignoreCase = true)
                _state.update { s ->
                    val next = if (started) s.typingChats + event.chatId else s.typingChats - event.chatId
                    s.copy(typingChats = next)
                }
            }
            "receipt" -> {
                // Delivery/read receipts from peers; no-op for storage mutation for now.
            }
        }
    }

    private fun applyLinkStatus(status: SignalLinkStatus) {
        if (status.linked) {
            storage.saveSignalIdentity(status.account, status.aci)
        }
        _state.update {
            it.copy(
                linked = status.linked,
                account = status.account ?: if (status.linked) it.account else null,
                aci = status.aci ?: if (status.linked) it.aci else null,
                error = status.error,
                version = it.version + 1,
            )
        }
    }

    private fun currentCursor(): Long =
        storage.signalCursor().takeIf { it > 0L } ?: _state.value.lastSeq

    private fun saveCursor(seq: Long) {
        if (seq <= 0L) return
        storage.saveSignalCursor(seq)
        _state.update { it.copy(lastSeq = maxOf(it.lastSeq, seq)) }
    }

    private fun bumpVersion() {
        _state.update { it.copy(version = it.version + 1) }
    }
}

/// Process-scoped holder for the active account's [SignalEngine].
/// Activated lazily only when `"signal"` is in `peel.enabled_protocols`.
object SignalRuntime {
    private val _engine = MutableStateFlow<SignalEngine?>(null)
    val engineFlow: StateFlow<SignalEngine?> = _engine.asStateFlow()

    val engine: SignalEngine? get() = _engine.value

    private var boundEndpoint: SignalRelayEndpoint? = null

    fun connectIfAvailable(
        storage: SignalStoragePort,
        baseUrl: String?,
        token: String?,
    ): SignalEngine? {
        val endpoint = if (!baseUrl.isNullOrBlank() && !token.isNullOrBlank()) {
            SignalRelayEndpoint.of(baseUrl, token)
        } else {
            null
        }
        if (endpoint == null) {
            disconnect()
            return null
        }
        val current = _engine.value
        if (current != null && boundEndpoint == endpoint) return current
        current?.stopStream()
        val created = SignalEngine(storage = storage, transport = SignalClient(endpoint))
        boundEndpoint = endpoint
        _engine.value = created
        return created
    }

    fun disconnect() {
        _engine.value?.stopStream()
        _engine.value = null
        boundEndpoint = null
    }
}

/// [MessagingPlugin] implementation for Signal (`:transport-signal`).
class SignalMessagingPlugin(
    private val storage: SignalStoragePort,
    private val transportFactory: ((SignalRelayEndpoint) -> SignalRelayTransport)? = null,
) : MessagingPlugin {
    override val descriptor: MessagingPluginDescriptor = MessagingPluginDescriptor.SIGNAL

    @Volatile
    private var activeFlag: Boolean = false
    override val isActive: Boolean get() = activeFlag

    override suspend fun activate(context: MessagingPluginContext) {
        activeFlag = true
        val engine = if (transportFactory != null && !context.relayBaseUrl.isNullOrBlank() && !context.relayToken.isNullOrBlank()) {
            val ep = SignalRelayEndpoint.of(context.relayBaseUrl!!, context.relayToken!!)
            ep?.let { SignalEngine(storage = storage, transport = transportFactory.invoke(it)) }
        } else {
            SignalRuntime.connectIfAvailable(storage, context.relayBaseUrl, context.relayToken)
        }
        if (engine != null) {
            runCatching { engine.refreshStatus() }
        }
    }

    override suspend fun deactivate() {
        activeFlag = false
        SignalRuntime.disconnect()
    }

    override suspend fun deactivateAndWipe() {
        activeFlag = false
        val current = SignalRuntime.engine
        if (current != null) {
            runCatching { current.unlink() }
        }
        SignalRuntime.disconnect()
        storage.wipeSignalData()
    }

    override suspend fun sendText(chatId: String, text: String, replyTo: String?) {
        val engine = SignalRuntime.engine ?: throw IllegalStateException("Signal is not connected")
        engine.sendMessage(chatId = chatId, text = text)
    }

    override suspend fun deleteMessage(chatId: String, targetId: String) {
        val engine = SignalRuntime.engine ?: throw IllegalStateException("Signal is not connected")
        val ts = targetId.toLongOrNull() ?: throw IllegalArgumentException("Invalid Signal message timestamp")
        engine.deleteMessage(chatId = chatId, targetTimestamp = ts)
    }

    override suspend fun downloadMedia(messageId: Long, attachmentId: String, suggestedFilename: String?): File {
        val engine = SignalRuntime.engine ?: throw IllegalStateException("Signal is not connected")
        return engine.downloadAttachment(messageId, attachmentId, suggestedFilename)
    }
}
