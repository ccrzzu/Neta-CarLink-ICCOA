package com.andrerinas.openheadunit.icoca

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class FusionSidebarPolicyTest {
    @Test
    fun landscapePanelHasACompactWidthCeiling() {
        assertEquals(660, FusionSidebarPolicy.panelWidth(2460, 2.75f))
    }

    @Test
    fun narrowPortraitHostKeepsEnoughRoomForFourColumns() {
        assertEquals(440, FusionSidebarPolicy.panelWidth(1080, 2.75f))
    }

    @Test
    fun floatingWindowDefaultsToTheRightOfTheSidebar() {
        val x = FusionSidebarPolicy.defaultOverlayX(
            hostWidth = 2460,
            density = 2.75f,
            floatingWindowWidth = 450,
        )
        assertEquals(682 + 33, x)
        assertTrue(x > FusionSidebarPolicy.panelWidth(2460, 2.75f))
    }

    @Test
    fun defaultPositionNeverPushesWindowOffScreen() {
        val x = FusionSidebarPolicy.defaultOverlayX(
            hostWidth = 1080,
            density = 2.75f,
            floatingWindowWidth = 700,
        )
        assertEquals(380, x)
    }
}
