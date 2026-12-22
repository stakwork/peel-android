package com.sphinx.peel.ui.you

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.Button
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.sphinx.peel.engine.BoxLink
import com.sphinx.peel.engine.Boxes
import com.sphinx.peel.engine.Engine
import com.sphinx.peel.engine.GlobalServerAlertPreferences
import com.sphinx.peel.engine.InboxEnvelope
import com.sphinx.peel.engine.PerServerAlertPreferences
import com.sphinx.peel.engine.ServerAlertDeliveryMethod
import com.sphinx.peel.engine.ServerAlertMode
import com.sphinx.peel.engine.ServerAlertNaming
import com.sphinx.peel.engine.ServerAlertSummary
import com.sphinx.peel.engine.ServerEvent
import com.sphinx.peel.engine.ServerEventCounts
import com.sphinx.peel.engine.ServerEventFeedback
import com.sphinx.peel.engine.ServerEventInteraction
import com.sphinx.peel.engine.ServerEventVerdict
import com.sphinx.peel.storage.Storage
import com.sphinx.peel.ui.theme.Theme
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.Calendar

private val AlertCardShape = RoundedCornerShape(14.dp)

private fun ServerAlertDeliveryMethod.displayLabel(): String = when (this) {
    ServerAlertDeliveryMethod.SILENT -> "Silent"
    ServerAlertDeliveryMethod.BADGE -> "Badge"
    ServerAlertDeliveryMethod.BANNER -> "Banner"
    ServerAlertDeliveryMethod.SOUND -> "Sound"
    ServerAlertDeliveryMethod.URGENT -> "Urgent"
    ServerAlertDeliveryMethod.VOICE -> "Voice readout"
    ServerAlertDeliveryMethod.CALL -> "Call ring"
}

private fun ServerAlertMode.displayLabel(): String = when (this) {
    ServerAlertMode.AGENT -> "Filtered by your agent"
    ServerAlertMode.ALL -> "All alerts"
    ServerAlertMode.MUTED -> "Muted"
}

private fun ServerEventVerdict.displayLabel(): String = when (this) {
    ServerEventVerdict.PENDING -> "Pending"
    ServerEventVerdict.SILENT -> "Silent"
    ServerEventVerdict.DIGEST -> "Digest"
    ServerEventVerdict.ALERT -> "Alert"
    ServerEventVerdict.URGENT -> "Urgent"
}

internal fun startOfTodayMs(): Long {
    val cal = Calendar.getInstance()
    cal.set(Calendar.HOUR_OF_DAY, 0)
    cal.set(Calendar.MINUTE, 0)
    cal.set(Calendar.SECOND, 0)
    cal.set(Calendar.MILLISECOND, 0)
    return cal.timeInMillis
}

