package com.sphinx.peel.ui.location

import android.Manifest
import android.annotation.SuppressLint
import android.content.Context
import android.content.pm.PackageManager
import android.location.Location
import android.location.LocationListener
import android.location.LocationManager
import android.os.Build
import android.os.CancellationSignal
import android.os.Looper
import androidx.core.content.ContextCompat
import com.sphinx.peel.engine.LocationPayload
import kotlinx.coroutines.CancellableContinuation
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.util.Locale
import kotlin.coroutines.resume

/// One-shot foreground location fix returned by [CurrentLocationFetcher].
data class LocationFix(
    val lat: Double,
    val lng: Double,
    val accuracyMeters: Double?,
    val isApproximate: Boolean,
    val timestampMs: Long,
) {
    fun toPayload(): LocationPayload = LocationPayload.staticPin(
        lat = lat,
        lng = lng,
        accuracy = accuracyMeters,
        ts = timestampMs,
    )

    val formattedCoordinates: String
        get() = String.format(Locale.US, "%.4f, %.4f", lat, lng)
}

/// Outcome of a one-shot foreground location request.
sealed interface LocationFetchResult {
    data class Ready(val fix: LocationFix) : LocationFetchResult
    data object PermissionDenied : LocationFetchResult
    data object ServicesDisabled : LocationFetchResult
    data class Failed(val reason: String) : LocationFetchResult
}

/// Pure provider selection for standard AOSP [LocationManager] (GrapheneOS / Stadeum OS safe,
/// zero Google Play Services). JVM-tested.
internal object LocationProviderOrder {
    const val FUSED = "fused"
    const val GPS = LocationManager.GPS_PROVIDER
    const val NETWORK = LocationManager.NETWORK_PROVIDER

    fun select(apiLevel: Int, enabledProviders: Set<String>, hasFine: Boolean): List<String> {
        val preferred = buildList {
            if (apiLevel >= Build.VERSION_CODES.S) add(FUSED)
            if (hasFine) {
                add(GPS)
                add(NETWORK)
            } else {
                add(NETWORK)
            }
        }
        return preferred.distinct().filter { it in enabledProviders }
    }
}

/// One-shot foreground location fetcher using standard AOSP [LocationManager].
/// Never requests background location or Google Play Services.
object CurrentLocationFetcher {
    private const val TIMEOUT_MS = 15_000L
    private const val MAX_LAST_KNOWN_AGE_MS = 120_000L

    fun hasAnyPermission(context: Context): Boolean =
        hasFinePermission(context) || hasCoarsePermission(context)

    fun hasFinePermission(context: Context): Boolean =
        ContextCompat.checkSelfPermission(context, Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED

    fun hasCoarsePermission(context: Context): Boolean =
        ContextCompat.checkSelfPermission(context, Manifest.permission.ACCESS_COARSE_LOCATION) == PackageManager.PERMISSION_GRANTED

    @SuppressLint("MissingPermission")
    suspend fun fetch(context: Context): LocationFetchResult {
        val hasFine = hasFinePermission(context)
        val hasCoarse = hasCoarsePermission(context)
        if (!hasFine && !hasCoarse) return LocationFetchResult.PermissionDenied

        val manager = context.getSystemService(Context.LOCATION_SERVICE) as? LocationManager
            ?: return LocationFetchResult.Failed("Location service unavailable.")

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P && !manager.isLocationEnabled) {
            return LocationFetchResult.ServicesDisabled
        }

        val enabled = runCatching { manager.getProviders(true).toSet() }.getOrDefault(emptySet())
        val providers = LocationProviderOrder.select(Build.VERSION.SDK_INT, enabled, hasFine)
        if (providers.isEmpty()) return LocationFetchResult.ServicesDisabled

        val approximate = !hasFine
        val active = withTimeoutOrNull(TIMEOUT_MS) {
            for (provider in providers) {
                val loc = requestSingle(context, manager, provider)
                val fix = loc?.toValidFix(approximate)
                if (fix != null) return@withTimeoutOrNull fix
            }
            null
        }
        if (active != null) return LocationFetchResult.Ready(active)

        val now = System.currentTimeMillis()
        val recent = providers
            .mapNotNull { provider -> runCatching { manager.getLastKnownLocation(provider) }.getOrNull() }
            .filter { it.time > 0L && (now - it.time) in 0..MAX_LAST_KNOWN_AGE_MS }
            .maxByOrNull { it.time }
            ?.toValidFix(approximate)
        if (recent != null) return LocationFetchResult.Ready(recent)

        return LocationFetchResult.Failed("Timed out waiting for your location.")
    }

