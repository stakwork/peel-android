package com.sphinx.peel.engine

import java.util.concurrent.ConcurrentHashMap
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/// The lookup state of a tribe linked in a chat message (PeelUI's `LinkedTribe`).
sealed interface LinkedTribe {
    data object Loading : LinkedTribe
    data class Loaded(val info: TribeInfo) : LinkedTribe
    /// The link names a tribes server other than this account's own: never
    /// fetched automatically from a message. Joining still looks it up on tap.
    data object Elsewhere : LinkedTribe
    data object Deleted : LinkedTribe
    data class Failed(val message: String) : LinkedTribe
}

/// Bounded in-memory cache of tribes linked in messages (PeelUI's
/// `AppModel.linkedTribes` / `loadLinkedTribe`), gated to this account's own
/// tribes host (`Engine+Tribes.swift`'s `linkedTribeInfo`). Pure when injected
/// with [ownHost] and [fetch], so JVM-tested.
class LinkedTribeCache(
    private val ownHost: () -> String?,
    private val fetch: suspend (pubkey: String, host: String) -> TribeInfo = { pubkey, host -> TribeInfo.fetch(pubkey, host) },
    private val maxEntries: Int = 200,
) {
    private val map = ConcurrentHashMap<TribeLinks.Named, LinkedTribe>()
    private val _entries = MutableStateFlow<Map<TribeLinks.Named, LinkedTribe>>(emptyMap())
    val entries: StateFlow<Map<TribeLinks.Named, LinkedTribe>> = _entries.asStateFlow()

    operator fun get(link: TribeLinks.Named): LinkedTribe? = map[link]

    /// Loads [link] once unless [again] retries a failed entry.
    suspend fun load(link: TribeLinks.Named, again: Boolean = false) {
        val existing = map[link]
        if (existing != null && !(again && existing is LinkedTribe.Failed)) return
        val accountHost = ownHost()?.trim()?.takeIf { it.isNotEmpty() }
        val targetHost = link.host
        if (accountHost == null || (targetHost != null && !targetHost.equals(accountHost, ignoreCase = true))) {
            put(link, LinkedTribe.Elsewhere)
            return
        }
        val effectiveHost = targetHost ?: accountHost
        if (map.size >= maxEntries) {
            val it = map.entries.iterator()
            while (it.hasNext()) {
                if (it.next().value !is LinkedTribe.Loading) it.remove()
            }
        }
        put(link, LinkedTribe.Loading)
        val result = try {
            val info = fetch(link.pubkey, effectiveHost)
            if (info.deleted) LinkedTribe.Deleted else LinkedTribe.Loaded(info)
        } catch (e: CancellationException) {
            // The card left the screen mid-fetch: not a failure. Forget the entry so it loads again when it comes back.
            remove(link)
            throw e
        } catch (e: Exception) {
            LinkedTribe.Failed(e.message?.takeIf { it.isNotBlank() } ?: "Could not load tribe.")
        }
        put(link, result)
    }

    private fun remove(link: TribeLinks.Named) {
        map.remove(link)
        _entries.value = LinkedHashMap(map)
    }

    private fun put(link: TribeLinks.Named, state: LinkedTribe) {
        map[link] = state
        _entries.value = LinkedHashMap(map)
    }
}
