package com.miauto.app

import android.media.MediaCodec
import android.media.MediaFormat
import android.os.Build
import android.os.Debug
import android.os.Process
import android.os.SystemClock
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

internal class RateCounter {
    private var time = -1L
    private var value = 0L
    fun sample(now: Long, total: Long): Double? {
        val elapsed = now - time
        val result = if (time >= 0 && elapsed in 500..10000 && total >= value)
            (total - value) * 1000.0 / elapsed else null
        time = now
        value = total
        return result
    }
}

internal fun decodedSize(width: Int, height: Int, left: Int?, top: Int?, right: Int?, bottom: Int?): String? {
    if (width <= 0 || height <= 0) return null
    if (left != null && top != null && right != null && bottom != null &&
        left in 0 until width && top in 0 until height && right in left until width && bottom in top until height)
        return "${right-left+1}×${bottom-top+1}"
    return "$width×$height"
}

private const val UNKNOWN = "暂无法读取"
private fun decimal(value: Double) = String.format(Locale.US, "%.1f", value)

internal class ProcessUsage {
    private val cpu = RateCounter()
    private var lastRead = -1L
    private var cached = ""
    private var pss = UNKNOWN
    private var measured = -1L

    // Single caller per screen, on a worker thread. PSS is more expensive than CPU time.
    fun read(): String {
        val now = SystemClock.elapsedRealtime()
        if (lastRead >= 0 && now - lastRead < 500) return cached
        lastRead = now
        val load = cpu.sample(now, Process.getElapsedCpuTime())?.let { decimal(it / 10) + "%" } ?: "采样中"
        if (measured < 0 || now - measured >= 6000) {
            measured = now
            pss = runCatching { Debug.getPss() }.getOrNull()?.takeIf { it > 0 }
                ?.let { decimal(it / 1024.0) + " MiB" } ?: UNKNOWN
        }
        cached = "MiAuto CPU 占用  $load（单核 100%）\nMiAuto 内存占用  $pss（PSS）"
        return cached
    }
}

internal enum class DecodeKind(val label: String) {
    HARDWARE("硬件解码（系统标识）"), SOFTWARE("软件解码（系统标识）"), UNCONFIRMED("未确认")
}

internal fun decoderVendor(name: String): String {
    val parts = name.lowercase(Locale.ROOT).split('.', limit = 3)
    if (parts.size != 3 || parts[0] !in listOf("omx", "c2")) return "未知"
    return when (parts[1]) {
        "qti", "qcom" -> "高通 Qualcomm"
        "mtk", "mediatek" -> "联发科 MediaTek"
        "exynos", "sec" -> "三星 Samsung"
        "rk", "rockchip" -> "瑞芯微 Rockchip"
        "amlogic", "aml" -> "晶晨 Amlogic"
        "sprd", "unisoc" -> "紫光展锐 UNISOC"
        "hisi", "hisilicon" -> "海思 HiSilicon"
        "android" -> "Android"
        "google" -> "Google"
        else -> "未知"
    }
}

internal fun inferredUnit(name: String, kind: DecodeKind): String {
    val vendor = decoderVendor(name)
    return when {
        kind == DecodeKind.SOFTWARE -> "CPU（系统标记为软解）"
        kind == DecodeKind.HARDWARE && vendor !in listOf("未知", "Android", "Google") ->
            "可能为 VPU（专用视频硬件）"
        kind == DecodeKind.HARDWARE -> "硬件加速，具体单元未知"
        vendor == "Android" || vendor == "Google" -> "可能为 CPU（按解码器名称）"
        else -> "无法判断"
    }
}

internal data class ProjectionViewInfo(val renderer: String = UNKNOWN, val accelerated: Boolean? = null) {
    fun lines(): String {
        val state = when (accelerated) {
            true -> "已开启"
            false -> "未开启"
            null -> UNKNOWN
        }
        return "画面渲染方式  $renderer\n应用硬件加速  $state（投屏窗口）"
    }
}

private data class DecoderSample(
    val name: String = UNKNOWN, val acceleration: DecodeKind = DecodeKind.UNCONFIRMED,
    val encoding: String = UNKNOWN, val size: String = UNKNOWN, val fps: String = UNKNOWN
) {
    fun lines() = "实际解码器名称  $name\n解码方式  ${acceleration.label}" +
        "\n解码器厂商（按名称推测）  ${decoderVendor(name)}" +
        "\n推测解码执行单元  ${inferredUnit(name, acceleration)}\n实际视频编码  $encoding" +
        "\n实际解码分辨率  $size\n实际渲染帧率  $fps"
}

private fun Any.field(name: String): Any? =
    javaClass.getDeclaredField(name).apply { isAccessible = true }.get(this)

private fun MediaFormat.intOrNull(key: String) = runCatching { getInteger(key) }.getOrNull()