/// Per-server Alerts screen opened from You › Stadeum servers.
@Composable
internal fun PerServerAlertsScreen(
    box: BoxLink,
    engine: Engine,
    storage: Storage,
    onOpenGlobal: () -> Unit,
    onBack: () -> Unit,
) {
    val scope = rememberCoroutineScope()
    val normalizedOrigin = remember(box.url) { InboxEnvelope.normalizeOrigin(box.url) }

    var prefs by remember(box.host) { mutableStateOf(engine.serverAlertPreferences(box.host)) }
    var counts by remember(normalizedOrigin) {
        mutableStateOf(ServerEventCounts.ZERO)
    }
    var events by remember(normalizedOrigin) {
        mutableStateOf<List<ServerEvent>>(emptyList())
    }
    var rulesText by remember(normalizedOrigin) { mutableStateOf("") }
    var serverConceptName by remember(normalizedOrigin) {
        mutableStateOf(ServerAlertNaming.serverConceptName(box.shortName, normalizedOrigin))
    }
    var rulesAvailable by remember { mutableStateOf(Boxes.inbox.ruleStore != null) }
    var savingRules by remember { mutableStateOf(false) }
    var statusMessage by remember { mutableStateOf<String?>(null) }

    suspend fun refreshLocal() {
        prefs = engine.serverAlertPreferences(box.host)
        val (loadedCounts, loadedEvents) = withContext(Dispatchers.IO) {
            Boxes.inbox.summary(normalizedOrigin, startOfTodayMs()) to
                Boxes.inbox.events(origin = normalizedOrigin, verdict = null, includeArchived = false, limit = 50)
        }
        counts = loadedCounts
        events = loadedEvents
    }

    LaunchedEffect(normalizedOrigin) {
        refreshLocal()
        val store = Boxes.inbox.ruleStore
        rulesAvailable = store != null
        if (store != null) {
            runCatching {
                withContext(Dispatchers.IO) { store.readRules(box.shortName, normalizedOrigin) }
            }.onSuccess { loaded ->
                serverConceptName = loaded.serverConceptName
                rulesText = loaded.serverPage?.docs.orEmpty()
            }
        }
    }

    fun updatePrefs(updated: PerServerAlertPreferences) {
        prefs = updated
        engine.setServerAlertPreferences(box.host, updated)
        statusMessage = null
    }

    LazyColumn(
        Modifier.fillMaxSize().background(Theme.colors.background),
        contentPadding = PaddingValues(horizontal = 20.dp, vertical = 16.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        item {
            Column(Modifier.fillMaxWidth()) {
                Row(
                    Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    IconButton(onClick = onBack) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Back", tint = Theme.colors.text)
                    }
                    TextButton(onClick = onOpenGlobal) {
                        Text("Global Alerts")
                    }
                }
                Spacer(Modifier.height(8.dp))
                Text(
                    "${box.shortName} · Alerts",
                    fontSize = 28.sp,
                    fontWeight = FontWeight.Bold,
                    color = Theme.colors.text,
                )
                Spacer(Modifier.height(4.dp))
                Text(
                    ServerAlertSummary.statusLine(prefs, counts),
                    style = MaterialTheme.typography.bodyMedium,
                    color = Theme.colors.secondaryText,
                )
            }
        }

        item {
            Column(
                Modifier.fillMaxWidth().clip(AlertCardShape).background(Theme.colors.fieldFill).padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Text("Server settings", style = MaterialTheme.typography.titleSmall, color = Theme.colors.text)
                Row(
                    Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    Column(Modifier.weight(1f)) {
                        Text("Enable alerts", style = MaterialTheme.typography.bodyLarge, color = Theme.colors.text)
                        Text(
                            "Synced across your Peel devices",
                            style = MaterialTheme.typography.bodySmall,
                            color = Theme.colors.secondaryText,
                        )
                    }
                    Switch(
                        checked = prefs.enabled,
                        onCheckedChange = { updatePrefs(prefs.copy(enabled = it)) },
                    )
                }

                HorizontalDivider(color = Theme.colors.divider)

                Text("Filter mode", style = MaterialTheme.typography.bodyMedium, color = Theme.colors.secondaryText)
                Row(
                    Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    ServerAlertMode.entries.forEach { mode ->
                        FilterChip(
                            selected = prefs.mode == mode,
                            onClick = { updatePrefs(prefs.copy(mode = mode)) },
                            label = { Text(mode.displayLabel()) },
                        )
                    }
                }

                HorizontalDivider(color = Theme.colors.divider)

                Text("Delivery override", style = MaterialTheme.typography.bodyMedium, color = Theme.colors.secondaryText)
                Row(
                    Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    FilterChip(
                        selected = prefs.deliveryOverride == null,
                        onClick = { updatePrefs(prefs.copy(deliveryOverride = null)) },
                        label = { Text("Global default") },
                    )
                    ServerAlertDeliveryMethod.entries.forEach { method ->
                        FilterChip(
                            selected = prefs.deliveryOverride == method,
                            onClick = { updatePrefs(prefs.copy(deliveryOverride = method)) },
                            label = { Text(method.displayLabel()) },
                        )
                    }
                }
            }
        }

        item {
            Column(
                Modifier.fillMaxWidth().clip(AlertCardShape).background(Theme.colors.fieldFill).padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Text(
                    "Personal › Server Alerts › $serverConceptName",
                    style = MaterialTheme.typography.titleSmall,
                    color = Theme.colors.text,
                )
                if (rulesAvailable) {
                    OutlinedTextField(
                        value = rulesText,
                        onValueChange = { rulesText = it },
                        modifier = Modifier.fillMaxWidth(),
                        minLines = 4,
                        placeholder = { Text("Plain-English rules for ${box.shortName}…") },
                    )
                    Button(
                        enabled = !savingRules,
                        onClick = {
                            val store = Boxes.inbox.ruleStore ?: return@Button
                            savingRules = true
                            scope.launch {
                                val result = runCatching {
                                    withContext(Dispatchers.IO) {
                                        store.saveServerRules(rulesText, box.shortName, normalizedOrigin)
                                    }
                                }
                                savingRules = false
                                statusMessage = result.exceptionOrNull()?.message
                            }
                        },
                    ) {
                        Text(if (savingRules) "Saving…" else "Save rules")
                    }
                } else {
                    Text(
                        "Personal › Server Alerts Concept rules sync when your Peel agent graph is connected.",
                        style = MaterialTheme.typography.bodySmall,
                        color = Theme.colors.secondaryText,
                    )
                }
            }
        }

        item {
            Text(
                "Recent saved events",
                style = MaterialTheme.typography.titleSmall,
                color = Theme.colors.secondaryText,
                modifier = Modifier.padding(top = 4.dp),
            )
        }

        if (events.isEmpty()) {
            item {
                Text(
                    "No events received from this server yet.",
                    style = MaterialTheme.typography.bodyMedium,
                    color = Theme.colors.secondaryText,
                )
            }
        } else {
            items(events, key = { "${it.origin}:${it.id}" }) { event ->
                ServerEventAuditCard(
                    event = event,
                    onFeedback = { interaction ->
                        scope.launch {
                            val result = runCatching {
                                withContext(Dispatchers.IO) {
                                    Boxes.inbox.recordInteraction(
                                        origin = event.origin,
                                        id = event.id,
                                        interaction = interaction,
                                        serverTitleOverride = box.shortName,
                                    )
                                }
                            }
                            statusMessage = result.exceptionOrNull()?.message
                            refreshLocal()
                        }
                    },
                )
            }
        }

        if (statusMessage != null) {
            item {
                Text(statusMessage.orEmpty(), style = MaterialTheme.typography.bodySmall, color = Theme.colors.attention)
            }
        }
    }
}

