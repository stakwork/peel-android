package com.sphinx.peel

import android.Manifest
import android.content.Intent
import android.os.Build
import android.os.Bundle
import androidx.activity.result.contract.ActivityResultContracts
import com.sphinx.peel.engine.ConnectionWatcher
import com.sphinx.peel.push.MessageNotifier
import com.sphinx.peel.push.Notifications
import com.sphinx.peel.push.PushRegistrar
import com.sphinx.peel.ui.dashboard.DeepLink
import androidx.fragment.app.FragmentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import com.sphinx.peel.engine.VoiceModePrefs
import com.sphinx.peel.engine.VoiceModeRoute
import com.sphinx.peel.ui.voice.VoiceModeScreen
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import com.sphinx.peel.ui.str
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.sphinx.peel.account.FileSecretStore
import com.sphinx.peel.account.LockDecision
import com.sphinx.peel.diagnostics.DiagnosticEvent
import com.sphinx.peel.diagnostics.Diagnostics
import com.sphinx.peel.diagnostics.LockTrace
import com.sphinx.peel.account.RememberedPIN
import com.sphinx.peel.account.SecretStore
import com.sphinx.peel.engine.Engine
import com.sphinx.peel.engine.InviteLink
import com.sphinx.peel.engine.InviterFlow
import com.sphinx.peel.engine.jamieApprover
import com.sphinx.peel.engine.PublicAppLink
import com.sphinx.peel.engine.StorageWalletConnections
import com.sphinx.peel.engine.WalletHost
import com.sphinx.peel.ui.page.PublicPageRouter
import com.sphinx.peel.ui.apps.OrgPageScreen
import com.sphinx.peel.engine.PublicPage
import com.sphinx.peel.storage.Storage
import com.sphinx.peel.ui.dashboard.MainTabs
import com.sphinx.peel.ui.lock.LockScreen
import com.sphinx.peel.ui.onboarding.OnboardingScreen
import com.sphinx.peel.ui.onboarding.RestoringAccountScreen
import com.sphinx.peel.ui.theme.PeelTheme
import com.sphinx.peel.ui.toast.LocalToast
import com.sphinx.peel.ui.toast.ToastHost
import com.sphinx.peel.ui.toast.rememberToastState

/// A FragmentActivity (still a ComponentActivity, `setContent` works) because
/// BiometricPrompt needs one.
class MainActivity : FragmentActivity() {
    /// The invite a `sphinx.chat://?action=i&d=…` link opened the app with, until the
    /// onboarding's invite step takes it (open question: the scheme is the official apps').
    /// A worker's link names an app too (`&a=`), which goes to [publicLink].
    private var inviteLink by mutableStateOf<String?>(null)

    /// What a tapped notification asked for, until `MainTabs` has opened it.
    private var deepLink by mutableStateOf<DeepLink?>(null)

    /// A `peel://open?url=…` link (a stranger's public strut app to open, docs/phases/27-sign-in-with-sphinx.md),
    /// until `PeelApp` has taken it: opened at once when the account is unlocked, else once it unlocks.
    private var publicLink by mutableStateOf<PublicAppLink?>(null)

    /// Whether a worker's invite link named [publicLink] (its `a=`), not a `peel://open` link: that page signs the account in with no sheet
    /// (docs/phases/49-invite-signs-in.md). In memory only, like the link; never logged.
    private var publicLinkInvited by mutableStateOf(false)

    /// A validated `otpauth://totp/...` setup payload queued in memory until Authenticator is unlocked
    /// and shows its explicit confirmation dialog. Never persisted or logged.
    private var pendingAuthUri by mutableStateOf<com.sphinx.peel.engine.TotpUri?>(null)

    /// A non-leaking refusal for an incoming `otpauth://` or `otpauth-migration://` link.
    private var pendingAuthError by mutableStateOf<com.sphinx.peel.ui.authenticator.AuthenticatorLinkError?>(null)

