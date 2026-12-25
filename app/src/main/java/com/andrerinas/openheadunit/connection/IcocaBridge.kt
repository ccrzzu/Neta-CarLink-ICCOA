package com.andrerinas.openheadunit.connection

import android.content.Context
import android.os.Build
import android.hardware.usb.UsbDevice
import android.hardware.usb.UsbManager
import android.os.Handler
import android.os.Looper
import com.andrerinas.openheadunit.connection.IcocaLinkState.Phase
import com.andrerinas.openheadunit.icoca.SdkDisplayHost
import com.andrerinas.openheadunit.utils.AppLog
import com.miauto.app.IccoaManager
import com.ucar.vehiclesdk.UCarCommon
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update

/**
 * Bridges the MiAuto ICCOA CarLink SDK (a plain Java facade, [IccoaManager]) into DiAuto's
 * reactive architecture.
 *
 * DiAuto drives every consumer from a single `StateFlow` (see `CommManager.connectionState`);
 * the ICCOA SDK instead pushes callbacks on worker threads. This class is the adapter between
 * the two: it implements [IccoaManager.Listener], folds the raw callbacks into one observable
 * [state], and exposes the navigation stream the BYD cluster / HUD outputs consume.
 *
 * MiAuto is ICCOA-only — there is no Android Auto path at runtime — so this bridge (not
 * `CommManager`) is the source of truth for both the home screen and the projection activity.
 *
 * The state → phase mapping lives in [IcocaLinkState] so it can be unit-tested: getting it wrong is
 * invisible until a real phone fails to connect, which is exactly how 0.1.1 shipped a receiver that
 * never reached [Phase.Connected].
 */
class IcocaBridge(context: Context) : IccoaManager.Listener {

    data class State(
        val phase: Phase = Phase.Idle,
        /** Pairing code to show on screen, if the SDK handed one out. */
        val pinCode: String? = null,
        val carDeviceName: String? = null,
        /** Last raw SDK log line, kept for the diagnostics screen. */
        val lastLog: String? = null,
        /** SDK error code for [Phase.Error] (`onConnectStateChanged` state 3). */
        val errorCode: Int? = null,
        /** Machine-readable reason for [Phase.Unsupported]; the UI shows the ABI. */
        val unsupportedDetail: String? = null,
    )

    private val _state = MutableStateFlow(State())
    val state: StateFlow<State> = _state.asStateFlow()

    private val _navigation = MutableStateFlow<UCarCommon.NavigationInfo?>(null)

    /** Latest navigation snapshot from the phone (ICCOA `NotifyNavigationInfo`). */
    val navigation: StateFlow<UCarCommon.NavigationInfo?> = _navigation.asStateFlow()

    private val _music = MutableStateFlow<UCarCommon.MusicInfo?>(null)

    /** Latest phone-side music metadata & cover (ICCOA `onMusicInfoReceived`). */
    val music: StateFlow<UCarCommon.MusicInfo?> = _music.asStateFlow()

    private val appContext: Context = context.applicationContext

    /** The underlying SDK facade. Public so projection / navigation code can reach raw APIs. */
    val manager = IccoaManager(appContext, this)
    private val sdkDisplayHostLazy = lazy { SdkDisplayHost(appContext, this) }
    internal val sdkDisplayHost: SdkDisplayHost
        get() = sdkDisplayHostLazy.value
    private val grants by lazy { IccoaUsbGrant(appContext, this) }
    private val mainHandler = Handler(Looper.getMainLooper())
    private var pendingModeReconnect: Runnable? = null

    override fun usbScanAllowed(): Boolean = grants.ready(manager.trackedUsb)

    @Volatile
    private var started = false

    /** Set once when the native stack turns out to be missing, so we never touch the SDK again. */
    @Volatile
    private var unsupported: String? = null

