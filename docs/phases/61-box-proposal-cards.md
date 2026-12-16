# Phase 61 — A linked box's proposal cards in a tribe

Status (2026-11-30): **built; JVM/Robolectric tests pass, the app builds. Not run against a live box or on a device.** Work item 4 of
Peel's plan "A linked box's proposals in Peel" (`docs/box-proposals.md` in stakwork/peel, PR stakwork/peel#640; Evan took every
default, D1–D8, on 2026-11-30). The other items: strut lets a host read its own conversations' proposals (item 1), the box's Sphinx
daemon posts `box` and the stub and an outcome for any decision (item 2, stakwork/sphinx), Peel on Mac and iPhone (item 3,
stakwork/peel). Each works without the others: until the daemon sends `box`, a box's proposal post reads as it did, with no card.
Built against the plan's metadata shapes (§4), not a deployed daemon. Builds on phases 45 (the box link), 58 (a box's cards in a
tribe, `BoxTarget`), 59 and 60 (`BoxesModel.asMember`).

Update (2026-12-16): **an admin accepts an admin-only card** (stakwork/strut#1362; see "An admin's Accept" below). Tests pass, the
app builds; not run against a live box or on a device.

## What it is

A box's Jamie posts in a tribe when a turn made a strut proposal (a tool call that waits for a person's yes: an app grant, a package
install, a delete). Today it says "Waiting for <who> to approve in the Jamie app: <title>" and nothing more. Once the daemon sends
the box and the stub (item 2), Peel draws a card under that post, filled from the box's own record, read with the reader's own
token, and the person the turn ran as decides it there, on the box. Android draws a box's cards only: no Hive tribe cards (D8) and no
list at the end of the agent chat (D6).

## The post (`metadata.strut`, the plan's §4)

```json
{ "strut": {
    "box": "https://strut.peel.stakwork.ai",
    "conversation": "host/sphinx/3f9a0c21b7e4",
    "proposals": [ { "id": "p_3f9a", "step": "app/grant", "title": "Let Board read your calendar",
                     "status": "pending", "url": "/proposals/p_3f9a" } ] } }
```

## Built

**Reading (`engine/Proposal.kt`, pure).** `BoxProposalPost.of` reads `metadata.strut` only where there is no `workspace` (Hive's, which
Android draws no card for), `box` through phase 58's reader (`BoxTarget.address`: a string of at most 512 characters with a host), and
`conversation`, a string of at most 256 characters with no control character. Then up to ten entries, each read as a stub: only
`id`, `step`, `title`, `status` and `url` (and an outcome's `error`) are taken, so who proposed it (`by`), who may accept it
(`approver`), its card and its input are only ever strut's record's. An entry with a `url` is a proposal the post made; one without is
an outcome, kept unless it says "pending". An entry needs strut's id form, a step and a status Peel knows. Today's daemon's post
(`{ conversation, proposals: [{ id, title }] }`) names no box and its entries no step or status: no card, its text as it was.
`ProposalSource.box` is `box:<address>`, trailing `/` aside: the Mac's key, and the form `BoxLink.peer`, a box's Jamie and apps take.

`ProposalRecord` is strut's record (`GET /proposals/:id`), ported from iOS's and read bounded and cleaned, with the plan's two new
fields: `approver` and `by.conversation`. `by.actor` and `by.conversation` are kept exactly as strut wrote them (compared, never shown).
`ProposalCard` is strut's card (version 1), or one built from the input for a record with none, as strut builds its generic one.
`TextLine.block` is iOS's (a summary's and a field's lines kept).

**Kept (`Storage` v20 `proposal`, `ProposalStore`).** One row per `(source, id)`: the record as Peel's own JSON (strut's shape, what was
cut or unreadable said), when it was read (ms, the posts' clock), how and when it ended (`final`, `gone`), the post whose card it is
(tribe, uuid, poster's alias, the thread it is in when not its own) and the post's conversation. `KeptProposal` ports iOS's rules: a copy
of the post never reopens a decided card nor writes over the box's record (`takeCarrier`); a read never takes a card back behind the
posts (`takeRead`); an outcome moves it only forward, the later word winning (`takeOutcome`).

**Taking up (`engine/BoxProposals.kt`, `BoxProposals.noticed`).** `ConversationScreen` passes a tribe's stored messages to `noticed` as
they load (every 3 s while the chat is open, and only when they changed). Someone else's undeleted text posts are read; the first post
naming a proposal keeps its card. Then each outcome entry moves its card only when it comes from the same alias that posted the card,
in the card's thread (the mention's, where Jamie's post replies), dated after it. Both are idempotent: the same rows again write and
read nothing. A post in a thread draws its card in the thread view too (`MessageRowView` draws it in both).

**Filling (`BoxProposals.fill`, `BoxProposalsClient.proposal`).** Only at the plan's three moments: the post taken up (a stub not read
here before), the card opened (tapped open), an outcome that moved it. Never on a timer. Only on the box linked at exactly the post's
address (`BoxProposals.linkOf`, phase 58's rule: trailing `/` aside, no change of case, port or path); for any other, nothing is
requested. `GET <BoxLink.url>/proposals/<id>` with the person token, through `BoxesModel.asMember` (a 401 renews once and reads again;
a refused renewal or a link gone stops). The record is the card only when its `by.conversation` equals the post's `conversation`;
otherwise, and on a 404 or 403, the card stays the post's title and is not read again until opened or an outcome comes. No answer (no
network, a timeout, a 5xx): tried four times in all, 5, 10 and 20 s apart, then left until the next moment.

**The card (`ProposalCardView`, `ui/dashboard/ProposalCards.kt`).** Under the post, shut at first: strut's card title (else the post's),
"From <short name> · <step>" (or "<host> isn't linked here" with nothing requested), and its badge (Pending, Accepting…, Rejecting…,
Running…, Applied, Rejected, Failed, Gone), or "Waiting on you" for its decider. Opened: strut's summary, fields (code monospaced, a
`danger` field with a warning), the model's reason, how it ended ("Done.", "Not done: <reason>", "The step did not work: <error>"),
and for its decider the card's own two buttons ("Grant"/"Don't grant", else Accept/Reject) and "Nothing changes until you accept."
The decider is the reader whose link at that address names strut's `by.actor`, on a record from the post's conversation
(`BoxProposals.decides`); everyone else sees the card and its badge, with no line of its own. `approver: "admin"`: Reject alone, and
"Only an admin of <name> can accept this." (shown shut too), unless the box last said the token is an admin's (below): then both
buttons and no line.