    private val askNotifications =
        registerForActivityResult(ActivityResultContracts.RequestPermission()) { }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        deepLink = DeepLink.from(intent)
        takeInviteLink(intent)
        takePublicLink(intent)
        takeBoxLink(intent)
        takeStadeumSignInLink(intent)
        takeTribeLink(intent)
        takeAuthenticatorLink(intent)
    }

    /// Parses an `otpauth://` or `otpauth-migration://` link from an external intent, embedded WebView,
    /// or in-app link handler. Valid TOTP payloads queue in memory and route to You › Authenticator
    /// (always requiring biometric unlock + explicit confirmation); migration and invalid links set
    /// a non-leaking refusal notice. Returns true if the URL's scheme was handled.
    private fun handleAuthenticatorUrl(raw: String): Boolean {
        if (!com.sphinx.peel.engine.TotpUri.isAuthenticatorUri(raw)) return false
        when (val outcome = com.sphinx.peel.ui.authenticator.parseAuthenticatorLink(raw)) {
            is com.sphinx.peel.ui.authenticator.AuthenticatorLinkOutcome.Parsed -> {
                pendingAuthUri = outcome.uri
                deepLink = DeepLink.AUTHENTICATOR
            }
            is com.sphinx.peel.ui.authenticator.AuthenticatorLinkOutcome.Refused -> {
                pendingAuthError = outcome.error
            }
        }
        return true
    }

    private fun takeAuthenticatorLink(intent: Intent?) {
        val data = intent?.takeIf { it.action == Intent.ACTION_VIEW }?.data ?: return
        handleAuthenticatorUrl(data.toString())
    }

    /// A tribe link from outside: `peel://tribe?pubkey=…&host=…` or `sphinx.chat://?action=tribeV2&…` (docs/phases/23-tribe-management.md,
    /// "Tribe links"). Read strictly by `TribeLinks`; the tribe's chat opens when this account is in it, else the Join screen with the
    /// link filled in, once unlocked (`MainTabs`). Opening it joins and pays nothing. Held in memory only. A `sphinx.chat` link that is
    /// not a tribe (an invite, `action=i`) is left to [takeInviteLink]: `TribeLinks.parse` only matches `action=tribeV2`/`tribe`.
    private fun takeTribeLink(intent: Intent?) {
        val data = intent?.takeIf { it.action == Intent.ACTION_VIEW }?.data ?: return
        val link = data.toString()
        if (com.sphinx.peel.engine.TribeLinks.parse(link) != null) deepLink = DeepLink.tribe(link)
    }

    /// A strut box's `peel://strut/link?url=…&challenge=…` (docs/phases/45-box-link.md): its question waits for the person's yes
    /// (`Boxes.model.asking`, asked over the tabs once unlocked), or why Peel won't sign it is said; either way You opens, where
    /// the boxes are (iOS `PhoneRouter.open(peelLink:)`). Held in memory only.
    private fun takeBoxLink(intent: Intent?) {
        val data = intent?.takeIf { it.action == Intent.ACTION_VIEW }?.data ?: return
        if (data.scheme?.lowercase() != "peel" || data.host?.lowercase() != "strut") return
        val offer = com.sphinx.peel.engine.BoxLinkOffer.parse(data.toString())
        if (offer != null) com.sphinx.peel.engine.Boxes.model.take(offer) else com.sphinx.peel.engine.Boxes.model.takeBroken()
        deepLink = DeepLink.YOU
    }

    /// A Stadeum sign-in link, `peel://stadeum/signin?url=…&challenge=…`: asks "Sign in to <host>?"
    /// over the tabs once unlocked, signs on approval, and posts to `/api/signin/peel/verify`.
    private fun takeStadeumSignInLink(intent: Intent?) {
        val data = intent?.takeIf { it.action == Intent.ACTION_VIEW }?.data ?: return
        if (data.scheme?.lowercase() != "peel" || data.host?.lowercase() != "stadeum") return
        val offer = com.sphinx.peel.engine.StadeumSignInOffer.parse(data.toString())
        if (offer != null) com.sphinx.peel.engine.StadeumSignIn.model.take(offer) else com.sphinx.peel.engine.StadeumSignIn.model.takeBroken()
    }

    /// Only a strictly well-formed `peel://open?url=…`; anything else is ignored. Held in memory only.
    private fun takePublicLink(intent: Intent?) {
        val data = intent?.takeIf { it.action == Intent.ACTION_VIEW }?.data ?: return
        if (data.scheme?.lowercase() != "peel") return
        PublicAppLink.parse(data.toString())?.let {
            publicLink = it
            publicLinkInvited = false
        }
    }

    private fun takeInviteLink(intent: Intent?) {
        val data = intent?.takeIf { it.action == Intent.ACTION_VIEW }?.data ?: return
        // Only an invite link, and only ever held in memory: never logged or stored.
        val link = InviteLink.fromDeepLink(data.scheme, data.getQueryParameter("action"), data.toString()) ?: return
        // A tapped link wins: the clipboard is not read for an invite after one.
        clipboardInviteChecked = true
        takeInvite(link)
    }

    private fun takeInvite(link: String) {
        inviteLink = link
        // A worker's invite link (`&a=`, docs/phases/41-worker-onboarding.md) also names a public app: it goes the way a
        // `peel://open` link does, so it opens once the account is unlocked: at once for an account already here (whose invite
        // part is ignored, with a notice, see `PeelApp`), after signup for a new one. A link with no valid `a=` is only the invite, as before. Either way
        // its page signs the account in as you with no sheet (docs/phases/49-invite-signs-in.md).
        InviteLink.appOf(link)?.let {
            publicLink = it
            publicLinkInvited = true
        }
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (hasFocus) takeClipboardInvite()
    }

    /// The invite strut's join page copied as it downloaded Peel (docs/phases/46-invite-from-clipboard.md): nothing carries a
    /// tapped link across an install, so a Peel with no account and no invite in hand looks on the clipboard, once a process,
    /// at its first focus (Android lets only the focused app read it). A whole `sphinx.chat://?action=i&…` link alone is
    /// taken, as a tapped one is (its `a=` included), and cleared from the clipboard; it is never logged or stored.
    private fun takeClipboardInvite() {
        if (clipboardInviteChecked || inviteLink != null) return
        clipboardInviteChecked = true
        if (secretStore.hasMnemonic) return
        val text = ClipboardUtil.readText(this) ?: return
        val link = InviteLink.fromClipboard(text) ?: return
        takeInvite(link)
        ClipboardUtil.clearIfUnchanged(this, text)
    }

    private lateinit var secretStore: FileSecretStore

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (savedInstanceState == null) {
            takeInviteLink(intent)
            takePublicLink(intent)
            takeTribeLink(intent)
        }
        // No chat contents in the Recents thumbnail (API 33+). Screens that show
        // a secret are additionally FLAG_SECURE (`SecureWindow`).
        if (android.os.Build.VERSION.SDK_INT >= 33) setRecentsScreenshotEnabled(false)
        Notifications.createChannels(applicationContext)
        // Android 13+: asked once, here, as iOS asks once when an account opens.
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU && !Notifications.permitted(this)) {
            askNotifications.launch(Manifest.permission.POST_NOTIFICATIONS)
        }
        deepLink = DeepLink.from(intent)
        if (savedInstanceState == null) { takeBoxLink(intent); takeStadeumSignInLink(intent); takeTribeLink(intent); takeAuthenticatorLink(intent) }
        secretStore = FileSecretStore(applicationContext)
        val storage = Storage(applicationContext)
        setContent {
            PeelTheme {
                // The background paints the whole screen, behind the system
                // bars too (edge-to-edge is mandatory from API 35); only the
                // content inside is pushed clear of them.
                Surface(modifier = Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
                    val toast = rememberToastState()
                    Box(Modifier.fillMaxSize().safeDrawingPadding()) {
                        CompositionLocalProvider(LocalToast provides toast) {
                            PeelApp(
                                secretStore, storage, inviteLink, { inviteLink = null }, deepLink, { deepLink = null },
                                publicLink, publicLinkInvited, { publicLink = null; publicLinkInvited = false },
                                pendingAuthUri, { pendingAuthUri = null },
                                pendingAuthError, { pendingAuthError = null },
                                ::handleAuthenticatorUrl,
                            )
                        }
                        ToastHost(toast, Modifier.align(Alignment.BottomCenter))
                    }
                }
            }
        }
    }
}

