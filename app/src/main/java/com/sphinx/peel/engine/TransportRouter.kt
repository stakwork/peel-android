package com.sphinx.peel.engine

import com.sphinx.peel.storage.MessageRow

/// Pure, side-effect-free send transport resolution for Sphinx, Signal, and
/// merged contacts (plan.md Contracts §2), matching `PeelCore`'s `TransportRouter.swift`.
object TransportRouter {
    /// Resolves which transport sends a message in `chat`:
    /// 1. For an unmerged chat (`link == null`): `SIGNAL` if `chat` is a Signal
    ///    chat ID, else `SPHINX`.
    /// 2. For a merged contact (`link != null`):
    ///    a. Explicit per-message override in the composer -> use that transport.
    ///    b. `link.defaultTransport` is `SPHINX` or `SIGNAL` -> use that transport.
    ///    c. `link.defaultTransport` is `LAST_USED` -> use the transport of the
    ///       newest non-control, non-deleted message in the merged timeline,
    ///       falling back to `SPHINX` if none exists.
    fun resolve(
        chat: String,
        link: ContactLink?,
        latestMessageTransport: MessageTransport?,
        composerOverride: MessageTransport? = null,
    ): MessageTransport {
        if (link == null) {
            return if (SignalChatId.isSignal(chat)) MessageTransport.SIGNAL else MessageTransport.SPHINX
        }
        if (composerOverride != null) return composerOverride
        return when (link.defaultTransport) {
            DefaultTransport.SPHINX -> MessageTransport.SPHINX
            DefaultTransport.SIGNAL -> MessageTransport.SIGNAL
            DefaultTransport.LAST_USED -> latestMessageTransport ?: MessageTransport.SPHINX
        }
    }

    /// Convenience overload that inspects `messages` (in any order) to find the
    /// newest non-control, non-deleted message in the merged timeline.
    fun resolve(
        chat: String,
        link: ContactLink?,
        messages: List<MessageRow>,
        composerOverride: MessageTransport? = null,
    ): MessageTransport {
        val latest = newestRoutableMessage(messages)?.let { MessageTransport.fromRaw(it.transport) }
        return resolve(chat, link, latest, composerOverride)
    }

    /// The newest message that counts for `last_used` routing: not deleted and
    /// not a control message (`!isControl && ControlEnvelope.parse(body) == null`).
    fun newestRoutableMessage(messages: List<MessageRow>): MessageRow? =
        messages
            .filter { !it.deleted && !it.isControl && ControlEnvelope.parse(it.body) == null }
            .maxWithOrNull(compareBy<MessageRow> { it.timestamp ?: 0L }.thenBy { it.id })

    /// Maps a unified chat ID and resolved transport to the concrete chat ID
    /// that transport sends to (`sphinxPubkey` or `signalChatId`).
    fun targetChatId(chat: String, link: ContactLink?, transport: MessageTransport): String {
        if (link == null) return chat
        return when (transport) {
            MessageTransport.SPHINX -> link.sphinxPubkey
            MessageTransport.SIGNAL -> link.signalChatId
        }
    }
}
