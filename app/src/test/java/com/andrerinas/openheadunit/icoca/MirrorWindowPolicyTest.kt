package com.andrerinas.openheadunit.icoca

import com.miauto.app.ProjectionMode
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class MirrorWindowPolicyTest {
    @Test
    fun portraitMirrorWindowSurvivesFullscreenReturn() {
        val source = MirrorWindowPolicy.overlaySource(
            chosenMode = ProjectionMode.MIRROR_BIT,
            showingOverlay = true,
            currentModeName = "LANDSCAPE_FULLSCREEN",
            currentWidth = 3198,
            currentHeight = 1410,
            lastWindowModeName = "PORTRAIT_WINDOW",
            lastWindowWidth = 1410,
            lastWindowHeight = 3102,
        )

        assertEquals(1410, source.width)
        assertEquals(3102, source.height)
        assertEquals("PORTRAIT_WINDOW", source.displayModeName)
    }

    @Test
    fun classicMirrorKeepsLandscapeFullscreenWindow() {
        val source = MirrorWindowPolicy.overlaySource(
            chosenMode = ProjectionMode.MIRROR_BIT,
            showingOverlay = true,
            currentModeName = "LANDSCAPE_FULLSCREEN",
            currentWidth = 3198,
            currentHeight = 1410,
            lastWindowModeName = "",
            lastWindowWidth = 0,
            lastWindowHeight = 0,
        )

        assertEquals(3198, source.width)
        assertEquals(1410, source.height)
        assertEquals("LANDSCAPE_FULLSCREEN", source.displayModeName)
    }

    @Test
    fun windowModeDoesNotReuseMirrorHoldRule() {
        val source = MirrorWindowPolicy.overlaySource(
            chosenMode = ProjectionMode.WINDOW_APP,
            showingOverlay = true,
            currentModeName = "LANDSCAPE_FULLSCREEN",
            currentWidth = 3198,
            currentHeight = 1410,
            lastWindowModeName = "PORTRAIT_WINDOW",
            lastWindowWidth = 1410,
            lastWindowHeight = 3102,
        )

        assertEquals(3198, source.width)
        assertEquals(1410, source.height)
        assertEquals("LANDSCAPE_FULLSCREEN", source.displayModeName)
    }

    @Test
    fun returningPortraitMirrorAsksPhoneToLeaveFullscreen() {
        assertTrue(
            MirrorWindowPolicy.shouldTogglePhoneBackToWindow(
                chosenMode = ProjectionMode.MIRROR_BIT,
                currentModeName = "LANDSCAPE_FULLSCREEN",
                lastWindowModeName = "PORTRAIT_WINDOW",
                allowedSwitchMode = true,
            ),
        )
        assertFalse(
            MirrorWindowPolicy.shouldTogglePhoneBackToWindow(
                chosenMode = ProjectionMode.MIRROR_BIT,
                currentModeName = "LANDSCAPE_FULLSCREEN",
                lastWindowModeName = "",
                allowedSwitchMode = true,
            ),
        )
        assertTrue(MirrorWindowPolicy.rememberWindowGeometry("PORTRAIT_WINDOW"))
        assertFalse(MirrorWindowPolicy.rememberWindowGeometry("LANDSCAPE_FULLSCREEN"))
    }
}
