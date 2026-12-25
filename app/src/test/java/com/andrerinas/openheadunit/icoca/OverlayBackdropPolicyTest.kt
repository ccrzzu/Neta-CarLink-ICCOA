package com.andrerinas.openheadunit.icoca

import com.miauto.app.ProjectionMode
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class OverlayBackdropPolicyTest {
    @Test fun windowAndMirrorShowBackdropUntilFullscreen() {
        assertTrue(
            OverlayBackdropPolicy.showWallpaper(
                mode = ProjectionMode.WINDOW_APP,
                connected = true,
                overlayHost = true,
                userRequestedFullscreen = false,
            ),
        )
        assertTrue(
            OverlayBackdropPolicy.showCards(
                mode = ProjectionMode.WINDOW_APP,
                connected = true,
                overlayHost = true,
                userRequestedFullscreen = false,
            ),
        )
        assertTrue(
            OverlayBackdropPolicy.showWallpaper(
                mode = ProjectionMode.MIRROR_BIT,
                connected = true,
                overlayHost = true,
                userRequestedFullscreen = false,
            ),
        )
        assertFalse(
            OverlayBackdropPolicy.showWallpaper(
                mode = ProjectionMode.WINDOW_APP,
                connected = true,
                overlayHost = true,
                userRequestedFullscreen = true,
            ),
        )
        assertFalse(
            OverlayBackdropPolicy.showWallpaper(
                mode = ProjectionMode.NORMAL,
                connected = true,
                overlayHost = false,
                userRequestedFullscreen = false,
            ),
        )
        assertFalse(
            OverlayBackdropPolicy.showWallpaper(
                mode = ProjectionMode.MIRROR_BIT,
                connected = true,
                overlayHost = false,
                userRequestedFullscreen = false,
            ),
        )
    }

    @Test fun fusionFullscreenShowsWallpaperWithoutOverlayPermission() {
        assertTrue(
            OverlayBackdropPolicy.showWallpaper(
                mode = ProjectionMode.FULL_APP,
                connected = true,
                overlayHost = false,
                userRequestedFullscreen = false,
            ),
        )
        assertFalse(
            OverlayBackdropPolicy.showCards(
                mode = ProjectionMode.FULL_APP,
                connected = true,
                overlayHost = false,
                userRequestedFullscreen = false,
                fusionListOpen = true,
                fusionHasApp = false,
            ),
        )
        assertTrue(
            OverlayBackdropPolicy.showCards(
                mode = ProjectionMode.FULL_APP,
                connected = true,
                overlayHost = false,
                userRequestedFullscreen = false,
                fusionListOpen = false,
                fusionHasApp = false,
            ),
        )
        assertFalse(
            OverlayBackdropPolicy.showCards(
                mode = ProjectionMode.FULL_APP,
                connected = true,
                overlayHost = false,
                userRequestedFullscreen = false,
                fusionListOpen = false,
                fusionHasApp = true,
            ),
        )
        assertFalse(
            OverlayBackdropPolicy.showWallpaper(
                mode = ProjectionMode.FULL_APP,
                connected = false,
                overlayHost = false,
                userRequestedFullscreen = false,
            ),
        )
    }
}
