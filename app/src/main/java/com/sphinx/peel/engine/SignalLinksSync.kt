package com.sphinx.peel.engine

import org.json.JSONObject

/// Pure last-write-wins merge logic for `peel.signal_links` (`SyncedSignalLink`
/// items with unlink tombstones), shared between `Engine.syncPreferences` and JVM tests.
object SignalLinksSync {
    data class MergeResult(
        /// Links to upsert locally (from remote winners).
        val upsertLocal: List<ContactLink>,
        /// Unified IDs to delete locally (from remote unlink tombstones).
        val deleteLocal: Set<String>,
        /// Updated local tombstones map `{unifiedId -> updatedAtMs}`.
        val updatedTombstones: Map<String, Long>,
        /// Items to write into the target `PreferencesFile` and upload: `(unifiedId, value, dateSeconds)`.
        val uploadItems: List<Triple<String, SyncedSignalLink, Long>>,
    )

    /// Encodes unlink tombstones `{unifiedId -> updatedAtMs}` for `Setting.SIGNAL_LINK_TOMBSTONES`.
    fun encodeTombstones(tombstones: Map<String, Long>): String {
        val obj = JSONObject()
        for ((k, v) in tombstones) obj.put(k, v)
        return obj.toString()
    }

    /// Decodes unlink tombstones `{unifiedId -> updatedAtMs}` from `Setting.SIGNAL_LINK_TOMBSTONES`.
    fun decodeTombstones(raw: String?): Map<String, Long> {
        if (raw.isNullOrBlank()) return emptyMap()
        return try {
            val obj = JSONObject(raw)
            val out = linkedMapOf<String, Long>()
            val keys = obj.keys()
            while (keys.hasNext()) {
                val k = keys.next()
                val v = obj.optLong(k, -1L)
                if (v >= 0L) out[k] = v
            }
            out
        } catch (_: Exception) {
            emptyMap()
        }
    }

    /// Merges local `contact_link` rows + local unlink tombstones against remote `peel.signal_links`
    /// items from `PreferencesFile`, using last-write-wins by whole-second timestamp.
    fun merge(
        localLinks: List<ContactLink>,
        localTombstones: Map<String, Long>,
        remoteFile: PreferencesFile?,
    ): MergeResult {
        val localById = localLinks.associateBy { it.unifiedId }
        val remoteById = remoteFile?.signalLinks().orEmpty()
        val allIds = (localById.keys + localTombstones.keys + remoteById.keys).toSortedSet()

        val upsertLocal = mutableListOf<ContactLink>()
        val deleteLocal = mutableSetOf<String>()
        val updatedTombstones = localTombstones.toMutableMap()
        val uploadItems = mutableListOf<Triple<String, SyncedSignalLink, Long>>()

        for (id in allIds) {
            val localLink = localById[id]
            val localTombstoneMs = localTombstones[id]
            // Local state is whichever is newer between an active link and a tombstone.
            val localSec: Long?
            val localValue: SyncedSignalLink?
            val localSphinx = localLink?.sphinxPubkey
            val localSignal = localLink?.signalChatId
            when {
                localLink != null && localSphinx != null && localSignal != null &&
                    (localTombstoneMs == null || localLink.updatedAt >= localTombstoneMs) -> {
                    localSec = localLink.updatedAt / 1000L
                    localValue = SyncedSignalLink.Linked(
                        sphinxPubkey = localSphinx,
                        signalChatId = localSignal,
                        defaultTransport = localLink.defaultTransport,
                    )
                    if (localTombstoneMs != null) updatedTombstones.remove(id)
                }
                localTombstoneMs != null -> {
                    localSec = localTombstoneMs / 1000L
                    localValue = SyncedSignalLink.Unlinked
                }
                else -> {
                    localSec = null
                    localValue = null
                }
            }

            val remotePair = remoteById[id]
            val remoteValue = remotePair?.first
            val remoteSec = remotePair?.second

            when {
                remoteValue == null && localValue != null && localSec != null -> {
                    uploadItems.add(Triple(id, localValue, localSec))
                }
                localValue == null && remoteValue != null && remoteSec != null -> {
                    when (remoteValue) {
                        is SyncedSignalLink.Linked -> {
                            upsertLocal.add(
                                ContactLink(
                                    unifiedId = id,
                                    sphinxPubkey = remoteValue.sphinxPubkey,
                                    signalChatId = remoteValue.signalChatId,
                                    defaultTransport = remoteValue.defaultTransport,
                                    updatedAt = remoteSec * 1000L,
                                ),
                            )
                            updatedTombstones.remove(id)
                        }
                        is SyncedSignalLink.Unlinked -> {
                            updatedTombstones[id] = remoteSec * 1000L
                        }
                    }
                }
                localValue != null && localSec != null && remoteValue != null && remoteSec != null -> {
                    if (remoteSec > localSec) {
                        when (remoteValue) {
                            is SyncedSignalLink.Linked -> {
                                upsertLocal.add(
                                    ContactLink(
                                        unifiedId = id,
                                        sphinxPubkey = remoteValue.sphinxPubkey,
                                        signalChatId = remoteValue.signalChatId,
                                        defaultTransport = remoteValue.defaultTransport,
                                        updatedAt = remoteSec * 1000L,
                                    ),
                                )
                                updatedTombstones.remove(id)
                            }
                            is SyncedSignalLink.Unlinked -> {
                                if (localLink != null) deleteLocal.add(id)
                                updatedTombstones[id] = remoteSec * 1000L
                            }
                        }
                    } else if (localSec > remoteSec || localValue != remoteValue) {
                        uploadItems.add(Triple(id, localValue, localSec))
                    }
                }
            }
        }

        return MergeResult(
            upsertLocal = upsertLocal,
            deleteLocal = deleteLocal,
            updatedTombstones = updatedTombstones,
            uploadItems = uploadItems,
        )
    }
}
