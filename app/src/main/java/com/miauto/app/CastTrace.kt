package com.miauto.app

import android.content.Context
import com.andrerinas.openheadunit.connection.UsbPhone
import android.media.AudioManager
import android.os.Build
import android.os.SystemClock
import com.andrerinas.openheadunit.utils.AppLog
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean

internal object CastTrace {
    private val observed = java.util.concurrent.atomic.AtomicInteger()
    private val requested = java.util.concurrent.atomic.AtomicInteger()
    @JvmStatic fun pauseRequested() { requested.incrementAndGet() }
    private val localPause = java.util.concurrent.atomic.AtomicInteger()
    private val localResume = java.util.concurrent.atomic.AtomicInteger()
    @JvmStatic fun pauses() = "SDK 日志暂停键 ${observed.get()} 次 · 应用请求暂停 ${requested.get()} 次（可能重叠）" +
        "\nSDK 媒体播放器调用日志（本进程） 暂停 ${localPause.get()} · 恢复 ${localResume.get()}（采样）"

    private val started = AtomicBoolean()
    private val events = Regex("onHeartBeatTimeout|onConnectTimeout|bulkRead: ioctl returns|bulkWrite: ioctl returns|bulkRead: invalid parameter|bulkWrite: invalid parameter|bulkRead: unknown exception|bulkWrite: unknown exception|heart beat time out|send heart beat error|connect time out, no device attached|connect time out in cast phase [(]usb[)]|connect time out|Exception when read data by AOA|try to reset usb connection fail|mUsbDeviceConnection or mUsbEndpointIn is null|MEDIA_PAUSE|sendKeyEvent|handleLossAudioFocus|requestAudioFocus|abandonAudioFocus|onAudioFocusChange|STREAM_NOTIFICATION|STREAM_SYSTEM|startAccessoryMode|changeToAccessoryMode|startUsbDeviceScanning|USB_DEVICE_DETACHED|retry bulkTransferIn error|retry bulkTransferOut error|bulkTransferIn error|bulkTransferOut error|bulkTransferOut end, error|bulkTransferIn catch exception|bulkTransferOut catch exception|head bulkTransferIn fail|body bulkTransferIn fail|wait reconnect usb device timeout|notify connect error|reConnectUsbDevice|resetDevice|reset usb connection|start accessory mode success|start accessory mode fail|initUsbDevice success|startAOAConnectThread|stopAOAConnectThread|UCar connect exit|set usb device scanning|bulkTransfer|disconnect|WFD_STOPPED|timeout|broken pipe|connection reset", RegexOption.IGNORE_CASE)
    private val tag = Regex("""^[VDIWEF]/(?:UCar_|easylog_|AOAConnectManager|AOAHostSetup|AOAAccessoryReceiver|USBIO|UsbNative|TimerManager|ShareLink|AudioPlayerMgr|AudioPlayer@|AudioPlayer(?=\s*:)|UCarAdapter)[^:]*:""")

    // SDK 1.5.3 logs these at method entry, even if the player is already paused.
    private val playerCall = Regex("""\b(pause|resume), usage: (1[0-7]|[0-9])\b""")
    private val stream = Regex("""\bSTREAM_(?:CAST_MUSIC|TTS|SYSTEM|NOTIFICATION|RING|MODEM_CALL|IP_CALL|AI_ASSISTANT)\b""")
    private val change = Regex("""new focus: (-[123]|1)\b""")
    private val playerEvents = mapOf(
        "pausePlayer, audioType:" to "pausePlayer",
        "resumePlayer, audioType:" to "resumePlayer",
        "stopPlayer, audioType:" to "stopPlayer",
        "createPlayer, type:" to "createPlayer",
        "no focus, drop data, type =" to "dropNoFocus",
        "no player, drop data, type =" to "dropNoPlayer",
        "we should drop audio data if the last focus loss time" to "dropCooldown"
    )

    private fun playerEvent(message: String): String? {
        playerCall.find(message)?.let {
            return "player.${it.groupValues[1]} usage=${it.groupValues[2]}"
        }
        val action = if ("onAudioFocusChange, audioTypes:" in message) {
            "focus change=" + (change.find(message)?.groupValues?.get(1) ?: "unknown")
        } else playerEvents.entries.firstOrNull { it.key in message }?.value ?: return null
        val types = stream.findAll(message).take(8).map { it.value }.joinToString(",")
        return "player.$action streams=" + types.ifEmpty { "unknown" }
    }

    // Only emit known tokens. Never forward free-form SDK payloads.
    internal fun classify(line: String): String? {
        if (!tag.containsMatchIn(line)) return null
        val message = line.substringAfter(':')
        if ("AOAConnectManager" in line.substringBefore(':') || "AOAHostSetup" in line.substringBefore(':')) {
            if ("SecurityException" in message && "permission to access device" in message) return "usb.permissionDenied"
            if ("UsbDevice.getSerialNumber(" in message) return "usb.serialRead"
            if ("Exception when connect UCar by AOA" in message) return "usb.connectException"
        }
        if ("AudioPlayer" in line.substringBefore(':') || "AudioPlayer" in message)
            playerEvent(message)?.let { return it }
        return events.findAll(message).take(4).map { it.value }
            .joinToString(" ").ifEmpty { null }
    }

