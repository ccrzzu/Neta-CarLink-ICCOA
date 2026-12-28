package com.miauto.app;

import com.andrerinas.openheadunit.icoca.CastQuality;

import com.andrerinas.openheadunit.connection.UsbPhone;
import android.content.Context;
import android.content.SharedPreferences;
import android.os.Handler;
import android.os.Looper;
import android.util.Base64;
import android.util.Log;
import com.ucar.vehiclesdk.IAppSurfaceStateListener;

import com.share.connect.WifiOwnerConfig;
import com.ucar.vehiclesdk.ICarConnectListener;
import com.ucar.vehiclesdk.ICarInitCallback;
import com.ucar.vehiclesdk.IPhoneDataListener;
import com.ucar.vehiclesdk.UCarAdapter;
import com.ucar.vehiclesdk.UCarCommon;
import com.ucar.vehiclesdk.UCarConfig;

import java.util.List;
import java.util.Random;

/**
 * MiAuto 车机端 ICCOA CarLink（小米 CarWith / OPPO Car+ 车联 / vivo Jovi InCar）SDK 生命周期管理器。
 *
 * <p>本类只管 SDK：初始化 / 广播 / 投屏 Surface / 触控回传 / 回调转发。UI 与 BYD 输出通过
 * {@link Listener} 解耦（由 Activity 或 {@code IcocaNavigationBridge} 实现）。
 *
 * <p><b>★ init-once 状态机</b>：{@link UCarAdapter#init} 在 SDK 内部是「进程一次性」
 * （{@code sIsServiceInitialized} 守门）。重启只 {@code startAdvertise()}，绝不重复 init，
 * 否则 BLE 广播状态残留，手机扫不到、{@code onPinCode} 不再触发。
 * {@link #stop()} 断开但保留初始化标志。
 *
 * <p><b>★★ 连接状态语义</b>（0.1.2 修正）：{@code ICarConnectListener#onConnectStateChanged}
 * 的签名是 {@code (deviceID, state, parameter)} —— <b>第二个参数才是状态，第三个是随 state
 * 变化的附加码</b>。0.1.1 及以前把第三个参数当状态用，于是所有回调都被映射成「广播中」，
 * 投屏页永远打不开。对应关系由 SDK dex 反汇编实证（{@code UCarAdapter} 的各个回调
 * 逐一调用 {@code notifyConnectStateChanged}）：
 * <pre>
 *   onWfdSinkReady          → state 4, parameter -1       投屏通道就绪（真正可以出画）
 *   trySetDeviceConnected   → state 2, parameter -1       设备已连接（可开始绑定 Surface）
 *   notifyDisconnected      → state 1, parameter 11 / -1  会话结束
 *   onUserIntervention/失败  → state 3, parameter 10003/10007  连接失败（需用户干预/超时）
 *   onWfdSinkStopped        → state 5, parameter -1       投屏通道停止（会话可能仍在）
 *   onGoToDesktop           → state 6, parameter -1       手机回桌面
 *   onBackToForeground      → state 7, parameter -1       手机回前台
 * </pre>
 */
public class IccoaManager {

    private static final String TAG = "MiAuto/ICCOA";
    private static final String CUSTOM_CAR_NAME = "MiAutoCar";
    /** Mainstream flagship portrait fallback (20:9) for fusion window and mirror output. */
    public static final int SMALL_WINDOW_DISPLAY_WIDTH = 1440;
    public static final int SMALL_WINDOW_DISPLAY_HEIGHT = 3200;

    // ---- 连接状态（ICarConnectListener#onConnectStateChanged 的 state 参数）----

    /** 会话结束（SDK 的 {@code notifyDisconnected}）。 */
    public static final int ST_DISCONNECTED = 1;
    /** 设备已连接，尚未出画（SDK 的 {@code trySetDeviceConnected}）。 */
    public static final int ST_CONNECTED = 2;
    /** 连接失败 / 需要用户干预（parameter 为错误码，如 10003、10007）。 */
    public static final int ST_FAILED = 3;
    /** 投屏通道（WFD sink）就绪（SDK 的 {@code onWfdSinkReady}）。 */
    public static final int ST_WFD_READY = 4;
    /** 投屏通道停止（SDK 的 {@code onWfdSinkStopped}）。 */
    public static final int ST_WFD_STOPPED = 5;
    /** 手机侧回到桌面（不影响会话）。 */
    public static final int ST_PHONE_DESKTOP = 6;
    /** 手机侧回到前台（不影响会话）。 */
    public static final int ST_PHONE_FOREGROUND = 7;

    /** 事件回调。由 UI / 导航桥接实现。 */
    public interface Listener {
        default boolean usbScanAllowed() { return false; }
        void onLog(String msg);

        /**
         * 连接状态变化。
         *
         * @param state     {@link #ST_DISCONNECTED} 等常量
         * @param parameter {@link #ST_FAILED} 时为错误码，其余通常为 -1
         */
        void onConnectionStateChanged(int state, int parameter);

        void onPinCode(String pinCode, String carDeviceName);

        void onCastStarted();

        /** 手机导航信息（POC-2 / BYD 仪表与 HUD 的数据源）。 */
        void onNavigation(UCarCommon.NavigationInfo info);

        /** 手机端媒体播放信息（封面、歌名、歌手、进度、播放状态）。 */
        default void onMusic(UCarCommon.MusicInfo info) { }
    }

    /** Unified 1.7 display state for classic, fusion full/window and mirror output. */
    public interface DisplayListener {
        void onDisplayState(long epoch, String phoneId, int appId, boolean show,
                            int width, int height, String state,
                            String displayMode, boolean allowedSwitchMode);
        void onDisplayReset();
    }

    private final Context appCtx;
    private final Listener listener;
    private final Handler main = new Handler(Looper.getMainLooper());

    private UCarAdapter adapter = null;
    private DisplayListener displayListener;
    private final LinkGuard guard = new LinkGuard();
    private android.os.PowerManager.WakeLock sessionLock;
    private UsbPhone trackedUsb;
    private boolean awaitingAccessory;
    public UsbPhone getTrackedUsb() { return trackedUsb; }
    private int usbId() { return trackedUsb == null ? -1 : trackedUsb.getId(); }

    public void observeUsb(UsbPhone phone) {
        if (phone.equals(trackedUsb)) return;
        trackedUsb = phone;
        unplugged = false;
        awaitingAccessory = false;
        traceUsb("sync device id=" + phone.getId());
    }
    private Boolean phoneLocked;
    private long lockChanged;
    private final UsbRefreshGate refreshGate = new UsbRefreshGate();
    private boolean retryPending;
    private Runnable reAdvertiseRunnable;
    private long lastLinkEvent = -LinkGuard.IDLE_MS;
    private boolean detectionEnabled;

    private String lockSummary() {
        return phoneLocked == null ? "手机锁屏状态 未上报" :
                "手机锁屏状态 " + (phoneLocked ? "已锁定" : "未锁定") + " · 上次变化或首次上报距今 " + (now()-lockChanged)/1000 + " 秒";
    }
    private boolean unplugged;
    private Runnable initTimeout;
    private Runnable pendingModeRestart;
    private final Runnable negotiationTimeout = this::onNegotiationTimeout;
    private void onNegotiationTimeout() {
        if (!guard.negotiating) return;
        guard.negotiating = false;
        refreshGate.clearProgress();
        traceUsb("negotiation stalled for 30s");
        if (unplugged) scheduleIdleQualityCheck();
        if (!ENABLE_WIRELESS) scheduleReAdvertise(UsbRefreshGate.Trigger.STALLED);
    }
    private final VideoStop videoStop = new VideoStop();
    private final Runnable videoReview = this::reviewStoppedVideo;

    private void scheduleVideoReview() {
        main.removeCallbacks(videoReview);
        main.postDelayed(videoReview, VideoStop.GRACE_MS);
    }

    private void reviewStoppedVideo() {
        if (!sessionActive || !videoStop.pending() || guard.paused || pendingDisconnect != null) return;
        // SDK phase is negotiation progress, not proof of a disconnected session.
        String phase = "unknown";
        try {
            if (adapter != null) phase = String.valueOf(adapter.getCurrentConnectPhase());
        } catch (RuntimeException | LinkageError ignored) { }
        boolean removed = unplugged && trackedUsb == null && !ENABLE_WIRELESS;
        boolean absent = removed && noUsbPhoneVisible();
        traceUsb("WFD stop review sdkPhase=" + phase + " verifiedAbsent=" + absent);
        if (!videoStop.canClean(getSessionEpoch(), now(), removed, absent)) return;
        videoStop.finish(true);
        recordEnd("视频通道停止，USB 移除后等待 SDK 超时", false);
        clearSession();
        scheduleIdleQualityCheck();
        notifyState(ST_DISCONNECTED, -1);
    }

    private boolean noUsbPhoneVisible() {
        try {
            android.hardware.usb.UsbManager usb = (android.hardware.usb.UsbManager)
                    appCtx.getSystemService(Context.USB_SERVICE);
            for (android.hardware.usb.UsbDevice device : usb.getDeviceList().values()) {
                if (UsbPhone.Companion.identify(device) != null) return false;
            }
            return true;
        } catch (RuntimeException unavailable) {
            return false;
        }
    }

    public int getVideoStopId() { return videoStop.currentStop(); }

    private void videoRestored(boolean sdkReadyEvent) {
        if (!videoStop.pending()) return;
        main.removeCallbacks(videoReview);
        if (sdkReadyEvent) videoStop.ready(now());
        else videoStop.clear();
        stats.channelRestored();
        traceUsb("video restored via " + (sdkReadyEvent ? "WFD_READY" : "picture"));
    }

    public boolean isRunning() { return sdkReady || guard.initializing(); }
    public boolean isSessionActive() { return sessionActive; }
    public boolean isEnding() { return guard.ending || guard.paused; }

    private void traceUsb(String event) {
        log("USBtrace t=" + android.os.SystemClock.elapsedRealtime() + " " + event
                + " epoch=" + getSessionEpoch() + " " + lockSummary() + " tracked=" + usbId() + " active=" + sessionActive
                + " ending=" + guard.ending + " negotiating=" + guard.negotiating + " removed=" + unplugged);
    }

    private final com.andrerinas.openheadunit.connection.SdkUsbForwarder usbForwarder =
            new com.andrerinas.openheadunit.connection.SdkUsbForwarder();

    public void usbAuthorized() {
        if (!sdkReady || unplugged || guard.paused || sessionActive || castStarted
                || pendingDisconnect != null || trackedUsb == null) return;
        if (!detectionEnabled) doAdvertise();
        else forwardUsbIfReady();
    }

    public void forwardUsbIfReady() {
        if (!sdkReady || !detectionEnabled || guard.paused || unplugged
                || sessionActive || castStarted || trackedUsb == null) return;
        usbForwarder.forward(appCtx, trackedUsb);
    }

    public void usbAttached(UsbPhone phone) {
        boolean aoa = phone.getAccessory();
        traceUsb("attach id=" + phone.getId() + " aoa=" + aoa);
        if (phone.equals(trackedUsb) && !unplugged) {
            if (!detectionEnabled && listener.usbScanAllowed()) usbAuthorized();
            else forwardUsbIfReady();
            return;
        }
        if (awaitingAccessory && !aoa) {
            main.removeCallbacks(negotiationTimeout);
            guard.negotiating = false;
            refreshGate.clearProgress();
        }
        awaitingAccessory = false;
        boolean replug = unplugged;
        linkChanged();
        cancelReAdvertise();
        boolean watchReplug = refreshGate.attached(replug, aoa);
        trackedUsb = phone;
        if (replug) stats.attached(now());
        unplugged = false;
        // The registered SDK receiver owns every normal attach, including the AOA transition.
        if (guard.paused && replug) guard.paused = false;
        if (refreshQualityBeforeAttach()) return;
        if (!detectionEnabled && sdkReady && guard.mayAdvertise(sessionActive || castStarted)) {
            traceUsb("resume disabled USB detection");
            doAdvertise();
        }
        forwardUsbIfReady();
        if (watchReplug && !ENABLE_WIRELESS) scheduleReAdvertise(UsbRefreshGate.Trigger.REPLUG);
    }

    public void usbDetached(UsbPhone phone) {
        if (!phone.equals(trackedUsb) || unplugged) return;
        int id = phone.getId();
        usbForwarder.reset();
        traceUsb("detach id=" + id);
        linkChanged();
        awaitingAccessory = phone.possibleSwitch(sessionActive, guard.paused);
        if (sessionActive) {
            final long removedAt = now();
            final long removedEpoch = getSessionEpoch();
            navigationStats.removed(removedAt, navigationTime());
            traceNavigation("usbRemoved");
            for (long delay : new long[] {0, 250, 1000, 3000}) {
                main.postDelayed(() -> sampleUsbRemoval(id, removedAt, removedEpoch), delay);
            }
        }
        stats.detached(now());
        unplugged = true;
        trackedUsb = null;
        if (!awaitingAccessory) {
            main.removeCallbacks(negotiationTimeout);
            guard.negotiating = false;
            refreshGate.clearProgress();
        } else {
            traceUsb("possible AOA switch, retain negotiation");
        }
        cancelReAdvertise();
        if (videoStop.pending()) scheduleVideoReview();
        scheduleIdleQualityCheck();
        // AOA mode changes also detach. Only the SDK can confirm the session ended.
    }

