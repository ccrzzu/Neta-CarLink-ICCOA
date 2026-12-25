package com.andrerinas.openheadunit.icoca

import com.miauto.app.ProjectionMode

/**
 * Mirror must open the floating window before the first successful cast. Binding on the
 * Activity surface first then reparenting into the overlay is what left the first mirror
 * session black while touch still reached the phone.
 *
 * Simple launcher and other landscape/fullscreen streams stay in this overlay until the
 * driver taps expand, matching window-mode apps.
 */
internal object OverlayHostPolicy {
    fun showMirrorOverlay(
        mode: Int,
        connected: Boolean,
        minimized: Boolean,
        displayVisible: Boolean,
        overlayEstablished: Boolean,
        userRequestedFullscreen: Boolean = false,
    ): Boolean {
        if (mode != ProjectionMode.MIRROR_BIT || !connected || minimized) return false
        if (userRequestedFullscreen) return false
        return displayVisible || !overlayEstablished
    }
}
