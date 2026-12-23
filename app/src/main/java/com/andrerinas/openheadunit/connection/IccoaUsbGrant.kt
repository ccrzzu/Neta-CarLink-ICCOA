package com.andrerinas.openheadunit.connection

import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.hardware.usb.UsbManager
import androidx.core.content.ContextCompat
import com.andrerinas.openheadunit.utils.AppLog

internal class GrantAttempt {
    private var requested: UsbPhone? = null
    private var generation = 0

    fun begin(phone: UsbPhone): Int? {
        if (requested == phone) return null
        requested = phone
        return ++generation
    }

    fun current(token: Int, visible: UsbPhone?): Boolean =
        requested != null && requested == visible && token == generation

    fun reset() { requested = null }
}

// Application lifetime: the USB activity may finish before the system dialog closes.
internal class IccoaUsbGrant(private val context: Context, private val bridge: IcocaBridge) {
    private val usb = context.getSystemService(Context.USB_SERVICE) as UsbManager
    private val action = context.packageName + ".ICCOA_USB_GRANT"
    private val attempt = GrantAttempt()
    private var pending: PendingIntent? = null

    init {
        ContextCompat.registerReceiver(context, object : BroadcastReceiver() {
            override fun onReceive(context: Context, intent: Intent) {
                val phone = bridge.manager.trackedUsb ?: return
                if (!attempt.current(intent.getIntExtra("token", -1), phone)) return
                pending = null
                val granted = ready(phone)
                AppLog.i("USBtrace grant result id=${phone.id} granted=$granted")
                if (granted) bridge.manager.usbAuthorized()
            }
        }, IntentFilter(action), ContextCompat.RECEIVER_NOT_EXPORTED)
    }

    fun reset() {
        pending?.cancel()
        pending = null
        attempt.reset()
    }

    fun retryDenied(phone: UsbPhone) {
        if (pending != null) return
        attempt.reset()
        ready(phone, request = true)
    }

    fun ready(phone: UsbPhone?, request: Boolean = false): Boolean {
        try {
            val devices = usb.deviceList
            val storage = devices.values.filter { UsbPhone.storageOnly(it) }
            val blocked = storage.count { !usb.hasPermission(it) }
            val device = phone?.let { devices[it.path] }
            val matches = device != null && UsbPhone.identify(device) == phone
            val granted = matches && device != null && usb.hasPermission(device)
            AppLog.i("USBtrace scan gate id=${phone?.id} visible=$matches granted=$granted storage=${storage.size} ungrantedStorage=$blocked")
            if (!request || granted || !matches || phone == null || device == null) return granted
            val token = attempt.begin(phone) ?: return false
            pending?.cancel()
            val callback = PendingIntent.getBroadcast(context, token,
                Intent(action).setPackage(context.packageName).putExtra("token", token),
                PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_ONE_SHOT)
            pending = callback
            AppLog.i("USBtrace grant request id=${phone.id} aoa=${phone.accessory}")
            usb.requestPermission(device, callback)
        } catch (e: RuntimeException) {
            if (request) reset()
            AppLog.w("USBtrace permission check failed ${e.javaClass.simpleName}")
        }
        return false
    }
}
