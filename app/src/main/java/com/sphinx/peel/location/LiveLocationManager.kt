package com.sphinx.peel.location

import android.annotation.SuppressLint
import android.content.Context
import android.location.Location
import android.location.LocationListener
import android.location.LocationManager
import android.os.Build
import android.os.Looper
import com.sphinx.peel.engine.Engine
import com.sphinx.peel.engine.LiveLocationThrottle
import com.sphinx.peel.engine.LocationPayload
import com.sphinx.peel.engine.TribePriceRose
import com.sphinx.peel.ui.location.CurrentLocationFetcher
import com.sphinx.peel.ui.location.LocationFix
import com.sphinx.peel.ui.location.LocationProviderOrder
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import java.util.Locale
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap

/// Preset durations offered when starting a live-location sharing session.
enum class LiveLocationDuration(val minutes: Int) {
    MINUTES_15(15),
    HOUR_1(60),
    HOURS_8(480),
    ;

    val millis: Long get() = minutes * 60_000L

    /// Estimated message count (start + periodic updates + stop) for a tribe session
    /// using the tribe cadence (1 min moving, 3 min stationary).
    fun estimatedTribeMessageRange(): Pair<Int, Int> {
        val minUpdates = maxOf(1, minutes / 3) + 2
        val maxUpdates = minutes + 2
        return minUpdates to maxUpdates
    }
}

/// One active outgoing live-location sharing session on this device.
data class ActiveLiveSession(
    val id: String,
    val chat: String,
    val chatName: String,
    val thread: String?,
    val isTribe: Boolean,
    val startedAtMs: Long,
    val expiresAtMs: Long,
    val seq: Int,
    val lastSentLat: Double,
    val lastSentLng: Double,
    val lastSentAtMs: Long,
    /// The most a message of this share pays a tribe, in msat: its price when sharing was agreed to (0 for a contact).
    /// Nobody confirms the updates one by one, so once the tribe charges more the share ends ([LiveLocationManager.endedForPrice]).
    val priceAtMost: Long = 0L,
) {
    fun remainingMillis(nowMs: Long = System.currentTimeMillis()): Long =
        maxOf(0L, expiresAtMs - nowMs)
}

/// Application-scoped owner of foreground and background live-location sharing sessions.
///
/// Uses standard AOSP [LocationManager] (`FUSED_PROVIDER` on API 31+ with fallback to
/// `GPS_PROVIDER` / `NETWORK_PROVIDER`, zero Google Play Services — GrapheneOS / Stadeum OS safe)
/// anchored by [LocationShareService] (`foregroundServiceType="location"`, started from the
/// foreground with `ACCESS_FINE_LOCATION` / `ACCESS_COARSE_LOCATION`, never `ACCESS_BACKGROUND_LOCATION`).
object LiveLocationManager {
    private const val LOCATION_MIN_TIME_MS = 15_000L
    private const val TICK_INTERVAL_MS = 30_000L

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

    @Volatile private var appContext: Context? = null
    @Volatile private var engine: Engine? = null

    private val sessionsFlow = MutableStateFlow<Map<String, ActiveLiveSession>>(emptyMap())
    val sessions: StateFlow<Map<String, ActiveLiveSession>> = sessionsFlow.asStateFlow()

    private val endedForPriceFlow = MutableStateFlow<Set<String>>(emptySet())
    /// The chats whose share ended because the tribe now charges more than was agreed, until the chat says so
    /// ([priceEndSeen]). Others see the last place sent until its time runs out: telling them would cost the same.
    val endedForPrice: StateFlow<Set<String>> = endedForPriceFlow.asStateFlow()

    /// The chat has said why its share ended.
    fun priceEndSeen(chat: String) {
        endedForPriceFlow.update { it - chat }
    }

    private val inFlightChats = ConcurrentHashMap.newKeySet<String>()
    private var locationListener: LocationListener? = null
    private var tickerJob: Job? = null

    fun install(context: Context) {
        appContext = context.applicationContext
    }

    fun attachEngine(engine: Engine) {
        this.engine = engine
    }

    fun detachEngine(engine: Engine) {
        if (this.engine === engine) {
            stopAll()
            this.engine = null
        }
    }

    fun session(chat: String): ActiveLiveSession? = sessionsFlow.value[chat]

    fun activeSessions(): List<ActiveLiveSession> =
        sessionsFlow.value.values.sortedBy { it.expiresAtMs }

