package com.sphinx.peel.ui.authenticator

import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.compose.material3.Text
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextInput
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.LifecycleRegistry
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.compose.runtime.CompositionLocalProvider
import com.sphinx.peel.account.FakeWall
import com.sphinx.peel.account.KeystoreAuthenticatorStore
import com.sphinx.peel.account.SensitiveClipboard
import com.sphinx.peel.engine.AuthenticatorConflict
import com.sphinx.peel.engine.AuthenticatorConflictResolution
import com.sphinx.peel.engine.AuthenticatorEntry
import com.sphinx.peel.engine.AuthenticatorVaultData
import com.sphinx.peel.engine.TotpUri
import com.sphinx.peel.ui.theme.PeelTheme
import java.io.File
import java.nio.file.Files
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/// Robolectric Compose UI tests for [AuthenticatorScreen]:
/// - `SecureWindow` (`FLAG_SECURE`) acquired while mounted and cleared on dispose
/// - Fresh biometric gate on entry (locked until pass, fail-closed when unavailable)
/// - Immediate re-lock & memory wipe on `ON_PAUSE` and 60s idle timeout
/// - Tap-to-copy via [SensitiveClipboard] (30s auto-clear + `sensitive = true`)
/// - Explicit confirmation dialog, exact duplicate refusal, same-label Keep both / Replace,
///   manual entry with weak-secret warning, delete warning, and clock-skew banner.
@RunWith(RobolectricTestRunner::class)
class AuthenticatorScreenUiTest {
    @get:Rule val rule = createAndroidComposeRule<ComponentActivity>()

    private class FakeBackend(
        initialEntries: List<TotpUri> = emptyList(),
        initialClockSkew: Long? = null,
    ) : AuthenticatorBackend {
        private val dir = Files.createTempDirectory("peel-auth-ui-").toFile().apply { deleteOnExit() }
        private val store = KeystoreAuthenticatorStore(File(dir, "authenticator.test.v1"), FakeWall(), "peel.authenticator.test".toByteArray())
        private val versionFlow = MutableStateFlow(0)
        private val skewFlow = MutableStateFlow(initialClockSkew)
        override val version: StateFlow<Int> = versionFlow.asStateFlow()
        override val clockSkewSeconds: StateFlow<Long?> = skewFlow.asStateFlow()
        var refreshCalls = 0

        init {
            var vault = AuthenticatorVaultData()
            for (uri in initialEntries) {
                vault = vault.adding(uri, nowSeconds = 1_765_843_200L).first
            }
            if (initialEntries.isNotEmpty()) vault.save(store)
        }

        override fun entries(): List<AuthenticatorEntry> = AuthenticatorVaultData.load(store).sortedEntries
        override fun checkConflict(uri: TotpUri): AuthenticatorConflict = AuthenticatorVaultData.load(store).conflictFor(uri)
        override fun addEntry(uri: TotpUri, resolution: AuthenticatorConflictResolution): AuthenticatorEntry {
            val (next, saved) = AuthenticatorVaultData.load(store).adding(uri, resolution, nowSeconds = 1_765_843_200L)
            next.save(store)
            versionFlow.value += 1
            return saved
        }
        override fun deleteEntry(id: String) {
            val next = AuthenticatorVaultData.load(store).deleting(id, nowSeconds = 1_765_843_250L)
            next.save(store)
            versionFlow.value += 1
        }
        override fun refreshInBackground() {
            refreshCalls += 1
        }
    }

    private class FakeClipboardAccess : SensitiveClipboard.ClipboardAccess {
        var label: String? = null
        var text: String? = null
        var sensitive: Boolean = false
        var cleared: Boolean = false
        override fun put(label: String, text: String, sensitive: Boolean) {
            this.label = label
            this.text = text
            this.sensitive = sensitive
            this.cleared = false
        }
        override fun currentLabel(): String? = label
        override fun clear() {
            label = null
            text = null
            cleared = true
        }
    }

    private class FakeLifecycleOwner : LifecycleOwner {
        val registry = LifecycleRegistry(this).apply { currentState = Lifecycle.State.RESUMED }
        override val lifecycle: Lifecycle get() = registry
    }

    private val stadeumUri = TotpUri.create("Stadeum DevOps", "tom@stakwork.com", "JBSWY3DPEHPK3PXP")
    private val rotatedUri = TotpUri.create("Stadeum DevOps", "tom@stakwork.com", "AAISEM2EKVTHPCEZVK54ZXPO74ABCIRT")
    private val fixedNowMs = 1_765_843_200_000L // JBSWY3DPEHPK3PXP -> "299509" ("299 509")

