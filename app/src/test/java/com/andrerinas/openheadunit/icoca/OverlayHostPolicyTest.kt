package com.andrerinas.openheadunit.icoca

import com.miauto.app.ProjectionMode
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class OverlayHostPolicyTest {
    @Test
    fun mirrorOpensOverlayBeforePhoneReportsSize() {
        assertTrue(
            OverlayHostPolicy.showMirrorOverlay(
                mode = ProjectionMode.MIRROR_BIT,
                connected = true,
                minimized = false,
                displayVisible = false,
                overlayEstablished = false,
            ),
        )
        assertTrue(
            OverlayHostPolicy.showMirrorOverlay(
                mode = ProjectionMode.MIRROR_BIT,
                connected = true,
                minimized = false,
                displayVisible = true,
                overlayEstablished = true,
            ),
        )
    }

    @Test
    fun simpleLauncherFullscreenStaysInOverlayUntilExpand() {
        assertTrue(
            OverlayHostPolicy.showMirrorOverlay(
                mode = ProjectionMode.MIRROR_BIT,
                connected = true,
                minimized = false,
                displayVisible = true,
                overlayEstablished = true,
            ),
        )
        assertFalse(
            OverlayHostPolicy.showMirrorOverlay(
                mode = ProjectionMode.MIRROR_BIT,
                connected = true,
                minimized = false,
                displayVisible = true,
                overlayEstablished = true,
                userRequestedFullscreen = true,
            ),
        )
    }

    @Test
    fun minimizedOrDisconnectedMirrorDoesNotReopenOverlay() {
        assertFalse(
            OverlayHostPolicy.showMirrorOverlay(
                mode = ProjectionMode.MIRROR_BIT,
                connected = true,
                minimized = true,
                displayVisible = true,
                overlayEstablished = true,
            ),
        )
        assertFalse(
            OverlayHostPolicy.showMirrorOverlay(
                mode = ProjectionMode.MIRROR_BIT,
                connected = false,
                minimized = false,
                displayVisible = false,
                overlayEstablished = false,
            ),
        )
        assertFalse(
            OverlayHostPolicy.showMirrorOverlay(
                mode = ProjectionMode.MIRROR_BIT,
                connected = true,
                minimized = false,
                displayVisible = false,
                overlayEstablished = true,
            ),
        )
    }

    @Test
    fun otherModesDoNotUseMirrorOverlayRule() {
        assertFalse(
            OverlayHostPolicy.showMirrorOverlay(
                mode = ProjectionMode.FULL_APP,
                connected = true,
                minimized = false,
                displayVisible = true,
                overlayEstablished = false,
            ),
        )
        assertFalse(
            OverlayHostPolicy.showMirrorOverlay(
                mode = ProjectionMode.WINDOW_APP,
                connected = true,
                minimized = false,
                displayVisible = true,
                overlayEstablished = false,
            ),
        )
    }
}
