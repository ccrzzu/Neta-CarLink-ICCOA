package com.andrerinas.openheadunit.icoca

import com.miauto.app.ProjectionMode

/** Fusion fullscreen, window and mirror are negotiated work modes, so a switch rebuilds the session. */
internal object FusionModeSwitchPolicy {
    fun destinations(mode: Int): List<ProjectionMode> = when (mode) {
        ProjectionMode.FULL_APP -> listOf(ProjectionMode.WINDOW, ProjectionMode.MIRROR)
        ProjectionMode.WINDOW_APP -> listOf(ProjectionMode.FULL, ProjectionMode.MIRROR)
        ProjectionMode.MIRROR_BIT -> listOf(ProjectionMode.FULL, ProjectionMode.WINDOW)
        else -> emptyList()
    }

    fun showsDock(mode: Int): Boolean = destinations(mode).isNotEmpty()

    fun showsAppToggle(mode: Int): Boolean =
        mode == ProjectionMode.FULL_APP || mode == ProjectionMode.WINDOW_APP

    fun needsOverlayPermission(target: ProjectionMode): Boolean =
        ProjectionMode.needsOverlayPermission(target)
}
