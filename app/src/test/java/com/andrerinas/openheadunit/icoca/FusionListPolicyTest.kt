package com.andrerinas.openheadunit.icoca

import com.miauto.app.ProjectionMode
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class FusionListPolicyTest {
    @Test
    fun fullscreenClosesTheListAndHidesTheActivitySurface() {
        assertTrue(FusionListPolicy.closesOnLaunch(ProjectionMode.FULL_APP))
        assertTrue(FusionListPolicy.reopenWhenIdle(ProjectionMode.FULL_APP))
        assertTrue(
            FusionListPolicy.hideActivitySurface(
                mode = ProjectionMode.FULL_APP,
                fullscreenListOpen = true,
                hasApp = true,
            ),
        )
        assertFalse(
            FusionListPolicy.hideActivitySurface(
                mode = ProjectionMode.FULL_APP,
                fullscreenListOpen = false,
                hasApp = true,
            ),
        )
        assertTrue(
            FusionListPolicy.hideActivitySurface(
                mode = ProjectionMode.FULL_APP,
                fullscreenListOpen = false,
                hasApp = false,
            ),
        )
    }

    @Test
    fun windowModeHidesTheListInFullscreenAndRestoresItOnReturn() {
        assertTrue(
            FusionListPolicy.hideOnWindowFullscreen(
                mode = ProjectionMode.WINDOW_APP,
                windowFullscreen = true,
            ),
        )
        assertTrue(
            FusionListPolicy.reopenOnWindowReturn(
                mode = ProjectionMode.WINDOW_APP,
                windowFullscreen = false,
            ),
        )
        assertFalse(
            FusionListPolicy.hideOnWindowFullscreen(
                mode = ProjectionMode.FULL_APP,
                windowFullscreen = true,
            ),
        )
    }

    @Test
    fun backgroundRestoreKeepsTheSurfaceWhileTheListIsVisible() {
        assertFalse(
            FusionListPolicy.hideActivitySurface(
                mode = ProjectionMode.FULL_APP,
                fullscreenListOpen = true,
                hasApp = false,
                recoveryActive = true,
            ),
        )
    }

    @Test
    fun windowModeKeepsTheSidebarAndFloatingSurface() {
        assertFalse(FusionListPolicy.closesOnLaunch(ProjectionMode.WINDOW_APP))
        assertFalse(FusionListPolicy.reopenWhenIdle(ProjectionMode.WINDOW_APP))
        assertFalse(
            FusionListPolicy.hideActivitySurface(
                mode = ProjectionMode.WINDOW_APP,
                fullscreenListOpen = true,
                hasApp = false,
            ),
        )
    }
}
