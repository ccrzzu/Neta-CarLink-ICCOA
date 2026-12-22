package com.andrerinas.openheadunit.utils

import android.content.Context
import android.os.Build
import java.io.Writer
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** Single-day, shareable report. Never exports saved credentials or raw protocol payloads. */
object DiagnosticReport {
    fun write(context: Context, date: String?, quality: String, out: Writer) {
        val settings = Settings(context)
        val ssid = settings.hotspotSsid
        val password = settings.hotspotPassword
        val logs = ReportDay()
        DiagnosticJournal.export(date, { logs.date = it }) { line ->
            DiagnosticReportRedactor.redact(line, ssid, password)?.let(logs::add)
        }
        with(out) {
            appendLine(logs.timeHeader()).appendLine()
            appendLine(quality).appendLine()
            appendLine("MiAuto ${context.packageManager.getPackageInfo(context.packageName, 0).versionName} · diagnostic report")
            appendLine("Android=${Build.VERSION.RELEASE}; API=${Build.VERSION.SDK_INT}")
            appendLine("Head unit: ${Build.MANUFACTURER} ${Build.MODEL}; board=${Build.BOARD}; build=${Build.DISPLAY}")
            appendLine("Wireless mode=${settings.wifiConnectionMode}; native transport=${settings.nativeApTransport}")
            appendLine("Hotspot auto-enable=${settings.autoEnableHotspot}; hotspot state=${SoftApStateReader.read(context)}")
            appendLine("Hotspot name saved=${settings.hotspotSsid.isNotBlank()}; password saved=${settings.hotspotPassword.isNotEmpty()}")
            appendLine("Logging level=${settings.exporterLogLevel}; source=MiAuto daily journal")
            appendLine("Saved credentials, network addresses and protocol payloads are omitted.")
            appendLine("--- Recent app logs (${logs.date ?: date ?: "unavailable"}) ---")
            logs.writeTo(out)
        }
    }
}

internal class ReportDay {
    var date: String? = null
    private val lines = ArrayList<String>()
    private var start = Long.MAX_VALUE
    private var end = Long.MIN_VALUE

    fun add(line: String) {
        lines.add(line)
        val time = line.substringBefore(' ').toLongOrNull() ?: return
        start = minOf(start, time)
        end = maxOf(end, time)
    }

    fun timeHeader(): String {
        if (start > end) return "日志起始时间：暂无记录\n日志结束时间：暂无记录"
        val format = SimpleDateFormat("yyyy-MM-dd HH:mm:ss.SSS Z", Locale.US)
        return "日志起始时间：${format.format(Date(start))}\n日志结束时间：${format.format(Date(end))}"
    }

    fun writeTo(out: Writer) {
        if (lines.isEmpty()) out.appendLine("No diagnostic logs available for this period.")
        lines.forEach { out.appendLine(it) }
    }
}
