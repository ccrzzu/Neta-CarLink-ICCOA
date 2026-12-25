package com.andrerinas.openheadunit.icoca

import com.miauto.app.ProjectionMode

/**
 * Mirror overlay must keep the last phone-window orientation after a temporary fullscreen.
 * Fullscreen callbacks report landscape sizes even when the small window was portrait.
 */
internal object MirrorWindowPolicy {
    data class OverlaySource(
        val width: Int,
        val height: Int,
        val displayModeName: String,
    )

    fun rememberWindowGeometry(displayModeName: String): Boolean =
        displayModeName.contains("WINDOW")

    fun overlaySource(
        chosenMode: Int,
        showingOverlay: Boolean,
        currentModeName: String,
        currentWidth: Int,
        currentHeight: Int,
        lastWindowModeName: String,
        lastWindowWidth: Int,
        lastWindowHeight: Int,
    ): OverlaySource {
        val holdPortraitOrWindow = chosenMode == ProjectionMode.MIRROR_BIT &&
            showingOverlay &&
            currentModeName.contains("FULLSCREEN") &&
            lastWindowWidth > 0 &&
            lastWindowHeight > 0 &&
            lastWindowModeName.contains("WINDOW")
        return if (holdPortraitOrWindow) {
            OverlaySource(lastWindowWidth, lastWindowHeight, lastWindowModeName)
        } else {
            OverlaySource(currentWidth, currentHeight, currentModeName)
        }
    }

    fun shouldTogglePhoneBackToWindow(
        chosenMode: Int,
        currentModeName: String,
        lastWindowModeName: String,
        allowedSwitchMode: Boolean,
    ): Boolean = chosenMode == ProjectionMode.MIRROR_BIT &&
        allowedSwitchMode &&
        currentModeName.contains("FULLSCREEN") &&
        lastWindowModeName.contains("WINDOW")
}
