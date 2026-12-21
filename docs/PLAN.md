# Peel for Android

> **Hive is removed from Peel** (phase 65): the phases that built a pairing with Hive, Hive's call tickets and tribe links (26, 31
> and others below) describe code that no longer exists; Stadeum servers are linked through their Jamie app (phase 45).

Last updated 2026-11-02 (Phase 15). This is the architecture and the phase index, the
same role `peel`'s `docs/PLAN.md` plays for Mac and iPhone. Each phase has
its own file under `docs/phases/` with what is done, what is open and what
is decided; update it when you finish something, same rule as there.

## Why

`peel`'s Mac and iPhone apps are a from-scratch native Sphinx client on a
shared Rust core, built to replace the old official clients. Android is the
third platform of the same client, on the same core
(`stakwork/sphinx-rs`), so it is indistinguishable from the others at the
protocol level: the wire format, the message JSON, the side services are
fixed by what the server and the official Android app can observe.
Everything else — Kotlin instead of Swift, Jetpack Compose instead of
SwiftUI, SQLite through a plain `SQLiteOpenHelper` instead of GRDB, the
HiveMQ MQTT client instead of `mqtt-nio` — is a platform-appropriate
reimplementation of the same design, not a literal port.

Read `docs/VISION.md` next, then the phase below.

## Architecture

```
┌──────────────────────────────────┐
│ app/ui/ (Compose)                │
│ onboarding, lock, dashboard       │
│ (Chats/Payments/You/Search tabs)  │
├──────────────────────────────────┤
│ app/account/                     │
│ Account (pure helpers), PIN-     │
│ sealed SecretStore               │
└──────────────┬────────────────────┘
               │
┌──────────────▼──────────────────────────────────────────┐
│ app/engine/Engine — runs core calls, commits the state   │
│ they return; `start()` connects, and for a restored       │
│ account pages through its contacts and messages,          │
│ publishing connectionState/restoreProgress as StateFlows   │
│ for any screen to read. Every connection (not only a       │
│ fresh restore's) catches up on history since; `resume()`   │
│ reconnects and catches up again on returning to the        │
│ foreground — not yet a real keep-alive (no way to detect    │
│ a drop short of reconnecting blind)                         │
│       │                                                   │
│       ├── app/storage/Storage (SQLite): coreState,        │
│       │   setting, contact, message                       │
│       ├── app/engine/Transport (MQTT, HiveMQ client):      │
│       │   connects for real, one attempt at a time         │
│       └── app/engine/ServerConfig: the broker address,     │
│           fetched live, not hardcoded                      │
└──────────────┬────────────────────────────────────────────┘
               │ sphinxrs (generated Kotlin bindings, UniFFI)
┌──────────────▼──────────────────────────────────────────┐
│ Rust core: stakwork/sphinx via sphinx-rs/sphinx-ffi      │
│ keys, onions, key exchange, tribes, invoices, routing    │
└─────────────────────────────────────────────────────────┘
               │ MQTT over TLS
        broker + mixer (the LSP), tribes server, memes,
        LiveKit, hub (push), config endpoint
```

### The core contract

Same contract `peel`'s PLAN.md describes: the core is a library of pure
functions, each taking the seed, a unique time and the whole state (a
MessagePack map), returning what changed — state to save or delete,
topics to subscribe, payloads to publish, messages that arrived.
`Engine.run` commits what a call returns before anything else can run;
`Engine.connect` additionally performs the network half of `initialSetup`'s
result (subscribe, publish, and whatever answers come back over
`Transport`). `Engine.start`'s restore pipeline wires up three more calls
— `getMsgsCounts`, `fetchFirstMsgsPerKey`, `fetchMsgsBatch` — committing
each one's state the same way `run` always has, plus (new in Phase 3)
storing the messages and contacts each one's `RunReturn` carries.
`Engine.sendMessage` (Phase 5) is the first call this account originates
rather than only receives: still through `run`, so it still
commits+publishes under the one lock, but its own row is built by hand
from what was just sent rather than read back out of the result.

Reference implementations, in order of authority:

