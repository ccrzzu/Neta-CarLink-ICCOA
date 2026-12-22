package com.andrerinas.openheadunit.connection

// Android grants access per enumeration. Never share an in-flight request across AOA IDs.
internal object UsbGrantGate {
    private val pending = mutableMapOf<Int, Long>()

    @Synchronized fun begin(id: Int, granted: Boolean, now: Long): Boolean {
        pending.entries.removeAll { now - it.value >= 15000L }
        if (granted) {
            pending.remove(id)
            return false
        }
        if (id in pending) return false
        pending[id] = now
        return true
    }

    @Synchronized fun finish(id: Int, now: Long): Long? = pending.remove(id)?.let { now - it }
}
