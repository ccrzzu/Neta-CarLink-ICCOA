package com.andrerinas.openheadunit.main

import com.andrerinas.openheadunit.vehicle.VehicleValues
import org.junit.Assert.*
import org.junit.Test

class VehicleValuesTest {
    @Test fun wheelOrderAndConversion() {
        val v = VehicleValues.format(0x2161057f, floatArrayOf(230f,240f,250f,260f))
        assertTrue(v.startsWith("左前胎压　2.30 bar"))
        assertTrue(v.lines()[3].startsWith("右后胎压　2.60 bar"))
        assertEquals(v, VehicleValues.format(0x2161057f, arrayOf(230f,240f,250f,260f)))
    }
    @Test fun unknownArraysKeepRawValues() {
        assertEquals("[1, 2]", VehicleValues.format(42, intArrayOf(1,2)))
    }
}
