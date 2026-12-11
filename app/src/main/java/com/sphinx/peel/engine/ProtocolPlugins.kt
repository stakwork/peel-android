package com.sphinx.peel.engine

import com.sphinx.peel.storage.Storage
import com.sphinx.peel.transport.core.EnabledProtocols
import com.sphinx.peel.transport.core.MessagingPluginContext
import com.sphinx.peel.transport.core.MessagingPluginDescriptor
import com.sphinx.peel.transport.core.MessagingProtocolID
import com.sphinx.peel.transport.core.ProtocolRegistry

/// Convenience builders linking a Peel Home [BoxLink] to protocol relay endpoints.
fun SignalRelayEndpoint.Companion.fromBox(box: BoxLink): SignalRelayEndpoint? = of(box.url, box.token)
fun NostrRelayEndpoint.Companion.fromBox(box: BoxLink): NostrRelayEndpoint? = of(box.url, box.token)

/// Process-scoped coordinator for opt-in messaging protocol plugins (`:transport-signal`,
/// `:transport-nostr`) behind [ProtocolRegistry] (plan.md Contracts §2).
///
/// Mirrors `peel`'s `Apps/Shared/ProtocolPlugins.swift` and `TransportStore`:
/// - Registers lazy factories once per `Storage` without instantiating any plugin.
/// - Activates plugins strictly when their ID is in `peel.enabled_protocols`.
/// - On removal, always unlinks/logs out and wipes all local protocol data (`d3 = b`).
object ProtocolPlugins {
    val registry = ProtocolRegistry()

    @Volatile
    private var registeredStorage: Storage? = null

    /// Ensures the built-in Signal and Nostr lazy plugin factories are registered
    /// for [storage]. Never instantiates either plugin until enabled.
    fun ensureRegistered(storage: Storage) {
        if (registeredStorage === storage) return
        synchronized(this) {
            if (registeredStorage === storage) return
            registry.register(MessagingPluginDescriptor.SIGNAL) { SignalMessagingPlugin(storage) }
            registry.register(MessagingPluginDescriptor.NOSTR) { NostrMessagingPlugin(storage) }
            registeredStorage = storage
        }
    }

    fun contextFor(storage: Storage, id: MessagingProtocolID, box: BoxLink?): MessagingPluginContext =
        MessagingPluginContext(
            relayBaseUrl = box?.url,
            relayToken = box?.token,
            mediaDir = when (id) {
                MessagingProtocolID.SIGNAL -> storage.signalMediaDir()
                MessagingProtocolID.NOSTR -> storage.nostrMediaDir()
            },
        )

    /// Reconciles active plugins against [enabled] and [box].
    /// Never instantiates or connects disabled protocols; wipes removed ones.
    suspend fun syncWithEnabled(storage: Storage, enabled: EnabledProtocols, box: BoxLink?) {
        ensureRegistered(storage)
        registry.syncEnabled(
            enabled = enabled.protocolSet,
            contextProvider = { id -> contextFor(storage, id, box) },
            wipeOnRemove = true,
        )
    }

    /// Enables [id] in `peel.enabled_protocols` (synced to other devices) and activates its plugin.
    suspend fun enableProtocol(
        engine: Engine,
        storage: Storage,
        id: MessagingProtocolID,
        box: BoxLink?,
    ): EnabledProtocols {
        ensureRegistered(storage)
        val updated = engine.enableProtocol(id)
        registry.enable(id, contextFor(storage, id, box))
        return updated
    }

    /// Disables [id] in `peel.enabled_protocols` (synced to other devices), unlinks/logs out
    /// on the relay (best-effort), and wipes all local protocol chats, messages, FTS5,
    /// `contact_link` references, cursors, credentials, and media (`d3 = b`).
    suspend fun disableProtocolAndWipe(
        engine: Engine,
        storage: Storage,
        id: MessagingProtocolID,
    ): EnabledProtocols {
        ensureRegistered(storage)
        val updated = engine.disableProtocol(id)
        registry.disableAndWipe(id)
        return updated
    }

    /// Summary string for the Profile › Messaging Protocols row ("None", "Signal", "Nostr", "Signal, Nostr").
    fun summary(enabled: EnabledProtocols): String {
        if (enabled.isEmpty) return "None"
        return enabled.protocols.joinToString(", ") { id ->
            when (id) {
                MessagingProtocolID.SIGNAL -> "Signal"
                MessagingProtocolID.NOSTR -> "Nostr"
            }
        }
    }

    /// True when Contact Details should show multi-transport Merge / Default-app controls
    /// (zero-clutter gating: hidden when no opt-in protocol is enabled).
    fun showsContactTransportControls(enabled: EnabledProtocols): Boolean = !enabled.isEmpty

    /// True when the Composer should show the transport override pill for [link]:
    /// only when at least 2 of [link]'s transports are currently enabled.
    fun showsComposerTransportPill(enabled: EnabledProtocols, link: ContactLink?): Boolean {
        if (link == null || enabled.isEmpty) return false
        val activeTransports = buildSet {
            add(MessageTransport.SPHINX)
            for (id in enabled.protocols) add(id.toMessageTransport())
        }
        return link.linkedTransports.count { it in activeTransports } >= 2
    }
}