    @Test
    fun `SecureWindow acquires FLAG_SECURE while mounted and clears it on dispose`() {
        var show by mutableStateOf(true)
        val backend = FakeBackend()
        rule.setContent {
            PeelTheme {
                if (show) {
                    AuthenticatorScreen(
                        backend = backend,
                        onBack = { show = false },
                        gate = AuthenticatorGate { false },
                        onCopyCode = {},
                        nowMillis = { fixedNowMs },
                        idleTimeoutMs = 0L,
                        liveTick = false,
                        ioDispatcher = Dispatchers.Unconfined,
                    )
                }
            }
        }
        rule.waitForIdle()
        val flagsWhileShown = rule.activity.window.attributes.flags
        assertTrue(
            "FLAG_SECURE must be set while AuthenticatorScreen is visible",
            (flagsWhileShown and WindowManager.LayoutParams.FLAG_SECURE) != 0,
        )

        show = false
        rule.waitForIdle()
        val flagsAfterDispose = rule.activity.window.attributes.flags
        assertEquals(
            "FLAG_SECURE must clear after AuthenticatorScreen disposes",
            0,
            flagsAfterDispose and WindowManager.LayoutParams.FLAG_SECURE,
        )
    }

    @Test
    fun `biometric gate blocks codes until verified and unlocks on retry`() {
        val backend = FakeBackend(initialEntries = listOf(stadeumUri))
        var shouldPass = false
        var prompts = 0
        rule.setContent {
            PeelTheme {
                AuthenticatorScreen(
                    backend = backend,
                    onBack = {},
                    gate = AuthenticatorGate { prompts += 1; shouldPass },
                    onCopyCode = {},
                    nowMillis = { fixedNowMs },
                    idleTimeoutMs = 0L,
                    liveTick = false,
                    ioDispatcher = Dispatchers.Unconfined,
                )
            }
        }
        rule.waitForIdle()
        assertEquals(1, prompts)
        rule.onNodeWithText("Authenticator is locked").assertExists()
        rule.onNodeWithText("299 509").assertDoesNotExist()
        rule.onNodeWithText("Stadeum DevOps").assertDoesNotExist()

        shouldPass = true
        rule.onNodeWithText("Unlock").performClick()
        rule.waitForIdle()
        assertEquals(2, prompts)
        rule.onNodeWithText("Stadeum DevOps").assertExists()
        rule.onNodeWithText("299 509").assertExists()
        assertEquals(1, backend.refreshCalls)
    }

    @Test
    fun `fails closed when device screen lock is unavailable`() {
        val backend = FakeBackend(initialEntries = listOf(stadeumUri))
        var prompts = 0
        rule.setContent {
            PeelTheme {
                AuthenticatorScreen(
                    backend = backend,
                    onBack = {},
                    gate = AuthenticatorGate { prompts += 1; true },
                    gateAvailable = false,
                    onCopyCode = {},
                    nowMillis = { fixedNowMs },
                    idleTimeoutMs = 0L,
                    liveTick = false,
                    ioDispatcher = Dispatchers.Unconfined,
                )
            }
        }
        rule.waitForIdle()
        assertEquals(0, prompts)
        rule.onNodeWithText("Set a device screen lock in Settings to unlock Peel Authenticator.").assertExists()
        rule.onNodeWithText("Unlock").assertDoesNotExist()
        rule.onNodeWithText("299 509").assertDoesNotExist()
    }

    @Test
    fun `ON_PAUSE immediately relocks and wipes codes from memory`() {
        val backend = FakeBackend(initialEntries = listOf(stadeumUri))
        val owner = FakeLifecycleOwner()
        rule.setContent {
            PeelTheme {
                CompositionLocalProvider(LocalLifecycleOwner provides owner) {
                    AuthenticatorScreen(
                        backend = backend,
                        onBack = {},
                        gate = AuthenticatorGate { true },
                        onCopyCode = {},
                        nowMillis = { fixedNowMs },
                        idleTimeoutMs = 0L,
                        liveTick = false,
                        ioDispatcher = Dispatchers.Unconfined,
                    )
                }
            }
        }
        rule.waitForIdle()
        rule.onNodeWithText("299 509").assertExists()

        rule.runOnUiThread { owner.registry.handleLifecycleEvent(Lifecycle.Event.ON_PAUSE) }
        rule.waitForIdle()
        rule.onNodeWithText("Authenticator is locked").assertExists()
        rule.onNodeWithText("299 509").assertDoesNotExist()
    }

