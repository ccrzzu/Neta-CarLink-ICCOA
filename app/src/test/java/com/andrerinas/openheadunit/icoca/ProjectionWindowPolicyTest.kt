package com.andrerinas.openheadunit.icoca

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ProjectionWindowPolicyTest {
    @Test
    fun drawerInsetsAskToRestoreThePhysicalScreen() {
        assertTrue(
            ProjectionWindowPolicy.needsFullscreenRestore(
                windowWidth = 1920,
                windowHeight = 860,
                displayWidth = 1920,
                displayHeight = 1080,
            ),
        )
        assertFalse(
            ProjectionWindowPolicy.needsFullscreenRestore(
                windowWidth = 1920,
                windowHeight = 1080,
                displayWidth = 1920,
                displayHeight = 1080,
            ),
        )
    }

    @Test
    fun insetWindowKeepsThePictureOnTheOriginalScreenCoordinates() {
        val frame = ProjectionWindowPolicy.pinnedFrame(
            containerScreenX = 0,
            containerScreenY = 72,
            containerWidth = 1920,
            containerHeight = 860,
            displayWidth = 1920,
            displayHeight = 1080,
        )
        assertTrue(frame.pinned)
        assertEquals(1920, frame.width)
        assertEquals(1080, frame.height)
        assertEquals(0, frame.translationX)
        assertEquals(-72, frame.translationY)
    }
}
