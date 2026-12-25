package com.andrerinas.openheadunit.icoca

import kotlin.math.min
import kotlin.math.roundToInt

internal object FloatingWindowGeometry {
    private const val WINDOW_HEIGHT_FRACTION = 0.98f
    private const val ACTION_BAR_WIDTH_FACTOR = 0.15f
    private const val ACTION_BUTTON_SIZE_FACTOR = 0.7f
    private const val ACTION_BUTTON_GAP_FACTOR = 0.38f

    data class OverlayMetrics(
        val contentWidth: Int,
        val contentHeight: Int,
        val actionBarHeight: Int,
        val buttonSize: Int,
        val buttonGap: Int,
    )

    fun contentSize(
        sourceWidth: Int,
        sourceHeight: Int,
        displayWidth: Int,
        displayHeight: Int,
        actionBarHeight: Int,
        minWindowWidth: Int = 1,
    ): Pair<Int, Int> {
        val portraitWidth = min(sourceWidth, sourceHeight).coerceAtLeast(1)
        val portraitHeight = maxOf(sourceWidth, sourceHeight).coerceAtLeast(1)
        val maxWidth = maxOf(displayWidth, displayHeight).coerceAtLeast(minWindowWidth)
        val shortSide = min(displayWidth, displayHeight).coerceAtLeast(1)
        val totalHeight = (shortSide * WINDOW_HEIGHT_FRACTION).roundToInt()
        val maxContentHeight = (totalHeight - actionBarHeight).coerceAtLeast(1)
        val scale = min(
            maxWidth.toFloat() / portraitWidth,
            maxContentHeight.toFloat() / portraitHeight,
        )
        return (portraitWidth * scale).roundToInt().coerceAtLeast(1) to
            (portraitHeight * scale).roundToInt().coerceAtLeast(1)
    }

    fun overlayMetrics(
        sourceWidth: Int,
        sourceHeight: Int,
        displayWidth: Int,
        displayHeight: Int,
        minWindowWidth: Int = 1,
    ): OverlayMetrics {
        val (contentWidth, contentHeight) = contentSize(
            sourceWidth = sourceWidth,
            sourceHeight = sourceHeight,
            displayWidth = displayWidth,
            displayHeight = displayHeight,
            actionBarHeight = 0,
            minWindowWidth = minWindowWidth,
        )
        val actionBarHeight =
            (contentWidth * ACTION_BAR_WIDTH_FACTOR).roundToInt().coerceAtLeast(1)
        val buttonSize =
            (actionBarHeight * ACTION_BUTTON_SIZE_FACTOR).roundToInt().coerceAtLeast(1)
        val buttonGap =
            (buttonSize * ACTION_BUTTON_GAP_FACTOR).roundToInt().coerceAtLeast(1)
        return OverlayMetrics(
            contentWidth = contentWidth,
            contentHeight = contentHeight,
            actionBarHeight = actionBarHeight,
            buttonSize = buttonSize,
            buttonGap = buttonGap,
        )
    }
}
