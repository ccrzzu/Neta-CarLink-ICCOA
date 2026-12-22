package com.andrerinas.openheadunit.connection

import android.content.Context
import android.hardware.usb.UsbDevice
import android.hardware.usb.UsbManager
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import com.andrerinas.openheadunit.utils.AppLog

// Observe all broadcasts before phone filtering. Never open an interface or request access.
internal object UsbTimeline {
    private val handler = Handler(Looper.getMainLooper())
    private var sequence = 0
    private var previous = "unknown"
    private var pending: Pair<Int, Long>? = null

    fun ignoreStorage(context: Context, device: UsbDevice): Boolean {
        val count = device.interfaceCount
        val storageOnly = if (count == 0) device.deviceClass == 8
            else (0 until count).all { device.getInterface(it).interfaceClass == 8 }
        if (!storageOnly || !com.andrerinas.openheadunit.utils.Settings(context).ignoreUsbStorage) return false
        AppLog.i("USBtrace ignored storage id=${device.deviceId}")
        return true
    }

    private fun kind(d: UsbDevice): String = when {
        d.vendorId == 0x18d1 && d.productId in 0x2d00..0x2d05 -> "aoa"
        d.deviceClass == 8 || (0 until d.interfaceCount).any { d.getInterface(it).interfaceClass == 8 } -> "storage"
        d.vendorId == 0x22d9 -> "oppo"
        else -> "other"
    }

    private fun describe(d: UsbDevice) =
        "${kind(d)}:${d.vendorId.toString(16)}:${d.productId.toString(16)} id=${d.deviceId} path=${d.deviceName}"

    fun record(context: Context, action: String, device: UsbDevice) {
        runCatching {
            val usb = context.applicationContext.getSystemService(Context.USB_SERVICE) as UsbManager
            val t = SystemClock.elapsedRealtime()
            val id = ++sequence
            val role = kind(device)
            AppLog.i("USBtrace #$id t=$t ${action.substringAfterLast('.')} ${describe(device)} previous=$previous")
            fun snapshot() {
                runCatching {
                    val list = usb.deviceList.values.sortedBy { it.deviceName }.joinToString { describe(it) }
                    previous = "[$list]"
                    AppLog.i("USBtrace #$id +${SystemClock.elapsedRealtime()-t}ms visible=$previous")
                }.onFailure { AppLog.i("USBtrace #$id snapshot unavailable") }
            }
            snapshot()
            if (action == UsbManager.ACTION_USB_DEVICE_DETACHED) {
                if (role == "aoa") {
                    pending = id to t
                    handler.postDelayed({
                        if (pending?.first == id) {
                            AppLog.i("USBtrace #$id no AOA attach broadcast within 10s")
                            snapshot()
                        }
                    }, 10000L)
                }
                handler.postDelayed({ snapshot() }, 500L)
                handler.postDelayed({ snapshot() }, 2500L)
            } else if (action == UsbManager.ACTION_USB_DEVICE_ATTACHED && role == "aoa") {
                pending?.let { (old, since) ->
                    AppLog.i("USBtrace #$old -> #$id AOA return after ${t-since}ms")
                }
                pending = null
            }
            Unit
        }.onFailure { AppLog.i("USBtrace capture failed ${it.javaClass.simpleName}") }
    }
}
