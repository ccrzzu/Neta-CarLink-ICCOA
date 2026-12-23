package com.syncore.carlink.common.ability.util

// The SDK's legacy switch forces 256 after selection. MiAuto negotiates the bit explicitly.
object SharedPreferenceUtils {
    @JvmStatic fun getInstance(context: android.content.Context?) = this
    fun getBoolean(key: String, fallback: Boolean) = if (key == "supportWindowCast") false else fallback
}

object CrlAudioTune {
    @JvmStatic fun boostPlayThread() {
        runCatching { android.os.Process.setThreadPriority(android.os.Process.THREAD_PRIORITY_AUDIO) }
    }
}
object CrlMicFix {
    @JvmStatic fun applyTo(enabled: Boolean) = enabled
}
