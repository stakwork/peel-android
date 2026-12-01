# Phase 63 — An invite that came from a link is applied and locked

Status (2026-11-20): **built; not run on a device; no new JVM test (no pure logic factored out).**

## Why

A screen recording of a new user's onboarding seemed to fail at the invite step, possibly because the long invite link sitting in
the editable field was altered (one changed character in `d=`/`c=` breaks it). A link that brought the invite has no reason to be
editable or shown.

## Built

- **`OnboardingScreen` remembers where the invite came from** (`inviteFromLink`): true when a tapped `sphinx.chat://` link or the
  clipboard handoff (`inviteLink`, phases 41, 46) filled it in; typed, pasted and scanned invites leave it false.
- **A linked invite is parsed at once** (`InviteLink.parse`, off the main thread) so the step can say who it is from.
- **The invite step reads "You're invited"** instead of the field, matching the iPhone: a card with the verified seal, the
  inviter's name over "invited you to Peel" (or "Your invite is ready" when the invite names no one), read as one element
  ("Invited by <inviter>"). The code is never shown. A link that does not read shows "This invite link doesn't work. Ask for a new
  invite." and only the way out.
- **"Use a different invite"**, a text link under Continue (rarely wanted), clears the invite and returns to the normal manual
  field; it does not make the linked code editable.
- Continue, Back and the Welcome round trip behave as before (the invite stays in memory; the locked view returns with it); a new
  link replaces it. A restore never reads it.
- **Manual Paste normalises** like iOS: `InviteLink.fromClipboard(text) ?: text.trim()`, so a strut join link or a link with
  surrounding whitespace lands as the `sphinx.chat://?…` link.
- Strings in `values/` and `values-es/`. `InviteLink`'s rules, the manifest and the never-log rule are unchanged.

## UNTESTED (needs a device)

- Tap an invite link on a new install: "You're invited" with the inviter, no code; Continue goes to the name step; Back returns to it.
- "Use a different invite" shows the empty field; Paste of a join link or a link with spaces fills in the `sphinx.chat://?` link.
- A broken link (change a character in `d=`): the error shows, and the way out works.
- TalkBack reads the card as one item.