1. The core itself: `stakwork/sphinx` (private; ask for access, or read
   `peel`'s copy of the relevant pieces).
2. `peel`'s own Swift engine: `Sources/PeelCore/Engine.swift` and its
   extensions. The most complete reference for what a call means and what
   committing its result should eventually do.
3. The sphinxrs Kotlin bindings themselves
   (`sphinxrs/src/main/java/uniffi/sphinxrs/sphinxrs.kt`): generated, but
   the only authority on the exact Kotlin function signatures.

### Storage

One SQLite file per account (`peel-<account>.db`), via a plain
`SQLiteOpenHelper` (`app/storage/Storage.kt`) rather than Room or
SQLDelight: see that file's history for why. Two tables so far, both
ported from `peel`'s `Storage+Migrations.swift` `v1`:

- `coreState`: opaque key/value owned by the core.
- `setting`: this account's own state and configuration, one row per
  `Setting` case (`app/storage/Setting.kt`, a trimmed port of `peel`'s
  `Models.swift` `Setting` enum).

Everything one engine call changes is written through a single
`Storage.Commit` per transaction, so the account can never be
half-updated — the same rule `peel`'s `Storage.Commit`/`apply` follows.

Two more, added in Phase 3 for the restore pipeline, ported from `peel`'s
`Storage+Migrations.swift` `v1`/`v2`/`v3` (the columns a restore actually
fills, trimmed):

- `message`: one row per message a restore or a live fetch brings back;
  `status` (Phase 5) is a sent row's own delivery state
  (`PENDING`/`DELIVERED`/`FAILED`), always null for anything not sent
  from this device; `deleted` (Phase 14) is set only by
  `Storage.applyDeletes`, a type-17 message naming this one and
  confirmed delivered — never by a caller building a row by hand.
- `contact`: a pubkey, its alias/photo (parsed from its own messages, not
  core state — names and photos never are, and never for a tribe, whose
  real name/photo come from the tribes server, Phase 4), whether
  it's a tribe (`isTribe`, Phase 4 — the signal is a tribes server
  marking what it forwards, not anything the chat itself declares),
  whether the core (or, for a tribe, just being seen at all) now
  recognises it (`ready`), and — for a tribe, from the same registry
  call as its name/photo — what it charges per message
  (`pricePerMessageMsat`/`escrowMsat`, Phase 5/9/11).
- `chatState` (Phase 6): each chat's own read marker and mute level —
  synced from the server (`getReads`/`getMutes`), not decided locally;
  `readPending` marks one moved here that hasn't reached the server yet.
- `preference` doesn't exist as a table of its own yet (unlike
  PeelCore's general `PreferenceRow` registry) — Phase 11's one synced
  preference (the boost amount) lives as two rows in `setting` instead;
  a general registry is real future work once there's a second key to
  sync.

No `tribe` (the rich kind — escrow terms, membership, roles; what this
port needs of a tribe's price lives on `contact` instead, trimmed the
same way `isTribe` already was), `payment`, `invoice` or
`deviceRequest` tables yet; they come with the features that need them.

### Identity and secrets

