package com.sphinx.peel.ui.location

import android.os.Build
import org.junit.Assert.assertEquals
import org.junit.Test

class LocationProviderOrderTest {
    @Test
    fun `api 31+ with fine permission prefers fused then gps then network`() {
        val enabled = setOf("gps", "network", "fused", "passive")
        assertEquals(
            listOf("fused", "gps", "network"),
            LocationProviderOrder.select(Build.VERSION_CODES.S, enabled, hasFine = true),
        )
    }

    @Test
    fun `api 30 with fine permission falls back to gps then network`() {
        val enabled = setOf("gps", "network", "fused")
        assertEquals(
            listOf("gps", "network"),
            LocationProviderOrder.select(Build.VERSION_CODES.R, enabled, hasFine = true),
        )
    }

    @Test
    fun `coarse-only permission skips gps`() {
        val enabled = setOf("gps", "network", "fused")
        assertEquals(
            listOf("fused", "network"),
            LocationProviderOrder.select(Build.VERSION_CODES.S, enabled, hasFine = false),
        )
        assertEquals(
            listOf("network"),
            LocationProviderOrder.select(Build.VERSION_CODES.R, enabled, hasFine = false),
        )
    }

    @Test
    fun `filters out disabled providers`() {
        assertEquals(
            listOf("gps"),
            LocationProviderOrder.select(Build.VERSION_CODES.S, setOf("gps"), hasFine = true),
        )
        assertEquals(
            emptyList<String>(),
            LocationProviderOrder.select(Build.VERSION_CODES.S, emptySet(), hasFine = true),
        )
    }
}
