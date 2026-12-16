package com.sphinx.peel.transport.core

import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ProtocolRegistryTest {
    private class FakePlugin(
        override val descriptor: MessagingPluginDescriptor,
    ) : MessagingPlugin {
        var activateCount = 0
        var deactivateCount = 0
        var deactivateAndWipeCount = 0
        var lastContext: MessagingPluginContext? = null

        override var isActive: Boolean = false
            private set

        override suspend fun activate(context: MessagingPluginContext) {
            activateCount++
            lastContext = context
            isActive = true
        }

        override suspend fun deactivate() {
            deactivateCount++
            isActive = false
        }

        override suspend fun deactivateAndWipe() {
            deactivateAndWipeCount++
            isActive = false
        }
    }

    @Test
    fun `disabled protocols are never instantiated or activated`() = runBlocking {
        val registry = ProtocolRegistry()
        var signalCreated = 0
        var nostrCreated = 0

        registry.register(MessagingPluginDescriptor.SIGNAL) {
            signalCreated++
            FakePlugin(MessagingPluginDescriptor.SIGNAL)
        }
        registry.register(MessagingPluginDescriptor.NOSTR) {
            nostrCreated++
            FakePlugin(MessagingPluginDescriptor.NOSTR)
        }

        assertEquals(2, registry.descriptors().size)
        registry.syncEnabled(emptySet(), contextProvider = { MessagingPluginContext() })

        assertEquals(0, signalCreated)
        assertEquals(0, nostrCreated)
        assertTrue(registry.activeIds().isEmpty())
        assertNull(registry.activePlugin(MessagingProtocolID.SIGNAL))
        assertNull(registry.activePlugin(MessagingProtocolID.NOSTR))
    }

    @Test
    fun `enabling one protocol activates only that plugin and leaves others unloaded`() = runBlocking {
        val registry = ProtocolRegistry()
        var signalPlugin: FakePlugin? = null
        var nostrCreated = 0

        registry.register(MessagingPluginDescriptor.SIGNAL) {
            FakePlugin(MessagingPluginDescriptor.SIGNAL).also { signalPlugin = it }
        }
        registry.register(MessagingPluginDescriptor.NOSTR) {
            nostrCreated++
            FakePlugin(MessagingPluginDescriptor.NOSTR)
        }

        val ctx = MessagingPluginContext(relayBaseUrl = "https://home.example", relayToken = "tok")
        registry.syncEnabled(setOf(MessagingProtocolID.SIGNAL), contextProvider = { ctx })

        assertNotNull(signalPlugin)
        assertEquals(1, signalPlugin!!.activateCount)
        assertEquals(ctx, signalPlugin!!.lastContext)
        assertTrue(signalPlugin!!.isActive)
        assertEquals(0, nostrCreated)
        assertEquals(setOf(MessagingProtocolID.SIGNAL), registry.activeIds())
        assertEquals(setOf(MessagingProtocolID.SIGNAL), registry.activeIdsFlow.value)
    }

    @Test
    fun `removing a protocol calls deactivateAndWipe and removes it from active set`() = runBlocking {
        val registry = ProtocolRegistry()
        val signalPlugin = FakePlugin(MessagingPluginDescriptor.SIGNAL)
        val nostrPlugin = FakePlugin(MessagingPluginDescriptor.NOSTR)

        registry.register(MessagingPluginDescriptor.SIGNAL) { signalPlugin }
        registry.register(MessagingPluginDescriptor.NOSTR) { nostrPlugin }

        registry.syncEnabled(
            setOf(MessagingProtocolID.SIGNAL, MessagingProtocolID.NOSTR),
            contextProvider = { MessagingPluginContext() },
        )
        assertEquals(setOf(MessagingProtocolID.SIGNAL, MessagingProtocolID.NOSTR), registry.activeIds())

        registry.disableAndWipe(MessagingProtocolID.SIGNAL)

        assertEquals(1, signalPlugin.deactivateAndWipeCount)
        assertEquals(0, signalPlugin.deactivateCount)
        assertFalse(signalPlugin.isActive)
        assertFalse(registry.isActive(MessagingProtocolID.SIGNAL))
        assertTrue(registry.isActive(MessagingProtocolID.NOSTR))
        assertEquals(0, nostrPlugin.deactivateAndWipeCount)
    }

    @Test
    fun `deactivateAll stops active plugins without wiping local data`() = runBlocking {
        val registry = ProtocolRegistry()
        val signalPlugin = FakePlugin(MessagingPluginDescriptor.SIGNAL)
        registry.register(MessagingPluginDescriptor.SIGNAL) { signalPlugin }

        registry.enable(MessagingProtocolID.SIGNAL, MessagingPluginContext())
        assertTrue(registry.isActive(MessagingProtocolID.SIGNAL))

        registry.deactivateAll()

        assertEquals(1, signalPlugin.deactivateCount)
        assertEquals(0, signalPlugin.deactivateAndWipeCount)
        assertTrue(registry.activeIds().isEmpty())
    }
}
