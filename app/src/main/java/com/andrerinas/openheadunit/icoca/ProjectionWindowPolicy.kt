package com.andrerinas.openheadunit.icoca

/**
 * Car app drawers often reveal the status and climate bars and shrink the Activity window.
 * Projection should stay on the physical screen; those bars only overlay the picture.
 */
internal object ProjectionWindowPolicy {
    fun needsFullscreenRestore(
        windowWidth: Int,
        windowHeight: Int,
        displayWidth: Int,
        displayHeight: Int,
    ): Boolean = displayWidth > 0 &&
        displayHeight > 0 &&
        windowWidth > 0 &&
        windowHeight > 0 &&
        (windowWidth < displayWidth || windowHeight < displayHeight)

    fun pinnedFrame(
        containerScreenX: Int,
        containerScreenY: Int,
        containerWidth: Int,
        containerHeight: Int,
        displayWidth: Int,
        displayHeight: Int,
    ): PinnedFrame {
        if (!needsFullscreenRestore(containerWidth, containerHeight, displayWidth, displayHeight)) {
            return PinnedFrame(displayWidth, displayHeight, 0, 0, pinned = false)
        }
        return PinnedFrame(
            width = displayWidth,
            height = displayHeight,
            translationX = -containerScreenX,
            translationY = -containerScreenY,
            pinned = true,
        )
    }

    data class PinnedFrame(
        val width: Int,
        val height: Int,
        val translationX: Int,
        val translationY: Int,
        val pinned: Boolean,
    )
}
