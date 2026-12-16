package com.sphinx.peel.engine

import com.sphinx.peel.storage.MessageRow

/// Pure, side-effect-free send transport resolution for Sphinx, Signal, Nostr,
/// and multi-transport merged contacts (plan.md Contracts §2), matching
/// `PeelCore`'s `TransportRouter.swift`.
object TransportRouter {
    /// Resolves which transport sends a message in `chat`:
    /// 1. For an unmerged chat (`link == null`): `SIGNAL` if `signal:*`,
    ///    `NOSTR` if `nostr:*`, else `SPHINX`.
    /// 2. For a merged contact (`link != null`):
    ///    a. Explicit per-message override in the composer (if linked) -> use it.
    ///    b. `link.defaultTransport` is a specific linked transport -> use it.
    ///    c. `link.defaultTransport` is `LAST_USED` (or unlinked) -> use the transport
    ///       of the newest non-control, non-deleted message in the merged timeline
    ///       (if linked), falling back to `SPHINX` if linked, else the first linked
    ///       transport.
    fun resolve(
        chat: String,
        link: ContactLink?,
        latestMessageTransport: MessageTransport?,
        composerOverride: MessageTransport? = null,
    ): MessageTransport {
        if (link == null) {
            return unmergedTransport(chat)
        }
        val fallback = if (link.supports(MessageTransport.SPHINX)) {
            MessageTransport.SPHINX
        } else {
            link.linkedTransports.firstOrNull() ?: unmergedTransport(chat)
        }
        if (composerOverride != null && link.supports(composerOverride)) {
            return composerOverride
        }
        val specific = link.defaultTransport.concreteTransport
        if (specific != null && link.supports(specific)) {
            return specific
        }
        if (latestMessageTransport != null && link.supports(latestMessageTransport)) {
            return latestMessageTransport
        }
        return fallback
    }

    /// The transport implied by a standalone chat ID.
    fun unmergedTransport(chat: String): MessageTransport = when {
        SignalChatId.isSignal(chat) -> MessageTransport.SIGNAL
        NostrChatId.isNostr(chat) -> MessageTransport.NOSTR
        else -> MessageTransport.SPHINX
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
    /// not a control message (`!isControl && ControlMessage.read(body) == null`).
    fun newestRoutableMessage(messages: List<MessageRow>): MessageRow? =
        messages
            .filter { !it.deleted && !it.isControl && ControlMessage.read(it.body) == null }
            .maxWithOrNull(compareBy<MessageRow> { it.timestamp ?: 0L }.thenBy { it.id })

    /// Maps a unified chat ID and resolved transport to the concrete chat ID
    /// that transport sends to (`sphinxPubkey`, `signalChatId`, or `nostrChatId`).
    fun targetChatId(chat: String, link: ContactLink?, transport: MessageTransport): String {
        if (link == null) return chat
        return link.chatId(transport) ?: chat
    }
}