    /**
     * Starts (or restarts) the ICCOA link: SDK init once, then BLE advertising.
     *
     * Refuses to touch the SDK at all when its native libraries are absent for this ABI. The SDK's
     * `UsbNative.<clinit>` calls `System.loadLibrary("usbio")` unconditionally during `init()`, so on
     * a 32-bit or x86 head unit the process dies with `UnsatisfiedLinkError` before any of our code
     * can catch it — a crash with no explanation, which is what most of the "opens and closes
     * immediately" reports turned out to be.
     */
    fun start() {
        if (unsupported != null) return
        cancelPendingModeReconnect()
        val missing = NativeStack.missingLibraries(appContext)
        if (missing.isNotEmpty()) {
            val detail = "missing ${missing.joinToString()} · abi=${Build.SUPPORTED_ABIS.joinToString("/")}"
            unsupported = detail
            AppLog.w("ICCOA: 本机缺少协议栈原生库，拒绝初始化 SDK —— $detail")
            _state.update {
                it.copy(phase = Phase.Unsupported, unsupportedDetail = detail, pinCode = null)
            }
            return
        }
        if (isStarted) return
        started = true
        AppLog.i("ICCOA: start()")
        updatePhase(Phase.Advertising)
        syncPhone(false)
        manager.start()
    }

    /** Stops advertising and tears the session down, keeping the SDK initialised for a restart. */
    fun stop() {
        if (!started) return
        cancelPendingModeReconnect()
        started = false
        AppLog.i("ICCOA: stop()")
        manager.stop()
        _state.update { it.copy(phase = Phase.Idle, pinCode = null, errorCode = null) }
        notifyHostSessionEnded()
    }

    /**
     * Rebuilds the SDK configuration after the user changes projection mode, reusing the current
     * USB device and its grant so no physical replug is required.
     */
    fun reconnectForModeChange(): Boolean {
        if (unsupported != null) return false
        if (!started) {
            start()
            return unsupported == null
        }
        cancelPendingModeReconnect()
        AppLog.i("ICCOA: schedule reconnectForModeChange()")
        _state.update {
            it.copy(phase = Phase.Advertising, pinCode = null, errorCode = null)
        }
        val reconnect = Runnable {
            pendingModeReconnect = null
            if (!started || unsupported != null) return@Runnable
            AppLog.i("ICCOA: reconnectForModeChange()")
            syncPhone(false)
            manager.reconnectForModeChange()
        }
        pendingModeReconnect = reconnect
        mainHandler.postDelayed(reconnect, MODE_RECONNECT_DEBOUNCE_MS)
        return true
    }

    val isStarted: Boolean get() = started && manager.isRunning

    private fun cancelPendingModeReconnect() {
        pendingModeReconnect?.let(mainHandler::removeCallbacks)
        pendingModeReconnect = null
    }

    private fun phones(): List<UsbPhone>? = runCatching {
        val usb = appContext.getSystemService(Context.USB_SERVICE) as UsbManager
        usb.deviceList.values.mapNotNull { UsbPhone.identify(it) }
    }.onFailure { AppLog.w("USBtrace device list unavailable") }.getOrNull()

    // Cold start or missed broadcast: recover the identity without starting discovery.
    private fun syncPhone(connected: Boolean) {
        val visible = phones() ?: return
        val phone = UsbPhone.select(visible) ?: return
        if (connected && !phone.accessory) return
        manager.observeUsb(phone)
        if (!connected) grants.ready(phone, request = true)
    }

    fun usbAttached(device: UsbDevice): Boolean {
        val phone = UsbPhone.identify(device) ?: return false
        val visible = phones() ?: return false
        if (!phone.acceptsAttach(manager.trackedUsb, visible, state.value.phase == Phase.Connected)) {
            AppLog.i("USBtrace ignored stale or ambiguous attach id=${phone.id}")
            return false
        }
        if (state.value.phase != Phase.Connected) grants.ready(phone, request = true)
        manager.usbAttached(phone)
        return true
    }

