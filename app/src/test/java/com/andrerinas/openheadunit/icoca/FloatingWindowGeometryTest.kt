package com.andrerinas.openheadunit.icoca

import org.junit.Assert.assertEquals
import org.junit.Test

class FloatingWindowGeometryTest {
    @Test
    fun usesReportedPhoneRatioNearFullShortEdge() {
        val size = FloatingWindowGeometry.contentSize(
            sourceWidth = 1234,
            sourceHeight = 2710,
            displayWidth = 1920,
            displayHeight = 1080,
            actionBarHeight = 44,
        )

        assertEquals(462, size.first)
        assertEquals(1014, size.second)
    }

    @Test
    fun normalizesLandscapeSourceToPortrait() {
        val portrait = FloatingWindowGeometry.contentSize(
            sourceWidth = 1234,
            sourceHeight = 2710,
            displayWidth = 1920,
            displayHeight = 1080,
            actionBarHeight = 44,
        )
        val rotated = FloatingWindowGeometry.contentSize(
            sourceWidth = 2710,
            sourceHeight = 1234,
            displayWidth = 1920,
            displayHeight = 1080,
            actionBarHeight = 44,
        )

        assertEquals(portrait, rotated)
    }

    @Test
    fun fallbackHeightStillFitsDisplay() {
        val size = FloatingWindowGeometry.contentSize(
            sourceWidth = 1440,
            sourceHeight = 3200,
            displayWidth = 1920,
            displayHeight = 1080,
            actionBarHeight = 44,
        )

        assertEquals(1058, size.second + 44)
        assertEquals(456, size.first)
    }

    @Test
    fun overlayActionBarUsesCompactReferenceProportions() {
        val metrics = FloatingWindowGeometry.overlayMetrics(
            sourceWidth = 1234,
            sourceHeight = 2710,
            displayWidth = 1920,
            displayHeight = 1080,
        )

        assertEquals(482, metrics.contentWidth)
        assertEquals(1058, metrics.contentHeight)
        assertEquals(72, metrics.actionBarHeight)
        assertEquals(50, metrics.buttonSize)
        assertEquals(19, metrics.buttonGap)
    }
}