    private void sampleUsbRemoval(int id, long removedAt, long removedEpoch) {
        try {
            android.hardware.usb.UsbManager usb = (android.hardware.usb.UsbManager)
                    appCtx.getSystemService(Context.USB_SERVICE);
            StringBuilder devices = new StringBuilder();
            for (android.hardware.usb.UsbDevice d : usb.getDeviceList().values()) {
                devices.append(d.getDeviceName()).append('#').append(d.getDeviceId())
                        .append(' ').append(Integer.toHexString(d.getVendorId()))
                        .append(':').append(Integer.toHexString(d.getProductId())).append(' ');
            }
            traceUsb("removedId=" + id + " originalEpoch=" + removedEpoch
                    + " elapsedMs=" + (now() - removedAt) + " devices=[" + devices + "]");
        } catch (RuntimeException e) {
            traceUsb("device list unavailable " + e.getClass().getSimpleName());
        }
    }

    private void pairing() {
        linkChanged();
        traceUsb("pairing");
        guard.negotiating = true;
        cancelReAdvertise();
        main.removeCallbacks(negotiationTimeout);
        main.postDelayed(negotiationTimeout, UsbRefreshGate.STALL_MS);
    }

    private final Runnable renewLock = this::holdSession;
    private void holdSession() {
        if (!sessionActive || guard.ending) return;
        try {
            if (sessionLock == null) {
                android.os.PowerManager pm = (android.os.PowerManager)
                        appCtx.getSystemService(Context.POWER_SERVICE);
                sessionLock = pm.newWakeLock(android.os.PowerManager.PARTIAL_WAKE_LOCK, "CarLink:ICCOA");
                sessionLock.setReferenceCounted(false);
            }
            sessionLock.acquire(600000L);
            main.removeCallbacks(renewLock);
            main.postDelayed(renewLock, 480000L);
        } catch (RuntimeException ex) { log("CPU keepalive unavailable: " + ex); }
    }

    private final SessionStats stats = new SessionStats();
    private final NavigationStats navigationStats = new NavigationStats();

    private static String navigationTime() {
        return new java.text.SimpleDateFormat("MM-dd HH:mm:ss", java.util.Locale.ROOT)
                .format(new java.util.Date());
    }

    private void traceNavigation(String event) {
        log("NavTrace epoch=" + getSessionEpoch() + " " + event + " " + navigationStats.current(now())
                + " reconnect=" + navigationStats.reconnect());
    }
    private int reportedRealDpi;
    private String projection = "未打开";
    private String lastAction = "无";
    private volatile String audioFocus = "未知";
    private volatile String playing = "未知";
    private static long now() { return android.os.SystemClock.elapsedRealtime(); }

    public int getReportedRealDpi() { return reportedRealDpi; }
    public void projectionState(String value) { projection = value; }

    public boolean videoLinkStable() {
        return sdkReady && adapter != null && !videoStop.waiting(now()) && guard.canRecoverVideo(sessionActive, unplugged,
                pendingDisconnect != null, retryPending);
    }

    public void notePictureConfirmed() {
        allowBlackFrameAppRestore = false;
        if (castStarted && videoLinkStable()) {
            videoRestored(false);
            stats.pictureConfirmed(now());
        }
    }
    public void noteVideoFailure() { stats.videoFailure(); }
    public void noteAction(String action) { lastAction = action; }

    private String snapshot() {
        return "投屏页=" + projection + " SurfaceProvider=" + (windowProvider != null)
                + " 视频输出=" + castStarted + " CPU锁=" + (sessionLock != null && sessionLock.isHeld())
                + " " + lockSummary() + " USB拔出事件=" + unplugged + " 音乐播放=" + playing + " 焦点事件=" + audioFocus + " " + recovery
                + " 最近操作=" + lastAction;
    }

    public String sessionReport() {
        return stats.report(now()) + "\n" + videoStop.report() + "\n" + CastTrace.pauses() + "\n" + lockSummary() + (sessionActive ? "\n当前  " + snapshot() : "")
                + "\n\n" + navigationStats.report(now());
    }

    private final Runnable heartbeat = new Runnable() {
        @Override public void run() {
            if (!sessionActive) return;
            log("ICCOA sample epoch=" + getSessionEpoch() + " " + snapshot());
            main.postDelayed(this, 5000);
        }
    };

    private void recordEnd(String reason, boolean abnormal) {
        if (!sessionActive) return;
        String detail = java.text.DateFormat.getTimeInstance().format(new java.util.Date()) + " " + reason;
        traceNavigation("sessionEnd");
        navigationStats.ended(now(), navigationTime());
        stats.ended(now(), abnormal, detail, snapshot());
        log("ICCOA end " + stats.report(now()));
    }

    private void clearSession() {
        fusion.close();
        fusionTouchSent = fusionTouchFailed = 0;
        stats.cancelTiming();
        cancelPendingDisconnect();
        awaitingAccessory = false;
        traceUsb("clear");
        cancelReAdvertise();
        linkChanged();
        main.removeCallbacks(heartbeat);
        main.removeCallbacks(audioTick);
        playing = audioFocus = "未知";
        phoneLocked = null;
        lastAction = "无";
        main.removeCallbacks(videoReview);
        videoStop.clear();
        main.removeCallbacks(negotiationTimeout);
        refreshGate.clearProgress();
        main.removeCallbacks(renewLock);
        if (sessionLock != null && sessionLock.isHeld()) safe("release CPU", sessionLock::release);
        guard.clearSession();
        sessionActive = false;
        sessionEpoch.incrementAndGet();
        castStarted = false;
        castWindowProvider = null;
        lastPinCode = null;
        displayPhoneId = null;
        displayAppId = -1;
        lastDisplayPhoneId = null;
        lastDisplayAppId = -1;
        projectionBackgrounded = false;
        allowBlackFrameAppRestore = false;
        displayLaunchWaiting = false;
        displayLaunchAppId = -1;
        main.removeCallbacks(displayLaunchTimeout);
        clearDisplayResume();
        simpleLauncherActive = false;
        mirrorRequested = -1;
        if (displayListener != null) displayListener.onDisplayReset();
    }

    private void pauseDiscovery() {
        guard.paused = true;
        cancelReAdvertise();
        cancelAutoRefresh();
        detectionEnabled = false;
        if (adapter != null) safe("pause USB", () -> adapter.enableUsbDeviceDetection(false));
    }

    private volatile Object castWindowProvider = null;
    private int castGeneration;
    private boolean frameReady;
    private final java.util.concurrent.atomic.AtomicLong sessionEpoch = new java.util.concurrent.atomic.AtomicLong();

    public long getSessionEpoch() { return sessionEpoch.get(); }
    public final CastPerformance performance = new CastPerformance();
    public Object activeDecoderOwner() { return castStarted ? adapter : null; }
    public boolean isCasting() { return castStarted; }
    public boolean isFrameReady() { return castStarted && frameReady; }
    public int getCastGeneration() { return castGeneration; }
    public boolean isDisplayResumePending() { return displayResumePending; }
    public boolean isDisplayRecoveryActive() {
        return displayResumePending || displayLaunchWaiting;
    }

    /** Prepare the last app before MainActivity routes a manual launcher tap to projection. */
    public boolean prepareProjectionReturn() {
        if (!sessionActive || adapter == null || isEnding()) return false;
        if (!frameReady && !displayResumePending) {
            markDisplayResume("launcher-return");
        }
        return true;
    }

    // ---- 状态机 ----
    private volatile boolean sdkInitialized = false;
    private volatile boolean sdkReady = false;
    private volatile boolean castStarted = false;
    private volatile String lastPinCode = null;

    /**
     * 配对码自动刷新周期。
     *
     * <p>车机一直在广播并不足以把手机叫回来：BLE 广播帧内容不变时，手机端 CarWith 不会重新
     * 弹出配对界面。用户一旦关掉那个弹窗，之后就必须手动去 CarWith 里找车机才能重连。
     * 荣耀车联 / HiCar 的车机端做法是周期性重播，本常量即那个周期。
     */
    private static final long AUTO_REFRESH_INTERVAL_MS = 30_000L;

    /**
     * 是否向手机宣称「本机可以自己开热点（SoftAP）」。
     *
     * <p><b>侧载 APK 必须为 false。</b> 车机热点走 {@code WifiApService}，要
     * {@code TETHER_PRIVILEGED} / {@code OVERRIDE_WIFI_CONFIG} / {@code NETWORK_SETTINGS}，
     * 三者都是 {@code signature|privileged} —— 侧载拿不到，热点永远起不来。可一旦在
     * {@code UCarConfig} 里宣称支持，手机端就会优先选 AP 通道，协商精确地死在 10% 后失败，
     * 表现为「输完配对码一直连不上 / 正在验证后超时」。只宣称 P2P 后，SDK 走
     * {@code WifiP2pService}，会话可以走到 100%。
     *
     * <p>只有当车机是系统签名 / 预装（真的能开热点）时才改回 true —— 那样两条通道都可选。
     */
    private static final boolean SUPPORT_SOFT_AP = false;

    /** 是否启用无线广播（BLE + Wi-Fi P2P）。false 时仅保留 USB 有线 CarLink，避免 10003 轮询耗电。 */
    private static final boolean ENABLE_WIRELESS = false;

    /** 会话是否正在进行（已连接或已出画）。由连接回调维护，看门狗据此避让。 */
    private volatile boolean sessionActive = false;

    private void runReAdvertise(long ticket, UsbRefreshGate.Trigger reason) {
        if (!refreshGate.current(ticket, usbId(), getSessionEpoch())) return;
        retryPending = false;
        reAdvertiseRunnable = null;
        if (!sdkReady || adapter == null || unplugged || pendingDisconnect != null
                || !guard.mayAdvertise(sessionActive || castStarted)) return;
        if (ENABLE_WIRELESS) {
            reAdvertise();
            return;
        }
        android.os.PowerManager power = (android.os.PowerManager) appCtx.getSystemService(Context.POWER_SERVICE);
        if (power != null && !power.isInteractive()) return;
        boolean accessory = trackedUsb != null && trackedUsb.getAccessory();
        long activity = CastTrace.lastUsbRecovery();
        long wait = refreshGate.yieldForRecovery(reason, accessory, now(), activity);
        if (wait > 0) {
            retryPending = true;
            reAdvertiseRunnable = () -> runReAdvertise(ticket, reason);
            main.postDelayed(reAdvertiseRunnable, wait);
            traceUsb("defer AOA fallback sdkRecoveryAt=" + activity + " waitMs=" + wait);
            return;
        }
        if (!listener.usbScanAllowed()) return;
        if (!refreshGate.takeRetry(trackedUsbPresent())) {
            traceUsb("skip fallback " + reason + ": missing device or already retried");
            return;
        }
        traceUsb("one USB fallback reason=" + reason + " code=" + lastErrorCode
                + " aoa=" + accessory + " sdkRecoveryAt=" + activity);
        doAdvertise();
    }

    private void scheduleReAdvertise(UsbRefreshGate.Trigger reason) {
        if (unplugged || !sdkReady || pendingDisconnect != null || !guard.mayAdvertise(sessionActive || castStarted)
                || (!ENABLE_WIRELESS && usbId() < 0)) return;
        cancelReAdvertise();
        long delay = ENABLE_WIRELESS
                ? ReconnectBackoff.nextDelayMs(ReconnectBackoff.isWirelessBringupFailure(lastErrorCode), wirelessFailStreak)
                : refreshGate.waitFor(reason, now());
        long ticket = refreshGate.arm(usbId(), getSessionEpoch(), now());
        retryPending = true;
        reAdvertiseRunnable = () -> runReAdvertise(ticket, reason);
        traceUsb("fallback scheduled reason=" + reason + " waitMs=" + delay);
        main.postDelayed(reAdvertiseRunnable, delay);
    }

    private void cancelReAdvertise() {
        retryPending = false;
        refreshGate.cancel();
        if (reAdvertiseRunnable != null) main.removeCallbacks(reAdvertiseRunnable);
        reAdvertiseRunnable = null;
    }

    /**
     * 配对码看门狗：每隔 {@link #AUTO_REFRESH_INTERVAL_MS} 检查一次，仍未连上就重播一次。
     *
     * <p>这是「刷新出来的新码没人来连，之后就再也不刷新」的解法 —— 那种情况下手机端弹窗
     * 已经关掉，车机只能靠重播把它重新叫出来，否则用户点开 CarWith 也发现不了车机。
     *
     * <p>避让规则：只要会话已经建立（{@link #sessionActive}）或画面已经投出去
     * （{@code castStarted}）就一律跳过。0.1.1 的判定写错了参数（拿附加码当状态），
     * 于是 {@code sessionActive} 永远是 false —— 配对进行到一半就被重播打断，
     * 刚下发的配对码被换成新的，手机端因此停在「正在验证」直到超时。
     */
    private final Runnable autoRefreshRunnable = () -> {
        if (!sdkReady || adapter == null) return;
        if (sessionActive || castStarted) {
            log("自动刷新：会话进行中，跳过本轮");
            scheduleAutoRefresh();
            return;
        }
        log("★ 自动刷新：超过 " + (AUTO_REFRESH_INTERVAL_MS / 1000) + " 秒未连接 → 重播以重新触发手机弹窗");
        reAdvertise();
        scheduleAutoRefresh();
    };

    private void scheduleAutoRefresh() {
        if (!ENABLE_WIRELESS) return;
        main.removeCallbacks(autoRefreshRunnable);
        main.postDelayed(autoRefreshRunnable, AUTO_REFRESH_INTERVAL_MS);
    }

    private void cancelAutoRefresh() {
        main.removeCallbacks(autoRefreshRunnable);
    }

