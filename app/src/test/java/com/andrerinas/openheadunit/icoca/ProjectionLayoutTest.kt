package com.andrerinas.openheadunit.icoca

import org.junit.Assert.*
import org.junit.Test

class ProjectionLayoutTest {
    @Test fun sdkUsesOrientedContentOnceAndFitsDecodedMirror() {
        assertEquals(540 to 1080, ProjectionLayout.sdkBounds(1690, 1080, 1410 to 2820))
        assertEquals(1690 to 845, ProjectionLayout.sdkBounds(1690, 1080, 2820 to 1410))
        assertEquals(1080 to 476, ProjectionLayout.sdkBounds(1080, 2460, 1080 to 476))
        assertEquals(1690 to 1080, ProjectionLayout.sdkBounds(1690, 1080, null))
        assertNull(ProjectionLayout.sdkBounds(0, 1080, null))
    }

    @Test fun keepsAllRowsAboveClimateControls() {
        val (x, y) = ProjectionLayout.transform(1920, 960, 1920, 1080, ProjectionLayout.Scale.AUTO)
        assertEquals(960f / 1080, x, 0.0001f)
        assertEquals(1f, y, 0f)
        assertEquals(1f to 1f, ProjectionLayout.transform(1920, 1080, 1920, 1080, ProjectionLayout.Scale.AUTO))
    }

    @Test fun scaleOverrides() {
        assertEquals(1f to 1.125f, ProjectionLayout.transform(1920, 960, 1920, 1080, ProjectionLayout.Scale.COVER))
        assertEquals(1f to 1f, ProjectionLayout.transform(1920, 960, 1920, 1080, ProjectionLayout.Scale.STRETCH))
        assertEquals(1f to 0.5f, ProjectionLayout.transform(800, 800, 1600, 800, ProjectionLayout.Scale.FIT))
    }

    @Test fun touchUsesLocalExtentOnce() {
        assertEquals(540, ProjectionLayout.coordinate(480f, 960, 1080))
        assertEquals(1079, ProjectionLayout.coordinate(960f, 960, 1080))
        assertEquals(0, ProjectionLayout.coordinate(-1f, 960, 1080))
    }

    @Test fun autoUsesLogicalDensityAndManual140OverridesIt() {
        fun dpi(choice: Int, system: Int) =
            CastQuality.select(1920, 1080, 0, 0, choice, system, 30, { _, _, _ -> true }).dpi
        assertEquals(160, dpi(0, 160))
        assertEquals(200, dpi(0, 200))
        assertEquals(140, dpi(140, 160))
    }

    @Test fun manual1080pUsesTheFullMatchingPanel() {
        val quality = CastQuality.select(
            1920, 1080, 1920, 1080, 0, 160, 60, { _, _, _ -> true },
        )
        assertEquals(1920 to 1080, quality.width to quality.height)
    }

    @Test fun manualPresetNeverUpscalesBeyondTheNativePanel() {
        val quality = CastQuality.select(
            1280, 720, 1920, 1080, 0, 160, 60, { _, _, _ -> true },
        )
        assertEquals(1280 to 720, quality.width to quality.height)
    }

    @Test fun manual720pDownscalesAFullHdPanel() {
        val quality = CastQuality.select(
            1920, 1080, 1280, 720, 0, 160, 60, { _, _, _ -> true },
        )
        assertEquals(1280 to 720, quality.width to quality.height)
    }

    @Test fun landscapeLeavesSpaceForNavigation() {
        for ((w, h) in listOf(1920 to 1080, 1920 to 960, 1280 to 720, 2560 to 1440)) {
            assertFalse(ProjectionLayout.showCards(w, h))
            assertEquals(h, ProjectionLayout.stageHeight(w, h))
            val (vw, vh) = checkNotNull(ProjectionLayout.videoSize(w, h))
            assertEquals(w to h, vw to vh)
            assertEquals(w.toDouble() / h, vw.toDouble() / vh, 0.04)
        }
    }

    @Test fun splitPanelAvoidsNarrowCards() {
        assertFalse(ProjectionLayout.showCards(720, 960, true))
        assertTrue(ProjectionLayout.showCards(1280, 960, true))
    }

    @Test fun defaultSplitUsesEveryRow() {
        assertFalse(ProjectionLayout.showCards(1568, 1200))
        assertEquals(1200, ProjectionLayout.stageHeight(1568, 1200))
        assertEquals(1568 to 1200, ProjectionLayout.videoSize(1568, 1200))
    }

    @Test fun enabledCardsStillRespectWideWindows() {
        assertFalse(ProjectionLayout.showCards(1920, 1080, true))
    }

    @Test fun waitsForMeasurement() {
        assertNull(ProjectionLayout.videoSize(0, 1200))
        assertNull(ProjectionLayout.videoSize(1568, 0))
    }

    @Test fun matchesCardStage() {
        assertTrue(ProjectionLayout.showCards(1568, 1200, true))
        assertEquals(896, ProjectionLayout.stageHeight(1568, 1200, true))
        assertEquals(1568 to 896, ProjectionLayout.videoSize(1568, 1200, cards = true))
    }

    @Test fun wideSplitUsesWholeStage() {
        assertFalse(ProjectionLayout.showCards(1568, 784))
        assertEquals(1568 to 784, ProjectionLayout.videoSize(1568, 784))
    }

    @Test fun tallDisplayPreservesNativeCardArea() {
        val (w, h) = checkNotNull(ProjectionLayout.videoSize(1568, 2400, cards = true))
        assertTrue(h > w)
        assertEquals(1568 to 2096, w to h)
        assertEquals(0, w % 16)
        assertEquals(0, h % 16)
    }
}