    @Test
    fun `idle timeout relocks automatically after 60 seconds`() {
        rule.mainClock.autoAdvance = false
        val backend = FakeBackend(initialEntries = listOf(stadeumUri))
        rule.setContent {
            PeelTheme {
                AuthenticatorScreen(
                    backend = backend,
                    onBack = {},
                    gate = AuthenticatorGate { true },
                    onCopyCode = {},
                    nowMillis = { fixedNowMs },
                    idleTimeoutMs = AUTHENTICATOR_IDLE_TIMEOUT_MS,
                    liveTick = false,
                    ioDispatcher = Dispatchers.Unconfined,
                )
            }
        }
        rule.mainClock.advanceTimeBy(100L)
        rule.mainClock.advanceTimeByFrame()
        rule.onNodeWithText("299 509").assertExists()

        rule.mainClock.advanceTimeBy(30_000L)
        rule.mainClock.advanceTimeByFrame()
        rule.onNodeWithText("299 509").assertExists()

        rule.mainClock.advanceTimeBy(31_000L)
        rule.mainClock.advanceTimeByFrame()
        rule.onNodeWithText("Authenticator is locked").assertExists()
        rule.onNodeWithText("299 509").assertDoesNotExist()
    }

    @Test
    fun `tap to copy uses SensitiveClipboard with 30 second auto clear`() {
        val backend = FakeBackend(initialEntries = listOf(stadeumUri))
        val access = FakeClipboardAccess()
        var scheduledDelay: Long? = null
        var scheduledTask: (() -> Unit)? = null
        val clipboard = SensitiveClipboard(
            access = access,
            scheduler = { delayMs, task ->
                scheduledDelay = delayMs
                scheduledTask = task
            },
        )
        rule.setContent {
            PeelTheme {
                AuthenticatorScreen(
                    backend = backend,
                    onBack = {},
                    gate = AuthenticatorGate { true },
                    onCopyCode = { code -> clipboard.copy(code, clearAfterMs = AUTHENTICATOR_CLIPBOARD_CLEAR_MS) },
                    nowMillis = { fixedNowMs },
                    idleTimeoutMs = 0L,
                    liveTick = false,
                    ioDispatcher = Dispatchers.Unconfined,
                )
            }
        }
        rule.waitForIdle()
        rule.onNodeWithText("299 509").performClick()
        rule.waitForIdle()

        assertEquals("299509", access.text)
        assertTrue(access.sensitive)
        assertEquals(30_000L, scheduledDelay)

        scheduledTask!!.invoke()
        assertTrue(access.cleared)
        assertNull(access.text)
    }

    @Test
    fun `pending otpauth URI requires confirmation before saving and warns on short key`() {
        val backend = FakeBackend()
        var pending by mutableStateOf<TotpUri?>(stadeumUri)
        rule.setContent {
            PeelTheme {
                AuthenticatorScreen(
                    backend = backend,
                    pendingUri = pending,
                    onConsumePendingUri = { pending = null },
                    onBack = {},
                    gate = AuthenticatorGate { true },
                    onCopyCode = {},
                    nowMillis = { fixedNowMs },
                    idleTimeoutMs = 0L,
                    liveTick = false,
                    ioDispatcher = Dispatchers.Unconfined,
                )
            }
        }
        rule.waitForIdle()

        // Confirmation dialog is open, showing weak-key warning and preview code; nothing saved yet!
        rule.onNodeWithText("Add authenticator").assertExists()
        rule.onNodeWithText("Short setup key").assertExists()
        rule.onNodeWithText("299 509").assertExists()
        assertTrue(backend.entries().isEmpty())

        rule.onNodeWithText("Add account").assertIsEnabled().performClick()
        rule.waitForIdle()

        assertEquals(1, backend.entries().size)
        assertEquals("Stadeum DevOps", backend.entries().single().issuer)
        rule.onNodeWithText("Add authenticator").assertDoesNotExist()
        rule.onNodeWithText("Stadeum DevOps").assertExists()
    }

    @Test
    fun `exact duplicate shows already saved notice and refuses duplicate save`() {
        val backend = FakeBackend(initialEntries = listOf(stadeumUri))
        var pending by mutableStateOf<TotpUri?>(stadeumUri)
        rule.setContent {
            PeelTheme {
                AuthenticatorScreen(
                    backend = backend,
                    pendingUri = pending,
                    onConsumePendingUri = { pending = null },
                    onBack = {},
                    gate = AuthenticatorGate { true },
                    onCopyCode = {},
                    nowMillis = { fixedNowMs },
                    idleTimeoutMs = 0L,
                    liveTick = false,
                    ioDispatcher = Dispatchers.Unconfined,
                )
            }
        }
        rule.waitForIdle()

        rule.onNodeWithText("Already saved").assertExists()
        rule.onNodeWithText("Add account").assertDoesNotExist()
        rule.onNodeWithText("Close").performClick()
        rule.waitForIdle()
        assertEquals(1, backend.entries().size)
    }

