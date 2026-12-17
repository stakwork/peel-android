package com.sphinx.peel.ui.authenticator

import android.content.Context
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.ContentPaste
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Keyboard
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.QrCodeScanner
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Shield
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.fragment.app.FragmentActivity
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.sphinx.peel.ClipboardUtil
import com.sphinx.peel.R
import com.sphinx.peel.account.AndroidClipboardAccess
import com.sphinx.peel.engine.AuthenticatorConflict
import com.sphinx.peel.engine.AuthenticatorConflictResolution
import com.sphinx.peel.engine.AuthenticatorEntry
import com.sphinx.peel.engine.Engine
import com.sphinx.peel.engine.TotpAlgorithm
import com.sphinx.peel.engine.TotpGenerator
import com.sphinx.peel.engine.TotpUri
import com.sphinx.peel.engine.TotpUriError
import com.sphinx.peel.engine.TotpUriException
import com.sphinx.peel.ui.SecureWindow
import com.sphinx.peel.ui.findActivity
import com.sphinx.peel.ui.lock.BiometricUnlock
import com.sphinx.peel.ui.payments.CodeScanner
import com.sphinx.peel.ui.str
import com.sphinx.peel.ui.theme.Theme
import com.sphinx.peel.ui.toast.LocalToast
import com.sphinx.peel.ui.toast.ToastType
import com.sphinx.peel.ui.you.BackButton
import kotlin.math.abs
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/// Default idle auto-lock timeout while the Authenticator screen stays open.
const val AUTHENTICATOR_IDLE_TIMEOUT_MS: Long = 60_000L

/// Clipboard auto-clear duration for copied verification codes.
const val AUTHENTICATOR_CLIPBOARD_CLEAR_MS: Long = 30_000L

/// Non-leaking error classification for an incoming `otpauth://` or `otpauth-migration://` link.
sealed class AuthenticatorLinkError {
    data object MigrationUnsupported : AuthenticatorLinkError()
    data class UriError(val error: TotpUriError) : AuthenticatorLinkError()
}

/// Pure result of parsing an incoming `otpauth://` or `otpauth-migration://` link.
sealed class AuthenticatorLinkOutcome {
    data class Parsed(val uri: TotpUri) : AuthenticatorLinkOutcome()
    data class Refused(val error: AuthenticatorLinkError) : AuthenticatorLinkOutcome()
}

/// Parses an incoming authenticator URI without ever leaking secrets in error values.
fun parseAuthenticatorLink(raw: String): AuthenticatorLinkOutcome {
    if (TotpUri.isMigrationUri(raw)) {
        return AuthenticatorLinkOutcome.Refused(AuthenticatorLinkError.MigrationUnsupported)
    }
    return try {
        AuthenticatorLinkOutcome.Parsed(TotpUri.parse(raw))
    } catch (e: TotpUriException) {
        AuthenticatorLinkOutcome.Refused(AuthenticatorLinkError.UriError(e.error))
    } catch (_: Exception) {
        AuthenticatorLinkOutcome.Refused(AuthenticatorLinkError.UriError(TotpUriError.INVALID_URI))
    }
}

/// Localized, non-leaking user message for a [TotpUriError].
fun authenticatorUriErrorText(context: Context, error: TotpUriError): String = when (error) {
    TotpUriError.INVALID_URI -> context.str(R.string.auth_err_invalid_uri)
    TotpUriError.HOTP_UNSUPPORTED -> context.str(R.string.auth_err_hotp_unsupported)
    TotpUriError.UNSUPPORTED_SCHEME -> context.str(R.string.auth_err_unsupported_scheme)
    TotpUriError.MISSING_SECRET -> context.str(R.string.auth_err_missing_secret)
    TotpUriError.INVALID_SECRET -> context.str(R.string.auth_err_invalid_secret)
    TotpUriError.UNSUPPORTED_ALGORITHM -> context.str(R.string.auth_err_unsupported_algorithm)
    TotpUriError.INVALID_DIGITS -> context.str(R.string.auth_err_invalid_digits)
    TotpUriError.INVALID_PERIOD -> context.str(R.string.auth_err_invalid_period)
    TotpUriError.MISSING_LABEL -> context.str(R.string.auth_err_missing_label)
}

/// Localized, non-leaking user message for an [AuthenticatorLinkError].
fun authenticatorLinkErrorText(context: Context, error: AuthenticatorLinkError): String = when (error) {
    AuthenticatorLinkError.MigrationUnsupported -> context.str(R.string.auth_err_migration_unsupported)
    is AuthenticatorLinkError.UriError -> authenticatorUriErrorText(context, error.error)
}

/// Thin seam over [Engine]'s hardware-backed authenticator operations so Compose UI
/// tests can run under Robolectric without loading the native `sphinxrs` library.
internal interface AuthenticatorBackend {
    val version: StateFlow<Int>
    val clockSkewSeconds: StateFlow<Long?>
    fun entries(): List<AuthenticatorEntry>
    fun checkConflict(uri: TotpUri): AuthenticatorConflict
    fun addEntry(
        uri: TotpUri,
        resolution: AuthenticatorConflictResolution = AuthenticatorConflictResolution.RejectOnConflict,
    ): AuthenticatorEntry
    fun deleteEntry(id: String)
    fun refreshInBackground()
}

