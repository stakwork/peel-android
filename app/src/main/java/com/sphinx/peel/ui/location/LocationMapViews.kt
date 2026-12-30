package com.sphinx.peel.ui.location

import android.Manifest
import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Paint
import android.net.Uri
import android.provider.Settings
import android.util.LruCache
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.Send
import androidx.compose.material.icons.filled.Bolt
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.LocationOff
import androidx.compose.material.icons.filled.LocationOn
import androidx.compose.material.icons.filled.Map
import androidx.compose.material.icons.filled.MyLocation
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FloatingActionButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.sphinx.peel.BuildConfig
import com.sphinx.peel.R
import com.sphinx.peel.engine.LiveLocationState
import com.sphinx.peel.engine.LocationPayload
import com.sphinx.peel.engine.OsmTileMath
import com.sphinx.peel.location.ActiveLiveSession
import com.sphinx.peel.location.LiveLocationDuration
import com.sphinx.peel.ui.theme.Theme
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import org.maplibre.android.MapLibre
import org.maplibre.android.camera.CameraPosition
import org.maplibre.android.camera.CameraUpdateFactory
import org.maplibre.android.geometry.LatLng
import org.maplibre.android.maps.MapView
import org.maplibre.android.maps.Style
import org.maplibre.android.module.http.HttpRequestUtil
import org.maplibre.android.style.layers.CircleLayer
import org.maplibre.android.style.layers.PropertyFactory
import org.maplibre.android.style.sources.GeoJsonSource
import org.maplibre.geojson.Feature
import org.maplibre.geojson.FeatureCollection
import org.maplibre.geojson.Point
import java.util.Locale
import java.util.concurrent.TimeUnit
import kotlin.math.roundToInt

private const val OSM_USER_AGENT = "Peel/${BuildConfig.VERSION_NAME} (https://github.com/stakwork/peel-android)"

private const val OSM_RASTER_STYLE_JSON = """
{
  "version": 8,
  "sources": {
    "osm": {
      "type": "raster",
      "tiles": ["https://tile.openstreetmap.org/{z}/{x}/{y}.png"],
      "tileSize": 256,
      "attribution": "© OpenStreetMap contributors",
      "maxzoom": 19
    }
  },
  "layers": [
    {
      "id": "osm-tiles",
      "type": "raster",
      "source": "osm",
      "minzoom": 0,
      "maxzoom": 20
    }
  ]
}
"""

private const val PIN_SOURCE_ID = "peel-location-pin-source"
private const val PIN_HALO_LAYER_ID = "peel-location-pin-halo"
private const val PIN_DOT_LAYER_ID = "peel-location-pin-dot"
private const val USER_LOC_SOURCE_ID = "peel-user-location-source"
private const val USER_LOC_PULSE_LAYER_ID = "peel-user-location-pulse"
private const val USER_LOC_HALO_LAYER_ID = "peel-user-location-halo"
private const val USER_LOC_DOT_LAYER_ID = "peel-user-location-dot"

private val osmHttpClient: OkHttpClient by lazy {
    OkHttpClient.Builder()
        .connectTimeout(10, TimeUnit.SECONDS)
        .readTimeout(10, TimeUnit.SECONDS)
        .addInterceptor { chain ->
            val req = chain.request().newBuilder()
                .header("User-Agent", OSM_USER_AGENT)
                .build()
            chain.proceed(req)
        }
        .build()
}

/// Ensures MapLibre is initialized once with an OSM-compliant User-Agent header.
/// Returns `false` if native MapLibre cannot initialize (e.g., JVM/Robolectric unit tests).
private object MapLibreInit {
    @Volatile
    private var initialized: Boolean? = null

    fun ensure(context: Context): Boolean {
        initialized?.let { return it }
        return synchronized(this) {
            initialized?.let { return@synchronized it }
            val ok = runCatching {
                HttpRequestUtil.setOkHttpClient(osmHttpClient)
                MapLibre.getInstance(context.applicationContext)
                true
            }.getOrDefault(false)
            initialized = ok
            ok
        }
    }
}

/// In-memory cache of stitched OpenStreetMap static tile bitmaps for inline chat location cards.
/// Keeps chat scrolling smooth without spawning native OpenGL MapViews inside LazyColumn rows.
object LocationSnapshotCache {
    private const val CARD_ZOOM = 15
    private const val BITMAP_WIDTH = 520
    private const val BITMAP_HEIGHT = 296

    private val cache = LruCache<String, Bitmap>(40)

    private fun key(lat: Double, lng: Double): String =
        String.format(Locale.US, "%.5f,%.5f", lat, lng)

    fun cached(lat: Double, lng: Double): Bitmap? = cache.get(key(lat, lng))

    suspend fun snapshot(lat: Double, lng: Double): Bitmap? {
        val k = key(lat, lng)
        cache.get(k)?.let { return it }
        val built = withContext(Dispatchers.IO) { renderStitchedMap(lat, lng) } ?: return null
        cache.put(k, built)
        return built
    }

