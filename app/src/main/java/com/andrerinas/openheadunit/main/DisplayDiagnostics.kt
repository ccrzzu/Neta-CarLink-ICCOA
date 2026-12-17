package com.andrerinas.openheadunit.main

import com.andrerinas.openheadunit.icoca.DecoderLimits
import android.os.Build
import android.view.Display
import java.util.Locale

internal object DisplayDiagnostics {
    data class Mode(val w: Int, val h: Int, val hz: Float)

    fun peak(modes: List<Mode>, w: Int, h: Int) = modes.filter {
        it.w == w && it.h == h && it.hz.isFinite() && it.hz > 0
    }.maxOfOrNull { it.hz }

    private fun rate(value: Number?, unit: String) = value?.toDouble()
        ?.takeIf { it.isFinite() && it > 0 }
        ?.let { String.format(Locale.US, "%.2f", it).trimEnd('0').trimEnd('.') + " $unit" }
        ?: "无法读取"

    fun refresh(display: Display): String {
        val now = runCatching { display.refreshRate }.getOrNull()
        val highest = if (Build.VERSION.SDK_INT >= 23) runCatching {
            val mode = display.mode
            peak(display.supportedModes.map { Mode(it.physicalWidth, it.physicalHeight, it.refreshRate) },
                mode.physicalWidth, mode.physicalHeight)
        }.getOrNull() else null
        return "当前刷新率  ${rate(now, "Hz")}\n当前分辨率最高刷新率  ${rate(highest, "Hz")}"
    }

    fun decoder(w: Int, h: Int): String {
        fun describe(label: String, mime: String): String {
            val limits = DecoderLimits.read(mime, w, h)
            val hardware = if (limits.hardware == null) "未确认" else rate(limits.hardware, "FPS")
            return "$label  声明上限 ${rate(limits.any, "FPS")} · 硬解上限 $hardware"
        }
        return listOf("解码能力（${w}×$h）", describe("H.264", "video/avc"),
            describe("H.265", "video/hevc")).joinToString("\n")
    }
}
