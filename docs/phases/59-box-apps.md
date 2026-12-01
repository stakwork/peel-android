# Phase 59 — A linked box's apps in Apps

Status (2026-11-30): **built; JVM/Robolectric tests pass. Not run against a live box or on a device.** Work item 2 of Peel's plan
"A linked box's apps in Apps" (`docs/box-apps.md` in stakwork/peel, PR stakwork/peel#638; Evan took its defaults D1–D6 on
2026-11-30). Work item 1 is Peel on Mac and iPhone (stakwork/peel, `feature/box-apps`); each starts from its own `main` and they
match on the key, the source and the order. Strut needs no change. Builds on phases 45 (the box link), 48 (the Apps tab) and 58
(`OrgPageRequest.alone`).

## Why

Apps listed only the apps each Hive workspace pinned as a tab. A person linked to a Stadeum box (You › Stadeum servers) whose Hive
workspace had a copy of an app pinned, the infinite canvas, saw only Hive's copy (`@hive`), which saves to that workspace. The box's
own copy opened only from the box's own page. Apps now lists each linked box's apps too, to pin under Chats' Apps row and open on
the box as its member. A box is still not a Hive org: nothing here puts one in `Stadeum.live` or `Stadeum.apps`.

## Built

**Reading (`engine/BoxLink.kt`, `engine/Boxes.kt`).** `BoxClient.apps(link)` is `GET <box>/apps` with the person token as the bearer,
the answer at most 4 MB (`APPS_LIMIT`, the token check's): a 401 is `BoxTokenRefused`, any other refusal an `AppsReadException` with
its status, an answer that isn't JSON a `BoxException`. `BoxesModel.readApps()` reads every linked box that way as its member
(`asMember`: a 401 renewed once and read again), together, each box's apps published as it answers, one read at a time (a second
waits, then reads again), on the model's thread whoever calls it. Kept in `BoxesModel`, by box address, in memory only, never in
`Stadeum`:

- `apps`: the linked boxes' apps as last read, in the order the boxes were linked; derived from `links`, so a box forgotten or let go
  takes its apps at once.
- `unreadApps`: the linked boxes that did not answer the last read.
- `readingApps`: a read under way (Apps' spinner and pull to refresh).

**What a box lists (`engine/WorkspaceApps.kt`).** `WorkspaceApp.boxListing(answer, box)` keeps every app the box lists to its member
but the libraries strut's own member page leaves out (`LIBRARIES`: `strut/views`, strut's `web/src/page.ts`), pinned as a tab or
not (D1): no `pinned` filter and no `?pinned=1` (strut reads no query there). Names checked by `isAppName`, words cleaned and capped
as a workspace's. A box's app is a `WorkspaceApp` with `box` set to its `BoxLink.url` and no `peer`; `isOwn` is neither.

**The key.** `WorkspaceApp.id` for a box's app is `box:<BoxLink.url>#<name>` (`boxKey`, `isBoxKey`): strut's app names have no `:`
or `#` and a box's address no `#`, so it is never a workspace's `@<peer>/<name>`, the person's own `<name>`, or another box's. Pins
(`SidebarLayout.pinnedApps`) use it as they use a workspace's. No `PinnedAppRecord` is kept for a box's app (D3): `PinnedAppRecord.of`
already answers none for an app with no workspace, so `Stadeum.pinsChanged` keeps none; a box's pinned apps show once it answers. A
forgotten box's keys stay pinned, as a workspace's do after Disconnect, so the same box linked again shows them again.

**Source and order.** A box's app's `source` is the box's short name (`BoxLink.shortName`: "peel" for peel.stakwork.ai), with no
`@` (D2); Hive's stays `@hive`. `WorkspaceApp.sources`: Yours, then workspaces A–Z, then boxes A–Z. `WorkspaceApp.ordered` (Apps'
order, used by `AppsListing.apps` and `merged`): the workspaces' apps A–Z by title as before, then each box's, boxes A–Z by short
name (then address), each box's apps by title. The same app on Hive and on a box is listed twice, each under its source (D6).
`AppsListing.several`: the source shows in the caption once the apps come from more than one place (one workspace and one box are two).

