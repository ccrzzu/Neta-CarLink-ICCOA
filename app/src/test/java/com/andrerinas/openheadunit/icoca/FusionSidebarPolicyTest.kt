package com.andrerinas.openheadunit.icoca

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class FusionSidebarPolicyTest {
    @Test
    fun landscapePanelUsesCompactThreeColumnWidth() {
        assertEquals(590, FusionSidebarPolicy.panelWidth(2460, 2.75f))
    }

    @Test
    fun narrowPortraitHostKeepsEnoughRoomForThreeColumns() {
        assertEquals(497, FusionSidebarPolicy.panelWidth(1080, 2.75f))
    }

    @Test
    fun wideLowDensityHeadUnitKeepsSidebarCompact() {
        assertEquals(240, FusionSidebarPolicy.panelWidth(1920, 1f))
        assertEquals(384, FusionSidebarPolicy.panelWidth(1920, 1.6f))
    }

    @Test
    fun floatingWindowDefaultsToTheRightOfTheSidebar() {
        val x = FusionSidebarPolicy.defaultOverlayX(
            hostWidth = 2460,
            density = 2.75f,
            floatingWindowWidth = 450,
        )
        assertEquals(887, x)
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