private class EngineAuthenticatorBackend(private val engine: Engine) : AuthenticatorBackend {
    override val version: StateFlow<Int> get() = engine.authenticatorVersion
    override val clockSkewSeconds: StateFlow<Long?> get() = engine.authenticatorClockSkewSeconds
    override fun entries(): List<AuthenticatorEntry> = engine.authenticatorEntries()
    override fun checkConflict(uri: TotpUri): AuthenticatorConflict = engine.checkAuthenticatorConflict(uri)
    override fun addEntry(uri: TotpUri, resolution: AuthenticatorConflictResolution): AuthenticatorEntry =
        engine.addAuthenticatorEntry(uri, resolution = resolution)
    override fun deleteEntry(id: String) = engine.deleteAuthenticatorEntry(id)
    override fun refreshInBackground() = engine.syncPreferencesInBackground()
}

/// Biometric / device screen-lock gate seam for testing.
internal fun interface AuthenticatorGate {
    suspend fun unlock(reason: String): Boolean
}

/// Peel Authenticator on Android (You › Security › Authenticator).
///
/// Wrapped in [SecureWindow] (`FLAG_SECURE`), gated by a fresh [BiometricUnlock.check]
/// on entry, immediately re-locks and wipes in-memory secrets on `ON_PAUSE`, leaving,
/// or 60 seconds of inactivity, and copies verification codes via [SensitiveClipboard]
/// with 30-second auto-clear and `EXTRA_IS_SENSITIVE`.
@Composable
fun AuthenticatorScreen(
    engine: Engine,
    pendingUri: TotpUri? = null,
    onConsumePendingUri: () -> Unit = {},
    onBack: () -> Unit,
) {
    val context = LocalContext.current
    val backend = remember(engine) { EngineAuthenticatorBackend(engine) }
    val available = remember(context) { BiometricUnlock.available(context) }
    val gate = remember(context) {
        AuthenticatorGate { reason ->
            val activity = context.findActivity() as? FragmentActivity ?: return@AuthenticatorGate false
            BiometricUnlock.check(activity, reason)
        }
    }
    AuthenticatorScreen(
        backend = backend,
        pendingUri = pendingUri,
        onConsumePendingUri = onConsumePendingUri,
        onBack = onBack,
        gate = gate,
        gateAvailable = available,
        onCopyCode = { code ->
            AndroidClipboardAccess.sensitive(context).copy(code, clearAfterMs = AUTHENTICATOR_CLIPBOARD_CLEAR_MS)
        },
    )
}