**Deciding (`BoxProposals.decideNow`, `BoxProposalsClient.decide`).** `POST <BoxLink.url>/proposals/<id>/decide { "action": "accept" |
"reject" }` with that box's token, through `asMember`, waiting up to 120 s; never a reply in the tribe. Only by the decider, only while
it waits, an accept of an admin-only one only where the box last said the token is an admin's, one at a time, run in the model's
scope so leaving the chat does not stop it. The answer, as the plan's §2 words it:

| Answer | The card |
|---|---|
| 200 | the record after it, at once: Applied, Rejected or Failed |
| 409 | the record as it stands, strut's words when it is still open; with none, read again |
| 403 `admin_required:` | "Only an admin of <name> can accept this.", and the box is no admin's again (below) |
| 403 | "You can't decide this one here." |
| 400 | "<name> refused: <strut's words>" |
| 404 | "<name> no longer has this proposal.", and Gone |
| none, or another status | "<name> could not be reached, so nothing was decided. Try again in a moment." |

A link gone or refused mid-decision says why in the box's own words (`BoxesModel`'s).

**An admin's Accept (2026-12-16, stakwork/strut#1362).** The host (Stadeum, or Jamie's Connect) names the person's role on the
challenge that links Peel; strut keeps it on the link and says so on its reads: `GET /proposals/:id` answers the record with
`viewer: { admin }` on it (the list, `GET /proposals`, beside `proposals`; Android reads one by id only). `admin` is true when the
token Peel holds is on a link made as an admin's, and that token's accept of an `approver: "admin"` card goes through; every other
token still gets `403 admin_required:`. Nothing else changed: the token names no role and its renewal is as before.