**Opening.** `AppsOpenDecision.tap(app, openings)`: a box's app is `Tap.OnBox`, never routed through `Stadeum.openings` (which answers
`OnMac` for an app with no workspace); a workspace's is `Tap.Page` as before. `BoxesModel.page(app)` opens it through
`BoxesModel.page(box)` (the token checked with `GET /apps`, renewed once on a 401, a box that no longer links let go) and
`OrgPageRequest.alone("app", name, title)` (phase 58): `<box>/?app=<name>&solo=1`, the token the first request's bearer and in strut's
UI storage, never in the address. Its peer is the box's (`box:<url>`), so `MainTabs` closes it when the box is forgotten or let go
(`BoxesModel.shows`), and its app wallet is the box's Open's (`org:box:<url>`).

**UI.** `ui/apps/AppOpening.kt` `rememberAppOpener()`: the one tap for Apps and Chats' Apps row; a box's app made on the tap, one at
a time, why it did not open as a toast (`notice` or `problem`), as a box's card in a tribe says it. `AppsScreen` reads Hive and the
boxes side by side (a box never waits on Hive) when it opens, on Refresh or pull, and when a box is linked (keyed on the boxes'
addresses); lists `AppsListing.apps(visible workspaces' apps, Boxes.model.apps)`; names a box that did not answer in the existing
"Couldn't read … just now. Pull to try again." note; Refresh shows with a box linked and no Hive. `ChatsScreen` lists the same apps
under the Apps row, and reads the boxes when one of their apps is pinned (or a search wants the apps), apart from Hive's read. No new
strings: the box's short name is the source, and the notes and empty states are the ones workspaces already use. Never "box" in
what a person reads (Evan, 2026-11-30).

## The down, refused and forgotten

| What happens | What Apps does |
|---|---|
| No answer, a timeout, a 5xx, an answer that can't be read | What it listed stays; it is named in "Couldn't read … just now". A tap says why it did not open. |
| 401 | Renewed once (`asMember`) and read again. A box whose renewal says the link is gone, or that refuses even the renewed token, is let go and said once (`notice`); its apps go. |
| 403, 404 | None listed for it, and it is named, as for a workspace that lost access (`Stadeum.readApps` does the same). |
| Forgotten, the account forgotten, or locked | Its apps go at once (`forget`, `forgetAll`, `close`); a page open from it closes (`shows`). Read again at the next unlock when Apps or a pin wants them. |
| Linked again as another member | What it listed to the one before goes (`keep`). |

## Differs from Apple

- **Pin, not star.** Android pins under Chats' Apps row (`SidebarLayout`); the Mac stars (Favorites) and the Mac and iPhone keep
  Recent. Same key.
- **A box that refuses even a renewed token is let go here by the apps read** (`readApps`), as iOS's `asMember` lets one go.
  Android's `asMember` does not do that itself (phase 54 left it out; `home` does it on its own), so `BoxJamies` and `BoxCalls` still
  only say the refusal. Not changed here.
- **A box's 403/404 is named in the note**, as Android's own workspaces' are (`Stadeum.unreadAppIds` holds every failure).

## Tests

- `engine/BoxAppsTest` (Robolectric, 7): read as the member at `GET <box>/apps`, nothing more, the bearer the box's token, libraries
  and bad names left out, unpinned kept; the key never a workspace's, the person's own or another box's, both copies listed, no record
  kept; a 401 renewed once and read again; a box refusing a renewed token, or whose link is gone, let go with its apps; a box that
  doesn't answer keeps what it listed and is named, a 403 lists none, another box answers beside it; a forgotten box's apps gone at
  once, and on close and the account forgotten; a box's app opens alone on its box as the member (never through `Stadeum.openings`,
  the token checked and renewed, not in the address, none for a box not linked).
- `engine/AppsListingTest` (+2): workspaces A–Z then boxes A–Z, the sources, the source filter and search by the box's name; when the
  source shows.
- `ui/dashboard/PinnedAppsUiTest` (+1, Compose under Robolectric): a box's app under the Apps row reads "Infinite Canvas · peel" and
  pins by `box:<url>#<name>`, kept through the layout's JSON.

## Open

- Not run against a live box or on a device: Apps listing a box's apps, pinning one under Chats' Apps row, opening it on the box,
  Forget closing it.
- A box's app's icon is drawn from strut's `icon` as a workspace's is; not seen with a real box's apps.
- Two boxes with the same short name share one entry in the source filter (their apps are told apart by address underneath).