    @Test
    fun `same label different secret offers keep both and replace without silent overwrite`() {
        val backend = FakeBackend(initialEntries = listOf(stadeumUri))
        var pending by mutableStateOf<TotpUri?>(rotatedUri)
        rule.setContent {
            PeelTheme {
                AuthenticatorScreen(
                    backend = backend,
                    pendingUri = pending,
                    onConsumePendingUri = { pending = null },
                    onBack = {},
                    gate = AuthenticatorGate { true },
                    onCopyCode = {},
                    nowMillis = { fixedNowMs },
                    idleTimeoutMs = 0L,
                    liveTick = false,
                    ioDispatcher = Dispatchers.Unconfined,
                )
            }
        }
        rule.waitForIdle()

        rule.onNodeWithText("Account already exists").assertExists()
        rule.onNodeWithText("Keep both").assertExists()
        rule.onNodeWithText("Replace existing").assertExists()
        // Secret has NOT been overwritten before explicit choice.
        assertEquals(stadeumUri.secret, backend.entries().single().secret)

        // Replace removes the old key on every device: asked first, nothing changed yet.
        rule.onNodeWithText("Replace existing").performClick()
        rule.waitForIdle()
        rule.onNodeWithText("Replace Stadeum DevOps?").assertExists()
        assertEquals(stadeumUri.secret, backend.entries().single().secret)

        rule.onNodeWithText("Replace").performClick()
        rule.waitForIdle()
        assertEquals(1, backend.entries().size)
        assertEquals(rotatedUri.secret, backend.entries().single().secret)
    }

    @Test
    fun `same label different secret keep both retains both entries`() {
        val backend = FakeBackend(initialEntries = listOf(stadeumUri))
        var pending by mutableStateOf<TotpUri?>(rotatedUri)
        rule.setContent {
            PeelTheme {
                AuthenticatorScreen(
                    backend = backend,
                    pendingUri = pending,
                    onConsumePendingUri = { pending = null },
                    onBack = {},
                    gate = AuthenticatorGate { true },
                    onCopyCode = {},
                    nowMillis = { fixedNowMs },
                    idleTimeoutMs = 0L,
                    liveTick = false,
                    ioDispatcher = Dispatchers.Unconfined,
                )
            }
        }
        rule.waitForIdle()

        rule.onNodeWithText("Keep both").performClick()
        rule.waitForIdle()
        assertEquals(2, backend.entries().size)
        assertEquals(setOf(stadeumUri.secret, rotatedUri.secret), backend.entries().map { it.secret }.toSet())
    }

    @Test
    fun `delete shows warning dialog and removes entry only on confirm`() {
        val backend = FakeBackend(initialEntries = listOf(stadeumUri))
        rule.setContent {
            PeelTheme {
                AuthenticatorScreen(
                    backend = backend,
                    onBack = {},
                    gate = AuthenticatorGate { true },
                    onCopyCode = {},
                    nowMillis = { fixedNowMs },
                    idleTimeoutMs = 0L,
                    liveTick = false,
                    ioDispatcher = Dispatchers.Unconfined,
                )
            }
        }
        rule.waitForIdle()

        rule.onNodeWithContentDescription("Delete account").performClick()
        rule.waitForIdle()
        rule.onNodeWithText("Delete Stadeum DevOps?").assertExists()
        assertEquals(1, backend.entries().size)

        rule.onNodeWithText("Delete").performClick()
        rule.waitForIdle()
        assertTrue(backend.entries().isEmpty())
        rule.onNodeWithText("No authenticator accounts yet").assertExists()
    }

    @Test
    fun `manual entry is saved at once without a confirmation and clock skew banner renders`() {
        val backend = FakeBackend(initialClockSkew = 45L)
        rule.setContent {
            PeelTheme {
                AuthenticatorScreen(
                    backend = backend,
                    onBack = {},
                    gate = AuthenticatorGate { true },
                    onCopyCode = {},
                    nowMillis = { fixedNowMs },
                    idleTimeoutMs = 0L,
                    liveTick = false,
                    ioDispatcher = Dispatchers.Unconfined,
                )
            }
        }
        rule.waitForIdle()

        rule.onNodeWithText("Device clock looks out of sync").assertExists()
        rule.onNodeWithText("Enter setup key").performClick()
        rule.waitForIdle()

        rule.onNodeWithText("Service (for example, GitHub)").performScrollTo().performTextInput("GitHub")
        rule.onNodeWithText("Account (for example, alice@example.com)").performScrollTo().performTextInput("alice@example.com")
        rule.onNodeWithText("Setup key or otpauth:// link").performScrollTo().performTextInput("AAISEM2EKVTHPCEZVK54ZXPO74ABCIRT")
        rule.onNodeWithText("Continue").performClick()
        rule.waitForIdle()

        rule.onNodeWithText("Add authenticator").assertDoesNotExist()
        assertEquals(1, backend.entries().size)
        assertEquals("GitHub", backend.entries().single().issuer)
    }