private enum class GlobalAlertsTab(val label: String) {
    AUDIT("Audit Log"),
    DELIVERY("Delivery"),
    RULES("Rules"),
}

/// Global Alerts screen: Rules (`Personal` -> `Server Alerts`), synced Delivery & Quiet Hours,
/// device-local hardware toggles, and the All Saved Events SQLite audit log.
@Composable
internal fun GlobalServerAlertsScreen(
    engine: Engine,
    storage: Storage,
    onBack: () -> Unit,
) {
    val scope = rememberCoroutineScope()
    var tab by remember { mutableStateOf(GlobalAlertsTab.AUDIT) }
    var globalPrefs by remember { mutableStateOf(engine.globalServerAlertPreferences()) }
    var voiceInCar by remember { mutableStateOf(engine.alertVoiceInCar()) }
    var callRing by remember { mutableStateOf(engine.alertCallRing()) }
    var globalRulesText by remember { mutableStateOf("") }
    var rulesAvailable by remember { mutableStateOf(Boxes.inbox.ruleStore != null) }
    var savingRules by remember { mutableStateOf(false) }
    var selectedOrigin by remember { mutableStateOf<String?>(null) }
    var selectedVerdict by remember { mutableStateOf<ServerEventVerdict?>(null) }
    var events by remember { mutableStateOf<List<ServerEvent>>(emptyList()) }
    var statusMessage by remember { mutableStateOf<String?>(null) }

    suspend fun reloadEvents(origin: String? = selectedOrigin, verdict: ServerEventVerdict? = selectedVerdict) {
        events = withContext(Dispatchers.IO) {
            Boxes.inbox.events(origin = origin, verdict = verdict, includeArchived = false, limit = 200)
        }
    }

    fun updateGlobalPrefs(updated: GlobalServerAlertPreferences) {
        globalPrefs = updated
        engine.setGlobalServerAlertPreferences(updated)
        statusMessage = null
    }

    LaunchedEffect(selectedOrigin, selectedVerdict) {
        reloadEvents(selectedOrigin, selectedVerdict)
    }

    LaunchedEffect(Unit) {
        val store = Boxes.inbox.ruleStore
        rulesAvailable = store != null
        if (store != null) {
            runCatching {
                withContext(Dispatchers.IO) { store.readRules(null, "") }
            }.onSuccess { loaded ->
                globalRulesText = loaded.globalPage?.docs.orEmpty()
            }
        }
    }

    LazyColumn(
        Modifier.fillMaxSize().background(Theme.colors.background),
        contentPadding = PaddingValues(horizontal = 20.dp, vertical = 16.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        item {
            Column(Modifier.fillMaxWidth()) {
                IconButton(onClick = onBack) {
                    Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Back", tint = Theme.colors.text)
                }
                Spacer(Modifier.height(8.dp))
                Text("Server Alerts", fontSize = 28.sp, fontWeight = FontWeight.Bold, color = Theme.colors.text)
                Spacer(Modifier.height(12.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    GlobalAlertsTab.entries.forEach { item ->
                        FilterChip(
                            selected = tab == item,
                            onClick = { tab = item },
                            label = { Text(item.label) },
                        )
                    }
                }
            }
        }

        when (tab) {
            GlobalAlertsTab.RULES -> {
                item {
                    Column(
                        Modifier.fillMaxWidth().clip(AlertCardShape).background(Theme.colors.fieldFill).padding(16.dp),
                        verticalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        Text("Personal › Server Alerts", style = MaterialTheme.typography.titleSmall, color = Theme.colors.text)
                        Text(
                            "Plain-English instructions and learned feedback used by your local Peel agent.",
                            style = MaterialTheme.typography.bodySmall,
                            color = Theme.colors.secondaryText,
                        )
                        if (rulesAvailable) {
                            OutlinedTextField(
                                value = globalRulesText,
                                onValueChange = { globalRulesText = it },
                                modifier = Modifier.fillMaxWidth(),
                                minLines = 6,
                                placeholder = { Text("## Rules\n- Always alert me for production deploys…") },
                            )
                            Button(
                                enabled = !savingRules,
                                onClick = {
                                    val store = Boxes.inbox.ruleStore ?: return@Button
                                    savingRules = true
                                    scope.launch {
                                        val result = runCatching {
                                            withContext(Dispatchers.IO) { store.saveGlobalRules(globalRulesText) }
                                        }
                                        savingRules = false
                                        statusMessage = result.exceptionOrNull()?.message
                                    }
                                },
                            ) {
                                Text(if (savingRules) "Saving…" else "Save rules")
                            }
                        } else {
                            Text(
                                "Personal › Server Alerts Concept rules sync when your Peel agent graph is connected.",
                                style = MaterialTheme.typography.bodySmall,
                                color = Theme.colors.secondaryText,
                            )
                        }
                    }
                }
            }

            GlobalAlertsTab.DELIVERY -> {
                item {
                    Column(
                        Modifier.fillMaxWidth().clip(AlertCardShape).background(Theme.colors.fieldFill).padding(16.dp),
                        verticalArrangement = Arrangement.spacedBy(12.dp),
                    ) {
                        Text("Synced delivery defaults", style = MaterialTheme.typography.titleSmall, color = Theme.colors.text)
                        DeliveryTierSelector("Urgent alerts", globalPrefs.urgentDelivery) {
                            updateGlobalPrefs(globalPrefs.copy(urgentDelivery = it))
                        }
                        DeliveryTierSelector("Standard alerts", globalPrefs.alertDelivery) {
                            updateGlobalPrefs(globalPrefs.copy(alertDelivery = it))
                        }
                        DeliveryTierSelector("Digest items", globalPrefs.digestDelivery) {
                            updateGlobalPrefs(globalPrefs.copy(digestDelivery = it))
                        }
                        DeliveryTierSelector("Silent items", globalPrefs.silentDelivery) {
                            updateGlobalPrefs(globalPrefs.copy(silentDelivery = it))
                        }
                        HorizontalDivider(color = Theme.colors.divider)
                        Row(
                            Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween,
                        ) {
                            Column(Modifier.weight(1f)) {
                                Text("Lock screen preview", style = MaterialTheme.typography.bodyLarge, color = Theme.colors.text)
                                Text(
                                    "Show alert title and summary on the lock screen",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = Theme.colors.secondaryText,
                                )
                            }
                            Switch(
                                checked = globalPrefs.lockscreenPreview,
                                onCheckedChange = { updateGlobalPrefs(globalPrefs.copy(lockscreenPreview = it)) },
                            )
                        }
                        OutlinedTextField(
                            value = globalPrefs.sound,
                            onValueChange = { updateGlobalPrefs(globalPrefs.copy(sound = it)) },
                            modifier = Modifier.fillMaxWidth(),
                            singleLine = true,
                            label = { Text("Sound (blank for default)") },
                        )
                    }
                }

                item {
                    Column(
                        Modifier.fillMaxWidth().clip(AlertCardShape).background(Theme.colors.fieldFill).padding(16.dp),
                        verticalArrangement = Arrangement.spacedBy(12.dp),
                    ) {
                        Text("Quiet hours", style = MaterialTheme.typography.titleSmall, color = Theme.colors.text)
                        Row(
                            Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween,
                        ) {
                            Text("Enable quiet hours", style = MaterialTheme.typography.bodyLarge, color = Theme.colors.text)
                            Switch(
                                checked = globalPrefs.quietHoursEnabled,
                                onCheckedChange = { updateGlobalPrefs(globalPrefs.copy(quietHoursEnabled = it)) },
                            )
                        }
                        if (globalPrefs.quietHoursEnabled) {
                            Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                                OutlinedTextField(
                                    value = globalPrefs.quietStart,
                                    onValueChange = { updateGlobalPrefs(globalPrefs.copy(quietStart = it)) },
                                    modifier = Modifier.weight(1f),
                                    singleLine = true,
                                    label = { Text("Start (HH:mm)") },
                                )
                                OutlinedTextField(
                                    value = globalPrefs.quietEnd,
                                    onValueChange = { updateGlobalPrefs(globalPrefs.copy(quietEnd = it)) },
                                    modifier = Modifier.weight(1f),
                                    singleLine = true,
                                    label = { Text("End (HH:mm)") },
                                )
                            }
                        }
                    }
                }

                item {
                    Column(
                        Modifier.fillMaxWidth().clip(AlertCardShape).background(Theme.colors.fieldFill).padding(16.dp),
                        verticalArrangement = Arrangement.spacedBy(12.dp),
                    ) {
                        Text("This device only", style = MaterialTheme.typography.titleSmall, color = Theme.colors.text)
                        Row(
                            Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween,
                        ) {
                            Column(Modifier.weight(1f)) {
                                Text("Voice readout in car", style = MaterialTheme.typography.bodyLarge, color = Theme.colors.text)
                                Text(
                                    "Read urgent alerts aloud on car audio (device local)",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = Theme.colors.secondaryText,
                                )
                            }
                            Switch(
                                checked = voiceInCar,
                                onCheckedChange = {
                                    voiceInCar = it
                                    engine.setAlertVoiceInCar(it)
                                },
                            )
                        }
                        Row(
                            Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween,
                        ) {
                            Column(Modifier.weight(1f)) {
                                Text("Incoming call-style ring", style = MaterialTheme.typography.bodyLarge, color = Theme.colors.text)
                                Text(
                                    "Allow call-style ringing on this device (device local)",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = Theme.colors.secondaryText,
                                )
                            }
                            Switch(
                                checked = callRing,
                                onCheckedChange = {
                                    callRing = it
                                    engine.setAlertCallRing(it)
                                },
                            )
                        }
                    }
                }
            }

            GlobalAlertsTab.AUDIT -> {
                item {
                    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Row(
                            Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            FilterChip(
                                selected = selectedOrigin == null,
                                onClick = { selectedOrigin = null },
                                label = { Text("All servers") },
                            )
                            Boxes.model.links.forEach { box ->
                                val origin = InboxEnvelope.normalizeOrigin(box.url)
                                FilterChip(
                                    selected = selectedOrigin == origin,
                                    onClick = { selectedOrigin = origin },
                                    label = { Text(box.shortName) },
                                )
                            }
                        }
                        Row(
                            Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            FilterChip(
                                selected = selectedVerdict == null,
                                onClick = { selectedVerdict = null },
                                label = { Text("All verdicts") },
                            )
                            ServerEventVerdict.entries.forEach { verdict ->
                                FilterChip(
                                    selected = selectedVerdict == verdict,
                                    onClick = { selectedVerdict = verdict },
                                    label = { Text(verdict.displayLabel()) },
                                )
                            }
                        }
                    }
                }

                if (events.isEmpty()) {
                    item {
                        Text(
                            "No saved server events match this filter.",
                            style = MaterialTheme.typography.bodyMedium,
                            color = Theme.colors.secondaryText,
                        )
                    }
                } else {
                    items(events, key = { "${it.origin}:${it.id}" }) { event ->
                        ServerEventAuditCard(
                            event = event,
                            onFeedback = { interaction ->
                                scope.launch {
                                    val boxTitle = Boxes.model.links.firstOrNull {
                                        InboxEnvelope.normalizeOrigin(it.url) == event.origin
                                    }?.shortName
                                    val result = runCatching {
                                        withContext(Dispatchers.IO) {
                                            Boxes.inbox.recordInteraction(
                                                origin = event.origin,
                                                id = event.id,
                                                interaction = interaction,
                                                serverTitleOverride = boxTitle,
                                            )
                                        }
                                    }
                                    statusMessage = result.exceptionOrNull()?.message
                                    reloadEvents()
                                }
                            },
                        )
                    }
                }
            }
        }

        if (statusMessage != null) {
            item {
                Text(statusMessage.orEmpty(), style = MaterialTheme.typography.bodySmall, color = Theme.colors.attention)
            }
        }
    }
}

