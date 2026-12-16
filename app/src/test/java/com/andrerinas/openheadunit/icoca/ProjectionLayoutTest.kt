package com.andrerinas.openheadunit.icoca

import org.junit.Assert.*
import org.junit.Test

class ProjectionLayoutTest {
    @Test fun waitsForMeasurement() {
        assertNull(ProjectionLayout.videoSize(0, 1200))
        assertNull(ProjectionLayout.videoSize(1568, 0))
    }

    @Test fun matchesCardStage() {
        assertTrue(ProjectionLayout.showCards(1568, 1200))
        assertEquals(896, ProjectionLayout.stageHeight(1568, 1200))
        assertEquals(1568 to 896, ProjectionLayout.videoSize(1568, 1200))
    }

    @Test fun wideSplitUsesWholeStage() {
        assertFalse(ProjectionLayout.showCards(1568, 784))
        assertEquals(1568 to 784, ProjectionLayout.videoSize(1568, 784))
    }

    @Test fun tallDisplayKeepsOrientationWithinBudget() {
        val (w, h) = checkNotNull(ProjectionLayout.videoSize(1568, 2400))
        assertTrue(h > w)
        assertTrue(w * h <= 1_400_000)
        assertEquals(0, w % 16)
        assertEquals(0, h % 16)
    }
}
