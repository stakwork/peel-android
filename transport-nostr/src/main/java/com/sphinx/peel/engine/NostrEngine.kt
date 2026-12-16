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

/// Observable UI state for the Nostr relay connection and account.
data class NostrState(
    val configured: Boolean = false,
    val connected: Boolean = false,
    val streamConnected: Boolean = false,
    val pubkey: String? = null,
    val npub: String? = null,
    val mode: String? = null,
    val relays: List<String> = emptyList(),
    val blossomServers: List<String> = emptyList(),
    val connectingBunker: Boolean = false,
    val nostrConnectUri: String? = null,
    val error: String? = null,
    val lastSeq: Long = 0L,
    val version: Long = 0L,
)

/// Manages Nostr authentication (`nsec`/seed/generate + NIP-46 `bunker://`/QR),
/// chat/contact/group sync, cursor catch-up, live WebSocket streaming, NIP-29 relay
/// groups, and all-format encrypted messaging against Peel Home's `/nostr/*` relay,
/// writing through [NostrStoragePort].
class NostrEngine(
    private val storage: NostrStoragePort,
    private val transport: NostrRelayTransport,
    private val scope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.IO),
    private val sleep: suspend (Long) -> Unit = { delay(it) },
) {
    private val _state = MutableStateFlow(
        NostrState(
            configured = true,
            connected = storage.nostrPubkey()?.isNotBlank() == true,
            pubkey = storage.nostrPubkey()?.takeIf { it.isNotBlank() },
            npub = storage.nostrNpub()?.takeIf { it.isNotBlank() },
            mode = storage.nostrMode()?.takeIf { it.isNotBlank() },
            lastSeq = storage.nostrCursor(),
        ),
    )
    val state: StateFlow<NostrState> = _state.asStateFlow()

    private var streamJob: Job? = null
    private var bunkerPollJob: Job? = null

    /// Refreshes auth status from the relay, syncing chats and events if connected.
    suspend fun refreshStatus(): NostrAuthStatus {
        val status = transport.authStatus()
        applyAuthStatus(status)
        if (status.connected) {
            runCatching { syncChats() }
            runCatching { catchUp() }
            startStream()
        }
        return status
    }

    /// Signs in with an existing `nsec`, 64-char hex key, 12-word NIP-06 mnemonic,
    /// or generates a brand new key pair on Peel Home.
    suspend fun signInWithKey(
        nsec: String? = null,
        hex: String? = null,
        mnemonic: String? = null,
        generate: Boolean = false,
    ): NostrKeyAuthResult {
        bunkerPollJob?.cancel()
        _state.update { it.copy(error = null, connectingBunker = false, nostrConnectUri = null) }
        return try {
            val result = transport.authWithKey(nsec = nsec, hex = hex, mnemonic = mnemonic, generate = generate)
            persistIdentity(result.pubkey, result.npub, result.mode)
            _state.update {
                it.copy(
                    connected = result.connected,
                    pubkey = result.pubkey,
                    npub = result.npub,
                    mode = result.mode,
                    error = null,
                    version = it.version + 1,
                )
            }
            if (result.connected) {
                runCatching { refreshStatus() }
            }
            result
        } catch (e: Exception) {
            _state.update { it.copy(error = e.message ?: "Could not sign in to Nostr") }
            throw e
        }
    }

    /// Signs in via a NIP-46 `bunker://` URI.
    suspend fun signInWithBunkerUri(uri: String): NostrBunkerAuthResult {
        bunkerPollJob?.cancel()
        _state.update { it.copy(connectingBunker = true, error = null) }
        return try {
            val result = transport.authWithBunker(uri = uri.trim(), startQr = false)
            if (result.connected && !result.pubkey.isNullOrBlank()) {
                persistIdentity(result.pubkey, result.npub, result.mode)
            }
            _state.update {
                it.copy(
                    connected = result.connected,
                    pubkey = result.pubkey ?: it.pubkey,
                    npub = result.npub ?: it.npub,
                    mode = result.mode,
                    connectingBunker = false,
                    nostrConnectUri = null,
                    error = null,
                    version = it.version + 1,
                )
            }
            if (result.connected) {
                runCatching { refreshStatus() }
            }
            result
        } catch (e: Exception) {
            _state.update { it.copy(connectingBunker = false, error = e.message ?: "Could not connect NIP-46 bunker") }
            throw e
        }
    }

    /// Starts a NIP-46 `nostrconnect://` QR handshake and polls `/nostr/auth/status` until connected.
    suspend fun startBunkerQr(relays: List<String>? = null, name: String = "Peel Android"): String {
        bunkerPollJob?.cancel()
        _state.update { it.copy(connectingBunker = true, error = null) }
        return try {
            val started = transport.authWithBunker(uri = null, startQr = true, relays = relays, name = name)
            val qrUri = started.nostrConnectUri.orEmpty()
            _state.update { it.copy(nostrConnectUri = qrUri.takeIf { s -> s.isNotEmpty() }, connectingBunker = true, error = null) }
            bunkerPollJob = scope.launch {
                val deadline = System.currentTimeMillis() + 180_000L
                while (isActive && System.currentTimeMillis() < deadline) {
                    sleep(2_000L)
                    val status = runCatching { transport.authStatus() }.getOrNull() ?: continue
                    applyAuthStatus(status)
                    if (status.connected) {
                        _state.update { it.copy(connectingBunker = false, nostrConnectUri = null) }
                        runCatching { syncChats() }
                        runCatching { catchUp() }
                        startStream()
                        return@launch
                    }
                    if (!status.error.isNullOrBlank()) {
                        _state.update { it.copy(connectingBunker = false, error = status.error) }
                        return@launch
                    }
                }
                _state.update { it.copy(connectingBunker = false) }
            }
            qrUri
        } catch (e: Exception) {
            _state.update { it.copy(connectingBunker = false, error = e.message ?: "Could not start NIP-46 QR") }
            throw e
        }
    }

    /// Updates relay and/or Blossom media server URLs on Peel Home.
    suspend fun updateConfig(relays: List<String>? = null, blossomServers: List<String>? = null): NostrConfigResult {
        val updated = transport.updateConfig(relays = relays, blossomServers = blossomServers)
        _state.update {
            it.copy(
                relays = updated.relays,
                blossomServers = updated.blossomServers,
                error = null,
                version = it.version + 1,
            )
        }
        return updated
    }

    /// Signs out of Nostr on Peel Home and stops the live stream.
    suspend fun logout() {
        bunkerPollJob?.cancel()
        stopStream()
        transport.logout()
        storage.clearNostrIdentity()
        _state.update {
            it.copy(
                connected = false,
                streamConnected = false,
                pubkey = null,
                npub = null,
                mode = null,
                connectingBunker = false,
                nostrConnectUri = null,
                error = null,
                version = it.version + 1,
            )
        }
    }

    /// Fetches all Nostr contacts, NIP-17 private group DMs, and joined NIP-29 groups from `/nostr/chats`
    /// and upserts them into storage.
    suspend fun syncChats(): List<NostrChatSummary> {
        val chats = transport.listChats()
        for (chat in chats) {
            storage.upsertNostrContact(
                chatId = chat.chatId,
                alias = chat.resolvedName,
                photoUrl = chat.picture,
                isGroup = chat.isGroup,
            )
        }
        bumpVersion()
        return chats
    }

    /// Discovers NIP-29 relay-hosted groups on [relay].
    suspend fun listNip29Groups(relay: String): NostrNip29GroupList = transport.listNip29Groups(relay)

    /// Joins a NIP-29 relay-hosted group and upserts it into storage immediately.
    suspend fun joinNip29Group(
        relay: String,
        groupId: String,
        inviteCode: String? = null,
        name: String? = null,
    ): NostrNip29JoinResult {
        val joined = transport.joinNip29Group(relay = relay, groupId = groupId, inviteCode = inviteCode, name = name)
        storage.upsertNostrContact(
            chatId = joined.chatId,
            alias = joined.group?.name ?: name ?: groupId,
            photoUrl = joined.group?.picture,
            isGroup = true,
        )
        bumpVersion()
        return joined
    }

    /// Leaves a joined NIP-29 relay-hosted group.
    suspend fun leaveNip29Group(chatId: String): NostrNip29LeaveResult {
        val result = transport.leaveNip29Group(chatId)
        bumpVersion()
        return result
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

    /// Starts the live WebSocket event stream (`WSS /nostr/stream?after=<cursor>`) with exponential backoff.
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
                            is NostrStreamFrame.Status -> {
                                _state.update { it.copy(streamConnected = true, error = null) }
                                applyAuthStatus(frame.status)
                            }
                            is NostrStreamFrame.Event -> {
                                _state.update { it.copy(streamConnected = true, error = null) }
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
                    _state.update { it.copy(streamConnected = false, error = e.message) }
                }
                _state.update { it.copy(streamConnected = false) }
                if (!isActive) break
                sleep(backoffMs)
                backoffMs = (backoffMs * 2L).coerceAtMost(30_000L)
            }
        }
    }

    fun stopStream() {
        bunkerPollJob?.cancel()
        bunkerPollJob = null
        streamJob?.cancel()
        streamJob = null
        _state.update { it.copy(streamConnected = false) }
    }

    /// Sends a Nostr message (text, reply, encrypted local attachment files, or NIP-30 custom emojis)
    /// and stores the sent message immediately in storage.
    suspend fun sendMessage(
        chatId: String,
        text: String? = null,
        replyTo: String? = null,
        localAttachments: List<LocalAttachment> = emptyList(),
        customEmojis: List<NostrCustomEmoji> = emptyList(),
        legacyNip04Fallback: Boolean = false,
    ): NostrSendResult {
        val uploadedRefs = mutableListOf<SignalAttachmentRef>()
        val uploadedIds = mutableListOf<String>()
        for (item in localAttachments) {
            val uploaded = transport.uploadAttachment(item.bytes, item.mimeType, item.filename)
            uploadedIds.add(uploaded.id)
            uploadedRefs.add(
                SignalAttachmentRef(
                    id = uploaded.id,
                    url = uploaded.url,
                    mimeType = uploaded.mimeType,
                    filename = uploaded.filename ?: item.filename,
                    size = uploaded.size,
                    voiceNote = item.mimeType.startsWith("audio/", ignoreCase = true),
                    sha256 = uploaded.sha256,
                ),
            )
        }
        val result = transport.sendMessage(
            chatId = chatId,
            text = text,
            replyTo = replyTo,
            attachments = uploadedIds,
            customEmojis = customEmojis,
            legacyNip04Fallback = legacyNip04Fallback,
        )
        val localEvent = NostrEvent(
            seq = result.seq,
            type = "message",
            protocol = result.protocol,
            chatId = result.chatId.ifEmpty { chatId },
            nostrEventId = result.eventId.takeIf { it.isNotEmpty() },
            senderPubkey = _state.value.pubkey,
            fromMe = true,
            timestamp = System.currentTimeMillis(),
            text = text,
            replyTo = replyTo,
            attachments = uploadedRefs.takeIf { it.isNotEmpty() },
            customEmojis = customEmojis.takeIf { it.isNotEmpty() },
        )
        applyEvent(localEvent)
        if (result.seq > currentCursor()) saveCursor(result.seq)
        bumpVersion()
        return result
    }

    /// Sends a NIP-25 emoji reaction on a Nostr message and records it locally.
    suspend fun sendReaction(
        chatId: String,
        targetEventId: String,
        emoji: String,
        targetPubkey: String? = null,
    ): NostrActionResult {
        val result = transport.sendReaction(chatId, targetEventId, emoji, targetPubkey)
        storage.applyNostrReaction(
            chatId = chatId,
            targetEventId = targetEventId,
            emoji = emoji,
            sender = _state.value.pubkey ?: "me",
            timestamp = System.currentTimeMillis(),
        )
        if (result.seq > currentCursor()) saveCursor(result.seq)
        bumpVersion()
        return result
    }

    /// Sends a NIP-09 remote delete for a Nostr message and marks it deleted locally.
    suspend fun deleteMessage(chatId: String, targetEventId: String): NostrActionResult {
        val result = transport.deleteMessage(chatId, targetEventId)
        storage.applyNostrDelete(chatId, targetEventId)
        if (result.seq > currentCursor()) saveCursor(result.seq)
        bumpVersion()
        return result
    }

    /// Marks a Nostr chat read locally (advancing `chatState.lastRead`).
    fun markRead(chatId: String) {
        val highest = storage.highestNostrIndex(chatId)
        if (highest != null && storage.markNostrRead(chatId, highest)) {
            bumpVersion()
        }
    }

    /// Downloads a decrypted Nostr attachment from `/nostr/attachments/:id` into `storage.nostrMediaDir()`
    /// and updates the message row.
    suspend fun downloadAttachment(
        messageId: Long,
        attachmentId: String,
        suggestedFilename: String? = null,
    ): File = withContext(Dispatchers.IO) {
        require(NostrClient.isValidAttachmentId(attachmentId)) { "invalid Nostr attachment ID" }
        val dir = storage.nostrMediaDir()
        val downloaded = transport.downloadAttachment(attachmentId)
        val ext = (downloaded.filename ?: suggestedFilename)
            ?.substringAfterLast('.', "")
            ?.takeIf { it.isNotEmpty() && it.length <= 10 && it.all(Char::isLetterOrDigit) }
        val fileName = if (ext != null) "$attachmentId.$ext" else attachmentId
        val target = File(dir, fileName)
        target.writeBytes(downloaded.bytes)
        storage.updateNostrAttachmentLocalPath(messageId, attachmentId, target.absolutePath)
        bumpVersion()
        target
    }

    /// Applies one canonical [NostrEvent] to storage. Public for direct unit testing.
    fun applyEvent(event: NostrEvent) {
        when (event.type) {
            "message" -> {
                storage.upsertNostrContact(
                    chatId = event.chatId,
                    alias = null,
                    isGroup = NostrChatId.isGroup(event.chatId),
                    addedAt = event.timestamp,
                )
                val hasAttachments = !event.attachments.isNullOrEmpty()
                val msgType = if (hasAttachments) 6 else 0
                val replyUuid = event.replyTo?.takeIf { it.isNotBlank() }?.let { "nostr:$it" }
                val bodyJson = JSONObject().apply {
                    if (!event.text.isNullOrEmpty()) put("content", event.text)
                    if (!event.senderPubkey.isNullOrEmpty()) put("sender", event.senderPubkey)
                    if (!event.protocol.isNullOrEmpty()) put("nostrProtocol", event.protocol)
                    if (replyUuid != null) put("replyUuid", replyUuid)
                }.toString()
                val uuid = event.nostrEventId?.takeIf { it.isNotBlank() }?.let { "nostr:$it" }
                    ?: "nostr:${event.chatId}:${event.timestamp}:${event.seq}"
                val record = TransportMessageRecord(
                    uuid = uuid,
                    serverIndex = event.seq,
                    type = msgType,
                    chat = event.chatId,
                    fromMe = event.fromMe,
                    sender = event.senderPubkey,
                    body = bodyJson,
                    content = event.text,
                    timestamp = event.timestamp,
                    status = if (event.fromMe) "DELIVERED" else null,
                    replyUuid = replyUuid,
                    deleted = false,
                    transport = MessageTransport.NOSTR.raw,
                    reactionsJson = null,
                    stickerJson = event.customEmojis?.let(NostrCustomEmoji::encodeList),
                    signalAttachmentsJson = event.attachments?.let(SignalAttachmentRef::encodeList),
                    signalTimestamp = event.timestamp,
                    nostrEventId = event.nostrEventId,
                )
                storage.upsertNostrMessageRecord(record)
            }
            "reaction" -> {
                val targetId = event.targetEventId ?: return
                val emoji = event.emoji ?: "+"
                val sender = event.senderPubkey ?: if (event.fromMe) (_state.value.pubkey ?: "me") else "unknown"
                storage.applyNostrReaction(
                    chatId = event.chatId,
                    targetEventId = targetId,
                    emoji = emoji,
                    sender = sender,
                    timestamp = event.timestamp,
                )
            }
            "delete" -> {
                val targetId = event.targetEventId ?: return
                storage.applyNostrDelete(event.chatId, targetId)
            }
        }
    }

    private fun applyAuthStatus(status: NostrAuthStatus) {
        if (status.connected && !status.pubkey.isNullOrBlank()) {
            persistIdentity(status.pubkey, status.npub, status.mode)
        }
        _state.update {
            it.copy(
                connected = status.connected,
                pubkey = status.pubkey ?: if (status.connected) it.pubkey else null,
                npub = status.npub ?: if (status.connected) it.npub else null,
                mode = status.mode ?: if (status.connected) it.mode else null,
                relays = if (status.relays.isNotEmpty() || !status.connected) status.relays else it.relays,
                blossomServers = if (status.blossomServers.isNotEmpty() || !status.connected) status.blossomServers else it.blossomServers,
                error = status.error,
                version = it.version + 1,
            )
        }
    }

    private fun persistIdentity(pubkey: String?, npub: String?, mode: String?) {
        storage.saveNostrIdentity(pubkey, npub, mode)
    }

    private fun currentCursor(): Long =
        storage.nostrCursor().takeIf { it > 0L } ?: _state.value.lastSeq

    private fun saveCursor(seq: Long) {
        if (seq <= 0L) return
        storage.saveNostrCursor(seq)
        _state.update { it.copy(lastSeq = maxOf(it.lastSeq, seq)) }
    }

    private fun bumpVersion() {
        _state.update { it.copy(version = it.version + 1) }
    }
}