@Composable
internal fun AuthenticatorScreen(
    backend: AuthenticatorBackend,
    pendingUri: TotpUri? = null,
    onConsumePendingUri: () -> Unit = {},
    onBack: () -> Unit,
    gate: AuthenticatorGate,
    gateAvailable: Boolean = true,
    onCopyCode: (String) -> Unit,
    nowMillis: () -> Long = { System.currentTimeMillis() },
    idleTimeoutMs: Long = AUTHENTICATOR_IDLE_TIMEOUT_MS,
    liveTick: Boolean = true,
    ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
    scannerContent: (@Composable (onParsed: (TotpUri) -> Unit, onCancel: () -> Unit) -> Unit)? = null,
) {
    // Always block screenshots, screen recording, and Recents thumbnails while here.
    SecureWindow()

    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current
    val scope = rememberCoroutineScope()
    val toast = LocalToast.current

    var unlocked by remember { mutableStateOf(false) }
    var unlocking by remember { mutableStateOf(false) }
    var authFailed by remember { mutableStateOf(false) }
    var entries by remember { mutableStateOf<List<AuthenticatorEntry>>(emptyList()) }
    var searchQuery by remember { mutableStateOf("") }
    var showAddMenu by remember { mutableStateOf(false) }
    var showingScanner by remember { mutableStateOf(false) }
    var showingManual by remember { mutableStateOf(false) }
    var pendingConfirm by remember { mutableStateOf<TotpUri?>(null) }
    var entryToDelete by remember { mutableStateOf<AuthenticatorEntry?>(null) }
    var copiedId by remember { mutableStateOf<String?>(null) }
    var problem by remember { mutableStateOf<String?>(null) }
    var activityTick by remember { mutableIntStateOf(0) }
    var now by remember { mutableLongStateOf(nowMillis()) }

    val vaultVersion by backend.version.collectAsState()
    val clockSkew by backend.clockSkewSeconds.collectAsState()

    fun noteActivity() {
        if (unlocked) activityTick += 1
    }

    /// Locks and wipes the codes. An account waiting for confirmation stays, shown again only
    /// after the next unlock: it may already be turned on at the service, so a lock (idle, the
    /// app going to the background) must not lose it. Leaving the screen drops it (`leave`).
    fun lockAndWipe() {
        unlocked = false
        unlocking = false
        entries = emptyList()
        searchQuery = ""
        showAddMenu = false
        showingScanner = false
        showingManual = false
        entryToDelete = null
        copiedId = null
        problem = null
    }

    fun leave() {
        lockAndWipe()
        pendingConfirm = null
        onBack()
    }

    fun reloadEntries() {
        scope.launch {
            val loaded = runCatching { withContext(ioDispatcher) { backend.entries() } }
            loaded.onSuccess { if (unlocked) entries = it }
                .onFailure { problem = context.str(R.string.auth_err_load) }
        }
    }

    /// Saves an account the person added here (scanned or typed) straight away, as other
    /// authenticators do; a clash with a saved one, or a failure, goes to the confirmation dialog.
    fun addAtOnce(uri: TotpUri) {
        scope.launch {
            runCatching { withContext(ioDispatcher) { backend.addEntry(uri) } }
                .onSuccess {
                    problem = null
                    reloadEntries()
                    toast.show(context.str(R.string.auth_added_toast), ToastType.Success)
                }
                .onFailure { pendingConfirm = uri }
        }
    }

    fun attemptUnlock() {
        if (unlocking || !gateAvailable) return
        unlocking = true
        authFailed = false
        problem = null
        scope.launch {
            val passed = runCatching { gate.unlock(context.str(R.string.auth_unlock_prompt)) }.getOrDefault(false)
            if (!passed) {
                unlocking = false
                authFailed = true
                return@launch
            }
            val loaded = runCatching { withContext(ioDispatcher) { backend.entries() } }
            unlocking = false
            loaded.onSuccess { list ->
                now = nowMillis()
                entries = list
                unlocked = true
                activityTick += 1
                backend.refreshInBackground()
            }.onFailure {
                authFailed = false
                problem = context.str(R.string.auth_err_load)
            }
        }
    }

    // Fresh biometric / device screen-lock gate every time Authenticator opens.
    LaunchedEffect(Unit) {
        if (!unlocked && gateAvailable) attemptUnlock()
    }

    // Reload entries whenever a background preferences sync updates the local vault.
    LaunchedEffect(vaultVersion, unlocked) {
        if (unlocked) reloadEntries()
    }

    // Consume queued deep-link URI only after the screen is unlocked.
    LaunchedEffect(unlocked, pendingUri) {
        if (unlocked && pendingUri != null) {
            pendingConfirm = pendingUri
            onConsumePendingUri()
            noteActivity()
        }
    }

    // 60-second idle auto-lock while unlocked.
    LaunchedEffect(unlocked, activityTick, idleTimeoutMs) {
        if (!unlocked || idleTimeoutMs <= 0L) return@LaunchedEffect
        delay(idleTimeoutMs)
        lockAndWipe()
    }

    // 1-second live TOTP clock ticker while unlocked.
    LaunchedEffect(unlocked, liveTick) {
        if (!unlocked || !liveTick) return@LaunchedEffect
        while (isActive) {
            now = nowMillis()
            delay(1_000L)
        }
    }

    // Clear inline "Copied" badge after 2 seconds.
    LaunchedEffect(copiedId) {
        if (copiedId == null) return@LaunchedEffect
        delay(2_000L)
        copiedId = null
    }

    // Re-lock and wipe in-memory secrets immediately on ON_PAUSE or navigation away. Two pauses are
    // Peel's own and lock nothing: the unlock prompt (the device PIN screen pauses the activity, and no
    // code is loaded yet) and the scanner (the camera permission dialog pauses it; no code is on
    // screen). Going to the background stops the activity, which still locks behind the scanner.
    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            val ownPrompt = unlocking || (event == Lifecycle.Event.ON_PAUSE && showingScanner)
            if ((event == Lifecycle.Event.ON_PAUSE || event == Lifecycle.Event.ON_STOP) && !ownPrompt) {
                lockAndWipe()
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose {
            lifecycleOwner.lifecycle.removeObserver(observer)
            lockAndWipe()
            pendingConfirm = null
        }
    }

    BackHandler(enabled = showingScanner) {
        showingScanner = false
        noteActivity()
    }
    BackHandler(enabled = !showingScanner) {
        leave()
    }

    if (showingScanner && unlocked) {
        if (scannerContent != null) {
            scannerContent(
                { parsed ->
                    showingScanner = false
                    noteActivity()
                    addAtOnce(parsed)
                },
                {
                    showingScanner = false
                    noteActivity()
                },
            )
        } else {
            CodeScanner(
                prompt = stringResource(R.string.auth_scan_prompt),
                refused = stringResource(R.string.auth_scan_refused),
                accept = { code ->
                    when (val outcome = parseAuthenticatorLink(code)) {
                        is AuthenticatorLinkOutcome.Parsed -> {
                            showingScanner = false
                            noteActivity()
                            addAtOnce(outcome.uri)
                            null
                        }
                        is AuthenticatorLinkOutcome.Refused -> authenticatorLinkErrorText(context, outcome.error)
                    }
                },
                onCancel = {
                    showingScanner = false
                    noteActivity()
                },
            )
        }
        return
    }

    val significantSkewSeconds = clockSkew?.takeIf { abs(it) > TotpGenerator.CLOCK_SKEW_THRESHOLD_SECONDS }?.let { abs(it) }
    val filteredEntries = remember(entries, searchQuery) {
        val q = searchQuery.trim()
        if (q.isEmpty()) entries
        else entries.filter { it.issuer.contains(q, ignoreCase = true) || it.account.contains(q, ignoreCase = true) }
    }

    Column(Modifier.fillMaxSize().background(Theme.colors.background).padding(horizontal = 16.dp)) {
        Row(
            Modifier.fillMaxWidth().padding(top = 12.dp, bottom = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            BackButton {
                leave()
            }
            Spacer(Modifier.width(12.dp))
            Text(
                stringResource(R.string.auth_title),
                style = MaterialTheme.typography.titleLarge,
                fontWeight = FontWeight.Bold,
                color = Theme.colors.text,
                modifier = Modifier.weight(1f),
            )
            if (unlocked) {
                Box {
                    IconButton(
                        onClick = {
                            noteActivity()
                            showAddMenu = true
                        },
                    ) {
                        Icon(
                            Icons.Filled.Add,
                            contentDescription = stringResource(R.string.auth_add_account_desc),
                            tint = Theme.colors.accent,
                        )
                    }
                    DropdownMenu(expanded = showAddMenu, onDismissRequest = { showAddMenu = false }) {
                        DropdownMenuItem(
                            text = { Text(stringResource(R.string.auth_scan_qr)) },
                            leadingIcon = { Icon(Icons.Filled.QrCodeScanner, contentDescription = null) },
                            onClick = {
                                showAddMenu = false
                                noteActivity()
                                showingScanner = true
                            },
                        )
                        DropdownMenuItem(
                            text = { Text(stringResource(R.string.auth_enter_setup_key)) },
                            leadingIcon = { Icon(Icons.Filled.Keyboard, contentDescription = null) },
                            onClick = {
                                showAddMenu = false
                                noteActivity()
                                showingManual = true
                            },
                        )
                    }
                }
            }
        }

        if (!unlocked) {
            LockedAuthenticatorContent(
                gateAvailable = gateAvailable,
                unlocking = unlocking,
                authFailed = authFailed,
                problem = problem,
                onUnlock = ::attemptUnlock,
            )
        } else {
            if (significantSkewSeconds != null) {
                AttentionCallout(
                    title = stringResource(R.string.auth_clock_skew_title),
                    body = stringResource(R.string.auth_clock_skew_body, significantSkewSeconds),
                )
                Spacer(Modifier.height(12.dp))
            }
            problem?.let { err ->
                AttentionCallout(title = null, body = err)
                Spacer(Modifier.height(12.dp))
            }

            if (entries.isEmpty()) {
                EmptyAuthenticatorContent(
                    onScanQr = {
                        noteActivity()
                        showingScanner = true
                    },
                    onEnterManual = {
                        noteActivity()
                        showingManual = true
                    },
                )
            } else {
                OutlinedTextField(
                    value = searchQuery,
                    onValueChange = {
                        searchQuery = it
                        noteActivity()
                    },
                    placeholder = { Text(stringResource(R.string.auth_search_placeholder)) },
                    leadingIcon = { Icon(Icons.Filled.Search, contentDescription = null, tint = Theme.colors.secondaryText) },
                    trailingIcon = {
                        if (searchQuery.isNotEmpty()) {
                            IconButton(onClick = { searchQuery = ""; noteActivity() }) {
                                Icon(Icons.Filled.Close, contentDescription = stringResource(R.string.misc_clear))
                            }
                        }
                    },
                    singleLine = true,
                    shape = RoundedCornerShape(16.dp),
                    modifier = Modifier.fillMaxWidth(),
                )
                Spacer(Modifier.height(12.dp))

                if (filteredEntries.isEmpty()) {
                    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                        Text(
                            stringResource(R.string.auth_search_empty),
                            style = MaterialTheme.typography.bodyMedium,
                            color = Theme.colors.secondaryText,
                        )
                    }
                } else {
                    val epochSeconds = Math.floorDiv(now, 1000L)
                    LazyColumn(
                        Modifier.fillMaxSize(),
                        contentPadding = PaddingValues(bottom = 24.dp),
                        verticalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        items(filteredEntries, key = { it.id }) { entry ->
                            val rawCode = runCatching { TotpGenerator.code(entry, epochSeconds) }
                                .getOrElse { "•".repeat(entry.digits) }
                            val remaining = TotpGenerator.remainingSeconds(now, entry.period)
                            val progress = TotpGenerator.progress(now, entry.period)
                            AuthenticatorEntryCard(
                                entry = entry,
                                formattedCode = TotpGenerator.formatCode(rawCode),
                                remainingSeconds = remaining,
                                progress = progress,
                                copied = copiedId == entry.id,
                                onCopy = {
                                    val freshEpoch = Math.floorDiv(nowMillis(), 1000L)
                                    val freshCode = runCatching { TotpGenerator.code(entry, freshEpoch) }.getOrNull()
                                    if (freshCode != null) {
                                        onCopyCode(freshCode)
                                        copiedId = entry.id
                                        noteActivity()
                                        toast.show(context.str(R.string.auth_copied_toast), ToastType.Success)
                                    }
                                },
                                onDelete = {
                                    noteActivity()
                                    entryToDelete = entry
                                },
                            )
                        }
                    }
                }
            }
        }
    }

    if (showingManual && unlocked) {
        ManualAuthenticatorDialog(
            onDismiss = {
                showingManual = false
                noteActivity()
            },
            onParsed = { parsed ->
                showingManual = false
                noteActivity()
                addAtOnce(parsed)
            },
        )
    }

    pendingConfirm?.let { uri ->
        if (unlocked) {
            ConfirmAuthenticatorDialog(
                uri = uri,
                backend = backend,
                nowMillis = now,
                ioDispatcher = ioDispatcher,
                onCopyCode = { code ->
                    onCopyCode(code)
                    noteActivity()
                    toast.show(context.str(R.string.auth_copied_toast), ToastType.Success)
                },
                onDismiss = {
                    pendingConfirm = null
                    noteActivity()
                },
                onSaved = {
                    pendingConfirm = null
                    problem = null
                    noteActivity()
                    reloadEntries()
                },
            )
        }
    }

    entryToDelete?.let { entry ->
        if (unlocked) {
            AlertDialog(
                onDismissRequest = {
                    entryToDelete = null
                    noteActivity()
                },
                title = { Text(stringResource(R.string.auth_delete_title, entry.displayTitle)) },
                text = { Text(stringResource(R.string.auth_delete_body, entry.displayTitle)) },
                confirmButton = {
                    TextButton(
                        onClick = {
                            entryToDelete = null
                            noteActivity()
                            scope.launch {
                                runCatching { withContext(ioDispatcher) { backend.deleteEntry(entry.id) } }
                                    .onSuccess {
                                        problem = null
                                        reloadEntries()
                                    }
                                    .onFailure { problem = context.str(R.string.auth_err_delete) }
                            }
                        },
                    ) { Text(stringResource(R.string.misc_delete), color = Theme.colors.destructive) }
                },
                dismissButton = {
                    TextButton(
                        onClick = {
                            entryToDelete = null
                            noteActivity()
                        },
                    ) { Text(stringResource(R.string.common_cancel)) }
                },
            )
        }
    }
}

