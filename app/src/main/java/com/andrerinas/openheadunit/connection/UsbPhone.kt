package com.andrerinas.openheadunit.connection

import android.hardware.usb.UsbDevice

/** One Android enumeration, not a permanent phone identifier. */
internal data class UsbPhone(val id: Int, val path: String, val vid: Int, val pid: Int) {
    val accessory get() = vid == 0x18d1 && pid in 0x2d00..0x2d01

    fun acceptsAttach(current: UsbPhone?, visible: List<UsbPhone>, active: Boolean): Boolean {
        if (this !in visible) return false
        if (this == current) return true
        if (current != null) {
            val sameBus = path.substringBeforeLast('/') == current.path.substringBeforeLast('/')
            // Android may expose both enumerations briefly. Never replace a live accessory.
            if (current in visible && (active || current.accessory || !accessory || !sameBus)) return false
            if (active && (!accessory || !sameBus)) return false
        }
        return select(visible) == this
    }

    fun acceptsDetach(current: UsbPhone?, visible: List<UsbPhone>, eventEpoch: Long, session: Long) =
        eventEpoch == session && this == current && this !in visible

    fun possibleSwitch(active: Boolean, paused: Boolean) = !accessory && !active && !paused

    companion object {
        fun select(visible: List<UsbPhone>): UsbPhone? {
            val accessories = visible.filter { it.accessory }
            return if (accessories.isEmpty()) visible.singleOrNull() else accessories.singleOrNull()
        }

        fun candidate(storage: Boolean, android: Boolean, vendorInterface: Boolean, vid: Int) =
            !storage && (android || vendorInterface && (vid == 0x22d9 || vid == 0x04e8))

        fun storageOnly(d: UsbDevice) = if (d.interfaceCount == 0) d.deviceClass == 8
                else (0 until d.interfaceCount).all { d.getInterface(it).interfaceClass == 8 }

        fun identify(d: UsbDevice): UsbPhone? {
            val key = UsbPhone(d.deviceId, d.deviceName, d.vendorId, d.productId)
            if (key.accessory) return key
            val storage = storageOnly(d)
            if (storage) return null
            val phoneInterface = UsbDeviceCompat.isAndroidDevice(d)
            val vendorInterface = (0 until d.interfaceCount).any { d.getInterface(it).interfaceClass == 255 }
            return key.takeIf { candidate(storage, phoneInterface, vendorInterface, key.vid) }
        }
    }
}
