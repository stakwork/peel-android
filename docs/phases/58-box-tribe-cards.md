# Phase 58 — A box's Jamie: deliverables as cards in a tribe

Status (2026-11-30): **built; JVM/Robolectric tests pass. Not run against a live box or on a device.** Item 4 of strut's
`plans/tribe-cards-from-a-box.md` (stakwork/strut#965), Android's side. The other items are strut's `base` on `PUT /hosts/me`
(item 1), the box's Sphinx daemon sending `metadata.strut.box` and fuller entries (item 2, stakwork/sphinx) and Peel on Apple
(item 3, stakwork/peel). Each works without the others: until the daemon sends `box`, a box's post reads as it did, with no cards.
Builds on phase 31 (the deliverable lines) and phases 45/54 (the box link, Jamie from a box).

## What it is

Hive's Jamie's replies in a tribe carry `metadata.strut = { workspace, artifacts }`, drawn as one line per deliverable under the
reply (phase 31). A Stadeum box's Jamie now names its box instead: `{ box, conversation, run, artifacts }`, where `box` is the box's
strut address (`STRUT_PUBLIC_URL`, no trailing `/`), the same string Peel keeps as `BoxLink.url`. A reader linked to that box opens
each deliverable on the box's own strut UI showing that one thing (`?artifact=` or `?app=`, `&solo=1`), as its member.

## Built

**Reading (`engine/AgentArtifact.kt`, pure).** `AgentMessages.strutEntries` reads `workspace` when the post has one (Hive's, as
before), else `box` (`BoxTarget.address`: a string of at most 512 characters with a host; anything else reads as no cards).
`AgentArtifact.boxEntry` maps each entry as the plan's §3 table does, into `AgentArtifact.box`, a `BoxTarget(box, handle)` whose handle
is on the box's own strut (no `/peers/<workspace>` hop):

| Entry | `BoxTarget` |
| --- | --- |
| `app: { name, version? }` | `AgentHandle.App("<name>[@<version>]")`: `?app=` |
| `url` that is an app's document (`/apps/<name>[/vN]/files/dist/index.html`) | the same app |
| `url` under `/jobs/<job>/files/…` or `/artifacts/<run>/…` | `AgentHandle.File(url)`: `?artifact=` |
| `peer`, `via?`, `job`, `path` | `AgentHandle.File("/peers/<peer>[/peers/<via>]/jobs/<job>/files/<path>")` |
| an absolute `https` `url` | no target, the link (`AgentArtifact.url`) |
| anything else | no card: the entry is dropped |

The names and paths go through the same checks as Hive's (`AgentHandle.file`/`app`, `isAppName`, `isPeerId`): no absolute value, no
`//`, no `.`/`..` however written, no other route (`/peers/…` or `/workflows/…` as a `url`), no `@<id>/` app, no peer's app.

**Opening.** `BoxTarget.on(links)` is the linked box at exactly the post's address, trailing `/` trimmed on both sides; nothing else
(another scheme, case, port, path or a lookalike host) matches. `BoxesModel.page(target, title)` opens it through `BoxesModel.page(box)`
(`home`: the token checked with `GET /apps`, renewed once on a 401, a box that no longer links let go), then
`OrgPageRequest.alone(query, value, title)`: the same page host request as the box's home, the token as the first request's bearer and
in strut's UI storage, never in the address. The page's peer is the box's (`box:<url>`), so `MainTabs` keeps it open while the box
stays linked (`BoxesModel.shows`).

**The line (`ui/apps/AgentArtifactLines.kt`).** `ArtifactOpening.whereTo`/`action` take the linked boxes: on a linked box,
`· <short name>` and a tap (`Action.Box`), looked up again on the tap; on any other, `· <host> isn't linked here` and no tap. An app
asks first in a tribe, naming the app and the box ("Open the app "acme/board" v3 from peel? Anyone in the tribe could have sent this
link."). A failed open shows the box's problem as a toast (it is also in You › Stadeum servers).

## Decided

- **"No card" drops the entry.** Hive's entries that open nowhere still show their title; a box's that map to nothing and have no
  https link are not drawn, as the plan's table says.
- **Names.** A linked box is named by its short name (`BoxLink.shortName`), as everywhere else on Android; a box not linked here by
  its host, as the plan words it: the reader has no other way to tell which server it is.
- **Any reader linked to the box opens it**, not only the person the turn ran as (the plan's decision 2).

## Tests

`AgentArtifactTest` (the plan's §2 example read, each table row, the refusals, `workspace` winning, a bad or missing `box`, the exact
address match, a box's app asking first), `BoxesTest` (`page(target, title)`: the solo page under the box's mount with the renewed
token as bearer and none in the address; no request at all for a target on any other address), `OpeningsTest` (a box's line on a
linked and an unlinked box), `AgentArtifactLinesUiTest` (Robolectric: the not-linked line, the confirm naming the app and box, the page
opened with the member's token).

## Not tried

- Against a live box: no daemon sends `box` yet (item 2). The plan's end-to-end check runs on peel.stakwork.ai once all four land.
- On a device or emulator.
