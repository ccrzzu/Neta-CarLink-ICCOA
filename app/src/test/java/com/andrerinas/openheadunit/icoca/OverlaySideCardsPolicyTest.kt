package com.andrerinas.openheadunit.icoca

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class OverlaySideCardsPolicyTest {
    @Test
    fun fourCardsKeepFixedHeights() {
        assertEquals(156, OverlaySideCardsPolicy.NAV_HEIGHT_DP)
        assertEquals(176, OverlaySideCardsPolicy.CLOCK_HEIGHT_DP)
        assertEquals(168, OverlaySideCardsPolicy.WEATHER_HEIGHT_DP)
        assertEquals(200, OverlaySideCardsPolicy.MUSIC_HEIGHT_DP)
        assertEquals(584, OverlaySideCardsPolicy.stackHeightDp(navigating = false))
        assertEquals(752, OverlaySideCardsPolicy.stackHeightDp(navigating = true))
    }

    @Test
    fun stackFitsNetaUsableHeights() {
        assertTrue(OverlaySideCardsPolicy.fits(screenHeightDp = 1080, navigating = true))
        assertTrue(OverlaySideCardsPolicy.fits(screenHeightDp = 930, navigating = true))
        assertTrue(OverlaySideCardsPolicy.fits(screenHeightDp = 930, navigating = false))
        assertFalse(OverlaySideCardsPolicy.fits(screenHeightDp = 720, navigating = true))
    }
}
