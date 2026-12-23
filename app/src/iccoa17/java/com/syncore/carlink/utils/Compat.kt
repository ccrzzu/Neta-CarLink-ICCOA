package com.syncore.carlink.utils

// Wired-only integration. No host hotspot credentials or vendor UI.
object ApConfig {
    @JvmStatic fun isEnabled() = false
    @JvmStatic fun ip(value: String?) = value ?: ""
    @JvmStatic fun psk() = ""
    @JvmStatic fun ssid() = ""
}
object CrlHotspotState {
    @JvmStatic fun apIpAddress() = ""
    @JvmStatic fun state() = 11
    @JvmStatic fun tetherIfaces() = emptyArray<String>()
}
object CrlP2pCap { @JvmStatic fun markBroken() {} }
object EmulatorUtils { @JvmStatic fun v634CarName(name: String?) = name }
object CrlExitNotice {
    @JvmStatic fun showLinkFail() { android.util.Log.w("MiAuto", "SDK link failure") }
}

// Never pass arbitrary SDK messages to logcat.
object LogUtils {
    @JvmStatic fun d(tag: String?, text: String?) { NoLog.d(tag, text) }
    @JvmStatic fun i(tag: String?, text: String?) { NoLog.i(tag, text) }
    @JvmStatic fun v988Write(text: String?) {}
}
object NoLog {
    private fun record(tag: String?, text: String?): Int {
        if (tag == null || text == null) return 0
        val token = com.miauto.app.CastTrace.classify("D/$tag: $text") ?: return 0
        com.andrerinas.openheadunit.utils.AppLog.i("Sdk164 tokens=$token")
        return 0
    }
    @JvmStatic @JvmOverloads fun d(tag: String?, text: String?, error: Throwable? = null) = record(tag, text)
    @JvmStatic @JvmOverloads fun e(tag: String?, text: String?, error: Throwable? = null) = record(tag, text)
    @JvmStatic @JvmOverloads fun i(tag: String?, text: String?, error: Throwable? = null) = record(tag, text)
    @JvmStatic @JvmOverloads fun v(tag: String?, text: String?, error: Throwable? = null) = record(tag, text)
    @JvmStatic @JvmOverloads fun w(tag: String?, text: String?, error: Throwable? = null) = record(tag, text)
}