    // ---- 屏幕尺寸 ----
    /**
     * 协商画布。{@code 0} = 还没量到 —— {@link DeviceDisplay} 取不到时不会编一个常见值顶替，
     * 因为错误画布一旦报给手机端，之后没有任何环节会纠正它（画面拉伸、触控整体偏移）。
     *
     * <p>{@code videoW/videoH} 是 UIBC 触控坐标的除数，不能为 0，所以保留上一次有效值；
     * 首次 {@link #setScreenSize} 之前用 1920x720 只为不除零，真正投入使用的画布一定来自实测。
     */
    private int screenW = 0, screenH = 0, videoW = 1920, videoH = 720;

    /** 灌进 {@code UCarConfig} 的那一份画布；判断「这次连接要不要重谈」就靠它。 */
    private volatile int initCanvasW = 0, initCanvasH = 0;

    /** 本会话内连续「无线建链类失败」次数，{@link ReconnectBackoff} 据此放大重播间隔。 */
    private int wirelessFailStreak = 0;

    /** 最近一次失败的错误码（{@code state == 3} 的 parameter），决定这次要不要退避。 */
    private int lastErrorCode = -1;

    public IccoaManager(Context ctx, Listener listener) {
        this.appCtx = ctx.getApplicationContext();
        fusion = new FusionController(appCtx);
        CastTrace.start(appCtx);
        this.listener = listener;
    }

    public void setDisplayListener(DisplayListener listener) {
        displayListener = listener;
    }

    /**
     * 灌入这块屏的真实画布（已按用户设置的屏幕方向归好序，见 {@link ScreenSizePolicy}）。
     *
     * <p>无效值一律不落库：把 0 或负数报给手机端，协商出来的就是一格像素的画布。
     * 宁可维持「未量到」让上层重试。
     */
    private int availableWidth, availableHeight;
    private CastQuality quality, initializedQuality;
    private int fusionTouchSent, fusionTouchFailed;
    public final FusionController fusion;
    private volatile ProjectionMode configuredMode = ProjectionMode.CLASSIC;
    private volatile String rawModes = "等待协商";
    private volatile int commonModes = -1;
    private volatile int chosenMode;
    private volatile String displayDetails = "";
    private int decoderLoggedGeneration = -1;

    public void recordMirrorDecoder(int generation, String sample) {
        if (chosenMode != ProjectionMode.MIRROR_BIT || generation != castGeneration
                || decoderLoggedGeneration == generation || !castStarted) return;
        decoderLoggedGeneration = generation;
        log("Mirror decoder epoch=" + getSessionEpoch() + " cast=" + generation
                + " " + sample.replace('\n', ' '));
    }

    public int getChosenMode() { return chosenMode; }
    public int getCommonModes() { return commonModes; }

    private String mirrorPhone;
    private long mirrorRequested = -1;
    private volatile boolean simpleLauncherActive;

    // The reference window uses app 10 for mirror and app 11 for simple launcher,
    // with default orientation disabled. Limit the first request to the current
    // session; later overlay switches call startApp again.
    private void requestMirror(long epoch) {
        if (!isMirrorOutput() || mirrorPhone == null || !sessionActive
                || isEnding() || epoch != getSessionEpoch() || epoch != negotiationEpoch
                || guard.foreign(mirrorPhone) || mirrorRequested == epoch) return;
        mirrorRequested = epoch;
        startMirrorLauncherApp(mirrorPhone, currentMirrorLauncherAppId(), "request");
    }

    private int currentMirrorLauncherAppId() {
        return MirrorLauncherPolicy.virtualAppId(simpleLauncherActive);
    }

    private boolean startMirrorLauncherApp(String phone, int appId, String reason) {
        if (adapter == null || phone == null || phone.isEmpty()) return false;
        try {
            boolean sent = adapter.startApp(phone, appId, false);
            log("Mirror launcher " + reason + " epoch=" + getSessionEpoch()
                    + " app=" + appId + " sent=" + sent);
            return sent;
        } catch (RuntimeException failure) {
            log("Mirror launcher " + reason + " failed " + failure);
            return false;
        }
    }

    public boolean isMirrorOutput() { return chosenMode == ProjectionMode.MIRROR_BIT; }
    public boolean isSimpleLauncherActive() { return isMirrorOutput() && simpleLauncherActive; }
    public boolean canSwitchMirrorLauncher() {
        return MirrorLauncherPolicy.canSwitch(chosenMode, commonModes);
    }

    /** Switch the floating mirror window between virtual apps 10 and 11. */
    public boolean switchMirrorLauncher(boolean simple) {
        if (!canSwitchMirrorLauncher() || !sessionActive || isEnding()) return false;
        String phone = mirrorPhone != null ? mirrorPhone : displayPhoneId;
        if (phone == null || phone.isEmpty() || guard.foreign(phone)) return false;
        if (simpleLauncherActive == simple) return true;
        int appId = MirrorLauncherPolicy.virtualAppId(simple);
        if (!startMirrorLauncherApp(phone, appId, "switch")) return false;
        simpleLauncherActive = simple;
        return true;
    }

    private Object windowProvider;
    private int windowWidth, windowHeight;

    public void attachWindow(Object provider, int width, int height) {
        bindWindow(provider, width, height, false);
    }

    /** Recreate the provider cast even when provider and dimensions are unchanged. */
    public void forceAttachWindow(Object provider, int width, int height) {
        bindWindow(provider, width, height, true);
    }

    private void bindWindow(Object provider, int width, int height, boolean force) {
        if (provider == null || width <= 0 || height <= 0) return;
        boolean changed = windowProvider != provider || windowWidth != width || windowHeight != height;
        windowProvider = provider;
        windowWidth = width;
        windowHeight = height;
        if (castStarted && castWindowProvider == provider && !changed && !force) return;
        if (castStarted) {
            // The reference APK forces a fresh startCast after every surface size change.
            // Keeping the old session leaves SurfaceControl rotation and UIBC dimensions stale.
            log((force ? "SurfaceProvider lifecycle -> restart cast size="
                    : "SurfaceProvider resize -> restart cast size=") + width + "x" + height);
            pauseCastQuietly();
            castStarted = false;
            castWindowProvider = null;
            frameReady = false;
            ++castGeneration;
        }
        tryStartCast(false);
    }

    public void detachWindow(Object provider) {
        if (windowProvider == provider) {
            windowProvider = null;
            windowWidth = windowHeight = 0;
        }
        if (castWindowProvider == provider) {
            if (castStarted) pauseCastQuietly();
            castStarted = false;
            castWindowProvider = null;
            frameReady = false;
            ++castGeneration;
        }
    }

    /**
     * Stop decoding before the current SurfaceView is detached. Waiting until
     * surfaceDestroyed lets MediaCodec render into an obsolete surface and can stall
     * the next window for several seconds.
     */
    public void pauseCastForSurfaceMove() {
        if (!castStarted) return;
        pauseCastQuietly();
        castStarted = false;
        castWindowProvider = null;
        frameReady = false;
        ++castGeneration;
        log("pauseCast before surface move");
    }

    /** Surface was destroyed while moving the single SDK view between Activity and overlay. */
    public void onDisplaySurfaceDestroyed(Object provider) {
        if (windowProvider != provider && castWindowProvider != provider) return;
        if (castStarted) {
            if (chosenMode == ProjectionMode.NORMAL) {
                markDisplayResume("surface-destroyed");
                pauseCastForBackground("surface-destroyed");
            } else {
                pauseCastQuietly();
            }
        }
        castStarted = false;
        castWindowProvider = null;
        frameReady = false;
        ++castGeneration;
    }

    /** Projection Activity went behind another page; remember the app to resume with the new surface. */
    public void onProjectionBackgrounded() {
        if (adapter == null || !sessionActive || isEnding()) return;
        projectionBackgrounded = true;
        displayRecoveryForeground = false;
        main.removeCallbacks(displayResumeTimeout);
        allowBlackFrameAppRestore = true;
        if (displayResumePending) return;
        if (!castStarted && displayAppId < 0 && lastDisplayAppId < 0
                && chosenMode != ProjectionMode.NORMAL) return;
        markDisplayResume("activity-stop");
        pauseCastForBackground("activity-stop");
        castStarted = false;
        castWindowProvider = null;
        frameReady = false;
        ++castGeneration;
    }

    private void markDisplayResume(String reason) {
        int appId = displayAppId >= 0 ? displayAppId : lastDisplayAppId;
        if (appId < 0 && chosenMode == ProjectionMode.NORMAL) {
            appId = ProjectionMode.NORMAL_CAST_VIRTUAL_APP_ID;
        }
        String phone = displayPhoneId;
        if (phone == null || phone.isEmpty()) phone = lastDisplayPhoneId;
        if (appId < 0 || phone == null || phone.isEmpty()) return;
        displayResumePending = true;
        displayResumePhoneId = phone;
        displayResumeAppId = appId;
        log("Display resume armed reason=" + reason + " app=" + displayResumeAppId);
        scheduleDisplayResumeTimeout();
    }

    private void clearDisplayResume() {
        displayResumePending = false;
        displayResumePhoneId = null;
        displayResumeAppId = -1;
        main.removeCallbacks(displayResumeTimeout);
    }

    /** Projection page is visible again. Keep the background flag only while restore is pending. */
    public void onProjectionForegrounded() {
        displayRecoveryForeground = true;
        if (displayResumePending) scheduleDisplayResumeTimeout();
        if (!displayResumePending) projectionBackgrounded = false;
    }

    private void scheduleDisplayResumeTimeout() {
        main.removeCallbacks(displayResumeTimeout);
        if (displayResumePending && displayRecoveryForeground) {
            main.postDelayed(displayResumeTimeout, DISPLAY_RESUME_TIMEOUT_MS);
        }
    }

    private void scheduleDisplayLaunchTimeout(int appId) {
        main.removeCallbacks(displayLaunchTimeout);
        displayLaunchWaiting = true;
        displayLaunchAppId = appId;
        main.postDelayed(displayLaunchTimeout, DISPLAY_LAUNCH_TIMEOUT_MS);
    }

    private void pauseCastForBackground(String reason) {
        if (adapter == null) return;
        try {
            adapter.pauseCast();
            log("Display background pauseCast reason=" + reason + " gotoBackground=true");
        } catch (Throwable t) {
            log("Display background pauseCast failed: " + t);
        }
    }

    private void resumeDisplayAppAfterSurfaceReady(long epoch, int ticket) {
        if (!displayResumePending || !sessionActive || adapter == null
                || epoch != getSessionEpoch() || ticket != castGeneration) return;
        String phone = displayResumePhoneId;
        int appId = displayResumeAppId;
        clearDisplayResume();
        projectionBackgrounded = false;
        allowBlackFrameAppRestore = true;
        if (phone == null || phone.isEmpty() || appId < 0) return;
        restoreDisplayApp(phone, appId, "surface-ready");
        if (DisplayResumePolicy.restoreWithStartApp(chosenMode)) {
            scheduleDisplayLaunchTimeout(appId);
        }
    }

    /** Relaunch the last fusion app the same way the app-list tap does after a black screen. */
    public void restoreFullscreenApp(String reason) {
        if (!sessionActive || adapter == null || isEnding() || displayResumePending) return;
        if (!DisplayResumePolicy.restoreOnBlackFrame(allowBlackFrameAppRestore, reason)) return;
        if (chosenMode != ProjectionMode.FULL_APP && chosenMode != ProjectionMode.WINDOW_APP) return;
        String phone = displayPhoneId != null ? displayPhoneId : lastDisplayPhoneId;
        int appId = displayAppId >= 0 ? displayAppId : lastDisplayAppId;
        if (phone == null || phone.isEmpty() || !DisplayResumePolicy.rememberApp(appId)) return;
        restoreDisplayApp(phone, appId, reason);
    }

    public void retryMirrorRequest() {
        if (!isMirrorOutput() || !sessionActive || isEnding()) return;
        mirrorRequested = -1;
        requestMirror(getSessionEpoch());
    }

    private void restoreDisplayApp(String phone, int appId, String reason) {
        if (DisplayResumePolicy.restoreWithStartApp(chosenMode)) {
            if (fusion.relaunchIfIdle(appId)) {
                log("Display resume launchApp reason=" + reason + " id=" + appId);
                return;
            }
            boolean sent = startDisplayApp(phone, appId);
            log("Display resume startApp reason=" + reason + " id=" + appId + " sent=" + sent);
            if (sent) return;
        }
        resumeApp(phone, appId);
    }

    private boolean startDisplayApp(String phone, int appId) {
        if (adapter == null || phone == null || appId < 0) return false;
        try {
            // Full-screen fusion taps always send default orientation; keep the same request.
            boolean sent = adapter.startApp(phone, appId, chosenMode != ProjectionMode.WINDOW_APP);
            return sent;
        } catch (RuntimeException | LinkageError error) {
            log("Display resume startApp failed " + error);
            return false;
        }
    }

    private boolean startWindowCast(Object output, int width, int height,
                                    IAppSurfaceStateListener listener)
            throws ReflectiveOperationException {
        // 1.7 only accepts SurfaceProvider for window and mirror output.
        Class<?> provider = Class.forName("com.ucar.vehiclesdk.SurfaceProvider");
        if (output == null || !provider.isInstance(output)) {
            throw new IllegalStateException("UCarGLSurfaceView SurfaceProvider unavailable");
        }
        return (Boolean) UCarAdapter.class.getMethod("startCast", provider, int.class,
                int.class, IAppSurfaceStateListener.class)
                .invoke(adapter, output, width, height, listener);
    }

    public boolean resumeApp(String phoneId, int appId) {
        if (adapter == null || phoneId == null) return false;
        try {
            boolean ok = adapter.resumeApp(phoneId, appId);
            log("resumeApp id=" + appId + " sent=" + ok);
            return ok;
        } catch (RuntimeException | LinkageError error) {
            log("resumeApp failed " + error);
            return false;
        }
    }

