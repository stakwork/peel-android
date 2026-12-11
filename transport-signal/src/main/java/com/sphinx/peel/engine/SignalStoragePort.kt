package com.sphinx.peel.engine

import com.sphinx.peel.transport.core.TransportMessageRecord
import java.io.File

/// Narrow storage contract consumed by [SignalEngine] and [SignalMessagingPlugin]
/// inside `:transport-signal` so the module has zero compile-time dependency on `:app`.
interface SignalStoragePort {
    fun signalLinkedAccount(): String?
    fun signalLinkedAci(): String?
    fun signalCursor(): Long
    fun saveSignalIdentity(account: String?, aci: String?)
    fun clearSignalIdentity()
    fun saveSignalCursor(seq: Long)
    fun upsertSignalContact(chatId: String, alias: String?, isGroup: Boolean, addedAt: Long? = null)
    fun upsertSignalMessageRecord(record: TransportMessageRecord)
    fun applySignalReaction(
        chatId: String,
        targetTimestamp: Long,
        emoji: String,
        sender: String,
        timestamp: Long,
        remove: Boolean,
    ): Boolean
    fun applySignalEdit(chatId: String, targetTimestamp: Long, newText: String, editedAt: Long): Boolean
    fun applySignalDelete(chatId: String, targetTimestamp: Long): Boolean
    fun highestSignalIndex(chatId: String): Long?
    fun markSignalRead(chatId: String, upToIndex: Long): Boolean
    fun recentIncomingSignalTimestamps(chatId: String, limit: Int = 20): List<Long>
    fun signalMediaDir(): File
    fun updateSignalAttachmentLocalPath(messageId: Long, attachmentId: String, localPath: String): Boolean
    fun wipeSignalData()
}