/** Reads the pinned 1.7 decoder state without changing callbacks, video output or flags. */
internal class DecoderProbe {
    var outputSize: Pair<Int, Int>? = null
        private set
    private var previous: java.lang.ref.WeakReference<MediaCodec>? = null
    private var counter = RateCounter()
    private var source = ""
    private val usage = ProcessUsage()

    fun capture(adapter: Any?, textureUpdates: Long?, viewInfo: ProjectionViewInfo): String {
        val player = runCatching { adapter?.field("q")?.field("h") }.getOrNull()
        val codec = runCatching { player?.field("g") as? MediaCodec }.getOrNull()
        outputSize = null
        val sample = runCatching { read(player, codec, textureUpdates) }.getOrDefault(DecoderSample())
        return sample.lines() + "\n" + viewInfo.lines() + "\n" + usage.read()
    }

    private fun read(player: Any?, codec: MediaCodec?, textureUpdates: Long?): DecoderSample {
        val name = runCatching { codec?.name }.getOrNull()
        val info = if (Build.VERSION.SDK_INT >= 29) runCatching { codec?.codecInfo }.getOrNull() else null
        val kind = if (Build.VERSION.SDK_INT >= 29 && info != null) when {
            info.isHardwareAccelerated -> DecodeKind.HARDWARE
            info.isSoftwareOnly -> DecodeKind.SOFTWARE
            else -> DecodeKind.UNCONFIRMED
        } else DecodeKind.UNCONFIRMED
        val mime = if (Build.VERSION.SDK_INT >= 21)
            runCatching { codec?.inputFormat?.getString(MediaFormat.KEY_MIME) }.getOrNull() else null
        val format = runCatching { codec?.outputFormat }.getOrNull()
        val size = format?.run {
            decodedSize(intOrNull("width") ?: 0, intOrNull("height") ?: 0,
                intOrNull("crop-left"), intOrNull("crop-top"), intOrNull("crop-right"), intOrNull("crop-bottom"))
        }
        if (size != null) {
            val w = size.substringBefore('×').toInt()
            val h = size.substringAfter('×').toInt()
            outputSize = if (format?.intOrNull("rotation-degrees") in listOf(90, 270)) h to w else w to h
        }
        val encoding = when (mime ?: runCatching { player?.field("mMimeType") as? String }.getOrNull()) {
            "video/avc" -> "H.264 (AVC)"
            "video/hevc" -> "H.265 (HEVC)"
            else -> UNKNOWN
        }
        val rendered = if (Build.VERSION.SDK_INT >= 26) runCatching {
            @Suppress("DEPRECATION")
            (codec?.metrics?.get("android.media.mediacodec.frames-rendered") as? Number)
                ?.toLong()?.takeIf { it >= 0 }
        }.getOrNull() else null
        val sdkRate = if (rendered == null && textureUpdates == null && player != null) runCatching {
            if (player.field("mFlagWfdPerf") == true && player.field("mNeedRender") == true)
                (player.field("mCountFramerate") as? Int)?.takeIf { it > 0 }
            else null
        }.getOrNull() else null
        val label = if (textureUpdates != null) "TextureView 更新" else "MediaCodec 渲染计数"
        if (codec !== previous?.get() || label != source) {
            previous = codec?.let { java.lang.ref.WeakReference(it) }
            counter = RateCounter()
            source = label
        }
        val count = textureUpdates ?: rendered
        val fps = if (count != null) {
            counter.sample(SystemClock.elapsedRealtime(), count)?.let { "${decimal(it)} FPS（$label）" } ?: "采样中"
        } else if (sdkRate != null) "$UNKNOWN（SDK 最近输出 $sdkRate FPS）" else UNKNOWN
        return DecoderSample(name ?: UNKNOWN, kind, encoding, size ?: UNKNOWN, fps)
    }
}

class CastPerformance {
    private data class Snapshot(val epoch: Long, val generation: Int, val at: Long, val text: String)
    @Volatile private var last: Snapshot? = null

    internal fun record(epoch: Long, generation: Int, text: String) {
        last = Snapshot(epoch, generation, System.currentTimeMillis(), text)
    }

    internal fun report(manager: IccoaManager, currentUsage: String): String {
        val sample = last
        val title = "\n投屏性能"
        val current = "\n诊断页当前进程\n$currentUsage"
        if (sample == null) return "$title\n等待投屏采样\n" + DecoderSample().lines() + "\n" + ProjectionViewInfo().lines() + current
        val session = if (manager.isCasting && manager.sessionEpoch == sample.epoch &&
            manager.castGeneration == sample.generation) "本次投屏" else "上次投屏"
        val time = SimpleDateFormat("MM-dd HH:mm:ss", Locale.getDefault()).format(Date(sample.at))
        return "$title\n$session · 最近采样 $time\n${sample.text}$current"
    }
}