    private suspend fun renderStitchedMap(lat: Double, lng: Double): Bitmap? = coroutineScope {
        val (tileX, tileY) = OsmTileMath.latLngToTile(lat, lng, CARD_ZOOM)
        val centerX = OsmTileMath.tileIndex(tileX)
        val centerY = OsmTileMath.tileIndex(tileY)
        val offsetX = (tileX - centerX) * OsmTileMath.TILE_SIZE
        val offsetY = (tileY - centerY) * OsmTileMath.TILE_SIZE

        val coords = (-1..1).flatMap { dx -> (-1..1).map { dy -> dx to dy } }
        val tiles = coords.map { (dx, dy) ->
            async {
                val norm = OsmTileMath.normalizedTile(CARD_ZOOM, centerX + dx, centerY + dy)
                    ?: return@async Triple(dx, dy, null)
                val bmp = fetchTile(CARD_ZOOM, norm.first, norm.second)
                Triple(dx, dy, bmp)
            }
        }.awaitAll()

        if (tiles.all { it.third == null }) return@coroutineScope null

        val out = Bitmap.createBitmap(BITMAP_WIDTH, BITMAP_HEIGHT, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(out)
        val paint = Paint(Paint.FILTER_BITMAP_FLAG)
        val originLeft = (BITMAP_WIDTH / 2.0 - offsetX).toFloat()
        val originTop = (BITMAP_HEIGHT / 2.0 - offsetY).toFloat()

        for ((dx, dy, tile) in tiles) {
            if (tile == null) continue
            val left = originLeft + dx * OsmTileMath.TILE_SIZE
            val top = originTop + dy * OsmTileMath.TILE_SIZE
            canvas.drawBitmap(tile, left, top, paint)
            tile.recycle()
        }
        out
    }

    private fun fetchTile(zoom: Int, x: Int, y: Int): Bitmap? = runCatching {
        val request = Request.Builder()
            .url(OsmTileMath.tileUrl(zoom, x, y))
            .build()
        osmHttpClient.newCall(request).execute().use { response ->
            if (!response.isSuccessful) return null
            val bytes = response.body?.bytes() ?: return null
            BitmapFactory.decodeByteArray(bytes, 0, bytes.size)
        }
    }.getOrNull()
}

/// Opens a shared location in the device's installed maps app via Android's `geo:` intent,
/// falling back to OpenStreetMap in the browser if no maps app handles `geo:`.
fun openInMapsApp(
    context: Context,
    location: LocationPayload,
    fallbackLabel: String? = null,
    liveState: LiveLocationState? = null,
) {
    val label = location.displayLabel ?: fallbackLabel
    val geoUri = liveState?.geoUri(label) ?: location.geoUri(fallbackLabel) ?: return
    val (lat, lng) = liveState?.coordinates ?: location.coordinates ?: return
    val geoIntent = Intent(Intent.ACTION_VIEW, Uri.parse(geoUri))
    try {
        context.startActivity(geoIntent)
    } catch (_: ActivityNotFoundException) {
        val webUri = String.format(
            Locale.US,
            "https://www.openstreetmap.org/?mlat=%.6f&mlon=%.6f#map=16/%.6f/%.6f",
            lat,
            lng,
            lat,
            lng,
        )
        runCatching { context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(webUri))) }
    }
}

@Composable
private fun rememberLiveTick(active: Boolean, intervalMs: Long = 15_000L): Long {
    var nowMs by remember { mutableLongStateOf(System.currentTimeMillis()) }
    LaunchedEffect(active, intervalMs) {
        nowMs = System.currentTimeMillis()
        while (active) {
            delay(intervalMs)
            nowMs = System.currentTimeMillis()
        }
    }
    return nowMs
}

@Composable
private fun liveBadgeLabel(liveState: LiveLocationState?, nowMs: Long): String {
    if (liveState == null) return stringResource(R.string.conv_location_live_title)
    if (!liveState.isActive(nowMs)) return stringResource(R.string.conv_location_live_ended)
    val remainingSec = liveState.remainingSeconds(nowMs)
    if (remainingSec < 60.0) return stringResource(R.string.conv_location_live_badge_lt_1m)
    val totalMinutes = Math.ceil(remainingSec / 60.0).toInt()
    if (totalMinutes < 60) return stringResource(R.string.conv_location_live_badge_mins, totalMinutes)
    val hours = totalMinutes / 60
    val mins = totalMinutes % 60
    return if (mins == 0) {
        stringResource(R.string.conv_location_live_badge_hrs, hours)
    } else {
        stringResource(R.string.conv_location_live_badge_hrs_mins, hours, mins)
    }
}

@Composable
private fun durationLabel(duration: LiveLocationDuration): String = when (duration) {
    LiveLocationDuration.MINUTES_15 -> stringResource(R.string.conv_location_duration_15m)
    LiveLocationDuration.HOUR_1 -> stringResource(R.string.conv_location_duration_1h)
    LiveLocationDuration.HOURS_8 -> stringResource(R.string.conv_location_duration_8h)
}

