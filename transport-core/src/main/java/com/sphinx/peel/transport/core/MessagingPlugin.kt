package com.sphinx.peel.transport.core

import com.sphinx.peel.engine.MessageTransport
import java.io.File
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/// Identifier for an opt-in messaging protocol plugin (plan.md Contracts §2),
/// matching `PeelCore`'s `MessagingProtocolID` raw values (`"signal"`, `"nostr"`).
enum class MessagingProtocolID(val raw: String) {
    SIGNAL("signal"),
    NOSTR("nostr"),
    ;

    fun toMessageTransport(): MessageTransport = when (this) {
        SIGNAL -> MessageTransport.SIGNAL
        NOSTR -> MessageTransport.NOSTR
    }

    companion object {
        val ALL: List<MessagingProtocolID> = entries.toList()

        fun fromRaw(raw: String?): MessagingProtocolID? = when (raw?.trim()?.lowercase()) {
            SIGNAL.raw -> SIGNAL
            NOSTR.raw -> NOSTR
            else -> null
        }

        fun fromTransport(transport: MessageTransport): MessagingProtocolID? = when (transport) {
            MessageTransport.SIGNAL -> SIGNAL
            MessageTransport.NOSTR -> NOSTR
            MessageTransport.SPHINX -> null
        }
    }
}