@Composable
private fun LockedAuthenticatorContent(
    gateAvailable: Boolean,
    unlocking: Boolean,
    authFailed: Boolean,
    problem: String?,
    onUnlock: () -> Unit,
) {
    Column(
        Modifier.fillMaxSize().padding(horizontal = 16.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center,
    ) {
        Icon(
            Icons.Filled.Lock,
            contentDescription = null,
            tint = Theme.colors.accent,
            modifier = Modifier.size(48.dp),
        )
        Spacer(Modifier.height(16.dp))
        Text(
            stringResource(R.string.auth_locked_title),
            style = MaterialTheme.typography.titleMedium,
            fontWeight = FontWeight.SemiBold,
            color = Theme.colors.text,
            textAlign = TextAlign.Center,
        )
        Spacer(Modifier.height(8.dp))
        Text(
            if (gateAvailable) stringResource(R.string.auth_locked_body)
            else stringResource(R.string.auth_locked_no_device_lock),
            style = MaterialTheme.typography.bodyMedium,
            color = Theme.colors.secondaryText,
            textAlign = TextAlign.Center,
        )
        if (authFailed) {
            Spacer(Modifier.height(12.dp))
            Text(
                stringResource(R.string.auth_locked_failed),
                style = MaterialTheme.typography.bodySmall,
                color = Theme.colors.destructive,
                textAlign = TextAlign.Center,
            )
        }
        problem?.let {
            Spacer(Modifier.height(12.dp))
            Text(
                it,
                style = MaterialTheme.typography.bodySmall,
                color = Theme.colors.destructive,
                textAlign = TextAlign.Center,
            )
        }
        if (gateAvailable) {
            Spacer(Modifier.height(24.dp))
            AuthPillButton(
                text = stringResource(R.string.auth_unlock_button),
                onClick = onUnlock,
                container = Theme.colors.accent,
                content = Theme.colors.buttonText,
                enabled = !unlocking,
            )
        }
    }
}

@Composable
private fun EmptyAuthenticatorContent(
    onScanQr: () -> Unit,
    onEnterManual: () -> Unit,
) {
    Column(
        Modifier.fillMaxSize().padding(horizontal = 16.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center,
    ) {
        Icon(
            Icons.Filled.Shield,
            contentDescription = null,
            tint = Theme.colors.secondaryText,
            modifier = Modifier.size(48.dp),
        )
        Spacer(Modifier.height(16.dp))
        Text(
            stringResource(R.string.auth_empty_title),
            style = MaterialTheme.typography.titleMedium,
            fontWeight = FontWeight.SemiBold,
            color = Theme.colors.text,
            textAlign = TextAlign.Center,
        )
        Spacer(Modifier.height(8.dp))
        Text(
            stringResource(R.string.auth_empty_body),
            style = MaterialTheme.typography.bodyMedium,
            color = Theme.colors.secondaryText,
            textAlign = TextAlign.Center,
        )
        Spacer(Modifier.height(24.dp))
        AuthPillButton(
            text = stringResource(R.string.auth_scan_qr),
            onClick = onScanQr,
            container = Theme.colors.accent,
            content = Theme.colors.buttonText,
        )
        Spacer(Modifier.height(10.dp))
        AuthPillButton(
            text = stringResource(R.string.auth_enter_setup_key),
            onClick = onEnterManual,
            container = Theme.colors.fieldFill,
            content = Theme.colors.text,
        )
    }
}

@Composable
private fun AuthenticatorEntryCard(
    entry: AuthenticatorEntry,
    formattedCode: String,
    remainingSeconds: Int,
    progress: Float,
    copied: Boolean,
    onCopy: () -> Unit,
    onDelete: () -> Unit,
) {
    val expiringSoon = remainingSeconds <= 5
    Row(
        Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(20.dp))
            .background(Theme.colors.fieldFill)
            .clickable(onClickLabel = stringResource(R.string.auth_copy_code_desc), onClick = onCopy)
            .padding(horizontal = 16.dp, vertical = 14.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f)) {
            Text(
                entry.displayTitle,
                style = MaterialTheme.typography.bodyLarge,
                fontWeight = FontWeight.SemiBold,
                color = Theme.colors.text,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            entry.displaySubtitle?.let { subtitle ->
                Text(
                    subtitle,
                    style = MaterialTheme.typography.bodySmall,
                    color = Theme.colors.secondaryText,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            Spacer(Modifier.height(6.dp))
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(
                    formattedCode,
                    fontSize = 28.sp,
                    fontWeight = FontWeight.SemiBold,
                    fontFamily = FontFamily.Monospace,
                    color = if (expiringSoon) Theme.colors.attention else Theme.colors.accent,
                    style = MaterialTheme.typography.headlineMedium.copy(fontFeatureSettings = "tnum"),
                )
                if (copied) {
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(2.dp)) {
                        Icon(Icons.Filled.Check, contentDescription = null, tint = Theme.colors.confirmed, modifier = Modifier.size(16.dp))
                        Text(
                            stringResource(R.string.auth_copied),
                            style = MaterialTheme.typography.labelMedium,
                            color = Theme.colors.confirmed,
                        )
                    }
                }
            }
        }
        Spacer(Modifier.width(8.dp))
        CountdownRing(progress = progress, remainingSeconds = remainingSeconds, size = 36.dp)
        IconButton(onClick = onDelete) {
            Icon(
                Icons.Filled.Delete,
                contentDescription = stringResource(R.string.auth_delete_desc),
                tint = Theme.colors.secondaryText,
                modifier = Modifier.size(20.dp),
            )
        }
    }
}

/// Circular TOTP countdown ring with seconds remaining inside.
@Composable
internal fun CountdownRing(
    progress: Float,
    remainingSeconds: Int,
    modifier: Modifier = Modifier,
    size: Dp = 36.dp,
) {
    val activeColor = if (remainingSeconds <= 5) Theme.colors.attention else Theme.colors.accent
    val trackColor = Theme.colors.divider
    Box(modifier.size(size), contentAlignment = Alignment.Center) {
        Canvas(Modifier.fillMaxSize()) {
            val stroke = Stroke(width = 3.dp.toPx(), cap = StrokeCap.Round)
            drawArc(
                color = trackColor,
                startAngle = -90f,
                sweepAngle = 360f,
                useCenter = false,
                style = stroke,
            )
            drawArc(
                color = activeColor,
                startAngle = -90f,
                sweepAngle = 360f * progress.coerceIn(0f, 1f),
                useCenter = false,
                style = stroke,
            )
        }
        Text(
            remainingSeconds.toString(),
            fontSize = 11.sp,
            fontWeight = FontWeight.SemiBold,
            color = activeColor,
            style = MaterialTheme.typography.labelSmall.copy(fontFeatureSettings = "tnum"),
        )
    }
}

@Composable
private fun AttentionCallout(title: String?, body: String) {
    Row(
        Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(16.dp))
            .background(Theme.colors.attention.copy(alpha = 0.14f))
            .padding(horizontal = 14.dp, vertical = 12.dp),
        horizontalArrangement = Arrangement.spacedBy(10.dp),
        verticalAlignment = Alignment.Top,
    ) {
        Icon(
            Icons.Filled.Warning,
            contentDescription = null,
            tint = Theme.colors.attention,
            modifier = Modifier.size(20.dp).padding(top = 2.dp),
        )
        Column(Modifier.weight(1f)) {
            if (title != null) {
                Text(
                    title,
                    style = MaterialTheme.typography.labelLarge,
                    fontWeight = FontWeight.SemiBold,
                    color = Theme.colors.text,
                )
                Spacer(Modifier.height(2.dp))
            }
            Text(
                body,
                style = MaterialTheme.typography.bodySmall,
                color = Theme.colors.text,
            )
        }
    }
}

