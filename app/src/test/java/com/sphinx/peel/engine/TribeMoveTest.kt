package com.sphinx.peel.engine

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/// What Peel hands the core when a tribe moved to a new key (stakwork/sphinx
/// `docs/lsp-key-migration.md` item 5). The core checks and takes the move (`move_tribe`,
/// `tribe_move_to`, tested in sphinx-ffi); here, which registry answers are a move, what goes to the
/// core, and that its ack is sent.
@RunWith(RobolectricTestRunner::class)
class TribeMoveTest {
    // Signed by the old tribe key (secret 4) and the tribe-move key (secret 6), moving the tribe to
    // secret 5's key, made with stakwork/sphinx `TribeMoved::sign` (#462).
    private val old = "02e493dbf1c10d80f3581e4904930b1404cc6c13900ee0758474fa94abe8c4cd13"
    private val new = "022f8bde4d1a07209355b4a7250a5c5128e88b84bddc619ab7cba8d569b240efe4"
    private val notice = "{\"old_pubkey\":\"02e493dbf1c10d80f3581e4904930b1404cc6c13900ee0758474fa94abe8c4cd13\",\"record\":{\"record\":\"eyJwdWJrZXkiOiIwMjJmOGJkZTRkMWEwNzIwOTM1NWI0YTcyNTBhNWM1MTI4ZTg4Yjg0YmRkYzYxOWFiN2NiYThkNTY5YjI0MGVmZTQiLCJyb3V0ZV9oaW50IjoiMDJmOTMwOGEwMTkyNThjMzEwNDkzNDRmODVmODlkNTIyOWI1MzFjODQ1ODM2Zjk5YjA4NjAxZjExM2JjZTAzNmY5XzkiLCJuYW1lIjoiTW92ZWQifQ==\",\"sig\":\"1f4a07c59f16ad14dc47e1429b508f80c2731bb9111dfcb7cc3054c5046024c25e6bb459a76e66219db458df703abd4e1a7a679699b0671c9f8671f783e2a2bebc\"},\"old_sig\":\"1f36c2c02b67233b294f6737c48869251df88c8c8e30c12cee8308d25229cbf04e473f00220b20fb1a994a18ed9769c5beb6b1a7fc86dffc8bb772b0f86a92c67b\",\"move_sig\":\"1f5efb4a4408b71301c8bfcf00e0b6fbc63a0b659a9a51160e79c912b8ddf8ae35557879c7c937219f376343b2276757ad060eb62b35f96aa4334d507cff97b6d0\"}"

    @Test
    fun `a registry answer with the move notice for the key asked is a move, handed on whole`() {
        assertEquals(notice, TribeInfo.moved(notice, old)?.notice)
        // a lookup by uuid names no key
        assertEquals(notice, TribeInfo.moved(notice, null)?.notice)
    }

    @Test
    fun `anything else is no move`() {
        assertNull(TribeInfo.moved(notice, new))
        assertNull(TribeInfo.moved("""{"pubkey":"$old","name":"Club"}""", old))
        assertNull(TribeInfo.moved("""{"old_pubkey":"$old"}""", old))
        assertNull(TribeInfo.moved("not json", old))
    }

    @Test
    fun `the ack of a move is published`() {
        assertTrue(InboundPublish.publishes(keyExchange = false, restoring = true, answersPing = false, settles = false, movesTribe = true))
    }

    @Test
    fun `the ack sent again is published, live or in a restore`() {
        val changes = mapOf("moved_ack/$old" to ByteArray(8), "c/$new" to ByteArray(1))
        assertTrue(InboundPublish.acksMove(changes))
        for (restoring in listOf(false, true)) {
            assertTrue(InboundPublish.publishes(keyExchange = false, restoring = restoring, answersPing = false, settles = false, acksMove = true))
        }
    }

    @Test
    fun `a result without the ack's time sends nothing again`() {
        assertFalse(InboundPublish.acksMove(emptyMap()))
        assertFalse(InboundPublish.acksMove(mapOf("moved/$old" to ByteArray(33), "c/$new" to ByteArray(1))))
        assertFalse(InboundPublish.publishes(keyExchange = false, restoring = false, answersPing = false, settles = false))
    }
}
