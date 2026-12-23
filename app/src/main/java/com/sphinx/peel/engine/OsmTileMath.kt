package com.sphinx.peel.engine

import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.floor
import kotlin.math.ln
import kotlin.math.tan

/// Pure Web Mercator (EPSG:3857) slippy-tile math for OpenStreetMap static card previews.
/// JVM-tested; zero Android or Play Services dependencies.
object OsmTileMath {
    const val TILE_SIZE = 256
    private const val MAX_MERCATOR_LAT = 85.05112878

    /// Fractional tile coordinates `(tileX, tileY)` at integer [zoom] for `(lat, lng)`.
    /// Clamps latitude to the Web Mercator domain `[-85.05112878, 85.05112878]`.
    fun latLngToTile(lat: Double, lng: Double, zoom: Int): Pair<Double, Double> {
        val clampedLat = lat.coerceIn(-MAX_MERCATOR_LAT, MAX_MERCATOR_LAT)
        val n = (1 shl zoom).toDouble()
        val x = (((lng + 180.0) / 360.0) * n).coerceIn(0.0, n - 1e-9)
        val latRad = clampedLat * PI / 180.0
        val y = ((1.0 - ln(tan(latRad) + 1.0 / cos(latRad)) / PI) / 2.0 * n).coerceIn(0.0, n - 1e-9)
        return x to y
    }

    /// Wraps [x] horizontally modulo `2^zoom`, returning `null` if [y] is outside `[0, 2^zoom)`.
    fun normalizedTile(zoom: Int, x: Int, y: Int): Pair<Int, Int>? {
        val n = 1 shl zoom
        if (y < 0 || y >= n) return null
        val wrappedX = ((x % n) + n) % n
        return wrappedX to y
    }

    /// Standard OpenStreetMap HTTPS tile URL for `(zoom, x, y)`.
    fun tileUrl(zoom: Int, x: Int, y: Int): String =
        "https://tile.openstreetmap.org/$zoom/$x/$y.png"

    /// Returns the integer tile index containing a fractional tile coordinate.
    fun tileIndex(fractional: Double): Int = floor(fractional).toInt()
}