    /// Starts a live-location sharing session from the foreground after obtaining an initial fix.
    /// Sends the initial `kind: "live"` (`seq: 0`) message, then starts [LocationShareService]
    /// and continuous AOSP [LocationManager] updates until `expires_at` or manual [stop].
    suspend fun start(
        fix: LocationFix,
        duration: LiveLocationDuration,
        chat: String,
        chatName: String,
        isTribe: Boolean,
        replyTo: String? = null,
        inThread: String? = null,
        tribePriceMsat: Long? = null,
    ): Boolean {
        val context = appContext ?: return false
        val currentEngine = engine ?: return false
        // What a message costs as the person was shown it ([tribePriceMsat]), else as it is now: the most each pays.
        val priceAtMost = if (isTribe) tribePriceMsat ?: currentEngine.tribeMessageAmountMsat(chat) else 0L
        if (!CurrentLocationFetcher.hasAnyPermission(context)) return false

        // If already sharing in this chat, stop the previous session cleanly first.
        if (sessionsFlow.value.containsKey(chat)) {
            stop(chat)
        }

        val now = System.currentTimeMillis()
        val expiresAt = now + duration.millis
        val sessionId = UUID.randomUUID().toString().lowercase(Locale.US)
        val startPayload = LocationPayload.liveStart(
            id = sessionId,
            lat = fix.lat,
            lng = fix.lng,
            accuracy = fix.accuracyMeters,
            ts = now,
            expiresAt = expiresAt,
            seq = 0,
        )

        val sent = try {
            currentEngine.sendLocation(
                chat = chat,
                location = startPayload,
                isTribe = isTribe,
                replyTo = replyTo,
                inThread = inThread,
                priceAtMost = if (isTribe) priceAtMost else null,
            )
            true
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (_: Exception) {
            false
        }
        if (!sent) return false

        val active = ActiveLiveSession(
            id = sessionId,
            chat = chat,
            chatName = chatName.ifBlank { "Peel" },
            thread = inThread,
            isTribe = isTribe,
            startedAtMs = now,
            expiresAtMs = expiresAt,
            seq = 0,
            lastSentLat = fix.lat,
            lastSentLng = fix.lng,
            lastSentAtMs = now,
            priceAtMost = priceAtMost,
        )
        sessionsFlow.update { it + (chat to active) }

        val started = LocationShareService.start(context)
        if (!started) {
            // Still keep updates running while foregrounded, or refresh if already running.
            LocationShareService.refresh()
        } else {
            LocationShareService.refresh()
        }
        startLocationUpdatesIfNeeded(context)
        startTickerIfNeeded()
        return true
    }

    /// Stops live-location sharing in [chat], sends `live_stop` (not when [tellingThem] is false: a share ended for its
    /// price), and shuts down GPS + [LocationShareService] if no other sessions remain active.
    fun stop(chat: String, tellingThem: Boolean = true) {
        var removed: ActiveLiveSession? = null
        sessionsFlow.update { current ->
            removed = current[chat]
            if (removed == null) current else current - chat
        }
        val session = removed ?: return
        inFlightChats.remove(chat)

        if (sessionsFlow.value.isEmpty()) {
            stopLocationUpdates()
            stopTicker()
            appContext?.let { LocationShareService.stop(it) }
        } else {
            LocationShareService.refresh()
        }

        if (!tellingThem) return
        val stopPayload = LocationPayload.liveStop(
            id = session.id,
            ts = System.currentTimeMillis(),
            seq = session.seq + 1,
        )
        val currentEngine = engine ?: return
        scope.launch(Dispatchers.IO) {
            try {
                currentEngine.sendLiveLocationEvent(
                    chat = session.chat,
                    location = stopPayload,
                    isTribe = session.isTribe,
                    inThread = session.thread,
                    priceAtMost = session.priceAtMost,
                )
            } catch (_: TribePriceRose) {
                // The tribe charges more now: the stop is not paid for either.
            }
        }
    }

    /// The tribe in [chat] now charges more than the share agreed to: it ends here, with no stop sent, and the chat says why.
    private fun endForPrice(chat: String, sessionId: String) {
        if (sessionsFlow.value[chat]?.id != sessionId) return
        stop(chat, tellingThem = false)
        endedForPriceFlow.update { it + chat }
    }

    /// Stops all active live-location sharing sessions (e.g. notification Stop,
    /// swipe from Recents, or sign-out).
    fun stopAll() {
        val chats = sessionsFlow.value.keys.toList()
        for (chat in chats) {
            stop(chat)
        }
    }

    @SuppressLint("MissingPermission")
    private fun startLocationUpdatesIfNeeded(context: Context) {
        if (locationListener != null || sessionsFlow.value.isEmpty()) return
        if (!CurrentLocationFetcher.hasAnyPermission(context)) return
        val manager = context.getSystemService(Context.LOCATION_SERVICE) as? LocationManager ?: return
        val hasFine = CurrentLocationFetcher.hasFinePermission(context)
        val enabled = runCatching { manager.getProviders(true).toSet() }.getOrDefault(emptySet())
        val providers = LocationProviderOrder.select(Build.VERSION.SDK_INT, enabled, hasFine)
        if (providers.isEmpty()) return

        val listener = object : LocationListener {
            override fun onLocationChanged(location: Location) {
                handleLocationUpdate(location)
            }

            override fun onProviderDisabled(provider: String) {
                // Keep listening on any remaining enabled providers.
            }
        }
        var registeredAny = false
        for (provider in providers) {
            val ok = runCatching {
                manager.requestLocationUpdates(
                    provider,
                    LOCATION_MIN_TIME_MS,
                    0f,
                    listener,
                    Looper.getMainLooper(),
                )
                true
            }.getOrDefault(false)
            if (ok) registeredAny = true
        }
        if (registeredAny) {
            locationListener = listener
        }
    }

    private fun stopLocationUpdates() {
        val listener = locationListener ?: return
        locationListener = null
        val manager = appContext?.getSystemService(Context.LOCATION_SERVICE) as? LocationManager ?: return
        runCatching { manager.removeUpdates(listener) }
    }

    private fun startTickerIfNeeded() {
        if (tickerJob?.isActive == true) return
        tickerJob = scope.launch {
            while (isActive && sessionsFlow.value.isNotEmpty()) {
                val now = System.currentTimeMillis()
                expireDueSessions(now)
                if (sessionsFlow.value.isEmpty()) break
                LocationShareService.refresh()
                val nextExpiry = sessionsFlow.value.values.minOfOrNull { it.expiresAtMs } ?: break
                val sleepMs = minOf(TICK_INTERVAL_MS, maxOf(1_000L, nextExpiry - System.currentTimeMillis()))
                delay(sleepMs)
            }
        }
    }

    private fun stopTicker() {
        tickerJob?.cancel()
        tickerJob = null
    }

    private fun expireDueSessions(nowMs: Long = System.currentTimeMillis()) {
        val expired = sessionsFlow.value.values
            .filter { nowMs >= it.expiresAtMs }
            .map { it.chat }
        for (chat in expired) {
            stop(chat)
        }
    }

    private fun handleLocationUpdate(location: Location) {
        val lat = location.latitude
        val lng = location.longitude
        if (!LocationPayload.isValidCoordinate(lat, lng)) return
        val accuracy = if (location.hasAccuracy() && location.accuracy.isFinite() && location.accuracy >= 0f) {
            location.accuracy.toDouble()
        } else {
            null
        }
        val now = System.currentTimeMillis()
        expireDueSessions(now)
        val snapshot = sessionsFlow.value
        if (snapshot.isEmpty()) return

        for ((chat, session) in snapshot) {
            if (inFlightChats.contains(chat)) continue
            val elapsed = now - session.lastSentAtMs
            val distance = LiveLocationThrottle.distanceMeters(session.lastSentLat, session.lastSentLng, lat, lng)
            val throttle = LiveLocationThrottle.forChat(session.isTribe)
            if (!throttle.shouldSend(elapsed, distance)) continue

            val nextSeq = session.seq + 1
            val updatePayload = LocationPayload.liveUpdate(
                id = session.id,
                lat = lat,
                lng = lng,
                accuracy = accuracy,
                ts = now,
                seq = nextSeq,
            )

            // Reserve sequence number and update throttle watermark immediately to prevent
            // duplicate sends while reconnecting or publishing.
            val updatedSession = session.copy(
                seq = nextSeq,
                lastSentLat = lat,
                lastSentLng = lng,
                lastSentAtMs = now,
            )
            sessionsFlow.update { current ->
                if (current[chat]?.id == session.id) current + (chat to updatedSession) else current
            }
            inFlightChats.add(chat)

            val currentEngine = engine
            if (currentEngine == null) {
                inFlightChats.remove(chat)
                continue
            }
            scope.launch(Dispatchers.IO) {
                try {
                    if (sessionsFlow.value[chat]?.id == session.id) {
                        currentEngine.sendLiveLocationEvent(
                            chat = chat,
                            location = updatePayload,
                            isTribe = session.isTribe,
                            inThread = session.thread,
                            priceAtMost = session.priceAtMost,
                        )
                    }
                } catch (_: TribePriceRose) {
                    endForPrice(chat, session.id)
                } finally {
                    inFlightChats.remove(chat)
                }
            }
        }
    }
}
