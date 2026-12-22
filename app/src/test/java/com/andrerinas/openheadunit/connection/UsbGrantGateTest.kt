package com.andrerinas.openheadunit.connection

import org.junit.Assert.*
import org.junit.Test

class UsbGrantGateTest {
    @Test fun permitModeSwitchAndRetryAfterLostCallback() {
        assertTrue(UsbGrantGate.begin(7, false, 100))
        assertFalse(UsbGrantGate.begin(7, false, 101))
        assertTrue(UsbGrantGate.begin(8, false, 102))
        assertEquals(3L, UsbGrantGate.finish(7, 103))
        assertTrue(UsbGrantGate.begin(7, false, 104))
        assertFalse(UsbGrantGate.begin(7, true, 105))
        assertTrue(UsbGrantGate.begin(8, false, 15102))
        UsbGrantGate.finish(8, 15103)
    }
}
