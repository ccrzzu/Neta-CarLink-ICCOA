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
    fun keepsPortraitWindowWhenPhoneReportsPortrait() {
        val portrait = FloatingWindowGeometry.contentSize(
            sourceWidth = 1234,
            sourceHeight = 2710,
            displayWidth = 1920,
            displayHeight = 1080,
            actionBarHeight = 44,
        )
        val stillPortrait = FloatingWindowGeometry.contentSize(
            sourceWidth = 1234,
            sourceHeight = 2710,
            displayWidth = 1920,
            displayHeight = 1080,
            actionBarHeight = 44,
            displayModeName = "PORTRAIT_WINDOW",
        )

        assertEquals(portrait, stillPortrait)
        assertEquals(462, portrait.first)
        assertEquals(1014, portrait.second)
    }

    @Test
    fun landscapeWindowHeightMatchesPortraitWidth() {
        val portrait = FloatingWindowGeometry.contentSize(
            sourceWidth = 1234,
            sourceHeight = 2710,
            displayWidth = 1920,
            displayHeight = 1080,
            actionBarHeight = 44,
        )
        val landscape = FloatingWindowGeometry.contentSize(
            sourceWidth = 2710,
            sourceHeight = 1234,
            displayWidth = 1920,
            displayHeight = 1080,
            actionBarHeight = 44,
        )

        assertEquals(portrait.first, landscape.second)
        assertEquals(1015, landscape.first)
        assertEquals(462, landscape.second)
    }

    @Test
    fun landscapeFullscreenFeishuFitsReportedRatio() {
        val metrics = FloatingWindowGeometry.overlayMetrics(
            sourceWidth = 2710,
            sourceHeight = 1524,
            displayWidth = 1920,
            displayHeight = 1080,
            displayModeName = "LANDSCAPE_FULLSCREEN",
        )

        assertEquals(1058, metrics.contentWidth)
        assertEquals(595, metrics.contentHeight)
        assertEquals(89, metrics.actionBarHeight)
        assertEquals(62, metrics.buttonSize)
        assertEquals(24, metrics.buttonGap)
    }

    @Test
    fun landscapeModeWithPortraitDimensionsStillUsesLandscapeWindow() {
        val landscape = FloatingWindowGeometry.overlayMetrics(
            sourceWidth = 1524,
            sourceHeight = 2710,
            displayWidth = 1920,
            displayHeight = 1080,
            displayModeName = "LANDSCAPE_FULLSCREEN",
        )

        assertEquals(1058, landscape.contentWidth)
        assertEquals(595, landscape.contentHeight)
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
