package com.andrerinas.openheadunit.main

import com.andrerinas.openheadunit.main.DisplayDiagnostics.Mode
import org.junit.Assert.*
import org.junit.Test

class DisplayDiagnosticsTest {
    @Test fun excludesHigherRatesAtOtherResolutions() {
        val modes = listOf(Mode(1280,720,120f), Mode(1920,1080,30f), Mode(1920,1080,59.94f))
        assertEquals(59.94f, DisplayDiagnostics.peak(modes,1920,1080))
    }

    @Test fun invalidOrMissingRatesRemainUnknown() {
        assertNull(DisplayDiagnostics.peak(listOf(Mode(1,1,Float.NaN), Mode(1,1,0f)),1,1))
        assertNull(DisplayDiagnostics.peak(emptyList(),1920,1080))
    }
}
