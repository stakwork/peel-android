package com.sphinx.peel.ui.dashboard

import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.Layout
import com.sphinx.peel.engine.KeptAppEntry
import com.sphinx.peel.engine.KeptAppKey
import com.sphinx.peel.engine.KeptAppStore
import com.sphinx.peel.engine.OrgPageRequest
import com.sphinx.peel.engine.PhonePage
import com.sphinx.peel.engine.PublicAppLink

/// [content] kept composed (its page alive) while it is out of sight, and placed over the whole of its parent only while [shown]. A
/// child Compose does not place is neither drawn nor given touches, and an `AndroidView` in it stays attached to the window, so its
/// web view is never torn down, detached or resized by switching to Chats or another tab. It is measured at the parent's size either way.
@Composable
internal fun KeptPage(shown: Boolean, modifier: Modifier = Modifier, content: @Composable () -> Unit) {
    Layout(content, modifier.fillMaxSize()) { measurables, constraints ->
        val placeables = measurables.map { it.measure(constraints) }
        layout(constraints.maxWidth, constraints.maxHeight) {
            if (shown) placeables.forEach { it.place(0, 0) }
        }
    }
}

/// Compose-observable state over [KeptAppStore] held by `MainTabs`, so Apps pages stay composed and
/// live across leaves and section switches without reloading their WebViews.
@Stable
internal class KeptAppPages(limit: Int = 3) {
    private val store = KeptAppStore(limit)

    var entries by mutableStateOf(store.entries)
        private set

    var activeKey by mutableStateOf(store.activeKey)
        private set

    val activeEntry: KeptAppEntry? get() = activeKey?.let { key -> entries.firstOrNull { it.key == key } }

    fun open(key: KeptAppKey, page: PhonePage, title: String?) {
        store.open(key, page, title)
        sync()
    }

    fun show(key: KeptAppKey): Boolean {
        val shown = store.show(key)
        sync()
        return shown
    }

    fun hide() {
        store.hide()
        sync()
    }

    fun setFailed(key: KeptAppKey, failed: Boolean) {
        store.setFailed(key, failed)
        sync()
    }

    fun setTitle(key: KeptAppKey, title: String?) {
        store.setTitle(key, title)
        sync()
    }

    fun evictUnlinkedBoxes(shows: (OrgPageRequest) -> Boolean) {
        store.evictUnlinkedBoxes(shows)
        sync()
    }

    fun evictUnlistedBoxApps(listedIds: Set<String>) {
        store.evictUnlistedBoxApps(listedIds)
        sync()
    }

    fun evictPublic(link: PublicAppLink) {
        store.evictPublic(link)
        sync()
    }

    fun evictPublicUrl(url: String) {
        store.evictPublicUrl(url)
        sync()
    }

    fun evictAll() {
        store.evictAll()
        sync()
    }

    private fun sync() {
        entries = store.entries
        activeKey = store.activeKey
    }
}