The twelve words are generated or validated through `sphinxrs`
(`app/account/Account.kt`, pure helpers, no stored state), then sealed
under a six-digit PIN (`app/account/SecretStore.kt`'s `PinBox`): PBKDF2
at 2,500,000 iterations, AES-GCM, the exact byte layout `peel`'s
`SecretStore.swift` `PINBox` writes to the Keychain. Kept in this app's
private file storage, which Android already sandboxes to this app; not
wrapped in Android Keystore yet (`peel`'s Mac/iPhone equivalent is the
OS Keychain's own access-group restriction, layered on top of the same
PIN-derived encryption — Android Keystore-backed `EncryptedSharedPreferences`
would be the matching second layer here, not yet added).

### Platform

GrapheneOS is a first-class target: see `docs/VISION.md`. No dependency on
Google Play Services anywhere load-bearing. Android SDK, NDK (via
`cargo-ndk`, not `cross`/Docker) and the exact rebuild steps for the
`sphinxrs` bridge are in the repo `README.md`.

## Phases

| # | Phase | Status | File |
|---|-------|--------|------|
| 1 | Foundation: project scaffold, the sphinxrs FFI bridge, onboarding, PIN-sealed storage, the Storage/Engine/Transport skeleton | built; see the file for what's open | [phases/01-foundation.md](phases/01-foundation.md) |
| 2 | Connecting: `Engine.connect`, the config-fetched broker address, a real register attempt against production | built; see the file for what's open | [phases/02-connecting.md](phases/02-connecting.md) |
| 3 | Restoring: `contact`/`message` tables, `Engine.start`'s contacts-then-messages pipeline, the restore screens | built; see the file for what's open | [phases/03-restoring.md](phases/03-restoring.md) |
| 4 | Dashboard: live message storage, tribe detection, the Chats list and tab bar | built; see the file for what's open | [phases/04-dashboard.md](phases/04-dashboard.md) |
| 5 | Conversation: the chat screen, grouped message rows, sending a text message | built; see the file for what's open | [phases/05-conversation.md](phases/05-conversation.md) |
| 6 | Read state: unread counts, mute levels, synced read markers | built; see the file for what's open | [phases/06-read-state.md](phases/06-read-state.md) |
| 7 | Reply: replying to a message from the chat screen | built; see the file for what's open | [phases/07-reply.md](phases/07-reply.md) |
| 8 | Attachments: receive and show images/video/audio/PDF/files; send images (Photo/Camera) | built; see the file for what's open | [phases/08-attachments.md](phases/08-attachments.md) |
| 9 | Threads and boosts: collapsed "N replies" + a thread sheet, boost chips | built; see the file for what's open | [phases/09-threads-boosts.md](phases/09-threads-boosts.md) |
| 10 | Search: the bottom bar's Search tab, filtering the chat list by name | built; see the file for what's open | [phases/10-search.md](phases/10-search.md) |
| 11 | Profile and preferences sync: an editable name, the boost amount, synced via the memes-server preferences file | built; see the file for what's open | [phases/11-profile-preferences.md](phases/11-profile-preferences.md) |
| 12 | Calls: call-link detection and validation, the call card, starting a call, the presence feed | superseded same day by Phase 13's in-app join; see that file | [phases/12-calls.md](phases/12-calls.md) |
| 13 | LiveKit calls: a real in-app join (LiveKit Android SDK, a tile grid, mic/camera/leave) — no persistent background call, screen share or in-call chat yet | built; see the file for what's open | [phases/13-livekit-calls.md](phases/13-livekit-calls.md) |
| 14 | Message menu: Copy, Copy link, Delete (a real for-everyone delete, not a local hide) — no tribe-owner delete yet | built; see the file for what's open | [phases/14-message-menu.md](phases/14-message-menu.md) |
| 15 | Calls keep running in the background: a call survives leaving its screen, a banner (dot, title, running time, mute, leave) on every other screen, an application-scoped `CallController` and a `CallService` foreground service (microphone, camera only for video) so calls continue with the app backgrounded or the screen locked | built, not device-tested; see the file and `call-background-device-checklist.md` | [phases/15-call-background.md](phases/15-call-background.md) |
| 17 | Lock hardening: Keystore wall under the PIN blob, biometric unlock, wrong-PIN throttle, `pin_timeout`/`biometric_enabled` (synced), FLAG_SECURE, clipboard hygiene | built, not device-tested; see the file | [phases/17-lock-hardening.md](phases/17-lock-hardening.md) |
| 18 | Markdown in message text (blocks, emphasis, code, https/named links, mentions), ported from `MessageMarkup.swift` | built, not device-tested; see the file | [phases/18-markdown.md](phases/18-markdown.md) |
| 19 | Chat-list actions (mute levels, mark read/unread, swipe, long-press menu) and Retry/Discard of failed sends with reconnect auto-resend, ported from `ChatsTab.swift`/`Engine+Messages.swift` | built, not device-tested; see the file | [phases/19-chat-actions-send-retry.md](phases/19-chat-actions-send-retry.md) |
| 20 | Push and reliability: FCM under its own app id, data-only pushes named like iOS from a Keystore-sealed child-index map, reconnect on network change/foreground, call foreground service | built, not device-tested; see the file | [phases/20-push-and-reliability.md](phases/20-push-and-reliability.md) |
| 21 | Invites (signup only with an invite, make/cancel invites) and add contact, key exchange, ported from `Account.signup`/`Engine+Contacts.swift` | built, unit-tested, not device-tested; see the file | [phases/21-invites.md](phases/21-invites.md) |
| 22 | Tribe details parity (QR link, hero, Seen here) and per-chat time zone sharing, synced as the preferences file `timezone` item | built, unit-tested, not compiled or device-tested; see the file | [phases/22-tribe-details-parity.md](phases/22-tribe-details-parity.md) |
| 23 | Tribe management: join (link / pubkey@host / uuid), create, edit, leave, delete, members and join requests, approve / reject, kick, pin | written without a build; not compiled, run or device-tested; see the file | [phases/23-tribe-management.md](phases/23-tribe-management.md) |
| 24 | Remove a contact: server copy first, then the core and local rows, refused offline / for a tribe / with a payment pending, ported from `Engine+Contacts.swift` `deleteContact` | written without a build; not compiled, run or device-tested; see the file | [phases/24-delete-contact.md](phases/24-delete-contact.md) |
| 25 | Own profile photo: pick, redraw as a small JPEG, upload to the memes server's public route, store the link, remove; ported from `Engine+Account.swift` `uploadPhoto`/`setPhotoURL` | see the file | [phases/25-profile-photo.md](phases/25-profile-photo.md) |
| 26 | Talk to Jamie: the iOS voice call with an org's agent (`POST {home}/voice/calls`, end-to-end encrypted LiveKit room, transcript, artifact cards), started from Apps; replaces the Hive strut-device call | written without a build; not compiled, run or device-tested; see the file | [phases/26-talk-to-jamie.md](phases/26-talk-to-jamie.md) |
| 27 | Sign in with Sphinx: a stranger's public strut app opened from `peel://open?url=…` in a WebView, with a `strutWallet` bridge answering `host_capability` and `sign_in` (root or per-domain key); Connected apps under You | written without a build; not compiled, run or device-tested; see the file | [phases/27-sign-in-with-sphinx.md](phases/27-sign-in-with-sphinx.md) |
| 28 | Diagnostics: the event ring, run marker and previous-run classification, crash record (uncaught-exception handler, `ApplicationExitInfo`), redactor, You › Diagnostics, the Chats notice and problem record; recording call sites in engine, transport, calls | built, compiled and unit-tested on the JVM; not device-tested | [phases/28-diagnostics.md](phases/28-diagnostics.md) |
| 29 | The org-page host: a workspace's app in a WebView as iOS's `OrgPageSheet` (token as bearer and in `sessionStorage` before the page's script, folder-scoped navigation policy, no windows, downloads to the share sheet, failure screen, closes when its workspace is no longer live); step 1 of the org-page port | compiled and unit-tested (JVM + Robolectric); not device-tested; see the file | [phases/29-org-page-host.md](phases/29-org-page-host.md) |
| 30 | One page host: the org page and the public page in one generic web-view host (iOS `OrgPageSheet<Page: PhonePage>`), the app wallet's bridge on both (`WalletScope` org/origin, `WalletCaller`, `host_capability` per scope, push plumbing); step 2 of the org-page port | compiled and unit-tested (JVM + Robolectric); not device-tested; see the file | [phases/30-one-page-host.md](phases/30-one-page-host.md) |
| 31 | The ways things open in the page host: `OrgPage.hiveApp`, `Opening`/`LinkTap`, a Hive app link tapped in any message opening its page (app-wide handler), the page host at `MainTabs` level, deliverable lines in the agent's DM and tribes, Talk cards through the same host; step 3 of the org-page port | compiled and unit-tested (JVM + Robolectric); not device-tested; see the file | [phases/31-open-paths.md](phases/31-open-paths.md) |
| 32 | Wallet storage and the budget ledger: `wallet_connection` in full, `keysend`, tagged invoices (v14, iOS v33/v34), `WalletRecord`s, `WalletBudget`, the budget counted in the payment's own write; step 4 of the org-page port | compiled and unit-tested (JVM + Robolectric); not device-tested; see the file | [phases/32-wallet-storage.md](phases/32-wallet-storage.md) |
| 33 | App payments: the full wallet-protocol checks (all of strut's vectors), the engine's keysend / invoice paid / invoice made for an app with the budget in the payment's own write, `AppWallet`/`EngineWallet`, waiting/spendable; step 5 of the org-page port | compiled and unit-tested over a fake core; the native-core paths are untested; see the file | [phases/33-app-payments.md](phases/33-app-payments.md) |
| 34 | The wallet host (logic and UI): capability/call/connect/pay/lookups/list/budget/balance/info, the sheets as data, one sheet at a time, notifications after the answer, sign-in on the shared connect sheet, `WalletWords`; all ten strut scenarios replayed; steps 6a/6b of the org-page port: connect and payment sheets, Connected apps | compiled and unit-tested over a scripted wallet; sheet UI compiled only, never run on a device; see the file | [phases/34-wallet-host.md](phases/34-wallet-host.md) |
| 35 | Buying credit for a visitor's page: `buy_credit`, `buy_credit_status`, `buy_credit_cancel` (strut §1.2), `CreditPurchase`, the credit sheet, sheet withdrawal; step 7 of the org-page port | compiled and unit-tested over a scripted wallet; sheet UI compiled only | [phases/35-buy-credit.md](phases/35-buy-credit.md) |
| 36 | Apps and Talk cosmetics: lucide app icons (`LucideNames`, `AppIcons`), pull-to-refresh, Talk row menu (New conversation, History) and the local Talk history; step 8 | compiled and unit-tested; UI compiled only | [phases/36-apps-cosmetics.md](phases/36-apps-cosmetics.md) |
| 37 | All of lucide for app icons: bundled icon set, `SvgPath`/`LucideSet`, iOS alias table, `ImageVector` LRU | compiled and unit-tested; drawing not run on a device | [phases/37-lucide-icons.md](phases/37-lucide-icons.md) |
| 38 | Wallet parity: `UNSETTLED` for invoices and keysends with iOS's one forward-only rule, `pendingSends`/`oldestOpenSend` over keysends, the unrecorded-payment failing, `reconcileInBackground`, `paidState`/`isOurRequest`, publish none/unknown for app payments, dispose-path test | compiled and unit-tested; native-core paths untested; see the file | [phases/38-wallet-parity.md](phases/38-wallet-parity.md) |
| 39 | Page behaviour: Apps tap opens nothing when not connected (`AppsOpenDecision`), one holder of org/public pages as `PhoneRouter` (`PublicPageRouter`), Talk cards in the call screen's own opener (`TalkOpener`), Back on wallet sheets pinned | compiled and unit-tested; UI compiled only | [phases/39-page-behaviour.md](phases/39-page-behaviour.md) |
| 40 | Control messages of the agent's DM: envelope reader, quiet lines, request rows with their outcome, folded reads, tool rows, never unread/notified (`isControl`, Storage v15); proposals are Mac-only, skipped | compiled and unit-tested; UI compiled only | [phases/40-control-messages.md](phases/40-control-messages.md) |
| 41 | Worker onboarding (strut's human steps): an invite link's `&a=` opens a Stadeum's worker app (after signup, or at once with an account), `sign_in` sends the account's Sphinx address with the root key (iOS #557), opened public apps kept in Apps | CI-built and unit-tested; nothing run on a device; see the file | [phases/41-worker-onboarding.md](phases/41-worker-onboarding.md) |
| 42 | Page host on a phone: the blank page's two causes (WRAP_CONTENT made `100vh` 0; a page opened over another kept an emptied AndroidView), `PeelPage` logcat lines (origin-only, release builds), three more blank-page paths fixed from the code, a page's camera for its own origin (`PageMedia`, as iOS), no play-button poster, a page's file input, a public site's sign-in kept per origin (iOS f8875ad) | fixed and verified on a Pixel 9a (Vanadium) with Peel Dev; unit-tested | [phases/42-page-host-logs.md](phases/42-page-host-logs.md) |
| 43 | Test coverage for the ported-but-untested paths: Compose UI tests under Robolectric (wallet sheets, Connected apps, artifact lines, Apps rows, Talk history), WebView-level tests of the page host, an `androidTest` source set | JVM/Robolectric tests run and passing; the instrumented tests compile only, never run | [phases/43-test-coverage.md](phases/43-test-coverage.md) |
| 44 | Attachments in the agent's DM: pending files, per-picture model-sight switch, vision metadata, JPEG pictures, 32 MB cap, `read_attachment` titles | Built; `./gradlew testDebugUnitTest` and `./gradlew assembleDebug` pass (JDK 17, SDK 36, in a hive pod); the Compose UI (PendingAttachments/ConversationScreen wiring), HEIC decode, and a real agent DM against a Mac have never been run on a device/emulator | [phases/44-agent-attachments.md](phases/44-agent-attachments.md) |
| 45 | Peel links to a strut box (strut#737 §2.1, port of peel#574): `peel://strut/link` asks "Link Peel to <host> as <name>?", signs the challenge with the account key, keeps the box beside Hive's pairing (new Keystore file, Hive untouched), renews daily, You › Boxes with Open (the box's own strut UI as the member) and Forget | built; JVM-tested, the signature vector run on an emulator, end to end on an emulator against a local strut; not run on a phone | [phases/45-box-link.md](phases/45-box-link.md) |
| 46 | An invite carried across the install: strut's join page copies `sphinx.chat://?action=i&…` as it downloads Peel, and a Peel with no account reads it off the clipboard at its first focus, so a new worker goes from the download to signup to the worker app | built; JVM-tested; not run on a device | [phases/46-invite-from-clipboard.md](phases/46-invite-from-clipboard.md) |
| 47 | The twelve words can wait: onboarding no longer shows them (invite, name, PIN, then Peel); You › Twelve words says "Not checked yet" and has "Check words" (iOS `WordsScreen`) | built; JVM-tested; not run on a device | [phases/47-words-later.md](phases/47-words-later.md) |
| 48 | A Tasks tab for a worker's employers: first in the bar (and where Peel opens) once a `strut/worker` page was opened; one employer is that page in the tab with the bar kept, several a short list; the page kept alive behind the other tabs; a Tasks link (an invite after signup) lands there; Apps keeps every other public app | built; JVM/Robolectric-tested; not run on a device | [phases/48-tasks-tab.md](phases/48-tasks-tab.md) |
| 49 | A worker's invite page signs them in: a root sign-in challenge offers the account's key alone (no picker); the page an invite link's `a=` names is granted sign-in as you as it opens (new account or one already here), so Tasks opens signed in with only a toast | built; JVM/Robolectric-tested; not run on a device | [phases/49-invite-signs-in.md](phases/49-invite-signs-in.md) |
| 50 | Payments to this account arrive: a ping's online answer and a payment's settle are published (not only a key exchange's), pings are asked for on coming online (`fetchPings`) and acknowledged once their payment comes (`pingDone`); before this a key exchange's answer, sats in a chat and an employer's payout never arrived | built; JVM-tested; end to end on an emulator against a live box; not on a phone | [phases/50-answer-pings.md](phases/50-answer-pings.md) |
| 51 | A pasted or scanned worker invite opens its app too: the invite step takes `a=` however the invite came (pasted, scanned, tapped, clipboard), `InviteLink.appOf` reads strut's join link (invite after `#`), and the clipboard handoff takes the join link copied from a message | built; JVM-tested; not run on a device | [phases/51-pasted-invite.md](phases/51-pasted-invite.md) |
| 52 | Spanish (es) follows the device locale: onboarding, lock, tabs and Chats list moved to `strings.xml` with `values-es`, engine messages mapped in the UI (`ErrorText`), `localeConfig` for per-app language; no in-app picker; the other screens still English | built in part; Robolectric key/placeholder test | [phases/52-localization-es.md](phases/52-localization-es.md) |
| 53 | In-app updates: Peel checks GitHub Releases (latest) on launch (throttled, "Later" remembered) and from You › Check for updates, downloads `peel-X.Y.Z.apk` with progress, checks package/signing key/version of the file, then hands it to the system installer; release builds from the workflow only | built; JVM-tested; not run on a device | [phases/53-in-app-updates.md](phases/53-in-app-updates.md) |
| 54 | Jamie in a tribe, from a box (strut's jamie-in-tribes item 7, strut#787): the tribe owner's Jamie row in the details, "Answers from" one of the linked boxes whose strut has a Sphinx host ready (`GET /people/places`), or No Jamie; a pick is `POST`/`DELETE /people/places` with the box's person token; a private tribe's join request from that box's Jamie approved by its key; "Knows who is speaking" not ported (no `ShowSenders` on Android) | built; JVM/Robolectric-tested; not run against a live box or on a device | [phases/54-jamie-from-a-box.md](phases/54-jamie-from-a-box.md) |
| 55 | Voice Mode: a setting (You › Account) that opens Peel on a mic over a linen canvas with a type-a-message capsule; speech → the agent's DM; a grid button to the standard view | built; JVM/Robolectric-tested; not run on a device | [phases/55-voice-mode.md](phases/55-voice-mode.md) |
| 56 | Jamie from a box in a group call (stadeum group-calls.md item 3, call-canvas.md item 6; strut#881, sphinx-voice#45–47): the call menu offers each linked box whose `GET /voice/calls` says `group` on the call server's LiveKit, with "Record on the canvas"; the box asked in first (`POST /voice/calls`), then the link posted with the key after `#`; `CallLink` takes the key; encrypted group calls (data channel too); the person's own ticket from the box in the call (`POST /voice/calls/ticket`); "Jamie is recording this call on the canvas" | built; JVM/Robolectric-tested | [phases/56-box-group-calls.md](phases/56-box-group-calls.md) |
| 57 | Jamie's screen as the live app (stadeum call-canvas.md item 13, §6.5 and §8): for a person linked to the box, Jamie's screen tile loads the app its `screen` attribute names on that box, with their own token, instead of the video; a button back to the grid; the people above the big tile; "Record on the canvas" only when `GET /voice/calls` says `record` | built; JVM/Robolectric-tested; tile checked on an emulator with a faked attribute | [phases/57-live-canvas-tile.md](phases/57-live-canvas-tile.md) |
| 58 | A box's Jamie's deliverables as cards in a tribe (strut's tribe-cards-from-a-box.md item 4, strut#965): `metadata.strut.box` read where there is no `workspace`, each entry a target on that box (`?artifact=`/`?app=`, `&solo=1`) or its https link, anything else no card; opened only on the box linked at exactly that address, as its member (token checked, renewed once on a 401); an app asks first naming the box; "<host> isn't linked here" otherwise | built; JVM/Robolectric-tested; not run against a live box or on a device | [phases/58-box-tribe-cards.md](phases/58-box-tribe-cards.md) |
| 59 | A linked box's apps in Apps (peel's box-apps.md item 2): each linked box's `GET /apps` read as its member (a 401 renewed once), every app but `strut/views`, pinned or not, listed after the Hive workspaces' under the box's short name; keyed `box:<url>#<name>` for pins under Chats' Apps row, no kept record; a tap opens `?app=<name>&solo=1` on the box as its member; a box that doesn't answer keeps what it listed and is named, a forgotten one takes its apps | built; JVM/Robolectric-tested; not run against a live box or on a device | [phases/59-box-apps.md](phases/59-box-apps.md) |
| 60 | Talk to Jamie on a linked box (peel's box-talk.md item 2, stakwork/peel#639): a Talk row in Apps for each linked box whose `GET /voice/calls` answers 200 (`BoxCallStatus.talk`; 404/405/503 none), short name with the host under it, after the workspaces'; the call started as the box's member (`BoxCalls.talk` through `BoxesModel.asMember`, a 401 renewed once) with an org's body and ticket checks; its cards read on the box Peel called (`AgentArtifact.boxEntry`), opened in the Talk screen's page host and closed when the box goes; never in `Stadeum.live` | built; JVM/Robolectric-tested; not run against a live box or on a device | [phases/60-box-talk.md](phases/60-box-talk.md) |
| 61 | A linked box's Jamie's proposal cards in a tribe (peel's box-proposals.md item 4, stakwork/peel#640): `metadata.strut` `{ box, conversation, proposals }` read where there is no `workspace`, each entry a stub keyed `box:<address>` and kept (Storage v20 `proposal`); the card under the post filled from the box linked at exactly that address (`GET /proposals/:id` as its member, a 401 renewed once) when the post is taken up, the card opened or an outcome arrives, and only when its `by.conversation` is the post's; "<host> isn't linked here" otherwise; decided on the box (`POST …/decide`) by the reader whose link's actor is `by.actor`, Reject alone for `approver: "admin"`; an outcome from the same poster in the post's thread ends it | built; JVM/Robolectric-tested; not run against a live box or on a device | [phases/61-box-proposal-cards.md](phases/61-box-proposal-cards.md) |
| 62 | A linked server's deliverables in the agent's DM (peel's box-agent-peer.md item 4, stakwork/peel#645, D5): a handle whose first hop is a linked server's short name (`/peers/peel/…`, `@peel/<app>`), the server one the Mac puts on its strut (`BoxLink.peers`: reachable, a peer id, the member's actor one id segment, the first of a name, no live workspace's id), opens on that server as its member through the box's open path (token checked, renewed once on a 401), that hop taken off; the line names the server; never in a tribe | built; JVM/Robolectric-tested; not run against a live server or on a device | [phases/62-server-agent-artifacts.md](phases/62-server-agent-artifacts.md) |
| 63 | An invite that came from a link (tapped, or off the clipboard) is applied and locked on the invite step: "You're invited" with the inviter, no code shown, "Use a different invite" under Continue to go manual; manual Paste normalises like iOS | built; not run on a device | [phases/63-locked-link-invite.md](phases/63-locked-link-invite.md) |
| 64 | Chats as one list (the iPhone's 2026-11-27 change): invites, Peel's row, then every chat newest first, unread in place; no sections, layout switch, pinned apps, Threads/Mentions rows, "+" rows or search; ••• for Mentions and Threads, each page pinning itself as a chip above the list from its own bar; the bolt and New chat; Apps gains Recent and loses its pins | built; JVM/Robolectric tests written; not compiled here (CI) nor run on a device | [phases/64-chats-one-list.md](phases/64-chats-one-list.md) |
| 65 | Stadeum servers only (2026-12-07, Evan: "ONLY support stadeum moving forward, not hive"): Hive's pairing, its workspaces as peers and their apps, its call links and Talk homes, its strings are out (stakwork/peel-android#181, with what #173–#175 also removed); what an earlier build kept goes unsaid once the account opens (the wallet's grants to Hive's workspaces, then the pairing, then the pinned-app records); a tribe's owner sees each other Jamie in the Jamie row by name and key, with a Remove that asks first, never removed unasked (phase 54, "One Jamie"); the owner's member list reads `confirmed`, and a kick names `member` | built; unit tests, lint and the debug build pass locally; not run on a device or against a live tribe | [phases/65-stadeum-only.md](phases/65-stadeum-only.md) |
| 66 | Peel Authenticator (Phase 1, port of `stakwork/peel#733`): RFC 6238 TOTP & strict `otpauth://totp/...` parser (`TotpUri`, `TotpGenerator`), HKDF-SHA256 + AES-256-GCM inner-encrypted `peel.totp` sync (`AuthenticatorCrypto`, `AuthenticatorVault`, `PreferencesFile`, `Engine`) with zero SQLite rows and passive HTTP `Date` clock-skew detection, hardware-backed `KeystoreAuthenticatorStore` (`AndroidKeyWall`, wiped on Forget), non-leaking `ScanLabel`/`ScanRoute` & `Redactor`, Compose `AuthenticatorScreen` at top of You › Security (`SecureWindow`, fresh `BiometricUnlock` gate, `ON_PAUSE`/leave/60s idle wipe, 30s `SensitiveClipboard`, `CodeScanner` + manual entry + confirmation/duplicate/conflict dialogs), and `otpauth://totp` deep links (`AndroidManifest`, `MainActivity`, `MainTabs`, `AppLinkHandler`, `OrgPageHost`) | built; shared conformance vectors, JVM & Robolectric UI tests written; not compiled locally (CI) nor run on a device | [phases/66-authenticator.md](phases/66-authenticator.md) |
| 67 | The LSP's new key and tribes that move to new keys (stakwork/sphinx#460, #462, through sphinx-ffi): a moved tribe's chat re-filed under its new key (`Storage.refileChat`, `Engine.refileMoves`), its ack published, a registry's move notice handed to the core (`Engine.takeMove`), the server's invoices checked against the core's LSP key (`Engine.lspKey`), type 39 never stored | built; JVM tests pass locally against locally built bindings; waits on a sphinx-rs release | [phases/67-lsp-key-move.md](phases/67-lsp-key-move.md) |

## Open questions

- Whether the account engine (storage schema, `Commit`, `Engine`) should
  grow inside `app/` as it has so far, or move to its own Gradle module
  once UI code needs to depend on it without depending on Compose (the
  `peel` Mac/iPhone split, `PeelCore` vs. `Apps/`). Not decided; revisit
  once a second UI surface (a notification, a widget) needs engine code.
- Whether to keep `Account`/`Engine`/`SecretStore` genuinely untestable on
  a plain JVM (no native lib for the host), or invest in a host (macOS)
  build of `sphinxrs` so Robolectric tests can exercise them for real. See
  `phases/01-foundation.md`, "Learned".
