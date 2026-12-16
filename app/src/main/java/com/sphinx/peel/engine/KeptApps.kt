package com.sphinx.peel.engine

/// Identity of an app kept alive inside the Apps tab, mirroring Peel's `PhoneAppKey`
/// (`Apps/iOS/Peel/PhoneRouter.swift`): a linked Stadeum box's app by box URL and app name,
/// or a stranger's public app by its normalized link URL.
sealed interface KeptAppKey {
    /// Same app across reopens; matches `WorkspaceApp.id` for box apps.
    val owner: String

    data class Box(val boxUrl: String, val appName: String) : KeptAppKey {
        override val owner: String get() = WorkspaceApp.boxKey(boxUrl, appName)
    }

    data class Public(val url: String) : KeptAppKey {
        override val owner: String get() = "public:$url"
    }

    companion object {
        fun of(app: WorkspaceApp): Box? = app.box?.let { Box(it, app.name) }

        fun of(link: PublicAppLink): Public = Public(link.url)

        /// Derives the key of an org page opened inside Apps from its box peer (`box:<url>`)
        /// and app query (`?app=<name>`), or null if the page is not a box app.
        fun of(page: OrgPageRequest): Box? {
            if (!page.peer.startsWith("box:")) return null
            val boxUrl = page.peer.removePrefix("box:")
            val appName = page.shownApp(page.url)?.app ?: return null
            return Box(boxUrl, appName)
        }
    }
}

/// One app page kept alive in the Apps tab (`KeptAppStore`).
data class KeptAppEntry(
    val key: KeptAppKey,
    val page: PhonePage,
    val title: String?,
    val failed: Boolean = false,
)

/// Pure LRU store of Apps pages kept alive across leaves and section switches (at most [limit]
/// kept, least recently used evicted first — mirroring Peel's `KeepAlive(limit: 3)`).
///
/// Entries stay in stable insertion order so Compose's `AndroidView(WebView)` slots never reorder
/// when recency changes; recency is tracked separately via a monotonic counter.
class KeptAppStore(private val limit: Int = 3) {
    private val _entries = mutableListOf<KeptAppEntry>()
    private val lastUsed = mutableMapOf<KeptAppKey, Long>()
    private var clock = 0L

    /// Kept entries in stable insertion order.
    val entries: List<KeptAppEntry> get() = _entries.toList()

    /// Which kept entry is currently showing inside Apps; null when the Apps list is showing.
    var activeKey: KeptAppKey? = null
        private set

    /// The currently active entry, if any.
    val activeEntry: KeptAppEntry? get() = activeKey?.let { key -> _entries.firstOrNull { it.key == key } }

    /// Opens [page] under [key] and makes it active. Reuses a healthy matching entry in place,
    /// otherwise replaces any existing entry of the same owner and evicts the least recently used
    /// entry beyond [limit].
    fun open(key: KeptAppKey, page: PhonePage, title: String?) {
        val existingIdx = _entries.indexOfFirst { it.key == key }
        if (existingIdx >= 0) {
            val existing = _entries[existingIdx]
            if (!existing.failed && existing.page == page) {
                if (existing.title != title) _entries[existingIdx] = existing.copy(title = title)
                touch(key)
                activeKey = key
                return
            }
        }
        removeWhere { it.key.owner == key.owner }
        _entries.add(KeptAppEntry(key, page, title))
        touch(key)
        activeKey = key
        while (_entries.size > limit) {
            val victim = _entries
                .filter { it.key != key }
                .minByOrNull { lastUsed[it.key] ?: 0L }
                ?: break
            remove(victim.key)
        }
    }

    /// Re-shows a kept entry for [key] without reloading it. Returns false (and evicts it if it
    /// had failed) when no healthy entry is kept, so the caller opens it fresh.
    fun show(key: KeptAppKey): Boolean {
        val entry = _entries.firstOrNull { it.key == key } ?: return false
        if (entry.failed) {
            remove(key)
            return false
        }
        touch(key)
        activeKey = key
        return true
    }

    /// Returns from the open app to the Apps list while keeping healthy pages alive. If the active
    /// page failed to load, evicts it so reopening tries fresh.
    fun hide() {
        val current = activeKey ?: return
        val entry = _entries.firstOrNull { it.key == current }
        if (entry?.failed == true) remove(current)
        activeKey = null
    }

    /// Records whether [key]'s page is currently showing a load error.
    fun setFailed(key: KeptAppKey, failed: Boolean) {
        val idx = _entries.indexOfFirst { it.key == key }
        if (idx >= 0 && _entries[idx].failed != failed) {
            _entries[idx] = _entries[idx].copy(failed = failed)
        }
    }

    /// Updates [key]'s displayed title (e.g. once a first sign-in names a public app).
    fun setTitle(key: KeptAppKey, title: String?) {
        val idx = _entries.indexOfFirst { it.key == key }
        if (idx >= 0 && _entries[idx].title != title) {
            _entries[idx] = _entries[idx].copy(title = title)
        }
    }

    /// Evicts any box app whose box is no longer linked ([shows] returns false).
    fun evictUnlinkedBoxes(shows: (OrgPageRequest) -> Boolean) {
        removeWhere { it.page is OrgPageRequest && !shows(it.page) }
    }

    /// Evicts any box app that is no longer listed in [listedIds].
    fun evictUnlistedBoxApps(listedIds: Set<String>) {
        removeWhere { it.key is KeptAppKey.Box && it.key.owner !in listedIds }
    }

    /// Evicts a kept public app by its normalized [url].
    fun evictPublicUrl(url: String) {
        remove(KeptAppKey.Public(url))
    }

    /// Evicts a kept public app by its [link].
    fun evictPublic(link: PublicAppLink) = evictPublicUrl(link.url)

    /// Drops every kept page.
    fun evictAll() {
        _entries.clear()
        lastUsed.clear()
        activeKey = null
    }

    private fun touch(key: KeptAppKey) {
        clock += 1
        lastUsed[key] = clock
    }

    private fun remove(key: KeptAppKey) {
        _entries.removeAll { it.key == key }
        lastUsed.remove(key)
        if (activeKey == key) activeKey = null
    }

    private fun removeWhere(predicate: (KeptAppEntry) -> Boolean) {
        val gone = _entries.filter(predicate).map { it.key }
        if (gone.isEmpty()) return
        val goneSet = gone.toSet()
        _entries.removeAll { it.key in goneSet }
        gone.forEach { lastUsed.remove(it) }
        if (activeKey in goneSet) activeKey = null
    }
}
