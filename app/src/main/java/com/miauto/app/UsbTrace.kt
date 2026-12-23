package com.miauto.app

/** Only copy bounded numeric fields and known result/exception names, never SDK messages. */
internal object UsbTrace {
    private val ioctl = Regex("""bulk(?:Read|Write): ioctl returns (-?\d{1,10})\b(?: \((Protocol error|Connection timed out|Broken pipe|No such device|Input/output error|Operation not permitted|Cannot send after transport endpoint shutdown|Value too large for defined data type|Resource temporarily unavailable|Interrupted system call|Invalid argument|No such file or directory)\))?""")
    private val read = Regex("""bulkTransferIn error,\s*ret\s*=\s*(-?\d{1,10})\b(?:\s*,\s*expect len\s*=\s*(\d{1,8})\s*,\s*offset\s*=\s*(\d{1,8})\b)?""", RegexOption.IGNORE_CASE)
    private val partial = Regex("""Expect bulkTransferIn (\d{1,8}) bytes, but received (\d{1,8}) bytes""", RegexOption.IGNORE_CASE)
    private val reset = Regex("""reset usb connection is (true|false)\b""", RegexOption.IGNORE_CASE)
    private val exception = Regex("""\b(IOException|InterruptedException|TimeoutException|IllegalArgumentException|SecurityException|NullPointerException|ExecutionException)\b""")
    private val recovery = Regex("""startAOAConnectThread|reConnectUsbDevice|changeToAccessoryMode|initUsbDevice success|reset usb connection|start accessory mode success""", RegexOption.IGNORE_CASE)
    private val failure = Regex("""bulk(Read|Write):|onHeartBeatTimeout|onConnectTimeout|connect time out|bulkTransfer(In|Out).*?(error|exception|fail)|notify connect error|reset usb connection|heart beat time out|send heart beat error|Exception when read data by AOA""", RegexOption.IGNORE_CASE)

    fun recovering(key: String) = recovery.containsMatchIn(key)
    fun diagnostic(key: String) = key.startsWith("usb.") || (key != "bulkTransfer" && failure.containsMatchIn(key))

    fun details(line: String): String = buildString {
        ioctl.find(line)?.groupValues?.let {
            append(" ioctlResult=${it[1]}")
            if (it[2].isNotEmpty()) append(" reason=${it[2].replace(' ', '_')}")
        }
        read.find(line)?.groupValues?.let {
            append(" ret=${it[1]}")
            if (it[2].isNotEmpty()) append(" expected=${it[2]} offset=${it[3]}")
        }
        partial.find(line)?.groupValues?.let { append(" expected=${it[1]} received=${it[2]}") }
        reset.find(line)?.let { append(" resetResult=${it.groupValues[1]}") }
        exception.find(line)?.let { append(" exception=${it.value}") }
    }

    // Called by the single logcat reader. An exception and its stack trace can describe one retry.
    class Timeline {
        private var readAt: Long? = null
        private var snappedAt: Long? = null
        fun timing(key: String, now: Long): String {
            if (key.equals("bulkTransferIn error", true)) readAt = now
            val elapsed = now - (readAt ?: return "")
            if (elapsed !in 0L..15000L || key == "bulkTransfer") return ""
            if (key.contains("initUsbDevice success", true)) readAt = null
            return " sinceReadErrorMs=$elapsed"
        }
        fun snapshotDue(now: Long): Boolean {
            if (snappedAt?.let { now - it < 1000 } == true) return false
            snappedAt = now
            return true
        }
    }
}
