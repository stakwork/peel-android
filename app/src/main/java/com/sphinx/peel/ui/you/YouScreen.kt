package com.sphinx.peel.ui.you

import androidx.activity.compose.rememberLauncherForActivityResult
import com.sphinx.peel.ui.str
import com.sphinx.peel.R
import androidx.compose.ui.res.stringResource
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.UnfoldMore
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material.icons.filled.QrCode
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.text.AnnotatedString
import com.sphinx.peel.ui.payments.QrCodeImage
import com.sphinx.peel.ui.toast.LocalToast
import com.sphinx.peel.ui.toast.ToastType
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Switch
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.sp
import androidx.compose.ui.unit.Dp
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.sphinx.peel.account.Account
import com.sphinx.peel.ui.voice.labelRes
import com.sphinx.peel.account.SecretStore
import com.sphinx.peel.account.LockoutPolicy
import com.sphinx.peel.account.PinTimeout
import com.sphinx.peel.account.SecretStoreFailure
import com.sphinx.peel.engine.ConnectedAppRow
import com.sphinx.peel.engine.ConnectionState
import com.sphinx.peel.engine.OverBudget
import com.sphinx.peel.engine.WalletConnection
import androidx.compose.foundation.lazy.items
import com.sphinx.peel.engine.Engine
import com.sphinx.peel.engine.ProfilePhoto
import com.sphinx.peel.ui.components.prepareImageForSending
import com.sphinx.peel.engine.PaymentRules
import com.sphinx.peel.engine.Sats
import com.sphinx.peel.engine.Stadeum
import com.sphinx.peel.engine.StadeumModel
import com.sphinx.peel.engine.BoxLink
import com.sphinx.peel.engine.Boxes
import com.sphinx.peel.engine.BoxesModel
import com.sphinx.peel.engine.BoxWords
import androidx.compose.foundation.combinedClickable
import com.sphinx.peel.engine.paymentConfirmationMsat
import com.sphinx.peel.engine.setPaymentConfirmation
import com.sphinx.peel.storage.Setting
import com.sphinx.peel.engine.PageLocation
import com.sphinx.peel.storage.Storage
import com.sphinx.peel.ui.SecureWindow
import com.sphinx.peel.ui.components.Avatar
import com.sphinx.peel.ui.components.AvatarShape
import com.sphinx.peel.ui.components.AgentTag
import com.sphinx.peel.ui.components.PeelLogo
import com.sphinx.peel.ui.components.PersonHue
import com.sphinx.peel.ui.components.PinPrompt
import com.sphinx.peel.ui.components.WordCheck
import com.sphinx.peel.ui.components.WordCheckBoxes
import com.sphinx.peel.ui.findActivity
import com.sphinx.peel.ui.lock.BiometricUnlock
import com.sphinx.peel.ui.theme.Theme
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

private enum class YouRoute { WORDS, CHANGE_PIN, DIAGNOSTICS, CONNECTED_APPS, SITE_LOCATION }

/// "You" (docs/design/iphone.md, screen 6; iOS `YouTab`): a centred "You" title, then you in one
/// card (photo, whose tap offers add/change/remove; name, whose tap edits it; balance; the
/// contact-code button that opens [ContactSheet]), "Back up your account" under it until the
/// words are checked, then the sections Security (the words, Change PIN, Ask for the PIN,
/// Biometric unlock), Agent (Peel, Voice), Apps (Hive, Stadeum servers, Connected apps, Site
/// location), Payments (Boost amount, Confirm payments), Media (Auto download media, Compress
/// large videos), Help (Diagnostics, Check for updates, Server), a Debug card and "Forget this
/// account" in its own card. The words, Change PIN, Diagnostics, Connected apps and Site location
/// open their own full screens (round back button, big title); Ask for the PIN, Boost amount and
/// Confirm payments are dialogs, since each is one choice from a short list rather than its own flow.
@Composable
fun YouScreen(engine: Engine, storage: Storage, secretStore: SecretStore, onForgotten: () -> Unit) {
    var route by remember { mutableStateOf<YouRoute?>(null) }
    // "Words checked" under the title, once, right after the check passes; it goes after a few seconds or when You leaves.
    var justChecked by remember { mutableStateOf(false) }
    when (route) {
        YouRoute.WORDS -> TwelveWordsScreen(
            secretStore, storage, onBack = { route = null },
            onChecked = { justChecked = true; route = null },
        )
        YouRoute.CHANGE_PIN -> ChangePinScreen(secretStore, onBack = { route = null })
        YouRoute.DIAGNOSTICS -> com.sphinx.peel.ui.diagnostics.DiagnosticsScreen(onBack = { route = null })
        YouRoute.CONNECTED_APPS -> ConnectedAppsScreen(storage, onBack = { route = null })
        YouRoute.SITE_LOCATION -> SiteLocationScreen(storage, onBack = { route = null })
        null -> YouMain(
            engine, storage, secretStore, onForgotten,
            checkedNote = justChecked, onCheckedNoteGone = { justChecked = false },
            onOpenWords = { route = YouRoute.WORDS },
            onOpenChangePin = { route = YouRoute.CHANGE_PIN },
            onOpenDiagnostics = { route = YouRoute.DIAGNOSTICS },
            onOpenConnectedApps = { route = YouRoute.CONNECTED_APPS },
            onOpenSiteLocation = { route = YouRoute.SITE_LOCATION },
        )
    }
}

private val CardShape = RoundedCornerShape(24.dp)