/// Account-synced opt-in protocol list (`peel.enabled_protocols`, plan.md Contracts §1),
/// wire-compatible with `PeelCore`'s `EnabledProtocols`:
/// `{"protocols":["signal","nostr"],"updatedAt":1796999000000}`.
///
/// Default is empty (`protocols = []`, pure Sphinx).
data class EnabledProtocols(
    val protocols: List<MessagingProtocolID> = emptyList(),
    val updatedAt: Long = 0L,
) {
    val protocolSet: Set<MessagingProtocolID> get() = protocols.toSet()

    val isEmpty: Boolean get() = protocols.isEmpty()

    fun isEnabled(id: MessagingProtocolID): Boolean = id in protocols

    fun withEnabled(id: MessagingProtocolID, nowMs: Long = System.currentTimeMillis()): EnabledProtocols {
        val next = canonicalize(protocols + id)
        return EnabledProtocols(protocols = next, updatedAt = maxOf(nowMs, updatedAt + 1L))
    }

    fun withDisabled(id: MessagingProtocolID, nowMs: Long = System.currentTimeMillis()): EnabledProtocols {
        val next = canonicalize(protocols.filterNot { it == id })
        return EnabledProtocols(protocols = next, updatedAt = maxOf(nowMs, updatedAt + 1L))
    }

    /// Encodes to exact wire JSON matching `PeelCore`:
    /// `{"protocols":["signal","nostr"],"updatedAt":1796999000000}`.
    fun encode(): String {
        val items = canonicalize(protocols).joinToString(",") { "\"${it.raw}\"" }
        return """{"protocols":[$items],"updatedAt":$updatedAt}"""
    }

    companion object {
        /// Preference key synced in Peel's encrypted `Preferences` file.
        const val PREFERENCE_KEY = "peel.enabled_protocols"

        val EMPTY = EnabledProtocols(protocols = emptyList(), updatedAt = 0L)

        fun canonicalize(ids: Collection<MessagingProtocolID>): List<MessagingProtocolID> =
            MessagingProtocolID.ALL.filter { it in ids }

        /// Pure-Kotlin parser for `{"protocols":[...],"updatedAt":<ms>}` (no `org.json`
        /// dependency so it runs identically in plain JVM tests and on Android).
        fun decode(raw: String?): EnabledProtocols? {
            if (raw.isNullOrBlank()) return null
            val trimmed = raw.trim()
            if (!trimmed.startsWith("{") || !trimmed.endsWith("}")) return null

            val protocolsMatch = PROTOCOLS_ARRAY_REGEX.find(trimmed) ?: return null
            val arrayBody = protocolsMatch.groupValues[1]
            val parsedIds = mutableListOf<MessagingProtocolID>()
            for (m in QUOTED_STRING_REGEX.findAll(arrayBody)) {
                MessagingProtocolID.fromRaw(m.groupValues[1])?.let(parsedIds::add)
            }

            val updatedAtMatch = UPDATED_AT_REGEX.find(trimmed)
            val updatedAt = updatedAtMatch?.groupValues?.get(1)?.toLongOrNull() ?: 0L

            return EnabledProtocols(
                protocols = canonicalize(parsedIds),
                updatedAt = updatedAt.coerceAtLeast(0L),
            )
        }

        private val PROTOCOLS_ARRAY_REGEX = Regex(""""protocols"\s*:\s*\[([^\]]*)\]""")
        private val QUOTED_STRING_REGEX = Regex(""""([^"\\]*)"""")
        private val UPDATED_AT_REGEX = Regex(""""updatedAt"\s*:\s*(-?\d+)""")
    }
}

/// Pure last-write-wins merge and one-time upgrade seeding for `peel.enabled_protocols`
/// (plan.md Contracts §1, matching `PeelCore`'s `Engine+Account.swift`).
object EnabledProtocolsSync {
    data class MergeResult(
        val local: EnabledProtocols,
        val changedLocal: Boolean,
        val shouldUpload: Boolean,
        val dateSeconds: Long,
    )

    /// Merges local `EnabledProtocols` against a remote `peel.enabled_protocols` entry
    /// from `PreferencesFile`, using last-write-wins by millisecond `updatedAt` (falling back
    /// to whole-second preference item date when `updatedAt == 0`).
    fun merge(
        local: EnabledProtocols?,
        remoteRaw: String?,
        remoteDateSeconds: Long?,
    ): MergeResult {
        val remote = EnabledProtocols.decode(remoteRaw)?.let { decoded ->
            if (decoded.updatedAt > 0L) decoded
            else decoded.copy(updatedAt = (remoteDateSeconds ?: 0L) * 1000L)
        }

        if (local == null && remote == null) {
            return MergeResult(
                local = EnabledProtocols.EMPTY,
                changedLocal = false,
                shouldUpload = false,
                dateSeconds = 0L,
            )
        }
        if (local == null && remote != null) {
            return MergeResult(
                local = remote,
                changedLocal = true,
                shouldUpload = false,
                dateSeconds = remote.updatedAt / 1000L,
            )
        }
        if (local != null && remote == null) {
            val dateSec = local.updatedAt / 1000L
            return MergeResult(
                local = local,
                changedLocal = false,
                shouldUpload = local.updatedAt > 0L || local.protocols.isNotEmpty(),
                dateSeconds = dateSec,
            )
        }

        val loc = local!!
        val rem = remote!!
        return when {
            rem.updatedAt > loc.updatedAt -> MergeResult(
                local = rem,
                changedLocal = rem.protocols != loc.protocols || rem.updatedAt != loc.updatedAt,
                shouldUpload = false,
                dateSeconds = rem.updatedAt / 1000L,
            )
            loc.updatedAt > rem.updatedAt -> MergeResult(
                local = loc,
                changedLocal = false,
                shouldUpload = true,
                dateSeconds = loc.updatedAt / 1000L,
            )
            loc.protocols != rem.protocols -> {
                // Deterministic tie-breaker when timestamps match exactly: union.
                val merged = EnabledProtocols(
                    protocols = EnabledProtocols.canonicalize(loc.protocols + rem.protocols),
                    updatedAt = loc.updatedAt,
                )
                MergeResult(
                    local = merged,
                    changedLocal = merged.protocols != loc.protocols,
                    shouldUpload = merged.protocols != rem.protocols,
                    dateSeconds = merged.updatedAt / 1000L,
                )
            }
            else -> MergeResult(
                local = loc,
                changedLocal = false,
                shouldUpload = false,
                dateSeconds = loc.updatedAt / 1000L,
            )
        }
    }

    /// One-time upgrade seeding (plan.md Contracts §1): if an existing device already has
    /// a linked Signal account or connected Nostr pubkey and has not yet migrated, returns
    /// an updated [EnabledProtocols] including those protocols; otherwise returns null.
    fun migrateExistingProtocolsIfNeeded(
        current: EnabledProtocols?,
        alreadyMigrated: Boolean,
        hasLinkedSignal: Boolean,
        hasConnectedNostr: Boolean,
        nowMs: Long = System.currentTimeMillis(),
    ): EnabledProtocols? {
        if (alreadyMigrated) return null
        val seed = buildList {
            if (hasLinkedSignal) add(MessagingProtocolID.SIGNAL)
            if (hasConnectedNostr) add(MessagingProtocolID.NOSTR)
        }
        if (seed.isEmpty()) return null
        val base = current ?: EnabledProtocols.EMPTY
        val merged = EnabledProtocols.canonicalize(base.protocols + seed)
        if (merged == base.protocols && current != null) return null
        return EnabledProtocols(
            protocols = merged,
            updatedAt = maxOf(nowMs, base.updatedAt + 1L),
        )
    }
}

/// Static capability flags for a messaging protocol plugin.
data class MessagingPluginCapabilities(
    val supportsGroups: Boolean = true,
    val supportsReactions: Boolean = true,
    val supportsEdits: Boolean = false,
    val supportsDeletes: Boolean = true,
    val supportsMedia: Boolean = true,
    val supportsReplies: Boolean = true,
    val supportsReceipts: Boolean = false,
)

/// Static metadata describing a messaging protocol in the Profile catalog
/// (zero runtime cost — never instantiates the plugin).
data class MessagingPluginDescriptor(
    val id: MessagingProtocolID,
    val displayName: String,
    val tagline: String,
    val icon: String,
    val requiresSidecar: Boolean,
    val capabilities: MessagingPluginCapabilities = MessagingPluginCapabilities(),
) {
    companion object {
        val SIGNAL = MessagingPluginDescriptor(
            id = MessagingProtocolID.SIGNAL,
            displayName = "Signal",
            tagline = "Link your Signal account via Peel Home for unified DMs and groups.",
            icon = "signal",
            requiresSidecar = true,
            capabilities = MessagingPluginCapabilities(
                supportsGroups = true,
                supportsReactions = true,
                supportsEdits = true,
                supportsDeletes = true,
                supportsMedia = true,
                supportsReplies = true,
                supportsReceipts = true,
            ),
        )

        val NOSTR = MessagingPluginDescriptor(
            id = MessagingProtocolID.NOSTR,
            displayName = "Nostr",
            tagline = "Private NIP-17 DMs and NIP-29 relay groups over your Nostr identity.",
            icon = "nostr",
            requiresSidecar = true,
            capabilities = MessagingPluginCapabilities(
                supportsGroups = true,
                supportsReactions = true,
                supportsEdits = false,
                supportsDeletes = true,
                supportsMedia = true,
                supportsReplies = true,
                supportsReceipts = false,
            ),
        )

        val BUILT_IN: List<MessagingPluginDescriptor> = listOf(SIGNAL, NOSTR)
    }
}

/// Runtime context supplied to [MessagingPlugin.activate] when a protocol is enabled.
data class MessagingPluginContext(
    val relayBaseUrl: String? = null,
    val relayToken: String? = null,
    val mediaDir: File? = null,
)

/// Local attachment bytes queued for upload over a messaging plugin.
data class LocalAttachment(
    val bytes: ByteArray,
    val mimeType: String,
    val filename: String? = null,
)

/// Transport-agnostic message payload persisted by a protocol plugin through its storage port.
data class TransportMessageRecord(
    val chat: String,
    val sender: String?,
    val body: String?,
    val content: String?,
    val timestamp: Long?,
    val type: Int = 0,
    val fromMe: Boolean = false,
    val serverIndex: Long? = null,
    val uuid: String? = null,
    val replyUuid: String? = null,
    val deleted: Boolean = false,
    val status: String? = null,
    val transport: String,
    val signalTimestamp: Long? = null,
    val reactionsJson: String? = null,
    val signalAttachmentsJson: String? = null,
    val stickerJson: String? = null,
    val expiresInSeconds: Int? = null,
    val nostrEventId: String? = null,
)

/// Minimal incoming-message summary returned by a storage port when sending read receipts.
data class IncomingTransportMessage(
    val id: Long,
    val fromMe: Boolean,
    val transport: String,
    val signalTimestamp: Long?,
    val timestamp: Long?,
)

/// Contract implemented by every opt-in messaging protocol plugin (`:transport-signal`,
/// `:transport-nostr`) behind [ProtocolRegistry] (plan.md Contracts §2).
interface MessagingPlugin {
    val descriptor: MessagingPluginDescriptor
    val isActive: Boolean

    /// Called only when [descriptor.id] is in `peel.enabled_protocols`.
    suspend fun activate(context: MessagingPluginContext)

    /// Stops sockets/polling without wiping local data (used on account switch / lock).
    suspend fun deactivate()

    /// Stops sockets/polling, unlinks/logs out on the relay (best-effort), and wipes all
    /// local protocol contacts, messages, FTS5 index, `contact_link` references, cursors,
    /// credentials, and cached media (plan.md `d3 = b`).
    suspend fun deactivateAndWipe()

    /// Dispatches a plain text message through the active plugin.
    suspend fun sendText(chatId: String, text: String, replyTo: String? = null) {
        throw UnsupportedOperationException("${descriptor.displayName} plugin does not support sendText")
    }

    /// Dispatches an emoji reaction through the active plugin.
    suspend fun react(chatId: String, targetId: String, emoji: String) {
        throw UnsupportedOperationException("${descriptor.displayName} plugin does not support react")
    }

    /// Dispatches a remote delete through the active plugin.
    suspend fun deleteMessage(chatId: String, targetId: String) {
        throw UnsupportedOperationException("${descriptor.displayName} plugin does not support deleteMessage")
    }

    /// Downloads a remote media attachment into local cache.
    suspend fun downloadMedia(messageId: Long, attachmentId: String, suggestedFilename: String? = null): File {
        throw UnsupportedOperationException("${descriptor.displayName} plugin does not support downloadMedia")
    }
}

/// Manages registered plugin factories and active plugin instances (plan.md Contracts §2).
///
/// Guarantees the zero-overhead invariant: a plugin factory is NEVER invoked until its
/// [MessagingProtocolID] is enabled, and removing a protocol always calls
/// [MessagingPlugin.deactivateAndWipe] before discarding the instance.
class ProtocolRegistry {
    private data class Registration(
        val descriptor: MessagingPluginDescriptor,
        val factory: () -> MessagingPlugin,
    )

    private val mutex = Mutex()
    private val registrations = linkedMapOf<MessagingProtocolID, Registration>()
    private val active = linkedMapOf<MessagingProtocolID, MessagingPlugin>()
    private val _activeIds = MutableStateFlow<Set<MessagingProtocolID>>(emptySet())

    val activeIdsFlow: StateFlow<Set<MessagingProtocolID>> = _activeIds.asStateFlow()

    /// Registers a lazy plugin factory. Does NOT instantiate the plugin.
    fun register(descriptor: MessagingPluginDescriptor, factory: () -> MessagingPlugin) {
        synchronized(registrations) {
            registrations[descriptor.id] = Registration(descriptor, factory)
        }
    }

    /// All registered plugin descriptors in canonical order.
    fun descriptors(): List<MessagingPluginDescriptor> = synchronized(registrations) {
        MessagingProtocolID.ALL.mapNotNull { registrations[it]?.descriptor }
    }

    fun descriptor(id: MessagingProtocolID): MessagingPluginDescriptor? = synchronized(registrations) {
        registrations[id]?.descriptor
    }

    fun activePlugin(id: MessagingProtocolID): MessagingPlugin? = synchronized(active) {
        active[id]
    }

    fun activeIds(): Set<MessagingProtocolID> = synchronized(active) {
        active.keys.toSet()
    }

    fun isActive(id: MessagingProtocolID): Boolean = synchronized(active) {
        active.containsKey(id)
    }

    /// Reconciles active plugin instances against the desired [enabled] set:
    /// - Instantiates and activates newly enabled plugins.
    /// - Deactivates (and wipes when [wipeOnRemove] is true) removed plugins.
    /// - Never instantiates plugins outside [enabled].
    suspend fun syncEnabled(
        enabled: Set<MessagingProtocolID>,
        contextProvider: (MessagingProtocolID) -> MessagingPluginContext,
        wipeOnRemove: Boolean = true,
    ) = mutex.withLock {
        val currentIds = synchronized(active) { active.keys.toList() }
        for (id in currentIds) {
            if (id !in enabled) {
                val plugin = synchronized(active) { active.remove(id) }
                if (plugin != null) {
                    if (wipeOnRemove) plugin.deactivateAndWipe() else plugin.deactivate()
                }
            }
        }
        for (id in MessagingProtocolID.ALL) {
            if (id !in enabled) continue
            val existing = synchronized(active) { active[id] }
            if (existing != null) continue
            val reg = synchronized(registrations) { registrations[id] } ?: continue
            val instance = reg.factory()
            instance.activate(contextProvider(id))
            synchronized(active) { active[id] = instance }
        }
        _activeIds.value = activeIds()
    }

    /// Enables and activates a single protocol plugin.
    suspend fun enable(
        id: MessagingProtocolID,
        context: MessagingPluginContext,
    ): MessagingPlugin? = mutex.withLock {
        val existing = synchronized(active) { active[id] }
        if (existing != null) {
            existing.activate(context)
            return@withLock existing
        }
        val reg = synchronized(registrations) { registrations[id] } ?: return@withLock null
        val instance = reg.factory()
        instance.activate(context)
        synchronized(active) { active[id] = instance }
        _activeIds.value = activeIds()
        instance
    }

    /// Disables a single protocol plugin, invoking [MessagingPlugin.deactivateAndWipe]
    /// (always unlinking and deleting local protocol data per `d3 = b`).
    suspend fun disableAndWipe(id: MessagingProtocolID) = mutex.withLock {
        val plugin = synchronized(active) { active.remove(id) }
        if (plugin != null) {
            plugin.deactivateAndWipe()
        } else {
            // Even if not currently active in memory (e.g. cold removal), ensure local data is wiped.
            val reg = synchronized(registrations) { registrations[id] }
            reg?.factory()?.deactivateAndWipe()
        }
        _activeIds.value = activeIds()
    }

    /// Deactivates every active plugin without wiping local data (e.g. account switch).
    suspend fun deactivateAll() = mutex.withLock {
        val instances = synchronized(active) {
            val copy = active.values.toList()
            active.clear()
            copy
        }
        for (plugin in instances) {
            plugin.deactivate()
        }
        _activeIds.value = emptySet()
    }
}