@Composable
private fun ManualAuthenticatorDialog(
    onDismiss: () -> Unit,
    onParsed: (TotpUri) -> Unit,
) {
    val context = LocalContext.current
    var issuer by remember { mutableStateOf("") }
    var account by remember { mutableStateOf("") }
    var secret by remember { mutableStateOf("") }
    var algorithm by remember { mutableStateOf(TotpAlgorithm.SHA1) }
    var digits by remember { mutableIntStateOf(6) }
    var periodText by remember { mutableStateOf("30") }
    var showAdvanced by remember { mutableStateOf(false) }
    var problem by remember { mutableStateOf<String?>(null) }

    fun trySubmit() {
        val trimmedSecret = secret.trim()
        if (TotpUri.isAuthenticatorUri(trimmedSecret)) {
            when (val outcome = parseAuthenticatorLink(trimmedSecret)) {
                is AuthenticatorLinkOutcome.Parsed -> {
                    problem = null
                    onParsed(outcome.uri)
                }
                is AuthenticatorLinkOutcome.Refused -> problem = authenticatorLinkErrorText(context, outcome.error)
            }
            return
        }
        val period = periodText.trim().toIntOrNull()
        if (period == null) {
            problem = authenticatorUriErrorText(context, TotpUriError.INVALID_PERIOD)
            return
        }
        try {
            val parsed = TotpUri.create(
                issuer = issuer,
                account = account,
                secret = trimmedSecret,
                algorithm = algorithm,
                digits = digits,
                period = period,
            )
            problem = null
            onParsed(parsed)
        } catch (e: TotpUriException) {
            problem = authenticatorUriErrorText(context, e.error)
        } catch (_: Exception) {
            problem = authenticatorUriErrorText(context, TotpUriError.INVALID_URI)
        }
    }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.auth_manual_title)) },
        text = {
            Column(
                Modifier.fillMaxWidth().verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                OutlinedTextField(
                    value = issuer,
                    onValueChange = { issuer = it; problem = null },
                    label = { Text(stringResource(R.string.auth_manual_service)) },
                    singleLine = true,
                    keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Words),
                    modifier = Modifier.fillMaxWidth(),
                )
                OutlinedTextField(
                    value = account,
                    onValueChange = { account = it; problem = null },
                    label = { Text(stringResource(R.string.auth_manual_account)) },
                    singleLine = true,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Email),
                    modifier = Modifier.fillMaxWidth(),
                )
                OutlinedTextField(
                    value = secret,
                    onValueChange = { secret = it; problem = null },
                    label = { Text(stringResource(R.string.auth_manual_secret)) },
                    singleLine = true,
                    keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Characters, autoCorrectEnabled = false),
                    trailingIcon = {
                        IconButton(
                            onClick = {
                                val pasted = ClipboardUtil.readText(context)?.trim().orEmpty()
                                if (pasted.isEmpty()) return@IconButton
                                if (TotpUri.isAuthenticatorUri(pasted)) {
                                    when (val outcome = parseAuthenticatorLink(pasted)) {
                                        is AuthenticatorLinkOutcome.Parsed -> {
                                            problem = null
                                            onParsed(outcome.uri)
                                        }
                                        is AuthenticatorLinkOutcome.Refused ->
                                            problem = authenticatorLinkErrorText(context, outcome.error)
                                    }
                                } else {
                                    secret = pasted
                                    problem = null
                                }
                            },
                        ) {
                            Icon(Icons.Filled.ContentPaste, contentDescription = stringResource(R.string.common_paste))
                        }
                    },
                    modifier = Modifier.fillMaxWidth(),
                )
                Text(
                    stringResource(R.string.auth_manual_secret_hint),
                    style = MaterialTheme.typography.bodySmall,
                    color = Theme.colors.secondaryText,
                )

                TextButton(
                    onClick = { showAdvanced = !showAdvanced },
                    contentPadding = PaddingValues(0.dp),
                ) {
                    Text(stringResource(R.string.auth_manual_advanced), color = Theme.colors.accent)
                }

                if (showAdvanced) {
                    Text(stringResource(R.string.auth_manual_algorithm), style = MaterialTheme.typography.labelMedium, color = Theme.colors.secondaryText)
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        for (alg in TotpAlgorithm.entries) {
                            FilterChip(
                                selected = algorithm == alg,
                                onClick = { algorithm = alg },
                                label = { Text(alg.wireName) },
                            )
                        }
                    }
                    Text(stringResource(R.string.auth_manual_digits), style = MaterialTheme.typography.labelMedium, color = Theme.colors.secondaryText)
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        FilterChip(
                            selected = digits == 6,
                            onClick = { digits = 6 },
                            label = { Text(stringResource(R.string.auth_manual_digits_6)) },
                        )
                        FilterChip(
                            selected = digits == 8,
                            onClick = { digits = 8 },
                            label = { Text(stringResource(R.string.auth_manual_digits_8)) },
                        )
                    }
                    OutlinedTextField(
                        value = periodText,
                        onValueChange = { periodText = it.filter(Char::isDigit); problem = null },
                        label = { Text(stringResource(R.string.auth_manual_interval)) },
                        singleLine = true,
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                        modifier = Modifier.fillMaxWidth(),
                    )
                }

                problem?.let { err ->
                    Text(err, style = MaterialTheme.typography.bodySmall, color = Theme.colors.destructive)
                }
            }
        },
        confirmButton = {
            TextButton(
                onClick = ::trySubmit,
                enabled = secret.trim().isNotEmpty(),
            ) { Text(stringResource(R.string.common_continue)) }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text(stringResource(R.string.common_cancel)) }
        },
    )
}

