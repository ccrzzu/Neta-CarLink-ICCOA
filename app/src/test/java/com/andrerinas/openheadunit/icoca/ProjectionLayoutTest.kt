package com.andrerinas.openheadunit.icoca

import org.junit.Assert.*
import org.junit.Test

class ProjectionLayoutTest {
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
