package com.sphinx.peel.transport.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class EnabledProtocolsSyncTest {
    @Test
    fun `wire format matches PeelCore JSON contract`() {
        val value = EnabledProtocols(
            protocols = listOf(MessagingProtocolID.SIGNAL, MessagingProtocolID.NOSTR),
            updatedAt = 1796999000000L,
        )
        val encoded = value.encode()
        assertEquals("""{"protocols":["signal","nostr"],"updatedAt":1796999000000}""", encoded)

        val decoded = EnabledProtocols.decode(encoded)
        assertEquals(value, decoded)
    }

    @Test
    fun `decode canonicalizes order, deduplicates, and ignores unknown ids`() {
        val raw = """{ "updatedAt": 1700000005000, "protocols": ["nostr", "unknown", "signal", "nostr"] }"""
        val decoded = EnabledProtocols.decode(raw)
        assertNotNull(decoded)
        assertEquals(listOf(MessagingProtocolID.SIGNAL, MessagingProtocolID.NOSTR), decoded!!.protocols)
        assertEquals(1700000005000L, decoded.updatedAt)
    }

    @Test
    fun `default empty state encodes to empty protocols array`() {
        assertEquals("""{"protocols":[],"updatedAt":0}""", EnabledProtocols.EMPTY.encode())
        assertTrue(EnabledProtocols.EMPTY.isEmpty)
        assertFalse(EnabledProtocols.EMPTY.isEnabled(MessagingProtocolID.SIGNAL))
        assertFalse(EnabledProtocols.EMPTY.isEnabled(MessagingProtocolID.NOSTR))
    }

    @Test
    fun `merge applies last-write-wins between local and remote`() {
        val localOlder = EnabledProtocols(listOf(MessagingProtocolID.SIGNAL), updatedAt = 1_000_000L)
        val remoteNewer = EnabledProtocols(listOf(MessagingProtocolID.SIGNAL, MessagingProtocolID.NOSTR), updatedAt = 2_000_000L)

        val takeRemote = EnabledProtocolsSync.merge(localOlder, remoteNewer.encode(), 2_000L)
        assertTrue(takeRemote.changedLocal)
        assertFalse(takeRemote.shouldUpload)
        assertEquals(remoteNewer, takeRemote.local)

        val localNewer = EnabledProtocols(emptyList(), updatedAt = 3_000_000L)
        val pushLocal = EnabledProtocolsSync.merge(localNewer, remoteNewer.encode(), 2_000L)
        assertFalse(pushLocal.changedLocal)
        assertTrue(pushLocal.shouldUpload)
        assertEquals(localNewer, pushLocal.local)
        assertEquals(3_000L, pushLocal.dateSeconds)
    }

    @Test
    fun `one-time upgrade seeding auto-enables pre-existing linked Signal or Nostr once`() {
        // Fresh account: nothing linked -> stays null (pure Sphinx).
        assertNull(
            EnabledProtocolsSync.migrateExistingProtocolsIfNeeded(
                current = null,
                alreadyMigrated = false,
                hasLinkedSignal = false,
                hasConnectedNostr = false,
                nowMs = 5_000L,
            ),
        )

        // Existing Signal user upgrading -> seeds ["signal"].
        val seededSignal = EnabledProtocolsSync.migrateExistingProtocolsIfNeeded(
            current = null,
            alreadyMigrated = false,
            hasLinkedSignal = true,
            hasConnectedNostr = false,
            nowMs = 5_000L,
        )
        assertEquals(EnabledProtocols(listOf(MessagingProtocolID.SIGNAL), 5_000L), seededSignal)

        // Existing Signal + Nostr user upgrading -> seeds ["signal", "nostr"].
        val seededBoth = EnabledProtocolsSync.migrateExistingProtocolsIfNeeded(
            current = null,
            alreadyMigrated = false,
            hasLinkedSignal = true,
            hasConnectedNostr = true,
            nowMs = 6_000L,
        )
        assertEquals(
            EnabledProtocols(listOf(MessagingProtocolID.SIGNAL, MessagingProtocolID.NOSTR), 6_000L),
            seededBoth,
        )

        // Already migrated -> never re-seeds.
        assertNull(
            EnabledProtocolsSync.migrateExistingProtocolsIfNeeded(
                current = EnabledProtocols.EMPTY,
                alreadyMigrated = true,
                hasLinkedSignal = true,
                hasConnectedNostr = true,
                nowMs = 7_000L,
            ),
        )
    }
}