@Composable
private fun DeliveryTierSelector(
    label: String,
    selected: ServerAlertDeliveryMethod,
    onSelect: (ServerAlertDeliveryMethod) -> Unit,
) {
    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Text(label, style = MaterialTheme.typography.bodyMedium, color = Theme.colors.text)
        Row(
            Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            ServerAlertDeliveryMethod.entries.forEach { method ->
                FilterChip(
                    selected = selected == method,
                    onClick = { onSelect(method) },
                    label = { Text(method.displayLabel()) },
                )
            }
        }
    }
}

@Composable
private fun ServerEventAuditCard(
    event: ServerEvent,
    onFeedback: (ServerEventInteraction) -> Unit,
) {
    Column(
        Modifier.fillMaxWidth().clip(AlertCardShape).background(Theme.colors.fieldFill).padding(14.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        Row(
            Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            Text(
                event.title,
                style = MaterialTheme.typography.bodyLarge,
                fontWeight = FontWeight.SemiBold,
                color = Theme.colors.text,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f),
            )
            Spacer(Modifier.width(8.dp))
            Text(
                event.verdict.displayLabel(),
                style = MaterialTheme.typography.labelMedium,
                color = Theme.colors.secondaryText,
            )
        }
        if (!event.summary.isNullOrBlank()) {
            Text(
                event.summary,
                style = MaterialTheme.typography.bodySmall,
                color = Theme.colors.secondaryText,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
        }
        val meta = buildList {
            add(ServerAlertNaming.hostLabel(event.origin))
            add(event.kind)
            if (!event.verdictReason.isNullOrBlank()) add(event.verdictReason)
            if (event.graphRefId != null) add("In memory")
        }.joinToString(" · ")
        Text(meta, style = MaterialTheme.typography.labelSmall, color = Theme.colors.secondaryText)

        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            if (event.userFeedback == ServerEventFeedback.WANTED) {
                Button(onClick = { onFeedback(ServerEventInteraction.WANTED) }) {
                    Text("Always alert me")
                }
            } else {
                OutlinedButton(onClick = { onFeedback(ServerEventInteraction.WANTED) }) {
                    Text("Always alert me")
                }
            }
            if (event.userFeedback == ServerEventFeedback.NOISY) {
                Button(onClick = { onFeedback(ServerEventInteraction.NOISY) }) {
                    Text("Show less like this")
                }
            } else {
                OutlinedButton(onClick = { onFeedback(ServerEventInteraction.NOISY) }) {
                    Text("Show less like this")
                }
            }
        }
    }
}
