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
import androidx.compose.ui.unit.dp
import com.sphinx.peel.engine.ContactLink
import com.sphinx.peel.engine.DefaultTransport
import com.sphinx.peel.engine.MessageTransport
import com.sphinx.peel.engine.SignalAttachmentRef
import com.sphinx.peel.engine.SignalChatId
import com.sphinx.peel.engine.SignalQuote
import com.sphinx.peel.engine.SignalReaction
import com.sphinx.peel.engine.SignalState
import com.sphinx.peel.engine.SignalSticker
import com.sphinx.peel.storage.ContactRow
import com.sphinx.peel.storage.ConversationRow
import com.sphinx.peel.ui.components.ComposerTransportPill
import com.sphinx.peel.ui.components.ConversationAvatar
import com.sphinx.peel.ui.components.SignalAttachmentCard
import com.sphinx.peel.ui.components.SignalMessageBadge
import com.sphinx.peel.ui.components.SignalQuotePreview
import com.sphinx.peel.ui.components.SignalReactionsBar
import com.sphinx.peel.ui.components.SignalStickerCard
import com.sphinx.peel.ui.details.SignalMergeSectionContent
import com.sphinx.peel.ui.theme.PeelTheme
import com.sphinx.peel.ui.you.SignalSettingsContent
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class SignalUiTest {
    @get:Rule val rule = createComposeRule()

    private val sphinxKey = "02" + "cc".repeat(32)
    private val signalDm = SignalChatId.dm("12345678-1234-1234-1234-1234567890ab")

    @Test
    fun `signal-only conversation avatar shows signal logo badge while sphinx does not`() {
        val signalOnly = ConversationRow(
            chat = signalDm,
            alias = "Alice Signal",
            photoUrl = null,
            isTribe = false,
            lastContent = null,
            lastTimestamp = null,
            lastFromMe = null,
            transport = MessageTransport.SIGNAL.raw,
        )
        rule.setContent {
            PeelTheme { ConversationAvatar(signalOnly, 44.dp) }
        }
        rule.onNodeWithTag("signal_logo_badge").assertIsDisplayed()
    }

    @Test
    fun `sphinx-only conversation avatar hides signal logo badge`() {
        val sphinxOnly = ConversationRow(
            chat = sphinxKey,
            alias = "Alice",
            photoUrl = null,
            isTribe = false,
            lastContent = null,
            lastTimestamp = null,
            lastFromMe = null,
            transport = MessageTransport.SPHINX.raw,
        )
        rule.setContent {
            PeelTheme { ConversationAvatar(sphinxOnly, 44.dp) }
        }
        rule.onNodeWithTag("signal_logo_badge").assertDoesNotExist()
    }

    @Test
    fun `all-format signal message components render badges, quotes, reactions, stickers, and attachments`() {
        rule.setContent {
            PeelTheme {
                Column {
                    SignalMessageBadge()
                    SignalQuotePreview(SignalQuote(id = 1L, author = "Alice", text = "Quoted line"))
                    SignalStickerCard(SignalSticker(packId = "pack1234567890", stickerId = 4))
                    SignalAttachmentCard(SignalAttachmentRef(id = "att-1", mimeType = "audio/aac", voiceNote = true, size = 2048L))
                    SignalReactionsBar(
                        listOf(
                            SignalReaction("👍", "alice", 1L),
                            SignalReaction("👍", "bob", 2L),
                            SignalReaction("❤️", "carol", 3L),
                        ),
                    )
                }
            }
        }
        rule.onNodeWithTag("signal_message_badge").assertIsDisplayed()
        rule.onNodeWithText("Quoted line").assertIsDisplayed()
        rule.onNodeWithTag("signal_sticker_card").assertIsDisplayed()
        rule.onNodeWithText("Sticker #4").assertIsDisplayed()
        rule.onNodeWithTag("signal_attachment_card").assertIsDisplayed()
        rule.onNodeWithText("Voice note").assertIsDisplayed()
        rule.onNodeWithTag("signal_reactions_bar").assertIsDisplayed()
        rule.onNodeWithText("👍").assertIsDisplayed()
        rule.onNodeWithText("2").assertIsDisplayed()
    }

    @Test
    fun `composer transport pill toggles between peel and signal`() {
        rule.setContent {
            PeelTheme {
                var active by remember { mutableStateOf(MessageTransport.SPHINX) }
                ComposerTransportPill(
                    active = active,
                    isOverride = false,
                    onToggle = {
                        active = if (active == MessageTransport.SPHINX) MessageTransport.SIGNAL else MessageTransport.SPHINX
                    },
                )
            }
        }
        rule.onNodeWithText("Peel").assertIsDisplayed()
        rule.onNodeWithTag("composer_transport_pill").performClick()
        rule.onNodeWithText("Signal").assertIsDisplayed()
    }

    @Test
    fun `signal merge section supports merge, default app picker, and unmerge`() {
        var mergedId: String? = null
        var selectedDefault: DefaultTransport? = null
        var unmerged = false
        val candidates = listOf(
            ContactRow(
                pubkey = signalDm,
                alias = "Alice on Signal",
                photoUrl = null,
                isTribe = false,
                ready = true,
                transport = MessageTransport.SIGNAL.raw,
            ),
        )
        rule.setContent {
            PeelTheme {
                var link by remember { mutableStateOf<ContactLink?>(null) }
                SignalMergeSectionContent(
                    link = link,
                    linkedSignalName = "Alice on Signal",
                    candidates = candidates,
                    onMerge = { id ->
                        mergedId = id
                        link = ContactLink(sphinxKey, id, DefaultTransport.LAST_USED)
                    },
                    onUnmerge = {
                        unmerged = true
                        link = null
                    },
                    onSelectDefault = { mode ->
                        selectedDefault = mode
                        link = link?.copy(defaultTransport = mode)
                    },
                )
            }
        }

        // Merge with Signal contact
        rule.onNodeWithText("Merge with Signal contact…").performClick()
        rule.onNodeWithText("Alice on Signal").performClick()
        assertEquals(signalDm, mergedId)

        // Default app starts as "Reply via last app", switch to "Signal"
        rule.onNodeWithText("Reply via last app").assertIsDisplayed()
        rule.onNodeWithText("Default app").performClick()
        rule.onNode(hasAnyAncestor(isDialog()) and hasText("Signal")).performClick()
        assertEquals(DefaultTransport.SIGNAL, selectedDefault)

        // Unmerge
        rule.onNodeWithText("Unmerge").performClick()
        assertTrue(unmerged)
    }

    @Test
    fun `signal settings screen shows qr card while linking and linked card when paired`() {
        rule.setContent {
            PeelTheme {
                SignalSettingsContent(
                    peelHomeHost = "home.example.com",
                    state = SignalState(
                        configured = true,
                        linked = false,
                        linking = true,
                        deviceLinkUri = "sgnl://linkdevice?uuid=test",
                    ),
                    busy = false,
                    error = null,
                    onBack = {},
                    onStartLink = {},
                    onSyncNow = {},
                    onRequestUnlink = {},
                )
            }
        }
        rule.onNodeWithTag("signal_home_status").assertIsDisplayed()
        rule.onNodeWithTag("signal_qr_card").assertIsDisplayed()
    }
}
