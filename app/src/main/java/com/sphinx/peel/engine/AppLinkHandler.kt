package com.sphinx.peel.engine

/// What a tapped link does in the app, app-wide (iOS `.environment(\.openURL, OpenURLAction { … })` in `MainTabs`): a tribe link or a
/// public app's link is taken inside Peel; any other link is the system's, as before.
class AppLinkHandler(
    private val system: (String) -> Unit,
    /// A tribe link (`TribeLinks`): taken inside Peel (true) and never handed to the system.
    private val tribe: (String) -> Boolean = { false },
    /// A public app's link (`peel://open?url=…`, [PublicAppLink.parse]): taken inside Peel (true), as an external one is, and never
    /// handed to the system.
    private val publicApp: (String) -> Boolean = { false },
) {
    fun open(url: String) {
        if (PublicAppLink.parse(url) != null && publicApp(url)) return
        if (TribeLinks.parse(url) != null && tribe(url)) return
        system(url)
    }
}
