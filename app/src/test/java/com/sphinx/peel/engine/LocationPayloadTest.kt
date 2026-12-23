package com.sphinx.peel.engine

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/// `LocationPayload` wire format and `OsmTileMath`: mirrors PeelCore's `LocationPayloadTests`.
@RunWith(RobolectricTestRunner::class)
class LocationPayloadTest {
    private fun body(content: String = "Shared location: 37.7749, -122.4194", metadata: String): String =
        JSONObject().put("content", content).put("metadata", metadata).toString()

    @Test
    fun `static pin round-trips through metadata and body without colliding with control messages`() {
        val pin = LocationPayload.staticPin(
            id = "550e8400-e29b-41d4-a716-446655440000",
            lat = 37.774929,
            lng = -122.419416,
            accuracy = 12.5,
            label = "Ferry Building",
            ts = 1_735_000_000_000L,
        )
        assertTrue(pin.isValid)
        val metadata = pin.metadataJson()
        assertEquals(pin, LocationPayload.readMetadata(metadata))

        val rawBody = body(content = pin.fallbackText, metadata = metadata)
        assertEquals(pin, LocationPayload.read(rawBody))
        assertEquals(pin, LocationPayload.fromMessage(TEXT_MESSAGE_TYPE, deleted = false, body = rawBody))
        assertNull(LocationPayload.fromMessage(TEXT_MESSAGE_TYPE, deleted = true, body = rawBody))
        assertNull(LocationPayload.fromMessage(ATTACHMENT_MESSAGE_TYPE, deleted = false, body = rawBody))
        assertNull(ControlMessage.read(rawBody))
    }

    @Test
    fun `coexists with tz in metadata both ways`() {
        val pin = LocationPayload.staticPin(
            id = "loc-tz-1",
            lat = 40.7128,
            lng = -74.0060,
            ts = 1_735_000_000_000L,
        )
        // Location merged onto existing tz metadata
        val tzBase = JSONObject().put("tz", "GMT-5").toString()
        val mergedMeta = pin.metadataJson(baseMetadata = tzBase)
        val rawBody1 = body(content = pin.fallbackText, metadata = mergedMeta)
        assertEquals(pin, LocationPayload.read(rawBody1))
        assertEquals("GMT-5", TimeZones.sent(rawBody1))

        // TimeZones.setting preserves existing location metadata
        val rawObj = JSONObject().put("content", pin.fallbackText).put("metadata", pin.metadataJson())
        val withTz = TimeZones.setting("GMT+2", rawObj).toString()
        assertEquals(pin, LocationPayload.read(withTz))
        assertEquals("GMT+2", TimeZones.sent(withTz))
    }

    @Test
    fun `forward-compatible live kinds decode cleanly`() {
        val liveJson = """
            {"peel":{"v":1,"location":{"kind":"live","id":"sess-1","lat":37.7749,"lng":-122.4194,"accuracy":8.0,"ts":1735000000000,"expires_at":1735003600000,"seq":0}}}
        """.trimIndent()
        val live = LocationPayload.readMetadata(liveJson)
        assertNotNull(live)
        assertEquals(LocationPayload.Kind.LIVE, live?.kind)
        assertEquals("sess-1", live?.id)
        assertEquals(1_735_003_600_000L, live?.expiresAt)
        assertEquals(0, live?.seq)

        val updateJson = """
            {"peel":{"v":1,"location":{"kind":"live_update","id":"sess-1","lat":37.7755,"lng":-122.4180,"ts":1735000030000,"seq":1}}}
        """.trimIndent()
        val update = LocationPayload.readMetadata(updateJson)
        assertNotNull(update)
        assertEquals(LocationPayload.Kind.LIVE_UPDATE, update?.kind)
        assertEquals(1, update?.seq)

        val stopJson = """
            {"peel":{"v":1,"location":{"kind":"live_stop","id":"sess-1","ts":1735000120000,"seq":4}}}
        """.trimIndent()
        val stop = LocationPayload.readMetadata(stopJson)
        assertNotNull(stop)
        assertEquals(LocationPayload.Kind.LIVE_STOP, stop?.kind)
        assertNull(stop?.lat)
        assertNull(stop?.lng)
        assertEquals(4, stop?.seq)
    }