    fun usbDetached(device: UsbDevice) {
        val phone = UsbPhone.identify(device) ?: return
        if (manager.trackedUsb != phone) return
        val epoch = manager.sessionEpoch
        fun checkRemoval(recheck: Boolean) {
            if (manager.sessionEpoch != epoch || manager.trackedUsb != phone) return
            val visible = phones()
            if (visible != null && phone.acceptsDetach(manager.trackedUsb, visible, epoch, manager.sessionEpoch)) {
                grants.reset()
                manager.usbDetached(phone)
            } else if (recheck) {
                android.os.Handler(android.os.Looper.getMainLooper()).postDelayed({ checkRemoval(false) }, 250)
            } else AppLog.i("USBtrace unconfirmed removal id=${phone.id}")
        }
        checkRemoval(true)
    }

    /** Pause discovery until explicit refresh or USB reattachment. */
    fun disconnectSession() {
        AppLog.i("ICCOA: disconnectSession()")
        manager.disconnectSession()
        _state.update { it.copy(phase = Phase.Advertising, pinCode = null) }
        notifyHostSessionEnded()
    }

    /**
     * User-triggered "refresh pairing code": re-broadcasts immediately so the phone re-prompts,
     * instead of waiting for the 30-second watchdog. The stale code is cleared at once so the
     * screen never shows a code that is already dead.
     */
    fun refreshPairing() {
        AppLog.i("ICCOA: refreshPairing()")
        if (!isStarted) {
            start()
            return
        }
        if (state.value.phase != Phase.Connected) {
            manager.trackedUsb?.let {
                if (!grants.ready(it)) {
                    grants.retryDenied(it)
                }
            }
        }
        manager.refreshPairing()
    }

    /** Native screen size handed to the SDK; drives the negotiated stream resolution. */
    fun setScreenSize(width: Int, height: Int) = manager.setScreenSize(width, height)

    /** Sends a media key event (prev / play / pause / next) directly to the connected phone. */
    fun sendMediaKey(keyCode: UCarCommon.KeyCodeType): Boolean = manager.sendMediaKey(keyCode)

    fun sendGpsLocation(loc: android.location.Location): Boolean = manager.sendGpsLocation(loc)

    fun setDayNightMode(isNight: Boolean): Boolean = manager.notifyDayNightMode(isNight)

    /** Video-display space the SDK expects touch coordinates in. */
    var lastStage: String? = null