    @Volatile private var recoveryAt = -1L
    @JvmStatic fun lastUsbRecovery() = recoveryAt

    @JvmStatic fun start(context: Context) {
        if (!started.compareAndSet(false,true)) return
        kotlin.concurrent.thread(name="CastLog", isDaemon=true) {
            repeat(3) { attempt ->
                if (attempt > 0) Thread.sleep(3000)
                runCatching {
                    val proc = ProcessBuilder("logcat", "--pid=" + android.os.Process.myPid(),
                        "-v", "tag", "-T", "1").redirectErrorStream(true).start()
                    try {
                        AppLog.i("SdkTrace reader started attempt=$attempt")
                        val seen = mutableMapOf<String,Long>()
                        val timeline = UsbTrace.Timeline()
                        var errors = 0
                        var count = 0
                        var since = SystemClock.elapsedRealtime()
                        proc.inputStream.bufferedReader().useLines { lines ->
                            lines.forEach { line ->
                                val now = SystemClock.elapsedRealtime()
                                if (now-since >= 60000) {
                                    AppLog.i("SdkTrace matched=$count")
                                    since = now
                                    count = 0
                                    errors = 0
                                    seen.clear()
                                }
                                val key = classify(line) ?: return@forEach
                                if (key != "bulkTransfer" && UsbTrace.recovering(key)) recoveryAt = now
                                val diagnostic = UsbTrace.diagnostic(key)
                                val pause = key.contains("MEDIA_PAUSE", true) && key.contains("sendKeyEvent", true)
                                val interval = when {
                                    key == "bulkTransfer" -> 10000L
                                    key.startsWith("player.drop") -> 1000L
                                    key.startsWith("player.") -> 0L
                                    else -> 250L
                                }
                                // Reserve a separate bounded budget so a fast retry is not lost to deduplication.
                                if (diagnostic) {
                                    if (errors >= 120) return@forEach
                                    errors++
                                } else {
                                    if (now - (seen[key] ?: -interval) < interval) return@forEach
                                    if (!pause && count - errors >= 180) return@forEach
                                }
                                if (pause) observed.incrementAndGet()
                                if (key == "player.pause usage=1") localPause.incrementAndGet()
                                if (key == "player.resume usage=1") localResume.incrementAndGet()
                                count++
                                run {
                                    seen[key] = now
                                    val detail = if (diagnostic) UsbTrace.details(line.substringAfter(':')) else ""
                                    AppLog.i("SdkTrace t=$now tokens=$key$detail${timeline.timing(key, now)}")
                                    if (diagnostic && timeline.snapshotDue(now)) usbSnapshot(context, now)
                                }
                            }
                        }
                    } finally { proc.destroy() }
                }
                AppLog.i("SdkTrace reader stopped attempt=$attempt")
            }
            started.set(false)
        }
    }

    private val worker = Executors.newSingleThreadExecutor()
    private fun usbSnapshot(context: Context, at: Long) {
        worker.execute {
            val state = runCatching {
                val usb = context.getSystemService(Context.USB_SERVICE) as android.hardware.usb.UsbManager
                usb.deviceList.values.sortedBy { it.deviceId }.joinToString { d ->
                    "id=${d.deviceId} vid=${d.vendorId} pid=${d.productId} storage=${UsbPhone.storageOnly(d)} permission=${usb.hasPermission(d)}"
                }
            }.getOrDefault("unavailable")
            AppLog.i("USBtrace sdkEvent=$at delayMs=${SystemClock.elapsedRealtime()-at} visible=[$state]")
        }
    }

    @JvmStatic fun audio(context: Context, epoch: Long, event: String) {
        val time = SystemClock.elapsedRealtime()
        worker.execute {
            runCatching {
                val a = context.getSystemService(Context.AUDIO_SERVICE) as AudioManager
                val outputs = if (Build.VERSION.SDK_INT >= 23)
                    a.getDevices(AudioManager.GET_DEVICES_OUTPUTS).joinToString { "${it.type}/${it.id}" } else "unknown"
                val comm = if (Build.VERSION.SDK_INT >= 31) a.communicationDevice?.type else null
                val preferred = if (Build.VERSION.SDK_INT >= 33) runCatching {
                    val attrs = android.media.AudioAttributes.Builder().setUsage(1).build()
                    a.getAudioDevicesForAttributes(attrs).joinToString { it.type.toString() }
                }.getOrNull() else null
                AppLog.i("AudioRoute t=$time epoch=$epoch event=$event mode=${a.mode} active=${a.isMusicActive} outputs=$outputs mediaRoute=$preferred communication=$comm")
            }.onFailure { AppLog.i("AudioRoute unavailable epoch=$epoch") }
        }
    }
}
