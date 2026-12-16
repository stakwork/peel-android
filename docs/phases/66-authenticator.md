# Phase 66 — Peel Authenticator (Phase 1)

## Status

- **Built:** Pure Kotlin TOTP/Base32/URI engine (`TotpUri.kt`, `TotpGenerator.kt`, `AuthenticatorCrypto.kt`, `AuthenticatorVault.kt`), hardware-backed `KeystoreAuthenticatorStore` (`AndroidKeyWall("peel.authenticator.$account")` + owner-only `authenticator.$account.v1`), encrypted `peel.totp` sync inside `Engine.syncPreferences()` / `PreferencesFile.kt` with zero SQLite rows and passive HTTP `Date` clock-skew detection (`MemesServer.preferencesWithDate`), non-leaking `ScanLabel` / `ScanRoute` and `Redactor` scrubbing, Compose `AuthenticatorScreen` (top of You › Security, `SecureWindow`, fresh `BiometricUnlock` gate, `ON_PAUSE`/leave/60s idle re-lock & memory wipe, 30s `SensitiveClipboard`, `CodeScanner` + manual entry + confirmation/duplicate/conflict dialogs, delete warning, clock-skew banner), `otpauth://totp` intent filter in `AndroidManifest.xml`, and in-app/WebView deep-link wiring (`MainActivity`, `MainTabs`, `AppLinkHandler`, `OrgNavigation`, `OrgPageHost`).
- **Verified:** Shared conformance vectors (`app/src/test/resources/authenticator-vectors.json`, copied verbatim from `stakwork/peel` commit `dee4034a9695264becd1da104bae0997398c7a8f`), JVM unit tests (`AuthenticatorCoreTest`, `KeystoreAuthenticatorStoreTest`, `ScanLabelTest`, `RedactorTest`, `AppLinkHandlerTest`, `OrgPageTest`), Robolectric sync & SQLite-isolation tests (`AuthenticatorSyncTest`), and Robolectric Compose UI tests (`AuthenticatorScreenUiTest`, `OrgPageHostTest`). Not compiled or run locally (no Android SDK in the workspace environment; GitHub Actions CI runs `testDebugUnitTest`, `lintDebug`, and `assembleDebug`); not run on a physical device.
- **Open (Phase 2):** Google Authenticator bulk export (`otpauth-migration://`, currently refused gracefully without leaking payloads), counter-based HOTP (`otpauth://hotp/...`), offline encrypted backup file export, Stadeum DevOps/AWS IAM central revocation, and PeelOS OS-level default integration.
- **Decided:**
  - Byte-for-byte parity with `stakwork/peel#733`: `HKDF-SHA256` from `Engine.seed` (`"peel authenticator vault v1"`), `AES-256-GCM` `"v1:" + base64url_nopad(nonce_12 || ct || tag_16)` with AAD `"peel.totp.v1:<id>"`, deterministic sorted-key wire JSON via `MiniJson`.
  - Zero SQLite rows: live entries and secret-free tombstones live solely inside `KeystoreAuthenticatorStore` (`authenticator.$account.v1`), wiped on Forget this account.
  - Decoded Base32 secret `ByteArray`s and vault keys are zeroed immediately after cryptographic operations.

## Journal

- **2026-12-16:** Implemented Item 2 of the approved Peel Authenticator Phase 1 plan on branch `peel-authenticator-phase1`, matching Item 1 (`stakwork/peel#733`, commit `dee4034a9695264becd1da104bae0997398c7a8f`) across all shared conformance vectors, wire formats, security invariants, and localized string resources (`en`, `es`, `de`, `zh-Hans`, `zh-Hant`).
