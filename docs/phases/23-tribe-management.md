# Phase 23 — Tribe management

Status: written **without a build**: not compiled, not run, not device-tested. Several wire details are
assumptions (below); check them against iOS (`peel` `Engine+Tribes.swift`, which was not readable from here) and the
core before trusting any of it.

## Built
- **Join** (`TribeLink`, `Tribes.kt` `lookupTribe`/`joinTribe`, `ui/tribes/JoinTribeScreen`): "Join a tribe" on the chat
  list. Input is parsed by the pure `TribeLink.parse`: a `peel://tribe?pubkey=…&host=…` link (what Peel writes; read strictly), the official apps' `sphinx.chat://?action=tribeV2&pubkey=…&host=…` link, the older
  `action=tribe&uuid=…`, `pubkey@host`, `pubkey/host`, `host/pubkey`, a bare pubkey, a bare uuid. A named host must be the
  account's own tribes host (`TribeLink.hostFor`) — a link never chooses where Peel connects. "Look up" reads the registry
  (`TribeInfo.lookup`, by pubkey or uuid) and shows the price; "Join" pays `ChatDetails.joinPrice` (1 sat minimum) through
  `checkPayment` (confirmation above the threshold) and calls the core's `join_tribe(pubkey, owner_route_hint, alias, msat,
  private)`. The tribe is stored as a ready tribe with its name and prices at once.
- **Create / edit** (`TribeForm`, `ui/tribes/TribeFormScreen`): name, description, picture (picked, uploaded with
  `uploadPicture`), price to join, price per message, escrow amount and hours, tags, unlisted, app URL, feed URL, "approval
  required" (= registry `private`). `TribeForm.toJson` is the body for `create_tribe`/`update_tribe` (sats typed, **msat**
  written, as `TribeInfo` reads them; escrow hours → `escrow_millis`). Edit is offered to the owner (`Engine.ownsTribe`:
  registry `owner_pubkey` is the account key, or the tribe was created here, `Setting.OWNED_TRIBES`) and is prefilled from
  the registry; the form is not shown until the registry has answered, so a save never overwrites unread fields.
- **Leave / delete**: in the tribe details. A member's Leave sends a type-15 message and removes the chat locally
  (`Storage.removeChat`); the owner's button is Delete (`delete_tribe`, then the same removal). That iOS deletes for the
  owner is an assumption (the relay does).
- **Members** (`TribeMembers`, `ui/tribes/TribeMembersScreen`): `list_tribe_members` (answer in `RunReturn.tribeMembers`,
  via `Engine.askAndAwaitOrNow`), merged with join requests found in the stored messages (type 19 with no later approve/reject
  naming it by `replyUuid`).
- **Approve / reject / kick**: type 20 / 21 / 16 messages sent to the tribe with `send` (the core has no dedicated call),
  bodies from `TribeMembers.answerBody` / `kickBody`. Approve/reject rows are stored so the request clears at once.
- **Pin / unpin** (owner): the registry's `pin` (message uuid) set through `update_tribe` with the rest of the tribe
  unchanged (`Engine.pinMessage`; unpinning sends JSON `null` via `TribeForm.toJson()`). Persisted locally in SQLite
  (`contact.pin`, `Storage` v23; updated by `updateTribeInfo` and `updateTribePin`). Live incoming `TribeRecord`
  (type 35) messages are treated as a signal only — triggering a coalesced registry refresh (`Engine.refreshTribe`)
  rather than reading fields from the unverified record body. Any delivered user message (`MessageRow.isPinnable`:
  text, attachments — PDFs/images/files/audio/video — GIFs, calls; excluding deleted, system/membership notes, and
  undelivered own messages) can be pinned. The pinned bar loads from SQLite (`storage.messageByUuid`) so older pins
  stay visible, formats previews cleanly for every message type (`ConversationPreview.messageText`), and is tappable
  to jump to the pinned message (with Unpin for the owner). Not shown in a thread view.

## Assumed (unverified)
- `create_tribe`/`update_tribe` JSON field names (the registry's: `name, description, tags, img, price_to_join,
  price_per_message, escrow_amount, escrow_millis, unlisted, private, app_url, feed_url, pubkey, uuid, pin`) and that the
  amounts are msat. If the core wants sats, change `TribeForm.toJson`/`from` and the two `updateTribeInfo` calls.
- `RunReturn.newTribe` is a JSON object with the new tribe's `pubkey`. `RunReturn.tribeMembers` is the tribes server's
  `MemberList`, `{ pubkey, confirmed, pending }` (stakwork/sphinx `tribes/cmd.rs`; checked 2026-12-07: until then only
  `members`/`pending` were read, so the owner's Members listed no confirmed member), each `{pubkey, alias, sees_senders?}`;
  an array, or `members`, is still read.
- The registry gives `owner_route_hint`, the route hint `join_tribe` needs; without it a join is refused.
- Message types 15 (leave), 16 (kick), 19 (member request), 20 (approve), 21 (reject) and their bodies (`content`,
  `pubkey`, `replyUuid`), and where a join request's asker's key is (`body.pubkey`).
- Pinning through `update_tribe`'s `pin` rather than a message type.
- The default tribe server (`get_default_tribe_server`) is the one all owned tribes live on.

## Not done
- Role handling beyond owner (admins approving), members' roles, transferring ownership.
- A tribe's `feed`/`app` use, tribe search/directory, the join screen's QR for a tribe the app itself shows.
- Local pending state while a private tribe's request waits (the tribe shows in the list at once).

## Tests
`TribeLinkTest`, `TribeFormTest` (body builder, pin/unpin JSON null, validation, registry parse),
`TribePinTest` (`MessageRow.isPinnable` across all message types/states, live `TribeRecord` signal & coalesced refresh),
`TribeMembersTest` (members parse, pending requests, message bodies, ownership), `StorageTest` (`contact.pin`
persistence, `updateTribePin`, `messageByUuid`), `ConversationPreviewTest` (`messageText`), `StorageRemoveChatTest`.


## Tribe links (journal)

- **Bug:** a tribe link in a message ("I click and it does not open"). Root cause: message text linkified https only
  (`MessageMarkup.findLinks`), so `sphinx.chat://?action=tribeV2…` was plain text; and the catch-all `sphinx.chat` intent filter
  reached `MainActivity`, which only took invites (`action=i`), so an external tribe link just brought Peel forward.
- **Built:** `TribeLinks` (engine/TribeLink.kt) is the one place a tribe link is built (`build`, still the official
  `sphinx.chat://?action=tribeV2&pubkey=…&host=…`, byte for byte; `ChatDetails.tribeLink` calls it; `peel(...)` is the `peel://tribe?pubkey=…&host=…`
  form, so switching Share/Copy/QR is a one-line change) and read (`parse`, both forms; `inText` for messages). `TribeRoute.decide`
  (pure): joined (a ready tribe contact) opens the chat, else Join tribe filled in and looked up (joining/paying still needs the tap).
  Message text links both forms; `AppLinkHandler` takes them first (`tribe`), never the system's. External: `peel://tribe` intent filter and
  `sphinx.chat://?action=tribeV2` via `MainActivity.takeTribeLink` -> `DeepLink.tribe` -> `MainTabs`.
- **Open:** no tribe card under the message (the Mac's name + Open/Join); the tappable link only. The `sphinx.chat` filter cannot be
  narrowed (no host, no path, filters cannot match query parameters), so Peel is still offered for any `sphinx.chat://` link.
