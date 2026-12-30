# Agent Guide

Read `docs/VISION.md` before anything else, then `docs/PLAN.md`
(architecture and phase index), then the phase you are working on under
`docs/phases/`. A phase with work done opens with a short status (built,
open, decided) above its journal; update the status and the journal when
you finish something. Same convention the `peel` repository (Mac/iPhone)
uses for its own `AGENTS.md`/`docs/` — read that repository's `AGENTS.md`
too when porting something from it, which is most things so far.

This file is a seed, not a finished map: it covers what exists today and
grows the way `peel`'s did, as the project does. Don't pad it with
sections for code that isn't written yet.

## Project layout

- `app/` — the Compose app (`com.sphinx.peel`).
  - `account/` — `Account` (pure helpers over `sphinxrs`: generate,
    validate, the word check), `Pin`, `SecretStore`/`PinBox` (the twelve
    words sealed under a PIN). Ported from `peel`'s
    `Engine+Account.swift` and `SecretStore.swift`.
  - `storage/` — `Storage` (`coreState`, `setting`; one SQLite file per
    account, written through `Storage.Commit`), `Setting`. Ported from
    `peel`'s `Storage.swift`/`Storage+Migrations.swift`/`Storage+Writes.swift`.
    Plain `SQLiteOpenHelper`, not Room: see `docs/phases/01-foundation.md`
    for why.
  - `account/` also holds the lock hardening (`docs/phases/17-lock-hardening.md`):
    `KeystoreKeys.kt` (Keystore seams: `KeyWall`, `StateSigner`, `BiometricKeyVault`
    + Android impls), `Lockout.kt` (pure wrong-PIN throttle), `PinTimeout.kt`,
    `SensitiveClipboard.kt`. `FileSecretStore` wraps the PIN blob in the Keystore
    (`secret.<a>.v2`) and migrates legacy `.v1`. `ui/SecureWindow.kt` = FLAG_SECURE;
    `ui/lock/BiometricUnlock.kt` = BiometricPrompt. Keep new Keystore use behind
    those interfaces so it stays JVM-testable.
  - `engine/` — `Engine` (the core contract: `run` calls a core function,
    commits what it returns), `StateCodec` (the core's MessagePack
    state-map format), `UniqueClock`, `ServerAddress`, `Transport` (MQTT,
    HiveMQ client, built but not connected to anything). Ported from
    `peel`'s `Engine.swift`, `StateCodec.swift`, `Transport.swift`.
  - `engine/RestoreCursor.kt` — a restore's resumable position
    (`Setting.RESTORE_CURSOR`); see `docs/phases/03-restoring.md`.
  - `engine/Payments.kt`, `Invoice.kt`, `Sats.kt` — money: balance checks,
    invoices, payment history, pay/request/send (ported from `Engine+Payments.swift`,
    `Invoice.swift`, `Sats.swift`); see `docs/money-parity.md`.
  - `engine/PaymentFailure.kt` — why a payment failed, read from the server's
    raw error, and the few words the screens show for it
    (`PaymentFailure.stringRes`). The raw error is kept with the payment and
    copied from its detail page, never shown. Peel's `PaymentFailure.swift`.
  - `ui/payments/` — the Payments tab, Receive/Send, the QR scanner (CameraX +
    ZXing) and the in-chat payment and request rows.
  - `engine/MediaPrefetcher.kt`, `AttachmentRules.kt` — engine-owned attachment downloads (bounded, deduped, retried; `Engine.media`) and the
    pure rules behind them (`AutoDownloadPolicy`, `AttachmentFailure`, `RetryBackoff`, `AttachmentCache` naming); `docs/phases/08-attachments.md`.
  - `StagedAttachments` (in `AttachmentRules.kt`): pure rules for pictures staged in every chat's composer before Send (`docs/phases/08-attachments.md`, "Staged photos"); `ui/dashboard/PendingAttachments.kt` holds them, `agent` flag keeps the model switch/Mac note agent-only.
  - `engine/MessageMarkup.kt`, `Mentions.kt` — message markdown parser (pure, JVM-tested) and
    mention helpers; `ui/components/MessageText.kt` draws it (`docs/phases/18-markdown.md`).
  - `engine/ChatActions.kt` (`MuteLevel`, `ReadToggle`) and `engine/SendRetry.kt` (pure
    retry/auto-resend rules; JVM-tested) back the chat-list actions and failed-send
    Retry/Discard (`docs/phases/19-chat-actions-send-retry.md`); UI in
    `ui/dashboard/ChatRowActions.kt` and `UndeliveredLine.kt`.
  - `engine/Invite*.kt`, `ContactCode.kt`, `InviterFlow.kt`, `Invites.kt` and `account/Signup.kt` — invites and
    contacts (`docs/phases/21-invites.md`): a new account only signs up with an invite; `addContact`,
    `makeInvite`, `cancelInvite`; `run(ordered = true)` publishes in PeelCore's `publishPlan` order.
  - `engine/Pings.kt` — payments to this account (`docs/phases/50-answer-pings.md`): `InboundTopic`, `InboundPublish` (which
    `handle` results are published: a ping's online answer, a settle, a live key exchange) and `PingBook` (pure, JVM-tested);
    `Engine.publishHandled`, and `afterConnect`'s `fetchPings`.
  - `engine/TribeLink.kt`, `TribeForm.kt`, `TribeMembers.kt`, `Tribes.kt` — tribe join/create/edit/leave/delete,
    members and requests, kick, pin (`docs/phases/23-tribe-management.md`): pure parsers/builders (JVM-tested) and
    `Engine` extensions over the core's tribe calls; UI in `ui/tribes/`.
  - `TribeLinks`/`TribeRoute` (in `engine/TribeLink.kt`) — the one builder/parser of tribe links (`sphinx.chat://?action=tribeV2…` and `peel://tribe?…`), the in-message link detection and the open-or-Join decision (`docs/phases/23-tribe-management.md`, "Tribe links"). Build tribe links only through it.
  - `engine/ContactRemoval.kt` — remove a contact (`Engine.deleteContact`, pure `ContactRemoval.delete`, refusals);
    `Engine.forgetContact` and `Storage.deleteContact`/`hasPendingPayment`/`serverIndexes`
    (`docs/phases/24-delete-contact.md`); UI in `ui/details/ChatDetailsScreen.kt`.
  - `engine/Talk.kt`, `TalkWave.kt` — Talk to Jamie (`docs/phases/26-talk-to-jamie.md`): `TalkHome`/`TalkTicket`/`TalkRefusal`/`TalkVoice`,
    `TalkPhase`, `TalkTranscript`, `TalkArtifacts` (pure, JVM-tested, HTTP behind `TalkHttp`); session and screen in `ui/talk/`
    (`TalkStore`, `TalkSession`, `TalkScreen`), held by `MainTabs` beside the group call (one call at a time).
  - `engine/VisitorSignIn.kt`, `PublicApp.kt`, `WalletHost.kt`, `StorageWalletConnections.kt` — Sign in with Sphinx
    (`docs/phases/27-sign-in-with-sphinx.md`): `VisitorChallenge`/`SignInRequest`/`SignInKey`, `Seller`, `PublicAppLink`
    (`peel://open?url=…`, HTTP behind `PublicAppHttp`), and the pure `WalletHost` (`host_capability`, `sign_in`) over
    injected storage/signer/person/clock (all JVM-tested), `WalletProtocol` (iOS `integer` reading) and `WalletErrors`
    (strut's error body) in `WalletProtocol.kt`/`WalletHost.kt`, `TextLine.kt` (`TextLine.clean`, page text made safe to
    show); `Engine.signVisitor`; `Storage` table `wallet_connection` (v13).
    UI in `ui/page/` (`SignInSheet`, `PublicPageRouter`; the page itself is the one host, below) and
    You › Connected apps.
  - `diagnostics/` — on-device diagnostics (`docs/phases/28-diagnostics.md`, port of `peel`'s `PeelDiagnostics`): `Diagnostics` (the
    entry point: `record*`, `note`, `setAction`; no-ops before `CrashRecorder.install`), `DiagnosticEvent`, `DiagnosticsRing`,
    `RunMarker`, `Redactor`, `CrashRecord`, `ExitInfo` (pure, JVM-tested) and `CrashRecorder.kt` (the Android parts: crash handler,
    `ApplicationExitInfo`, lifecycle). Events carry enums and numbers only; free text goes through `Diagnostics.redact`. UI in
    `ui/diagnostics/` (You › Diagnostics, the Chats notice, the problem record).
  - `call/` — `CallController` (application-scoped owner of the group call and Talk to Jamie; `MainTabs` only observes it),
    `CallService` (foreground service, the lifecycle anchor), `ForegroundTypes` (pure type selection, JVM-tested);
    `PeelApplication` installs the controller (`docs/phases/15-call-background.md`).
  - `engine/OrgPage.kt`, `OrgPageRules.kt`, `OrgDownloads.kt` — the org-page host (`docs/phases/29-org-page-host.md`): pure `StrutUI`,
    `StrutAppLink`, `OrgPageRequest` (url + token + `handOver` script, `serves`, `request(at:)`), `OrgNavigation` (navigation and
    new-window policy), `OrgPageRules` (iOS wording, download names), `OrgDownloads`; JVM-tested. The web view that applies them is
    `ui/apps/OrgPageHost.kt` (`OrgPageScreen`, `OrgPageClient`, `OrgPageController`); `AppsScreen` opens it and closes it when
    its box is unlinked.
  - `engine/PhonePage.kt` (`PhonePage`, `PublicPage`), `StrutWallet.kt`, `WalletHost.kt` (`WalletScope`, `WalletCaller`, `WalletPush`) — one page host
    (`docs/phases/30-one-page-host.md`): `ui/apps/OrgPageHost.kt` (`OrgPageScreen`) shows an org's page and a stranger's public page alike,
    `ui/apps/OrgWalletBridge.kt` is the app wallet's bridge on both, `ui/page/PhoneWalletSheets.kt` its sheet slot and notice; `Engine.walletHost`.
  - `engine/PageLog.kt` + `pageLog` in `ui/apps/OrgPageHost.kt`, `engine/PageMedia.kt` (a page's camera/microphone for its own origin) — the page host's logcat lines (tag `PeelPage`, release builds too; an address's origin only, never a path, query, header or token) and the blank-page fixes (`docs/phases/42-page-host-logs.md`).
  - `engine/AgentArtifact.kt` (`AgentHandle`, `AgentArtifact`, `AgentMessages`), `AppLinkHandler.kt` (`AppLinkHandler`) — the ways things open in the page host
    (`docs/phases/31-open-paths.md`): `peel://open` and tribe links (`ui/apps/PageOpening.kt` `LocalLinkOpener`, provided at `MainTabs`, which also holds the one org page), the agent's
    DM and a tribe's deliverable lines (`ui/apps/AgentArtifactLines.kt`), Talk cards.
  - `BoxTarget` and `AgentArtifact.boxEntry` (in `engine/AgentArtifact.kt`), `BoxesModel.page(target, title)`, `OrgPageRequest.alone` — a box's Jamie's deliverables in a tribe
    (`docs/phases/58-box-tribe-cards.md`, strut's tribe-cards-from-a-box.md item 4): `metadata.strut.box` read where there is no `workspace`, opened only on the box linked at exactly that address.
  - `BoxCallStatus.talk`, `BoxCallsClient.talk`, `BoxCalls.talkHomes`/`talk` (in `engine/BoxCalls.kt`), `TalkHome.of(BoxLink)`/`isBox`/`caption`, `TalkArtifacts.batch(text, home)`, `TalkStore.startBox`/`start`,
    `TalkOpener.boxesChanged(shows)` — Talk to Jamie on a linked box (`docs/phases/60-box-talk.md`, peel's box-talk.md item 2): a Talk row in Apps per box whose `GET /voice/calls`
    answers 200, started as the box's member (`BoxesModel.asMember`), its cards on that box alone; a box's `TalkHome` keeps no token.
  - `BoxLink.peerId`/`BoxLink.peers` (in `engine/BoxLink.kt`), `BoxesModel.peers`/`page(server, handle, title)`, `ArtifactOpening.server`/`Action.Server` (in `ui/apps/AgentArtifactLines.kt`) — a linked
    server's deliverables in the agent's DM (`docs/phases/62-server-agent-artifacts.md`, peel's box-agent-peer.md item 4): a handle's first hop naming a server the Mac puts on its strut (its short
    name) opens on that server as its member, the hop taken off; never in a tribe.
  - `engine/WalletModel.kt` (`WalletConnection`, `WalletMethod`, `WalletRenewal`, `KeysendRecord`, `WalletRecord`, `WalletBudget`) and `Storage` v14 (`wallet_connection`, `keysend`, `invoice.connection/app/preimage`,
    `Storage.Commit.walletBudget`, `walletRecords`, `keepPreimage`) — the app wallet's storage and budget ledger (`docs/phases/32-wallet-storage.md`).
  - `engine/WalletProtocol.kt` (`checkParams`, `resultProblems`, `notificationProblems`, `connectionRequestProblems`, `WalletRefusal`), `AppPayments.kt` (`AppPayments`, `PaymentRunner`, `AppWallet`, `EngineWallet`) and
    `Payments.kt`'s `Engine.paymentRunner()`/`engineWallet()` — the app-payments engine over the core (`docs/phases/33-app-payments.md`).
  - `engine/WalletHost.kt` (`WalletHost`, `WalletConnectSheet`, `WalletPaymentSheet`, `WalletPerson`), `WalletWords.kt` — the wallet host over `EngineWallet` for every scope (`docs/phases/34-wallet-host.md`); `Engine.walletHost`. UI (6b): pure `engine/WalletSheetState.kt` (`ArmingGate`, `WalletPayStep`, `WalletConnectForm`, `ConnectedAppRow`), `ui/page/PhoneWalletSheets.kt` + `WalletSheets.kt` (connect and payment sheets), You › Connected apps in `ui/you/YouScreen.kt`.
  - Wallet parity (`docs/phases/38-wallet-parity.md`): `InvoiceRecord.Status.UNSETTLED`, `Storage.markSendStatus` (the one forward-only rule over message/invoice/invite/keysend), `Storage.pendingSends`/`oldestOpenSend`/`paidState`/`isOurRequest`,
    `SendStatus.unrecorded`, `Engine.reconcileInBackground`/`fetchBackToOpenSends`, `Published.None`/`Unknown` and `Engine.coreErrors` for app payments.
  - `engine/CreditPurchase.kt` (`CreditPurchase`, `CreditReply`, `HostCapability`), `WalletHost.kt` (`buy_credit*`, `WalletCreditSheet`, `creditKey`, sheet withdrawal) — buying a visitor's credit (`docs/phases/35-buy-credit.md`); sheet `WalletCreditPhoneSheet` in `ui/page/WalletSheets.kt`.
  - `engine/LucideNames.kt`, `TalkHistory.kt` (`TalkHistoryStore`, local saved Talk conversations), `ui/apps/AppIcons.kt`, `ui/talk/TalkHistoryScreen.kt` — Apps icons, pull-to-refresh and the Talk row menu
    (`docs/phases/36-apps-cosmetics.md`).
  - `engine/SvgPath.kt`, `LucideSet.kt` (+ `LucideNames.kt`), `ui/apps/AppIcons.kt`, `assets/lucide/icons.json`, `tools/lucide-convert.py` — all of lucide as app icons (`docs/phases/37-lucide-icons.md`): pure path parser and
    primitives→paths (JVM-tested), the bundled icon set (ISC, `assets/lucide/LICENSE`), `ImageVector`s in an LRU.
  - `engine/AppsOpenDecision.kt` (Apps list rules), `ui/page/PublicPageRouter.kt` (iOS `PhoneRouter`'s `orgPage`/`publicPage`/`waitingLink`, held by `MainActivity` and passed to `MainTabs`), `ui/talk/TalkOpener.kt` (+ `LocalTalkOpener`: a Talk card's page/link) — page behaviour (`docs/phases/39-page-behaviour.md`).
  - `engine/ControlEnvelope.kt`, `AgentChat.kt` (`ControlEnvelope`, `ControlMessage`, `ControlMessages`, `AgentToolLine`, `AgentJob`, `AgentExtras`, `AgentRequest`, `AgentReads`, `AgentToolTitle`, `ControlPlan`) and `Storage` v15 (`message.isControl`) — the agent's control messages
    (`docs/phases/40-control-messages.md`): a quiet line, a request's one row or nothing, tool rows above a reply, never unread or notified; UI `ui/dashboard/ControlRows.kt`. Proposals are Mac-only and not ported.
  - `InviteLink.appOf` (`engine/Invite.kt`), `OpenedApp` (`engine/PublicApp.kt`), `Storage` v16 `public_app`, `PublicPageRouter(opened)`, `AppsScreen(onOpenPublic)`,
    `VisitorSignature.address`/`Engine.signInAddress` — worker onboarding (`docs/phases/41-worker-onboarding.md`): an invite link's `&a=`
    opens a public app, `sign_in` sends the account's Sphinx address with the root key, opened public apps stay in Apps.
  - `engine/ModelSight.kt` (`ModelSight`: which pending pictures the model may see), `AttachmentMetadata.kt` (`vision`, `merged`: `{"peel":{"v":1,"vision":true}}` merged into the time-zone metadata), `AgentAttachments` in `AttachmentRules.kt` (32 MB send limit, 4096 px, the Mac note, `jpegName`),
    `AgentToolTitle`/`AgentRequest.words` for `read_attachment`/`attachments.read` — attachments in the agent's DM (`docs/phases/44-agent-attachments.md`): files are held pending until Send (`ui/dashboard/PendingAttachments.kt`, `PendingTray`), pictures become JPEGs; threads still send on pick.
  - `engine/BoxLink.kt` (`PeelLink`, `BoxChallenge`, `BoxLinkOffer`, `BoxLink`, `BoxClient`/`BoxHttp`), `engine/Boxes.kt` (`BoxesModel`, `Boxes.model`, `BoxWords`), `account/BoxStore.kt` (`KeystoreBoxStore`), `account/LegacyHive.kt` (`LegacyHive`), `Engine.signBoxLink` — Peel linked to a strut box
    (`docs/phases/45-box-link.md`, port of peel#574): `peel://strut/link`, renewal, You › Stadeum servers (always shown with linking instructions when empty); a box's page is the one page host's. Linked Stadeum servers are all Peel links to (`docs/phases/65-stadeum-only.md`): what an earlier build kept of Hive goes unsaid once the account opens (`LegacyHive.forget`: the wallet's `org:<peer id>` grants, then the pairing, then the pinned-app records).
  - `engine/StadeumSignIn.kt` (`StadeumSignInOffer`, `StadeumSignInClient`, `StadeumSignInModel`, `StadeumSignInWords`) — `peel://stadeum/signin`: signs in to a Stadeum server, or links Peel to the person its challenge names and to the box its answer names next
    (`docs/phases/45-box-link.md`, "One yes for two servers").
  - `engine/BoxPlaces.kt` (`BoxPlaces`, `PlacesClient`), `engine/BoxJamies.kt` (`TribeJamie`, `BoxJamies`, `Boxes.jamies`), `BoxesModel.asMember`,
    `Engine.approveWaitingMember`/`incoming`, `ui/details/TribeJamieSection.kt` — Jamie in a tribe from a box (`docs/phases/54-jamie-from-a-box.md`,
    strut's jamie-in-tribes item 7): the owner's Jamie row picks a linked box (`/people/places`), Jamie's join approved by the box's key.
    Under it, "One Jamie" (`TribeJamie.otherJamies`, `BoxJamies.others`/`removeOther`, `TribeOwner`, `Engine.listedMembers`/`tribeOwner`): each other
    Jamie in the tribe (marked, or sharing Jamie's name; never a linked box's) by name and key, with a Remove that asks first; nothing said until every linked box answered.
  - `WorkspaceApp.box`/`isOwn`/`boxListing`/`boxKey` (`engine/WorkspaceApps.kt`), `BoxClient.apps`, `BoxesModel.readApps`/`apps`/`unreadApps`/`page(app)`,
    `AppsListing.apps`/`several`, `AppsOpenDecision.tap`, `ui/apps/AppOpening.kt` (`rememberAppOpener`) — a linked box's apps in Apps (`docs/phases/59-box-apps.md`):
    read as the member, every app but `strut/views`, keyed `box:<url>#<name>`, opened alone on the box.
  - `engine/Proposal.kt` (`ProposalRecord`, `ProposalCard`, `BoxProposalPost`, `TribePost`, `KeptProposal`, `ProposalStore`), `engine/BoxProposals.kt`
    (`BoxProposalsClient`, `ProposalCardView`, `ProposalWords`, `BoxProposals`, `Boxes.proposals`), `Storage` v20 `proposal`, `ui/dashboard/ProposalCards.kt`,
    `TextLine.block` — a linked box's Jamie's proposal cards in a tribe (`docs/phases/61-box-proposal-cards.md`, peel's box-proposals.md item 4): a post's
    `metadata.strut` `{ box, conversation, proposals }` read where there is no `workspace` (stubs only), keyed `box:<address>`; the card filled from
    `GET <kept link>/proposals/:id` as the member (`asMember`) only when the post is taken up (`ConversationScreen` passes a tribe's rows to `noticed`),
    the card is opened or an outcome arrives, and only when `by.conversation` is the post's; decided on the box (`POST …/decide`) by the reader whose
    link's actor is `by.actor`; an outcome from the same poster in the post's thread ends it. No Hive tribe cards, no end-of-chat list.
  - `engine/BoxCalls.kt` (`BoxCallStatus`, `BoxTicket`, `BoxCallsClient`, `BoxCalls`, `Boxes.calls`), `engine/CallEncryption.kt` (`CallEncryption`,
    `CanvasRecording`), `CallLink.encryptionKey`, `CallServer.isMediaServer`/`ticketOn`, `ui/dashboard/CallJamieItems.kt` — Jamie from a box in a
    group call (`docs/phases/56-box-group-calls.md`): the call menu's box pick and "Record on the canvas", the box asked in before the link
    (with the key after `#`) is posted, encrypted group rooms (`CallSession.options`; the data channel's encryption is turned on by hand),
    and the person's own ticket from the box in the call. `CallChat.sender` names an in-call chat line by the identity LiveKit's server
    stamped (`DataReceived.participantIdentity`, livekit-android ≥ 2.31.0), never by the payload except a line Jamie relays.
  - `engine/JamieScreen.kt` (`JamieScreen.link`/`place`), `OrgPageRequest.app`, `BoxCallStatus.record`/`BoxCalls.recordable`,
    `CallSession.showGrid`/`gridScreens`, `CallScreen`'s `livePage` (`OrgPageScreen(bare = true)` from `MainTabs`) — Jamie's screen as the
    live app (`docs/phases/57-live-canvas-tile.md`): the app its `screen` attribute names, opened in the big tile on a linked box with the
    person's token; the people above the big tile; a button back to the grid; "Record on the canvas" only when the box says `record`.
  - `engine/AppsListing.kt` + `engine/KeptApps.kt` (`KeptAppKey`, `KeptAppEntry`, `KeptAppStore`, JVM-tested) + `ui/dashboard/KeptPage.kt` (`KeptPage`, `KeptAppPages`, Robolectric-tested) + the Apps tab (`MainTab.APPS`; replaced the former Tasks tab) — Apps
    (`docs/phases/48-tasks-tab.md`): lists linked boxes' apps and opened public apps; up to 3 apps opened inside Apps stay composed (unplaced and paused via `KeptPage` / `OrgPageScreen(shown = false)`) across leaves and section switches so switching to Chats and returning to an app never reloads its WebView.
  - `ui/dashboard/ChatsScreen.kt`, `ChatSections.kt` (`ChatSections.items`/`latest`, `ChatsPage`), `SidebarLayout.kt` (`pinnedPages`,
    `recentApps`, `withPagePinned`, `withOpened`, `recent`; `pinnedApps` read only), `ui/components/CapsuleChip.kt`, Recent in
    `ui/apps/AppsScreen.kt` — Chats as one list (`docs/phases/64-chats-one-list.md`, port of the iPhone's 2026-11-27 change): invites,
    Peel's row, then every chat newest first; ••• for Mentions and Threads; each of those pages pins itself as a chip above the list
    (`PagePinButton`, in its bar); the bolt and New chat;
    no sections, search or pinned apps. Apps shows the apps opened last and no longer pins.
  - Test coverage (`docs/phases/43-test-coverage.md`): Compose UI tests under Robolectric (`ui-test-junit4`; `robolectric.properties` pins sdk 35), the sheets take a `clock` for the arming delay, and an `app/src/androidTest` source set (signing vectors, payment runner, Storage upgrade, a real WebView over MockWebServer) that compiles but has never run.
  - `engine/MessageQuery.kt`, `ChatSearch.kt`, `Storage.searchMessages` (+ `Storage` v19: `message.content`, FTS5 `messageText`, `LIKE` fallback),
    `ui/dashboard/ChatSearchBar.kt` — in-chat message search (`docs/phases/05-conversation.md` "In-chat search", port of peel#576): `MessageQuery`
    (words, "phrases", `from:`; `ftsMatch`, `snippet`), `ChatSearch` (observable state: status, stepping, `historyNote` while history still syncs,
    Return waiting for matches); the bar and the results sheet; the chat's 3-dots menu starts it. Not compiled or run when written.
  - `update/` — in-app updates (`docs/phases/53-in-app-updates.md`): pure `UpdateRelease.kt` (`ReleaseVersion` tag→code as release.yml, `ReleaseParser`,
    `UpdateFailure`, `ReleaseNotes`), `UpdateChecker.kt` (`UpdateChecker`, `UpdateSchedule` throttle/Later, `UpdateHttp`/`UpdateStore` seams), `ApkDownload.kt`
    (`ApkDownloader`, `UpdateFiles`, `UpdateDownload` = APK + optional v4 `.idsig`, `ArchiveCheck`), `UpdateController.kt` (state machine over `ApkInstaller`), `UpdateText.kt`; Android parts only in
    `AndroidUpdate.kt` (OkHttp, prefs, PackageManager, FileProvider install intent, or a PackageInstaller session with the `.idsig` for a system-app Peel + `InstallResultReceiver`, `Updates` singleton). UI: `ui/update/UpdateUi.kt` (`UpdateHost`, in
    `MainActivity`) and You › Check for updates. `BuildConfig.UPDATES_ENABLED` is true only for a release build with a supplied `VERSION_CODE`.
  - `engine/VoiceMode.kt` (`VoiceModePrefs` key `voiceMode`, with `onEnabledChanged` bridging it live into Compose across screens; `VoiceModeRoute`,
    `Linen.flecks`, `VoiceModeText`, `VoiceModeReply.latest`/`text` — the agent's replies since the person's own newest message, read fresh from
    `storage.messages`, ported from peel's `VoiceModeReply`), `engine/SpokenText.kt` (reply markdown →
    sentence-sized, length-capped speech, ported from peel's `SpokenText.swift`), `engine/VoiceMachine.kt` (the idle/listening/hearing/sending/waiting/speaking
    phase reducer, mute and the command vocabulary, ported from peel's `VoiceModeState.swift`), `engine/VoiceCommandParser.kt` (the English phrase table and
    parser — "peel send", "peel mute", … — ported from peel's `VoiceCommand.swift`), `engine/EchoFilter.kt` (tells Peel's own TTS reply apart from the user,
    ported from peel's `EchoFilter.swift` — narrower on Android, see the phase doc), `VoiceAutoSend`/`VoiceModePrefs.autoSend`/`autoSendSeconds`
    (silence-timeout settings, ported from peel's `VoiceDefaults`/`VoiceSettings`), `engine/TinyAsrModelStore.kt` (TinyASR model catalog, locale selection, and SHA-256-verified gzip downloader), `ui/voice/TinyAsrRecognizer.kt` (continuous 16 kHz `AudioRecord` + `:tinyasr` native streaming recognizer), `ui/voice/VoiceModeScreen.kt`
    — Voice Mode (`docs/phases/55-voice-mode.md`): a setting (You › Account) that opens a mic-on-linen screen first; speech/typed text goes to the agent's DM
    via `Engine.sendMessage`; `MainActivity.PeelApp` routes, and its grid button turns the setting off rather than hiding the screen for just this launch.
    Speech-to-text runs 100% on-device via `:tinyasr` (`libtinyasr_jni.so`, `arm64-v8a`/`x86_64`, verified by `scripts/verify-tinyasr-checksums.sh`) with on-demand SHA-256-verified model downloads from `TelegramMessenger/TinyASR`.
  - `engine/TotpUri.kt`, `TotpGenerator.kt`, `AuthenticatorCrypto.kt`, `AuthenticatorVault.kt`, `account/KeystoreAuthenticatorStore.kt`,
    `ui/authenticator/AuthenticatorScreen.kt` — Peel Authenticator Phase 1 (`docs/phases/66-authenticator.md`, port of `stakwork/peel#733`):
    RFC 6238 TOTP and strict `otpauth://totp/...` parsing, HKDF-SHA256 + AES-256-GCM `peel.totp` sync inside `/preferences` with zero SQLite
    rows (live entries and secret-free tombstones live solely in `KeystoreAuthenticatorStore`, wiped on Forget), passive HTTP `Date` clock-skew
    detection, `ScanLabel`/`ScanRoute` non-leakage & `Redactor` scrubbing, `SecureWindow` + fresh `BiometricUnlock` gate + `ON_PAUSE`/60s idle
    re-lock, 30s `SensitiveClipboard`, confirmation/conflict dialogs, top of You › Security, and `otpauth://totp` deep links (including `OrgPageHost`).
  - `ui/` — Compose screens and the pieces they share.
    - `theme/` — `Theme`, colours taken from `peel`'s
      `Apps/Shared/Theme.swift`.
    - `components/` — `PinPad`, `NumberedWords`, `WordEntry`,
      `WordCheckBoxes`. Ported pixel-for-pixel from `peel`'s
      `PhoneControls.swift`/`PinPad.swift`.
    - `onboarding/`, `lock/`, `home/` — new account or restore, the PIN
      lock screen, a placeholder account screen (no chat list yet).
  - `push/` — FCM (`PushRegistrar`, `PeelMessagingService`), `Notifications`
    (channels, deep-link intents), `MessageNotifier`, `PushKeyStore`,
    `PushApp` (own hub app id), `PushNames`/`PushNameStore`/`PushNameSync`
    (iOS-style chat naming of data-only pushes). Firebase `google-services.json`
    goes in `app/` (git-ignored).
    `call/CallService` is the call foreground service; `engine/ConnectionWatcher`
    reconnects on network change/app start. `docs/phases/20-push-and-reliability.md`.
  - `MainActivity.kt` — routes between those three screens.
- `sphinxrs/` — generated UniFFI Kotlin bindings to the Rust core
  (`uniffi.sphinxrs`) plus the native `libsphinxrs.so`. Do not hand-edit;
  see the repo `README.md`, "Regenerating the sphinxrs bridge".

## Conventions

- **Port, don't invent.** Before writing a new piece of client logic
  (anything that isn't pure Compose UI), check whether `peel`'s Mac/iPhone
  apps already have it and read that file first. The wire protocol, the
  server's expectations and the security properties (the PIN-sealing
  scheme, TLS defaults) are already decided there; Android matching them
  is the point, not a free choice each time.
- **Say what's not ported, and why, in the same file or its doc.** Several
  files here are deliberately a fraction of their Swift original (`Engine`
  has no message/contact/tribe handling yet because `Storage` has no
  tables for them). Don't let that scope-narrowing go unstated: a future
  session (or reviewer) needs to know it's a known gap, not a missed spot.
- **Test what doesn't need the native library; say plainly what does.**
  `Account` and `Engine` can't be unit-tested on a plain JVM yet (no host
  build of `sphinxrs` to load); `StateCodec`, `ServerAddress`, `Pin` and
  the pure parts of `Account` can and do have tests. Don't skip a test
  because "it's all tied up with sphinxrs anyway" without checking
  whether the specific logic actually needs it.
- **Update `docs/` when you land something**, the phase file's Status and
  Journal at minimum. A session that builds a feature and doesn't record
  it is lost context for the next one.
