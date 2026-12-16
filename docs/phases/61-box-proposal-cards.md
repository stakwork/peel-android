# Phase 61 — A linked box's proposal cards in a tribe

Status (2026-12-16): **built; signed admin-only proposal Accepts added (Item 4 of the linked-admin proposals plan, pairing with `stakwork/strut#1356`, `stakwork/stadeum#211`, and `stakwork/peel#740`).** Gradle/Android SDK tests were not run locally on the source-only Linux host and run in GitHub Actions (`PR Checks / build`). Earlier status (2026-11-30): built; JVM/Robolectric tests passed, the app built. Not run against a live box or on a device. Work item 4 of
Peel's plan "A linked box's proposals in Peel" (`docs/box-proposals.md` in stakwork/peel, PR stakwork/peel#640; Evan took every
default, D1–D8, on 2026-11-30). The other items: strut lets a host read its own conversations' proposals (item 1), the box's Sphinx
daemon posts `box` and the stub and an outcome for any decision (item 2, stakwork/sphinx), Peel on Mac and iPhone (item 3,
stakwork/peel). Each works without the others: until the daemon sends `box`, a box's proposal post reads as it did, with no card.
Built against the plan's metadata shapes (§4), not a deployed daemon. Builds on phases 45 (the box link), 58 (a box's cards in a
tribe, `BoxTarget`), 59 and 60 (`BoxesModel.asMember`).

## Update (2026-12-16): Linked admins accept admin-only proposals

Strut now reports `viewer: { admin: boolean }` on `GET /proposals/:id` (computed live from `people.db` org roles synced by Stadeum;
older servers omit `viewer`, which Peel treats as `false`).

- **Proposal-bound challenges & cross-protocol guards (`engine/BoxLink.kt`):** `BoxChallenge` parses optional `proposal: String?`
  (refusing non-string `proposal` claims). `BoxLinkOffer.problem` refuses any challenge carrying `proposal != null`.
  `BoxClient.renew` refuses any challenge carrying `actor != null` or `proposal != null` before signing.
  `BoxClient.proposalChallenge(proposalId)` calls `GET <box>/people/challenge?proposal=<id>` (no bearer, validating
  `ProposalRecord.isId`) and verifies `challenge.host == host && challenge.proposal == proposalId && challenge.actor == null` before
  returning it to sign.
- **Live `viewer.admin` & signed Accepts (`engine/Proposal.kt`, `engine/Boxes.kt`, `engine/BoxProposals.kt`):**
  - `ProposalSignature(challenge, key, sig)` carries the fresh signature posted on `POST /proposals/:id/decide`;
    `ProposalDecided.AdminSignatureRequired` distinguishes `403 admin_signature_required:` from `NotYours(adminOnly = true)`
    (`admin_required:`).
  - `BoxProposalsClient.proposal(id)` reads strict JSON boolean `viewer.admin` on `200` (`false` when absent or non-boolean; `null`
    on `403`/`404`).
  - `BoxProposals.boxAdmin` (with `boxAdminActor` guard) tracks live admin standing per linked box — fail-closed until confirmed
    `true` by a live `GET /proposals/:id` read, cleared on `close()`, and reset to `false` on `403 admin_required:`. Re-linking a
    box as another actor fails closed until a live read confirms them; after restart, tapping a persisted pending admin-only card
    open (`opened(key)`) reads `GET /proposals/:id` and refreshes `viewer.admin`.
  - `ProposalCardView.of(..., isAdmin)` unlocks `canAccept` and suppresses `"Only an admin of <name> can accept this."` when
    `record.adminOnly && isAdmin`, leaving `ui/dashboard/ProposalCards.kt` layout unchanged.
  - `BoxesModel.proposalSignature(box, proposalId)` fetches and signs a fresh proposal challenge inside `BoxesModel.asMember`
    (checking generation and link/actor before and after signing, so a `401` token renewal retries cleanly with a brand-new proposal
    challenge). `BoxProposals.decideNow` signs admin-only Accepts and performs one signed retry on `AdminSignatureRequired` if a step
    gained `approver: "admin"` since the card was read; rejections and non-admin proposals send no signature.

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
(`BoxProposals.decides`); everyone else sees the card and its badge, with no line of its own. `approver: "admin"`: Reject alone
and "Only an admin of <name> can accept this." (shown shut too) unless a live `GET /proposals/:id` read confirmed `viewer.admin ==
true` for this linked account, in which case Accept unlocks.

