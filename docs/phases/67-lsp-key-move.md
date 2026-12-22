# Phase 67 — The LSP's new key, and tribes that move to new keys

The v2 LSP moves to a new seed, which changes its node key and every tribe key on its tribes
server. The LSP moves to its new key first, and its tribes move to new keys once most apps have the
release (stakwork/sphinx `docs/lsp-key-migration.md`, #460 and #462). The core does the work: it
swaps its saved LSP key, reads route hints naming an old one as the new one, takes a tribe's move
only when the old tribe key and the tribe-move key the server names both signed it, and reports
each move (`RunReturn.tribeMoved`). sphinx-ffi (sphinx-rs v0.8.49) hands a notice
that came as Chunk fragments to `move_tribe` itself, so type 39 never reaches the app as a message,
and drops what the old key sent after the notice in the same page, as the core does live.
Port of stakwork/peel#764.

## Status

- **Built:**
  - Re-file: `Storage.refileChat` moves the contact row, messages, read marker and mute, invoices,
    `chatTimeZone`, and the per-tribe settings (privacy, identity, owned, time zones) to the new key
    in one transaction; the old key's rows win over any the new key has. `Engine.refileMoves` runs
    it after the call's messages are stored, moves the read and mute guards and echoed aliases,
    refreshes the child-index map (a live message names its tribe by child index), asks the
    registry for the new key's record, and tells `Engine.tribeMoves` (the open chat follows,
    `MainTabs`). A page that carries the move and the old key's earlier messages keeps them: they
    are read as from a tribe still in the core (`movedFrom`), then re-filed. At start,
    `refileMovedTribes` files again any move the core recorded (`moved/<old key>`) whose re-file
    the app did not finish, unless the account is in the old key again.
  - The ack: a handled result with a move is published (`InboundPublish.movesTribe`).
  - A registry that answers the old key with the move notice (`TribeInfo.Moved`): a refresh, the
    chat's own lookup and a link lookup hand it to the core (`Engine.takeMove`), once history is
    caught up and no restore runs (`takeMoveWhenCaughtUp`): the core then drops what the old key
    sends, and the history still to come holds the tribe's messages from before the move. The
    re-file happens before the ack is published. A link follows to the new key only once the core
    found the move signed by both keys (`move_tribe` for a member, `tribe_move_to` otherwise).
  - The LSP's key (`Engine.lspKey`, the core's `lsp_pubkey`): the server's invoices are checked
    against the LSP's key now, not the contact info's middle part. That is the key put in route
    hints, the old one until the cutoff, while the new node makes the invoices: a request would
    have refused every invoice after the switch. A key the LSP used before never counts as its own
    (an old one may be compromised).
  - Type 39 is never stored.
  - Updating after the cutoff: each connection asks the registry about every joined tribe
    (`Engine.refreshTribes`, `tribesToRefresh`), as iOS does, not only the ones still without a
    name. Once the old key stops sending, its registry answer (the notice, which the tribes server
    keeps serving) is the one way an app updated late learns of a move, so every tribe moves at
    the first connection, not only the ones opened.
  - The ack sent again (sphinx-rs v0.8.49, stakwork/sphinx#470): when the moved tribe's old key
    reaches the account, live or in a history page, the core sends the ack again, at most once
    every 10 minutes a tribe, in case the first was lost. `handle` sends nothing itself, so
    `InboundPublish` publishes a result that carries it (`acksMove`: the core sets
    `moved_ack/<old key>` in that run's state). iOS publishes every result, so it needs no rule.
- **Verified:** JVM tests `TribeMoveStorageTest` (the re-file; the old key's rows win; again is a
  no-op), `TribeMoveTest` (which registry answers are a move, the notice handed on whole, the ack
  published, and the ack sent again), `AppPaymentsTest`. The core's side (both signatures, the ack, chunks) is tested in
  sphinx-ffi and stakwork/sphinx; the engine is not JVM-testable. Built against sphinx-rs v0.8.49
  (stakwork/sphinx-rs#112, core `c04ff18a`, with #470 and #472), which `sphinxrs/sphinxrs.lock`
  pins; not run on a device.
- **Open:** left to the server: what it sends on the old key after the notice, until it hears the
  ack, is dropped. Since v0.8.49 the core sends a lost ack again, `join_tribe` refuses a moved key,
  and the old key's messages are dropped without an error.
- **Decided:** apps re-file a moved chat under its new key rather than the core hiding the change
  (2026-12-20); a move counts only with both signatures (2026-12-21); only Peel is supported, not
  the old official apps.

## Journal

- **2026-12-21:** Built on branch `feature/lsp-tribe-move`, with stakwork/peel#764. Reviewed by an
  independent agent and a security-only one; fixed what they found (one LSP key, verified link
  moves, registry moves wait for history, the child-index map, proposals and call options in the
  re-file, the sweep skipping a re-joined key).
- **2026-12-22:** sphinx-rs v0.8.49 (stakwork/sphinx#470, #472). Its ack sent again goes out only
  through `InboundPublish`, so a result that carries it is published now (`acksMove`).
- **2026-12-22:** an app updated after the cutoff moved a tribe only when its chat was opened: the
  connection's registry pass asked only tribes without a name. It asks every joined tribe now
  (`TribeRefreshTest`), and `start` no longer runs a second pass after `afterConnect`'s.
