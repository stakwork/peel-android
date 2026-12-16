package com.sphinx.peel.ui

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.test.core.app.ApplicationProvider
import com.sphinx.peel.engine.ContactLink
import com.sphinx.peel.engine.DefaultTransport
import com.sphinx.peel.engine.MessageQuery
import com.sphinx.peel.engine.MessageTransport
import com.sphinx.peel.engine.NostrChatId
import com.sphinx.peel.engine.PreferencesFile
import com.sphinx.peel.engine.ProtocolPlugins
import com.sphinx.peel.engine.SignalChatId
import com.sphinx.peel.storage.MessageRow
import com.sphinx.peel.storage.Setting
import com.sphinx.peel.storage.Storage
import com.sphinx.peel.transport.core.EnabledProtocols
import com.sphinx.peel.transport.core.MessagingPluginDescriptor
import com.sphinx.peel.transport.core.MessagingProtocolID
import com.sphinx.peel.ui.theme.PeelTheme
import com.sphinx.peel.ui.you.MessagingProtocolsContent
import com.sphinx.peel.ui.you.RemoveProtocolDialog
import com.sphinx.peel.ui.you.YouProtocolsAndConnectionsSection
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class ProtocolGatingUiTest {
    @get:Rule val rule = createComposeRule()

    private val sphinxKey = "02" + "aa".repeat(32)
    private val signalDm = SignalChatId.dm("12345678-1234-1234-1234-1234567890ab")
    private val nostrDm = NostrChatId.dm("b".repeat(64))

    private fun newStorage() =
        Storage(ApplicationProvider.getApplicationContext(), account = "proto-gating-${System.nanoTime()}")

    @Test
    fun `default zero-clutter Profile hides Connections, Signal, and Nostr rows`() {
        rule.setContent {
            PeelTheme {
                YouProtocolsAndConnectionsSection(
                    enabled = EnabledProtocols.EMPTY,
                    onOpenMessagingProtocols = {},
                    onOpenSignal = {},
                    onOpenNostr = {},
                )
            }
        }
        rule.onNodeWithTag("you_messaging_protocols_card").assertIsDisplayed()
        rule.onNodeWithText("None").assertIsDisplayed()
        rule.onNodeWithTag("you_connections_card").assertDoesNotExist()
        rule.onNodeWithText("Signal").assertDoesNotExist()
        rule.onNodeWithText("Nostr").assertDoesNotExist()
    }

    @Test
    fun `enabling Signal in Profile reveals only Signal in Connections and enables gating helpers`() {
        val signalOnly = EnabledProtocols(listOf(MessagingProtocolID.SIGNAL), updatedAt = 1000L)
        val link = ContactLink(
            unifiedId = sphinxKey,
            sphinxPubkey = sphinxKey,
            signalChatId = signalDm,
            nostrChatId = nostrDm,
        )

        assertFalse(ProtocolPlugins.showsContactTransportControls(EnabledProtocols.EMPTY))
        assertFalse(ProtocolPlugins.showsComposerTransportPill(EnabledProtocols.EMPTY, link))
        assertTrue(ProtocolPlugins.showsContactTransportControls(signalOnly))
        assertTrue(ProtocolPlugins.showsComposerTransportPill(signalOnly, link))

        rule.setContent {
            PeelTheme {
                YouProtocolsAndConnectionsSection(
                    enabled = signalOnly,
                    linkedSignalAccount = "+15551234567",
                    onOpenMessagingProtocols = {},
                    onOpenSignal = {},
                    onOpenNostr = {},
                )
            }
        }
        rule.onNodeWithTag("you_connections_card").assertIsDisplayed()
        rule.onNodeWithText("+15551234567").assertIsDisplayed()
        rule.onNodeWithText("Nostr").assertDoesNotExist()
    }

    @Test
    fun `MessagingProtocolsContent add and remove-with-wipe confirmation flow`() {
        var added: MessagingProtocolID? = null
        var removedConfirmed: MessagingProtocolID? = null

        rule.setContent {
            var enabled by remember { mutableStateOf(EnabledProtocols.EMPTY) }
            var pendingRemove by remember { mutableStateOf<MessagingPluginDescriptor?>(null) }
            PeelTheme {
                MessagingProtocolsContent(
                    descriptors = MessagingPluginDescriptor.BUILT_IN,
                    enabled = enabled,
                    onBack = {},
                    onAdd = { desc ->
                        added = desc.id
                        enabled = enabled.withEnabled(desc.id, nowMs = 2000L)
                    },
                    onConfigure = {},
                    onRequestRemove = { desc -> pendingRemove = desc },
                )
                pendingRemove?.let { desc ->
                    RemoveProtocolDialog(
                        descriptor = desc,
                        onDismiss = { pendingRemove = null },
                        onConfirm = {
                            removedConfirmed = desc.id
                            enabled = enabled.withDisabled(desc.id, nowMs = 3000L)
                            pendingRemove = null
                        },
                    )
                }
            }
        }

        // Initially neither Signal nor Nostr is added.
        rule.onNodeWithTag("protocol_add_signal").performScrollTo().assertIsDisplayed()
        rule.onNodeWithTag("protocol_add_nostr").performScrollTo().assertIsDisplayed()

        // Tap Add Signal -> enables Signal and shows Configure + Remove.
        rule.onNodeWithTag("protocol_add_signal").performScrollTo().performClick()
        assertEquals(MessagingProtocolID.SIGNAL, added)
        rule.onNodeWithTag("protocol_configure_signal").performScrollTo().assertIsDisplayed()
        rule.onNodeWithTag("protocol_remove_signal").performScrollTo().assertIsDisplayed()

        // Tap Remove -> shows wipe confirmation dialog, confirm triggers removal.
        rule.onNodeWithTag("protocol_remove_signal").performScrollTo().performClick()
        rule.onNodeWithTag("protocol_remove_dialog").assertIsDisplayed()
        rule.onNodeWithTag("protocol_remove_confirm").performClick()
        assertEquals(MessagingProtocolID.SIGNAL, removedConfirmed)
        rule.onNodeWithTag("protocol_add_signal").performScrollTo().assertIsDisplayed()
    }

    @Test
    fun `PreferencesFile round-trips peel_enabled_protocols`() {
        val file = PreferencesFile.empty()
        val expected = EnabledProtocols(
            protocols = listOf(MessagingProtocolID.SIGNAL, MessagingProtocolID.NOSTR),
            updatedAt = 1796999000000L,
        )
        file.setEnabledProtocols(expected)

        val reparsed = PreferencesFile.parse(file.text())
        val loaded = reparsed.enabledProtocols()
        assertNotNull(loaded)
        assertEquals(expected, loaded!!.first)
        assertEquals(1796999000L, loaded.second)
    }

    @Test
    fun `Storage filters disabled transports and wipes all protocol data on removal`() {
        val storage = newStorage()
        // Default enabled transports is Sphinx only.
        assertEquals(setOf(MessageTransport.SPHINX), storage.enabledTransports())

        // Seed Sphinx, Signal, and Nostr contacts + messages + 3-way link + media file + credentials.
        storage.apply(
            Storage.Commit(
                settings = mapOf(
                    Setting.SIGNAL_LINKED_ACCOUNT to "+15550001111",
                    Setting.SIGNAL_CURSOR to "42",
                    Setting.NOSTR_PUBKEY to "a".repeat(64),
                    Setting.NOSTR_CURSOR to "19",
                ),
            ),
        )
        storage.upsertContact(sphinxKey, alias = "Alice", photoUrl = null, isTribe = false, ready = true)
        storage.upsertSignalContact(signalDm, alias = "Alice Signal", isGroup = false, addedAt = 1000L)
        storage.upsertNostrContact(nostrDm, alias = "Alice Nostr", photoUrl = null, isGroup = false, addedAt = 1000L)

        storage.upsertSignalMessage(
            MessageRow(
                uuid = "signal:$signalDm:1001",
                serverIndex = 1L,
                type = 0,
                chat = signalDm,
                fromMe = false,
                sender = "alice-aci",
                body = """{"content":"secret signal pineapple"}""",
                msat = null,
                timestamp = 1001L,
                tag = null,
                paymentHash = null,
                transport = MessageTransport.SIGNAL.raw,
                signalTimestamp = 1001L,
            ),
        )
        storage.upsertNostrMessage(
            MessageRow(
                uuid = "nostr:evt1",
                serverIndex = 1L,
                type = 0,
                chat = nostrDm,
                fromMe = false,
                sender = "b".repeat(64),
                body = """{"content":"secret nostr mango"}""",
                msat = null,
                timestamp = 1002L,
                tag = null,
                paymentHash = null,
                transport = MessageTransport.NOSTR.raw,
                signalTimestamp = 1002L,
                nostrEventId = "evt1",
            ),
        )
        val link = ContactLink(
            unifiedId = sphinxKey,
            sphinxPubkey = sphinxKey,
            signalChatId = signalDm,
            nostrChatId = nostrDm,
            defaultTransport = DefaultTransport.SIGNAL,
        )
        storage.upsertContactLink(link)

        val signalMediaFile = File(storage.signalMediaDir(), "att1.jpg").apply { writeBytes(byteArrayOf(1, 2, 3)) }
        assertTrue(signalMediaFile.exists())

        // With default enabledTransports ({SPHINX}), Signal & Nostr messages are omitted from search & messages.
        val sphinxOnlyTransports = storage.enabledTransports()
        assertTrue(storage.searchMessages(MessageQuery.parse("pineapple"), sphinxKey, enabledTransports = sphinxOnlyTransports).isEmpty())
        assertTrue(storage.searchMessages(MessageQuery.parse("mango"), sphinxKey, enabledTransports = sphinxOnlyTransports).isEmpty())
        assertEquals(1, storage.conversations(enabledTransports = sphinxOnlyTransports).size)
        assertNull(storage.conversations(enabledTransports = sphinxOnlyTransports).first().linkedSignalChat)
        assertNull(storage.conversations(enabledTransports = sphinxOnlyTransports).first().linkedNostrChat)

        // Enabling Signal + Nostr reveals both in search.
        val allTransports = setOf(MessageTransport.SPHINX, MessageTransport.SIGNAL, MessageTransport.NOSTR)
        assertEquals(1, storage.searchMessages(MessageQuery.parse("pineapple"), sphinxKey, enabledTransports = allTransports).size)
        assertEquals(1, storage.searchMessages(MessageQuery.parse("mango"), sphinxKey, enabledTransports = allTransports).size)

        // Wiping Signal removes Signal contacts, messages, FTS5 entries, cursor, credentials, media,
        // and downgrades the 3-way link to 2-way (Sphinx + Nostr) with default reset to LAST_USED.
        storage.wipeTransportData(MessageTransport.SIGNAL)
        assertTrue(storage.signalContacts().isEmpty())
        assertTrue(storage.searchMessages(MessageQuery.parse("pineapple"), sphinxKey).isEmpty())
        assertNull(storage.value(Setting.SIGNAL_LINKED_ACCOUNT))
        assertNull(storage.value(Setting.SIGNAL_CURSOR))
        assertFalse(signalMediaFile.exists())

        val downgraded = storage.contactLink(sphinxKey)
        assertNotNull(downgraded)
        assertNull(downgraded!!.signalChatId)
        assertEquals(nostrDm, downgraded.nostrChatId)
        assertEquals(DefaultTransport.LAST_USED, downgraded.defaultTransport)

        // Wiping Nostr removes Nostr data and deletes the remaining 2-way link (only Sphinx left).
        storage.wipeTransportData(MessageTransport.NOSTR)
        assertTrue(storage.nostrContacts().isEmpty())
        assertTrue(storage.searchMessages(MessageQuery.parse("mango"), sphinxKey).isEmpty())
        assertNull(storage.value(Setting.NOSTR_PUBKEY))
        assertNull(storage.value(Setting.NOSTR_CURSOR))
        assertNull(storage.contactLink(sphinxKey))
        // Sphinx contact remains untouched!
        assertNotNull(storage.contact(sphinxKey))
    }
}
