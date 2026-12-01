# Phase 62 — A linked server's deliverables in the agent's DM

Status (2026-11-30): **built; JVM/Robolectric tests pass. Not run against a live server or on a device.** Work item 4 of peel's
`docs/box-agent-peer.md` (stakwork/peel#645), Android's side; item 1 there is the Mac's hand-off and the iPhone's half of this. Evan
ruled D1 (a server's peer id is its short name) and D5 (the iPhone and Android open a server's deliverable from the agent's DM on that
server, as the member) on 2026-11-30. No strut, runner or Stadeum change. Builds on phase 31 (open paths), 45 (the box link) and 58
(a box's deliverables in a tribe). Phase 61 is taken by the box proposals, built beside this.

## What it is

On the Mac, `@peel` in the agent's DM hands the turn to the Jamie of a linked Stadeum server (peel.stakwork.ai): the Mac puts each
linked server on its own strut as a peer under its short name, beside the Hive workspaces. The hand-off runs on the Mac, so a message
typed on Android reaches that Jamie too. Its reply's deliverables come back as handles through the Mac's strut's read-through,
`/peers/peel/jobs/<job>/files/plan.md` or `@peel/<app>`, and Android found no workspace named `peel` and said "@peel isn't
connected here". Now such a line names the server and opens it there, as the member.

## Built

**Which servers (`engine/BoxLink.kt`).** `BoxLink.peerId` is its `shortName` (iOS `BoxLink.peerID`, D1). `BoxLink.peers(links,
workspaces, allowsLoopback)` is a port of iOS `BoxLink.peers(of:besides:allowsLoopback:)`, the one rule for which servers the Mac puts
on its strut: in link order, each one Peel sends a token to (`reachable`), whose short name is a peer id (`AgentHandle.isPeerId`) no
workspace and no server linked before it has, and whose member's actor is one strut id segment (`AgentHandle.isId`, no `/`).
Android puts nothing on a strut; it reads this so a first hop means here what it means on the Mac. `BoxesModel.peers(workspaces)` is
that rule over the linked boxes, with the model's own `allowsLoopback`.

**Opening (`engine/Boxes.kt`).** `BoxesModel.page(server, handle, title)` (iOS `Boxes.page(on:showing:title:)`): the handle's
`onOrg` takes the hop naming the server off (a second hop stays, for the server's own read-through) and the rest opens alone on the
server's own strut UI (`OrgPageRequest.alone`, `&solo=1`) through `page(box)`, the box's existing open path: the token checked first
(`GET /apps`), renewed once on a 401, a server that no longer links the key let go and said, never in the address. A handle naming
another, or none, is null and asks no server. The page's id is the box's (`box:<url>`), so `shows` keeps it open while the server is
linked and closes it, with its token, when it goes.

**The line (`ui/apps/AgentArtifactLines.kt`).** `ArtifactOpening.server(handle, servers, inTribe)` is the server a deliverable is on:
the one of `servers` its first hop names; never in a tribe (`inTribe`), where anyone could have named the server. `whereTo` and
`action` take `servers` and `inTribe` and ask it only once no workspace opens the handle, so a workspace here with that id keeps it
(and `BoxesModel.peers` already leaves such a server off). The line then says the server's short name and a tap is
`Action.Server`, which opens through `BoxesModel.page` as a box's line does (one at a time; on the Talk screen in its own page host;
a refusal as a toast). A server comes before the deliverable's own https link, as on iOS. `AgentArtifactLine` passes
`Boxes.model.peers(Openings.live)` outside a tribe and none in one; `Openings.live` is public for it.

## Decided

- **The workspace comes first, as the Mac's strut has it.** A live workspace with the id keeps the handle; a revoked Stadeum has no
  live workspaces, so then a server of that name opens it, as the Mac's strut (which syncs `Stadeum.live` too) would.
- **Talk cards too.** The Talk screen's lines are `inTribe = false`, as iOS's are: a workspace's cards are resolved under that live
  workspace, and a box's are box targets, so neither names a server in practice.
- **No new words.** The line's place is the short name, as a box's deliverable in a tribe shows; the refusals are the box's own.

## Not ported

The Mac's half (iOS `BoxLink.strutRecord`, `ownsSession`, the card, the `＠` picker): Android puts no peers on a strut and draws no
hand-off card. Android's composer suggests a chat's people only.

## Tests

`BoxLinkTest` ("a server is a peer under its short name only where the Mac puts it", iOS's cases): off for http off this device, an
actor with a space, a `/` or a newline, a workspace's id, a short name an earlier server has, and `::1`; this device only with
loopback allowed; the second of a name once the first goes. `BoxesTest` ("a server's deliverable from the agent opens on it as its
member"): the first linked of two `127.0.0.1` servers, none beside a workspace `127.0.0.1`; a file, an app (`@127.0.0.1/board@v3`
as `?app=board%40v3`) and a second hop (`/peers/lab/…` kept) opened on the server's mount with the renewed token as bearer and never
in the address; another peer's handle and the brain's own opening nothing and asking no server. `OpeningsTest` ("a server's
deliverable from the agent opens on the server linked here"): a file, an app and a second hop naming `peel` and tapping to
`Action.Server`; the server before a link; a workspace `peel` keeping it, offered the server or not; nothing in a tribe (its link
still opens there), nothing for `@globex`, and "On your Mac" for the brain's own. `AgentArtifactLinesUiTest` ("a server's
deliverable names the server and opens there as the member"): the line drawn with "· peel", a tap opening the page on
peel.stakwork.ai as the member, and the same line in a tribe saying "@peel isn't connected here" and opening nothing.

Not tested: a real server's page on a device. To try one: link a debug build to a local strut (phase 45, "End to end"), then put a
message in the agent's DM whose `metadata.peel.artifacts` names `/peers/127.0.0.1/jobs/<job>/files/<file>` (as runner writes a
hand-off's deliverables).
