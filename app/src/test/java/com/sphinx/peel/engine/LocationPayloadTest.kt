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

    private fun locationRow(
        id: Long = 1L,
        uuid: String = "u-$id",
        chat: String = "02dm",
        fromMe: Boolean = false,
        senderAlias: String? = null,
        serverIndex: Long? = id,
        payload: LocationPayload,
        status: String? = null,
    ): com.sphinx.peel.storage.MessageRow {
        val rawBody = body(content = payload.fallbackText, metadata = payload.metadataJson())
        val sender = senderAlias?.let { JSONObject().put("alias", it).toString() }
        return com.sphinx.peel.storage.MessageRow(
            id = id,
            uuid = uuid,
            serverIndex = serverIndex,
            type = TEXT_MESSAGE_TYPE,
            chat = chat,
            fromMe = fromMe,
            sender = sender,
            body = rawBody,
            msat = null,
            timestamp = payload.ts,
            tag = if (fromMe) "tag-$uuid" else null,
            paymentHash = null,
            status = status,
        )
    }

    @Test
    fun `folds live updates and stop in DM`() {
        val t0 = 1_735_000_000_000L
        val expires = t0 + 3_600_000L
        val start = locationRow(
            id = 1,
            payload = LocationPayload.liveStart(id = "s1", lat = 37.7749, lng = -122.4194, accuracy = 15.0, ts = t0, expiresAt = expires, seq = 0),
        )
        val u1 = locationRow(
            id = 2,
            payload = LocationPayload.liveUpdate(id = "s1", lat = 37.7755, lng = -122.4180, accuracy = 10.0, ts = t0 + 30_000L, seq = 1),
        )
        val u2 = locationRow(
            id = 3,
            payload = LocationPayload.liveUpdate(id = "s1", lat = 37.7760, lng = -122.4170, accuracy = 8.0, ts = t0 + 60_000L, seq = 2),
        )
        val stop = locationRow(
            id = 4,
            payload = LocationPayload.liveStop(id = "s1", ts = t0 + 90_000L, seq = 3),
        )

        val active = LiveLocationState.fold(listOf(start, u2, u1), inTribe = false)
        val sActive = active["s1"]
        assertNotNull(sActive)
        assertEquals(37.7760, sActive!!.lat, 1e-6)
        assertEquals(-122.4170, sActive.lng, 1e-6)
        assertEquals(2, sActive.latestSeq)
        assertFalse(sActive.stopped)
        assertTrue(sActive.isActive(t0 + 120_000L))
        assertEquals("Live · 30 min left", sActive.statusText(t0 + 1_800_000L))

        val ended = LiveLocationState.fold(listOf(start, u1, u2, stop), inTribe = false)
        val sEnded = ended["s1"]
        assertNotNull(sEnded)
        assertEquals(37.7760, sEnded!!.lat, 1e-6)
        assertEquals(3, sEnded.latestSeq)
        assertTrue(sEnded.stopped)
        assertFalse(sEnded.isActive(t0 + 120_000L))
        assertEquals("Live location ended", sEnded.statusText(t0 + 120_000L))
    }

    @Test
    fun `rejects sender spoofing, out-of-order seq, and expired updates`() {
        val t0 = 1_735_000_000_000L
        val expires = t0 + 900_000L // 15 min

        val startPayload = LocationPayload.liveStart(
            id = "tribe-sess", lat = 37.77, lng = -122.41, ts = t0, expiresAt = expires, seq = 0,
        )
        val startMsg = locationRow(
            id = 1, chat = "02tribe", fromMe = false, senderAlias = "Alice", payload = startPayload,
        )
        var state = LiveLocationState.fromStart(startPayload, startMsg, inTribe = true)!!

        // Spoofed update from Bob in the same tribe -> rejected
        val spoofTribe = LocationPayload.liveUpdate(id = "tribe-sess", lat = 10.0, lng = 20.0, ts = t0 + 30_000L, seq = 1)
        val spoofTribeMsg = locationRow(id = 2, chat = "02tribe", fromMe = false, senderAlias = "Bob", payload = spoofTribe)
        assertNull(state.apply(spoofTribeMsg, spoofTribe, inTribe = true))

        // Spoofed update with fromMe flipped -> rejected
        val spoofFromMeMsg = locationRow(id = 3, chat = "02tribe", fromMe = true, senderAlias = "Alice", payload = spoofTribe)
        assertNull(state.apply(spoofFromMeMsg, spoofTribe, inTribe = true))

        // Spoofed update from a different chat -> rejected
        val spoofChatMsg = locationRow(id = 4, chat = "02other", fromMe = false, senderAlias = "Alice", payload = spoofTribe)
        assertNull(state.apply(spoofChatMsg, spoofTribe, inTribe = true))

        // Valid update from Alice at seq 2 -> accepted
        val valid2 = LocationPayload.liveUpdate(id = "tribe-sess", lat = 37.78, lng = -122.42, ts = t0 + 60_000L, seq = 2)
        val valid2Msg = locationRow(id = 5, chat = "02tribe", fromMe = false, senderAlias = "Alice", payload = valid2)
        state = state.apply(valid2Msg, valid2, inTribe = true)!!
        assertEquals(2, state.latestSeq)
        assertEquals(37.78, state.lat, 1e-6)

        // Out-of-order seq 1 and duplicate seq 2 -> rejected
        val stale1 = LocationPayload.liveUpdate(id = "tribe-sess", lat = 37.70, lng = -122.40, ts = t0 + 30_000L, seq = 1)
        val stale1Msg = locationRow(id = 6, chat = "02tribe", fromMe = false, senderAlias = "Alice", payload = stale1)
        assertNull(state.apply(stale1Msg, stale1, inTribe = true))
        assertNull(state.apply(valid2Msg, valid2, inTribe = true))

        // Within 60s clock-skew grace past expires_at -> accepted
        val withinGrace = LocationPayload.liveUpdate(id = "tribe-sess", lat = 37.79, lng = -122.43, ts = expires + 59_000L, seq = 3)
        val graceMsg = locationRow(id = 7, chat = "02tribe", fromMe = false, senderAlias = "Alice", payload = withinGrace)
        state = state.apply(graceMsg, withinGrace, inTribe = true)!!
        assertEquals(3, state.latestSeq)

        // Beyond 60s grace past expires_at -> rejected
        val expired = LocationPayload.liveUpdate(id = "tribe-sess", lat = 37.80, lng = -122.44, ts = expires + 61_000L, seq = 4)
        val expiredMsg = locationRow(id = 8, chat = "02tribe", fromMe = false, senderAlias = "Alice", payload = expired)
        assertNull(state.apply(expiredMsg, expired, inTribe = true))
        assertFalse(state.isActive(expires))
    }

    @Test
    fun `throttle enforces DM and tribe cadences and haversine distance`() {
        val dm = LiveLocationThrottle.forChat(isTribe = false)
        assertFalse(dm.shouldSend(elapsedMs = 29_000L, distanceMeters = 50.0))
        assertFalse(dm.shouldSend(elapsedMs = 30_000L, distanceMeters = 19.0))
        assertTrue(dm.shouldSend(elapsedMs = 30_000L, distanceMeters = 20.0))
        assertTrue(dm.shouldSend(elapsedMs = 120_000L, distanceMeters = 0.0))
        assertFalse(dm.shouldSend(elapsedMs = 119_000L, distanceMeters = 0.0))

        val tribe = LiveLocationThrottle.forChat(isTribe = true)
        assertFalse(tribe.shouldSend(elapsedMs = 59_000L, distanceMeters = 100.0))
        assertFalse(tribe.shouldSend(elapsedMs = 60_000L, distanceMeters = 24.0))
        assertTrue(tribe.shouldSend(elapsedMs = 60_000L, distanceMeters = 25.0))
        assertTrue(tribe.shouldSend(elapsedMs = 180_000L, distanceMeters = 0.0))
        assertFalse(tribe.shouldSend(elapsedMs = 179_000L, distanceMeters = 0.0))

        assertEquals(0.0, LiveLocationThrottle.distanceMeters(37.7749, -122.4194, 37.7749, -122.4194), 1e-6)
        // ~111 m per 0.001 degree latitude
        val approx111m = LiveLocationThrottle.distanceMeters(37.7749, -122.4194, 37.7759, -122.4194)
        assertTrue(approx111m in 105.0..115.0)
    }

    @Test
    fun `hidden live events are excluded from timeline, unread, preview, search, and auto-resend`() {
        val context = androidx.test.core.app.ApplicationProvider.getApplicationContext<android.content.Context>()
        val storage = com.sphinx.peel.storage.Storage(context, "live-loc-${System.nanoTime()}")
        val dm = "02dm"
        val tribe = "02tribe"
        storage.upsertContact(dm, "Alice", null, isTribe = false, ready = true)
        storage.upsertContact(tribe, "Builders", null, isTribe = true, ready = true)

        val t0 = 1_735_000_000_000L
        val expires = t0 + 3_600_000L

        val dmStart = locationRow(
            id = 1, uuid = "dm-live", chat = dm, fromMe = false, serverIndex = 10,
            payload = LocationPayload.liveStart(id = "dm-s1", lat = 37.7749, lng = -122.4194, ts = t0, expiresAt = expires, seq = 0),
        )
        val dmUpdate = locationRow(
            id = 2, uuid = "dm-u1", chat = dm, fromMe = false, serverIndex = 11,
            payload = LocationPayload.liveUpdate(id = "dm-s1", lat = 37.7759, lng = -122.4184, ts = t0 + 30_000L, seq = 1),
        )
        val dmStop = locationRow(
            id = 3, uuid = "dm-stop", chat = dm, fromMe = false, serverIndex = 12,
            payload = LocationPayload.liveStop(id = "dm-s1", ts = t0 + 60_000L, seq = 2),
        )
        val tribeStart = locationRow(
            id = 4, uuid = "tr-live", chat = tribe, fromMe = false, senderAlias = "Alice", serverIndex = 20,
            payload = LocationPayload.liveStart(id = "tr-s1", lat = 40.7128, lng = -74.0060, ts = t0, expiresAt = expires, seq = 0),
        )
        val tribeUpdate = locationRow(
            id = 5, uuid = "tr-u1", chat = tribe, fromMe = false, senderAlias = "Alice", serverIndex = 21,
            payload = LocationPayload.liveUpdate(id = "tr-s1", lat = 40.7138, lng = -74.0050, ts = t0 + 60_000L, seq = 1),
        )

        storage.insertMessages(listOf(dmStart, dmUpdate, dmStop, tribeStart, tribeUpdate))

        // Timeline visibility
        assertTrue(ChatTimeline.isShownInChat(dmStart))
        assertFalse(ChatTimeline.isShownInChat(dmUpdate))
        assertFalse(ChatTimeline.isShownInChat(dmStop))
        assertTrue(ChatTimeline.isShownInChat(tribeStart))
        assertFalse(ChatTimeline.isShownInChat(tribeUpdate))

        // Unread counts and conversation previews: only the `live` start counts and previews as "Live location".
        val conversations = storage.conversations().associateBy { it.chat }
        val dmConv = conversations[dm]!!
        val tribeConv = conversations[tribe]!!
        assertEquals(1L, dmConv.unread)
        assertEquals(1L, tribeConv.unread)
        assertEquals(10L, dmConv.newestIncoming)
        assertEquals(20L, tribeConv.newestIncoming)
        assertEquals(
            "Live location",
            ConversationPreview.line(
                dmConv.previewType, dmConv.previewBody, dmConv.previewDeleted,
                dmConv.previewFromMe, dmConv.isTribe, dmConv.previewSender,
            ),
        )
        assertEquals(
            "Alice: Live location",
            ConversationPreview.line(
                tribeConv.previewType, tribeConv.previewBody, tribeConv.previewDeleted,
                tribeConv.previewFromMe, tribeConv.isTribe, tribeConv.previewSender,
            ),
        )

        // Search excludes hidden `live_update` and `live_stop` rows
        val searchHits = storage.searchMessages(MessageQuery.parse("Live location"), dm)
        assertEquals(listOf("dm-live"), searchHits.map { it.uuid })

        // Auto-resend excludes `live_update` but allows `live` start
        val now = t0 + 90_000L
        val failedUpdate = locationRow(
            id = 6, uuid = "own-u1", chat = dm, fromMe = true, status = SendStatus.FAILED.raw,
            payload = LocationPayload.liveUpdate(id = "own-s1", lat = 37.77, lng = -122.41, ts = t0 + 30_000L, seq = 1),
        )
        val failedStart = locationRow(
            id = 7, uuid = "own-s1", chat = dm, fromMe = true, status = SendStatus.FAILED.raw,
            payload = LocationPayload.liveStart(id = "own-s1", lat = 37.77, lng = -122.41, ts = t0 + 30_000L, expiresAt = expires, seq = 0),
        )
        assertFalse(SendRetry.isAutoResendable(failedUpdate, now))
        assertTrue(SendRetry.isAutoResendable(failedStart, now))
    }
}
