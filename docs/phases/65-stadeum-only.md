# Phase 65 — Stadeum servers only

Status (2026-12-07): **built; `./gradlew testDebugUnitTest lintDebug assembleDebug` passes locally; not run on a device or an
emulator, nor against a live tribe.** Evan's ruling, 2026-12-07: Peel supports only Stadeum servers from now on, not Hive. The
Mac/iPhone side is peel's branch `feature/stadeum-only` (`docs/PLAN.md`, "Stadeum servers only"; `docs/jamie-tribes.md`, "One
Jamie"), which this mirrors.

## Where it came from

Three efforts, one change:

- **stakwork/peel-android#181** (Paul): the base, its commit kept. Removed the You › Hive card, `Hive.kt` and `Stadeum.kt`
  (the pairing, Hive's workspaces as peers, their apps, Hive's call links and tickets, `Engine.sphinxProof`), Hive app links
  (now the system's), `HivePeer`; Talk's errors renamed `TalkException`/`TalkResponse`; a file-only cleanup of the pairing.
- **stakwork/peel-android#173–#175** (Tom, stacked): the same removal, plus what #181 left, ported here by hand (the stack was
  five commits behind `main` and stacked): `PinnedAppRecord.kt` and its kept records, `AppsReadException`/`PeerRead` moved to
  `engine/AppsRead.kt` (a box's apps use them), `Openings.kt` renamed `AppLinkHandler.kt`, `AppsListing.apps` over boxes alone,
  Hive left out of comments and docs. Not taken: #173's `StadeumPeer` (deleted again in #174), #174's launch-time sweep of every
  `hive.*.v1` file and `peel.hive.*` key (one account here, `default`, and the cleanup below needs the account's database).
- **This change**: the upgrade cleanup's order, the owner's member list, the kick, and "One Jamie" (phase 54).

## Removed

The pairing (Hive's device flow, You › Hive, `HiveLink`, the Keystore store), Hive's workspaces as peers (their apps in Apps,
pinned-app records, their pages and the "Connect @slug first" link handling), Hive's calls (`CallLink.hive`, `callKey`,
`hiveToken`), Hive's call-with-Jamie and Talk homes, their strings. Linked Stadeum servers (`BoxLink`, `Boxes`, `BoxJamies`,
`BoxCalls`, `BoxStore`, `boxes.<account>.v1`) are the only thing Peel links to.

Left as they are, on purpose:

- **A Hive deliverable in a tribe** (`metadata.strut.workspace`): read as before, its line says "@<slug> isn't connected here",
  or opens its https link; a workspace's proposal posts draw no card (never ported, phase 61's D8).
- **A Hive-worded push** (a `workspace/feature:ID` or `workspace/task:ID` child, which Hive still sends to Sphinx accounts): it
  does not decrypt, so `PeelMessagingService` shows the server's own title and body, as for any push it cannot resolve.
- **`hivemq-mqtt-client`**, the MQTT transport: a library, not Hive.
- **Talk's saved conversations** with a Hive workspace (`talk_history/<slug>_…json`): the person's own records, as on the Mac and
  the iPhone; no row opens them now. They go with the account.
- **`SidebarLayout.pinnedApps`**: the Mac's pins, carried through untouched.

## The upgrade cleanup

`account/LegacyHive.kt`, run once the account is open (`MainActivity`'s `LegacyHiveHousekeeping`, off the main thread), silently,
in this order (peel's `AppModel` as an account loads):

1. **The wallet's grants to Hive's workspaces.** The workspace ids are read from the kept pairing first (`Kept.workspaces`: its
   `peers[].id`, only those that are a peer id; never a token), and each one's `org:<id>` connection removed
   (`forgetWalletConnections`). A linked box's grants are `org:box:<address>` and a public app's `origin:…`: neither names a peer
   id, so neither is touched. (On Android a box's grant is keyed by its address, so no box could have inherited a workspace's grant
   by sharing its short name, as on the Mac; this is tidying.) If removing them fails, the pairing stays, to name them next time.
2. **The pairing**: `hive.<account>.v1` and its key `peel.hive.<account>`, each tried.
3. **The apps pinned from Hive** (`Setting.PINNED_APP_RECORDS`), removed when there.

Forgetting the account removes the pairing too (You › Forget, beside the boxes' file); the database goes with the account.

Nothing else Android kept names a workspace: a call's Jamie pick is in memory only (`BoxCalls.picks`), and Hive's call-with-Jamie
never had a stored pick here.

## Found and fixed on the way

- **The owner's member list.** The tribes server answers `{ pubkey, confirmed, pending }`; `TribeMembers.parse` read `members`
  and `pending`, so the owner's Members listed only those waiting (phase 23's unchecked assumption). It reads `confirmed`, and
  `sees_senders`, the owner's mark. `Engine.listedMembers` takes only a list naming the tribe asked for (`TribeMembers.isListOf`):
  the core's answers carry no request id, and another tribe's list read meanwhile would otherwise do.
- **The kick.** `TribeMembers.kickBody` sent the member as `pubkey`; the tribes server reads a kick's member from `member` alone
  ("member required"), so Remove in Members failed. It sends `member` (and `pubkey`, as before).
- **A box's `404` to places** is `BoxPlaces.answered` false, not an answer.

## Decided

- One pull request against `main`, Paul's commit first. #181 and #173–#175 are superseded by it.
- Nothing removed from a tribe unasked (phase 54, "One Jamie").
- Silent: no notice of what was cleaned up. A person who had only Hive sees You › Stadeum servers with how to link one.

## Not verified

- On a device or an emulator: the upgrade from a build that kept a pairing, the row, the Remove.
- Against a live tribe: who is listed, the kick's effect, the `confirmed` list and `sees_senders` from a real tribes server (read
  from stakwork/sphinx's source, `tribes/src/manager.rs` and `sphinx/src/tribes/cmd.rs`, not observed).
- With a box: the places read and the pick are as tested against stand-ins (phase 54).

Tests: `LegacyHiveTest` (the ids read, the order, nothing of a box's), `OtherJamiesTest`, `TribeMembersTest`,
`TribeJamieSectionUiTest`, `BoxPlacesTest`, and #181's updated suites.
