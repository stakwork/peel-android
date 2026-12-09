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
- **A Peel room's call link that still carries Hive's `callKey` or `hiveToken`**: a call, those two dropped (never kept in the link
  or sent on), as on the Mac and the iPhone, which read `startAudioOnly` alone. Hive's own rooms (`<swarm>.sphinx.chat-.<time>`)
  are no call.
- **A Hive-worded push** (a `workspace/feature:ID` or `workspace/task:ID` child, which Hive still sends to Sphinx accounts): it
  does not decrypt, so `PeelMessagingService` shows the server's own title and body, as for any push it cannot resolve.
- **`hivemq-mqtt-client`**, the MQTT transport: a library, not Hive.
- **Talk's saved conversations** with a Hive workspace (`talk_history/<slug>_…json`): the person's own records, as on the Mac and
  the iPhone; no row opens them now. They go with the account.
- **`SidebarLayout.pinnedApps`**: the Mac's pins, carried through untouched. Its `recentApps` may still name a Hive app
  (`@<slug>/<name>`): Recent shows only ids that are a listed app's (`SidebarLayout.recent`), so it is never shown, and it ages out.

## The upgrade cleanup

`account/LegacyHive.kt`, run once the account is open (`MainActivity`'s `LegacyHiveHousekeeping`, off the main thread), silently,
in this order (peel's `AppModel` as an account loads):

1. **The wallet's grants to Hive's workspaces** (`forgetWorkspaceGrants`): every connection whose key is `org:<peer id>`. A Hive
   workspace's page was `org:<slug>`; every page Peel opens now is a linked box's (`org:box:<address>`: `OrgPageRequest` is built
   only from `BoxLink.home` and its `app`/`alone` copies) or a stranger's public app's (`origin:…`), neither of which names a peer
   id, so neither is touched, and no page can ask under an `org:<slug>` key again. If removing them fails, the pairing stays and it
   is all tried again at the next open.
2. **The pairing**, while its file is there: `hive.<account>.v1` and its key `peel.hive.<account>`, each tried. Nothing of it is read.
3. **The apps pinned from Hive** (`Setting.PINNED_APP_RECORDS`), removed when there.

**Unlike the Mac**, the grants are found by their key, not read from the pairing's `peers` first (review, 2026-12-07). On the Mac a
box's grant is keyed by its short name, which a workspace's slug could share, so only the pairing can say which are Hive's. On
Android the shapes differ, so the key says it, and the sweep also takes the grants the pairing no longer names (a workspace dropped
at a renewal, Hive disconnected before the upgrade, a workspace in the pairing's `errors`) and those of a pairing the Keystore can no
longer open. Once all of it is gone, the cleanup is a file check and two reads at each unlock.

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
- **Members' Remove**, which works now: each confirmed member shows the ends of its key under its name (cleaned of hidden and
  reordering characters), the confirm names it that way, and one removed there or in the Jamie row is not offered again for a
  minute.
- **A box page that fails to load** says "The server …", as on the Mac, not "The workspace …".

## Decided

- One pull request against `main`, Paul's commit first. #181 and #173–#175 are superseded by it.
- Nothing removed from a tribe unasked (phase 54, "One Jamie").
- Silent: no notice of what was cleaned up. A person who had only Hive sees You › Stadeum servers with how to link one.

## Not verified

- On a device or an emulator: the upgrade from a build that kept a pairing, the row, the Remove.
- Against a live tribe: who is listed, the kick's effect, the `confirmed` list and `sees_senders` from a real tribes server (read
  from stakwork/sphinx's source, `tribes/src/manager.rs` and `sphinx/src/tribes/cmd.rs`, not observed).
- With a box: the places read and the pick are as tested against stand-ins (phase 54).

Reviews (2026-12-07): an independent review and a security-only pass, each by a fresh agent; what they found is fixed above (the
row that vanished on a failed removal, a linked box's Jamie listed, one note over a mixed list, Members' confirm, the cleanup's
reliance on the pairing, the call-link keys, the "workspace" wording, leftover comments) or written down as not built (a box
believed about its Jamie's key).

Tests: `LegacyHiveTest` (a workspace's grant told by its key, the order, the pairing kept while grants could not go, nothing of a
box's), `OtherJamiesTest`, `TribeMembersTest`, `TribeJamieSectionUiTest`, `CallLinkTest`, `BoxPlacesTest`, and #181's updated suites.
Not covered by a test: `Engine.listedMembers` taking only the tribe's own list (only `TribeMembers.isListOf` is), and the Members
screen (no UI test drives it).
