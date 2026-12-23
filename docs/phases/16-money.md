# Phase 16 — Money

## Status (2026-11-02)

**Built:** the Payments tab (balance, history by day with status and paging,
detail), Receive (invoice, QR, copy, share, live Paid), Send (paste, scan,
pay an invoice; send to a contact), in-chat payments (type 5), payment
requests (type 2) with Pay from the chat, the confirmation threshold and its
setting, boost presets and a confirmation over the threshold, a balance check
on boosts. Full feature list with iOS evidence: `../money-parity.md`.

**Open:** sats waiting for offline people, arrival notifications, templates,
paid attachments, the history reconcile's reach-back and not-arrived verdict.
Nothing here has run against a live server.

**Decided:** BOLT 11 only and no fiat, as the iPhone. QR with ZXing (pure
Java) and CameraX, not ML Kit, so no Play Services (docs/VISION.md).
Unknown balance lets a one-tap boost go (it always has) and refuses every
other payment, where PeelCore refuses both.

## Journal

- Ported `Engine+Payments.swift` as `engine/Payments.kt` (extension
  functions on `Engine`), `Invoice.swift` as `engine/Invoice.kt`, `Sats.swift`
  as `engine/Sats.kt`. `Engine.run` gained `beforePublish` so a payment's
  pending record is written with the state, before anything is published.
- Storage v9: `invoice`, `payment`. `Storage.saveInvoice` refuses to replace a
  pending or paid invoice.
- Answers to `fetchPayments`/`requestInvoice` arrive through the listener
  (`storeMessages` → `storeMoney`); one such request at a time (`moneyLock`).
- Tests: `SatsTest`, `PaymentRulesTest`, `PaymentInputTest`, `InvoiceTest`
  (Robolectric only for `org.json`), `StorageMoneyTest`, `PaymentItemsTest`.
- 2026-12-23: a failed payment showed the Lightning node's whole error
  (`status: Unknown, message: "Error calling method Pay: RpcError { code:
  Some(209), …`) on the pay screen, in the history row and on the detail page.
  It filled the pay screen and pushed "Nothing was sent" and the button off it.
  `engine/PaymentFailure.kt` reads that text into one of six cases, by Core
  Lightning's code when there is one, else by the server's own words, and the
  screens show the case's words: "Couldn't reach them. Nothing was sent." The
  raw text is still stored, so an old failure reads right too; the detail page
  copies it ("Details"), and the diagnostics log it (`send failed: …`). Two
  cases never say that nothing was sent: an invoice already paid, and one
  whose earlier payment is still open. Test: `PaymentFailureTest`.
- 2026-12-23: the labels on the Payments list and a payment's page follow the
  phone's language. `PaymentItem` still decides what to say, but gives a
  `PaymentWords` (a string resource and the chat's name or time that goes in
  it, or a name or note as it is) which the composables turn into text
  (`PaymentWords.text`). The words are Peel's own (`Shared.xcstrings`). The
  page's date and the list's day headings are written the language's own way
  (`localized`, iOS `Date.formatted`), not in a fixed English order with "at";
  the page's time follows the phone's 12 or 24 hour setting, as the list's does.
  Tests: `PaymentItemsTest`, `PaymentDetailUiTest`.