    public boolean changeAppDisplayMode(String phoneId, int appId) {
        if (adapter == null || phoneId == null) return false;
        try {
            boolean ok = (Boolean) UCarAdapter.class
                    .getMethod("changeAppDisplayMode", String.class, int.class)
                    .invoke(adapter, phoneId, appId);
            log("changeAppDisplayMode id=" + appId + " sent=" + ok);
            return ok;
        } catch (ReflectiveOperationException | RuntimeException error) {
            log("changeAppDisplayMode failed " + error);
            return false;
        }
    }

    public boolean stopApp(String phoneId, int appId) {
        if (adapter == null || phoneId == null || appId < 0) return false;
        try {
            boolean ok = adapter.stopApp(phoneId, appId);
            log("stopApp id=" + appId + " sent=" + ok);
            return ok;
        } catch (RuntimeException | LinkageError error) {
            log("stopApp failed " + error);
            return false;
        }
    }

    public boolean stopCurrentDisplayApp() {
        return stopApp(displayPhoneId, displayAppId);
    }

    public boolean minimizeApp() {
        if (adapter == null) return false;
        try {
            boolean ok = (Boolean) UCarAdapter.class.getMethod("minimizeApp").invoke(adapter);
            log("minimizeApp sent=" + ok);
            return ok;
        } catch (ReflectiveOperationException | RuntimeException error) {
            log("minimizeApp failed " + error);
            return false;
        }
    }

    private String displayPhoneId;
    private int displayAppId = -1;
    private String lastDisplayPhoneId;
    private int lastDisplayAppId = -1;
    private boolean displayResumePending;
    private boolean displayLaunchWaiting;
    private boolean displayRecoveryForeground;
    private int displayLaunchAppId = -1;
    private boolean projectionBackgrounded;
    private boolean allowBlackFrameAppRestore;
    private String displayResumePhoneId;
    private int displayResumeAppId = -1;
    private static final long DISPLAY_RESUME_TIMEOUT_MS = 12_000L;
    private static final long DISPLAY_LAUNCH_TIMEOUT_MS = 8_000L;
    private final Runnable displayResumeTimeout = () -> {
        if (!displayResumePending) return;
        log("Display resume timeout app=" + displayResumeAppId + "; returning to app list");
        clearDisplayResume();
        projectionBackgrounded = false;
    };
    private final Runnable displayLaunchTimeout = () -> {
        if (!displayLaunchWaiting) return;
        log("Display launch wait timeout app=" + displayLaunchAppId);
        displayLaunchWaiting = false;
        displayLaunchAppId = -1;
    };
    private volatile long negotiationEpoch = -1;

    private ProjectionMode savedMode() {
        return new com.andrerinas.openheadunit.utils.Settings(appCtx).getProjectionMode();
    }

    private static final class Version {
        static final String REPORT = sdkVersionReport();
    }

    private static String sdkVersionReport() {
        try {
            Class<?> build = Class.forName("com.ucar.sdk.BuildConfig");
            return build.getField("SDK_VERSION").get(null) + " · 协议 " + build.getField("PROTOCOL_VERSION").get(null);
        } catch (Exception | LinkageError unavailable) {
            return "版本未提供";
        }
    }

    public String modeReport() {
        ProjectionMode saved = savedMode();
        ProjectionMode mode = configuredMode;
        String status = !sdkReady ? "待初始化" : saved == mode ? "已生效" : "待 USB 空闲后生效";
        String result = commonModes < 0 ? "等待协商" : ProjectionMode.Companion.describe(chosenMode);
        if (chosenMode == 1 && mode.getPreferred() != 1) result += "（未协商出" + mode.getLabel() + "，已回退经典投屏）";
        boolean previous = commonModes >= 0 && negotiationEpoch != getSessionEpoch();
        String capability = mode.capability(commonModes);
        FusionState apps = fusion.getState().getValue();
        return "\n投屏模式诊断\n内置 SDK  " + Version.REPORT
                + "\n设置项  " + saved.getLabel() + " · " + status
                + "\n车机声明  " + (sdkReady ? ProjectionMode.Companion.describe(mode.getAdvertised()) : "待初始化")
                + (previous ? "\n以下为上次协商结果" : "")
                + "\nSDK 原始回调  " + rawModes
                + "\n双方共同能力  " + (commonModes < 0 ? "等待协商" : ProjectionMode.Companion.describe(commonModes))
                + "\n多屏投屏  " + ProjectionMode.Companion.multiScreenProbe(commonModes)
                + "\n极简投屏  " + MirrorLauncherPolicy.probe(commonModes)
                + "\n能力检测  " + capability + "\n协商选择  " + result
                + (displayDetails.isEmpty() ? "" : "\n应用显示  " + displayDetails)
                + (apps.getEnabled() ? "\n手机应用  " + apps.getApps().size() + " 个 · 图标 " + apps.getIcons().size() + " 个 · " + apps.getStatus()
                    + "\n融合画面  " + (isFrameReady() ? "Surface 已就绪" : isCasting() ? "等待 Surface 确认" : "未绑定")
                    + " · 触摸按下已发送 " + fusionTouchSent + " 次，失败 " + fusionTouchFailed + " 次" : "");
    }


    // Only consumed by the existing idle quality refresh. Never resize a live SDK session.
    public void rememberDisplaySize(int w, int h) {
        if (w < 16 || h < 16) return;
        boolean changed = w != availableWidth || h != availableHeight;
        availableWidth = w;
        availableHeight = h;
        if (changed && sdkReady) scheduleIdleQualityCheck();
    }

    public void setScreenSize(int w, int h) {
        if (isRunning() || sessionActive || castStarted || w < 16 || h < 16) return;
        availableWidth = w;
        availableHeight = h;
        applyQuality(CastQuality.read(appCtx, w, h));
    }

    private void applyQuality(CastQuality next) {
        quality = next;
        screenW = videoW = next.getWidth();
        screenH = videoH = next.getHeight();
        log("ICCOA request " + next);
    }

    public CastQuality getQuality() { return quality; }

    private final Runnable idleQualityCheck = this::refreshQualityIfIdle;

    private void linkChanged() {
        lastLinkEvent = now();
        main.removeCallbacks(idleQualityCheck);
    }

    private void scheduleIdleQualityCheck() {
        main.removeCallbacks(idleQualityCheck);
        if (sdkReady && usbId() < 0 && (!guard.paused || unplugged && configuredMode != savedMode()))
            main.postDelayed(idleQualityCheck, LinkGuard.IDLE_MS);
    }

    public void qualityChanged() {
        scheduleIdleQualityCheck();
    }

    private CastQuality latestQuality() {
        if (availableWidth < 16 || availableHeight < 16) return null;
        return CastQuality.read(appCtx, availableWidth, availableHeight);
    }

    private boolean applyLatestQuality(String reason) {
        CastQuality next = latestQuality();
        if (next == null || next.equals(quality)) return false;
        log("投屏参数重算（" + reason + "） " + quality + " -> " + next);
        applyQuality(next);
        return true;
    }

    /**
     * A phone may attach immediately after a display/settings change. Re-init the idle SDK with
     * the fresh canvas and quality before forwarding the USB device so the new session cannot
     * inherit a boot-time canvas.
     */
    private boolean refreshQualityBeforeAttach() {
        if (!sdkReady || adapter == null || sessionActive || castStarted
                || guard.paused || guard.negotiating || guard.ending || pendingDisconnect != null) {
            return false;
        }
        CastQuality next = latestQuality();
        if (next == null || next.equals(quality)) return false;
        log("USB attach 前画质/画布变化 " + quality + " -> " + next + "，重建 SDK");
        releaseAdapter(true);
        applyQuality(next);
        start();
        return true;
    }

    /**
     * User explicitly selected another projection mode. A running session cannot change the
     * mode negotiated at SDK init, so release the old instance and immediately initialize the
     * new one. Keep trackedUsb/grant intact: the attached phone is forwarded to the new SDK
     * without requiring a physical USB replug.
     */
    public void reconnectForModeChange() {
        log("=== 切换投屏模式：按新配置自动重连 tracked=" + usbId() + " ===");
        cancelPendingModeRestart();
        if (adapter != null) {
            recordEnd("切换投屏模式", false);
            releaseAdapter(sdkInitialized);
        }
        applyLatestQuality("切换投屏模式");
        guard.paused = false;
        guard.negotiating = false;
        if (trackedUsb != null) unplugged = false;
        pendingModeRestart = () -> {
            pendingModeRestart = null;
            if (adapter == null) start();
        };
        main.postDelayed(pendingModeRestart, 300L);
    }

    private void cancelPendingModeRestart() {
        if (pendingModeRestart != null) main.removeCallbacks(pendingModeRestart);
        pendingModeRestart = null;
    }

    // Treat unknown peripherals as busy. A storage-only dashcam disk need not block settings.
    private boolean usbBusy() {
        if (usbId() >= 0) return true;
        try {
            android.hardware.usb.UsbManager usb = (android.hardware.usb.UsbManager)
                    appCtx.getSystemService(Context.USB_SERVICE);
            for (android.hardware.usb.UsbDevice d : usb.getDeviceList().values()) {
                if (d.getInterfaceCount() == 0 && d.getDeviceClass() != 8) return true;
                for (int i = 0; i < d.getInterfaceCount(); i++)
                    if (d.getInterface(i).getInterfaceClass() != 8) return true;
            }
            return false;
        } catch (RuntimeException e) {
            return true;
        }
    }

    private boolean idleForReinit() {
        return guard.canReinitialize(sessionActive || castStarted, pendingDisconnect != null,
                retryPending, usbBusy(), now() - lastLinkEvent);
    }

    private void refreshQualityIfIdle() {
        if (!sdkReady || quality == null || adapter == null || sessionActive || castStarted) return;
        CastQuality next = CastQuality.read(appCtx, availableWidth, availableHeight);
        boolean modeChanged = configuredMode != savedMode();
        if (quality.equals(next) && !modeChanged) return;
        // A physical unplug after manual exit allows the next mode to be prepared.
        // Keep unplugged=true so no discovery runs before a fresh attach.
        boolean prepare = guard.paused && guard.canPrepareMode(modeChanged, unplugged, usbBusy(), now() - lastLinkEvent);
        if (prepare) guard.paused = false;
        if (!deinitIfIdle()) {
            if (prepare) guard.paused = true;
            traceUsb("defer SDK reinit until idle");
            return;
        }
        applyQuality(next);
        start();
    }

    /** 投屏画面（= 手机端坐标系）的宽高。UIBC 回传的触控坐标必须落在这个空间里。 */
    public int getVideoWidth() { return videoW; }

    public int getVideoHeight() { return videoH; }

    public String getLastPinCode() { return lastPinCode; }

    private void pauseCastQuietly() {
        if (adapter == null) return;
        try { adapter.pauseCast(false); } catch (Throwable t) { log("pauseCast 异常: " + t); }
    }

    // ==================================================================
    // 主入口
    // ==================================================================

    /** 启动（或重启）投屏链路。权限由调用方（Activity）负责。 */
    public void start() {
        cancelPendingModeRestart();
        if (isRunning()) return;
        if (!sessionActive && !castStarted) applyLatestQuality("启动");
        if (!guard.canStart(screenW, screenH, sessionActive || castStarted)) return;
        log("=== 启动（ICCOA CarLink）===");
        registerAdditionalUsbPhoneVendors();
        if (sdkInitialized && adapter != null) {
            if (!renegotiateIfStale("start")) {
                log("重启：SDK 已初始化，仅重新广播");
                reAdvertise();
                return;
            }
            log("画布已变 → 旧 SDK 已拆，走完整重 init");
        }
        UCarConfig config;
        try {
            config = buildConfig();
        } catch (Throwable t) {
            log("✗ 配置构造失败: " + t);
            return;
        }
        try {
            adapter = UCarAdapter.getInstance();
            connectListener = newConnectListener();
            adapter.registerCarConnectListener(connectListener);
            adapter.registerPhoneDataListener(phoneDataListener);
        } catch (Throwable t) {
            log("✗ getInstance/register 异常: " + t);
            return;
        }
        // 记下这份 config 实际带的画布，供下一次 start() 判断是否需要重谈。
        initializedQuality = quality;
        initCanvasW = screenW;
        initCanvasH = screenH;
        initSdk(config);
    }

    /**
     * Samsung CarLink uses vendor ID 0x04E8. With USB debugging disabled, its MTP + CDC-ACM
     * composition is named {@code sec_acm}; the SDK's stock USB detector only recognises
     * configuration names containing accessory/adb/mtp/ptp and does not include Samsung in its
     * vendor allow-list, so it silently ignores a valid phone. Registering the vendor in the
     * SDK's own mutable table keeps the AOA handshake on its normal path without patching the
     * proprietary SDK bytecode.
     */
    private void registerAdditionalUsbPhoneVendors() {
        try {
            // The injected 1.7 DEX keeps the same AOAHostSetup class/field names as main.
            Class<?> setupClass = Class.forName("com.ucar.connect.aoa.AOAHostSetup");
            java.lang.reflect.Field vendorsField =
                    setupClass.getDeclaredField("PHONE_VENDOR_ID_TO_MANUFACTURE_NAME");
            vendorsField.setAccessible(true);
            Object value = vendorsField.get(null);
            if (value instanceof java.util.Map) {
                @SuppressWarnings("unchecked")
                java.util.Map<Integer, String> vendors = (java.util.Map<Integer, String>) value;
                vendors.put(0x04E8, "samsung");
                log("✓ 已注册 Samsung USB vendor 0x04E8（AOA / sec_acm）");
            }
        } catch (Throwable t) {
            log("! 注册 Samsung USB vendor 失败: " + t);
        }
    }