/// Interactive MapLibre view backed by OpenStreetMap raster tiles (zero Google Play Services).
/// Properly manages the native [MapView] lifecycle, draws a pin marker at `(lat, lng)`, and
/// optionally draws a blue user-location dot at `(userLat, userLng)`.
@Composable
fun MapLibreMapView(
    lat: Double,
    lng: Double,
    zoom: Double = 15.0,
    recenterNonce: Int = 0,
    userLat: Double? = null,
    userLng: Double? = null,
    modifier: Modifier = Modifier,
) {
    val context = LocalContext.current
    val ready = remember(context) { MapLibreInit.ensure(context) }
    if (!ready) {
        // Fallback for environments where native MapLibre cannot load (e.g. JVM Robolectric tests).
        Box(
            modifier = modifier.background(Theme.colors.fieldFill),
            contentAlignment = Alignment.Center,
        ) {
            Icon(
                Icons.Filled.LocationOn,
                contentDescription = null,
                tint = Color(0xFFE53935),
                modifier = Modifier.size(36.dp),
            )
        }
        return
    }

    val latestUserCoords by rememberUpdatedState(
        if (userLat != null && userLng != null && LocationPayload.isValidCoordinate(userLat, userLng)) {
            userLat to userLng
        } else {
            null
        },
    )

    val lifecycleOwner = LocalLifecycleOwner.current
    val mapView = remember {
        MapView(context).apply {
            onCreate(null)
        }
    }

    DisposableEffect(lifecycleOwner, mapView) {
        val observer = LifecycleEventObserver { _, event ->
            when (event) {
                Lifecycle.Event.ON_START -> mapView.onStart()
                Lifecycle.Event.ON_RESUME -> mapView.onResume()
                Lifecycle.Event.ON_PAUSE -> mapView.onPause()
                Lifecycle.Event.ON_STOP -> mapView.onStop()
                Lifecycle.Event.ON_DESTROY -> mapView.onDestroy()
                else -> Unit
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        if (lifecycleOwner.lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED)) {
            mapView.onStart()
        }
        if (lifecycleOwner.lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)) {
            mapView.onResume()
        }
        onDispose {
            lifecycleOwner.lifecycle.removeObserver(observer)
            mapView.onPause()
            mapView.onStop()
            mapView.onDestroy()
        }
    }

    LaunchedEffect(mapView, lat, lng, zoom, recenterNonce) {
        mapView.getMapAsync { map ->
            val target = LatLng(lat, lng)
            val camera = CameraPosition.Builder()
                .target(target)
                .zoom(zoom)
                .build()
            map.moveCamera(CameraUpdateFactory.newCameraPosition(camera))

            val pinFeature = Feature.fromGeometry(Point.fromLngLat(lng, lat))
            val existingStyle = map.style
            if (existingStyle != null && existingStyle.isFullyLoaded) {
                existingStyle.getSourceAs<GeoJsonSource>(PIN_SOURCE_ID)?.setGeoJson(pinFeature)
            } else {
                map.setStyle(Style.Builder().fromJson(OSM_RASTER_STYLE_JSON)) { style ->
                    val userCollection = latestUserCoords?.let { (uLat, uLng) ->
                        FeatureCollection.fromFeature(Feature.fromGeometry(Point.fromLngLat(uLng, uLat)))
                    } ?: FeatureCollection.fromFeatures(emptyArray())
                    style.addSource(GeoJsonSource(USER_LOC_SOURCE_ID, userCollection))
                    style.addLayer(
                        CircleLayer(USER_LOC_PULSE_LAYER_ID, USER_LOC_SOURCE_ID).withProperties(
                            PropertyFactory.circleRadius(18f),
                            PropertyFactory.circleColor("#331976D2"),
                        ),
                    )
                    style.addLayer(
                        CircleLayer(USER_LOC_HALO_LAYER_ID, USER_LOC_SOURCE_ID).withProperties(
                            PropertyFactory.circleRadius(9.5f),
                            PropertyFactory.circleColor("#FFFFFF"),
                            PropertyFactory.circleStrokeColor("#33000000"),
                            PropertyFactory.circleStrokeWidth(1.5f),
                        ),
                    )
                    style.addLayer(
                        CircleLayer(USER_LOC_DOT_LAYER_ID, USER_LOC_SOURCE_ID).withProperties(
                            PropertyFactory.circleRadius(6.5f),
                            PropertyFactory.circleColor("#1976D2"),
                        ),
                    )

                    val source = GeoJsonSource(PIN_SOURCE_ID, pinFeature)
                    style.addSource(source)
                    style.addLayer(
                        CircleLayer(PIN_HALO_LAYER_ID, PIN_SOURCE_ID).withProperties(
                            PropertyFactory.circleRadius(12f),
                            PropertyFactory.circleColor("#FFFFFF"),
                            PropertyFactory.circleStrokeColor("#33000000"),
                            PropertyFactory.circleStrokeWidth(1.5f),
                        ),
                    )
                    style.addLayer(
                        CircleLayer(PIN_DOT_LAYER_ID, PIN_SOURCE_ID).withProperties(
                            PropertyFactory.circleRadius(8f),
                            PropertyFactory.circleColor("#E53935"),
                        ),
                    )
                }
            }
        }
    }

    LaunchedEffect(mapView, userLat, userLng) {
        mapView.getMapAsync { map ->
            val style = map.style
            if (style != null && style.isFullyLoaded) {
                val collection = if (userLat != null && userLng != null && LocationPayload.isValidCoordinate(userLat, userLng)) {
                    FeatureCollection.fromFeature(Feature.fromGeometry(Point.fromLngLat(userLng, userLat)))
                } else {
                    FeatureCollection.fromFeatures(emptyArray())
                }
                style.getSourceAs<GeoJsonSource>(USER_LOC_SOURCE_ID)?.setGeoJson(collection)
            }
        }
    }

    AndroidView(
        factory = { mapView },
        modifier = modifier,
    )
}

