package com.andrerinas.openheadunit.connection

import org.junit.Assert.assertEquals
import org.junit.Test

class SdkUsbForwarderTest {
    private val gate = SdkUsbForwarder()
    private val phone = UsbPhone(1, "/001", 0x22d9, 1)
    private val aoa = UsbPhone(2, "/002", 0x18d1, 0x2d00)

    @Test fun waitForPermissionAndRejectStaleEvents() {
        gate.deliver(phone, phone, false) { error("not granted") }
        gate.deliver(phone, null, true) { error("removed") }
        gate.deliver(phone, aoa, true) { error("replaced") }
        var count = 0
        repeat(3) { gate.deliver(phone, phone, true) { count++ } }
        assertEquals(1, count)
    }

    @Test fun newEnumerationAndReplugCanNotifyAgain() {
        val events = mutableListOf<Int>()
        for (d in listOf(phone, aoa, aoa)) gate.deliver(d, d, true) { events.add(d.id) }
        gate.reset()
        gate.deliver(aoa, aoa, true) { events.add(aoa.id) }
        assertEquals(listOf(1, 2, 2), events)
    }
}