    /**
     * 协商画布在 {@code init()} 那一刻定死，运行期没有任何 API 能改。
     *
     * <p>横竖互换、换屏、改显示大小之后若仍拿旧 config 重播，手机端就按旧画布编码 ——
     * 画面被拉伸、UIBC 触控整体错位。这种时候只能拆掉 SDK 重新 init。
     *
     * @return true = 已经拆过，调用方必须继续走完整的 init 流程，不能再走重播分支
     */
    private boolean renegotiateIfStale(String reason) {
        if (!ScreenSizePolicy.needsRenegotiation(screenW, screenH, initCanvasW, initCanvasH)
                && quality.equals(initializedQuality) && configuredMode == savedMode()) {
            return false;
        }
        if (!deinitIfIdle()) {
            traceUsb("keep initialized canvas until idle");
            applyQuality(initializedQuality);
            return false;
        }
        log("空闲时重新协商投屏参数（" + reason + "）");
        return true;
    }

    /**
     * 拆掉 SDK 连接层，让下一次 {@link #start()} 走完整 init。
     *
     * <p>{@code deInit()} 之后 {@code getInstance()} 仍返回同一单例，可以重新 init —— 这是
     * 「改方向/换屏后重连仍按旧画布」唯一的解法。任一步失败都只记日志：把 SDK 拆到一半比
     * 带着旧画布重播更糟，所以每一步独立 try，保证后面的清理一定执行。
     */
    private boolean deinitIfIdle() {
        if (!idleForReinit()) return false;
        releaseAdapter(true);
        return true;
    }

    private void releaseAdapter(boolean initialized) {
        guard.invalidate();
        clearSession();
        if (initTimeout != null) main.removeCallbacks(initTimeout);
        cancelReAdvertise();
        cancelAutoRefresh();
        if (adapter != null) {
            detectionEnabled = false;
            if (initialized) {
                try { adapter.enableUsbDeviceDetection(false); } catch (Throwable ignored) { }
                try { adapter.pauseCast(); } catch (Throwable ignored) { }
                try { adapter.stopAdvertise(); } catch (Throwable ignored) { }
                try { adapter.disconnect(); } catch (Throwable ignored) { }
            }
            try {
                adapter.unregisterCarConnectListener(connectListener);
                adapter.unregisterPhoneDataListener(phoneDataListener);
            } catch (Throwable ignored) { }
            try { adapter.deInit(); } catch (Throwable t) { log("deInit 异常: " + t); }
        }
        connectListener = null;
        adapter = null;
        sdkInitialized = false;
        sdkReady = false;
        initializedQuality = null;
        initCanvasW = 0;
        initCanvasH = 0;
        wirelessFailStreak = ReconnectBackoff.resetStreak();
        lastErrorCode = -1;
    }

    private void initSdk(UCarConfig config) {
        applyCustomCarName();
        usbForwarder.reset();
        int ticket = guard.beginInit();
        initTimeout = () -> finishInit(ticket, false, -1);
        main.postDelayed(initTimeout, 15000);
        try {
            boolean posted = adapter.init(appCtx, config, new ICarInitCallback() {
                @Override public void onInitSuccess() {
                    main.post(() -> finishInit(ticket, true, 0));
                }
                @Override public void onInitFailed(int code) {
                    main.post(() -> finishInit(ticket, false, code));
                }
            });
            if (!posted) finishInit(ticket, false, -1);
        } catch (RuntimeException e) {
            log("init exception " + e);
            finishInit(ticket, false, -1);
        }
    }

    /**
     * 1.7 SDK 的车机名默认来自 assets/ccd.data（「测0试1车2机3」）。
     * {@code Device.setCustomDeviceInfo(vName, pName, shortName)} 在非空时会覆盖
     * {@code getVName/getPName/getShortName()}，供手机端 CarWith 展示与配对使用。
     * 必须在 {@code adapter.init()} 读取车机信息之前调用。
     */
    private void applyCustomCarName() {
        try {
            Class<?> deviceClass = Class.forName("com.share.connect.Device");
            deviceClass.getMethod("setCustomDeviceInfo", String.class, String.class, String.class)
                    .invoke(null, CUSTOM_CAR_NAME, CUSTOM_CAR_NAME, CUSTOM_CAR_NAME);
            log("✓ 车机名称已设置为 " + CUSTOM_CAR_NAME);
        } catch (Throwable t) {
            log("! 设置车机名称失败: " + t);
        }
    }

    private void finishInit(int ticket, boolean success, int code) {
        if (!guard.finishInit(ticket)) return;
        main.removeCallbacks(initTimeout);
        if (!success && !sessionActive) {
            log("SDK init failed/timeout " + code);
            // A failed init has no running SDK to reconfigure. Only clean its own resources.
            if (guard.mayAdvertise(castStarted) && pendingDisconnect == null && !retryPending)
                releaseAdapter(false);
            notifyState(ST_FAILED, code);
            return;
        }
        sdkReady = sdkInitialized = true;
        log("SDK initialized");
        scheduleIdleQualityCheck();
        if (!guard.paused && !sessionActive) safe("doAdvertise", this::doAdvertise);
        scheduleAutoRefresh();
    }

    /**
     * 重播：先停旧广播，再启新广播。
     *
     * <p><b>必须先 {@code stopAdvertise()}</b> —— 对一条已经在广播中的链路重复调用
     * {@code startAdvertise()} 会被 SDK 直接忽略，广播帧内容不变，手机端因此不会重新发现
     * 车机、也就不会重新弹窗。只有「停-启」才是一次真正的重播。
     */
    private void reAdvertise() {
        if (!guard.mayAdvertise(sessionActive || castStarted) || unplugged || adapter == null) return;
        android.os.PowerManager pm = (android.os.PowerManager) appCtx.getSystemService(Context.POWER_SERVICE);
        if (pm != null && !pm.isInteractive()) {
            log("屏幕已熄灭，暂停重播（避免息屏期间持续 10003 重试）");
            try { adapter.stopAdvertise(); } catch (Throwable ignored) { }
            sessionActive = false;
            sessionEpoch.incrementAndGet();
            castStarted = false;
            castWindowProvider = null;
            return;
        }
        try {
            if (connectListener == null) connectListener = newConnectListener();
            adapter.registerCarConnectListener(connectListener);
            adapter.registerPhoneDataListener(phoneDataListener);
        } catch (Throwable t) {
            log("reAdvertise 重新注册异常: " + t);
        }
        try { adapter.stopAdvertise(); } catch (Throwable t) { log("stopAdvertise(重播前) 异常: " + t); }
        sdkReady = true;
        castStarted = false;
        castWindowProvider = null;
        lastPinCode = null;
        sessionActive = false;
        sessionEpoch.incrementAndGet();
        doAdvertise();
        scheduleIdleQualityCheck();
        // 重播之后回到「等待手机」—— 让界面上的失败提示 / 旧配对码及时收回去。
        notifyState(ST_DISCONNECTED, -1);
    }

    /**
     * 用户主动「刷新配对码」：立刻重播一次，不必等看门狗的 30 秒周期。
     *
     * <p>与自动刷新走同一条路径，重播后看门狗重新计时。
     */
    public void refreshPairing() {
        if (sessionActive || guard.ending || guard.initializing() || guard.negotiating) return;
        guard.paused = false;
        guard.negotiating = false;
        unplugged = false;
        cancelReAdvertise();
        refreshGate.resetBudget();
        log("=== 手动刷新配对码 ===");
        if (!sdkReady || adapter == null) {
            log("刷新失败：SDK 尚未就绪");
            return;
        }
        reAdvertise();
        scheduleAutoRefresh();
    }

    public void stop() {
        cancelPendingModeRestart();
        recordEnd("停止服务", false);
        guard.invalidate();
        clearSession();
        if (initTimeout != null) main.removeCallbacks(initTimeout);
        log("=== 停止 ===");
        if (adapter != null) {
            detectionEnabled = false;
            try { adapter.enableUsbDeviceDetection(false); } catch (Throwable t) { log("disableUsb 异常: " + t); }
            try { adapter.pauseCast(); } catch (Throwable t) { log("pauseCast 异常: " + t); }
            try { adapter.disconnect(); } catch (Throwable t) { log("disconnect 异常: " + t); }
            try { adapter.stopAdvertise(); } catch (Throwable t) { log("stopAdvertise 异常: " + t); }
            try {
                adapter.unregisterCarConnectListener(connectListener);
                adapter.unregisterPhoneDataListener(phoneDataListener);
            } catch (Throwable ignored) { }
        }
        connectListener = null;
        cancelReAdvertise();
        cancelAutoRefresh();
        sdkReady = false;
        // 保留 sdkInitialized —— init() 进程一次性，重启只走 reAdvertise()。
    }

    /** Explicit user exit. Resume only on refresh or a fresh physical attachment. */
    public void disconnectSession() {
        recordEnd("车机主动断开", false);
        pauseDiscovery();
        clearSession();
        if (adapter != null) {
            safe("pause", () -> adapter.pauseCast());
            safe("disconnect", () -> adapter.disconnect());
        }
    }

    // ==================================================================
    // 广播 / 投屏 / 触控
    // ==================================================================

    private void doAdvertise() {
        if (adapter == null) return;
        // Recheck at the SDK boundary, including init callbacks and delayed refreshes.
        if ((unplugged && !ENABLE_WIRELESS) || !guard.mayAdvertise(sessionActive || castStarted)) {
            traceUsb("skip scan: link busy or suspended");
            return;
        }
        if (!listener.usbScanAllowed()) {
            traceUsb("defer scan until authorized phone is present");
            return;
        }
        mix = option("mixPrompts");
        try {
            adapter.enableUsbDeviceDetection(true);
            detectionEnabled = true;
            forwardUsbIfReady();
            refreshGate.sent(now());
            log("✓ enableUsbDeviceDetection(true) 已开启（USB 检测就绪）");
        } catch (Throwable t) {
            log("enableUsbDeviceDetection 异常: " + t);
        }
        if (ENABLE_WIRELESS) {
            boolean ok = adapter.startAdvertise();
            log((ok ? "✓ " : "✗ ") + "startAdvertise() = " + ok);
        } else {
            log("已屏蔽无线广播（ENABLE_WIRELESS=false），仅使用 USB 有线通道");
        }
        tryStartCast();
    }

    /** Start or restart the single 1.7 SurfaceProvider output. */
    private void tryStartCast() { tryStartCast(false); }

    private void tryStartCast(boolean automatic) {
        if (!sdkReady || !sessionActive || isEnding() || castStarted || adapter == null) return;
        if (videoStop.pending() && !videoLinkStable()) return;
        startSdkWindowCast(automatic);
    }

    private void startSdkWindowCast(boolean automatic) {
        Object output = windowProvider;
        if (output == null || windowWidth <= 0 || windowHeight <= 0) return;
        if (chosenMode == ProjectionMode.MIRROR_BIT) {
            log("Mirror start epoch=" + getSessionEpoch() + " output=SurfaceProvider"
                    + " size=" + windowWidth + "x" + windowHeight);
        }
        videoStop.localAttempt();
        final String size = windowWidth + "x" + windowHeight;
        final int ticket = ++castGeneration;
        final long epoch = getSessionEpoch();
        frameReady = false;
        boolean ok;
        try {
            log("Video bind epoch=" + epoch + " cast=" + ticket + " mode=" + chosenMode
                    + " output=SurfaceProvider"
                    + " target=" + System.identityHashCode(output) + " size=" + size
                    + " video=" + videoW + "x" + videoH + " recovery=" + automatic);
            IAppSurfaceStateListener ready = new IAppSurfaceStateListener() {
                @Override public void onSurfaceReady() {
                    main.post(() -> {
                        if (ticket == castGeneration && epoch == getSessionEpoch()
                                && castWindowProvider == output && castStarted) {
                            frameReady = true;
                            log("SDK onSurfaceReady " + size);
                            resumeDisplayAppAfterSurfaceReady(epoch, ticket);
                        }
                    });
                }
            };
            ok = startWindowCast(output, windowWidth, windowHeight, ready);
        } catch (ReflectiveOperationException | RuntimeException failure) {
            log("startCast failed on SurfaceProvider: " + failure
                    + (failure.getCause() == null ? "" : " cause=" + failure.getCause()));
            ok = false;
        }
        if (ticket != castGeneration || epoch != getSessionEpoch() || !sessionActive) return;
        castStarted = ok;
        castWindowProvider = ok ? output : null;
        log((ok ? "✓ " : "✗ ") + "startCast(" + size + ") = " + ok + " output=SurfaceProvider");
        if (ok) {
            stats.outputStarted(epoch, now(), automatic);
            if (!automatic && isMirrorOutput()) requestMirror(epoch);
            main.post(() -> {
                if (ticket == castGeneration && epoch == getSessionEpoch() && castStarted) {
                    stats.castReady(now());
                    listener.onCastStarted();
                }
            });
        }
    }

