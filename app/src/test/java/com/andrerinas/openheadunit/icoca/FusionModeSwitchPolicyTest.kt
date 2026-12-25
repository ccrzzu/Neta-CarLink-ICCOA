package com.andrerinas.openheadunit.icoca

import com.miauto.app.ProjectionMode
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class FusionModeSwitchPolicyTest {
    @Test
    fun threeModesSwitchToTheOtherTwo() {
        assertEquals(
            listOf(ProjectionMode.WINDOW, ProjectionMode.MIRROR),
            FusionModeSwitchPolicy.destinations(ProjectionMode.FULL_APP),
        )
        assertEquals(
            listOf(ProjectionMode.FULL, ProjectionMode.MIRROR),
            FusionModeSwitchPolicy.destinations(ProjectionMode.WINDOW_APP),
        )
        assertEquals(
            listOf(ProjectionMode.FULL, ProjectionMode.WINDOW),
            FusionModeSwitchPolicy.destinations(ProjectionMode.MIRROR_BIT),
        )
        assertTrue(FusionModeSwitchPolicy.destinations(ProjectionMode.NORMAL).isEmpty())
        assertTrue(FusionModeSwitchPolicy.showsDock(ProjectionMode.MIRROR_BIT))
        assertFalse(FusionModeSwitchPolicy.showsAppToggle(ProjectionMode.MIRROR_BIT))
        assertTrue(FusionModeSwitchPolicy.showsAppToggle(ProjectionMode.WINDOW_APP))
    }

    @Test
    fun switchingToWindowOrMirrorNeedsOverlayPermission() {
        assertTrue(FusionModeSwitchPolicy.needsOverlayPermission(ProjectionMode.WINDOW))
        assertTrue(FusionModeSwitchPolicy.needsOverlayPermission(ProjectionMode.MIRROR))
        assertFalse(FusionModeSwitchPolicy.needsOverlayPermission(ProjectionMode.FULL))
    }
}
