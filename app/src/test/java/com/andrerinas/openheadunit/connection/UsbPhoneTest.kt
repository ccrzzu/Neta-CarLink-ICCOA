package com.andrerinas.openheadunit.connection

import org.junit.Assert.*
import org.junit.Test

class UsbPhoneTest {
    private val phone = UsbPhone(3002, "/dev/bus/usb/003/002", 0x22d9, 0x2769)
    private val aoa = UsbPhone(3003, "/dev/bus/usb/003/003", 0x18d1, 0x2d01)
    private val other = phone.copy(id = 1003, path = "/dev/bus/usb/001/003")

    @Test fun storageAndUnknownPeripheralsCannotClaimTheConnection() {
        assertFalse(UsbPhone.candidate(true, true, true, 0x0781))
        assertFalse(UsbPhone.candidate(true, false, true, 0x22d9))
        assertFalse(UsbPhone.candidate(false, false, true, 0x0781))
        assertTrue(UsbPhone.candidate(false, false, true, 0x22d9))
        assertTrue(UsbPhone.candidate(false, false, true, 0x04e8))
        assertTrue(UsbPhone.candidate(false, true, false, 0x1234))
    }

    @Test fun onlyTrackedAbsentPhoneCanBeRemoved() {
        assertFalse(phone.acceptsDetach(null, emptyList(), 1, 1))
        assertFalse(other.acceptsDetach(phone, emptyList(), 1, 1))
        assertFalse(phone.acceptsDetach(phone, listOf(phone), 1, 1))
        assertTrue(phone.acceptsDetach(phone, emptyList(), 1, 1))
    }

    @Test fun lateDetachAndReusedIdCannotClearNewSession() {
        assertFalse(phone.acceptsDetach(aoa, listOf(aoa), 1, 1))
        assertFalse(phone.acceptsDetach(phone, emptyList(), 1, 2))
        assertFalse(phone.acceptsDetach(phone.copy(pid = 0x2772), emptyList(), 2, 2))
        assertFalse(phone.acceptsDetach(phone.copy(path = other.path), emptyList(), 2, 2))
    }

    @Test fun normalToAccessoryOverlapOnSameBusIsAllowedBeforeConnection() {
        assertTrue(phone.possibleSwitch(false, false))
        assertFalse(phone.possibleSwitch(true, false))
        assertFalse(phone.possibleSwitch(false, true))
        assertFalse(aoa.possibleSwitch(false, false))
        assertTrue(aoa.acceptsAttach(phone, listOf(phone, aoa), false))
        assertFalse(aoa.acceptsAttach(other, listOf(other, aoa), false))
        assertFalse(phone.acceptsAttach(aoa, listOf(aoa, phone), true))
    }

    @Test fun missingOrAmbiguousAttachDoesNotReplacePhone() {
        assertFalse(phone.acceptsAttach(null, emptyList(), false))
        assertFalse(phone.acceptsAttach(null, listOf(phone, other), false))
        assertFalse(other.acceptsAttach(phone, listOf(other), true))
        assertFalse(other.acceptsAttach(aoa, listOf(aoa, other), true))
        assertTrue(aoa.acceptsAttach(aoa, listOf(aoa), true))
        assertNull(UsbPhone.select(listOf(aoa, aoa.copy(id = 3004))))
    }
}