    /**
     * 把车机上的触控事件回传给手机（ICCOA 的 UIBC 通道）。
     *
     * <p>参数语义取自 SDK 自身：{@code UCarAdapter#sendTouchEvent(int action, int count,
     * int[] trackID, int[] x, int[] y)}，三个数组长度必须都等于 {@code count}；
     * 坐标是<b>车机显示区（{@code setVideoDisplayWidth/Height} 声明的那块）</b>的像素，
     * SDK 内部再按比例换算回手机的 source 坐标系。
     *
     * @return false 表示通道尚未就绪（加密未完成 / 未连接），调用方可以忽略
     */
    public boolean sendTouchEvent(int action, int count, int[] trackIds, int[] xs, int[] ys) {
        if (adapter == null || count <= 0) return false;
        if (trackIds == null || xs == null || ys == null) return false;
        if (trackIds.length != count || xs.length != count || ys.length != count) {
            log("sendTouchEvent 参数长度不一致，丢弃");
            return false;
        }
        try {
            boolean sent = adapter.sendTouchEvent(action, count, trackIds, xs, ys);
            if (action == android.view.MotionEvent.ACTION_DOWN && fusion.getState().getValue().getEnabled()) {
                if (sent) fusionTouchSent++; else fusionTouchFailed++;
                if (fusionTouchSent + fusionTouchFailed == 1 || !sent)
                    log("Fusion epoch=" + getSessionEpoch() + " touchDown sent=" + sent);
            }
            return sent;
        } catch (Throwable t) {
            log("sendTouchEvent 异常: " + t);
            return false;
        }
    }

    // ==================================================================
    // SDK 回调
    // ==================================================================

    private volatile ICarConnectListener connectListener;

    private Runnable pendingDisconnect;

    private void cancelPendingDisconnect() {
        if (pendingDisconnect != null) main.removeCallbacks(pendingDisconnect);
        pendingDisconnect = null;
    }

    private boolean trackedUsbPresent() {
        if (unplugged || usbId() < 0) return false;
        try {
            android.hardware.usb.UsbManager usb = (android.hardware.usb.UsbManager)
                    appCtx.getSystemService(Context.USB_SERVICE);
            for (android.hardware.usb.UsbDevice device : usb.getDeviceList().values()) {
                if (trackedUsb.equals(UsbPhone.Companion.identify(device))) return true;
            }
        } catch (RuntimeException ignored) {
            traceUsb("could not confirm tracked device");
        }
        return false;
    }

    // One bounded wait for an isolated SDK signal. Never restart or write to USB here.
    private void confirmDisconnect(String id, int parameter) {
        if (pendingDisconnect != null) return;
        long epoch = getSessionEpoch();
        traceUsb("isolated disconnect, awaiting confirmation");
        pendingDisconnect = new Runnable() {
            @Override public void run() {
                if (this != pendingDisconnect) return;
                cancelPendingDisconnect();
                if (epoch == getSessionEpoch() && sessionActive && !guard.paused)
                    handleState(id, ST_DISCONNECTED, parameter, true);
            }
        };
        main.postDelayed(pendingDisconnect, LinkGuard.CONFIRM_MS);
    }

    private void handleState(String id, int state, int parameter) {
        handleState(id, state, parameter, false);
    }

    private void handleState(String id, int state, int parameter, boolean confirmed) {
        log("state=" + stateName(state) + " param=" + parameter + " epoch=" + getSessionEpoch());
        if (guard.paused || guard.foreign(id)) {
            log("Ignored callback from paused or different session");
            return;
        }
        switch (state) {
            case ST_WFD_STOPPED:
                if (!sessionActive) return;
                if (!videoStop.begin(getSessionEpoch(), now())) {
                    if (!castStarted) return;
                    // A local retry started output, but the SDK stopped it again.
                    castStarted = false;
                    frameReady = false;
                    castWindowProvider = null;
                    ++castGeneration;
                    return;
                }
                String beforeStop = "WFD_STOPPED(5) " + snapshot();
                stats.stopping(beforeStop);
                log(beforeStop);
                castStarted = false;
                frameReady = false;
                castWindowProvider = null;
                ++castGeneration;
                if (pendingDisconnect != null) {
                    // A real DISCONNECTED callback preceded this channel stop.
                    pendingDisconnect.run();
                    return;
                }
                scheduleVideoReview();
                break;
            case ST_CONNECTED:
            case ST_WFD_READY:
                if (pendingDisconnect != null) {
                    traceUsb("SDK returned before confirmation");
                    cancelPendingDisconnect();
                    if (state == ST_WFD_READY) {
                        castStarted = false;
                        castWindowProvider = null;
                        ++castGeneration;
                    }
                }
                if (state == ST_WFD_READY) videoRestored(true);
                main.removeCallbacks(negotiationTimeout);
                linkChanged();
                refreshGate.resetBudget();
                refreshGate.clearProgress();
                awaitingAccessory = false;
                guard.connected(id);
                if (!videoStop.pending()) {
                    unplugged = false;
                    stats.connected(now());
                }
                navigationStats.connected(getSessionEpoch(), id, now());
                if (!sessionActive) {
                    traceNavigation("connected");
                    main.postDelayed(heartbeat, 5000);
                }
                sessionActive = true;
                if (negotiationEpoch == getSessionEpoch() && adapter != null) {
                    mirrorPhone = isMirrorOutput() ? id : null;
                    fusion.connect(getSessionEpoch(), chosenMode, id, adapter);
                    if (castStarted && isMirrorOutput()) requestMirror(getSessionEpoch());
                }
                if (audioEpoch != getSessionEpoch()) {
                    audioEpoch = getSessionEpoch();
                    CastTrace.start(appCtx);
                    CastTrace.audio(appCtx, audioEpoch, "connected");
                    recovery = new AudioRecovery();
                    mix = option("mixPrompts");
                    main.removeCallbacks(audioTick);
                    main.postDelayed(audioTick, 1000);
                    log("audio mix=" + mix + " recover=" + option("recoverFocus") + " resume=" + option("resumeCalls"));
                }
                holdSession();
                wirelessFailStreak = ReconnectBackoff.resetStreak();
                lastErrorCode = -1;
                cancelReAdvertise();
                cancelAutoRefresh();
                if (state == ST_WFD_READY) {
                    long readyEpoch = getSessionEpoch();
                    main.post(() -> {
                        if (getSessionEpoch() == readyEpoch) tryStartCast();
                    });
                }
                break;
            case ST_FAILED:
            case ST_DISCONNECTED:
                if (state == ST_FAILED && sessionActive) return;
                boolean manual = state == ST_DISCONNECTED && parameter == LinkGuard.USER_DISCONNECT;
                if (!confirmed && !videoStop.pending() && state == ST_DISCONNECTED && !ENABLE_WIRELESS
                        && guard.canConfirmDisconnect(sessionActive, parameter) && trackedUsbPresent()) {
                    confirmDisconnect(id, parameter);
                    return;
                }
                if (state == ST_DISCONNECTED) videoStop.finish(false);
                recordEnd(stateName(state) + " param=" + parameter, !manual && !unplugged);
                if (manual) pauseDiscovery();
                lastErrorCode = state == ST_FAILED ? parameter : -1;
                if (state == ST_FAILED) wirelessFailStreak =
                        ReconnectBackoff.streakAfterFailure(wirelessFailStreak, parameter);
                clearSession();
                scheduleReAdvertise(state == ST_FAILED ? UsbRefreshGate.Trigger.FAILED
                        : UsbRefreshGate.Trigger.DISCONNECTED);
                scheduleIdleQualityCheck();
                if (!guard.paused) scheduleAutoRefresh();
                break;
            default:
                break;
        }
        notifyState(state, parameter);
    }

    // Bind against the runtime interface: 1.7 adds a boolean to onPinCode and MIRROR_WINDOW_CAST.
    private ICarConnectListener newConnectListener() {
        final ConnectionCallbacks callbacks = new ConnectionCallbacks();
        return (ICarConnectListener) java.lang.reflect.Proxy.newProxyInstance(
                ICarConnectListener.class.getClassLoader(), new Class<?>[]{ICarConnectListener.class},
                (source, method, args) -> {
                    switch (method.getName()) {
                        case "equals": return source == args[0];
                        case "hashCode": return System.identityHashCode(source);
                        case "toString": return "MiAutoConnectListener";
                        case "onConnectStateChanged":
                            callbacks.onConnectStateChanged(source, (String) args[0],
                                    (Integer) args[1], (Integer) args[2]);
                            return null;
                        case "onConnectingProgress":
                            callbacks.onConnectingProgress(source, (String) args[0], (Integer) args[1]);
                            return null;
                        case "onPinCode":
                            callbacks.onPinCode(source, (String) args[0], (String) args[1],
                                    args.length >= 3 && Boolean.TRUE.equals(args[2]));
                            return null;
                        case "onReconfigureWifiInfo":
                            callbacks.onReconfigureWifiInfo((WifiOwnerConfig) args[0]);
                            return null;
                        case "onRethinkBluetoothConnect":
                            callbacks.onRethinkBluetoothConnect(Boolean.TRUE.equals(args[0]));
                            return null;
                        case "onSelectWorkMode":
                            return callbacks.onSelectWorkMode(source, (String) args[0],
                                    (UCarCommon.WorkMode) args[1]);
                        default:
                            log("SDK connect callback " + method.getName());
                            return null;
                    }
                });
    }

    private final class ConnectionCallbacks {
        public void onPinCode(Object source, String pinCode, String carDeviceName, boolean mustShow) {
            main.post(() -> {
                if (source != connectListener || sessionActive || guard.paused || unplugged) return;
                if (!guard.negotiating || !java.util.Objects.equals(lastPinCode, pinCode)) pairing();
                lastPinCode = pinCode;
                log("onPinCode mustShow=" + mustShow);
                listener.onPinCode(pinCode, carDeviceName);
            });
        }

        public void onConnectStateChanged(Object source, String deviceID, int state, int parameter) {
            main.post(() -> {
                if (source == connectListener) handleState(deviceID, state, parameter);
            });
        }

        public void onConnectingProgress(Object source, String phoneId, int progress) {
            main.post(() -> {
                if (source == connectListener && !sessionActive && !guard.paused && !unplugged
                        && refreshGate.advanced(progress)) pairing();
            });
        }

        public void onReconfigureWifiInfo(WifiOwnerConfig config) {
            log("onReconfigureWifiInfo ssid=" + (config == null ? "?" : config.getSsid()));
        }

        public void onRethinkBluetoothConnect(boolean rethink) {
            log("onRethinkBluetoothConnect=" + rethink);
        }

        public UCarCommon.WorkMode onSelectWorkMode(Object source, String deviceID, UCarCommon.WorkMode supported) {
            if (source != connectListener) return UCarCommon.WorkMode.NONE;
            long epoch = getSessionEpoch();
            ProjectionMode mode = configuredMode;
            int common = 0;
            if (supported != null) {
                common |= supported.toInt() & ProjectionMode.MIRROR_BIT;
                common |= supported.toInt() & ProjectionMode.MULTI_SCREEN_BIT;
                common |= supported.toInt() & ProjectionMode.SIMPLE_LAUNCHER_BIT;
                if (supported.isSupportNormalCast()) common |= ProjectionMode.NORMAL;
                if (supported.isSupportAppFullScreenCast()) common |= ProjectionMode.FULL_APP;
                if (supported.isSupportAppWindowCast()) common |= ProjectionMode.WINDOW_APP;
            }
            // The SDK may already have intersected the handset capabilities.
            rawModes = supported == null ? "null" : "0x" + Integer.toHexString(supported.toInt())
                    + " · " + ProjectionMode.Companion.describe(common);
            common &= mode.getAdvertised();
            int selection = mode.choose(common);
            commonModes = common;
            mirrorPhone = null;
            simpleLauncherActive = false;
            displayDetails = "";
            chosenMode = selection;
            negotiationEpoch = epoch;
            log("onSelectWorkMode epoch=" + negotiationEpoch + " request=" + mode
                    + " raw=" + rawModes + " advertised=" + mode.getAdvertised() + " common=" + common
                    + " chosen=" + ProjectionMode.Companion.describe(selection)
                    + (selection == ProjectionMode.NORMAL && mode != ProjectionMode.CLASSIC
                        ? " fallback=preferred_mode_unavailable" : ""));
            switch (selection) {
                case ProjectionMode.MIRROR_BIT:
                    try {
                        return (UCarCommon.WorkMode) UCarCommon.WorkMode.class
                                .getField("MIRROR_WINDOW_CAST").get(null);
                    } catch (ReflectiveOperationException | RuntimeException missing) {
                        try {
                            return (UCarCommon.WorkMode) UCarCommon.WorkMode.class
                                    .getMethod("fromInt", int.class).invoke(null, ProjectionMode.MIRROR_BIT);
                        } catch (ReflectiveOperationException | RuntimeException unavailable) {
                            chosenMode = 0;
                            log("Mirror API unavailable");
                            return UCarCommon.WorkMode.NONE;
                        }
                    }
                case ProjectionMode.NORMAL: return UCarCommon.WorkMode.NORMAL_CAST;
                case ProjectionMode.FULL_APP: return UCarCommon.WorkMode.APP_FULLSCREEN_CAST;
                case ProjectionMode.WINDOW_APP: return UCarCommon.WorkMode.APP_WINDOW_CAST;
                default: return UCarCommon.WorkMode.NONE;
            }
        }
    }

    private AudioRecovery recovery = new AudioRecovery();
    private volatile boolean mix = true;
    private long audioEpoch = -1;

    private boolean option(String key) {
        return appCtx.getSharedPreferences("settings", Context.MODE_PRIVATE).getBoolean(key, true);
    }

    private void audioEvent(String phone, Runnable action) {
        long epoch = getSessionEpoch();
        main.post(() -> {
            if (sessionActive && !isEnding() && epoch == audioEpoch && epoch == getSessionEpoch()
                    && !guard.foreign(phone)) action.run();
        });
    }

