package com.sphinx.peel.account

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import java.io.File
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/// What an earlier build kept for a pairing with Hive is removed, and nothing else: not the boxes' links, not another account's files.
@RunWith(RobolectricTestRunner::class)
class LegacyHiveTest {
    @Test fun `the pairings files are removed and the boxes links are not`() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val pairing = File(context.filesDir, "hive.default.v1").apply { writeText("wrapped") }
        val other = File(context.filesDir, "hive.other.v1").apply { writeText("wrapped") }
        val boxes = File(context.filesDir, "boxes.default.v1").apply { writeText("wrapped") }
        val unrelated = File(context.filesDir, "hive-notes.txt").apply { writeText("x") }

        LegacyHive.forget(context)

        assertFalse(pairing.exists())
        assertFalse(other.exists())
        assertTrue(boxes.exists())
        assertTrue(unrelated.exists())
        // Nothing left: a second launch finds nothing and does nothing.
        LegacyHive.forget(context)
        assertTrue(boxes.exists())
    }
}