/// Process-scoped holder for the active account's [NostrEngine], mirroring [SignalRuntime].
/// Activated lazily only when `"nostr"` is in `peel.enabled_protocols`.
object NostrRuntime {
    private val _engine = MutableStateFlow<NostrEngine?>(null)
    val engineFlow: StateFlow<NostrEngine?> = _engine.asStateFlow()

    val engine: NostrEngine? get() = _engine.value

    private var boundEndpoint: NostrRelayEndpoint? = null

    fun connectIfAvailable(
        storage: NostrStoragePort,
        baseUrl: String?,
        token: String?,
    ): NostrEngine? {
        val endpoint = if (!baseUrl.isNullOrBlank() && !token.isNullOrBlank()) {
            NostrRelayEndpoint.of(baseUrl, token)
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
        val created = NostrEngine(storage = storage, transport = NostrClient(endpoint))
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

/// [MessagingPlugin] implementation for Nostr (`:transport-nostr`).
class NostrMessagingPlugin(
    private val storage: NostrStoragePort,
    private val transportFactory: ((NostrRelayEndpoint) -> NostrRelayTransport)? = null,
) : MessagingPlugin {
    override val descriptor: MessagingPluginDescriptor = MessagingPluginDescriptor.NOSTR

    @Volatile
    private var activeFlag: Boolean = false
    override val isActive: Boolean get() = activeFlag

    override suspend fun activate(context: MessagingPluginContext) {
        activeFlag = true
        val engine = if (transportFactory != null && !context.relayBaseUrl.isNullOrBlank() && !context.relayToken.isNullOrBlank()) {
            val ep = NostrRelayEndpoint.of(context.relayBaseUrl!!, context.relayToken!!)
            ep?.let { NostrEngine(storage = storage, transport = transportFactory.invoke(it)) }
        } else {
            NostrRuntime.connectIfAvailable(storage, context.relayBaseUrl, context.relayToken)
        }
        if (engine != null) {
            runCatching { engine.refreshStatus() }
        }
    }

    override suspend fun deactivate() {
        activeFlag = false
        NostrRuntime.disconnect()
    }

    override suspend fun deactivateAndWipe() {
        activeFlag = false
        val current = NostrRuntime.engine
        if (current != null) {
            runCatching { current.logout() }
        }
        NostrRuntime.disconnect()
        storage.wipeNostrData()
    }

    override suspend fun sendText(chatId: String, text: String, replyTo: String?) {
        val engine = NostrRuntime.engine ?: throw IllegalStateException("Nostr is not connected")
        engine.sendMessage(chatId = chatId, text = text, replyTo = replyTo)
    }

    override suspend fun react(chatId: String, targetId: String, emoji: String) {
        val engine = NostrRuntime.engine ?: throw IllegalStateException("Nostr is not connected")
        engine.sendReaction(chatId = chatId, targetEventId = targetId, emoji = emoji)
    }

    override suspend fun deleteMessage(chatId: String, targetId: String) {
        val engine = NostrRuntime.engine ?: throw IllegalStateException("Nostr is not connected")
        engine.deleteMessage(chatId = chatId, targetEventId = targetId)
    }

    override suspend fun downloadMedia(messageId: Long, attachmentId: String, suggestedFilename: String?): File {
        val engine = NostrRuntime.engine ?: throw IllegalStateException("Nostr is not connected")
        return engine.downloadAttachment(messageId, attachmentId, suggestedFilename)
    }
}