    private final Runnable audioTick = new Runnable() {
        @Override public void run() {
            if (!sessionActive || audioEpoch != getSessionEpoch() || isEnding()) return;
            android.media.AudioManager am = (android.media.AudioManager) appCtx.getSystemService(Context.AUDIO_SERVICE);
            boolean idle = am != null && am.getMode() == android.media.AudioManager.MODE_NORMAL;
            if (idle && adapter != null) {
                if (recovery.takeResume(now())) {
                    boolean enabled = option("resumeCalls");
                    boolean sent = enabled && sendMediaKey(UCarCommon.KeyCodeType.KEY_CODE_MEDIA_PLAY);
                    log("audio post-call enabled=" + enabled + " PLAY=" + sent);
                }
                if (option("recoverFocus") && recovery.takeRearm(now())) {
                    try {
                        adapter.allowGainAudioFocus();
                        log("audio rearm " + recovery);
                    } catch (Throwable error) {
                        log("audio rearm failed " + error);
                    }
                }
            }
            main.postDelayed(this, 1000);
        }
    };

    private final class PhoneCallbacks implements IPhoneDataListener {
        @Override
        public void onNavigationInfoReceived(String phoneId, UCarCommon.NavigationInfo info) {
            long session = getSessionEpoch();
            Boolean navigating;
            try {
                navigating = info == null ? null : info.isNavigating();
            } catch (RuntimeException | LinkageError unavailable) {
                navigating = null;
            }
            final Boolean value = navigating;
            main.post(() -> {
                if (!sessionActive || session != getSessionEpoch() || guard.foreign(phoneId)) return;
                if (navigationStats.sample(session, value, now(), IccoaManager::navigationTime))
                    traceNavigation(value == null ? "empty" : "isNavigating=" + value);
            });
            listener.onNavigation(info);
        }

        @Override
        public void onMusicInfoReceived(String phoneId, UCarCommon.MusicInfo info) {
            Boolean value = info == null ? null : info.isPlaying();
            audioEvent(phoneId, () -> {
                String next = value == null ? "未知" : value.toString();
                if (!next.equals(playing)) {
                    audioTrace("phonePlayback next=" + next + " " + recovery);
                    log("phone playback " + playing + " -> " + next + " focus=" + audioFocus
                            + " epoch=" + getSessionEpoch() + " " + recovery);
                }
                playing = next;
                recovery.music(value, now());
            });
            listener.onMusic(info);
        }
        @Override public void onCallInfoReceived(String phoneId, UCarCommon.CallInfo info) {
            if (info == null) return;
            UCarCommon.CallState state = info.getCallState();
            if (state == null || state == UCarCommon.CallState.UNKNOWN_STATE) return;
            int source = info.isIPCall() ? AudioRecovery.IP : AudioRecovery.MODEM;
            audioEvent(phoneId, () -> {
                recovery.call(source, true, state != UCarCommon.CallState.IDLE, now());
                log("audio call=" + state + " source=" + source + " " + recovery);
            });
        }
        @Override public void onPhoneStateInfoReceived(String phoneId, UCarCommon.PhoneStateInfo info) {
            if (info == null) return;
            boolean locked = info.isScreenLocked();
            audioEvent(phoneId, () -> {
                if (phoneLocked == null || phoneLocked != locked) {
                    phoneLocked = locked;
                    lockChanged = now();
                    traceUsb("phone lock callback");
                }
            });
        }
        @Override public void onPOIReceived(String phoneId, UCarCommon.POIAddress poi) { }
        @Override
        public void onAudioFocusChanged(UCarCommon.AudioType type, int focus) {
            audioEvent(null, () -> {
                if (type == UCarCommon.AudioType.STREAM_CAST_MUSIC && focus == -1) {
                    audioTrace("musicPermanentLoss mix=" + mix + " checkSdkTrace=true");
                }
                audioFocus = type + "/" + focus;
                audioTrace("sdkFocus type=" + type + " change=" + focus);
                if (type == UCarCommon.AudioType.STREAM_CAST_MUSIC) recovery.focus(focus, now());
                int source = type == UCarCommon.AudioType.STREAM_IP_CALL ? AudioRecovery.IP
                        : type == UCarCommon.AudioType.STREAM_MODEM_CALL ? AudioRecovery.MODEM
                        : type == UCarCommon.AudioType.STREAM_RING ? AudioRecovery.RING : 0;
                if (source != 0 && (focus == 1 || focus == 0 || focus == -5 || focus == -4))
                    recovery.call(source, false, focus == 1 || focus == 0, now());
            });
            log("onAudioFocusChanged type=" + type + " focus=" + focus);
        }

        @Override
        @SuppressWarnings("rawtypes")
        public void onAppListStateChanged(String phoneId, List list, UCarCommon.AppListState state) {
            long epoch = getSessionEpoch();
            main.post(() -> fusion.listChanged(epoch, phoneId));
        }

        @Override
        public void onAppStateChanged(String phoneId, int appId, boolean show,
                                      int width, int height, UCarCommon.AppState appState) {
            long epoch = getSessionEpoch();
            main.post(() -> fusion.changed(epoch, phoneId, appId, show, width, height, String.valueOf(appState), null));
        }

        @Override
        public UCarCommon.AudioAttributes getAudioAttributesByType(UCarCommon.AudioType type) {
            if (type == null) return null;
            final int usage;
            final int contentType;
            final int focusGain;
            final int streamType;
            final AudioFocusPolicy.Spec spec;
            if (type == UCarCommon.AudioType.STREAM_TTS) {
                spec = AudioFocusPolicy.tts();
            } else if (type == UCarCommon.AudioType.STREAM_CAST_MUSIC) {
                spec = AudioFocusPolicy.music();
            } else if (type == UCarCommon.AudioType.STREAM_AI_ASSISTANT) {
                spec = AudioFocusPolicy.assistant();
            } else if (type == UCarCommon.AudioType.STREAM_IP_CALL
                    || type == UCarCommon.AudioType.STREAM_MODEM_CALL) {
                spec = AudioFocusPolicy.call();
            } else if (type == UCarCommon.AudioType.STREAM_RING) {
                spec = AudioFocusPolicy.ring(mix);
            } else if (type == UCarCommon.AudioType.STREAM_NOTIFICATION) {
                spec = AudioFocusPolicy.notification(mix);
            } else if (type == UCarCommon.AudioType.STREAM_SYSTEM) {
                spec = AudioFocusPolicy.system(mix);
            } else {
                return null;
            }
            usage = spec.usage;
            contentType = spec.contentType;
            focusGain = spec.focusGain;
            streamType = spec.streamType;
            final android.media.AudioAttributes attrs = new android.media.AudioAttributes.Builder()
                    .setUsage(usage)
                    .setContentType(contentType)
                    .build();
            try {
                android.media.AudioAttributes focusAttrs = attrs;
                Class<android.media.AudioAttributes> attr = android.media.AudioAttributes.class;
                UCarCommon.AudioAttributes built = UCarCommon.AudioAttributes.class
                        .getConstructor(attr, attr, int.class, int.class,
                                boolean.class, boolean.class)
                        .newInstance(attrs, focusAttrs, focusGain, streamType,
                                usage == android.media.AudioAttributes.USAGE_VOICE_COMMUNICATION,
                                type == UCarCommon.AudioType.STREAM_AI_ASSISTANT);
                log("getAudioAttributesByType " + type + " -> usage=" + usage + " focusUsage=" + focusAttrs.getUsage() + " focusContent=" + focusAttrs.getContentType() + " focusGain=" + focusGain + " stream=" + streamType);
                return built;
            } catch (Throwable t) {
                log("getAudioAttributesByType 反射构造失败: " + t);
                return null;
            }
        }
    };

    private final PhoneCallbacks callbacks = new PhoneCallbacks();

    private void handleAppStateChanged(Object[] args) {
        long epoch = getSessionEpoch();
        final String phoneId = (String) args[0];
        final int appId = (Integer) args[1];
        final boolean show = (Boolean) args[2];
        final int width = (Integer) args[3];
        final int height = (Integer) args[4];
        final Object state = args[5];
        final Object display = args[6];
        final boolean allowedSwitch = args.length >= 8 && Boolean.TRUE.equals(args[7]);
        final String displayName = display instanceof Enum
                ? ((Enum<?>) display).name() : String.valueOf(display);
        final String detail = displayName + " · " + width + "×" + height
                + " · " + state + " · show=" + show;
        log("DisplayMode epoch=" + epoch + " app=" + appId + " " + detail + " switch=" + allowedSwitch);
        main.post(() -> {
            if (epoch != getSessionEpoch()) return;
            String stateName = state instanceof Enum ? ((Enum<?>) state).name() : String.valueOf(state);
            boolean active = show && !"STOPPED".equals(stateName) && !"DESTROYED".equals(stateName);
            if (sessionActive) displayDetails = detail;
            displayAppId = DisplayResumePolicy.currentAppAfter(displayAppId, appId, active);
            if (active) {
                displayPhoneId = phoneId;
                if (DisplayResumePolicy.rememberApp(appId)) {
                    lastDisplayPhoneId = phoneId;
                    lastDisplayAppId = appId;
                }
            }
            if (displayListener != null) {
                displayListener.onDisplayState(epoch, phoneId, appId, show, width, height,
                        stateName, displayName, allowedSwitch);
            }
            if (chosenMode == ProjectionMode.FULL_APP || chosenMode == ProjectionMode.WINDOW_APP) {
                fusion.changed(epoch, phoneId, appId, show, width, height,
                        stateName, displayName);
            }
            if (active && displayLaunchWaiting && appId == displayLaunchAppId) {
                displayLaunchWaiting = false;
                displayLaunchAppId = -1;
                main.removeCallbacks(displayLaunchTimeout);
            }
            if (active && displayResumePending && appId != displayResumeAppId) {
                log("Display resume replaced by app=" + appId);
                clearDisplayResume();
            } else if (!show && displayResumePending && appId == displayResumeAppId) {
                if (DisplayResumePolicy.keepPendingOnAppStop(
                        projectionBackgrounded, true, displayResumeAppId, appId)) {
                    log("Display resume kept after background stop=" + appId);
                } else {
                    log("Display resume cancelled by app stop=" + appId);
                    clearDisplayResume();
                }
            }
        });
    }

    // Bind against the actual runtime interface. The compile-only jar declares the 1.5 callbacks.
    private final IPhoneDataListener phoneDataListener =
            (IPhoneDataListener) java.lang.reflect.Proxy.newProxyInstance(
                    IPhoneDataListener.class.getClassLoader(), new Class<?>[]{IPhoneDataListener.class},
                    (proxy, method, args) -> {
                        switch (method.getName()) {
                            case "equals": return proxy == args[0];
                            case "hashCode": return System.identityHashCode(proxy);
                            case "toString": return "MiAutoPhoneListener";
                            case "getAudioAttributesByType":
                                return callbacks.getAudioAttributesByType((UCarCommon.AudioType) args[0]);
                            case "onAppListStateChanged":
                                callbacks.onAppListStateChanged((String) args[0], (List) args[1],
                                        (UCarCommon.AppListState) args[2]);
                                return null;
                            case "onAudioFocusChanged":
                                callbacks.onAudioFocusChanged((UCarCommon.AudioType) args[0], (Integer) args[1]);
                                return null;
                            case "onCallInfoReceived":
                                callbacks.onCallInfoReceived((String) args[0], (UCarCommon.CallInfo) args[1]);
                                return null;
                            case "onMusicInfoReceived":
                                callbacks.onMusicInfoReceived((String) args[0], (UCarCommon.MusicInfo) args[1]);
                                return null;
                            case "onNavigationInfoReceived":
                                callbacks.onNavigationInfoReceived((String) args[0],
                                        (UCarCommon.NavigationInfo) args[1]);
                                return null;
                            case "onNotificationAdded":
                            case "onNotificationRemoved":
                                log("SDK " + method.getName());
                                return null;
                            case "onPOIReceived":
                                callbacks.onPOIReceived((String) args[0], (UCarCommon.POIAddress) args[1]);
                                return null;
                            case "onPhoneStateInfoReceived":
                                callbacks.onPhoneStateInfoReceived((String) args[0],
                                        (UCarCommon.PhoneStateInfo) args[1]);
                                return null;
                            case "onAppStateChanged":
                                handleAppStateChanged(args);
                                return null;
                            default:
                                log("SDK phone callback " + method.getName());
                                return null;
                        }
                    });

    private void audioTrace(String event) {
        if (event.startsWith("phonePlayback") || event.startsWith("sdkFocus"))
            CastTrace.audio(appCtx, getSessionEpoch(), event.split(" ")[0]);
        log("AudioTrace t=" + android.os.SystemClock.elapsedRealtime()
                + " epoch=" + getSessionEpoch() + " " + event
                + " playing=" + playing + " focus=" + audioFocus);
    }

    /** Home/Back buttons on the floating projection window. Does not touch audio focus. */
    public boolean sendWindowKey(UCarCommon.KeyCodeType keyCode) {
        final UCarAdapter current = adapter;
        if (current == null || keyCode == null) return false;
        try {
            boolean down = current.sendKeyEvent(
                    UCarCommon.KeyEventActionType.KEY_EVENT_ACTION_DOWN, keyCode, 0);
            main.post(() -> {
                try {
                    current.sendKeyEvent(
                            UCarCommon.KeyEventActionType.KEY_EVENT_ACTION_UP, keyCode, 0);
                } catch (Throwable t) {
                    log("sendWindowKey up failed: " + t);
                }
            });
            log("WindowKey " + keyCode + " down=" + down);
            return down;
        } catch (Throwable t) {
            log("sendWindowKey failed: " + t);
            return false;
        }
    }

