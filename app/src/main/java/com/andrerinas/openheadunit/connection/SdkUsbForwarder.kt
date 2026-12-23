package com.andrerinas.openheadunit.connection

import android.content.Context
import android.content.Intent
import android.hardware.usb.UsbManager
import com.andrerinas.openheadunit.App
import com.andrerinas.openheadunit.utils.AppLog

internal class SdkUsbForwarder {
    companion object {
        const val ATTACH = "com.syncore.carlink.action.USB_DEVICE_ATTACHED"
    }

    private var sent: UsbPhone? = null

    @Synchronized fun reset() { sent = null }

    @Synchronized fun deliver(phone: UsbPhone, visible: UsbPhone?, granted: Boolean, send: () -> Unit) {
        if (!granted || phone != visible || phone == sent) return
        send()
        sent = phone
    }

    fun forward(context: Context, phone: UsbPhone) {
        if (!App.get(context).sdkUsbRegistered) return
        try {
            val usb = context.getSystemService(Context.USB_SERVICE) as UsbManager
            val device = usb.deviceList[phone.path] ?: return
            deliver(phone, UsbPhone.identify(device), usb.hasPermission(device)) {
                context.sendBroadcast(Intent(ATTACH).setPackage(context.packageName)
                    .putExtra(UsbManager.EXTRA_DEVICE, device))
                AppLog.i("USBtrace SDK attach forwarded id=${phone.id} aoa=${phone.accessory}")
            }
        } catch (error: RuntimeException) {
            AppLog.w("USBtrace SDK attach failed ${error.javaClass.simpleName}")
        }
    }
}