    fun qualityReport(refresh: String, decoder: String): String {
        val panel = com.miauto.app.DeviceDisplay.realSizePx(appContext)
        val prefs = com.andrerinas.openheadunit.utils.Settings(appContext)
        val tier = com.andrerinas.openheadunit.utils.Settings.Resolution.fromId(prefs.resolutionId)
        return listOf(
            "ICCOA · ${state.value.phase}",
            "\n车机硬件",
            "屏幕分辨率  " + if (panel.all { it > 0 }) "${panel[0]}×${panel[1]}" else "待测量",
            "系统 DPI  ${appContext.resources.displayMetrics.densityDpi}",
            "物理 DPI（系统上报）  ${com.miauto.app.DeviceDisplay.physicalDpi(appContext).takeIf { it > 0 } ?: "未知"}",
            "SDK RealDPI  ${manager.reportedRealDpi.takeIf { it > 0 } ?: "待初始化"}",
            refresh,
            decoder,
            "\n投屏参数",
            "设置项  ${tier?.resName ?: "Auto"} · ${prefs.dpiPixelDensity.takeIf { it > 0 } ?: "自动"} DPI · ${prefs.fpsLimit} FPS",
            "编码设置  ${when (prefs.videoCodec) {
                "Auto" -> "自动"
                "H.265" -> "H.265 优先"
                else -> "H.264"
            }}",
            "SDK 允许 HEVC  ${when (manager.quality?.hevc) {
                true -> "是"
                false -> "否"
                null -> "待初始化"
            }}",
            "SDK 请求  ${manager.quality ?: "待初始化"}",
            "最近投屏区域  ${lastStage ?: "待测量"}",
            manager.modeReport(),
            "\n连接诊断",
            manager.sessionReport()
        ).joinToString("\n")
    }

    val videoWidth: Int get() = manager.videoWidth

    val videoHeight: Int get() = manager.videoHeight

    /** Last PIN the SDK issued, or null. Useful when the projection activity opens late. */
    fun lastPinCode(): String? = manager.lastPinCode

    // ------------------------------------------------------------------
    // IccoaManager.Listener — called on SDK worker threads, hence the StateFlow.
    // ------------------------------------------------------------------

    override fun onLog(msg: String?) {
        AppLog.i("ICCOA: $msg")
        _state.update { it.copy(lastLog = msg) }
    }

    override fun onConnectionStateChanged(state: Int, parameter: Int) {
        val prevPhase = _state.value.phase
        val phase = IcocaLinkState.phaseFor(state, prevPhase)
        AppLog.i("ICCOA: connection state=$state parameter=$parameter -> $phase")
        _state.update { current ->
            current.copy(
                phase = phase,
                errorCode = if (phase == Phase.Error) parameter else null,
                // A code only means something while the SDK is still pairing.
                pinCode = if (phase == Phase.Pairing) current.pinCode else null,
            )
        }
        if (prevPhase != Phase.Connected && phase == Phase.Connected) {
            syncPhone(true)
            connections.tryEmit(manager.sessionEpoch)
        }
        if (prevPhase == Phase.Connected && phase != Phase.Connected) {
            notifyHostSessionEnded()
        }
    }

    private fun notifyHostSessionEnded() {
        if (sdkDisplayHostLazy.isInitialized()) sdkDisplayHost.onSessionEnded()
    }

    // No replay: a background connection must not open a page when the driver returns.
    internal val connections = kotlinx.coroutines.flow.MutableSharedFlow<Long>(extraBufferCapacity = 1)

    override fun onPinCode(pinCode: String?, carDeviceName: String?) {
        AppLog.i("ICCOA: received pin code carDeviceName=$carDeviceName")
        _state.update {
            it.copy(phase = Phase.Pairing, pinCode = pinCode, carDeviceName = carDeviceName, errorCode = null)
        }
    }

    override fun onCastStarted() {
        AppLog.i("ICCOA: cast started")
        updatePhase(Phase.Connected)
        sdkDisplayHost.onCastStarted()
        // 投屏建立后自动同步一次哪吒车机当前的日夜模式
        com.andrerinas.openheadunit.aap.AapService.readHozonNightMode()?.let { isNight ->
            AppLog.i("ICCOA: initial Hozon theme sync -> isNight=$isNight")
            manager.notifyDayNightMode(isNight)
        }
    }

    override fun onNavigation(info: UCarCommon.NavigationInfo?) {
        _navigation.value = info
        if (sdkDisplayHostLazy.isInitialized()) sdkDisplayHost.onCapsuleMediaChanged()
    }

    override fun onMusic(info: UCarCommon.MusicInfo?) {
        _music.value = info
        if (sdkDisplayHostLazy.isInitialized()) sdkDisplayHost.onCapsuleMediaChanged()
    }

    /**
     * Moves the phase and keeps the stored PIN honest: a code only means something while the SDK is
     * still pairing.
     *
     * Leaving it up after the session opens would show a code that no longer matches anything, and
     * leaving it up after a drop is worse — the phone is about to be issued a *different* one, so
     * the screen would invite the user to type a code that is already dead. Clearing on every
     * non-pairing phase is what makes the code "refresh itself" across reconnects.
     */
    private fun updatePhase(phase: Phase) {
        _state.update { current ->
            current.copy(
                phase = phase,
                pinCode = if (phase == Phase.Pairing) current.pinCode else null,
            )
        }
    }

    private companion object {
        const val MODE_RECONNECT_DEBOUNCE_MS = 350L
    }
}