@Composable
private fun ConfirmAuthenticatorDialog(
    uri: TotpUri,
    backend: AuthenticatorBackend,
    nowMillis: Long,
    ioDispatcher: CoroutineDispatcher,
    onCopyCode: (String) -> Unit,
    onDismiss: () -> Unit,
    onSaved: () -> Unit,
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var conflict by remember(uri) { mutableStateOf<AuthenticatorConflict>(AuthenticatorConflict.None) }
    var checkedConflict by remember(uri) { mutableStateOf(false) }
    var saving by remember(uri) { mutableStateOf(false) }
    var problem by remember(uri) { mutableStateOf<String?>(null) }
    var replacing by remember(uri) { mutableStateOf<AuthenticatorEntry?>(null) }

    LaunchedEffect(uri) {
        conflict = runCatching { withContext(ioDispatcher) { backend.checkConflict(uri) } }
            .getOrDefault(AuthenticatorConflict.None)
        checkedConflict = true
    }

    fun save(resolution: AuthenticatorConflictResolution) {
        if (saving) return
        saving = true
        problem = null
        scope.launch {
            runCatching { withContext(ioDispatcher) { backend.addEntry(uri, resolution) } }
                .onSuccess { onSaved() }
                .onFailure {
                    saving = false
                    problem = context.str(R.string.auth_err_save)
                }
        }
    }

    val epochSeconds = Math.floorDiv(nowMillis, 1000L)
    val previewCode = runCatching { TotpGenerator.code(uri, epochSeconds) }.getOrElse { "•".repeat(uri.digits) }
    val remaining = TotpGenerator.remainingSeconds(nowMillis, uri.period)
    val progress = TotpGenerator.progress(nowMillis, uri.period)

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.auth_confirm_title)) },
        text = {
            Column(
                Modifier.fillMaxWidth().verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Row(
                    Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(16.dp))
                        .background(Theme.colors.fieldFill)
                        .padding(14.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Column(Modifier.weight(1f)) {
                        Text(
                            uri.displayTitle,
                            style = MaterialTheme.typography.titleMedium,
                            fontWeight = FontWeight.SemiBold,
                            color = Theme.colors.text,
                        )
                        uri.displaySubtitle?.let { sub ->
                            Text(sub, style = MaterialTheme.typography.bodySmall, color = Theme.colors.secondaryText)
                        }
                        Spacer(Modifier.height(6.dp))
                        Text(
                            TotpGenerator.formatCode(previewCode),
                            fontSize = 26.sp,
                            fontWeight = FontWeight.SemiBold,
                            fontFamily = FontFamily.Monospace,
                            color = Theme.colors.accent,
                            style = MaterialTheme.typography.headlineSmall.copy(fontFeatureSettings = "tnum"),
                        )
                    }
                    Spacer(Modifier.width(8.dp))
                    CountdownRing(progress = progress, remainingSeconds = remaining, size = 38.dp)
                }

                // Copy, to finish turning on 2FA on the service's page before saving.
                TextButton(
                    onClick = {
                        runCatching { TotpGenerator.code(uri, Math.floorDiv(System.currentTimeMillis(), 1000L)) }
                            .getOrNull()?.let(onCopyCode)
                    },
                ) { Text(stringResource(R.string.auth_confirm_copy)) }

                if (uri.algorithm != TotpAlgorithm.SHA1 || uri.digits != 6 || uri.period != 30) {
                    Text(
                        stringResource(R.string.auth_confirm_params, uri.algorithm.wireName, uri.digits, uri.period),
                        style = MaterialTheme.typography.bodySmall,
                        color = Theme.colors.secondaryText,
                    )
                }

                if (uri.isWeakSecret) {
                    AttentionCallout(
                        title = stringResource(R.string.auth_confirm_weak_title),
                        body = stringResource(R.string.auth_confirm_weak_body),
                    )
                }

                when (conflict) {
                    AuthenticatorConflict.None -> {
                        Text(
                            stringResource(R.string.auth_confirm_storage_note),
                            style = MaterialTheme.typography.bodySmall,
                            color = Theme.colors.secondaryText,
                        )
                    }
                    is AuthenticatorConflict.ExactDuplicate -> {
                        AttentionCallout(
                            title = stringResource(R.string.auth_confirm_duplicate_title),
                            body = stringResource(R.string.auth_confirm_duplicate_body),
                        )
                    }
                    is AuthenticatorConflict.SameLabelDifferentSecret -> {
                        AttentionCallout(
                            title = stringResource(R.string.auth_confirm_conflict_title),
                            body = stringResource(R.string.auth_confirm_conflict_body),
                        )
                    }
                }

                problem?.let { err ->
                    Text(err, style = MaterialTheme.typography.bodySmall, color = Theme.colors.destructive)
                }
            }
        },
        confirmButton = {
            when (val current = conflict) {
                AuthenticatorConflict.None -> {
                    TextButton(
                        onClick = { save(AuthenticatorConflictResolution.RejectOnConflict) },
                        enabled = checkedConflict && !saving,
                    ) { Text(stringResource(R.string.auth_confirm_add)) }
                }
                is AuthenticatorConflict.ExactDuplicate -> {
                    TextButton(onClick = onDismiss) { Text(stringResource(R.string.misc_close)) }
                }
                is AuthenticatorConflict.SameLabelDifferentSecret -> {
                    Column(horizontalAlignment = Alignment.End) {
                        TextButton(
                            onClick = { save(AuthenticatorConflictResolution.KeepBoth) },
                            enabled = !saving,
                        ) { Text(stringResource(R.string.auth_confirm_keep_both)) }
                        HorizontalDivider(Modifier.width(120.dp), color = Theme.colors.divider)
                        TextButton(
                            onClick = { replacing = current.existing },
                            enabled = !saving,
                        ) { Text(stringResource(R.string.auth_confirm_replace), color = Theme.colors.attention) }
                    }
                }
            }
        },
        dismissButton = {
            if (conflict !is AuthenticatorConflict.ExactDuplicate) {
                TextButton(onClick = onDismiss) { Text(stringResource(R.string.common_cancel)) }
            }
        },
    )

    // Replace removes the old key on every device: asked first.
    replacing?.let { existing ->
        AlertDialog(
            onDismissRequest = { replacing = null },
            title = { Text(stringResource(R.string.auth_replace_title, existing.displayTitle)) },
            text = { Text(stringResource(R.string.auth_replace_body)) },
            confirmButton = {
                TextButton(
                    onClick = {
                        replacing = null
                        save(AuthenticatorConflictResolution.Replace(existing.id))
                    },
                ) { Text(stringResource(R.string.auth_replace_action), color = Theme.colors.destructive) }
            },
            dismissButton = {
                TextButton(onClick = { replacing = null }) { Text(stringResource(R.string.common_cancel)) }
            },
        )
    }
}

@Composable
private fun AuthPillButton(
    text: String,
    onClick: () -> Unit,
    container: Color,
    content: Color,
    enabled: Boolean = true,
) {
    Box(
        Modifier
            .fillMaxWidth()
            .heightIn(min = 52.dp)
            .clip(CircleShape)
            .background(container)
            .border(1.dp, Theme.colors.inputBorder.copy(alpha = if (container == Theme.colors.accent) 0f else 1f), CircleShape)
            .clickable(enabled = enabled, onClick = onClick),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            text,
            fontSize = 17.sp,
            fontWeight = FontWeight.SemiBold,
            color = content.copy(alpha = if (enabled) 1f else 0.5f),
            modifier = Modifier.padding(horizontal = 20.dp, vertical = 14.dp),
        )
    }
}