    @Test
    fun `a scanned account that clashes asks before saving`() {
        val backend = FakeBackend(initialEntries = listOf(stadeumUri))
        rule.setContent {
            PeelTheme {
                AuthenticatorScreen(
                    backend = backend,
                    onBack = {},
                    gate = AuthenticatorGate { true },
                    onCopyCode = {},
                    nowMillis = { fixedNowMs },
                    idleTimeoutMs = 0L,
                    liveTick = false,
                    ioDispatcher = Dispatchers.Unconfined,
                    scannerContent = { onParsed, _ -> LaunchedEffect(Unit) { onParsed(rotatedUri) } },
                )
            }
        }
        rule.waitForIdle()

        rule.onNodeWithContentDescription("Add authenticator account").performClick()
        rule.onNodeWithText("Scan QR code").performClick()
        rule.waitForIdle()

        rule.onNodeWithText("Account already exists").assertExists()
        assertEquals(stadeumUri.secret, backend.entries().single().secret)
    }

    @Test
    fun `the camera permission pause keeps the scanner open but going to the background locks`() {
        val backend = FakeBackend(initialEntries = listOf(stadeumUri))
        val owner = FakeLifecycleOwner()
        rule.setContent {
            PeelTheme {
                CompositionLocalProvider(LocalLifecycleOwner provides owner) {
                    AuthenticatorScreen(
                        backend = backend,
                        onBack = {},
                        gate = AuthenticatorGate { true },
                        onCopyCode = {},
                        nowMillis = { fixedNowMs },
                        idleTimeoutMs = 0L,
                        liveTick = false,
                        ioDispatcher = Dispatchers.Unconfined,
                        scannerContent = { _, _ -> Text("Fake scanner") },
                    )
                }
            }
        }
        rule.waitForIdle()
        rule.onNodeWithContentDescription("Add authenticator account").performClick()
        rule.onNodeWithText("Scan QR code").performClick()
        rule.waitForIdle()

        rule.runOnUiThread { owner.registry.handleLifecycleEvent(Lifecycle.Event.ON_PAUSE) }
        rule.waitForIdle()
        rule.onNodeWithText("Fake scanner").assertExists()

        rule.runOnUiThread { owner.registry.handleLifecycleEvent(Lifecycle.Event.ON_STOP) }
        rule.waitForIdle()
        rule.onNodeWithText("Fake scanner").assertDoesNotExist()
        rule.onNodeWithText("Authenticator is locked").assertExists()
    }

    @Test
    fun `a lock while confirming keeps the account for after the next unlock`() {
        val backend = FakeBackend()
        val owner = FakeLifecycleOwner()
        var pending by mutableStateOf<TotpUri?>(stadeumUri)
        rule.setContent {
            PeelTheme {
                CompositionLocalProvider(LocalLifecycleOwner provides owner) {
                    AuthenticatorScreen(
                        backend = backend,
                        pendingUri = pending,
                        onConsumePendingUri = { pending = null },
                        onBack = {},
                        gate = AuthenticatorGate { true },
                        onCopyCode = {},
                        nowMillis = { fixedNowMs },
                        idleTimeoutMs = 0L,
                        liveTick = false,
                        ioDispatcher = Dispatchers.Unconfined,
                    )
                }
            }
        }
        rule.waitForIdle()
        rule.onNodeWithText("Add authenticator").assertExists()

        rule.runOnUiThread { owner.registry.handleLifecycleEvent(Lifecycle.Event.ON_PAUSE) }
        rule.waitForIdle()
        rule.onNodeWithText("Add authenticator").assertDoesNotExist()
        rule.onNodeWithText("Authenticator is locked").assertExists()

        rule.runOnUiThread { owner.registry.handleLifecycleEvent(Lifecycle.Event.ON_RESUME) }
        rule.onNodeWithText("Unlock").performClick()
        rule.waitForIdle()
        rule.onNodeWithText("Add authenticator").assertExists()
        assertTrue(backend.entries().isEmpty())
    }
}
