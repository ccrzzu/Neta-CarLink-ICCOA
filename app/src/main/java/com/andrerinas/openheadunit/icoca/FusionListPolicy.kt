package com.andrerinas.openheadunit.icoca

import com.miauto.app.ProjectionMode

/**
 * Fusion fullscreen owns the whole Activity: the app list is the home page, and launching an
 * app must remove that page so the stream can fill the screen. Window mode keeps the sidebar.
 */
internal object FusionListPolicy {
    fun closesOnLaunch(mode: Int): Boolean = mode == ProjectionMode.FULL_APP

    fun reopenWhenIdle(mode: Int): Boolean = mode == ProjectionMode.FULL_APP

    fun hideOnWindowFullscreen(mode: Int, windowFullscreen: Boolean): Boolean =
        mode == ProjectionMode.WINDOW_APP && windowFullscreen

    fun reopenOnWindowReturn(mode: Int, windowFullscreen: Boolean): Boolean =
        mode == ProjectionMode.WINDOW_APP && !windowFullscreen

    fun hideActivitySurface(
        mode: Int,
        fullscreenListOpen: Boolean,
        hasApp: Boolean,
        recoveryActive: Boolean = false,
    ): Boolean = mode == ProjectionMode.FULL_APP && !recoveryActive &&
        (fullscreenListOpen || !hasApp)
}
