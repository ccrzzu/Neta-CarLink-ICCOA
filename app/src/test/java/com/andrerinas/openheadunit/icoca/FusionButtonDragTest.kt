package com.andrerinas.openheadunit.icoca

import org.junit.Assert.assertEquals
import org.junit.Test

class FusionButtonDragTest {
    @Test fun defaultLeavesNavigationClearAndDragStaysInside() {
        val axis = ButtonAxis(540, 60, 8f)
        assertEquals(400f, axis.restore(-1f, 540f - 60 - 80), 0.01f)
        assertEquals(8f, axis.limit(-90f), 0.01f)
        assertEquals(472f, axis.limit(1000f), 0.01f)
    }

    @Test fun restoresRelativePositionAfterResize() {
        val saved = ButtonAxis(540, 60, 8f).fraction(240f)
        assertEquals(120f, ButtonAxis(300, 60, 8f).restore(saved, 0f), 0.01f)
        assertEquals(0f, ButtonAxis(40, 60, 8f).restore(saved, -100f), 0.01f)
    }
}