/// Inline OpenStreetMap preview card shown in a chat bubble for a shared or live location.
/// Tapping opens [LocationMapViewerDialog].
@Composable
fun LocationCardView(
    location: LocationPayload,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    liveState: LiveLocationState? = null,
    onStop: (() -> Unit)? = null,
) {
    val coords = liveState?.coordinates ?: location.coordinates ?: return
    val (lat, lng) = coords
    val isLive = location.isLive || liveState != null
    val nowMs = rememberLiveTick(active = isLive && (liveState?.isActive() ?: true))
    val isActiveLive = isLive && (liveState?.isActive(nowMs) ?: false)

    var snapshot by remember(location.id) { mutableStateOf(LocationSnapshotCache.cached(lat, lng)) }
    var loaded by remember(location.id) { mutableStateOf(snapshot != null) }

    LaunchedEffect(location.id, lat, lng) {
        val cached = LocationSnapshotCache.cached(lat, lng)
        if (cached != null) {
            snapshot = cached
            loaded = true
        } else {
            val rendered = LocationSnapshotCache.snapshot(lat, lng)
            if (rendered != null) snapshot = rendered
            loaded = true
        }
    }

    val shape = RoundedCornerShape(12.dp)
    val title = when {
        isLive && isActiveLive -> stringResource(R.string.conv_location_live_title)
        isLive -> stringResource(R.string.conv_location_live_ended)
        else -> location.displayLabel ?: stringResource(R.string.conv_shared_location)
    }
    val formattedCoords = liveState?.formattedCoordinates ?: location.formattedCoordinates
    val pinTint = if (isLive) Color(0xFF1976D2) else Color(0xFFE53935)

    Column(
        modifier = modifier
            .width(260.dp)
            .clip(shape)
            .border(1.dp, Theme.colors.divider, shape)
            .background(Theme.colors.fieldFill),
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .clickable(role = Role.Button, onClickLabel = stringResource(R.string.conv_location_open_map), onClick = onClick),
        ) {
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(148.dp)
                    .background(Theme.colors.fieldFill),
                contentAlignment = Alignment.Center,
            ) {
                val bmp = snapshot
                if (bmp != null) {
                    Image(
                        bitmap = bmp.asImageBitmap(),
                        contentDescription = title,
                        contentScale = ContentScale.Crop,
                        modifier = Modifier.fillMaxSize(),
                    )
                } else if (!loaded) {
                    CircularProgressIndicator(
                        modifier = Modifier.size(22.dp),
                        strokeWidth = 2.dp,
                        color = Theme.colors.secondaryText,
                    )
                }

                // Centered pin marker matching iOS LocationCardView.
                Box(
                    modifier = Modifier
                        .size(34.dp)
                        .clip(CircleShape)
                        .background(Color.White.copy(alpha = 0.92f)),
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(
                        Icons.Filled.LocationOn,
                        contentDescription = null,
                        tint = pinTint,
                        modifier = Modifier.size(26.dp),
                    )
                }

                if (isLive) {
                    Row(
                        modifier = Modifier
                            .align(Alignment.TopStart)
                            .padding(8.dp)
                            .clip(RoundedCornerShape(999.dp))
                            .background(Theme.colors.background.copy(alpha = 0.9f))
                            .border(0.75.dp, Theme.colors.divider, RoundedCornerShape(999.dp))
                            .padding(horizontal = 8.dp, vertical = 4.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(5.dp),
                    ) {
                        Box(
                            modifier = Modifier
                                .size(7.dp)
                                .clip(CircleShape)
                                .background(if (isActiveLive) Color(0xFF2E7D32) else Theme.colors.secondaryText),
                        )
                        Text(
                            text = liveBadgeLabel(liveState, nowMs),
                            style = MaterialTheme.typography.labelSmall,
                            fontWeight = FontWeight.SemiBold,
                            color = Theme.colors.text,
                            maxLines = 1,
                        )
                    }
                }

                Text(
                    text = "© OpenStreetMap",
                    style = MaterialTheme.typography.labelSmall,
                    color = Color.White,
                    modifier = Modifier
                        .align(Alignment.BottomEnd)
                        .padding(6.dp)
                        .clip(RoundedCornerShape(4.dp))
                        .background(Color.Black.copy(alpha = 0.55f))
                        .padding(horizontal = 5.dp, vertical = 1.dp),
                )
            }

            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .background(Theme.colors.background)
                    .padding(horizontal = 10.dp, vertical = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Column(Modifier.weight(1f)) {
                    Text(
                        text = title,
                        style = MaterialTheme.typography.labelLarge,
                        fontWeight = FontWeight.SemiBold,
                        color = Theme.colors.text,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    if (formattedCoords != null) {
                        Text(
                            text = formattedCoords,
                            style = MaterialTheme.typography.labelSmall,
                            color = Theme.colors.secondaryText,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
                Icon(
                    Icons.Filled.Map,
                    contentDescription = stringResource(R.string.conv_location_open_map),
                    tint = Theme.colors.secondaryText,
                    modifier = Modifier.size(18.dp),
                )
            }
        }

        if (isLive && onStop != null && isActiveLive) {
            HorizontalDivider(color = Theme.colors.divider)
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .background(Theme.colors.background)
                    .clickable(role = Role.Button, onClick = onStop)
                    .padding(vertical = 8.dp),
                contentAlignment = Alignment.Center,
            ) {
                Text(
                    text = stringResource(R.string.conv_location_stop_sharing),
                    style = MaterialTheme.typography.labelMedium,
                    fontWeight = FontWeight.SemiBold,
                    color = Theme.colors.destructive,
                )
            }
        }
    }
}

/// Full-screen interactive MapLibre map viewer for a shared or live location, with an icon button
/// to hand the pin off to the phone's installed maps app via Android's `geo:` intent.
@Composable
fun LocationMapViewerDialog(
    location: LocationPayload,
    sender: String,
    timeLabel: String?,
    onDismiss: () -> Unit,
    liveState: LiveLocationState? = null,
) {
    val coords = liveState?.coordinates ?: location.coordinates ?: return
    val (lat, lng) = coords
    val isLive = location.isLive || liveState != null
    val nowMs = rememberLiveTick(active = isLive && (liveState?.isActive() ?: true))
    val isActiveLive = isLive && (liveState?.isActive(nowMs) ?: false)
    val context = LocalContext.current
    var recenterNonce by remember { mutableIntStateOf(0) }
    var hasLocationPermission by remember { mutableStateOf(CurrentLocationFetcher.hasAnyPermission(context)) }
    var userFix by remember { mutableStateOf<LocationFix?>(null) }

    val permissionLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions(),
    ) { granted ->
        hasLocationPermission = granted[Manifest.permission.ACCESS_FINE_LOCATION] == true ||
            granted[Manifest.permission.ACCESS_COARSE_LOCATION] == true ||
            CurrentLocationFetcher.hasAnyPermission(context)
    }

    LaunchedEffect(Unit) {
        if (!hasLocationPermission) {
            permissionLauncher.launch(
                arrayOf(
                    Manifest.permission.ACCESS_FINE_LOCATION,
                    Manifest.permission.ACCESS_COARSE_LOCATION,
                ),
            )
        }
    }

    DisposableEffect(context, hasLocationPermission) {
        if (!hasLocationPermission) {
            userFix = null
            onDispose {}
        } else {
            val stop = CurrentLocationFetcher.observe(context) { fix -> userFix = fix }
            onDispose { stop?.invoke() }
        }
    }

    val updatedTimeLabel = remember(liveState?.updatedAt, timeLabel) {
        liveState?.updatedAt?.let { android.text.format.DateFormat.getTimeFormat(context).format(it) } ?: timeLabel
    }

    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(
            usePlatformDefaultWidth = false,
            decorFitsSystemWindows = false,
        ),
    ) {
        Box(Modifier.fillMaxSize().background(Theme.colors.background)) {
            MapLibreMapView(
                lat = lat,
                lng = lng,
                zoom = 15.5,
                recenterNonce = recenterNonce,
                userLat = userFix?.lat,
                userLng = userFix?.lng,
                modifier = Modifier.fillMaxSize(),
            )

            // Floating header card over the map, matching iOS LocationMapViewer.
            Surface(
                modifier = Modifier
                    .align(Alignment.TopCenter)
                    .fillMaxWidth()
                    .statusBarsPadding()
                    .padding(horizontal = 12.dp, vertical = 10.dp),
                shape = RoundedCornerShape(14.dp),
                color = Theme.colors.background.copy(alpha = 0.94f),
                shadowElevation = 4.dp,
            ) {
                Row(
                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Column(Modifier.weight(1f)) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                        ) {
                            Text(
                                text = location.displayLabel ?: sender,
                                style = MaterialTheme.typography.titleSmall,
                                fontWeight = FontWeight.SemiBold,
                                color = Theme.colors.text,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                            if (isLive) {
                                Row(
                                    modifier = Modifier
                                        .clip(RoundedCornerShape(999.dp))
                                        .background(Theme.colors.fieldFill)
                                        .padding(horizontal = 6.dp, vertical = 2.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(4.dp),
                                ) {
                                    Box(
                                        modifier = Modifier
                                            .size(6.dp)
                                            .clip(CircleShape)
                                            .background(if (isActiveLive) Color(0xFF2E7D32) else Theme.colors.secondaryText),
                                    )
                                    Text(
                                        text = liveBadgeLabel(liveState, nowMs),
                                        style = MaterialTheme.typography.labelSmall,
                                        fontWeight = FontWeight.SemiBold,
                                        color = if (isActiveLive) Theme.colors.text else Theme.colors.secondaryText,
                                        maxLines = 1,
                                    )
                                }
                            }
                        }
                        val subtitleParts = buildList {
                            if (location.displayLabel != null) add(sender)
                            if (!updatedTimeLabel.isNullOrBlank()) add(updatedTimeLabel)
                            (liveState?.formattedCoordinates ?: location.formattedCoordinates)?.let { add(it) }
                        }
                        if (subtitleParts.isNotEmpty()) {
                            Text(
                                text = subtitleParts.joinToString(" · "),
                                style = MaterialTheme.typography.labelSmall,
                                color = Theme.colors.secondaryText,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                    }

                    IconButton(onClick = { openInMapsApp(context, location, fallbackLabel = sender, liveState = liveState) }) {
                        Icon(
                            Icons.Filled.Map,
                            contentDescription = stringResource(R.string.conv_location_open_in_maps),
                            tint = Theme.colors.text,
                        )
                    }
                    IconButton(onClick = onDismiss) {
                        Icon(
                            Icons.Filled.Close,
                            contentDescription = stringResource(R.string.conv_close),
                            tint = Theme.colors.text,
                        )
                    }
                }
            }

            FloatingActionButton(
                onClick = { recenterNonce++ },
                containerColor = Theme.colors.background,
                contentColor = Theme.colors.text,
                modifier = Modifier
                    .align(Alignment.BottomEnd)
                    .padding(16.dp),
            ) {
                Icon(
                    Icons.Filled.MyLocation,
                    contentDescription = stringResource(R.string.conv_location_recenter),
                )
            }
        }
    }
}

/// Map confirmation preview before sending a one-time current location pin or starting
/// a live-location sharing session (15 min, 1 hour, or 8 hours).
/// Requests foreground location permission (`ACCESS_FINE_LOCATION` / `ACCESS_COARSE_LOCATION`)
/// and fetches a one-shot fix via standard AOSP [android.location.LocationManager].
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun LocationConfirmDialog(
    onDismiss: () -> Unit,
    onSend: suspend (LocationPayload) -> Boolean,
    isTribe: Boolean = false,
    tribeMessageAmountMsat: Long = 0L,
    onStartLive: (suspend (LocationFix, LiveLocationDuration) -> Boolean)? = null,
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var state by remember { mutableStateOf<ConfirmState>(ConfirmState.Locating) }
    var sending by remember { mutableStateOf(false) }
    var fetchNonce by remember { mutableIntStateOf(0) }
    var permissionRequested by remember { mutableStateOf(false) }
    var liveMode by remember { mutableStateOf(false) }
    var selectedDuration by remember { mutableStateOf(LiveLocationDuration.HOUR_1) }
    var pendingTribeConfirm by remember { mutableStateOf<Pair<LocationFix, LiveLocationDuration>?>(null) }

    fun submit(fix: LocationFix, isLive: Boolean, duration: LiveLocationDuration) {
        if (sending) return
        sending = true
        scope.launch {
            val ok = if (isLive && onStartLive != null) {
                onStartLive(fix, duration)
            } else {
                onSend(fix.toPayload())
            }
            sending = false
            if (ok) onDismiss()
        }
    }

    val permissionLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions(),
    ) { granted ->
        val hasAny = granted[Manifest.permission.ACCESS_FINE_LOCATION] == true ||
            granted[Manifest.permission.ACCESS_COARSE_LOCATION] == true ||
            CurrentLocationFetcher.hasAnyPermission(context)
        if (hasAny) {
            fetchNonce++
        } else {
            state = ConfirmState.Denied
        }
    }

    LaunchedEffect(fetchNonce) {
        if (!CurrentLocationFetcher.hasAnyPermission(context)) {
            if (!permissionRequested) {
                permissionRequested = true
                permissionLauncher.launch(
                    arrayOf(
                        Manifest.permission.ACCESS_FINE_LOCATION,
                        Manifest.permission.ACCESS_COARSE_LOCATION,
                    ),
                )
            } else {
                state = ConfirmState.Denied
            }
            return@LaunchedEffect
        }
        state = ConfirmState.Locating
        state = when (val result = CurrentLocationFetcher.fetch(context)) {
            is LocationFetchResult.Ready -> ConfirmState.Ready(result.fix)
            LocationFetchResult.PermissionDenied -> ConfirmState.Denied
            LocationFetchResult.ServicesDisabled -> ConfirmState.ServicesOff
            is LocationFetchResult.Failed -> ConfirmState.Failed(result.reason)
        }
    }

    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(
            usePlatformDefaultWidth = false,
            decorFitsSystemWindows = false,
        ),
    ) {
        Scaffold(
            containerColor = Theme.colors.background,
            topBar = {
                TopAppBar(
                    title = {
                        Text(
                            stringResource(R.string.conv_location_share_title),
                            style = MaterialTheme.typography.titleMedium,
                            fontWeight = FontWeight.SemiBold,
                            color = Theme.colors.text,
                        )
                    },
                    navigationIcon = {
                        IconButton(onClick = onDismiss) {
                            Icon(
                                Icons.Filled.Close,
                                contentDescription = stringResource(R.string.conv_close),
                                tint = Theme.colors.text,
                            )
                        }
                    },
                    colors = TopAppBarDefaults.topAppBarColors(containerColor = Theme.colors.background),
                )
            },
        ) { padding ->
            Box(Modifier.fillMaxSize().padding(padding)) {
                when (val current = state) {
                    ConfirmState.Locating -> {
                        Column(
                            modifier = Modifier.fillMaxSize(),
                            horizontalAlignment = Alignment.CenterHorizontally,
                            verticalArrangement = Arrangement.Center,
                        ) {
                            CircularProgressIndicator(color = Theme.colors.accent)
                            Spacer(Modifier.height(12.dp))
                            Text(
                                stringResource(R.string.conv_location_finding),
                                style = MaterialTheme.typography.bodyMedium,
                                color = Theme.colors.secondaryText,
                            )
                        }
                    }

                    ConfirmState.Denied -> {
                        LocationStatusPlaceholder(
                            icon = Icons.Filled.LocationOff,
                            title = stringResource(R.string.conv_location_permission_off),
                            body = stringResource(R.string.conv_location_permission_body),
                            primaryLabel = stringResource(R.string.conv_location_open_settings),
                            onPrimary = { openAppSettings(context) },
                            secondaryLabel = stringResource(R.string.conv_location_try_again),
                            onSecondary = {
                                permissionRequested = false
                                fetchNonce++
                            },
                        )
                    }

                    ConfirmState.ServicesOff -> {
                        LocationStatusPlaceholder(
                            icon = Icons.Filled.LocationOff,
                            title = stringResource(R.string.conv_location_services_off),
                            body = stringResource(R.string.conv_location_services_body),
                            primaryLabel = stringResource(R.string.conv_location_open_settings),
                            onPrimary = { openLocationSettings(context) },
                            secondaryLabel = stringResource(R.string.conv_location_try_again),
                            onSecondary = { fetchNonce++ },
                        )
                    }

                    is ConfirmState.Failed -> {
                        LocationStatusPlaceholder(
                            icon = Icons.Filled.Warning,
                            title = stringResource(R.string.conv_location_failed_title),
                            body = current.reason,
                            primaryLabel = stringResource(R.string.conv_location_try_again),
                            onPrimary = { fetchNonce++ },
                        )
                    }

                    is ConfirmState.Ready -> {
                        val fix = current.fix
                        Column(Modifier.fillMaxSize()) {
                            MapLibreMapView(
                                lat = fix.lat,
                                lng = fix.lng,
                                zoom = if (fix.isApproximate) 13.5 else 15.5,
                                modifier = Modifier.weight(1f).fillMaxWidth(),
                            )

                            Surface(
                                color = Theme.colors.background,
                                shadowElevation = 4.dp,
                            ) {
                                Column(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .padding(16.dp),
                                    verticalArrangement = Arrangement.spacedBy(12.dp),
                                ) {
                                    Row(
                                        modifier = Modifier.fillMaxWidth(),
                                        verticalAlignment = Alignment.CenterVertically,
                                    ) {
                                        Column(Modifier.weight(1f)) {
                                            Text(
                                                text = stringResource(
                                                    if (fix.isApproximate) R.string.conv_location_approximate
                                                    else R.string.conv_location_current,
                                                ),
                                                style = MaterialTheme.typography.titleSmall,
                                                fontWeight = FontWeight.SemiBold,
                                                color = Theme.colors.text,
                                            )
                                            val subtitle = fix.accuracyMeters?.takeIf { it > 0.0 }?.let { acc ->
                                                "${fix.formattedCoordinates} · ±${acc.roundToInt()} m"
                                            } ?: fix.formattedCoordinates
                                            Text(
                                                text = subtitle,
                                                style = MaterialTheme.typography.bodySmall,
                                                color = Theme.colors.secondaryText,
                                            )
                                        }
                                        IconButton(
                                            enabled = !sending,
                                            onClick = { fetchNonce++ },
                                        ) {
                                            Icon(
                                                Icons.Filled.Refresh,
                                                contentDescription = stringResource(R.string.conv_location_refresh),
                                                tint = Theme.colors.text,
                                            )
                                        }
                                    }

                                    if (onStartLive != null) {
                                        Row(
                                            modifier = Modifier
                                                .fillMaxWidth()
                                                .clip(RoundedCornerShape(10.dp))
                                                .background(Theme.colors.fieldFill)
                                                .padding(3.dp),
                                            horizontalArrangement = Arrangement.spacedBy(4.dp),
                                        ) {
                                            SegmentChip(
                                                label = stringResource(R.string.conv_location_mode_current),
                                                selected = !liveMode,
                                                onClick = { liveMode = false },
                                                modifier = Modifier.weight(1f),
                                            )
                                            SegmentChip(
                                                label = stringResource(R.string.conv_location_mode_live),
                                                selected = liveMode,
                                                onClick = { liveMode = true },
                                                modifier = Modifier.weight(1f),
                                            )
                                        }

                                        if (liveMode) {
                                            Row(
                                                modifier = Modifier
                                                    .fillMaxWidth()
                                                    .clip(RoundedCornerShape(10.dp))
                                                    .background(Theme.colors.fieldFill)
                                                    .padding(3.dp),
                                                horizontalArrangement = Arrangement.spacedBy(4.dp),
                                            ) {
                                                for (preset in LiveLocationDuration.entries) {
                                                    SegmentChip(
                                                        label = durationLabel(preset),
                                                        selected = selectedDuration == preset,
                                                        onClick = { selectedDuration = preset },
                                                        modifier = Modifier.weight(1f),
                                                    )
                                                }
                                            }

                                            if (isTribe && tribeMessageAmountMsat > 0L) {
                                                val estimate = TribeLiveCostEstimate.calculate(selectedDuration, tribeMessageAmountMsat)
                                                Row(
                                                    modifier = Modifier
                                                        .fillMaxWidth()
                                                        .clip(RoundedCornerShape(8.dp))
                                                        .background(Theme.colors.fieldFill)
                                                        .padding(horizontal = 10.dp, vertical = 8.dp),
                                                    verticalAlignment = Alignment.Top,
                                                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                                                ) {
                                                    Icon(
                                                        Icons.Filled.Bolt,
                                                        contentDescription = null,
                                                        tint = Theme.colors.accent,
                                                        modifier = Modifier.size(16.dp).padding(top = 2.dp),
                                                    )
                                                    Text(
                                                        text = stringResource(
                                                            R.string.conv_location_tribe_cost_notice,
                                                            estimate.pricePerMsgSats,
                                                            estimate.minSats,
                                                            estimate.maxSats,
                                                            durationLabel(selectedDuration),
                                                        ),
                                                        style = MaterialTheme.typography.labelSmall,
                                                        color = Theme.colors.secondaryText,
                                                    )
                                                }
                                            } else {
                                                Text(
                                                    text = stringResource(R.string.conv_location_live_background_note),
                                                    style = MaterialTheme.typography.labelSmall,
                                                    color = Theme.colors.secondaryText,
                                                )
                                            }
                                        }
                                    }

                                    Button(
                                        enabled = !sending,
                                        onClick = {
                                            if (sending) return@Button
                                            if (liveMode && onStartLive != null && isTribe && tribeMessageAmountMsat > 0L) {
                                                pendingTribeConfirm = fix to selectedDuration
                                            } else {
                                                submit(fix, liveMode && onStartLive != null, selectedDuration)
                                            }
                                        },
                                        modifier = Modifier.fillMaxWidth().height(48.dp),
                                    ) {
                                        if (sending) {
                                            CircularProgressIndicator(
                                                modifier = Modifier.size(18.dp),
                                                strokeWidth = 2.dp,
                                                color = MaterialTheme.colorScheme.onPrimary,
                                            )
                                        } else {
                                            Icon(
                                                if (liveMode && onStartLive != null) Icons.Filled.LocationOn else Icons.AutoMirrored.Filled.Send,
                                                contentDescription = null,
                                                modifier = Modifier.size(18.dp),
                                            )
                                        }
                                        Spacer(Modifier.width(8.dp))
                                        Text(
                                            stringResource(
                                                when {
                                                    liveMode && onStartLive != null -> R.string.conv_location_share_live
                                                    onStartLive != null -> R.string.conv_location_send_current
                                                    else -> R.string.conv_location_send
                                                },
                                            ),
                                            fontWeight = FontWeight.SemiBold,
                                        )
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
    }

    pendingTribeConfirm?.let { (fix, duration) ->
        TribeLiveLocationConfirmDialog(
            duration = duration,
            tribeMessageAmountMsat = tribeMessageAmountMsat,
            onDismiss = { pendingTribeConfirm = null },
            onConfirm = {
                pendingTribeConfirm = null
                submit(fix, isLive = true, duration = duration)
            },
        )
    }
}

/// Pure sat-spend estimate for sharing live location in a tribe, matching the tribe throttle
/// (every 60 s moving >= 25 m, every 3 min stationary, plus 1 start + 1 stop message).
data class TribeLiveCostEstimate(
    val pricePerMsgSats: Int,
    val minMsgs: Int,
    val maxMsgs: Int,
    val minSats: Int,
    val maxSats: Int,
) {
    companion object {
        fun calculate(duration: LiveLocationDuration, tribeMessageAmountMsat: Long): TribeLiveCostEstimate {
            val clamped = tribeMessageAmountMsat.coerceAtLeast(0L)
            val pricePerMsg = if (clamped == 0L) 0 else ((clamped - 1L) / 1_000L + 1L).toInt()
            val (minMsgs, maxMsgs) = duration.estimatedTribeMessageRange()
            return TribeLiveCostEstimate(
                pricePerMsgSats = pricePerMsg,
                minMsgs = minMsgs,
                maxMsgs = maxMsgs,
                minSats = minMsgs * pricePerMsg,
                maxSats = maxMsgs * pricePerMsg,
            )
        }
    }
}

/// Re-confirmation dialog shown before starting live-location sharing in a tribe so the user
/// explicitly approves the per-message sat cost, update cadence, and estimated total spend.
@Composable
fun TribeLiveLocationConfirmDialog(
    duration: LiveLocationDuration,
    tribeMessageAmountMsat: Long,
    onDismiss: () -> Unit,
    onConfirm: () -> Unit,
) {
    val estimate = remember(duration, tribeMessageAmountMsat) {
        TribeLiveCostEstimate.calculate(duration, tribeMessageAmountMsat)
    }
    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = Theme.colors.background,
        titleContentColor = Theme.colors.text,
        textContentColor = Theme.colors.secondaryText,
        title = {
            Text(
                text = stringResource(R.string.conv_location_tribe_confirm_title),
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.SemiBold,
            )
        },
        text = {
            Text(
                text = stringResource(
                    R.string.conv_location_tribe_confirm_body,
                    estimate.pricePerMsgSats,
                    durationLabel(duration),
                    estimate.minSats,
                    estimate.maxSats,
                    estimate.minMsgs,
                    estimate.maxMsgs,
                ),
                style = MaterialTheme.typography.bodyMedium,
            )
        },
        confirmButton = {
            TextButton(onClick = onConfirm) {
                Text(
                    text = stringResource(R.string.conv_location_share_live),
                    fontWeight = FontWeight.SemiBold,
                )
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text(text = stringResource(R.string.common_cancel))
            }
        },
    )
}

private sealed interface ConfirmState {
    data object Locating : ConfirmState
    data object Denied : ConfirmState
    data object ServicesOff : ConfirmState
    data class Failed(val reason: String) : ConfirmState
    data class Ready(val fix: LocationFix) : ConfirmState
}

@Composable
private fun LocationStatusPlaceholder(
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    title: String,
    body: String,
    primaryLabel: String,
    onPrimary: () -> Unit,
    secondaryLabel: String? = null,
    onSecondary: (() -> Unit)? = null,
) {
    Column(
        modifier = Modifier.fillMaxSize().padding(horizontal = 28.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center,
    ) {
        Icon(
            icon,
            contentDescription = null,
            tint = Theme.colors.secondaryText,
            modifier = Modifier.size(40.dp),
        )
        Spacer(Modifier.height(12.dp))
        Text(
            text = title,
            style = MaterialTheme.typography.titleMedium,
            fontWeight = FontWeight.SemiBold,
            color = Theme.colors.text,
            textAlign = TextAlign.Center,
        )
        Spacer(Modifier.height(6.dp))
        Text(
            text = body,
            style = MaterialTheme.typography.bodyMedium,
            color = Theme.colors.secondaryText,
            textAlign = TextAlign.Center,
        )
        Spacer(Modifier.height(18.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            Button(onClick = onPrimary) { Text(primaryLabel) }
            if (secondaryLabel != null && onSecondary != null) {
                OutlinedButton(onClick = onSecondary) { Text(secondaryLabel) }
            }
        }
    }
}

private fun openAppSettings(context: Context) {
    val intent = Intent(
        Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
        Uri.fromParts("package", context.packageName, null),
    )
    runCatching { context.startActivity(intent) }
}

private fun openLocationSettings(context: Context) {
    runCatching { context.startActivity(Intent(Settings.ACTION_LOCATION_SOURCE_SETTINGS)) }
}

@Composable
private fun SegmentChip(
    label: String,
    selected: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Surface(
        onClick = onClick,
        modifier = modifier.height(34.dp),
        shape = RoundedCornerShape(8.dp),
        color = if (selected) Theme.colors.background else Color.Transparent,
        shadowElevation = if (selected) 1.dp else 0.dp,
    ) {
        Box(contentAlignment = Alignment.Center, modifier = Modifier.padding(horizontal = 8.dp)) {
            Text(
                text = label,
                style = MaterialTheme.typography.labelMedium,
                fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium,
                color = if (selected) Theme.colors.text else Theme.colors.secondaryText,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

/// Top banner shown in a chat while this device is actively sharing live location in it.
@Composable
fun LiveLocationActiveBanner(
    session: ActiveLiveSession,
    onStop: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val nowMs = rememberLiveTick(active = true, intervalMs = 1_000L)
    val remainingSec = Math.ceil(session.remainingMillis(nowMs) / 1000.0).toInt().coerceAtLeast(0)
    val hours = remainingSec / 3600
    val mins = (remainingSec % 3600) / 60
    val secs = remainingSec % 60
    val clock = if (hours > 0) {
        String.format(Locale.US, "%d:%02d:%02d", hours, mins, secs)
    } else {
        String.format(Locale.US, "%d:%02d", mins, secs)
    }

    Column(modifier = modifier.fillMaxWidth().background(Theme.colors.fieldFill)) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Box(
                modifier = Modifier
                    .size(8.dp)
                    .clip(CircleShape)
                    .background(Color(0xFF2E7D32)),
            )
            Icon(
                Icons.Filled.LocationOn,
                contentDescription = null,
                tint = Color(0xFF2E7D32),
                modifier = Modifier.size(16.dp),
            )
            Column(Modifier.weight(1f)) {
                Text(
                    text = stringResource(R.string.conv_location_live_sharing),
                    style = MaterialTheme.typography.labelMedium,
                    fontWeight = FontWeight.SemiBold,
                    color = Theme.colors.text,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Text(
                    text = stringResource(R.string.conv_location_countdown_left, clock),
                    style = MaterialTheme.typography.labelSmall,
                    color = Theme.colors.secondaryText,
                    maxLines = 1,
                )
            }
            TextButton(
                onClick = onStop,
                colors = ButtonDefaults.textButtonColors(contentColor = Theme.colors.destructive),
            ) {
                Text(
                    text = stringResource(R.string.conv_location_stop),
                    fontWeight = FontWeight.SemiBold,
                )
            }
        }
        HorizontalDivider(color = Theme.colors.divider)
    }
}
