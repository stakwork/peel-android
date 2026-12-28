package com.sphinx.peel.engine

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class AppearanceModeTest {
    private val context: Context get() = ApplicationProvider.getApplicationContext()

    private fun clearPrefs() {
        context.getSharedPreferences("peel.appearance", Context.MODE_PRIVATE).edit().clear().commit()
    }

    @Test fun keyAndDefault() {
        clearPrefs()
        assertEquals("appearanceMode", AppearancePrefs.KEY)
        assertEquals(AppearanceMode.DEFAULT, AppearancePrefs.of(context).mode)
        assertEquals(listOf(AppearanceMode.DEFAULT, AppearanceMode.LIGHT, AppearanceMode.DARK), AppearanceMode.entries)
    }

    @Test fun wireRoundTripAndFallback() {
        for (mode in AppearanceMode.entries) {
            assertEquals(mode, AppearanceMode.of(mode.wire))
        }
        assertEquals(AppearanceMode.DEFAULT, AppearanceMode.of(null))
        assertEquals(AppearanceMode.DEFAULT, AppearanceMode.of(""))
        assertEquals(AppearanceMode.DEFAULT, AppearanceMode.of("sepia"))
    }

    @Test fun resolvesAgainstSystemDarkState() {
        assertFalse(AppearanceMode.DEFAULT.isDark(systemDark = false))
        assertTrue(AppearanceMode.DEFAULT.isDark(systemDark = true))
        assertFalse(AppearanceMode.LIGHT.isDark(systemDark = false))
        assertFalse(AppearanceMode.LIGHT.isDark(systemDark = true))
        assertTrue(AppearanceMode.DARK.isDark(systemDark = false))
        assertTrue(AppearanceMode.DARK.isDark(systemDark = true))
    }

    @Test fun persistsAndNotifiesListener() {
        clearPrefs()
        val prefs = AppearancePrefs.of(context)
        val seen = mutableListOf<AppearanceMode>()
        val listener = prefs.onModeChanged { seen.add(it) }
        try {
            prefs.mode = AppearanceMode.DARK
            assertEquals(AppearanceMode.DARK, AppearancePrefs.of(context).mode)
            prefs.mode = AppearanceMode.LIGHT
            assertEquals(AppearanceMode.LIGHT, AppearancePrefs.of(context).mode)
            prefs.mode = AppearanceMode.DEFAULT
            assertEquals(AppearanceMode.DEFAULT, AppearancePrefs.of(context).mode)
            assertEquals(listOf(AppearanceMode.DARK, AppearanceMode.LIGHT, AppearanceMode.DEFAULT), seen)
        } finally {
            prefs.removeListener(listener)
        }
    }
}
