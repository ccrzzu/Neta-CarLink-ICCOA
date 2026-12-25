package com.andrerinas.openheadunit.icoca

import com.miauto.app.ProjectionMode

/**
 * Window, mirror and fusion fullscreen keep a fixed wallpaper behind the projection page.
 * Top-right cards sit on that wallpaper. Fusion fullscreen shows them only after the app
 * list is closed and no app is covering the wallpaper.
 */
internal object OverlayBackdropPolicy {
    fun showWallpaper(
        mode: Int,
        connected: Boolean,
        overlayHost: Boolean,
        userRequestedFullscreen: Boolean,
    ): Boolean {
        if (!connected || userRequestedFullscreen) return false
        if (mode == ProjectionMode.FULL_APP) return true
        if (!overlayHost) return false
        return mode == ProjectionMode.WINDOW_APP || mode == ProjectionMode.MIRROR_BIT
    }

    fun showCards(
        mode: Int,
        connected: Boolean,
        overlayHost: Boolean,
        userRequestedFullscreen: Boolean,
        fusionListOpen: Boolean = false,
        fusionHasApp: Boolean = false,
    ): Boolean {
        if (!showWallpaper(mode, connected, overlayHost, userRequestedFullscreen)) return false
        if (mode == ProjectionMode.WINDOW_APP || mode == ProjectionMode.MIRROR_BIT) return true
        return mode == ProjectionMode.FULL_APP && !fusionListOpen && !fusionHasApp
    }
}