private sealed class Screen {
    object Onboarding : Screen()
    object Lock : Screen()
    /// Idle past the PIN timeout: the engine keeps running behind the lock.
    data class Relock(val engine: Engine) : Screen()
    data class Restoring(val engine: Engine) : Screen()
    data class Home(val engine: Engine) : Screen()
}

/// Routes between the lock screen (an account is already sealed on this
/// device), onboarding (none is), the restore screen (a restored account
/// whose history hasn't finished) and the account placeholder, mirroring
/// what AppModel does on the Mac and iPhone once the engine exists. The
/// `Engine` for whichever account is open is made exactly once — by
/// onboarding or by the lock screen — and threaded through from there, so
/// `Engine.start()` is never called twice for the same account and its
/// connection survives moving between these screens.
@Composable
private fun PeelApp(
    secretStore: SecretStore, storage: Storage, inviteLink: String?, onInviteLinkUsed: () -> Unit,
    deepLink: DeepLink?, onDeepLinkHandled: () -> Unit,
    publicLink: PublicAppLink?, publicLinkInvited: Boolean, onPublicLinkTaken: () -> Unit,
    pendingAuthUri: com.sphinx.peel.engine.TotpUri?, onConsumePendingAuthUri: () -> Unit,
    pendingAuthError: com.sphinx.peel.ui.authenticator.AuthenticatorLinkError?, onConsumePendingAuthError: () -> Unit,
    onAuthenticatorUrl: (String) -> Boolean,
) {
    val appContext = LocalContext.current.applicationContext
    var screen by remember {
        mutableStateOf<Screen>(if (secretStore.hasMnemonic) Screen.Lock else Screen.Onboarding)
    }
    // The PIN asked at a cold launch (not again for a rotation: the process has noted it once).
    androidx.compose.runtime.LaunchedEffect(Unit) {
        if (!coldLockNoted && screen == Screen.Lock) Diagnostics.recordLock(DiagnosticEvent.LockReason.coldLaunch)
        coldLockNoted = true
    }

    // A stranger's public app (`peel://open?url=…`, or a worker's invite link's `&a=`): opened when the account is unlocked,
    // kept until it is (also across a lock: only the open page closes then). Page and waiting link both go on sign-out or wipe.
    // Each page opened is kept for the Apps list (docs/phases/41-worker-onboarding.md). The page a worker's invite link named signs
    // the account in as you with no sheet: granted as it opens, before it loads (docs/phases/49-invite-signs-in.md).
    val router = remember {
        PublicPageRouter(opened = { link, invited ->
            storage.rememberPublicApp(link)
            if (invited) WalletHost.grantInvitePage(link, StorageWalletConnections(storage), System.currentTimeMillis() / 1000)
        })
    }
    // An invite is for a new account only: with one here it is ignored (its `a=` app still opens, below), and the person is told
    // why and what to do instead, once (iOS `PhoneRouter.take(invite:)`).
    val toast = LocalToast.current
    val inviteIgnored = appContext.getString(com.sphinx.peel.R.string.invite_ignored_account_exists)
    androidx.compose.runtime.LaunchedEffect(inviteLink) {
        if (inviteLink != null && secretStore.hasMnemonic) {
            toast.show(inviteIgnored, com.sphinx.peel.ui.toast.ToastType.Info)
            onInviteLinkUsed()
        }
    }
    androidx.compose.runtime.LaunchedEffect(pendingAuthError) {
        val error = pendingAuthError ?: return@LaunchedEffect
        toast.show(
            com.sphinx.peel.ui.authenticator.authenticatorLinkErrorText(appContext, error),
            com.sphinx.peel.ui.toast.ToastType.Warning,
        )
        onConsumePendingAuthError()
    }
    val unlocked = screen is Screen.Home
    androidx.compose.runtime.LaunchedEffect(publicLink, unlocked) {
        publicLink?.let {
            // An invite link tapped with an account already here only opens its app, as a `peel://open` link does: never
            // pre-granted, so the page asks with the sign-in sheet (the router also grants only after a signup, `signedUp`).
            router.open(it, unlocked, invited = publicLinkInvited && !secretStore.hasMnemonic)
            onPublicLinkTaken()
        }
    }

    // The engine keeps running behind the lock, so its connection watcher,
    // push registration and notifications do too (one composition spot, so
    // Home <-> Relock does not restart them).
    val kept = (screen as? Screen.Home)?.engine ?: (screen as? Screen.Relock)?.engine
    if (kept != null) KeepConnected(kept, storage)
    when (val current = screen) {
        // A worker's invite pasted or scanned in names its app too (`a=`): it waits to open after signup, marked as a tapped
        // link's is (docs/phases/51-pasted-invite.md).
        Screen.Onboarding -> OnboardingScreen(
            secretStore, storage, inviteLink, onInviteLinkUsed,
            onInviteApp = { router.open(it, ready = false, invited = true) },
            onSignedUp = { router.signedUp(it) },
        ) { engine ->
            screen = if (engine.restoreProgress.value.restoring) Screen.Restoring(engine) else Screen.Home(engine)
        }
        Screen.Lock -> LockScreen(secretStore, storage) { engine -> screen = Screen.Home(engine) }
        is Screen.Relock -> LockScreen(secretStore, storage, existing = current.engine) { engine -> screen = Screen.Home(engine) }
        is Screen.Restoring -> RestoringAccountScreen(current.engine) { screen = Screen.Home(current.engine) }
        is Screen.Home -> {
            RelockWhenIdle(current.engine, secretStore) { screen = Screen.Relock(current.engine) }
            BiometricHousekeeping(current.engine, secretStore)
            LegacyHiveHousekeeping(current.engine)
            BoxesHousekeeping(current.engine, storage)
            InviterNotice(current.engine)
            DisposableEffect(Unit) {
                router.openWaitingLink()
                onDispose { router.locked() }
            }
            // Voice Mode (docs/phases/55-voice-mode.md): the setting opens the voice screen first; its grid button turns the
            // setting off (the standard view comes back), and turning it on again -- from here or from You -- opens the
            // screen again at once, without needing a relaunch (`onEnabledChanged`, like iOS's own `@AppStorage`). A tapped
            // link or notification goes to the tabs for the rest of this launch regardless of the setting.
            val voicePrefs = remember { VoiceModePrefs.of(appContext) }
            var voiceModeOn by remember { mutableStateOf(voicePrefs.enabled) }
            DisposableEffect(voicePrefs) {
                val listener = voicePrefs.onEnabledChanged { voiceModeOn = it }
                onDispose { voicePrefs.removeListener(listener) }
            }
            var showedStandard by rememberSaveable { mutableStateOf(false) }
            androidx.compose.runtime.LaunchedEffect(deepLink) { if (deepLink != null) showedStandard = true }
            val route = VoiceModeRoute.initial(voiceModeOn, showedStandard || deepLink != null)
            // The tab shown before Voice Mode took over (Chats, Payments, You/Profile, …): MainTabs itself is torn down and
            // rebuilt across the swap (it's a different composable in this same slot), so its own tab state does not survive
            // on its own -- held here instead, above both, so the grid button returns to where the person actually was.
            var lastMainTab by rememberSaveable { mutableStateOf<com.sphinx.peel.ui.dashboard.MainTab?>(null) }
            Box(Modifier.fillMaxSize()) {
                if (route == VoiceModeRoute.VOICE) VoiceModeScreen(current.engine, storage) { voicePrefs.enabled = false }
                else MainTabs(
                    current.engine, storage, secretStore, deepLink, onDeepLinkHandled, pages = router,
                    initialTab = lastMainTab, onTabChanged = { lastMainTab = it },
                    pendingAuthUri = pendingAuthUri,
                    onConsumePendingAuthUri = onConsumePendingAuthUri,
                    onAuthenticatorUrl = onAuthenticatorUrl,
                ) { router.reset(); onConsumePendingAuthUri(); onConsumePendingAuthError(); screen = Screen.Onboarding }
                com.sphinx.peel.ui.update.UpdateHost()
                // A public page shows inside Apps (`MainTabs`); over Voice Mode, which has no tabs, it is full screen.
                if (route == VoiceModeRoute.VOICE) router.page?.let { link ->
                    val page = remember(link) { PublicPage(link) }
                    OrgPageScreen(
                        page, current.engine.walletHost, onClose = router::close, locations = storage,
                        onAuthenticatorLink = { url -> onAuthenticatorUrl(url) },
                    )
                }
            }
        }
    }
}

