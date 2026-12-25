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
    ) {
        val chromeSize: Int
            get() = min(contentWidth, contentHeight).coerceAtLeast(1)
    }

    fun isLandscapeSource(
        sourceWidth: Int,
        sourceHeight: Int,
        displayModeName: String = "",
    ): Boolean = displayModeName.contains("LANDSCAPE") || sourceWidth > sourceHeight

    fun contentSize(
        sourceWidth: Int,
        sourceHeight: Int,
        displayWidth: Int,
        displayHeight: Int,
        actionBarHeight: Int,
        minWindowWidth: Int = 1,
        displayModeName: String = "",
    ): Pair<Int, Int> {
        val portrait = portraitContentSize(
            sourceWidth = sourceWidth,
            sourceHeight = sourceHeight,
            displayWidth = displayWidth,
            displayHeight = displayHeight,
            actionBarHeight = actionBarHeight,
            minWindowWidth = minWindowWidth,
        )
        if (!isLandscapeSource(sourceWidth, sourceHeight, displayModeName)) {
            return portrait
        }
        return landscapeContentSize(
            sourceWidth = sourceWidth,
            sourceHeight = sourceHeight,
            displayWidth = displayWidth,
            displayHeight = displayHeight,
            portraitWidth = portrait.first,
        )
    }

    fun overlayMetrics(
        sourceWidth: Int,
        sourceHeight: Int,
        displayWidth: Int,
        displayHeight: Int,
        minWindowWidth: Int = 1,
        displayModeName: String = "",
    ): OverlayMetrics {
        val (contentWidth, contentHeight) = contentSize(
            sourceWidth = sourceWidth,
            sourceHeight = sourceHeight,
            displayWidth = displayWidth,
            displayHeight = displayHeight,
            actionBarHeight = 0,
            minWindowWidth = minWindowWidth,
            displayModeName = displayModeName,
        )
        val chromeWidth = min(contentWidth, contentHeight).coerceAtLeast(1)
        val actionBarHeight =
            (chromeWidth * ACTION_BAR_WIDTH_FACTOR).roundToInt().coerceAtLeast(1)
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

    private fun portraitContentSize(
        sourceWidth: Int,
        sourceHeight: Int,
        displayWidth: Int,
        displayHeight: Int,
        actionBarHeight: Int,
        minWindowWidth: Int,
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

    private fun landscapeContentSize(
        sourceWidth: Int,
        sourceHeight: Int,
        displayWidth: Int,
        displayHeight: Int,
        portraitWidth: Int,
    ): Pair<Int, Int> {
        val landscapeSourceWidth = maxOf(sourceWidth, sourceHeight).coerceAtLeast(1)
        val landscapeSourceHeight = min(sourceWidth, sourceHeight).coerceAtLeast(1)
        var height = portraitWidth.coerceAtLeast(1)
        var width = (height.toFloat() * landscapeSourceWidth / landscapeSourceHeight)
            .roundToInt()
            .coerceAtLeast(1)
        val maxWidth = maxOf(displayWidth, displayHeight).coerceAtLeast(1)
        val maxHeight = min(displayWidth, displayHeight).coerceAtLeast(1)
        if (width > maxWidth) {
            val scale = maxWidth.toFloat() / width
            width = maxWidth
            height = (height * scale).roundToInt().coerceAtLeast(1)
        }
        if (height > maxHeight) {
            val scale = maxHeight.toFloat() / height
            height = maxHeight
            width = (width * scale).roundToInt().coerceAtLeast(1)
        }
        return width to height
    }
}
