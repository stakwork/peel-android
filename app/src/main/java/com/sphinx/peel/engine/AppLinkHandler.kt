package com.sphinx.peel.engine

/// What a tapped link does in the app, app-wide: an authenticator setup link (`otpauth://`,
/// `otpauth-migration://`), a public app's `peel://open?url=…` link, a tribe link, or a linked
/// box's app link is taken inside Peel; any other link goes to the system browser.
class AppLinkHandler(
    private val system: (String) -> Unit,
    /// A tribe link (`TribeLinks`): taken inside Peel (true) and never handed to the system.
    private val tribe: (String) -> Boolean = { false },
    /// A public app's link (`peel://open?url=…`, [PublicAppLink.parse]): taken inside Peel (true), as an external one is, and never
    /// handed to the system.
    private val publicApp: (String) -> Boolean = { false },
    /// An authenticator setup link (`otpauth://`, `otpauth-migration://`): taken inside Peel (true),
    /// never leaked to the system browser.
    private val authenticator: (String) -> Boolean = { false },
    /// A linked box's app link (`https://<box>/?app=…`, `BoxesModel.appLink`): opened inside Peel as the box's member (true),
    /// signed in, rather than in the browser without its token.
    private val boxApp: (String) -> Boolean = { false },
) {
    fun open(url: String) {
        if (TotpUri.isAuthenticatorUri(url) && authenticator(url)) return
        if (PublicAppLink.parse(url) != null && publicApp(url)) return
        if (TribeLinks.parse(url) != null && tribe(url)) return
        if (boxApp(url)) return
        system(url)
    }
}