/// Everything that keeps an open account reachable: reconnect on network
/// change and when the app comes to the front (`ConnectionWatcher`), the
/// push token registered with the server (`PushRegistrar`) and the
/// notifications for what arrives in the background (`MessageNotifier`).
/// The engine itself reconnects with backoff after a drop.
@Composable
private fun KeepConnected(engine: Engine, storage: Storage) {
    val context = LocalContext.current.applicationContext
    DisposableEffect(engine) {
        if (!engine.hasAuthenticatorStore()) {
            engine.configureAuthenticator(com.sphinx.peel.account.KeystoreAuthenticatorStore(context))
            engine.syncPreferencesInBackground()
        }
        val watcher = ConnectionWatcher(context, engine).also { it.start() }
        val notifier = MessageNotifier(context, storage, engine).also { it.attach() }
        PushRegistrar.accountOpened(context, engine, storage)
        onDispose {
            watcher.stop()
            notifier.detach()
            PushRegistrar.accountClosed()
        }
    }
}

/// The PIN timeout (`PinTimeout`, `RememberedPIN`): leaving the foreground
/// records when the app was last in use; coming back, the lock decision
/// (`LockDecision`) says whether to open straight on (remembered PIN valid,
/// biometrics off) or lock again (biometric cover, or the PIN keypad when the
/// timeout is 0 or has run out).
@Composable
private fun RelockWhenIdle(engine: Engine, secretStore: SecretStore, relock: () -> Unit) {
    val lifecycleOwner = LocalLifecycleOwner.current
    val context = LocalContext.current.applicationContext
    DisposableEffect(engine, lifecycleOwner) {
        var stopped = false
        var stoppedAt = System.currentTimeMillis()
        val observer = LifecycleEventObserver { _, event ->
            val remembered = secretStore.remembered
            when (event) {
                Lifecycle.Event.ON_STOP -> {
                    stopped = true
                    stoppedAt = System.currentTimeMillis()
                    remembered?.touch(RememberedPIN.nowSeconds())
                    // A synced change of the setting reaches what is kept.
                    engine.pinTimeoutHoursOrNull()?.let { remembered?.timeoutChanged(it) }
                }
                Lifecycle.Event.ON_START -> if (stopped) {
                    stopped = false
                    val step = LockDecision.decide(
                        rememberedPinValid = remembered?.pin(RememberedPIN.nowSeconds()) != null,
                        biometricsEnabled = secretStore.biometricEnrolled,
                        biometricsAvailable = com.sphinx.peel.ui.lock.BiometricUnlock.available(context),
                    )
                    if (step != LockDecision.Step.OpenWithRememberedPin) {
                        val hours = engine.pinTimeoutHours()
                        Diagnostics.recordLock(
                            LockTrace.reason(step, hours), idleSeconds = ((System.currentTimeMillis() - stoppedAt) / 1000).toInt(), timeoutHours = hours,
                        )
                        relock()
                    }
                }
                else -> {}
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }
}

/// Tells the engine whether this device can offer biometrics (so
/// `biometric_enabled` syncs), and applies the synced wish's "off": another
/// device turning biometric unlock off turns it off here too. A synced "on"
/// is only offered in You, never enrolled without the PIN (PeelCore decision 10).
@Composable
private fun BiometricHousekeeping(engine: Engine, secretStore: SecretStore) {
    val context = androidx.compose.ui.platform.LocalContext.current
    androidx.compose.runtime.LaunchedEffect(engine) {
        engine.syncsBiometrics = com.sphinx.peel.ui.lock.BiometricUnlock.available(context)
        // The timeout may have been synced from another device since the PIN was kept.
        engine.pinTimeoutHoursOrNull()?.let { secretStore.remembered?.timeoutChanged(it) }
        if (engine.biometricWish() == false && secretStore.biometricEnrolled) secretStore.disableBiometric()
    }
}

/// What an earlier build kept of Hive goes, unsaid, once the account is open (`LegacyHive.forget`: the wallet's grants to Hive's
/// workspaces, then the pairing, then the apps pinned from them; docs/phases/65-stadeum-only.md). Once it is all gone, a file check
/// and two reads.
@Composable
private fun LegacyHiveHousekeeping(engine: Engine) {
    val context = androidx.compose.ui.platform.LocalContext.current
    androidx.compose.runtime.LaunchedEffect(engine) {
        kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
            com.sphinx.peel.account.LegacyHive.forget(com.sphinx.peel.account.LegacyHive.Kept(context.applicationContext), engine.storage)
        }
    }
}

/// Opens the strut boxes this account is linked to while it is on screen (renewed when due, hourly, and on coming back to the
/// front), and lets them go when the account closes or locks (iOS opens them at every unlock; docs/phases/45-box-link.md).
@Composable
private fun BoxesHousekeeping(engine: Engine, storage: Storage) {
    val context = androidx.compose.ui.platform.LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current
    DisposableEffect(engine, lifecycleOwner) {
        val model = com.sphinx.peel.engine.Boxes.model
        val stadeumSignIn = com.sphinx.peel.engine.StadeumSignIn.model
        // Signing off the main thread: the native core's work, not the screen's.
        model.sign = { challenge -> kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.Default) { engine.signBoxLink(challenge) } }
        model.accountName = { storage.value(com.sphinx.peel.storage.Setting.ALIAS)?.takeIf { it.isNotBlank() } }
        stadeumSignIn.sign = { challenge -> kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.Default) { engine.signStadeumSignIn(challenge) } }
        stadeumSignIn.accountName = { storage.value(com.sphinx.peel.storage.Setting.ALIAS)?.takeIf { it.isNotBlank() } }
        model.open(com.sphinx.peel.account.KeystoreBoxStore(context.applicationContext))
        // The proposal cards kept for this account's tribes (docs/phases/61-box-proposal-cards.md).
        com.sphinx.peel.engine.Boxes.proposals.open(storage)
        // Graph-native server alert inbox push & catch-up (`StrutMessage` in personal Strut or live fallback;
        // per-origin catch-up cursors stored in device-local `device.server_inbox_cursor`).
        val appContext = context.applicationContext
        val alertSpeaker = com.sphinx.peel.push.ServerAlertSpeaker(appContext)
        com.sphinx.peel.engine.Boxes.inbox.onEvent = { result ->
            if (result.isFresh) {
                val event = result.event
                val globalPrefs = engine.globalServerAlertPreferences()
                val serverPrefs = engine.serverAlertPreferences(event.origin)
                val normalizedOrigin = com.sphinx.peel.engine.InboxEnvelope.normalizeOrigin(event.origin)
                val serverTitle = model.links.firstOrNull {
                    com.sphinx.peel.engine.InboxEnvelope.normalizeOrigin(it.url) == normalizedOrigin
                }?.shortName
                val decision = com.sphinx.peel.engine.ServerAlertDeliveryRouter.resolve(
                    event = event,
                    globalPrefs = globalPrefs,
                    serverPrefs = serverPrefs,
                    serverTitle = serverTitle,
                    redactedBodyPlaceholder = appContext.getString(com.sphinx.peel.R.string.misc_notif_server_alert_hidden),
                )
                com.sphinx.peel.engine.Boxes.inbox.recordDelivery(
                    origin = event.origin,
                    id = event.id,
                    deliveredVia = decision.deliveredVia,
                )
                if (decision.postsNotification) {
                    com.sphinx.peel.push.Notifications.showServerAlert(appContext, event, decision)
                }
                if (decision.speaksAloud && decision.spokenText.isNotEmpty()) {
                    alertSpeaker.speak(decision.spokenText)
                }
            }
        }
        com.sphinx.peel.engine.Boxes.inbox.open(storage, model.links)
        model.inboxLinksChanged = { links -> com.sphinx.peel.engine.Boxes.inbox.sync(links) }
        // The call menu's options, one set for every chat, kept with the account.
        com.sphinx.peel.engine.Boxes.calls.open(storage.value(com.sphinx.peel.storage.Setting.CALL_START_SETTINGS)) { text ->
            storage.apply(com.sphinx.peel.storage.Storage.Commit(settings = mapOf(com.sphinx.peel.storage.Setting.CALL_START_SETTINGS to text)))
        }
        var first = true
        val observer = LifecycleEventObserver { _, event ->
            if (event != Lifecycle.Event.ON_RESUME) return@LifecycleEventObserver
            if (first) first = false else model.cameToFront()
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose {
            lifecycleOwner.lifecycle.removeObserver(observer)
            model.inboxLinksChanged = null
            com.sphinx.peel.engine.Boxes.inbox.onEvent = null
            com.sphinx.peel.engine.Boxes.inbox.close()
            alertSpeaker.shutdown()
            model.close()
            com.sphinx.peel.engine.Boxes.proposals.close()
            com.sphinx.peel.engine.Boxes.calls.close()
            model.sign = null
            model.accountName = null
            stadeumSignIn.close()
            stadeumSignIn.sign = null
            stadeumSignIn.accountName = null
        }
    }
    // A request to join a tribe this account owns: approved when it is the Jamie of a box the person linked the tribe on
    // (`BoxJamies.requested`, docs/phases/54-jamie-from-a-box.md). Only the owner is sent a request; a restore's are old.
    androidx.compose.runtime.LaunchedEffect(engine) {
        engine.incoming.collect { rows ->
            if (engine.restoreProgress.value.restoring) return@collect
            rows.filter { it.type == com.sphinx.peel.engine.MEMBER_REQUEST_MESSAGE_TYPE && !it.deleted }.map { it.chat }.distinct()
                .forEach { tribe -> com.sphinx.peel.engine.Boxes.jamies.requested(tribe, engine.jamieApprover) }
        }
    }
}

/// Says so when adding the inviter of a new account did not work: a failed key exchange is not
/// retried (it may have gone), one the core refused is (`InviterFlow.Outcome.WillRetry`).
@Composable
private fun InviterNotice(engine: Engine) {
    val toast = com.sphinx.peel.ui.toast.LocalToast.current
    val context = LocalContext.current
    androidx.compose.runtime.LaunchedEffect(engine) {
        engine.inviterOutcome.collect { outcome ->
            when (outcome) {
                is InviterFlow.Outcome.Failed ->
                    toast.show(context.str(com.sphinx.peel.R.string.dash_inviter_failed, outcome.message), com.sphinx.peel.ui.toast.ToastType.Error)
                is InviterFlow.Outcome.WillRetry ->
                    toast.show(context.str(com.sphinx.peel.R.string.dash_inviter_will_retry), com.sphinx.peel.ui.toast.ToastType.Warning)
                else -> {}
            }
        }
    }
}

/// Whether this process has already noted its cold-launch lock (`Diagnostics.recordLock`).
private var coldLockNoted = false

/// Whether this process has looked on the clipboard for an invite (`MainActivity.takeClipboardInvite`): once, not again
/// on a rotation or at every return to the app.
private var clipboardInviteChecked = false
