package com.andrerinas.openheadunit.icoca

/**
 * Window/mirror overlay cards sit in a top-right stack with fixed heights.
 * Neta HU logical density is 160 dpi, so these dp values match pixels.
 */
internal object OverlaySideCardsPolicy {
    const val TOP_MARGIN_DP = 16
    const val GAP_DP = 12
    const val NAV_HEIGHT_DP = 156
    const val MUSIC_HEIGHT_DP = 200
    const val CLOCK_HEIGHT_DP = 176
    const val WEATHER_HEIGHT_DP = 168

    fun stackHeightDp(navigating: Boolean): Int {
        var height = TOP_MARGIN_DP + CLOCK_HEIGHT_DP + GAP_DP + WEATHER_HEIGHT_DP + GAP_DP + MUSIC_HEIGHT_DP
        if (navigating) height += NAV_HEIGHT_DP + GAP_DP
        return height
    }

    fun fits(screenHeightDp: Int, navigating: Boolean): Boolean =
        stackHeightDp(navigating) <= screenHeightDp
}
