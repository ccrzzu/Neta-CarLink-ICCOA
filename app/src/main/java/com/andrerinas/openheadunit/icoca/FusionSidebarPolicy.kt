package com.andrerinas.openheadunit.icoca

import kotlin.math.roundToInt

/** Shared geometry for the fusion-window app sidebar and the floating projection window. */
internal object FusionSidebarPolicy {
    private const val BASE_WIDTH_FRACTION = 0.27f
    private const val MIN_WIDTH_DP = 160
    private const val MAX_WIDTH_DP = 240
    private const val MAX_WIDTH_FRACTION = 0.42f
    private const val SIDE_MARGIN_DP = 8
    private const val WINDOW_GAP_DP = 12

    fun panelWidth(hostWidth: Int, density: Float): Int {
        if (hostWidth <= 0) return 0
        val preferred = minOf(
            (hostWidth * BASE_WIDTH_FRACTION).roundToInt(),
            (MAX_WIDTH_DP * density).roundToInt(),
        )
        val minimum = minOf(
            (MIN_WIDTH_DP * density).roundToInt(),
            (hostWidth * MAX_WIDTH_FRACTION).roundToInt(),
        )
        return maxOf(preferred, minimum).coerceAtMost(hostWidth)
    }

    fun defaultOverlayX(
        hostWidth: Int,
        density: Float,
        floatingWindowWidth: Int,
    ): Int {
        val panel = panelWidth(hostWidth, density)
        val desired =
            (SIDE_MARGIN_DP * density).roundToInt() +
                panel +
                (WINDOW_GAP_DP * density).roundToInt()
        val maximum = (hostWidth - floatingWindowWidth).coerceAtLeast(0)
        return desired.coerceIn(0, maximum)
    }

    fun panelMarginPx(density: Float): Int = (SIDE_MARGIN_DP * density).roundToInt()
}
