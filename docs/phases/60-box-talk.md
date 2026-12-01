# Phase 60 — Talk to Jamie on a linked box

Status (2026-11-30): **built; JVM/Robolectric tests pass. Not run against a live box or on a device.** Work item 2 of peel's
`docs/box-talk.md` (stakwork/peel#639), Android's side; item 1 is the Mac and iPhone (stakwork/peel). Evan took every default
(D1–D5) on 2026-11-30. No strut, Stadeum or sphinx-voice change: a box's strut already forwards a 1:1 `POST /voice/calls` (no
`mode`) from the person's token to its voice service, which answers Talk's contract (`{ url, room, token, identity, agent, voice,
encrypted }`). Builds on phase 26 (Talk to Jamie), 45 (the box link), 56 (the box's `GET /voice/calls`) and 58 (a box's cards).

## What it is

Talk to Jamie reached only Hive workspaces (`Stadeum.talkHomes`). A person linked to a self-hosted Stadeum box now gets a Talk row
for each box whose voice service answers, after the workspaces' in Apps, and the call starts as the box's member. A box is still not
a Hive org: nothing here puts one in `Stadeum.live`.

## Built

**Which boxes talk (`engine/BoxCalls.kt`).** `BoxCallStatus.talk` is true for any answer read from a 200 to `GET /voice/calls` (D1),
whatever `group` says: the 1:1 call uses strut's recognizer for each turn and does not wait for the streaming one. 404 (a strut from
before the route), 405 (a voice service from before group calls, which has no `GET /calls`) and 503 (no voice service, or it is down)
are `BoxCallStatus.NONE` (`talk` false). 405 used to throw (and so read as "could not be asked"); now it is an answer. A read that
fails keeps what the box said of Talk before (the plan: a box down at that moment says so when the call starts); what it said of group
calls still falls back to none, as phase 56 decided. `BoxCalls.talkHomes` is one `TalkHome` per linked box that talks, in link order.
A box not read yet has none; a box forgotten or let go loses its row at once (the list is filtered by `BoxesModel.links`).

**The home (`engine/Talk.kt`).** `TalkHome.of(BoxLink)`: id `box:<BoxLink.url>` (`BoxLink.peer`, never a slug or `@development`),
name `BoxLink.shortName`, its address, and **no token**: the token stays with the link, read again on each start, so Try again after a
renewal uses the new one. `isBox` says which; `caption` is what the row says under the name (a box's host, a workspace's `@<id>`, the
development home's address). `TalkHome.startCall` refuses a box's home, and `TalkHome.of(HivePeer)` refuses a peer id that starts
with `box:`, so neither path can stand in for the other. History is kept by the home's id, so a box has its own.

**Starting (`BoxCallsClient.talk`, `BoxCalls.talk`, `ui/talk/TalkStore.kt`).** `TalkStore.start` sends a box's home to `startBox`,
which `CallController` sets to `Boxes.calls.talk`; a workspace's goes to `TalkHome.startCall` as before. `BoxCalls.talk` finds the
linked box by the home's id (none: "Peel is no longer linked to <name>", nothing posted) and runs `BoxesModel.asMember`: the kept
token, and on a 401 (`BoxTokenRefused`) a renewal and one more try; a box that no longer links the key is let go and said
(`notice`). `BoxCallsClient.talk` posts `TalkHome.callBody` (`{ key, voice?, artifacts: true }`, a fresh key each try) to
`<box>/voice/calls` with the token as `Authorization: Bearer` (OkHttp, no redirect followed, never in an address), and reads the
answer with `TalkTicket.parse` (`wss://`, or `ws://` on this device; the token's room; `encrypted: true`, else refused) and a refusal
with `TalkRefusal.of`, in the box's short name ("Jamie can't take calls on peel right now."). `TalkStore` says a `BoxException` in its
own words. The room is joined as for a workspace (`TalkSession`), end-to-end encrypted with the call's key.

**Apps (`ui/apps/AppsScreen.kt`).** The Talk section lists `Stadeum.talkHomes + Boxes.calls.talkHomes`: a box's row shows its short
name with its host under it (`TalkRow`, `TalkHome.caption`), with the same tap, long-press menu (New conversation, History) and
words. The boxes are read (`Boxes.calls.read`) when Apps shows or a box is linked, unless read in the last minute, and fresh on a pull.
`Stadeum.showsApps` is also true with a box that talks; nothing on screen waits on it now (Apps has been a tab of its own, always in
the bar, since phase 48).

**Cards (`TalkArtifacts.batch(text, home)`, `TalkSession`).** On a box's call each entry goes through `AgentArtifact.boxEntry` with
the home's own address (phase 58's table), never an address the payload names: anyone holding the LiveKit server's key can join a
room, so a card opens nothing but the box Peel called, as its member. A workspace's call reads them as before.

**The Talk screen's page host (`ui/talk/TalkOpener.kt`, `AgentArtifactLines.kt`, `MainTabs`).** A box card tapped on the Talk screen
opens in the Talk screen's own page host (`TalkOpener.showPage`) rather than the app's, as a workspace's card does. `TalkOpener.
workspacesChanged(live, shows)` closes it, with its token, once its box goes (`BoxesModel.shows`: forgotten, or let go), and
`MainTabs` draws it only while its workspace is in use or its box is linked. A box forgotten mid-call leaves the call up (D4): its
room was joined with a LiveKit token, not the box's.

## Decided

- **The plan's defaults** (D1–D5): any 200 talks; short name with the host under it; cards shown, opening on the box; the call stays
  up when the box goes; Mac and iPhone are a separate PR (stakwork/peel).
- **A failed read keeps the Talk row, not the group offer.** The plan keeps both on Apple; Android's phase 56 chose not to offer a box
  for a group call that could not be asked, and that stays.
- **No new words.** The rows, the menu, TalkBack's "Talk to Jamie on <name>" and the screen are Talk's own.

## Tests

`BoxCallsTest` ("Talk to Jamie on a box"): any 200 talks whatever `group` says, 404/405/503 don't and 405 does not throw; the rows in
link order with id, short name and host, a box on its own LiveKit talking but not offered for a group call; a failed read keeping the
row and a 503 dropping it; a forgotten box's row gone at once; the post to the box's address with the member's bearer and exactly
an org's body, the token never in an address; a 401 renewed once and posted again with the new token and a fresh key, and refused
again after it said without a second renewal; a box let go (renewal `403 not_linked`) said and never posted to again, and no post for
a box not linked or a workspace's home; the ticket's checks (not encrypted, a media server in the clear, a token for another room) and
a 503 in the box's words. `TalkTest`: a box's home (id, name, no token, caption, a `box:` peer refused), `startCall` refusing it,
`TalkStore.start` sending a box's to the member's start and a workspace's to its strut, and a box's cards resolved on the home's
address only (a `box` in an entry ignored, a route outside the box's files and apps dropped) while a workspace's read as before.

Not tested: the Compose rows and the page host's closing on screen (no UI test), and a real call. To try one: a local strut with
`STRUT_VOICE_URL` and sphinx-voice's 1:1 mode beside `livekit-server --dev` (peel's docs/talk.md, "Trying it locally"), linked as a box
from a debug build (phase 45, "End to end").