/// "Your contact info" (iOS `ContactSheet`; the Mac app's Account › Profile card), from You's
/// contact-code button: the QR of the full `<pubkey>_<lsp>_<scid>`, never a bare pubkey, then
/// Copy and Share. Before the contact info is stored, only "Not ready yet".
@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun ContactSheet(contactInfo: String?, name: String?, photoUrl: String?, hue: PersonHue, onDismiss: () -> Unit) {
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    val scope = rememberCoroutineScope()
    val context = androidx.compose.ui.platform.LocalContext.current
    val clipboard = LocalClipboardManager.current
    val toast = LocalToast.current
    val copiedText = stringResource(R.string.misc_copied)
    val title = stringResource(R.string.misc_you_contact_info)
    ModalBottomSheet(onDismissRequest = onDismiss, sheetState = sheetState, containerColor = Theme.colors.background) {
        Column(
            Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(start = 20.dp, end = 20.dp, bottom = 32.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Box(Modifier.fillMaxWidth().heightIn(min = 48.dp)) {
                Text(
                    title, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold, color = Theme.colors.text,
                    textAlign = TextAlign.Center, modifier = Modifier.align(Alignment.Center).padding(horizontal = 64.dp),
                )
                TextButton(
                    onClick = { scope.launch { sheetState.hide(); onDismiss() } },
                    modifier = Modifier.align(Alignment.CenterEnd),
                ) { Text(stringResource(R.string.misc_done), color = Theme.colors.accent, fontWeight = FontWeight.SemiBold) }
            }
            Spacer(Modifier.height(24.dp))
            Avatar(name = name ?: stringResource(R.string.misc_you_title), url = photoUrl, size = 64.dp, hue = hue, shape = AvatarShape.CIRCLE)
            if (name != null) {
                Spacer(Modifier.height(10.dp))
                Text(
                    name, style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold, color = Theme.colors.text,
                    textAlign = TextAlign.Center, maxLines = 2, overflow = TextOverflow.Ellipsis,
                )
            }
            Spacer(Modifier.height(24.dp))
            if (contactInfo == null) {
                Text(
                    stringResource(R.string.misc_you_contact_info_not_ready), style = MaterialTheme.typography.bodyMedium,
                    color = Theme.colors.secondaryText, textAlign = TextAlign.Center,
                )
            } else {
                // QrCodeImage draws on white, so the code scans in dark mode too.
                Box(
                    Modifier.clip(RoundedCornerShape(16.dp)).border(1.dp, Theme.colors.divider, RoundedCornerShape(16.dp))
                        .background(Color.White).padding(12.dp),
                ) {
                    QrCodeImage(contactInfo, 216.dp, stringResource(R.string.misc_you_contact_info_qr))
                }
                Spacer(Modifier.height(20.dp))
                Text(
                    stringResource(R.string.misc_you_contact_info_hint), style = MaterialTheme.typography.bodyMedium,
                    color = Theme.colors.secondaryText, textAlign = TextAlign.Center,
                )
                Spacer(Modifier.height(32.dp))
                PillButton(
                    stringResource(R.string.misc_you_contact_info_copy),
                    onClick = {
                        clipboard.setText(AnnotatedString(contactInfo))
                        toast.show(copiedText, ToastType.Success)
                    },
                    container = Theme.colors.accent, content = Theme.colors.buttonText,
                )
                Spacer(Modifier.height(10.dp))
                PillButton(
                    stringResource(R.string.misc_you_share),
                    onClick = {
                        val send = android.content.Intent(android.content.Intent.ACTION_SEND).setType("text/plain")
                            .putExtra(android.content.Intent.EXTRA_TEXT, contactInfo)
                        runCatching { context.startActivity(android.content.Intent.createChooser(send, title)) }
                    },
                    container = Theme.colors.accent.copy(alpha = 0.25f), content = Theme.colors.text,
                )
            }
        }
    }
}

@Composable
private fun YouMain(
    engine: Engine,
    storage: Storage,
    secretStore: SecretStore,
    onForgotten: () -> Unit,
    checkedNote: Boolean,
    onCheckedNoteGone: () -> Unit,
    onOpenWords: () -> Unit,
    onOpenChangePin: () -> Unit,
    onOpenDiagnostics: () -> Unit,
    onOpenConnectedApps: () -> Unit,
    onOpenSiteLocation: () -> Unit,
) {
    val connection by engine.connectionState.collectAsState()
    val scope = rememberCoroutineScope()
    val appContext = androidx.compose.ui.platform.LocalContext.current.applicationContext
    var confirmingForget by remember { mutableStateOf(false) }
    var editingName by remember { mutableStateOf(false) }
    var editingBoostAmount by remember { mutableStateOf(false) }
    var editingConfirmation by remember { mutableStateOf(false) }
    var editingPinTimeout by remember { mutableStateOf(false) }
    var pinTimeoutHours by remember { mutableStateOf(engine.pinTimeoutHours()) }
    val context = androidx.compose.ui.platform.LocalContext.current
    val biometricsAvailable = remember { BiometricUnlock.available(context) }
    var biometricOn by remember { mutableStateOf(secretStore.biometricEnrolled) }
    var confirmationMsat by remember { mutableStateOf(engine.paymentConfirmationMsat()) }
    var alias by remember { mutableStateOf(storage.value(Setting.ALIAS)?.takeIf { it.isNotEmpty() }) }
    var boostAmountMsat by remember { mutableStateOf(engine.boostAmountMsat()) }
    // `balanceMsat` only ever moves as a side effect of some other call's
    // `RunReturn` (`Engine.commitLocked`) — nothing here asks for it on
    // its own, so re-reading it whenever the connection state changes
    // (a fresh connect, a reconnect's catch-up) is the closest this
    // screen gets to "live" without its own poll.
    var balanceMsat by remember { mutableStateOf(engine.balanceMsat()) }
    LaunchedEffect(connection) { balanceMsat = engine.balanceMsat() }
    var photoUrl by remember { mutableStateOf(storage.value(Setting.PHOTO_URL)?.takeIf { it.isNotEmpty() }) }
    var uploadingPhoto by remember { mutableStateOf(false) }
    var photoProblem by remember { mutableStateOf<String?>(null) }
    var confirmingRemovePhoto by remember { mutableStateOf(false) }
    var photoMenu by remember { mutableStateOf(false) }
    var showingContact by remember { mutableStateOf(false) }
    // Choose, redraw as a small JPEG (iOS `ProfilePhoto.jpeg`), upload to the public route and
    // store the link; the photo changes only once all of that worked.
    val photoPicker = rememberLauncherForActivityResult(ActivityResultContracts.PickVisualMedia()) { uri ->
        if (uri == null) return@rememberLauncherForActivityResult
        uploadingPhoto = true
        photoProblem = null
        scope.launch {
            try {
                val jpeg = withContext(Dispatchers.IO) {
                    val size = runCatching { context.contentResolver.openAssetFileDescriptor(uri, "r")?.use { it.length } }.getOrNull()
                        ?.takeIf { it >= 0 }
                    ProfilePhoto.refusal(size)?.let { throw IllegalStateException(it) }
                    try {
                        prepareImageForSending(context, uri, ProfilePhoto.MAX_PIXELS, ProfilePhoto.JPEG_QUALITY)
                    } catch (e: OutOfMemoryError) {
                        throw IllegalStateException("That picture is too large.")
                    }
                } ?: throw IllegalStateException("That is not a picture.")
                engine.uploadPhoto(jpeg)
                photoUrl = storage.value(Setting.PHOTO_URL)?.takeIf { it.isNotEmpty() }
            } catch (e: Exception) {
                photoProblem = ProfilePhoto.message(e)
            } finally {
                uploadingPhoto = false
            }
        }
    }
    val hasAgent = remember { storage.contact(engine.agentPubkey) != null }

    // Read again each time You shows (it leaves composition while the words screen is open).
    val wordsChecked = remember { Account.wordsChecked(storage.value(Setting.WORDS_CONFIRMED)) }

    if (checkedNote) {
        LaunchedEffect(Unit) {
            delay(4_000)
            onCheckedNoteGone()
        }
        // Gone too when You leaves (another of its screens, or another tab), so it never shows twice.
        DisposableEffect(Unit) { onDispose { onCheckedNoteGone() } }
    }

    LazyColumn(Modifier.fillMaxSize().padding(horizontal = 16.dp)) {
        item {
            Text(
                stringResource(R.string.misc_you_title), style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold,
                color = Theme.colors.text, textAlign = TextAlign.Center,
                modifier = Modifier.fillMaxWidth().padding(top = 16.dp),
            )
        }
        if (checkedNote) item { CheckedNote() }
        item {
            val photoLabel = if (photoUrl == null) stringResource(R.string.misc_you_add_photo) else stringResource(R.string.misc_you_change_photo)
            Row(
                Modifier.fillMaxWidth().padding(top = 16.dp).clip(CardShape).background(Theme.colors.fieldFill)
                    .padding(horizontal = 16.dp, vertical = 14.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                // The photo's tap offers add/change/remove.
                Box {
                    Avatar(
                        name = alias ?: stringResource(R.string.misc_you_title), url = photoUrl,
                        size = 56.dp, hue = PersonHue.of(engine.accountKey), shape = AvatarShape.CIRCLE,
                        modifier = Modifier.clip(CircleShape).clickable(enabled = !uploadingPhoto, onClickLabel = photoLabel) { photoMenu = true },
                    )
                    if (uploadingPhoto) {
                        val uploading = stringResource(R.string.misc_you_uploading)
                        androidx.compose.material3.CircularProgressIndicator(
                            Modifier.size(56.dp).semantics { contentDescription = uploading }, color = Theme.colors.accent, strokeWidth = 2.dp,
                        )
                    }
                    DropdownMenu(expanded = photoMenu, onDismissRequest = { photoMenu = false }) {
                        DropdownMenuItem(
                            text = { Text(photoLabel) },
                            onClick = {
                                photoMenu = false
                                photoPicker.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly))
                            },
                        )
                        if (photoUrl != null) {
                            DropdownMenuItem(
                                text = { Text(stringResource(R.string.misc_you_remove_photo), color = Theme.colors.destructive) },
                                onClick = { photoMenu = false; confirmingRemovePhoto = true },
                            )
                        }
                    }
                }
                Spacer(Modifier.width(14.dp))
                Column(Modifier.weight(1f)) {
                    Text(
                        alias ?: stringResource(R.string.misc_you_set_name),
                        style = MaterialTheme.typography.titleLarge,
                        fontWeight = FontWeight.SemiBold,
                        color = if (alias != null) Theme.colors.text else Theme.colors.secondaryText,
                        maxLines = 1, overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.clickable(onClickLabel = stringResource(R.string.misc_you_edit_name)) { editingName = true },
                    )
                    Spacer(Modifier.height(2.dp))
                    // Never cut short: a long balance wraps rather than ellipsizes.
                    Text(
                        balanceMsat?.let { Sats.format(it) } ?: "–",
                        color = Theme.colors.secondaryText,
                        style = MaterialTheme.typography.bodyMedium.copy(fontFeatureSettings = "tnum"),
                    )
                }
                Spacer(Modifier.width(12.dp))
                IconButton(
                    onClick = { showingContact = true },
                    modifier = Modifier.size(44.dp).clip(CircleShape).background(Theme.colors.background),
                ) {
                    Icon(Icons.Filled.QrCode, contentDescription = stringResource(R.string.misc_you_show_contact_code), tint = Theme.colors.accent)
                }
            }
            photoProblem?.let {
                Text(
                    it, style = MaterialTheme.typography.bodySmall, color = Theme.colors.destructive,
                    modifier = Modifier.padding(start = 8.dp, top = 8.dp, end = 8.dp),
                )
            }
        }
        if (!wordsChecked) item { BackupNotice(onBackUp = onOpenWords) }
        item { Spacer(Modifier.height(28.dp)) }

        item { SectionHeader(stringResource(R.string.misc_you_security)) }
        item {
            Column(Modifier.fillMaxWidth().clip(CardShape).background(Theme.colors.fieldFill)) {
                // No "Backed up" once checked: the person holds the keys, Peel doesn't.
                AccountRow(
                    label = if (wordsChecked) stringResource(R.string.misc_you_recovery_words) else stringResource(R.string.misc_you_back_up_account),
                    value = if (wordsChecked) "" else stringResource(R.string.misc_you_not_backed_up),
                    valueColor = Theme.colors.attention,
                    onClick = onOpenWords, chevron = true,
                )
                AccountDivider()
                AccountRow(label = stringResource(R.string.misc_you_change_pin), onClick = onOpenChangePin, chevron = true)
                AccountDivider()
                AccountRow(label = stringResource(R.string.misc_you_ask_pin), value = PinTimeout.label(pinTimeoutHours), onClick = { editingPinTimeout = true })
                if (biometricsAvailable || biometricOn) {
                    AccountDivider()
                    val everyTime = pinTimeoutHours == 0
                    AccountRow(
                        label = stringResource(R.string.misc_you_biometric), value = if (biometricOn && !everyTime) stringResource(R.string.misc_you_on) else stringResource(R.string.misc_you_off),
                        onClick = {
                            if (everyTime) return@AccountRow
                            if (biometricOn) {
                                secretStore.setBiometricEnabled(false)
                                engine.setBiometricEnabled(false)
                                biometricOn = false
                            } else {
                                // Turning it on needs a successful check, not the PIN.
                                val host = context.findActivity() as? androidx.fragment.app.FragmentActivity
                                if (host != null) scope.launch {
                                    if (BiometricUnlock.check(host, context.str(R.string.misc_you_biometric_prompt))) {
                                        secretStore.setBiometricEnabled(true)
                                        engine.setBiometricEnabled(true)
                                        biometricOn = true
                                    }
                                }
                            }
                        },
                    )
                    Text(
                        if (everyTime) stringResource(R.string.misc_you_pin_every_time)
                        else stringResource(R.string.misc_you_biometric_note, BiometricUnlock.name()),
                        style = MaterialTheme.typography.bodySmall, color = Theme.colors.secondaryText,
                        modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
                    )
                }
            }
            Spacer(Modifier.height(24.dp))
        }

        item { SectionHeader(stringResource(R.string.misc_you_agent)) }
        item {
            Column(Modifier.fillMaxWidth().clip(CardShape).background(Theme.colors.fieldFill)) {
                Row(
                    Modifier.fillMaxWidth().heightIn(min = 64.dp).padding(horizontal = 16.dp, vertical = 12.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    PeelLogo(size = 32.dp)
                    Spacer(Modifier.width(12.dp))
                    Text("Peel", style = MaterialTheme.typography.bodyLarge, color = Theme.colors.text)
                    Spacer(Modifier.width(8.dp))
                    AgentTag()
                    Spacer(Modifier.weight(1f))
                    Text(
                        // This port has no agent-setup flow of its own (bridge,
                        // device request) — just whether the shared account
                        // already has the agent's chat as a contact, set up
                        // from wherever that flow does exist.
                        if (hasAgent) stringResource(R.string.misc_you_ready) else stringResource(R.string.misc_you_agent_setup),
                        color = Theme.colors.secondaryText, style = MaterialTheme.typography.bodyMedium,
                    )
                }
                AccountDivider()
                VoiceModeSection(appContext)
            }
            Spacer(Modifier.height(24.dp))
        }

        // Hive and Stadeum servers keep their own cards (pairing states, the box list and its notes); Connected apps
        // and Site location follow in one card.
        item { SectionHeader(stringResource(R.string.misc_you_apps)) }
        item { StadeumSection(Stadeum.model) }
        item { Spacer(Modifier.height(16.dp)) }
        item { BoxesSection(Boxes.model) }
        item {
            Column(Modifier.fillMaxWidth().clip(CardShape).background(Theme.colors.fieldFill)) {
                val walletVersion by storage.walletConnectionsVersion.collectAsState()
                AccountRow(
                    label = stringResource(R.string.misc_you_connected_apps), value = ConnectedAppRow.summary(remember(walletVersion) { storage.walletConnections().size }),
                    onClick = onOpenConnectedApps, chevron = true,
                )
                AccountDivider()
                val siteVersion by storage.siteLocationsVersion.collectAsState()
                AccountRow(
                    label = stringResource(R.string.misc_you_site_location), value = remember(siteVersion) { storage.siteLocations().size }.let { if (it == 0) stringResource(R.string.misc_none) else "$it" },
                    onClick = onOpenSiteLocation, chevron = true,
                )
            }
            Spacer(Modifier.height(24.dp))
        }

        item { SectionHeader(stringResource(R.string.misc_you_payments)) }
        item {
            Column(Modifier.fillMaxWidth().clip(CardShape).background(Theme.colors.fieldFill)) {
                AccountRow(
                    label = stringResource(R.string.misc_you_boost_amount), value = "${boostAmountMsat / 1000} sats",
                    onClick = { editingBoostAmount = true },
                )
                AccountDivider()
                AccountRow(
                    label = stringResource(R.string.misc_you_confirm_payments),
                    value = if (confirmationMsat == 0L) stringResource(R.string.misc_always) else stringResource(R.string.misc_you_over, Sats.format(confirmationMsat)),
                    onClick = { editingConfirmation = true },
                )
            }
            Spacer(Modifier.height(24.dp))
        }

        item { SectionHeader(stringResource(R.string.misc_you_media)) }
        item {
            Column(Modifier.fillMaxWidth().clip(CardShape).background(Theme.colors.fieldFill)) {
                var autoDownload by remember { mutableStateOf(engine.autoDownloadsMedia()) }
                Row(
                    Modifier.fillMaxWidth().heightIn(min = 56.dp).padding(horizontal = 16.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(stringResource(R.string.misc_you_auto_download), style = MaterialTheme.typography.bodyLarge, color = Theme.colors.text, modifier = Modifier.weight(1f))
                    Switch(checked = autoDownload, onCheckedChange = {
                        autoDownload = it
                        engine.setAutoDownloadsMedia(it)
                    })
                }
                Text(
                    stringResource(R.string.misc_you_auto_download_note),
                    style = MaterialTheme.typography.labelSmall,
                    color = Theme.colors.secondaryText,
                    modifier = Modifier.padding(start = 16.dp, end = 16.dp, bottom = 10.dp),
                )
                AccountDivider()
                var compressVideos by remember { mutableStateOf(engine.compressesVideos()) }
                Row(
                    Modifier.fillMaxWidth().heightIn(min = 56.dp).padding(horizontal = 16.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(stringResource(R.string.misc_you_compress_videos), style = MaterialTheme.typography.bodyLarge, color = Theme.colors.text, modifier = Modifier.weight(1f))
                    Switch(checked = compressVideos, onCheckedChange = {
                        compressVideos = it
                        engine.setCompressesVideos(it)
                    })
                }
                Text(
                    stringResource(R.string.misc_you_compress_videos_note),
                    style = MaterialTheme.typography.labelSmall,
                    color = Theme.colors.secondaryText,
                    modifier = Modifier.padding(start = 16.dp, end = 16.dp, bottom = 10.dp),
                )
            }
            Spacer(Modifier.height(24.dp))
        }

        item { SectionHeader(stringResource(R.string.misc_you_help)) }
        item {
            Column(Modifier.fillMaxWidth().clip(CardShape).background(Theme.colors.fieldFill)) {
                AccountRow(label = stringResource(R.string.misc_you_diagnostics), onClick = onOpenDiagnostics, chevron = true)
                AccountDivider()
                UpdateRow()
                AccountDivider()
                Row(
                    Modifier.fillMaxWidth().heightIn(min = 56.dp).padding(horizontal = 16.dp, vertical = 10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(stringResource(R.string.misc_you_server), style = MaterialTheme.typography.bodyLarge, color = Theme.colors.text)
                    Spacer(Modifier.width(16.dp))
                    Column(Modifier.weight(1f), horizontalAlignment = Alignment.End) {
                        Text(
                            engine.serverLabel() ?: stringResource(R.string.misc_none),
                            style = MaterialTheme.typography.bodyMedium, color = Theme.colors.secondaryText,
                            textAlign = TextAlign.End,
                        )
                        Text(
                            connectionLabel(connection),
                            style = MaterialTheme.typography.bodySmall, color = Theme.colors.secondaryText,
                            textAlign = TextAlign.End,
                        )
                    }
                }
            }
            Spacer(Modifier.height(24.dp))
        }

        item { SectionHeader("Debug") }
        item {
            Row(
                Modifier.fillMaxWidth().clip(CardShape).background(Theme.colors.fieldFill)
                    .clickable {
                        // Debug aid, kept visible like iOS's own: proves a
                        // crash reaches whatever reporter is eventually wired.
                        throw RuntimeException("Test crash")
                    }
                    .heightIn(min = 56.dp).padding(horizontal = 16.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text("Force test crash", style = MaterialTheme.typography.bodyLarge, color = Theme.colors.accent)
            }
            Spacer(Modifier.height(24.dp))
        }

        item {
            Box(
                Modifier.fillMaxWidth().clip(CardShape).background(Theme.colors.fieldFill)
                    .clickable { confirmingForget = true }
                    .heightIn(min = 64.dp),
                contentAlignment = Alignment.Center,
            ) {
                Text(
                    stringResource(R.string.misc_you_forget_account), fontSize = 18.sp, fontWeight = FontWeight.SemiBold,
                    color = Theme.colors.destructive,
                )
            }
            Spacer(Modifier.height(32.dp))
        }
    }

    if (showingContact) {
        ContactSheet(
            contactInfo = YouOptions.contactInfoToShare(storage.value(Setting.CONTACT_INFO)),
            name = alias, photoUrl = photoUrl, hue = PersonHue.of(engine.accountKey),
            onDismiss = { showingContact = false },
        )
    }

    if (confirmingRemovePhoto) {
        AlertDialog(
            onDismissRequest = { confirmingRemovePhoto = false },
            title = { Text(stringResource(R.string.misc_you_remove_photo_title)) },
            text = { Text(stringResource(R.string.misc_you_remove_photo_body)) },
            confirmButton = {
                TextButton(onClick = {
                    confirmingRemovePhoto = false
                    runCatching { engine.setPhotoUrl("") }
                        .onSuccess { photoUrl = null; photoProblem = null }
                        .onFailure { photoProblem = ProfilePhoto.message(it) }
                }) { Text(stringResource(R.string.misc_remove), color = Theme.colors.destructive) }
            },
            dismissButton = { TextButton(onClick = { confirmingRemovePhoto = false }) { Text(stringResource(R.string.common_cancel)) } },
        )
    }

    if (editingName) {
        var draft by remember { mutableStateOf(alias ?: "") }
        AlertDialog(
            onDismissRequest = { editingName = false },
            title = { Text(stringResource(R.string.misc_you_your_name)) },
            text = {
                BasicTextField(
                    value = draft,
                    onValueChange = { draft = it },
                    textStyle = MaterialTheme.typography.bodyLarge.copy(color = Theme.colors.text),
                    cursorBrush = androidx.compose.ui.graphics.SolidColor(Theme.colors.accent),
                    modifier = Modifier.fillMaxWidth(),
                )
            },
            confirmButton = {
                TextButton(onClick = {
                    val trimmed = draft.trim()
                    if (trimmed.isNotEmpty()) {
                        storage.apply(Storage.Commit(settings = mapOf(Setting.ALIAS to trimmed)))
                        alias = trimmed
                    }
                    editingName = false
                }) { Text(stringResource(R.string.misc_save)) }
            },
            dismissButton = { TextButton(onClick = { editingName = false }) { Text(stringResource(R.string.common_cancel)) } },
        )
    }

    if (editingBoostAmount) {
        var draft by remember { mutableStateOf((boostAmountMsat / 1000).toString()) }
        var error by remember { mutableStateOf<String?>(null) }
        // The amount typed that the person has already been told is over the
        // confirmation limit: saving it again is the confirmation (a payment
        // over the threshold takes a second tap, PeelCore's `setBoostAmount`).
        var askedFor by remember { mutableStateOf<Long?>(null) }
        AlertDialog(
            onDismissRequest = { editingBoostAmount = false },
            title = { Text(stringResource(R.string.misc_you_boost_amount)) },
            text = {
                Column {
                    Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                        for (preset in listOf(10L, 50L, 100L, 500L, 1_000L)) {
                            TextButton(
                                onClick = { draft = preset.toString(); askedFor = null; error = null },
                                modifier = Modifier.weight(1f),
                                contentPadding = PaddingValues(0.dp),
                            ) {
                                Text("$preset", maxLines = 1, softWrap = false, textAlign = TextAlign.Center)
                            }
                        }
                    }
                    Spacer(Modifier.height(8.dp))
                    Row(modifier = Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                        BasicTextField(
                            value = draft,
                            onValueChange = { draft = it.filter(Char::isDigit) },
                            textStyle = MaterialTheme.typography.bodyLarge.copy(color = Theme.colors.text),
                            cursorBrush = androidx.compose.ui.graphics.SolidColor(Theme.colors.accent),
                            modifier = Modifier.weight(1f),
                        )
                        Text(" sats", style = MaterialTheme.typography.bodyLarge, color = Theme.colors.secondaryText)
                    }
                    error?.let {
                        Spacer(Modifier.height(4.dp))
                        Text(it, style = MaterialTheme.typography.bodySmall, color = Theme.colors.destructive)
                    }
                }
            },
            confirmButton = {
                TextButton(onClick = {
                    val sats = draft.toLongOrNull()
                    if (sats == null || sats <= 0) {
                        error = context.str(R.string.misc_you_boost_error_whole)
                    } else if (PaymentRules.needsConfirmation(sats * 1000, askedFor, confirmationMsat)) {
                        askedFor = sats * 1000
                        error = context.str(R.string.misc_you_boost_error_limit, Sats.format(sats * 1000))
                    } else {
                        boostAmountMsat = sats * 1000
                        editingBoostAmount = false
                        scope.launch {
                            withContext(Dispatchers.Default) { engine.setBoostAmount(sats) }
                        }
                    }
                }) { Text(stringResource(R.string.misc_save)) }
            },
            dismissButton = { TextButton(onClick = { editingBoostAmount = false }) { Text(stringResource(R.string.common_cancel)) } },
        )
    }

    if (editingPinTimeout) {
        AlertDialog(
            onDismissRequest = { editingPinTimeout = false },
            title = { Text(stringResource(R.string.misc_you_ask_pin)) },
            text = {
                Column {
                    Text(
                        stringResource(R.string.misc_you_pin_timeout_body),
                        style = MaterialTheme.typography.bodyMedium,
                    )
                    (PinTimeout.OPTIONS + PinTimeout.NEVER).forEach { hours ->
                        TextButton(onClick = {
                            engine.setPinTimeout(hours)
                            secretStore.remembered?.timeoutChanged(hours)
                            pinTimeoutHours = hours
                            editingPinTimeout = false
                        }) { Text(PinTimeout.label(hours) + if (hours == pinTimeoutHours) "  ✓" else "") }
                    }
                }
            },
            confirmButton = {},
            dismissButton = { TextButton(onClick = { editingPinTimeout = false }) { Text(stringResource(R.string.common_cancel)) } },
        )
    }

    if (editingConfirmation) {
        val choices = listOf(0L, 100L, 1_000L, 10_000L).map { it * 1000 }.let { if (confirmationMsat in it) it else it + confirmationMsat }
        AlertDialog(
            onDismissRequest = { editingConfirmation = false },
            title = { Text(stringResource(R.string.misc_you_confirm_payments)) },
            text = {
                Column {
                    Text(
                        stringResource(R.string.misc_you_confirm_body),
                        style = MaterialTheme.typography.bodySmall, color = Theme.colors.secondaryText,
                    )
                    for (msat in choices) {
                        TextButton(onClick = {
                            engine.setPaymentConfirmation(msat)
                            confirmationMsat = msat
                            editingConfirmation = false
                        }) {
                            Text(
                                (if (msat == 0L) stringResource(R.string.misc_always) else stringResource(R.string.misc_you_over, Sats.format(msat))) + if (msat == confirmationMsat) "  ✓" else "",
                                color = Theme.colors.text,
                            )
                        }
                    }
                }
            },
            confirmButton = {},
            dismissButton = { TextButton(onClick = { editingConfirmation = false }) { Text(stringResource(R.string.common_cancel)) } },
        )
    }

    if (confirmingForget) {
        AlertDialog(
            onDismissRequest = { confirmingForget = false },
            title = { Text(stringResource(R.string.misc_you_forget_title)) },
            text = {
                Text(
                    stringResource(R.string.misc_you_forget_body),
                )
            },
            confirmButton = {
                TextButton(onClick = {
                    confirmingForget = false
                    scope.launch {
                        // Best effort, before cancel and any wipe (no engine exists after):
                        // drop this install's token on the server. Offline, a failure or a
                        // timeout is only logged and never blocks the forget.
                        val unregistered = runCatching {
                            kotlinx.coroutines.withTimeoutOrNull(3_000) { engine.unregisterPushToken() }
                        }.getOrNull()
                        if (unregistered != true) android.util.Log.d("YouScreen", "server push unregister skipped or failed")
                        engine.cancel()
                        // The Stadeum pairing goes with the account, and so do the boxes linked to its key (docs/phases/45-box-link.md).
                        Stadeum.model.disconnect()
                        Boxes.model.forgetAll()
                        // The public sites' kept sign-ins too (docs/phases/42-page-host-logs.md), on the main thread.
                        com.sphinx.peel.ui.apps.forgetKeptWebData()
                        // Both stores, not just the mnemonic: otherwise the
                        // next account made on this device would start from
                        // this one's coreState (Storage.kt, `deleteAccount`).
                        withContext(Dispatchers.Default) {
                            storage.deleteAccount()
                            // The pairing and the boxes' links are files of their own: removed here too, whether or not the
                            // models above had their stores open (forgetting clears everything, as on iOS; a restore pairs again).
                            runCatching { com.sphinx.peel.account.KeystoreHiveStore(appContext).delete() }
                            runCatching { com.sphinx.peel.account.KeystoreBoxStore(appContext).delete() }
                            // Talk to Jamie's saved conversations are this account's.
                            runCatching { java.io.File(appContext.filesDir, "talk_history").deleteRecursively() }
                            com.sphinx.peel.push.PushNameStore.forContext(appContext).clear()
                            com.sphinx.peel.push.PushRegistrar.accountForgotten(appContext)
                            secretStore.deleteMnemonic()
                        }
                        onForgotten()
                    }
                }) { Text(stringResource(R.string.misc_you_forget_it), color = Theme.colors.destructive) }
            },
            dismissButton = { TextButton(onClick = { confirmingForget = false }) { Text(stringResource(R.string.common_cancel)) } },
        )
    }
}

@Composable
private fun connectionLabel(connection: ConnectionState): String = when (connection) {
    ConnectionState.Idle -> stringResource(R.string.misc_you_conn_idle)
    ConnectionState.Connecting -> stringResource(R.string.misc_you_conn_connecting)
    ConnectionState.Connected -> stringResource(R.string.misc_you_conn_connected)
    is ConnectionState.Offline -> stringResource(R.string.misc_you_conn_offline, connection.retryInSeconds)
    is ConnectionState.Failed -> connection.message
}


@Composable
private fun SectionHeader(title: String) {
    Text(
        title, fontSize = 14.sp, fontWeight = FontWeight.SemiBold,
        color = Theme.colors.secondaryText, modifier = Modifier.padding(start = 8.dp, bottom = 10.dp),
    )
}

/// "Check for updates" (docs/phases/53-in-app-updates.md): the installed version, then the result of a tap. The update prompt
/// itself is `UpdateHost`'s; an available version opens it again from here.
@Composable
private fun UpdateRow() {
    val controller = com.sphinx.peel.update.Updates.get(androidx.compose.ui.platform.LocalContext.current)
    val state by controller.state.collectAsState()
    AccountRow(
        label = "Check for updates",
        value = com.sphinx.peel.update.UpdateText.rowValue(state, com.sphinx.peel.BuildConfig.VERSION_NAME),
        onClick = { if (state is com.sphinx.peel.update.UpdateState.Available) controller.showPrompt() else controller.checkNow() },
    )
    com.sphinx.peel.update.UpdateText.rowDetail(state)?.let {
        Text(it, style = MaterialTheme.typography.labelSmall, color = Theme.colors.secondaryText,
            modifier = Modifier.padding(start = 16.dp, end = 16.dp, bottom = 10.dp))
    }
}

@Composable
private fun AccountRow(
    label: String,
    value: String = "",
    onClick: (() -> Unit)? = null,
    chevron: Boolean = false,
    upDown: Boolean = false,
    valueColor: Color? = null,
) {
    Row(
        Modifier.fillMaxWidth()
            .then(if (onClick != null) Modifier.clickable(onClick = onClick) else Modifier)
            .heightIn(min = 56.dp).padding(horizontal = 16.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(label, style = MaterialTheme.typography.bodyLarge, color = Theme.colors.text, modifier = Modifier.weight(1f))
        if (value.isNotEmpty()) {
            Text(
                value, style = MaterialTheme.typography.bodyMedium, color = valueColor ?: Theme.colors.secondaryText,
                textAlign = TextAlign.End,
            )
        }
        if (upDown) {
            Icon(
                Icons.Filled.UnfoldMore, contentDescription = null,
                tint = Theme.colors.secondaryText, modifier = Modifier.padding(start = 4.dp),
            )
        }
        if (chevron) {
            Icon(
                Icons.AutoMirrored.Filled.KeyboardArrowRight, contentDescription = null,
                tint = Theme.colors.secondaryText, modifier = Modifier.padding(start = 4.dp),
            )
        }
    }
}

@Composable
private fun AccountDivider() {
    // Inset, not full-bleed, like iOS's own list separators.
    HorizontalDivider(Modifier.padding(horizontal = 16.dp), color = Theme.colors.divider, thickness = 1.dp)
}

@Composable
internal fun BackButton(onBack: () -> Unit) {
    Box(
        Modifier.size(44.dp).clip(CircleShape).border(1.dp, Theme.colors.inputBorder, CircleShape)
            .clickable(onClick = onBack),
        contentAlignment = Alignment.Center,
    ) {
        Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = stringResource(R.string.common_back), tint = Theme.colors.text)
    }
}

@Composable
internal fun BackButtonRow(onBack: () -> Unit, trailing: @Composable () -> Unit = {}) {
    Row(Modifier.fillMaxWidth().padding(top = 12.dp), verticalAlignment = Alignment.CenterVertically) {
        BackButton(onBack)
        Spacer(Modifier.weight(1f))
        trailing()
    }
}

/// Back button, then a large bold left-aligned title and a muted subtitle.
@Composable
private fun RouteHeader(title: String, subtitle: String?, onBack: () -> Unit) {
    Column(Modifier.fillMaxWidth()) {
        BackButtonRow(onBack)
        Spacer(Modifier.height(24.dp))
        Text(title, fontSize = 32.sp, fontWeight = FontWeight.Bold, color = Theme.colors.text)
        if (subtitle != null) {
            Spacer(Modifier.height(8.dp))
            Text(subtitle, style = MaterialTheme.typography.bodyLarge, color = Theme.colors.secondaryText)
        }
    }
}

/// A full-width pill button. `border` for the outlined variants.
@Composable
private fun PillButton(
    text: String,
    onClick: () -> Unit,
    container: Color,
    content: Color,
    modifier: Modifier = Modifier.fillMaxWidth(),
    border: Color? = null,
    enabled: Boolean = true,
) {
    Box(
        modifier.heightIn(min = 52.dp).clip(CircleShape).background(container)
            .then(if (border != null) Modifier.border(1.dp, border, CircleShape) else Modifier)
            .clickable(enabled = enabled, onClick = onClick),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            text, fontSize = 17.sp, fontWeight = FontWeight.SemiBold,
            color = content.copy(alpha = if (enabled) 1f else 0.5f),
            modifier = Modifier.padding(horizontal = 20.dp, vertical = 14.dp),
        )
    }
}

/// Old PIN, new PIN, the new one again, on the keypad — PeelCore's own
/// `ChangePIN`: a wrong *old* PIN is only ever discovered at the very end
/// (`SecretStore.changePin` tries to open the sealed words with it first),
/// matching that screen's own shape rather than checking it a step early.
private enum class ChangePinStep { OLD, NEW, CONFIRM }

@Composable
private fun ChangePinScreen(secretStore: SecretStore, onBack: () -> Unit) {
    SecureWindow()
    var step by remember { mutableStateOf(ChangePinStep.OLD) }
    var old by remember { mutableStateOf("") }
    var new by remember { mutableStateOf("") }
    var confirmation by remember { mutableStateOf("") }
    var working by remember { mutableStateOf(false) }
    var note by remember { mutableStateOf<String?>(null) }
    val scope = rememberCoroutineScope()

    val strCtx = androidx.compose.ui.platform.LocalContext.current
    fun reset(to: ChangePinStep, message: String?) {
        if (to == ChangePinStep.OLD) old = ""
        new = ""
        confirmation = ""
        note = message
        step = to
    }

    Column(Modifier.fillMaxSize().padding(horizontal = 20.dp)) {
        BackButtonRow(onBack)
        when (step) {
            ChangePinStep.OLD -> PinPrompt(
                title = stringResource(R.string.misc_you_pin_old), detail = note, pin = old,
                onPinChange = { old = it }, onComplete = { note = null; step = ChangePinStep.NEW },
                modifier = Modifier.fillMaxWidth().padding(top = 24.dp),
            )
            ChangePinStep.NEW -> PinPrompt(
                title = stringResource(R.string.misc_you_pin_new), detail = note, pin = new,
                onPinChange = { new = it }, onComplete = { note = null; step = ChangePinStep.CONFIRM },
                modifier = Modifier.fillMaxWidth().padding(top = 24.dp),
            )
            ChangePinStep.CONFIRM -> PinPrompt(
                title = stringResource(R.string.misc_you_pin_again), detail = note, pin = confirmation, working = working,
                onPinChange = { confirmation = it },
                modifier = Modifier.fillMaxWidth().padding(top = 24.dp),
                onComplete = {
                    if (confirmation != new) {
                        reset(ChangePinStep.NEW, strCtx.str(R.string.misc_you_pin_mismatch))
                        return@PinPrompt
                    }
                    working = true
                    scope.launch {
                        try {
                            withContext(Dispatchers.Default) { secretStore.changePin(old, new) }
                            onBack()
                        } catch (e: SecretStoreFailure.WrongPin) {
                            reset(ChangePinStep.OLD, strCtx.str(R.string.misc_you_wrong_pin))
                        } catch (e: Exception) {
                            reset(ChangePinStep.NEW, strCtx.str(R.string.misc_you_pin_change_failed_again, e.message ?: strCtx.str(R.string.misc_you_pin_change_failed)))
                        }
                        working = false
                    }
                },
            )
        }
    }
}

private enum class WordsStage { INTRO, PIN, WORDS, CHECK }

/// The words screen (iOS `WordsScreen`, without Face ID). Not checked yet (signup never shows the
/// words), "Back up account": what they are and how to keep them, then "Back up now": the PIN, the
/// words masked behind "Reveal", hidden again after 30 s (counted down on screen) or when this
/// screen/app leaves the foreground, then "I've written them down" and three of them typed back,
/// which sets `WORDS_CONFIRMED`, takes away You's card and the tab's badge, and calls [onChecked]
/// (You closes this screen and shows its one-time note). Checked, "Recovery words": three
/// reminders, then "Show words" behind the PIN.
@Composable
private fun TwelveWordsScreen(secretStore: SecretStore, storage: Storage, onBack: () -> Unit, onChecked: () -> Unit) {
    val strCtx = androidx.compose.ui.platform.LocalContext.current
    val host = strCtx.findActivity() as? androidx.fragment.app.FragmentActivity
    val shownForSeconds = 30
    var stage by remember { mutableStateOf(WordsStage.INTRO) }
    var pin by remember { mutableStateOf("") }
    var problem by remember { mutableStateOf<String?>(null) }
    var working by remember { mutableStateOf(false) }
    var words by remember { mutableStateOf<List<String>>(emptyList()) }
    var visible by remember { mutableStateOf(false) }
    var revealedAt by remember { mutableStateOf(0L) }
    var remaining by remember { mutableStateOf(shownForSeconds) }
    val checked = remember { Account.wordsChecked(storage.value(Setting.WORDS_CONFIRMED)) }
    // "Back up now": the words shown lead to the check.
    var backingUp by remember { mutableStateOf(false) }
    // Three words asked back from paper, after "I've written them down".
    var checking by remember { mutableStateOf(false) }
    var check by remember { mutableStateOf(WordCheck()) }
    val scope = rememberCoroutineScope()
    SecureWindow()

    // A check that ends (passed, or left) goes back to the intro; shown words go back to the PIN.
    fun hide() {
        words = emptyList()
        visible = false
        pin = ""
        problem = null
        revealedAt = 0L
        check = WordCheck()
        stage = if (checking) WordsStage.INTRO else WordsStage.PIN
        checking = false
    }

    fun start(backUp: Boolean) {
        backingUp = backUp
        checking = false
        pin = ""
        problem = null
        stage = WordsStage.PIN
    }

    // From the shown words to typing three back; the words stay in memory, out of sight, and the timer stops.
    fun startCheck() {
        visible = false
        check = WordCheck()
        problem = null
        revealedAt = 0L
        checking = true
        stage = WordsStage.CHECK
    }

    fun showWordsAgain() {
        checking = false
        problem = null
        stage = WordsStage.WORDS
        revealedAt = System.currentTimeMillis()
    }

    fun confirm() {
        if (!check.isFilled) return
        val wrong = Account.wrongPlaces(check.byPosition, words)
        if (wrong.isEmpty()) {
            storage.apply(Storage.Commit(settings = mapOf(Setting.WORDS_CONFIRMED to "1")))
            hide()
            onChecked()
        } else {
            problem = Account.wrongPlacesProblem(wrong)
            check = WordCheck()
        }
    }

    // Leaving the screen, or the app leaving the foreground, both hide the
    // words the same way letting the 30-second timer run out does —
    // PeelCore's own `onDisappear`/`scenePhase` guard, not just a timer.
    val lifecycleOwner = LocalLifecycleOwner.current
    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_STOP) hide()
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose {
            lifecycleOwner.lifecycle.removeObserver(observer)
            hide()
        }
    }

    LaunchedEffect(revealedAt) {
        if (revealedAt == 0L) return@LaunchedEffect
        remaining = shownForSeconds
        while (remaining > 0) {
            delay(1000)
            remaining -= 1
        }
        hide()
    }

    Column(Modifier.fillMaxSize().padding(horizontal = 16.dp)) {
        when (stage) {
            WordsStage.INTRO -> {
                RouteHeader(
                    if (checked) stringResource(R.string.misc_you_recovery_words) else stringResource(R.string.misc_you_back_up_account),
                    if (checked) stringResource(R.string.misc_you_recovery_intro) else stringResource(R.string.misc_you_backup_intro),
                    onBack,
                )
                Column(Modifier.weight(1f).verticalScroll(rememberScrollState()).padding(top = if (checked) 32.dp else 20.dp)) {
                    BackupSteps(if (checked) RecoveryStepTexts else BackupStepTexts)
                }
                Spacer(Modifier.height(12.dp))
                if (checked) {
                    PillButton(
                        stringResource(R.string.misc_you_show_words), onClick = { start(backUp = false) },
                        container = Theme.colors.accent.copy(alpha = 0.25f), content = Theme.colors.text,
                    )
                    Spacer(Modifier.height(8.dp))
                    Text(
                        stringResource(R.string.misc_you_asks_pin_first), style = MaterialTheme.typography.bodySmall,
                        color = Theme.colors.secondaryText, textAlign = TextAlign.Center, modifier = Modifier.fillMaxWidth(),
                    )
                } else {
                    PillButton(
                        stringResource(R.string.misc_you_back_up_now), onClick = { start(backUp = true) },
                        container = Theme.colors.accent, content = Theme.colors.buttonText,
                    )
                }
                Spacer(Modifier.height(24.dp))
            }
            WordsStage.PIN -> {
                BackButtonRow(onBack = { hide(); stage = WordsStage.INTRO }) {
                    PillButton(
                        stringResource(R.string.common_cancel), onClick = { hide(); stage = WordsStage.INTRO },
                        container = Color.Transparent, content = Theme.colors.accent,
                        modifier = Modifier, border = Theme.colors.inputBorder,
                    )
                }
                PinPrompt(
                    title = stringResource(R.string.misc_you_enter_pin),
                    detail = problem ?: stringResource(R.string.misc_you_pin_to_show),
                    pin = pin, onPinChange = { pin = it }, working = working,
                    onComplete = {
                        working = true
                        scope.launch {
                            try {
                                words = withContext(Dispatchers.Default) {
                                    val chars = secretStore.loadMnemonicChars(pin)
                                    try { Account.wordsIn(String(chars)) } finally { chars.fill('\u0000') }
                                }
                                visible = false
                                problem = null
                                stage = WordsStage.WORDS
                                revealedAt = System.currentTimeMillis()
                            } catch (e: SecretStoreFailure.LockedOut) {
                                problem = strCtx.str(R.string.misc_you_too_many_pins, LockoutPolicy.describe(e.remainingMs))
                                pin = ""
                            } catch (e: SecretStoreFailure.WrongPin) {
                                problem = strCtx.str(R.string.misc_you_wrong_pin)
                                pin = ""
                            } catch (e: Exception) {
                                problem = e.message ?: strCtx.str(R.string.misc_you_could_not_open)
                                pin = ""
                            }
                            working = false
                        }
                    },
                    modifier = Modifier.fillMaxWidth().weight(1f).padding(top = 40.dp),
                )
            }
            WordsStage.CHECK -> {
                RouteHeader(stringResource(R.string.misc_you_check_written), stringResource(R.string.misc_you_check_three), onBack = { hide() })
                Spacer(Modifier.height(20.dp))
                Column(Modifier.weight(1f).verticalScroll(rememberScrollState())) {
                    WordCheckBoxes(check = check, onSubmit = ::confirm)
                    problem?.let {
                        Text(
                            it, color = Theme.colors.destructive, style = MaterialTheme.typography.bodyMedium,
                            modifier = Modifier.padding(top = 12.dp),
                        )
                    }
                }
                Spacer(Modifier.height(12.dp))
                PillButton(
                    stringResource(R.string.misc_you_check), onClick = ::confirm, enabled = check.isFilled,
                    container = Theme.colors.accent, content = Theme.colors.buttonText,
                )
                Spacer(Modifier.height(10.dp))
                PillButton(
                    stringResource(R.string.misc_you_show_again), onClick = ::showWordsAgain,
                    container = Theme.colors.accent.copy(alpha = 0.25f), content = Theme.colors.text,
                )
                Spacer(Modifier.height(24.dp))
            }
            WordsStage.WORDS -> {
                RouteHeader(
                    stringResource(R.string.misc_you_your_twelve),
                    stringResource(R.string.misc_you_words_warning),
                    onBack = { hide(); stage = WordsStage.INTRO },
                )
                Spacer(Modifier.height(20.dp))
                Column(Modifier.weight(1f).verticalScroll(rememberScrollState())) {
                    words.chunked(2).forEachIndexed { rowIndex, pair ->
                        Row(Modifier.fillMaxWidth().padding(bottom = 10.dp), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                            pair.forEachIndexed { col, word ->
                                Row(
                                    Modifier.weight(1f).clip(RoundedCornerShape(16.dp))
                                        .border(1.dp, Theme.colors.inputBorder, RoundedCornerShape(16.dp))
                                        .padding(horizontal = 14.dp, vertical = 14.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                ) {
                                    Text(
                                        "${rowIndex * 2 + col + 1}", color = Theme.colors.secondaryText,
                                        style = MaterialTheme.typography.bodyMedium, modifier = Modifier.width(28.dp),
                                    )
                                    Text(
                                        if (visible) word else "••••••",
                                        color = if (visible) Theme.colors.text else Theme.colors.secondaryText,
                                        style = MaterialTheme.typography.bodyLarge,
                                    )
                                }
                            }
                        }
                    }
                    Text(
                        stringResource(R.string.misc_you_hides_in, remaining), style = MaterialTheme.typography.bodySmall,
                        color = Theme.colors.secondaryText, textAlign = TextAlign.Center,
                        modifier = Modifier.fillMaxWidth().padding(top = 6.dp),
                    )
                }
                Spacer(Modifier.height(12.dp))
                if (backingUp) {
                    PillButton(
                        stringResource(R.string.misc_you_written_down), onClick = ::startCheck,
                        container = Theme.colors.accent, content = Theme.colors.buttonText,
                    )
                    Spacer(Modifier.height(10.dp))
                    PillButton(
                        stringResource(R.string.misc_you_reveal), onClick = { visible = true }, enabled = !visible,
                        container = Theme.colors.accent.copy(alpha = 0.25f), content = Theme.colors.text,
                    )
                } else {
                    PillButton(
                        stringResource(R.string.misc_you_reveal), onClick = { visible = true },
                        container = Theme.colors.accent, content = Theme.colors.buttonText,
                    )
                    Spacer(Modifier.height(10.dp))
                    PillButton(
                        stringResource(R.string.misc_you_hide), onClick = { hide() },
                        container = Theme.colors.accent.copy(alpha = 0.25f), content = Theme.colors.text,
                    )
                }
                Spacer(Modifier.height(24.dp))
            }
        }
    }
}

/// You › Agent › Voice Mode (docs/phases/55-voice-mode.md): the setting, which interaction mode, and subtitles
/// once a speech-out mode is picked. Rows only: they sit in the Agent card under Peel.
@Composable
private fun VoiceModeSection(context: android.content.Context) {
    val voicePrefs = remember { com.sphinx.peel.engine.VoiceModePrefs.of(context) }
    var voiceMode by remember { mutableStateOf(voicePrefs.enabled) }
    var interaction by remember { mutableStateOf(voicePrefs.interaction) }
    var subtitles by remember { mutableStateOf(voicePrefs.subtitles) }
    var pickingInteraction by remember { mutableStateOf(false) }

    Column(Modifier.fillMaxWidth()) {
        Row(
            Modifier.fillMaxWidth().heightIn(min = 56.dp).padding(horizontal = 16.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(stringResource(R.string.voice_setting), style = MaterialTheme.typography.bodyLarge, color = Theme.colors.text, modifier = Modifier.weight(1f))
            Switch(checked = voiceMode, onCheckedChange = { voiceMode = it; voicePrefs.enabled = it })
        }
        Text(
            stringResource(R.string.voice_setting_note),
            style = MaterialTheme.typography.labelSmall,
            color = Theme.colors.secondaryText,
            modifier = Modifier.padding(start = 16.dp, end = 16.dp, bottom = 10.dp),
        )
        AccountRow(
            label = stringResource(R.string.voice_interaction_label), value = stringResource(interaction.labelRes()),
            onClick = { pickingInteraction = true },
        )
        androidx.compose.material3.DropdownMenu(expanded = pickingInteraction, onDismissRequest = { pickingInteraction = false }) {
            for (mode in com.sphinx.peel.engine.VoiceModeInteraction.entries) {
                androidx.compose.material3.DropdownMenuItem(
                    text = { Text(stringResource(mode.labelRes())) },
                    onClick = { interaction = mode; voicePrefs.interaction = mode; pickingInteraction = false },
                )
            }
        }
        if (interaction.speaksReply) {
            Row(
                Modifier.fillMaxWidth().heightIn(min = 56.dp).padding(horizontal = 16.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column(Modifier.weight(1f)) {
                    Text(stringResource(R.string.voice_subtitles), style = MaterialTheme.typography.bodyLarge, color = Theme.colors.text)
                    Text(stringResource(R.string.voice_subtitles_note), style = MaterialTheme.typography.labelSmall, color = Theme.colors.secondaryText)
                }
                Switch(checked = subtitles, onCheckedChange = { subtitles = it; voicePrefs.subtitles = it })
            }
        }
        // Continuous listening's auto-send (docs/phases/55-voice-mode.md, "Silence timeout"), off by default --
        // "peel send" is the way to send; a pause can cut a driver off mid-thought, as the note below says.
        var autoSend by remember { mutableStateOf(voicePrefs.autoSend) }
        var autoSendSeconds by remember { mutableStateOf(voicePrefs.autoSendSeconds) }
        Row(
            Modifier.fillMaxWidth().heightIn(min = 56.dp).padding(horizontal = 16.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(stringResource(R.string.voice_auto_send), style = MaterialTheme.typography.bodyLarge, color = Theme.colors.text, modifier = Modifier.weight(1f))
            Switch(checked = autoSend, onCheckedChange = { autoSend = it; voicePrefs.autoSend = it })
        }
        if (autoSend) {
            Row(
                Modifier.fillMaxWidth().heightIn(min = 44.dp).padding(horizontal = 16.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    context.str(R.string.voice_auto_send_seconds, autoSendSeconds.toInt()),
                    style = MaterialTheme.typography.bodyMedium, color = Theme.colors.secondaryText, modifier = Modifier.weight(1f),
                )
                IconButton(onClick = {
                    autoSendSeconds = (autoSendSeconds - 1).coerceIn(com.sphinx.peel.engine.VoiceAutoSend.RANGE)
                    voicePrefs.autoSendSeconds = autoSendSeconds
                }) { Text("–", style = MaterialTheme.typography.titleMedium, color = Theme.colors.text) }
                IconButton(onClick = {
                    autoSendSeconds = (autoSendSeconds + 1).coerceIn(com.sphinx.peel.engine.VoiceAutoSend.RANGE)
                    voicePrefs.autoSendSeconds = autoSendSeconds
                }) { Text("+", style = MaterialTheme.typography.titleMedium, color = Theme.colors.text) }
            }
        }
        Text(
            stringResource(R.string.voice_auto_send_note),
            style = MaterialTheme.typography.labelSmall,
            color = Theme.colors.secondaryText,
            modifier = Modifier.padding(start = 16.dp, end = 16.dp, bottom = 10.dp),
        )
    }
}

/// You › Apps › Hive (iOS `StadeumSection`): Connect Hive (a code to approve
/// there, its page opened in the browser), each workspace paired, Connect
/// again once Hive no longer knows this phone, and Disconnect.
@Composable
private fun StadeumSection(model: StadeumModel) {
    val context = androidx.compose.ui.platform.LocalContext.current
    val status = model.status
    val link = model.link
    val problem = model.problem
    val refreshScope = rememberCoroutineScope()
    fun connect() = model.connect(android.os.Build.MODEL?.takeIf { it.isNotBlank() } ?: "Android")
    fun open(url: String) {
        runCatching {
            context.startActivity(android.content.Intent(android.content.Intent.ACTION_VIEW, android.net.Uri.parse(url)).addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK))
        }
    }
    // The approval page opens by itself once a code is ready; Open Hive opens it again.
    val pairing = (status as? StadeumModel.Status.Pairing)?.pairing
    LaunchedEffect(pairing?.userCode) { pairing?.let { open(it.verificationUriComplete) } }

    Column(Modifier.fillMaxWidth().clip(CardShape).background(Theme.colors.fieldFill)) {
        // Its name, now that the section header above is Apps.
        AccountRow(label = "Hive")
        AccountDivider()
        when (status) {
            StadeumModel.Status.Off -> {
                StadeumNote(stringResource(R.string.misc_you_stadeum_intro))
                if (model.reconnectHint) {
                    StadeumNote(stringResource(R.string.misc_you_stadeum_lost), Theme.colors.attention)
                }
                AccountDivider()
                StadeumButton(stringResource(R.string.misc_you_stadeum_connect), Theme.colors.accent, ::connect)
            }
            is StadeumModel.Status.Pairing -> {
                StadeumNote(stringResource(R.string.misc_you_stadeum_approve))
                Text(
                    status.pairing.userCode, fontSize = 28.sp, fontWeight = FontWeight.SemiBold,
                    fontFamily = androidx.compose.ui.text.font.FontFamily.Monospace, color = Theme.colors.text,
                    modifier = Modifier.padding(horizontal = 16.dp, vertical = 4.dp),
                )
                AccountDivider()
                StadeumButton(stringResource(R.string.misc_you_stadeum_open), Theme.colors.accent) { open(status.pairing.verificationUriComplete) }
                AccountDivider()
                StadeumButton(stringResource(R.string.common_cancel), Theme.colors.secondaryText) { model.cancelPairing() }
            }
            StadeumModel.Status.Connected, StadeumModel.Status.NeedsPairing -> {
                if (status == StadeumModel.Status.NeedsPairing) {
                    StadeumNote(stringResource(R.string.misc_you_stadeum_unknown), Theme.colors.attention)
                    StadeumButton(stringResource(R.string.misc_you_connect_again), Theme.colors.accent, ::connect)
                    AccountDivider()
                }
                link?.peers?.forEach { peer ->
                    AccountRow(label = peer.name, value = "@" + peer.id)
                    AccountDivider()
                }
                link?.errors?.forEach { error ->
                    AccountRow(label = error.name, value = error.reason)
                    AccountDivider()
                }
                if (model.identified && status == StadeumModel.Status.Connected) {
                    StadeumNote(Stadeum.IDENTIFIED_LINE)
                    AccountDivider()
                }
                if (status == StadeumModel.Status.Connected) {
                    StadeumButton(stringResource(R.string.misc_you_stadeum_refresh), Theme.colors.accent) {
                        refreshScope.launch { model.refreshNow() }
                    }
                    AccountDivider()
                }
                StadeumButton(stringResource(R.string.misc_you_disconnect), Theme.colors.destructive) { model.disconnect() }
            }
        }
    }
    if (problem != null) {
        Text(
            problem, style = MaterialTheme.typography.bodyMedium, color = Theme.colors.attention,
            modifier = Modifier.padding(start = 8.dp, top = 8.dp, end = 8.dp),
        )
    }
}

/// You › Stadeum servers (iOS `BoxesSection`, docs/phases/45-box-link.md): the strut boxes this account is linked to, each as its member. A tap
/// opens the box's own strut UI as them, where its apps are ([BoxesModel.page]); a long press offers Forget. Shown once there is
/// something to show: a box is linked from its own Connect, by its QR code or Open in Peel.
@Composable
private fun BoxesSection(model: BoxesModel) {
    val links = model.links
    val linking = model.linking
    val lines = listOfNotNull(model.notice, model.problem)
    if (links.isEmpty() && linking == null && lines.isEmpty()) return
    val openPage = com.sphinx.peel.ui.apps.LocalPageOpener.current
    val scope = rememberCoroutineScope()
    // The box whose page is being opened, and the one whose menu is open.
    var opening by remember { mutableStateOf<String?>(null) }
    var menuFor by remember { mutableStateOf<String?>(null) }
    fun open(box: BoxLink) {
        opening = box.url
        scope.launch {
            try { model.page(box)?.let(openPage) } finally { opening = null }
        }
    }
    Column(Modifier.fillMaxWidth()) {
        SectionHeader(stringResource(R.string.misc_you_boxes))
        if (links.isNotEmpty() || linking != null) {
            Column(Modifier.fillMaxWidth().clip(CardShape).background(Theme.colors.fieldFill)) {
                links.forEachIndexed { i, box ->
                    if (i > 0) AccountDivider()
                    Box {
                        Row(
                            Modifier.fillMaxWidth()
                                .combinedClickable(
                                    enabled = opening == null,
                                    onClickLabel = stringResource(R.string.misc_you_box_open, box.shortName, box.person),
                                    onLongClickLabel = stringResource(R.string.misc_forget),
                                    onLongClick = { menuFor = box.url },
                                    onClick = { open(box) },
                                )
                                .heightIn(min = 56.dp).padding(horizontal = 16.dp, vertical = 10.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            // Its short name, and under it the one place its full address shows.
                            Column(Modifier.weight(1f)) {
                                Text(box.shortName, style = MaterialTheme.typography.bodyLarge, color = Theme.colors.text, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                Text(box.host, style = MaterialTheme.typography.bodySmall, color = Theme.colors.secondaryText, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            }
                            if (opening == box.url) {
                                androidx.compose.material3.CircularProgressIndicator(Modifier.size(18.dp), strokeWidth = 2.dp)
                            } else {
                                Text(box.person, style = MaterialTheme.typography.bodyMedium, color = Theme.colors.secondaryText, textAlign = TextAlign.End)
                            }
                        }
                        DropdownMenu(expanded = menuFor == box.url, onDismissRequest = { menuFor = null }) {
                            DropdownMenuItem(
                                text = { Text(stringResource(R.string.misc_forget), color = Theme.colors.destructive) },
                                onClick = { menuFor = null; model.forget(box) },
                            )
                        }
                    }
                }
                if (linking != null) {
                    if (links.isNotEmpty()) AccountDivider()
                    Row(Modifier.fillMaxWidth().heightIn(min = 56.dp).padding(horizontal = 16.dp, vertical = 10.dp), verticalAlignment = Alignment.CenterVertically) {
                        androidx.compose.material3.CircularProgressIndicator(Modifier.size(18.dp), strokeWidth = 2.dp)
                        Spacer(Modifier.width(12.dp))
                        Text(stringResource(R.string.misc_you_linking, linking.host), style = MaterialTheme.typography.bodyMedium, color = Theme.colors.secondaryText)
                    }
                }
            }
        }
        lines.forEach { line ->
            Text(line, style = MaterialTheme.typography.bodyMedium, color = Theme.colors.attention, modifier = Modifier.padding(start = 8.dp, top = 8.dp, end = 8.dp))
        }
        Text(
            BoxWords.HOW_TO_LINK, style = MaterialTheme.typography.bodySmall, color = Theme.colors.secondaryText,
            modifier = Modifier.padding(start = 8.dp, top = 8.dp, end = 8.dp),
        )
        Spacer(Modifier.height(24.dp))
    }
}

@Composable
private fun StadeumNote(text: String, color: Color = Theme.colors.secondaryText) {
    Text(text, style = MaterialTheme.typography.bodyMedium, color = color, modifier = Modifier.padding(horizontal = 16.dp, vertical = 14.dp))
}

@Composable
private fun StadeumButton(label: String, color: Color, onClick: () -> Unit) {
    Text(
        label, style = MaterialTheme.typography.bodyLarge, fontWeight = FontWeight.SemiBold, color = color,
        modifier = Modifier.fillMaxWidth().clickable(onClick = onClick).heightIn(min = 56.dp).padding(horizontal = 16.dp, vertical = 16.dp),
    )
}

/// You › Connected apps (iOS `ConnectedAppsScreen`, docs/phases/34-wallet-host.md): each org or app the person connected, its spending
/// limit (editable) and what it spent, what happens over it, Disconnect. Live from storage; the rows' rules are `ConnectedAppRow`.
@Composable
internal fun ConnectedAppsScreen(storage: Storage, onBack: () -> Unit) {
    val version by storage.walletConnectionsVersion.collectAsState()
    val connections = remember(version) { storage.walletConnections() }
    LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(horizontal = 20.dp, vertical = 16.dp)) {
        item { RouteHeader(stringResource(R.string.misc_you_connected_apps), null, onBack) }
        item { Spacer(Modifier.height(24.dp)) }
        if (connections.isEmpty()) item { StadeumNote(ConnectedAppRow.EMPTY) }
        items(connections, key = { it.key }) { connection ->
            ConnectedAppCard(storage, connection)
            Spacer(Modifier.height(16.dp))
        }
    }
}

@Composable
private fun ConnectedAppCard(storage: Storage, connection: WalletConnection) {
    var usedMsat by remember(connection) { mutableStateOf<Long?>(null) }
    var limitText by remember(connection) { mutableStateOf(ConnectedAppRow(connection).limitText) }
    LaunchedEffect(connection) { usedMsat = withContext(Dispatchers.IO) { storage.walletUsage(connection.key)?.usedMsat } }
    val row = ConnectedAppRow(connection, usedMsat, limitText)
    Column(Modifier.fillMaxWidth().clip(CardShape).background(Theme.colors.fieldFill).padding(vertical = 8.dp)) {
        Text(row.title, Modifier.padding(horizontal = 16.dp, vertical = 4.dp), style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold, color = Theme.colors.text)
        Text(row.place, Modifier.padding(horizontal = 16.dp), style = MaterialTheme.typography.bodyMedium, color = Theme.colors.secondaryText)
        row.signInLine?.let { Text(it, Modifier.padding(horizontal = 16.dp, vertical = 4.dp), style = MaterialTheme.typography.bodyMedium, color = Theme.colors.text) }
        if (row.hasWallet) {
            Text(row.limitSentence, Modifier.padding(horizontal = 16.dp, vertical = 4.dp), style = MaterialTheme.typography.bodyMedium, color = Theme.colors.text)
            Text(ConnectedAppRow.OVER_LIMIT, Modifier.padding(start = 16.dp, top = 8.dp), style = MaterialTheme.typography.bodySmall, color = Theme.colors.secondaryText)
            OverBudget.entries.forEach { choice ->
                Row(
                    Modifier.fillMaxWidth().clickable { storage.setOverLimit(connection.key, choice) }.heightIn(min = 44.dp).padding(horizontal = 16.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    androidx.compose.material3.RadioButton(selected = row.overBudget == choice, onClick = null)
                    Text(ConnectedAppRow.overLimitChoice(choice), Modifier.padding(start = 12.dp), style = MaterialTheme.typography.bodyLarge, color = Theme.colors.text)
                }
            }
            Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp), verticalAlignment = Alignment.CenterVertically) {
                androidx.compose.material3.OutlinedTextField(
                    value = limitText, onValueChange = { limitText = it.filter(Char::isDigit) }, modifier = Modifier.weight(1f), singleLine = true,
                    placeholder = { Text(stringResource(R.string.misc_you_no_limit)) }, keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                )
                Text("sats", Modifier.padding(horizontal = 8.dp), color = Theme.colors.secondaryText)
                TextButton(onClick = { storage.setSpendingLimit(connection.key, row.typedMsat) }, enabled = row.canSave) { Text(stringResource(R.string.misc_save)) }
            }
            row.spentLine?.let { Text(it, Modifier.padding(horizontal = 16.dp, vertical = 4.dp), style = MaterialTheme.typography.bodyMedium, color = Theme.colors.secondaryText) }
        }
        // A stranger's app leaves the Apps list with its connection (docs/phases/41-worker-onboarding.md).
        TextButton(onClick = { storage.deleteWalletConnection(connection.key); storage.forgetPublicAppsOf(connection.key) }, Modifier.padding(horizontal = 8.dp)) {
            Text(ConnectedAppRow.DISCONNECT, color = Theme.colors.destructive)
        }
    }
}

/// You › Site location (docs/phases/42-page-host-logs.md): each site's answer about its location. Tap one to allow, block, make it precise
/// or remove it. Android has one location permission for the whole app, so precise applies to every allowed site (the note says so).
@Composable
internal fun SiteLocationScreen(storage: Storage, onBack: () -> Unit) {
    val context = androidx.compose.ui.platform.LocalContext.current
    val version by storage.siteLocationsVersion.collectAsState()
    val sites = remember(version) { storage.siteLocations() }
    var open by remember { mutableStateOf<String?>(null) }
    val grant = sites.firstOrNull { it.origin == open }
    val settings = {
        runCatching {
            context.startActivity(
                android.content.Intent(android.provider.Settings.ACTION_APPLICATION_DETAILS_SETTINGS, android.net.Uri.fromParts("package", context.packageName, null))
                    .addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK),
            )
        }
    }
    fun forget(origin: String) {
        runCatching { android.webkit.GeolocationPermissions.getInstance().clear(origin) }
        storage.removeSiteLocation(origin)
    }
    if (grant != null) {
        LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(horizontal = 20.dp, vertical = 16.dp)) {
            item { RouteHeader(com.sphinx.peel.engine.Seller.host(grant.origin) ?: grant.origin, null, { open = null }) }
            item { Spacer(Modifier.height(24.dp)) }
            item {
                Column(Modifier.fillMaxWidth().clip(CardShape).background(Theme.colors.fieldFill).padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    Text(PageLocation.summary(grant), color = Theme.colors.text, fontWeight = FontWeight.SemiBold)
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(stringResource(R.string.misc_you_allowed), Modifier.weight(1f), color = Theme.colors.text)
                        androidx.compose.material3.Switch(checked = grant.allowed, onCheckedChange = { storage.putSiteLocation(grant.copy(allowed = it, decidedAt = System.currentTimeMillis() / 1000)) })
                    }
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(PageLocation.PRECISE_LABEL, Modifier.weight(1f), color = Theme.colors.text)
                        androidx.compose.material3.Switch(checked = grant.precise, onCheckedChange = { storage.putSiteLocation(grant.copy(precise = it, decidedAt = System.currentTimeMillis() / 1000)) })
                    }
                    Text(PageLocation.PRECISE_NOTE, style = MaterialTheme.typography.bodySmall, color = Theme.colors.secondaryText)
                    TextButton(onClick = { forget(grant.origin); open = null }) { Text(stringResource(R.string.misc_remove), color = Theme.colors.destructive) }
                }
            }
        }
        return
    }
    LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(horizontal = 20.dp, vertical = 16.dp)) {
        item { RouteHeader(stringResource(R.string.misc_you_site_location), null, onBack) }
        item { Spacer(Modifier.height(24.dp)) }
        if (sites.isEmpty()) item { StadeumNote(stringResource(R.string.misc_you_no_site)) }
        items(sites, key = { it.origin }) { site ->
            Column(Modifier.fillMaxWidth().clip(CardShape).background(Theme.colors.fieldFill).clickable { open = site.origin }.padding(16.dp)) {
                Text(com.sphinx.peel.engine.Seller.host(site.origin) ?: site.origin, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold, color = Theme.colors.text)
                Text(PageLocation.summary(site), style = MaterialTheme.typography.bodyMedium, color = Theme.colors.secondaryText)
            }
            Spacer(Modifier.height(12.dp))
        }
        if (sites.isNotEmpty()) item {
            TextButton(onClick = {
                runCatching { android.webkit.GeolocationPermissions.getInstance().clearAll() }
                storage.clearSiteLocations()
            }) { Text(stringResource(R.string.misc_you_forget_all), color = Theme.colors.destructive) }
        }
        item { TextButton(onClick = { settings() }) { Text(stringResource(R.string.misc_you_phone_location)) } }
    }
}