    public boolean sendMediaKey(UCarCommon.KeyCodeType keyCode) {
        UCarAdapter a = adapter;
        if (a == null || keyCode == null) return false;
        audioTrace("appKey attempt=" + keyCode);
        if (keyCode == UCarCommon.KeyCodeType.KEY_CODE_MEDIA_PAUSE) CastTrace.pauseRequested();
        if (keyCode == UCarCommon.KeyCodeType.KEY_CODE_MEDIA_PAUSE)
            audioEvent(null, () -> {
                recovery.music(false, now());
                recovery.cancel();
                log("audio app pause requested, cancel resume");
            });
        try {
            boolean down = a.sendKeyEvent(UCarCommon.KeyEventActionType.KEY_EVENT_ACTION_DOWN, keyCode, 0);
            boolean up = a.sendKeyEvent(UCarCommon.KeyEventActionType.KEY_EVENT_ACTION_UP, keyCode, 0);
            audioTrace("appKey result=" + keyCode + " down=" + down + " up=" + up);
            return down || up;
        } catch (Throwable t) {
            log("sendMediaKey 异常: " + t.getMessage());
            return false;
        }
    }

    private java.lang.reflect.Constructor<?> gpsInfoCtor;
    private boolean gpsCtorExact;
    private boolean gpsCtorFailed = false;

    /**
     * 将车机高精度 GPS 定位实时注入手机端 ICCOA CarLink（解决手机放在盖子里信号弱的问题）。
     * 1.7 使用 13 参数构造器（含精确速度/航向与精度），旧 SDK 回退 10 参数整型构造器。
     */
    public boolean sendGpsLocation(android.location.Location loc) {
        UCarAdapter a = adapter;
        if (a == null || !sessionActive || loc == null || gpsCtorFailed) return false;
        try {
            if (gpsInfoCtor == null) {
                try {
                    gpsInfoCtor = UCarCommon.GPSInfo.class.getConstructor(
                            double.class, double.class, double.class,
                            int.class, float.class, float.class, float.class,
                            int.class, int.class, long.class,
                            double.class, double.class, double.class);
                    gpsCtorExact = true;
                } catch (NoSuchMethodException older) {
                    gpsInfoCtor = UCarCommon.GPSInfo.class.getConstructor(
                            double.class, double.class, double.class,
                            int.class, int.class, int.class, int.class, int.class, int.class,
                            long.class);
                    gpsCtorExact = false;
                }
            }
            double alt = loc.hasAltitude() ? loc.getAltitude() : 0.0;
            double lat = loc.getLatitude();
            double lon = loc.getLongitude();
            long ts = loc.getTime() > 0 ? loc.getTime() : System.currentTimeMillis();
            UCarCommon.GPSInfo info;
            if (gpsCtorExact) {
                float speedKmh = loc.hasSpeed() ? Math.max(0f, loc.getSpeed()) * 3.6f : 0f;
                float heading = loc.hasBearing() ? loc.getBearing() : 0f;
                info = (UCarCommon.GPSInfo) gpsInfoCtor.newInstance(
                        alt, lat, lon,
                        1,     // antennaState: 1 = normal
                        1f,    // exactPDop
                        speedKmh,
                        heading,
                        12,    // satsUsed
                        16,    // satsVisible
                        ts,
                        loc.hasAccuracy() ? (double) loc.getAccuracy() : 0.0,
                        0.0,
                        0.0);
            } else {
                int speedKmh = loc.hasSpeed() ? Math.round(Math.max(0f, loc.getSpeed()) * 3.6f) : 0;
                int heading = loc.hasBearing() ? Math.round(loc.getBearing()) : 0;
                info = (UCarCommon.GPSInfo) gpsInfoCtor.newInstance(
                        alt, lat, lon,
                        1,   // antennaState: 1 = normal
                        1,   // pDop
                        speedKmh,
                        heading,
                        12,  // satsUsed
                        16,  // satsVisible
                        ts);
            }
            return a.sendGPSInfo(info);
        } catch (Throwable t) {
            gpsCtorFailed = true;
            log("sendGpsLocation 异常（已停用）: " + t);
            return false;
        }
    }

    /**
     * 通知手机端 ICCOA CarLink 切换日间/夜间模式（跟随哪吒车机主题广播）。
     * 真实 icar-sdk.dex 签名：UCarAdapter.notifySwitchDayOrNight(UCarCommon.DayNightMode)
     */
    public boolean notifyDayNightMode(boolean isNight) {
        UCarAdapter a = adapter;
        if (a == null || !sessionActive) return false;
        try {
            Class<?> enumCls = Class.forName("com.ucar.vehiclesdk.UCarCommon$DayNightMode");
            Object mode = java.lang.Enum.valueOf((Class<? extends Enum>) enumCls, isNight ? "NIGHT_MODE" : "DAY_MODE");
            java.lang.reflect.Method m = a.getClass().getMethod("notifySwitchDayOrNight", enumCls);
            Object res = m.invoke(a, mode);
            boolean ok = Boolean.TRUE.equals(res);
            log("notifyDayNightMode(" + (isNight ? "NIGHT" : "DAY") + ") = " + ok);
            return ok;
        } catch (Throwable t) {
            log("notifyDayNightMode 异常: " + t);
            return false;
        }
    }

    // ==================================================================
    // 配置构造（SDK 硬校验，越界即抛）
    // ==================================================================

    private UCarConfig buildConfig() {
        byte[] carId = generateCarId();
        if (carId == null || carId.length != 6) {
            carId = new byte[6];
            new Random().nextBytes(carId);
            log("! carId 长度异常，强制随机 6 字节");
        }
        android.util.DisplayMetrics dm = appCtx.getResources().getDisplayMetrics();
        int densityDpi = dm.densityDpi;
        int dpi = quality.getDpi();
        int physical = DeviceDisplay.physicalDpi(appCtx);
        int[] panel = DeviceDisplay.realSizePx(appCtx);
        int panelW = panel[0] > 0 ? panel[0] : dm.widthPixels;
        int panelH = panel[1] > 0 ? panel[1] : dm.heightPixels;
        int realDpi = ProjectionDensity.resolve(panelW, panelH, densityDpi, physical, dpi);
        reportedRealDpi = realDpi;
        log("DPI logical=" + dpi + " physical=" + physical + " realDpi=" + realDpi
                + " panel=" + panelW + "x" + panelH);
        int fps = quality.getFps();
        int sw = Math.max(1, screenW), sh = Math.max(1, screenH);
        int vw = Math.max(1, videoW), vh = Math.max(1, videoH);

        configuredMode = savedMode();
        rawModes = "等待协商";
        commonModes = -1;
        chosenMode = 0;
        negotiationEpoch = -1;
        int advertised = configuredMode.getAdvertised();
        log("WorkMode init=" + configuredMode + " advertised=" + advertised);
        UCarCommon.WorkMode workMode = new UCarCommon.WorkMode.Builder()
                .setSupportNormalCast(true)
                .setSupportAppFullScreenCast((advertised & ProjectionMode.FULL_APP) != 0)
                .setSupportAppWindowCast((advertised & ProjectionMode.WINDOW_APP) != 0)
                .build();

        log("通道声明：P2P=" + ENABLE_WIRELESS + " SoftAP=" + (ENABLE_WIRELESS && SUPPORT_SOFT_AP)
                + (SUPPORT_SOFT_AP ? "" : "（侧载 APK 拿不到热点权限，见 SUPPORT_SOFT_AP 注释）"));

        try {
            workMode = (UCarCommon.WorkMode) UCarCommon.WorkMode.class
                    .getMethod("fromInt", int.class).invoke(null, advertised);
        } catch (ReflectiveOperationException error) {
            throw new IllegalStateException("WorkMode API mismatch", error);
        }
        UCarConfig.Builder builder = new UCarConfig.Builder();
        if (configuredMode == ProjectionMode.WINDOW || configuredMode == ProjectionMode.MIRROR) {
            try {
                // 1.7 validates 7:16..10:16 and multiples of 8 for the fusion/mirror window.
                UCarConfig.Builder.class.getMethod("setSmallWindowDisplayWidth", int.class)
                        .invoke(builder, SMALL_WINDOW_DISPLAY_WIDTH);
                UCarConfig.Builder.class.getMethod("setSmallWindowDisplayHeight", int.class)
                        .invoke(builder, SMALL_WINDOW_DISPLAY_HEIGHT);
            } catch (ReflectiveOperationException error) {
                log("Small window size unavailable: " + error);
            }
        }
        return builder
                .setCarBrMac(carId)                  // 必须恰好 6 字节
                .setDpi(dpi)                         // 120..640
                .setRealDpi(realDpi)                 // 120..640
                .setFps(fps)                         // 15..60
                .setScreenWidth(sw)
                .setScreenHeight(sh)
                .setVideoDisplayWidth(vw)
                .setVideoDisplayHeight(vh)
                .setSupportP2P(ENABLE_WIRELESS)
                .setSupportSoftAP(ENABLE_WIRELESS && SUPPORT_SOFT_AP)
                .setSupportCamera(false)
                .setSupportHevc(quality.getHevc())
                .setSupportMic(true)
                .setUseCustomAudioRecord(false)
                .setSupportStereoRecord(false)
                .setSupportLowLatencyDecodingMode(false)
                .setSupportPOINav(false)
                .setCcdFilePath("ccd.data")
                .setSupportedWorkModes(workMode)
                .build();
    }

    private static int clamp(int v, int lo, int hi) {
        return v < lo ? lo : (v > hi ? hi : v);
    }

    /**
     * 车机身份（6 字节 BR MAC）。
     *
     * <p>Android 6 起非系统应用调用 {@code BluetoothAdapter.getAddress()} 只会拿到
     * {@code 02:00:00:00:00:00} —— 这是占位值不是真实地址。把它当身份发给 SDK，所有侧载车机
     * 就会共用同一个 id，手机端会把它当成「同一台车」而拒绝/复用错误的会话。
     * 因此占位值与全零一律作废，退回随机值；需要在多台车机上做区分时，可用
     * {@code car_id_prefs/car_id_override_mac} 显式指定真实地址。
     */
    private byte[] generateCarId() {
        SharedPreferences prefs = appCtx.getSharedPreferences("car_id_prefs", Context.MODE_PRIVATE);

        byte[] override = parseMac(prefs.getString("car_id_override_mac", null));
        if (override != null) return override;

        String saved = prefs.getString("car_id_key", "");
        if (saved != null && !saved.isEmpty()) {
            try {
                byte[] cached = Base64.decode(saved, Base64.NO_WRAP);
                if (cached != null && cached.length == 6 && !isPlaceholder(cached)) return cached;
                log("carId 缓存长度≠6 或为占位地址，作废重生成");
            } catch (Throwable t) {
                log("carId 缓存解码失败: " + t);
            }
        }
        byte[] raw = getBluetoothMac();
        if (raw == null || raw.length != 6 || isPlaceholder(raw)) {
            raw = new byte[6];
            new Random().nextBytes(raw);
            // 别把随机值撞成广播/组播地址。
            raw[0] = (byte) ((raw[0] & 0xFC) | 0x02);
        }
        prefs.edit().putString("car_id_key", Base64.encodeToString(raw, Base64.NO_WRAP)).apply();
        return raw;
    }

    @android.annotation.SuppressLint("MissingPermission")
    private byte[] getBluetoothMac() {
        try {
            android.bluetooth.BluetoothManager bm =
                    (android.bluetooth.BluetoothManager) appCtx.getSystemService(Context.BLUETOOTH_SERVICE);
            android.bluetooth.BluetoothAdapter a = (bm == null) ? null : bm.getAdapter();
            String mac = (a == null) ? null : a.getAddress();
            byte[] parsed = parseMac(mac);
            if (parsed != null) return parsed;
            log("读到的蓝牙地址不可用（占位/无权限）: " + mac);
        } catch (Throwable t) {
            log("读蓝牙 MAC 被拒（缺 BLUETOOTH_CONNECT？）: " + t);
        }
        return null;
    }

    /** 把 {@code AA:BB:CC:DD:EE:FF} 解析成 6 字节；占位地址与非法串一律返回 null。 */
    private byte[] parseMac(String mac) {
        if (mac == null) return null;
        String[] seg = mac.split(":");
        if (seg.length != 6) return null;
        byte[] out = new byte[6];
        try {
            for (int i = 0; i < 6; i++) out[i] = (byte) Integer.parseInt(seg[i], 16);
        } catch (Throwable t) {
            return null;
        }
        return isPlaceholder(out) ? null : out;
    }

    /** {@code 02:00:00:00:00:00} 与全零都是「没有真实地址」的占位值。 */
    private static boolean isPlaceholder(byte[] mac) {
        if (mac == null || mac.length != 6) return true;
        boolean allZero = true;
        for (byte b : mac) if (b != 0) { allZero = false; break; }
        if (allZero) return true;
        return mac[0] == 0x02 && mac[1] == 0 && mac[2] == 0
                && mac[3] == 0 && mac[4] == 0 && mac[5] == 0;
    }

    private void notifyState(int state, int parameter) {
        listener.onConnectionStateChanged(state, parameter);
    }

    private void log(String msg) {
        Log.i(TAG, msg);
        try { listener.onLog(msg); } catch (Throwable ignored) { }
    }

    private void safe(String where, Runnable r) {
        try { r.run(); } catch (Throwable t) { log("!!! " + where + " 异常: " + t); }
    }

    private static String stateName(int s) {
        switch (s) {
            case ST_DISCONNECTED: return "DISCONNECTED(1)";
            case ST_CONNECTED: return "CONNECTED(2)";
            case ST_FAILED: return "FAILED(3)";
            case ST_WFD_READY: return "WFD_READY(4)";
            case ST_WFD_STOPPED: return "WFD_STOPPED(5)";
            case ST_PHONE_DESKTOP: return "PHONE_DESKTOP(6)";
            case ST_PHONE_FOREGROUND: return "PHONE_FOREGROUND(7)";
            default: return "STATE_" + s;
        }
    }
}