- `ProposalRecord.viewerAdmin` reads `viewer.admin` as a JSON `true` alone (`"true"`, `1`, a `viewer` that is no object: false). A
  strut from before sends none: false, today's Reject alone. A post's entry never carries it (only the stub's keys are read).
- It is kept in the record's JSON (`viewer: { admin: true }`), so the `proposal` table is unchanged and a restart draws the card as
  the box last said it.
- The word is the link's, not one proposal's, so `BoxProposals.boxSaid` gives it to every card of that box read from it: each read
  of any of the box's records (even one from another conversation, which is not the card), and a `403 admin_required:` on an accept,
  which drops the box back to not-admin (the person linked again as a member). A decision's answer (200, 409) carries no `viewer`:
  the card keeps the box's last word.
- `ProposalCardView.of`: a waiting admin-only card whose record says `viewerAdmin` offers Accept and Reject with no line; otherwise
  Reject alone and "Only an admin of <name> can accept this.", as before.
- Admins who linked Peel before this link once more: their links have no role, so their reads say `admin: false` until then.

**Account.** `Boxes.proposals` opens on the account's store with the boxes (`BoxesHousekeeping`) and closes with them; what was under
way then keeps and says nothing.

## Decided

- **A post needs its `conversation`.** Without one no record can be its card, so it reads as none of a box's rather than drawing a
  title that never fills.
- **A post's entries are stubs only.** The plan's daemon sends nothing else, and a card's words are strut's, never a post's; Hive's
  posts from before the stub carried cards, which a box's never does.
- **"Opened" is tapping the card open.** It starts shut, as the Mac's tribe card does; opening reads it again even after a 404, 403 or
  silence. A card already read is not read again when shown.
- **The thread is the post's.** An outcome is taken from the post's thread root (the mention's when Jamie's post replies to it), from
  the alias that posted the card, as iOS takes Hive's; one with no thread is no outcome.
- **No outcome before its post is kept.** iOS keeps one that comes first; here every load reads the whole chat, posts before outcomes,
  so a later load takes it once the post is stored.
- **Words in English, inline** (as phases 58–60): Spanish has these screens still to move (phase 52).
- **The role is on the link, read from the box (2026-12-16).** No signature per accept, no challenge bound to a proposal, no change
  to the token or its renewal: the box says whether the token is an admin's, and strut is the gate. An earlier design that signed each
  accept (stakwork/peel-android#198) was rejected.
- **An admin's Accept is still only on their own cards.** strut lets an admin's token accept any card only an admin accepts, a
  member's included; a tribe card's buttons stay its decider's (`BoxProposals.decides`, the record's `by.actor`), so an admin sees a
  member's admin-only card as Pending. Not asked for here.

## Tests

- `ProposalTest` (16): the plan's post read and as a message's metadata; today's daemon's post, Hive's (`workspace` winning) and one
  with no or a bad box or conversation read as none; a lookalike, another scheme, port, path or case matching no link; a post's `by`,
  `approver`, card and input never read; outcomes and the ten-entry cap; strut's record with `approver` and `by` exactly, kept and read
  back; `viewer.admin` as a JSON `true` alone, kept, never a post's; a generic card from the input; the decider by actor, another
  member's card, the stub's; a record from another conversation; not linked; admin-only (Reject alone, the line, with no `viewer` or
  `admin: false`); admin-only with `admin: true` (both buttons, no line; still nobody else's); accepting and how it ended; an outcome
  never moving a card back; strut's word reopening one.
- `BoxProposalsTest` (16, Robolectric, a stand-in box `ProposalStrut`): filled as the member once, at the kept address, kept with its
  post, read again when opened; a 401 renewed once and read again, a refused renewal stopping; nothing sent for a box not linked or a
  lookalike, even on open or decide; another conversation's record staying the title and not read again; 404 left, a silent box tried
  four times 5/10/20 s apart; decided as the member (accept and reject, the body `{ action }` alone); a decision's 401 renewed once;
  no buttons and no request for another member; admin-only rejected, never accepted by a member's token (no `viewer`, `admin: false`);
  an admin's token accepting it, the Accept drawn again after a restart with nothing read and kept through a 409; one card's read
  giving the box's word to its other cards, an `admin_required:` taking it back from all, another 403 leaving it; each answer in the plan's words (403 both ways,
  400, 404, 502, 409 open and decided, no answer); an outcome from the poster in the thread ending it and read again once; a stranger's,
  one outside the thread, an older one or a later "accepted" never moving it; the first post keeping the card, and a restart drawing it
  as it stood with nothing read; own, deleted and non-text messages left alone.
- `StorageProposalTest` (2): the row round trip (post, conversation, final and gone endings, `viewer.admin`, replace by key); a row
  that can't be read left out.
- `ProposalCardsUiTest` (6, Compose under Robolectric): shut, then opened and accepted on the box; admin-only; an admin's token
  accepting an admin-only card; its accept refused as an admin's, Accept gone and the line; someone else's; not linked.
- `StorageControlTest`: the upgrade now reaches v20.

## Not tried

- Against a live box: no daemon sends `box` and the stub yet (item 2), and strut's host read (item 1) is not needed here. The plan's
  end-to-end check runs on peel.stakwork.ai once all four land.
- On a device or emulator: the card's look, and a decision's two-minute wait.
- An admin's Accept against a box running strut#1362, with a link made as an admin's.
