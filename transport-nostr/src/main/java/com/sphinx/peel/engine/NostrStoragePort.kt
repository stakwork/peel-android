package com.sphinx.peel.engine

import com.sphinx.peel.transport.core.TransportMessageRecord
import java.io.File

/// Narrow storage contract consumed by [NostrEngine] and [NostrMessagingPlugin]
/// inside `:transport-nostr` so the module has zero compile-time dependency on `:app`.
interface NostrStoragePort {
    fun nostrPubkey(): String?
    fun nostrNpub(): String?
    fun nostrMode(): String?
    fun nostrCursor(): Long
    fun saveNostrIdentity(pubkey: String?, npub: String?, mode: String?)
    fun clearNostrIdentity()
    fun saveNostrCursor(seq: Long)
    fun upsertNostrContact(
        chatId: String,
        alias: String?,
        photoUrl: String? = null,
        isGroup: Boolean = NostrChatId.isGroup(chatId),
        addedAt: Long? = null,
    )
    fun upsertNostrMessageRecord(record: TransportMessageRecord)
    fun applyNostrReaction(
        chatId: String,
        targetEventId: String,
        emoji: String,
        sender: String,
        timestamp: Long,
    ): Boolean
    fun applyNostrDelete(chatId: String, targetEventId: String): Boolean
    fun highestNostrIndex(chatId: String): Long?
    fun markNostrRead(chatId: String, upToIndex: Long): Boolean
    fun nostrMediaDir(): File
    fun updateNostrAttachmentLocalPath(messageId: Long, attachmentId: String, localPath: String): Boolean
    fun wipeNostrData()
}