**Deciding (`BoxProposals.decideNow`, `BoxProposalsClient.decide`, `BoxesModel.proposalSignature`).** `POST
<BoxLink.url>/proposals/<id>/decide { "action": "accept" | "reject", "signature"?: { "challenge", "key", "sig" } }` with that
box's token, through `asMember`, waiting up to 120 s; never a reply in the tribe. Only by the decider, only while it waits, an
admin-only accept only when live `boxAdmin` confirms admin standing (fetching and signing a fresh proposal challenge from `GET
/people/challenge?proposal=<id>` inside `asMember`, or retrying once with a fresh signature on `admin_signature_required:`; no
signature for rejections or non-admin proposals), one at a time, run in the model's scope so leaving the chat does not stop it. The
answer, as the plan's §2 words it:

| Answer | The card |
|---|---|
| 200 | the record after it, at once: Applied, Rejected or Failed |
| 409 | the record as it stands, strut's words when it is still open; with none, read again |
| 403 `admin_required:` | "Only an admin of <name> can accept this." (and resets `boxAdmin` to `false`) |
| 403 `admin_signature_required:` | retries once with a fresh proposal signature; if still refused, "<name> requires your approval signature to accept this. Try again." |
| 403 | "You can't decide this one here." |
| 400 | "<name> refused: <strut's words>" |
| 404 | "<name> no longer has this proposal.", and Gone |
| none, or another status | "<name> could not be reached, so nothing was decided. Try again in a moment." |

A link gone or refused mid-decision says why in the box's own words (`BoxesModel`'s).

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

## Tests

- `BoxLinkTest`: `BoxChallenge.proposal` parsing and non-string refusal; `BoxLinkOffer.problem` refusing `proposal`; `BoxClient.renew`
  refusing `proposal` or `actor` before signing; `BoxClient.proposalChallenge` verifying mount path, no bearer, host, exact proposal,
  and no actor, and refusing invalid IDs/mismatches/429/errors.
- `BoxesTest`: `BoxesModel.proposalSignature` refusing when `sign == null` (no network call) and refusing before signing if the box is
  forgotten or the account closes while fetching the challenge.
- `ProposalTest` (15): the plan's post read and as a message's metadata; today's daemon's post, Hive's (`workspace` winning) and one
  with no or a bad box or conversation read as none; a lookalike, another scheme, port, path or case matching no link; a post's `by`,
  `approver`, card and input never read; outcomes and the ten-entry cap; strut's record with `approver` and `by` exactly, kept and read
  back; a generic card from the input; the decider by actor, another member's card, the stub's; a record from another conversation; not
  linked; admin-only (Reject alone unless `isAdmin = true`, never for someone else); `BoxProposalsClient` strict `viewer.admin`
  parsing (defaulting to `false` when absent/non-boolean, `null` on `403`/`404`), `ProposalSignature` JSON posting, and
  `AdminSignatureRequired` vs `NotYours`; accepting and how it ended; an outcome never moving a card back; strut's word reopening one.
- `BoxProposalsTest` (19, Robolectric, a stand-in box `ProposalStrut`): filled as the member once, at the kept address, kept with its
  post, read again when opened; a 401 renewed once and read again, a refused renewal stopping; nothing sent for a box not linked or a
  lookalike, even on open or decide; another conversation's record staying the title and not read again; 404 left, a silent box tried
  four times 5/10/20 s apart; decided as the member (accept and reject, the body `{ action }` alone); a decision's 401 renewed once;
  no buttons and no request for another member; admin-only rejected, never accepted without `viewer.admin`; live admin unlocking
  Accept and signing a fresh proposal challenge (close/reopen failing closed until `opened(key)` reads live, reject and non-admin
  left unsigned); bad proposal challenges refused before signing and mid-session demotion (`403 admin_required:`) resetting `boxAdmin`;
  one-shot signed retry on `admin_signature_required:`; `401` token renewal retrying an admin accept with a brand-new proposal
  challenge; re-linking as another actor failing closed until confirmed; each answer in the plan's words (403 all three ways,
  400, 404, 502, 409 open and decided, no answer); an outcome from the poster in the thread ending it and read again once; a stranger's,
  one outside the thread, an older one or a later "accepted" never moving it; the first post keeping the card, and a restart drawing it
  as it stood with nothing read; own, deleted and non-text messages left alone.
- `StorageProposalTest` (2): the row round trip (post, conversation, final and gone endings, replace by key); a row that can't be read left out.
- `ProposalCardsUiTest` (5, Compose under Robolectric): shut, then opened and accepted on the box; admin-only (non-admin); live admin
  accepting an admin-only card with a signed challenge; someone else's; not linked.
- `StorageControlTest`: the upgrade now reaches v20.

## Not tried

- Against a live box: no daemon sends `box` and the stub yet (item 2), and strut's host read (item 1) is not needed here. The plan's
  end-to-end check runs on peel.stakwork.ai once all four land.
- On a device or emulator: the card's look, and a decision's two-minute wait.