    /// Starts foreground location updates using standard AOSP [LocationManager] (zero Google Play
    /// Services). Emits a recent last-known fix immediately if available, then streams updates as
    /// the device moves. Returns a stop handle that unregisters the listener, or `null` if location
    /// permission is not granted or no enabled provider is available.
    @SuppressLint("MissingPermission")
    fun observe(
        context: Context,
        minTimeMs: Long = 5_000L,
        minDistanceMeters: Float = 5f,
        onFix: (LocationFix) -> Unit,
    ): (() -> Unit)? {
        val hasFine = hasFinePermission(context)
        val hasCoarse = hasCoarsePermission(context)
        if (!hasFine && !hasCoarse) return null

        val manager = context.getSystemService(Context.LOCATION_SERVICE) as? LocationManager ?: return null
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P && !manager.isLocationEnabled) return null

        val enabled = runCatching { manager.getProviders(true).toSet() }.getOrDefault(emptySet())
        val providers = LocationProviderOrder.select(Build.VERSION.SDK_INT, enabled, hasFine)
        if (providers.isEmpty()) return null

        val approximate = !hasFine
        val now = System.currentTimeMillis()
        providers
            .mapNotNull { provider -> runCatching { manager.getLastKnownLocation(provider) }.getOrNull() }
            .filter { it.time > 0L && (now - it.time) in 0..MAX_LAST_KNOWN_AGE_MS }
            .maxByOrNull { it.time }
            ?.toValidFix(approximate)
            ?.let(onFix)

        val listener = object : LocationListener {
            override fun onLocationChanged(location: Location) {
                location.toValidFix(approximate)?.let(onFix)
            }

            override fun onProviderDisabled(provider: String) = Unit
        }
        var registeredAny = false
        for (provider in providers) {
            val ok = runCatching {
                manager.requestLocationUpdates(
                    provider,
                    minTimeMs,
                    minDistanceMeters,
                    listener,
                    Looper.getMainLooper(),
                )
                true
            }.getOrDefault(false)
            if (ok) registeredAny = true
        }
        if (!registeredAny) return null
        return { runCatching { manager.removeUpdates(listener) } }
    }

    @SuppressLint("MissingPermission")
    private suspend fun requestSingle(
        context: Context,
        manager: LocationManager,
        provider: String,
    ): Location? = withContext(Dispatchers.Main.immediate) {
        suspendCancellableCoroutine { cont: CancellableContinuation<Location?> ->
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                val signal = CancellationSignal()
                cont.invokeOnCancellation { signal.cancel() }
                try {
                    manager.getCurrentLocation(provider, signal, context.mainExecutor) { location ->
                        if (cont.isActive) cont.resume(location)
                    }
                } catch (_: Exception) {
                    if (cont.isActive) cont.resume(null)
                }
            } else {
                val listener = object : LocationListener {
                    override fun onLocationChanged(location: Location) {
                        runCatching { manager.removeUpdates(this) }
                        if (cont.isActive) cont.resume(location)
                    }

                    override fun onProviderDisabled(provider: String) {
                        runCatching { manager.removeUpdates(this) }
                        if (cont.isActive) cont.resume(null)
                    }
                }
                cont.invokeOnCancellation { runCatching { manager.removeUpdates(listener) } }
                try {
                    @Suppress("DEPRECATION")
                    manager.requestSingleUpdate(provider, listener, Looper.getMainLooper())
                } catch (_: Exception) {
                    runCatching { manager.removeUpdates(listener) }
                    if (cont.isActive) cont.resume(null)
                }
            }
        }
    }

    private fun Location.toValidFix(isApproximate: Boolean): LocationFix? {
        if (!LocationPayload.isValidCoordinate(latitude, longitude)) return null
        val acc = if (hasAccuracy() && accuracy.isFinite() && accuracy >= 0f) accuracy.toDouble() else null
        val ts = if (time > 0L) time else System.currentTimeMillis()
        return LocationFix(
            lat = latitude,
            lng = longitude,
            accuracyMeters = acc,
            isApproximate = isApproximate,
            timestampMs = ts,
        )
    }
}
