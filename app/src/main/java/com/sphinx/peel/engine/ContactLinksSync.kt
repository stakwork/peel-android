package com.sphinx.peel.engine

import org.json.JSONObject

/// Pure last-write-wins merge logic for `peel.contact_links` (`SyncedContactLink`
/// items with unlink tombstones and backward-compatible reads from legacy
/// `peel.signal_links`), shared between `Engine.syncPreferences` and JVM tests.
object ContactLinksSync {
    data class MergeResult(
        /// Links to upsert locally (from remote winners).
        val upsertLocal: List<ContactLink>,
        /// Unified IDs to delete locally (from remote unlink tombstones).
        val deleteLocal: Set<String>,
        /// Updated local tombstones map `{unifiedId -> updatedAtMs}`.
        val updatedTombstones: Map<String, Long>,
        /// Items to write into the target `PreferencesFile` under `peel.contact_links`:
        /// `(unifiedId, value, dateSeconds)`.
        val uploadItems: List<Triple<String, SyncedContactLink, Long>>,
    )

    /// Encodes unlink tombstones `{unifiedId -> updatedAtMs}` for `Setting.CONTACT_LINK_TOMBSTONES`.
    fun encodeTombstones(tombstones: Map<String, Long>): String {
        val obj = JSONObject()
        for ((k, v) in tombstones) obj.put(k, v)
        return obj.toString()
    }

    /// Decodes unlink tombstones `{unifiedId -> updatedAtMs}` from `Setting.CONTACT_LINK_TOMBSTONES`.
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

    /// Merges two tombstone maps (e.g. legacy `SIGNAL_LINK_TOMBSTONES` + `CONTACT_LINK_TOMBSTONES`),
    /// keeping the newer timestamp per `unifiedId`.
    fun mergeTombstones(a: Map<String, Long>, b: Map<String, Long>): Map<String, Long> {
        if (a.isEmpty()) return b
        if (b.isEmpty()) return a
        val out = a.toMutableMap()
        for ((k, v) in b) {
            val prev = out[k]
            if (prev == null || v > prev) out[k] = v
        }
        return out
    }

    /// Merges local `contact_link` rows + local unlink tombstones against remote `peel.contact_links`
    /// (and legacy `peel.signal_links`) items from `PreferencesFile`, using last-write-wins by
    /// whole-second timestamp.
    fun merge(
        localLinks: List<ContactLink>,
        localTombstones: Map<String, Long>,
        remoteFile: PreferencesFile?,
    ): MergeResult {
        val localById = localLinks.associateBy { it.unifiedId }
        val remoteById = remoteFile?.contactLinks().orEmpty()
        val allIds = (localById.keys + localTombstones.keys + remoteById.keys).toSortedSet()

        val upsertLocal = mutableListOf<ContactLink>()
        val deleteLocal = mutableSetOf<String>()
        val updatedTombstones = localTombstones.toMutableMap()
        val uploadItems = mutableListOf<Triple<String, SyncedContactLink, Long>>()

        for (id in allIds) {
            val localLink = localById[id]
            val localTombstoneMs = localTombstones[id]
            val localSec: Long?
            val localValue: SyncedContactLink?
            when {
                localLink != null && localLink.endpointCount >= 2 &&
                    (localTombstoneMs == null || localLink.updatedAt >= localTombstoneMs) -> {
                    localSec = localLink.updatedAt / 1000L
                    localValue = SyncedContactLink.Linked(
                        sphinxPubkey = localLink.sphinxPubkey,
                        signalChatId = localLink.signalChatId,
                        nostrChatId = localLink.nostrChatId,
                        defaultTransport = localLink.defaultTransport,
                    )
                    if (localTombstoneMs != null) updatedTombstones.remove(id)
                }
                localTombstoneMs != null -> {
                    localSec = localTombstoneMs / 1000L
                    localValue = SyncedContactLink.Unlinked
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
                        is SyncedContactLink.Linked -> {
                            upsertLocal.add(
                                ContactLink(
                                    unifiedId = id,
                                    sphinxPubkey = remoteValue.sphinxPubkey,
                                    signalChatId = remoteValue.signalChatId,
                                    nostrChatId = remoteValue.nostrChatId,
                                    defaultTransport = remoteValue.defaultTransport,
                                    updatedAt = remoteSec * 1000L,
                                ),
                            )
                            updatedTombstones.remove(id)
                        }
                        is SyncedContactLink.Unlinked -> {
                            updatedTombstones[id] = remoteSec * 1000L
                        }
                    }
                }
                localValue != null && localSec != null && remoteValue != null && remoteSec != null -> {
                    if (remoteSec > localSec) {
                        when (remoteValue) {
                            is SyncedContactLink.Linked -> {
                                upsertLocal.add(
                                    ContactLink(
                                        unifiedId = id,
                                        sphinxPubkey = remoteValue.sphinxPubkey,
                                        signalChatId = remoteValue.signalChatId,
                                        nostrChatId = remoteValue.nostrChatId,
                                        defaultTransport = remoteValue.defaultTransport,
                                        updatedAt = remoteSec * 1000L,
                                    ),
                                )
                                updatedTombstones.remove(id)
                            }
                            is SyncedContactLink.Unlinked -> {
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
