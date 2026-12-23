package com.andrerinas.openheadunit.connection

import org.junit.Assert.*
import org.junit.Test

class GrantAttemptTest {
    private val gate = GrantAttempt()
    private val phone = UsbPhone(2002, "/dev/bus/usb/002/002", 0x22d9, 0x2772)

    @Test fun duplicateEntrypointsAndAoaTransition() {
        val first = gate.begin(phone)!!
        assertNull(gate.begin(phone))
        assertTrue(gate.current(first, phone))
        val aoa = phone.copy(id = 2003, vid = 0x18d1, pid = 0x2d00)
        val next = gate.begin(aoa)!!
        assertFalse(gate.current(first, phone))
        assertTrue(gate.current(next, aoa))
    }

    @Test fun oldGrantCannotResumeAfterReplugWithReusedId() {
        val old = gate.begin(phone)!!
        gate.reset()
        assertFalse(gate.current(old, phone))
        val new = gate.begin(phone)!!
        assertFalse(gate.current(old, phone))
        assertFalse(gate.current(new, null))
        assertTrue(gate.current(new, phone))
    }
}