    @Test
    fun `rejects out-of-bounds, non-finite, and malformed payloads`() {
        assertFalse(LocationPayload.isValidCoordinate(90.0001, 0.0))
        assertFalse(LocationPayload.isValidCoordinate(-90.0001, 0.0))
        assertFalse(LocationPayload.isValidCoordinate(0.0, 180.0001))
        assertFalse(LocationPayload.isValidCoordinate(0.0, -180.0001))
        assertFalse(LocationPayload.isValidCoordinate(Double.NaN, 0.0))
        assertFalse(LocationPayload.isValidCoordinate(0.0, Double.POSITIVE_INFINITY))
        assertTrue(LocationPayload.isValidCoordinate(90.0, 180.0))
        assertTrue(LocationPayload.isValidCoordinate(-90.0, -180.0))

        // Out-of-range coordinates in JSON
        assertNull(LocationPayload.readMetadata("""{"peel":{"v":1,"location":{"kind":"static","id":"a","lat":91,"lng":0,"ts":1}}}"""))
        assertNull(LocationPayload.readMetadata("""{"peel":{"v":1,"location":{"kind":"static","id":"a","lat":0,"lng":-181,"ts":1}}}"""))
        // Missing required fields
        assertNull(LocationPayload.readMetadata("""{"peel":{"v":1,"location":{"kind":"static","id":"  ","lat":10,"lng":20,"ts":1}}}"""))
        assertNull(LocationPayload.readMetadata("""{"peel":{"v":1,"location":{"kind":"live","id":"a","lat":10,"lng":20,"ts":1,"seq":0}}}"""))
        assertNull(LocationPayload.readMetadata("""{"peel":{"v":1,"location":{"kind":"live_update","id":"a","lat":10,"lng":20,"ts":1}}}"""))
        assertNull(LocationPayload.readMetadata("""{"peel":{"v":1,"location":{"kind":"live_stop","id":"a","ts":1}}}"""))
        // Negative accuracy or seq
        assertNull(LocationPayload.readMetadata("""{"peel":{"v":1,"location":{"kind":"static","id":"a","lat":10,"lng":20,"accuracy":-1,"ts":1}}}"""))
        assertNull(LocationPayload.readMetadata("""{"peel":{"v":1,"location":{"kind":"live_stop","id":"a","ts":1,"seq":-1}}}"""))
        // Unsupported version or unknown kind
        assertNull(LocationPayload.readMetadata("""{"peel":{"v":2,"location":{"kind":"static","id":"a","lat":10,"lng":20,"ts":1}}}"""))
        assertNull(LocationPayload.readMetadata("""{"peel":{"v":1,"location":{"kind":"teleport","id":"a","lat":10,"lng":20,"ts":1}}}"""))
        // Wrong JSON types
        assertNull(LocationPayload.readMetadata("""{"peel":{"v":1,"location":{"kind":"static","id":"a","lat":"37.7","lng":-122.4,"ts":1}}}"""))
        // Encoding invalid payload throws
        val invalid = LocationPayload(kind = LocationPayload.Kind.STATIC, id = "a", lat = 95.0, lng = 0.0, ts = 1L)
        assertTrue(runCatching { invalid.metadataJson() }.isFailure)
    }

    @Test
    fun `fallback text, preview text, and geo URI format cleanly`() {
        val pin = LocationPayload.staticPin(id = "p1", lat = 37.774929, lng = -122.419416, ts = 1L)
        assertEquals("Shared location: 37.7749, -122.4194", pin.fallbackText)
        assertEquals("Shared location", pin.previewText)
        assertEquals("geo:37.774929,-122.419416?q=37.774929,-122.419416", pin.geoUri())
        assertEquals("geo:37.774929,-122.419416?q=37.774929,-122.419416(Alice)", pin.geoUri("Alice"))

        val labeled = LocationPayload.staticPin(id = "p2", lat = 37.774929, lng = -122.419416, label = "Ferry Building", ts = 1L)
        assertEquals("Shared location (Ferry Building): 37.7749, -122.4194", labeled.fallbackText)
        assertEquals("geo:37.774929,-122.419416?q=37.774929,-122.419416(Ferry%20Building)", labeled.geoUri("Alice"))

        val stop = LocationPayload(kind = LocationPayload.Kind.LIVE_STOP, id = "s1", ts = 1L, seq = 2)
        assertEquals("Live location ended", stop.fallbackText)
        assertNull(stop.geoUri())
    }

    @Test
    fun `osm tile math maps origin and clamps poles`() {
        val (x0, y0) = OsmTileMath.latLngToTile(0.0, 0.0, zoom = 1)
        assertEquals(1.0, x0, 1e-6)
        assertEquals(1.0, y0, 1e-6)

        val (xPole, yPole) = OsmTileMath.latLngToTile(90.0, 0.0, zoom = 15)
        assertTrue(xPole.isFinite() && yPole.isFinite())
        assertEquals(0, OsmTileMath.tileIndex(yPole))

        assertEquals(3 to 1, OsmTileMath.normalizedTile(zoom = 2, x = -1, y = 1))
        assertEquals(0 to 1, OsmTileMath.normalizedTile(zoom = 2, x = 4, y = 1))
        assertNull(OsmTileMath.normalizedTile(zoom = 2, x = 0, y = -1))
        assertNull(OsmTileMath.normalizedTile(zoom = 2, x = 0, y = 4))
        assertEquals("https://tile.openstreetmap.org/15/5242/12663.png", OsmTileMath.tileUrl(15, 5242, 12663))
    }
}