/// Under you on You until the words are checked against paper (iOS `BackupNotice`): one tappable
/// card, what is at stake, opening the words screen. No Dismiss; passing the check is what takes it
/// away, and the tab's badge.
@Composable
private fun BackupNotice(onBackUp: () -> Unit) {
    Row(
        Modifier.fillMaxWidth().padding(top = 12.dp).clip(CardShape).background(Theme.colors.attention.copy(alpha = 0.12f))
            .clickable(onClick = onBackUp).padding(horizontal = 16.dp, vertical = 14.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Icon(Icons.Filled.Warning, contentDescription = null, tint = Theme.colors.attention, modifier = Modifier.size(24.dp))
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(
                stringResource(R.string.misc_you_backup_title), style = MaterialTheme.typography.bodyLarge,
                fontWeight = FontWeight.SemiBold, color = Theme.colors.text,
            )
            Text(stringResource(R.string.misc_you_backup_notice), style = MaterialTheme.typography.bodyMedium, color = Theme.colors.secondaryText)
        }
        Icon(Icons.AutoMirrored.Filled.KeyboardArrowRight, contentDescription = null, tint = Theme.colors.secondaryText)
    }
}

/// Under You's title once, right after the three words were typed back (iOS `CheckedNote`). Neutral:
/// the person keeps the paper, Peel holds nothing, so never "Backed up".
@Composable
private fun CheckedNote() {
    Row(
        Modifier.fillMaxWidth().padding(top = 12.dp).clip(CardShape).background(Theme.colors.fieldFill)
            .semantics(mergeDescendants = true) { liveRegion = LiveRegionMode.Polite }
            .padding(horizontal = 14.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Icon(Icons.Filled.Check, contentDescription = null, tint = Theme.colors.confirmed, modifier = Modifier.size(20.dp))
        Text(stringResource(R.string.misc_you_words_checked_note), style = MaterialTheme.typography.bodyMedium, color = Theme.colors.text)
    }
}

/// The tutorial's four points before "Back up now" (iOS `BackupSteps`).
private val BackupStepTexts = listOf(
    R.string.misc_you_backup_step_control, R.string.misc_you_backup_step_reset,
    R.string.misc_you_backup_step_paper, R.string.misc_you_backup_step_check,
)

/// Recovery words' three reminders, once the words are checked.
private val RecoveryStepTexts = listOf(
    R.string.misc_you_backup_step_control, R.string.misc_you_recovery_step_reset, R.string.misc_you_recovery_step_keep,
)

/// Numbered points about the twelve words: the tutorial's, or Recovery words' reminders.
@Composable
private fun BackupSteps(steps: List<Int>) {
    Column(verticalArrangement = Arrangement.spacedBy(16.dp)) {
        steps.forEachIndexed { index, step ->
            Row(Modifier.semantics(mergeDescendants = true) {}, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                Text(
                    "${index + 1}", style = MaterialTheme.typography.bodyLarge, fontWeight = FontWeight.SemiBold,
                    color = Theme.colors.secondaryText, modifier = Modifier.width(16.dp),
                )
                Text(stringResource(step), style = MaterialTheme.typography.bodyLarge, color = Theme.colors.text)
            }
        }
    }
}
