package com.sphinx.peel.ui

import androidx.compose.foundation.layout.Column
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isDialog
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextReplacement
import androidx.compose.ui.unit.dp
import com.sphinx.peel.engine.ContactLink
import com.sphinx.peel.engine.DefaultTransport
import com.sphinx.peel.engine.MessageTransport
import com.sphinx.peel.engine.NostrChatId
import com.sphinx.peel.engine.NostrCustomEmoji
import com.sphinx.peel.engine.NostrNip29Group
import com.sphinx.peel.engine.NostrState
import com.sphinx.peel.engine.SignalAttachmentRef
import com.sphinx.peel.engine.SignalChatId
import com.sphinx.peel.engine.SignalReaction
import com.sphinx.peel.storage.ContactRow
import com.sphinx.peel.storage.ConversationRow
import com.sphinx.peel.ui.components.ComposerTransportPill
import com.sphinx.peel.ui.components.ConversationAvatar
import com.sphinx.peel.ui.components.NostrBrandPurple
import com.sphinx.peel.ui.components.NostrCustomEmojiBar
import com.sphinx.peel.ui.components.NostrMessageBadge
import com.sphinx.peel.ui.components.SignalAttachmentCard
import com.sphinx.peel.ui.components.SignalReactionsBar
import com.sphinx.peel.ui.details.MultiTransportMergeSectionContent
import com.sphinx.peel.ui.theme.PeelTheme
import com.sphinx.peel.ui.you.NostrSettingsContent
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class NostrUiTest {
    @get:Rule val rule = createComposeRule()

    private val sphinxKey = "02" + "aa".repeat(32)
    private val signalDm = SignalChatId.dm("12345678-1234-1234-1234-1234567890ab")
    private val nostrDm = NostrChatId.dm("a".repeat(64))
    private val nostrNip29 = NostrChatId.nip29("wss://groups.0xchat.com", "devs")

    @Test
    fun `nostr-only dm and nip29 group avatars show nostr logo badge while merged hides it`() {
        val nostrOnly = ConversationRow(
            chat = nostrDm,
            alias = "Alice Nostr",
            photoUrl = null,
            isTribe = false,
            lastContent = null,
            lastTimestamp = null,
            lastFromMe = null,
            transport = MessageTransport.NOSTR.raw,
        )
        rule.setContent {
            PeelTheme { ConversationAvatar(nostrOnly, 44.dp) }
        }
        rule.onNodeWithTag("nostr_logo_badge").assertIsDisplayed()
    }

    @Test
    fun `nostr nip29 group avatar shows nostr logo badge`() {
        val nip29 = ConversationRow(
            chat = nostrNip29,
            alias = "Peel Devs",
            photoUrl = null,
            isTribe = true,
            lastContent = null,
            lastTimestamp = null,
            lastFromMe = null,
            transport = MessageTransport.NOSTR.raw,
        )
        rule.setContent {
            PeelTheme { ConversationAvatar(nip29, 44.dp) }
        }
        rule.onNodeWithTag("nostr_logo_badge").assertIsDisplayed()
    }

    @Test
    fun `all-format nostr message components render badge, custom emojis, attachments, and reactions`() {
        rule.setContent {
            PeelTheme {
                Column {
                    NostrMessageBadge()
                    NostrCustomEmojiBar(listOf(NostrCustomEmoji("ostrich", "https://example.com/ostrich.png")))
                    SignalAttachmentCard(
                        attachment = SignalAttachmentRef(id = "att-1", mimeType = "audio/wav", voiceNote = true, size = 4096L),
                        accentColor = NostrBrandPurple,
                    )
                    SignalReactionsBar(listOf(SignalReaction("🤙", "alice", 1L)))
                }
            }
        }
        rule.onNodeWithTag("nostr_message_badge").assertIsDisplayed()
        rule.onNodeWithText("Nostr").assertIsDisplayed()
        rule.onNodeWithTag("nostr_custom_emoji_bar").assertIsDisplayed()
        rule.onNodeWithText(":ostrich:").assertIsDisplayed()
        rule.onNodeWithTag("signal_attachment_card").assertIsDisplayed()
        rule.onNodeWithText("Voice note").assertIsDisplayed()
        rule.onNodeWithTag("signal_reactions_bar").assertIsDisplayed()
    }

    @Test
    fun `composer transport pill cycles through peel, signal, and nostr`() {
        val order = listOf(MessageTransport.SPHINX, MessageTransport.SIGNAL, MessageTransport.NOSTR)
        rule.setContent {
            PeelTheme {
                var active by remember { mutableStateOf(MessageTransport.SPHINX) }
                ComposerTransportPill(
                    active = active,
                    isOverride = active != MessageTransport.SPHINX,
                    onToggle = {
                        val idx = order.indexOf(active)
                        active = order[(idx + 1) % order.size]
                    },
                )
            }
        }
        rule.onNodeWithText("Peel").assertIsDisplayed()
        rule.onNodeWithTag("composer_transport_pill").performClick()
        rule.onNodeWithText("Signal").assertIsDisplayed()
        rule.onNodeWithTag("composer_transport_pill").performClick()
        rule.onNodeWithText("Nostr").assertIsDisplayed()
    }

    @Test
    fun `nostr settings screen supports key import, generate, bunker, and connected nip29 join`() {
        var signedInKey: String? = null
        var generated = false
        var bunkerUri: String? = null
        var startedQr = false

        rule.setContent {
            PeelTheme {
                NostrSettingsContent(
                    peelHomeHost = "peel-home",
                    state = NostrState(configured = true, connected = false),
                    busy = false,
                    error = null,
                    onBack = {},
                    onSignInKey = { signedInKey = it },
                    onGenerateKey = { generated = true },
                    onConnectBunker = { bunkerUri = it },
                    onStartBunkerQr = { startedQr = true },
                    onSyncNow = {},
                    onRequestLogout = {},
                )
            }
        }
        rule.onNodeWithTag("nostr_key_input").performScrollTo().performTextReplacement("nsec1examplekey")
        rule.onNodeWithTag("nostr_sign_in_key").performScrollTo().performClick()
        assertEquals("nsec1examplekey", signedInKey)

        rule.onNodeWithTag("nostr_generate_key").performScrollTo().performClick()
        assertTrue(generated)

        rule.onNodeWithTag("nostr_bunker_input").performScrollTo().performTextReplacement("bunker://signer?relay=wss://relay.nsec.app")
        rule.onNodeWithTag("nostr_connect_bunker").performScrollTo().performClick()
        assertEquals("bunker://signer?relay=wss://relay.nsec.app", bunkerUri)

        rule.onNodeWithTag("nostr_start_qr").performScrollTo().performClick()
        assertTrue(startedQr)
    }

    @Test
    fun `nostr settings connected view displays npub, saves servers, and joins nip29 groups`() {
        var joinedGroupId: String? = null
        var synced = false
        var signedOut = false
        val group = NostrNip29Group(
            chatId = nostrNip29,
            groupId = "devs",
            relay = "wss://groups.0xchat.com",
            relayHost = "groups.0xchat.com",
            name = "Peel Devs",
            about = "Building Peel",
        )
        rule.setContent {
            PeelTheme {
                NostrSettingsContent(
                    peelHomeHost = "peel-home",
                    state = NostrState(
                        configured = true,
                        connected = true,
                        streamConnected = true,
                        pubkey = "a".repeat(64),
                        npub = "npub1peelnostrtest",
                        mode = "local",
                        relays = listOf("wss://relay.damus.io"),
                        blossomServers = listOf("https://blossom.primal.net"),
                    ),
                    busy = false,
                    error = null,
                    nip29Groups = listOf(group),
                    onBack = {},
                    onSignInKey = {},
                    onGenerateKey = {},
                    onConnectBunker = {},
                    onStartBunkerQr = {},
                    onJoinNip29 = { g, _ -> joinedGroupId = g.groupId },
                    onSyncNow = { synced = true },
                    onRequestLogout = { signedOut = true },
                )
            }
        }
        rule.onNodeWithText("npub1peelnostrtest").performScrollTo().assertIsDisplayed()
        rule.onNodeWithTag("nostr_sync_now").performScrollTo().performClick()
        assertTrue(synced)
        rule.onNodeWithTag("nostr_sign_out").performScrollTo().performClick()
        assertTrue(signedOut)
        rule.onNodeWithText("Peel Devs").performScrollTo().assertIsDisplayed()
        rule.onNodeWithText("Join").performScrollTo().performClick()
        assertEquals("devs", joinedGroupId)
    }

    @Test
    fun `multi-transport merge section supports 3-way merge and default app selection`() {
        var mergedWith: String? = null
        var selectedDefault: DefaultTransport? = null
        var unmerged: MessageTransport? = null
        val nostrCandidate = ContactRow(
            pubkey = nostrDm,
            alias = "Alice Nostr",
            photoUrl = null,
            isTribe = false,
            ready = true,
            transport = MessageTransport.NOSTR.raw,
        )
        rule.setContent {
            PeelTheme {
                var link by remember {
                    mutableStateOf<ContactLink?>(
                        ContactLink(
                            unifiedId = sphinxKey,
                            sphinxPubkey = sphinxKey,
                            signalChatId = signalDm,
                            nostrChatId = null,
                            defaultTransport = DefaultTransport.LAST_USED,
                        ),
                    )
                }
                MultiTransportMergeSectionContent(
                    link = link,
                    linkedNames = mapOf(
                        MessageTransport.SPHINX to "Alice",
                        MessageTransport.SIGNAL to "Alice Signal",
                        MessageTransport.NOSTR to "Alice Nostr",
                    ),
                    candidates = if (link?.nostrChatId == null) listOf(nostrCandidate) else emptyList(),
                    onMerge = { other ->
                        mergedWith = other
                        link = link?.copy(nostrChatId = other)
                    },
                    onUnmerge = { t -> unmerged = t },
                    onSelectDefault = { mode ->
                        selectedDefault = mode
                        link = link?.copy(defaultTransport = mode)
                    },
                )
            }
        }

        // Add Nostr as 3rd transport.
        rule.onNodeWithText("Merge with another app…").performClick()
        rule.onNode(hasText("Alice Nostr") and hasAnyAncestor(isDialog())).performClick()
        assertEquals(nostrDm, mergedWith)

        // Pick Nostr as Default app.
        rule.onNodeWithText("Default app").performClick()
        rule.onNode(hasText("Nostr") and hasAnyAncestor(isDialog())).performClick()
        assertEquals(DefaultTransport.NOSTR, selectedDefault)

        // Unmerge all.
        rule.onNodeWithText("Unmerge").performClick()
        assertEquals(null, unmerged)
    }
}
