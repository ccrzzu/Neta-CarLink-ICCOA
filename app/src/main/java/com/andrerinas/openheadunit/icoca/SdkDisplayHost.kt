package com.andrerinas.openheadunit.icoca

import android.app.Activity
import android.content.Context
import android.content.res.ColorStateList
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Color
import android.graphics.ColorMatrix
import android.graphics.ColorMatrixColorFilter
import android.graphics.Outline
import android.graphics.PixelFormat
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.os.Handler
import android.os.HandlerThread
import android.os.Looper
import android.os.SystemClock
import android.util.TypedValue
import android.view.Gravity
import android.view.MotionEvent
import android.view.PixelCopy
import android.view.SurfaceControl
import android.view.SurfaceView
import android.view.View
import android.view.ViewConfiguration
import android.view.ViewGroup
import android.view.ViewOutlineProvider
import android.view.WindowManager
import android.widget.FrameLayout
import android.widget.ImageButton
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.core.content.ContextCompat
import com.andrerinas.openheadunit.R
import com.andrerinas.openheadunit.utils.AppLog
import com.andrerinas.openheadunit.utils.AppPermissions
import com.andrerinas.openheadunit.utils.Settings
import com.miauto.app.FusionState
import com.miauto.app.IccoaManager
import com.miauto.app.MirrorLauncherPolicy
import com.miauto.app.ProjectionMode
import com.ucar.vehiclesdk.UCarCommon
import org.lsposed.hiddenapibypass.HiddenApiBypass
import java.lang.ref.WeakReference
import java.lang.reflect.Proxy
import java.util.concurrent.atomic.AtomicInteger
import kotlin.math.min
import kotlin.math.roundToInt

private const val OVERLAY_BAR_IDLE_MS = 4000L
private const val FULLSCREEN_TOGGLE_TIMEOUT_MS = 1400L
private const val CLASSIC_TRANSITION_TIMEOUT_MS = 10_000L
private const val HOST_TRANSITION_TIMEOUT_MS = 3_500L
private const val APP_TRANSITION_TIMEOUT_MS = 6_500L
private const val HOST_TRANSITION_FRAME_INTERVAL_MS = 120L
private const val HOST_TRANSITION_MIN_HOLD_MS = 180L
private const val HOST_TRANSITION_IDENTICAL_GRACE_MS = 750L
private const val APP_TRANSITION_CONFIRM_GRACE_MS = 650L
private const val HOST_TRANSITION_FADE_MS = 260L
private const val HOST_TRANSITION_SNAPSHOT_MAX_SIDE = 192
private const val HOST_TRANSITION_SAMPLE_MAX_SIDE = 96

private enum class HostDestination { ACTIVITY, OVERLAY, HIDDEN, CAPSULE }
private enum class TransitionPurpose { NONE, HOST, APP }

/**
 * Process-wide owner of the single ICCOA 1.7 SDK SurfaceView.
 *
 * The same view is moved between the projection Activity and a draggable system overlay. The
 * SDK's SurfaceProvider and touch handling stay attached to that view, so changing projection
 * mode never creates a second decoder surface or a second touch sender.
 */
internal class SdkDisplayHost(
    context: Context,
    private val bridge: com.andrerinas.openheadunit.connection.IcocaBridge,
) : IccoaManager.DisplayListener {
    private val appContext = context.applicationContext
    private val main = Handler(Looper.getMainLooper())
    private val transitionCaptureThread = HandlerThread("MiAutoTransitionCapture").apply { start() }
    private val transitionCaptureHandler = Handler(transitionCaptureThread.looper)
    private val windowManager =
        appContext.getSystemService(Context.WINDOW_SERVICE) as WindowManager
    private val prefs = appContext.getSharedPreferences("icoca_display_host", Context.MODE_PRIVATE)
    private val density = appContext.resources.displayMetrics.density
    // UCarSurfaceView rotates/crops through Android hidden SurfaceView/SurfaceControl APIs.
    // Release builds still get "blocked, reflection, denied" on Android 14 even with targetSdk
    // 30, leaving portrait window/mirror output sideways or black. The SDK's GL renderer uses
    // the same visible region and rotation calculation through public GLES APIs, while touch
    // continues through the same UCarAdapter/UIBC path.
    private val sdkType = Class.forName("com.ucar.vehiclesdk.UCarGLSurfaceView")

    val view: View = sdkType.getConstructor(Context::class.java)
        .newInstance(appContext) as View
    private val provider: Any =
        sdkType.getMethod("getSurfaceProvider").invoke(view)!!
    private val surfaceGeneration = AtomicInteger()
    private var pendingSurfaceBind: Runnable? = null
    private val callbackType = Class.forName("com.ucar.vehiclesdk.SurfaceProvider\$Callback")
    private val callback: Any = Proxy.newProxyInstance(
        callbackType.classLoader,
        arrayOf(callbackType),
    ) { proxy, method, args ->
        when (method.name) {
            "equals" -> proxy === args?.getOrNull(0)
            "hashCode" -> System.identityHashCode(proxy)
            "toString" -> "MiAutoSdkDisplayCallback"
            "surfaceCreated" -> {
                if (args?.getOrNull(0) === provider) {
                    // GL emits created/changed/destroyed from its render thread. A generation
                    // token lets a delayed destroy from the old parent lose to the new surface.
                    surfaceGeneration.incrementAndGet()
                }
                null
            }
            "surfaceChanged" -> {
                val width = (args?.getOrNull(1) as? Int) ?: 0
                val height = (args?.getOrNull(2) as? Int) ?: 0
                if (args?.getOrNull(0) === provider) {
                    val generation = surfaceGeneration.get()
                    if (width > 0 && height > 0) {
                        main.post {
                            if (generation != surfaceGeneration.get()) return@post
                            scheduleSurfaceBind(width, height, generation)
                        }
                    }
                }
                null
            }
            "surfaceDestroyed" -> {
                if (args?.getOrNull(0) === provider) {
                    val generation = surfaceGeneration.incrementAndGet()
                    main.post {
                        if (generation != surfaceGeneration.get()) return@post
                        pendingSurfaceBind?.let(main::removeCallbacks)
                        pendingSurfaceBind = null
                        cancelPendingRebind()
                        surfaceWidth = 0
                        surfaceHeight = 0
                        bridge.manager.onDisplaySurfaceDestroyed(provider)
                    }
                }
                null
            }
            else -> null
        }
    }

    private var surfaceWidth = 0
    private var surfaceHeight = 0
    private var viewResumed = false
    private var activityRef: WeakReference<Activity>? = null
    private var containerRef: WeakReference<FrameLayout>? = null
    private var parentRef: WeakReference<FrameLayout>? = null
    private var activityForeground = false
    private var overlayRoot: FrameLayout? = null
    private var overlayContent: FrameLayout? = null
    private var overlayBar: LinearLayout? = null
    private var overlayHandle: LinearLayout? = null
    private var overlayBottomHandle: FrameLayout? = null
    private var overlayCapsule: LinearLayout? = null
    private var overlayCapsuleIcon: ImageView? = null
    private var overlayCapsuleSmallIcon: ImageView? = null
    private var overlayCapsuleLabel: TextView? = null
    private var overlayCapsuleSubtitle: TextView? = null
    private var overlayCapsuleClose: ImageButton? = null
    private var overlayCapsuleMusicRow: LinearLayout? = null
    private var overlayCapsulePlay: ImageButton? = null
    private var overlayCapsulePrev: ImageButton? = null
    private var overlayCapsuleNext: ImageButton? = null
    private var overlayCapsuleDockRight = true
    private var overlayCapsuleAnchorX = 0
    private var overlayCapsuleAnchorY = 0
    private var overlayCapsuleAnchorWidth = 0
    private var overlayCapsuleAnchorHeight = 0
    private var overlayBarCollapsed = false
    private var overlayMinimized = false
    private var overlayEstablished = false
    private var touchGuardRequested = false
    private var touchGuardGesture = false
    private var overlayParams: WindowManager.LayoutParams? = null
    private var overlayCapsuleParams: WindowManager.LayoutParams? = null
    private var overlayCornerRadius = dp(22)
    private var viewInOverlay = false
    private var displayModeName = ""
    private var expectedWidth = 0
    private var expectedHeight = 0
    private var lastWindowModeName = ""
    private var lastWindowWidth = 0
    private var lastWindowHeight = 0
    private var currentDevice = ""
    private var currentApp = -1
    private var allowedSwitchMode = true
    private var displayVisible = true
    private var lastEpoch = -1L
    private var overlayPermissionLogged = false
    private var returnButton: View? = null
    private var returnButtonAction: String? = null
    private var expandButton: ImageButton? = null
    private var mirrorModeSwitcher: TextView? = null
    private var mirrorModeDropdown: LinearLayout? = null
    private var mirrorModeMirror: TextView? = null
    private var mirrorModeSimple: TextView? = null
    private var pendingRebind: Runnable? = null
    private var lastHealthRebind = 0L
    private var lastBlackRebind = 0L
    private var blackFrameSamples = 0
    private var displayRecoveryWasActive = false
    private var displayRecoveryRetries = 0
    private var lastDisplayRecoveryRetry = 0L
    private val collapseOverlayBarRunnable = Runnable { collapseOverlayBar() }
    private var userRequestedFullscreen = false
    var onUserRequestedFullscreenChanged: ((Boolean) -> Unit)? = null
    private var fusionAppListOpen = false
    private var fusionHasApp = false
    private var expandedNativeFullscreen = false
    private var lastFusionPending: Int? = null
    private val fullscreenRejectedApps = mutableSetOf<Int>()
    private var fullscreenTogglePendingApp = -1
    private val fullscreenToggleTimeoutRunnable = Runnable {
        val appId = fullscreenTogglePendingApp
        fullscreenTogglePendingApp = -1
        if (appId >= 0 && currentApp == appId &&
            (bridge.manager.chosenMode == ProjectionMode.WINDOW_APP ||
                bridge.manager.chosenMode == ProjectionMode.MIRROR_BIT) &&
            !classicTransitionActive && !displayModeName.contains("FULLSCREEN")
        ) {
            fullscreenRejectedApps.add(appId)
            updateUserRequestedFullscreen(false)
            expandButton?.let {
                it.isEnabled = false
                it.alpha = 0.35f
            }
            AppLog.i("ICCOA expand rejected by phone app=$appId; disable fullscreen for this app")
        }
    }
    private var classicTransitionActive = false
    private var classicTransitionStartedAt = 0L
    private var classicTransitionLayer: FrameLayout? = null
    private var classicTransitionSnapshot: ImageView? = null
    private var classicTransitionFrameCheck = false
    private var transitionGeneration = 0
    private var transitionActive = false
    private var transitionPurpose = TransitionPurpose.NONE
    private var transitionStartedAt = 0L
    private var transitionConfirmedAt = 0L
    private var transitionFrameCheck = false
    private var transitionGoodFrames = 0
    private val transitionViews = mutableListOf<ImageView>()
    private var lastTransitionSnapshot: Bitmap? = null
    private var transitionSignature = IntArray(0)
    private val transitionTicker = object : Runnable {
        override fun run() {
            if (!transitionActive) return
            val elapsed = SystemClock.elapsedRealtime() - transitionStartedAt
            val timeout = if (transitionPurpose == TransitionPurpose.APP) {
                APP_TRANSITION_TIMEOUT_MS
            } else {
                HOST_TRANSITION_TIMEOUT_MS
            }
            if (elapsed >= timeout) {
                finishHostTransition("timeout")
                return
            }
            if (elapsed < HOST_TRANSITION_MIN_HOLD_MS) {
                main.postDelayed(this, HOST_TRANSITION_FRAME_INTERVAL_MS)
                return
            }
            if (!transitionFrameCheck) requestTransitionFrame(transitionGeneration)
            main.postDelayed(this, HOST_TRANSITION_FRAME_INTERVAL_MS)
        }
    }
    private val classicTransitionTicker = object : Runnable {
        override fun run() {
            if (!classicTransitionActive) return
            val elapsed = SystemClock.elapsedRealtime() - classicTransitionStartedAt
            if (elapsed >= CLASSIC_TRANSITION_TIMEOUT_MS) {
                AppLog.w("ICCOA classic transition timeout elapsed=${elapsed}ms")
                finishClassicTransition("timeout")
                return
            }
            if (bridge.manager.chosenMode == ProjectionMode.NORMAL && bridge.manager.isCasting) {
                checkClassicTransitionFrame()
            } else {
                main.postDelayed(this, 120L)
            }
        }
    }

    init {
        view.isClickable = true
        view.isFocusable = true
        view.isFocusableInTouchMode = true
        view.setOnTouchListener { _, event -> handleGuardedTouch(event) }
        sdkType.getMethod("registerCallback", callbackType).invoke(view, callback)
        bridge.manager.setDisplayListener(this)
    }

    fun attachActivity(activity: Activity, container: FrameLayout, parent: FrameLayout) {
        activityRef = WeakReference(activity)
        containerRef = WeakReference(container)
        parentRef = WeakReference(parent)
        if (classicTransitionActive) return
        syncHost()
    }

    fun activityResumed(activity: Activity) {
        if (activityRef?.get() !== activity) return
        activityForeground = true
        bridge.manager.onProjectionForegrounded()
        if (classicTransitionActive) return
        if (overlayMinimized) {
            showCapsule()
            return
        }
        if (viewInOverlay && shouldShowOverlay()) {
            updateOverlaySize()
            scheduleRebind("overlay-resumed", 150L)
            return
        }
        if (viewInOverlay) {
            syncHost()
            scheduleRebind("activity-resumed", 120L)
            return
        }
        syncHost()
        if (!shouldHideFusionListSurface()) {
            scheduleRebind("activity-resumed", 120L)
        }
    }

    fun activityPaused(activity: Activity) {
        if (activityRef?.get() !== activity) return
        activityForeground = false
        cancelPendingRebind()
        if (classicTransitionActive) return
        if (!viewInOverlay && view.parent != null) pauseSdkView()
        updateReturnButton()
    }

    fun activityStopped(activity: Activity) {
        if (activityRef?.get() !== activity) return
        cancelPendingRebind()
        if (!viewInOverlay && transitionActive) cancelHostTransition("activity-stop")
        if (classicTransitionActive) return
        if (!viewInOverlay && !overlayMinimized) bridge.manager.onProjectionBackgrounded()
    }

    fun activityFocusChanged(activity: Activity, hasFocus: Boolean) {
        if (!hasFocus || activityRef?.get() !== activity) return
        if (classicTransitionActive) return
        if (overlayMinimized) {
            showCapsule()
            return
        }
        if (viewInOverlay && shouldShowOverlay()) {
            updateOverlaySize()
        } else if (!viewInOverlay) {
            resumeSdkView()
        }
        scheduleRebind("window-focus", 100L)
    }

    fun detachActivity(activity: Activity) {
        if (activityRef?.get() !== activity) return
        cancelPendingRebind()
        cancelHostTransition("detach-activity")
        setTouchGuard(false, null)
        touchGuardGesture = false
        removeReturnButton()
        activityForeground = false
        activityRef = null
        containerRef = null
        parentRef = null
    }

    fun activityLayoutChanged(activity: Activity) {
        if (activityRef?.get() !== activity || viewInOverlay || classicTransitionActive) return
        val container = containerRef?.get() ?: return
        if (view.parent === container) {
            val next = activityLayoutParams(container)
            val current = view.layoutParams
            pinActivitySurface(container)
            val surfaceSizeChanged = view.width > 0 && view.height > 0 &&
                (next.width > 0 && next.height > 0) &&
                (next.width != surfaceWidth || next.height != surfaceHeight)
            if (current.width != next.width || current.height != next.height || surfaceSizeChanged) {
                view.layoutParams = next
                scheduleRebind(if (surfaceSizeChanged) "container-size" else "layout-size", 120L)
            }
        }
    }

    fun configurationChanged() {
        if (classicTransitionActive) return
        if (overlayMinimized) {
            resizeCapsuleToContent(keepCenter = true)
        } else if (viewInOverlay) {
            updateOverlaySize()
            clampOverlay()
        } else {
            containerRef?.get()?.let {
                if (view.parent === it) {
                    view.layoutParams = activityLayoutParams(it)
                    scheduleRebind("configuration", 120L)
                }
            }
        }
    }

    fun checkHealth() {
        if (classicTransitionActive) return
        if (!activityForeground && !viewInOverlay && !overlayMinimized) return
        val recoveryActive = bridge.manager.isDisplayRecoveryActive
        if (recoveryActive != displayRecoveryWasActive) {
            if (!recoveryActive) {
                displayRecoveryRetries = 0
                syncHost()
            }
            displayRecoveryWasActive = recoveryActive
        }
        if (!view.isAttachedToWindow || view.width <= 0 || view.height <= 0) {
            retryDetachedDisplayRecovery(recoveryActive)
            return
        }
        if (bridge.state.value.phase ==
            com.andrerinas.openheadunit.connection.IcocaLinkState.Phase.Connected &&
            !bridge.manager.isCasting
        ) {
            scheduleRebind("not-casting", 0L)
        }
    }

    private fun retryDetachedDisplayRecovery(recoveryActive: Boolean) {
        if (!recoveryActive || !bridge.manager.isDisplayResumePending) return
        val now = SystemClock.elapsedRealtime()
        if (displayRecoveryRetries >= 2 || now - lastDisplayRecoveryRetry < 3000L) return
        displayRecoveryRetries++
        lastDisplayRecoveryRetry = now
        AppLog.i(
            "ICCOA display recovery retry=$displayRecoveryRetries " +
                "attached=${view.isAttachedToWindow} size=${view.width}x${view.height}",
        )
        syncHost()
        if (view.isAttachedToWindow && view.width > 0 && view.height > 0) {
            scheduleRebind("display-resume", 0L)
        }
    }

    /** PixelCopy watchdog for a decoder that reports casting but is outputting black frames. */
    fun observeFrame(frame: android.graphics.Bitmap) {
        if (classicTransitionActive) return
        if (!viewInOverlay && !activityForeground && !overlayMinimized) return
        if (!bridge.manager.isCasting || frame.width <= 0 || frame.height <= 0) {
            blackFrameSamples = 0
            return
        }
        val pixels = IntArray(frame.width * frame.height)
        frame.getPixels(pixels, 0, frame.width, 0, 0, frame.width, frame.height)
        if (RecoveryPolicy.hasPicture(pixels)) {
            blackFrameSamples = 0
            bridge.manager.notePictureConfirmed()
            return
        }
        blackFrameSamples++
        if (blackFrameSamples >= 2) {
            blackFrameSamples = 0
            scheduleRebind("black-frame", 0L)
            recoverBlackOutput()
        }
    }

    fun onCastStarted() {
        if (classicTransitionActive) {
            if (bridge.manager.chosenMode == ProjectionMode.NORMAL) checkClassicTransitionFrame()
            return
        }
        val mode = bridge.manager.chosenMode
        if (mode == ProjectionMode.MIRROR_BIT) {
            displayVisible = true
            syncHost()
        } else if (mode == ProjectionMode.WINDOW_APP) {
            syncHost()
        }
    }

    fun overlayBackdropVisible(): Boolean = OverlayBackdropPolicy.showWallpaper(
        mode = bridge.manager.chosenMode,
        connected = sessionConnected(),
        overlayHost = AppPermissions.isOverlayGranted(appContext),
        userRequestedFullscreen = userRequestedFullscreen,
    )

    fun overlayCardsVisible(): Boolean = OverlayBackdropPolicy.showCards(
        mode = bridge.manager.chosenMode,
        connected = sessionConnected(),
        overlayHost = AppPermissions.isOverlayGranted(appContext),
        userRequestedFullscreen = userRequestedFullscreen,
        fusionListOpen = fusionAppListOpen,
        fusionHasApp = fusionHasApp,
    )

    fun setFusionAppListOpen(open: Boolean) {
        if (fusionAppListOpen == open) return
        fusionAppListOpen = open
        if (classicTransitionActive) return
        syncHost()
    }

    fun onFusionState(state: FusionState) {
        val pending = state.pending
        val previousPending = lastFusionPending
        if (pending != null && pending != lastFusionPending) {
            updateUserRequestedFullscreen(false)
            expandedNativeFullscreen = false
            fullscreenTogglePendingApp = -1
            main.removeCallbacks(fullscreenToggleTimeoutRunnable)
            beginAppSwitchTransition(pending)
        }
        lastFusionPending = pending
        val hasApp = state.active != null || pending != null
        if (fusionHasApp != hasApp) {
            fusionHasApp = hasApp
            if (!classicTransitionActive) syncHost()
        }
        setTouchGuard(pending != null, pending)
        if (previousPending != null && pending == null &&
            transitionActive && transitionPurpose == TransitionPurpose.APP
        ) {
            if (state.active == previousPending) {
                if (transitionConfirmedAt == 0L) {
                    transitionConfirmedAt = SystemClock.elapsedRealtime()
                }
            } else {
                finishHostTransition("app-request-ended")
            }
        }
        if (classicTransitionActive) return
        if (overlayMinimized) updateCapsuleContent()
        if (bridge.manager.chosenMode != ProjectionMode.WINDOW_APP) return
        state.windowSize?.let {
            if (it.first > 0 && it.second > 0) {
                expectedWidth = it.first
                expectedHeight = it.second
            }
        }
        syncHost()
    }

    fun onCapsuleMediaChanged() {
        if (!overlayMinimized) return
        main.post {
            if (overlayMinimized) updateCapsuleContent()
        }
    }

    override fun onDisplayState(
        epoch: Long,
        phoneId: String?,
        appId: Int,
        show: Boolean,
        width: Int,
        height: Int,
        state: String?,
        displayMode: String?,
        allowedSwitchMode: Boolean,
    ) {
        val previousApp = currentApp
        val activeState = show && state != "STOPPED" && state != "DESTROYED"
        val appChanged = activeState && appId != previousApp && previousApp >= 0
        if (epoch != lastEpoch) {
            lastEpoch = epoch
            fullscreenRejectedApps.clear()
            fullscreenTogglePendingApp = -1
            main.removeCallbacks(fullscreenToggleTimeoutRunnable)
        }
        AppLog.i(
            "ICCOA host display app=$appId show=$show active=$activeState mode=$displayMode " +
                "size=${width}x$height state=$state switch=$allowedSwitchMode",
        )
        // UCAR keeps isNeedShow=true on terminal callbacks and often emits the previous app's
        // STOPPED right after the next app's STARTED. Never let that stale stop clobber the
        // active app's mode, flags, or pending expand request.
        if (!activeState && appId != currentApp) {
            AppLog.i("ICCOA host ignore stale state app=$appId state=$state")
            return
        }
        currentDevice = phoneId.orEmpty()
        if (activeState) {
            currentApp = appId
            this.allowedSwitchMode = allowedSwitchMode
            displayVisible = true
            displayModeName = displayMode.orEmpty()
            if (width > 0 && height > 0) {
                expectedWidth = width
                expectedHeight = height
            }
            if (MirrorWindowPolicy.rememberWindowGeometry(displayModeName) &&
                width > 0 && height > 0
            ) {
                lastWindowModeName = displayModeName
                lastWindowWidth = width
                lastWindowHeight = height
            }
        } else {
            displayVisible = false
            currentApp = -1
            overlayMinimized = false
            removeCapsule()
            updateUserRequestedFullscreen(false)
            expandedNativeFullscreen = false
            fullscreenTogglePendingApp = -1
            main.removeCallbacks(fullscreenToggleTimeoutRunnable)
            if (classicTransitionActive) return
            syncHost()
            return
        }
        if (appChanged) {
            if (transitionActive && transitionPurpose == TransitionPurpose.APP) {
                if (transitionConfirmedAt == 0L) {
                    transitionConfirmedAt = SystemClock.elapsedRealtime()
                }
            } else {
                beginAppSwitchTransition(appId)
                if (transitionActive && transitionPurpose == TransitionPurpose.APP) {
                    transitionConfirmedAt = SystemClock.elapsedRealtime()
                }
            }
        }
        val fullScreen = displayModeName.contains("FULLSCREEN")
        if (fullScreen && appId == fullscreenTogglePendingApp) {
            fullscreenTogglePendingApp = -1
            main.removeCallbacks(fullscreenToggleTimeoutRunnable)
            if (userRequestedFullscreen) fullscreenRejectedApps.remove(appId)
        }
        val canSwitchMode = canExpandCurrentApp()
        expandButton?.let {
            it.isEnabled = canSwitchMode
            it.alpha = if (canSwitchMode) 1f else 0.35f
        }
        refreshMirrorModeSwitcher()
        if (appId != previousApp) {
            updateUserRequestedFullscreen(false)
            expandedNativeFullscreen = false
            fullscreenTogglePendingApp = -1
            main.removeCallbacks(fullscreenToggleTimeoutRunnable)
            if (!MirrorWindowPolicy.rememberWindowGeometry(displayModeName)) {
                lastWindowModeName = ""
                lastWindowWidth = 0
                lastWindowHeight = 0
            }
        }
        if (classicTransitionActive) {
            if (bridge.manager.chosenMode == ProjectionMode.NORMAL && show &&
                (state == "STARTED" || state == "RESUMED")
            ) {
                checkClassicTransitionFrame()
            }
            return
        }
        syncHost()
    }

    override fun onDisplayReset() {
        cancelHostTransition("display-reset")
        setTouchGuard(false, null)
        touchGuardGesture = false
        updateUserRequestedFullscreen(false)
        expandedNativeFullscreen = false
        fullscreenRejectedApps.clear()
        fullscreenTogglePendingApp = -1
        main.removeCallbacks(fullscreenToggleTimeoutRunnable)
        lastEpoch = -1L
        displayModeName = ""
        expectedWidth = 0
        expectedHeight = 0
        lastWindowModeName = ""
        lastWindowWidth = 0
        lastWindowHeight = 0
        currentDevice = ""
        currentApp = -1
        displayVisible = false
        overlayMinimized = false
        overlayEstablished = false
        removeCapsule()
        if (classicTransitionActive) {
            AppLog.i("ICCOA classic transition holding overlay through display reset")
            return
        }
        removeOverlay()
        syncHost()
    }

    private fun bindProvider(width: Int, height: Int, force: Boolean = false) {
        if (width <= 0 || height <= 0) return
        surfaceWidth = width
        surfaceHeight = height
        if (force) bridge.manager.forceAttachWindow(provider, width, height)
        else bridge.manager.attachWindow(provider, width, height)
        applySdkSurfaceCornerRadius(if (viewInOverlay) overlayCornerRadius else 0)
    }

    private fun scheduleSurfaceBind(width: Int, height: Int, generation: Int) {
        pendingSurfaceBind?.let(main::removeCallbacks)
        val task = Runnable {
            pendingSurfaceBind = null
            if (generation != surfaceGeneration.get()) return@Runnable
            surfaceWidth = width
            surfaceHeight = height
            cancelPendingRebind()
            bindProvider(width, height, force = true)
        }
        pendingSurfaceBind = task
        main.post(task)
    }

    private fun recoverBlackOutput() {
        val mode = bridge.manager.chosenMode
        if (mode == ProjectionMode.MIRROR_BIT) {
            bridge.manager.retryMirrorRequest()
        } else if (mode == ProjectionMode.FULL_APP || mode == ProjectionMode.WINDOW_APP) {
            bridge.manager.restoreFullscreenApp("black-frame")
        }
    }

    private fun cancelPendingRebind() {
        pendingRebind?.let { main.removeCallbacks(it) }
        pendingRebind = null
    }

    private fun scheduleRebind(reason: String, delayMs: Long) {
        cancelPendingRebind()
        val task = Runnable {
            pendingRebind = null
            if (!view.isAttachedToWindow || view.width <= 0 || view.height <= 0) return@Runnable
            val activity = activityRef?.get()
            if (!viewInOverlay && (activity == null || activity.isFinishing || activity.isDestroyed)) {
                return@Runnable
            }
            val now = android.os.SystemClock.elapsedRealtime()
            if (reason == "not-casting" && now - lastHealthRebind < 5000L) return@Runnable
            if (reason == "not-casting" && bridge.manager.isCasting) return@Runnable
            if (reason == "black-frame" && now - lastBlackRebind < 30000L) return@Runnable
            if (reason == "not-casting") lastHealthRebind = now
            if (reason == "black-frame") lastBlackRebind = now
            AppLog.i(
                "ICCOA host rebind reason=$reason size=${view.width}x${view.height} " +
                    "overlay=$viewInOverlay casting=${bridge.manager.isCasting}",
            )
            bridge.manager.forceAttachWindow(provider, view.width, view.height)
            surfaceWidth = view.width
            surfaceHeight = view.height
            applySdkSurfaceCornerRadius(if (viewInOverlay) overlayCornerRadius else 0)
        }
        pendingRebind = task
        main.postDelayed(task, delayMs)
    }

    private fun syncHost() {
        if (classicTransitionActive) return
        if (overlayMinimized && canKeepMinimizedCapsule()) {
            cancelHostTransition("capsule")
            showCapsule()
            updateReturnButton()
            return
        }
        overlayMinimized = false
        removeCapsule()
        val target = when {
            shouldHideFusionListSurface() -> HostDestination.HIDDEN
            shouldShowOverlay() -> HostDestination.OVERLAY
            else -> HostDestination.ACTIVITY
        }
        val source = currentHostDestination()
        if (needsHostTransition(source, target)) {
            switchHostWithTransition(source, target)
        } else {
            if (target == HostDestination.HIDDEN ||
                target != HostDestination.CAPSULE && source != target
            ) {
                cancelHostTransition("sync-$target")
            }
            applyHostTarget(target)
        }
        updateReturnButton()
    }

    private fun currentHostDestination(): HostDestination = when {
        overlayMinimized -> HostDestination.CAPSULE
        viewInOverlay -> HostDestination.OVERLAY
        view.parent != null && view.parent === containerRef?.get() -> HostDestination.ACTIVITY
        else -> HostDestination.HIDDEN
    }

    private fun needsHostTransition(
        source: HostDestination,
        target: HostDestination,
    ): Boolean = (source == HostDestination.ACTIVITY && target == HostDestination.OVERLAY) ||
        (source == HostDestination.OVERLAY && target == HostDestination.ACTIVITY)

    private fun applyHostTarget(target: HostDestination) {
        when (target) {
            HostDestination.OVERLAY -> showOverlay()
            HostDestination.ACTIVITY -> attachToActivity()
            HostDestination.HIDDEN -> hideFusionListSurface()
            HostDestination.CAPSULE -> Unit
        }
    }

    private fun switchHostWithTransition(
        source: HostDestination,
        target: HostDestination,
    ) {
        val fresh = captureTransitionSnapshot()
        if (fresh != null) lastTransitionSnapshot = fresh
        cancelHostTransition("host-switch")
        applyHostTarget(target)
        val actual = currentHostDestination()
        if (!needsHostTransition(source, actual)) return
        val snapshot = fresh ?: lastTransitionSnapshot ?: return
        startHostTransition(TransitionPurpose.HOST, actual, snapshot)
        AppLog.i("ICCOA host transition begin source=$source target=$actual")
    }

    private fun beginAppSwitchTransition(appId: Int) {
        if (classicTransitionActive || !displayVisible) return
        if (transitionActive && transitionPurpose == TransitionPurpose.HOST) return
        val host = currentHostDestination()
        if (host != HostDestination.ACTIVITY && host != HostDestination.OVERLAY) return
        val fresh = captureTransitionSnapshot()
        if (fresh != null) lastTransitionSnapshot = fresh
        val snapshot = fresh ?: lastTransitionSnapshot ?: return
        startHostTransition(TransitionPurpose.APP, host, snapshot)
        AppLog.i("ICCOA app transition begin app=$appId host=$host")
    }

    private fun startHostTransition(
        purpose: TransitionPurpose,
        host: HostDestination,
        snapshot: Bitmap,
    ) {
        cancelHostTransition("restart")
        val generation = ++transitionGeneration
        transitionActive = true
        transitionPurpose = purpose
        transitionStartedAt = SystemClock.elapsedRealtime()
        transitionConfirmedAt = 0L
        transitionFrameCheck = false
        transitionGoodFrames = 0
        transitionSignature = frameSignature(snapshot)
        when (host) {
            HostDestination.ACTIVITY -> {
                containerRef?.get()?.let {
                    addTransitionView(it, snapshot, ImageView.ScaleType.CENTER_CROP)
                }
            }
            HostDestination.OVERLAY -> {
                overlayContent?.let {
                    addTransitionView(it, snapshot, ImageView.ScaleType.FIT_XY)
                }
                if (purpose == TransitionPurpose.HOST && activityForeground) {
                    containerRef?.get()?.let {
                        addTransitionView(it, snapshot, ImageView.ScaleType.CENTER_CROP)
                    }
                }
            }
            else -> {
                transitionActive = false
                transitionPurpose = TransitionPurpose.NONE
                return
            }
        }
        if (transitionViews.isEmpty()) {
            transitionActive = false
            transitionPurpose = TransitionPurpose.NONE
            return
        }
        AppLog.i(
            "ICCOA transition layout purpose=$purpose host=$host " +
                "layers=${transitionViews.size} generation=$generation",
        )
        main.removeCallbacks(transitionTicker)
        main.postDelayed(transitionTicker, HOST_TRANSITION_FRAME_INTERVAL_MS)
    }

    private fun addTransitionView(
        parent: ViewGroup,
        snapshot: Bitmap,
        scaleType: ImageView.ScaleType,
    ) {
        val image = ImageView(appContext).apply {
            this.scaleType = scaleType
            setImageBitmap(snapshot)
            alpha = 1f
            isClickable = true
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
        }
        parent.addView(image, FrameLayout.LayoutParams(-1, -1))
        transitionViews += image
    }

    private fun captureTransitionSnapshot(): Bitmap? {
        val surface = view as? SurfaceView ?: return null
        if (!surface.isAttachedToWindow || surface.width <= 0 || surface.height <= 0) return null
        val maxSide = maxOf(surface.width, surface.height).coerceAtLeast(1)
        val scale = (HOST_TRANSITION_SNAPSHOT_MAX_SIDE.toFloat() / maxSide)
            .coerceIn(0.02f, 1f)
        val raw = takeSdkScreenshot(scale) ?: return null
        val hasPicture = bitmapHasPicture(raw)
        if (!hasPicture) {
            raw.recycle()
            return null
        }
        val blurred = blurTransitionSnapshot(raw)
        raw.recycle()
        return blurred
    }

    private fun takeSdkScreenshot(scale: Float): Bitmap? = runCatching {
        provider.javaClass
            .getMethod("takeScreenshot", Float::class.javaPrimitiveType)
            .invoke(provider, scale) as? Bitmap
    }.getOrNull()

    private fun bitmapHasPicture(bitmap: Bitmap): Boolean = runCatching {
        val pixels = IntArray(bitmap.width * bitmap.height)
        bitmap.getPixels(pixels, 0, bitmap.width, 0, 0, bitmap.width, bitmap.height)
        RecoveryPolicy.hasPicture(pixels)
    }.getOrDefault(false)

    private fun blurTransitionSnapshot(source: Bitmap): Bitmap? = runCatching {
        val maxSide = maxOf(source.width, source.height).coerceAtLeast(1)
        val scale = (HOST_TRANSITION_SNAPSHOT_MAX_SIDE.toFloat() / maxSide)
            .coerceAtMost(1f)
        val width = (source.width * scale).roundToInt().coerceAtLeast(1)
        val height = (source.height * scale).roundToInt().coerceAtLeast(1)
        val scaled = if (width == source.width && height == source.height) {
            source
        } else {
            Bitmap.createScaledBitmap(source, width, height, true)
        }
        val tinyWidth = (width / 8).coerceAtLeast(1)
        val tinyHeight = (height / 8).coerceAtLeast(1)
        val tiny = Bitmap.createScaledBitmap(scaled, tinyWidth, tinyHeight, true)
        val blurred = Bitmap.createScaledBitmap(tiny, width, height, true)
        if (tiny !== blurred && !tiny.isRecycled) tiny.recycle()
        if (scaled !== source && scaled !== blurred && !scaled.isRecycled) scaled.recycle()
        blurred
    }.getOrNull()

    private fun requestTransitionFrame(generation: Int) {
        if (!transitionActive || transitionFrameCheck) return
        val surface = view as? SurfaceView ?: return
        val viewWidth = surface.width
        val viewHeight = surface.height
        if (!surface.isAttachedToWindow || viewWidth <= 0 || viewHeight <= 0) return
        transitionFrameCheck = true
        val maxSide = maxOf(viewWidth, viewHeight)
        val scale = (HOST_TRANSITION_SAMPLE_MAX_SIDE.toFloat() / maxSide)
            .coerceIn(0.02f, 1f)
        val width = (viewWidth * scale).roundToInt().coerceAtLeast(1)
        val height = (viewHeight * scale).roundToInt().coerceAtLeast(1)
        val frame = runCatching {
            Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
        }.getOrNull()
        if (frame == null) {
            transitionFrameCheck = false
            return
        }
        fun onCopyFinished(result: Int) {
            val ready = result == PixelCopy.SUCCESS && bitmapHasPicture(frame)
            val signature = if (ready) frameSignature(frame) else IntArray(0)
            if (!frame.isRecycled) frame.recycle()
            main.post {
                if (generation != transitionGeneration) return@post
                transitionFrameCheck = false
                if (!ready || !transitionActive || !transitionCanFade(signature)) {
                    transitionGoodFrames = 0
                    return@post
                }
                transitionGoodFrames++
                if (transitionGoodFrames >= 2) {
                    finishHostTransition("stable-frame")
                }
            }
        }
        try {
            PixelCopy.request(
                surface,
                frame,
                { result -> onCopyFinished(result) },
                transitionCaptureHandler,
            )
        } catch (t: Throwable) {
            if (!frame.isRecycled) frame.recycle()
            transitionFrameCheck = false
            AppLog.w("ICCOA transition frame sample failed: $t")
        }
    }

    private fun transitionCanFade(frameSignature: IntArray): Boolean {
        if (transitionPurpose != TransitionPurpose.APP) {
            if (signatureDistance(transitionSignature, frameSignature) >= 18) return true
            return SystemClock.elapsedRealtime() - transitionStartedAt >=
                HOST_TRANSITION_IDENTICAL_GRACE_MS
        }
        val confirmedAt = transitionConfirmedAt
        if (confirmedAt <= 0L) return false
        if (signatureDistance(transitionSignature, frameSignature) >= 18) return true
        return SystemClock.elapsedRealtime() - confirmedAt >= APP_TRANSITION_CONFIRM_GRACE_MS
    }

    private fun frameSignature(bitmap: Bitmap): IntArray {
        val cells = 4
        val sums = LongArray(cells * cells * 3)
        val counts = IntArray(cells * cells)
        val width = bitmap.width.coerceAtLeast(1)
        val height = bitmap.height.coerceAtLeast(1)
        val stepX = (width / 24).coerceAtLeast(1)
        val stepY = (height / 24).coerceAtLeast(1)
        var y = 0
        while (y < height) {
            val cellY = (y * cells / height).coerceIn(0, cells - 1)
            var x = 0
            while (x < width) {
                val cellX = (x * cells / width).coerceIn(0, cells - 1)
                val cell = cellY * cells + cellX
                val pixel = bitmap.getPixel(x, y)
                val base = cell * 3
                sums[base] = sums[base] + Color.red(pixel).toLong()
                sums[base + 1] = sums[base + 1] + Color.green(pixel).toLong()
                sums[base + 2] = sums[base + 2] + Color.blue(pixel).toLong()
                counts[cell]++
                x += stepX
            }
            y += stepY
        }
        val signature = IntArray(sums.size)
        for (index in sums.indices) {
            val cell = index / 3
            signature[index] = (sums[index] / counts[cell].coerceAtLeast(1)).toInt()
        }
        return signature
    }

    private fun signatureDistance(first: IntArray, second: IntArray): Int {
        if (first.isEmpty() || first.size != second.size) return Int.MAX_VALUE
        var total = 0
        for (index in first.indices) {
            total += kotlin.math.abs(first[index] - second[index])
        }
        return total / first.size
    }

    private fun finishHostTransition(reason: String) {
        if (!transitionActive) return
        val purpose = transitionPurpose
        val elapsed = SystemClock.elapsedRealtime() - transitionStartedAt
        transitionActive = false
        transitionPurpose = TransitionPurpose.NONE
        transitionConfirmedAt = 0L
        transitionGeneration++
        transitionFrameCheck = false
        transitionGoodFrames = 0
        transitionSignature = IntArray(0)
        main.removeCallbacks(transitionTicker)
        AppLog.i("ICCOA transition finish purpose=$purpose reason=$reason elapsed=${elapsed}ms")
        val layers = transitionViews.toList()
        layers.forEach { layer ->
            layer.animate().cancel()
            layer.animate()
                .alpha(0f)
                .setDuration(HOST_TRANSITION_FADE_MS)
                .withEndAction {
                    (layer.parent as? ViewGroup)?.removeView(layer)
                    transitionViews.remove(layer)
                }
                .start()
        }
    }

    private fun cancelHostTransition(reason: String) {
        val wasActive = transitionActive
        val purpose = transitionPurpose
        transitionGeneration++
        transitionActive = false
        transitionPurpose = TransitionPurpose.NONE
        transitionConfirmedAt = 0L
        transitionFrameCheck = false
        transitionGoodFrames = 0
        transitionSignature = IntArray(0)
        main.removeCallbacks(transitionTicker)
        val layers = transitionViews.toList()
        transitionViews.clear()
        layers.forEach { layer ->
            layer.animate().cancel()
            (layer.parent as? ViewGroup)?.removeView(layer)
        }
        if (wasActive) {
            val elapsed = SystemClock.elapsedRealtime() - transitionStartedAt
            AppLog.i("ICCOA transition cancel purpose=$purpose reason=$reason elapsed=${elapsed}ms")
        }
    }

    private fun setTouchGuard(blocked: Boolean, pendingId: Int?) {
        if (touchGuardRequested == blocked) return
        touchGuardRequested = blocked
        AppLog.i(
            "ICCOA touch guard ${if (blocked) "armed" else "released"} " +
                "pending=$pendingId gestureHeld=$touchGuardGesture",
        )
    }

    private fun handleGuardedTouch(event: MotionEvent): Boolean =
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                touchGuardGesture = touchGuardRequested
                touchGuardGesture
            }
            MotionEvent.ACTION_MOVE,
            MotionEvent.ACTION_POINTER_DOWN,
            MotionEvent.ACTION_POINTER_UP -> touchGuardGesture
            MotionEvent.ACTION_UP,
            MotionEvent.ACTION_CANCEL -> {
                val blocked = touchGuardGesture
                touchGuardGesture = false
                blocked
            }
            else -> touchGuardGesture
        }

    private fun shouldHideFusionListSurface(): Boolean =
        FusionListPolicy.hideActivitySurface(
            mode = bridge.manager.chosenMode,
            fullscreenListOpen = fusionAppListOpen,
            hasApp = fusionHasApp,
            recoveryActive = bridge.manager.isDisplayRecoveryActive,
        )

    private fun hideFusionListSurface() {
        cancelHostTransition("fusion-list-hide")
        if (overlayRoot != null) removeOverlay()
        if (view.parent == null) {
            pauseSdkView()
            return
        }
        bridge.manager.pauseCastForSurfaceMove()
        pauseSdkView()
        (view.parent as? ViewGroup)?.removeView(view)
        viewInOverlay = false
    }

    private fun shouldShowOverlay(): Boolean {
        val mode = bridge.manager.chosenMode
        if (mode == ProjectionMode.WINDOW_APP) {
            // While the phone is in window mode we own the outer frame. Landscape or
            // fullscreen streams stay inside this floating window until the driver taps expand;
            // the overlay itself follows the reported portrait or landscape ratio.
            if (overlayMinimized) return false
            if (userRequestedFullscreen) return false
            if (!displayVisible) return false
            if (displayModeName.contains("WINDOW") ||
                displayModeName.contains("FULLSCREEN")
            ) return true
            return bridge.manager.fusion.state.value.active != null
        }
        if (mode == ProjectionMode.MIRROR_BIT) {
            // Open the overlay as soon as mirror is selected. Waiting for the phone size made
            // the first cast bind on the Activity, then reparent into a black floating window.
            return OverlayHostPolicy.showMirrorOverlay(
                mode = mode,
                connected = sessionConnected(),
                minimized = overlayMinimized,
                displayVisible = displayVisible,
                overlayEstablished = overlayEstablished,
                userRequestedFullscreen = userRequestedFullscreen,
            )
        }
        return false
    }

    private fun showOverlay() {
        if (!AppPermissions.isOverlayGranted(appContext)) {
            if (!overlayPermissionLogged) {
                overlayPermissionLogged = true
                AppLog.w("ICCOA floating window permission missing; keeping Activity output")
            }
            attachToActivity()
            return
        }
        if (overlayRoot != null) {
            updateOverlaySize()
            if (view.parent !== overlayContent) {
                attachSdkView(overlayContent!!, FrameLayout.LayoutParams(-1, -1))
            }
            viewInOverlay = true
            overlayEstablished = true
            overlayMinimized = false
            removeCapsule()
            refreshMirrorModeSwitcher()
            return
        }

        val metrics = overlayMetrics()
        val root = FrameLayout(appContext).apply {
            background = GradientDrawable().apply {
                cornerRadius = overlayCornerRadius.toFloat()
                setColor(Color.rgb(8, 11, 17))
            }
            elevation = dp(18).toFloat()
            outlineProvider = roundedOutline(overlayCornerRadius)
            clipToOutline = true
        }
        val bar = buildOverlayBar(metrics)
        val handle = buildCollapsedOverlayHandle(metrics)
        val homeHandle = buildBottomHomeHandle(metrics)
        val content = FrameLayout(appContext).apply {
            setBackgroundColor(Color.BLACK)
            outlineProvider = roundedOutline(overlayCornerRadius)
            clipToOutline = true
        }
        root.addView(content, FrameLayout.LayoutParams(-1, -1))
        root.addView(homeHandle)
        root.addView(
            bar,
            FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                metrics.actionBarHeight,
                Gravity.TOP or Gravity.CENTER_HORIZONTAL,
            ).apply {
                topMargin = dp(10)
            },
        )
        root.addView(handle)
        root.addView(
            View(appContext).apply {
                background = GradientDrawable().apply {
                    cornerRadius = overlayCornerRadius.toFloat()
                    setColor(Color.TRANSPARENT)
                    setStroke(dp(2), Color.argb(190, 118, 139, 166))
                }
                isClickable = false
                isFocusable = false
                importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
            },
            FrameLayout.LayoutParams(-1, -1),
        )

        val params = WindowManager.LayoutParams(
            metrics.contentWidth,
            metrics.contentHeight,
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL or
                WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
            PixelFormat.TRANSLUCENT,
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            // First-ever window docks to the right of the fusion sidebar. Once dragged,
            // preserve the chosen position for later apps instead of snapping back.
            x = prefs.getInt("x", defaultOverlayX(metrics.contentWidth))
            y = prefs.getInt("y", dp(72))
        }
        overlayParams = params
        try {
            windowManager.addView(root, params)
        } catch (t: Throwable) {
            AppLog.w("ICCOA floating window add failed: $t")
            overlayRoot = null
            overlayContent = null
            overlayBar = null
            overlayHandle = null
            overlayBottomHandle = null
            overlayParams = null
            attachToActivity()
            return
        }
        overlayRoot = root
        overlayContent = content
        overlayBar = bar
        overlayHandle = handle
        overlayBottomHandle = homeHandle
        clampOverlay()
        expandOverlayBar(animate = false)
        attachSdkView(content, FrameLayout.LayoutParams(-1, -1))
        viewInOverlay = true
        overlayEstablished = true
        overlayMinimized = false
        removeCapsule()
        updateReturnButton()
        AppLog.i(
            "ICCOA floating window shown mode=${bridge.manager.chosenMode} " +
                "size=${params.width}x${params.height} x=${params.x} y=${params.y}",
        )
    }

    private fun overlayMetrics(): FloatingWindowGeometry.OverlayMetrics {
        val dm = appContext.resources.displayMetrics
        val current = layoutContentSize()
        val source = MirrorWindowPolicy.overlaySource(
            chosenMode = bridge.manager.chosenMode,
            showingOverlay = shouldShowOverlay(),
            currentModeName = displayModeName,
            currentWidth = current.first,
            currentHeight = current.second,
            lastWindowModeName = lastWindowModeName,
            lastWindowWidth = lastWindowWidth,
            lastWindowHeight = lastWindowHeight,
        )
        return FloatingWindowGeometry.overlayMetrics(
            sourceWidth = source.width,
            sourceHeight = source.height,
            displayWidth = dm.widthPixels,
            displayHeight = dm.heightPixels,
            minWindowWidth = dp(220),
            displayModeName = source.displayModeName,
        )
    }

    private fun defaultOverlayX(windowWidth: Int): Int {
        if (bridge.manager.chosenMode != ProjectionMode.WINDOW_APP) return dp(12)
        val hostWidth = parentRef?.get()?.width?.takeIf { it > 0 }
            ?: appContext.resources.displayMetrics.widthPixels
        return FusionSidebarPolicy.defaultOverlayX(hostWidth, density, windowWidth)
    }

    private fun buildOverlayBar(metrics: FloatingWindowGeometry.OverlayMetrics): LinearLayout {
        fun circleBackground() = GradientDrawable().apply {
            shape = GradientDrawable.OVAL
            setColor(Color.argb(102, 255, 255, 255))
        }
        fun iconButton(icon: Int, description: String, action: () -> Unit) =
            ImageButton(appContext).apply {
                setImageResource(icon)
                imageTintList = ColorStateList.valueOf(Color.WHITE)
                background = circleBackground()
                scaleType = ImageView.ScaleType.FIT_CENTER
                contentDescription = description
                setOnClickListener { action() }
            }

        val bar = LinearLayout(appContext).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(6), 0, dp(6), 0)
            background = overlayBarBackground(metrics.actionBarHeight)
            elevation = dp(8).toFloat()
        }
        val home = iconButton(R.drawable.ic_window_home, "手机主页") {
            bridge.manager.sendWindowKey(com.ucar.vehiclesdk.UCarCommon.KeyCodeType.KEY_CODE_MAIN)
        }
        addOverlayButton(bar, home, metrics, first = true)
        val back = iconButton(R.drawable.ic_arrow_back_white, "手机返回") {
            bridge.manager.sendWindowKey(com.ucar.vehiclesdk.UCarCommon.KeyCodeType.KEY_CODE_BACK)
        }
        addOverlayButton(bar, back, metrics, first = false)
        addMirrorModeSwitcher(bar, metrics)
        val expand = iconButton(R.drawable.ic_window_expand, "全屏") {
            if (canExpandCurrentApp()) requestWindowToFullscreen()
        }.also {
            val canSwitchMode = canExpandCurrentApp()
            it.isEnabled = canSwitchMode
            it.alpha = if (canSwitchMode) 1f else 0.35f
            expandButton = it
        }
        addOverlayButton(bar, expand, metrics, first = false)
        val close = iconButton(R.drawable.ic_close_white, "收起") {
            minimizeOverlayToCapsule()
        }
        addOverlayButton(bar, close, metrics, first = false)

        val slop = ViewConfiguration.get(appContext).scaledTouchSlop
        var downX = 0f
        var downY = 0f
        var startX = 0
        var startY = 0
        var moved = false
        val dragTouch = View.OnTouchListener { target, event ->
            val params = overlayParams ?: return@OnTouchListener false
            val button = target !== bar && target.isClickable
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    cancelOverlayBarCollapse()
                    downX = event.rawX
                    downY = event.rawY
                    startX = params.x
                    startY = params.y
                    moved = false
                    // Buttons keep the normal touch stream so a tap still clicks; the bar itself
                    // consumes touches for drag/tap-to-expand.
                    !button
                }
                MotionEvent.ACTION_MOVE -> {
                    val dx = event.rawX - downX
                    val dy = event.rawY - downY
                    if (kotlin.math.abs(dx) > slop || kotlin.math.abs(dy) > slop) moved = true
                    if (moved) {
                        target.isPressed = false
                        params.x = startX + dx.toInt()
                        params.y = startY + dy.toInt()
                        clampOverlay()
                    }
                    moved
                }
                MotionEvent.ACTION_UP -> {
                    if (moved) {
                        saveOverlayPosition(params)
                    } else if (!button && canExpandCurrentApp()) {
                        requestWindowToFullscreen()
                    }
                    scheduleOverlayBarCollapse()
                    !button || moved
                }
                MotionEvent.ACTION_CANCEL -> {
                    if (moved) saveOverlayPosition(params)
                    scheduleOverlayBarCollapse()
                    moved
                }
                else -> false
            }
        }
        bar.isClickable = true
        bar.setOnTouchListener(dragTouch)
        for (index in 0 until bar.childCount) {
            val child = bar.getChildAt(index)
            child.setOnTouchListener(dragTouch)
            if (child is ViewGroup) {
                for (inner in 0 until child.childCount) {
                    child.getChildAt(inner).setOnTouchListener(dragTouch)
                }
            }
        }
        return bar
    }

    private fun overlayBarBackground(height: Int) = GradientDrawable().apply {
        setColor(Color.argb(179, 0, 0, 0))
        setStroke(dp(1), Color.argb(38, 255, 255, 255))
        cornerRadius = min(dp(24).toFloat(), height / 2f)
    }

    private fun roundedOutline(radius: Int) = object : ViewOutlineProvider() {
        override fun getOutline(view: View, outline: Outline) {
            outline.setRoundRect(
                0,
                0,
                view.width,
                view.height,
                radius.toFloat(),
            )
        }
    }

    private fun buildCollapsedOverlayHandle(
        metrics: FloatingWindowGeometry.OverlayMetrics,
    ): LinearLayout {
        val handle = LinearLayout(appContext).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER
            visibility = View.GONE
            alpha = 0f
            contentDescription = "展开操作栏"
        }
        updateCollapsedOverlayHandleMetrics(handle, metrics)

        val slop = ViewConfiguration.get(appContext).scaledTouchSlop
        var downX = 0f
        var downY = 0f
        var startX = 0
        var startY = 0
        var moved = false
        handle.setOnTouchListener { _, event ->
            val params = overlayParams ?: return@setOnTouchListener false
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    downX = event.rawX
                    downY = event.rawY
                    startX = params.x
                    startY = params.y
                    moved = false
                    true
                }
                MotionEvent.ACTION_MOVE -> {
                    val dx = event.rawX - downX
                    val dy = event.rawY - downY
                    if (kotlin.math.abs(dx) > slop || kotlin.math.abs(dy) > slop) moved = true
                    if (moved) {
                        params.x = startX + dx.toInt()
                        params.y = startY + dy.toInt()
                        clampOverlay()
                    }
                    true
                }
                MotionEvent.ACTION_UP -> {
                    if (moved) saveOverlayPosition(params) else expandOverlayBar()
                    true
                }
                MotionEvent.ACTION_CANCEL -> {
                    if (moved) saveOverlayPosition(params)
                    true
                }
                else -> false
            }
        }
        return handle
    }

    private fun updateCollapsedOverlayHandleMetrics(
        handle: LinearLayout,
        metrics: FloatingWindowGeometry.OverlayMetrics,
    ) {
        // Match the reference handle's low-contrast treatment, but keep the three dots:
        // a flat 20% black capsule with no outline or heavy elevation around it.
        val height = minOf(metrics.actionBarHeight, dp(18)).coerceAtLeast(dp(12))
        val width = (height * 2.3f).roundToInt().coerceAtLeast(dp(40))
        handle.layoutParams = FrameLayout.LayoutParams(
            width,
            height,
            Gravity.TOP or Gravity.CENTER_HORIZONTAL,
        ).apply {
            topMargin = dp(10)
        }
        handle.background = GradientDrawable().apply {
            setColor(Color.argb(51, 0, 0, 0))
            cornerRadius = height / 2f
        }
        handle.removeAllViews()
        val dotSize = maxOf(dp(2), (height * 0.14f).roundToInt())
        val dotGap = maxOf(dp(1), (dotSize * 0.85f).roundToInt())
        repeat(3) { index ->
            handle.addView(
                View(appContext).apply {
                    background = GradientDrawable().apply {
                        shape = GradientDrawable.OVAL
                        setColor(Color.argb(210, 255, 255, 255))
                    }
                    importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
                },
                LinearLayout.LayoutParams(dotSize, dotSize).apply {
                    if (index > 0) marginStart = dotGap
                },
            )
        }
    }

    private fun buildBottomHomeHandle(
        metrics: FloatingWindowGeometry.OverlayMetrics,
    ): FrameLayout {
        val line = View(appContext).apply {
            elevation = dp(3).toFloat()
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
        }
        val handle = FrameLayout(appContext).apply {
            clipChildren = false
            clipToPadding = false
            contentDescription = "上滑回主页"
            addView(line)
        }
        updateBottomHomeHandleMetrics(handle, line, metrics)

        var downX = 0f
        var downY = 0f
        var tracking = false
        handle.setOnTouchListener { _, event ->
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    downX = event.rawX
                    downY = event.rawY
                    tracking = true
                    line.animate().cancel()
                    line.translationY = 0f
                    true
                }
                MotionEvent.ACTION_MOVE -> {
                    if (tracking) {
                        val lift = (downY - event.rawY).coerceAtLeast(0f)
                        val limit = bottomHomeSwipeThreshold().toFloat()
                        line.translationY = -min(lift, limit)
                    }
                    true
                }
                MotionEvent.ACTION_UP -> {
                    val dy = downY - event.rawY
                    val dx = kotlin.math.abs(event.rawX - downX)
                    line.animate().translationY(0f).setDuration(120L).start()
                    if (tracking && dy >= bottomHomeSwipeThreshold() && dy > dx) {
                        triggerHomeFromBottomSwipe()
                    }
                    tracking = false
                    true
                }
                MotionEvent.ACTION_CANCEL -> {
                    line.animate().translationY(0f).setDuration(120L).start()
                    tracking = false
                    true
                }
                else -> false
            }
        }
        return handle
    }

    private fun updateBottomHomeHandleMetrics(
        handle: FrameLayout,
        line: View,
        metrics: FloatingWindowGeometry.OverlayMetrics,
    ) {
        val chromeSize = metrics.chromeSize
        val touchWidth = (chromeSize * 0.62f).roundToInt().coerceAtLeast(1)
        val touchHeight = maxOf(dp(20), (chromeSize * 0.14f).roundToInt())
        handle.layoutParams = FrameLayout.LayoutParams(
            touchWidth,
            touchHeight,
            Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL,
        )
        val lineWidth = (chromeSize * 0.28f).roundToInt().coerceAtLeast(1)
        val lineHeight = maxOf(dp(1), (chromeSize * 0.008f).roundToInt())
        line.layoutParams = FrameLayout.LayoutParams(
            lineWidth,
            lineHeight,
            Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL,
        ).apply {
            bottomMargin = maxOf(dp(1), (chromeSize * 0.03f).roundToInt())
        }
        line.background = GradientDrawable().apply {
            cornerRadius = lineHeight / 2f
            setColor(Color.argb(225, 245, 247, 250))
            setStroke(1, Color.argb(70, 0, 0, 0))
        }
    }

    private fun bottomHomeSwipeThreshold(): Int =
        maxOf(
            ViewConfiguration.get(appContext).scaledTouchSlop * 2,
            (overlayMetrics().chromeSize * 0.10f).roundToInt(),
        ).coerceAtLeast(1)

    private fun triggerHomeFromBottomSwipe() {
        AppLog.i("ICCOA floating window swipe up -> home")
        bridge.manager.sendWindowKey(com.ucar.vehiclesdk.UCarCommon.KeyCodeType.KEY_CODE_MAIN)
    }

    private fun expandOverlayBar(animate: Boolean = true) {
        val bar = overlayBar ?: return
        val handle = overlayHandle ?: return
        overlayBarCollapsed = false
        main.removeCallbacks(collapseOverlayBarRunnable)
        bar.animate().cancel()
        handle.animate().cancel()
        if (animate) {
            bar.visibility = View.VISIBLE
            bar.alpha = 0f
            bar.animate().alpha(1f).setDuration(180L).start()
            handle.animate().alpha(0f).setDuration(120L).withEndAction {
                if (!overlayBarCollapsed && overlayHandle === handle) {
                    handle.visibility = View.GONE
                    handle.alpha = 1f
                }
            }.start()
        } else {
            bar.visibility = View.VISIBLE
            bar.alpha = 1f
            handle.visibility = View.GONE
            handle.alpha = 0f
        }
        scheduleOverlayBarCollapse()
    }

    private fun collapseOverlayBar() {
        if (overlayRoot == null || overlayBarCollapsed) return
        val bar = overlayBar ?: return
        val handle = overlayHandle ?: return
        overlayBarCollapsed = true
        hideMirrorModeDropdown()
        main.removeCallbacks(collapseOverlayBarRunnable)
        bar.animate().cancel()
        handle.animate().cancel()
        bar.animate().alpha(0f).setDuration(160L).withEndAction {
            if (overlayBarCollapsed && overlayBar === bar) bar.visibility = View.GONE
        }.start()
        handle.visibility = View.VISIBLE
        handle.alpha = 0f
        handle.animate().alpha(1f).setDuration(180L).start()
    }

    private fun scheduleOverlayBarCollapse() {
        main.removeCallbacks(collapseOverlayBarRunnable)
        if (overlayRoot != null && overlayBar != null && !overlayBarCollapsed) {
            main.postDelayed(collapseOverlayBarRunnable, OVERLAY_BAR_IDLE_MS)
        }
    }

    private fun cancelOverlayBarCollapse() {
        main.removeCallbacks(collapseOverlayBarRunnable)
    }

    private fun addOverlayButton(
        bar: LinearLayout,
        button: ImageButton,
        metrics: FloatingWindowGeometry.OverlayMetrics,
        first: Boolean,
    ) {
        button.layoutParams = LinearLayout.LayoutParams(
            metrics.buttonSize,
            metrics.buttonSize,
        ).apply {
            if (!first) marginStart = metrics.buttonGap
        }
        val padding = (metrics.buttonSize * 0.2f).toInt().coerceAtLeast(1)
        button.setPadding(padding, padding, padding, padding)
        bar.addView(button)
    }

    private fun addMirrorModeSwitcher(
        bar: LinearLayout,
        metrics: FloatingWindowGeometry.OverlayMetrics,
    ) {
        val switcher = TextView(appContext).apply {
            gravity = Gravity.CENTER
            setTextColor(Color.WHITE)
            includeFontPadding = false
            isClickable = true
            isFocusable = true
            visibility = View.GONE
            maxLines = 1
            contentDescription = "切换镜像或极简"
            setOnClickListener { toggleMirrorModeDropdown() }
        }
        bar.addView(switcher)
        mirrorModeSwitcher = switcher
        applyMirrorModeSwitcherMetrics(metrics)
        refreshMirrorModeSwitcher()
    }

    private fun switchMirrorLauncher(simple: Boolean) {
        if (!bridge.manager.canSwitchMirrorLauncher()) return
        if (bridge.manager.isSimpleLauncherActive == simple) return
        val sent = bridge.manager.switchMirrorLauncher(simple)
        AppLog.i("ICCOA mirror launcher switch simple=$simple sent=$sent")
        if (sent) refreshMirrorModeSwitcher()
        hideMirrorModeDropdown()
    }

    private fun refreshMirrorModeSwitcher() {
        val switcher = mirrorModeSwitcher ?: return
        val show = bridge.manager.canSwitchMirrorLauncher()
        switcher.visibility = if (show) View.VISIBLE else View.GONE
        if (!show) {
            hideMirrorModeDropdown()
            return
        }
        val simple = bridge.manager.isSimpleLauncherActive
        switcher.text = "${MirrorLauncherPolicy.label(simple)} ▾"
        switcher.contentDescription = "当前${MirrorLauncherPolicy.label(simple)}，点击切换"
        styleMirrorModeChip(switcher, selected = true, compact = true)
        styleMirrorModeChip(mirrorModeMirror, selected = !simple)
        styleMirrorModeChip(mirrorModeSimple, selected = simple)
        overlayBar?.let { applyMirrorModeSwitcherMetrics(overlayMetrics()) }
    }

    private fun toggleMirrorModeDropdown() {
        if (mirrorModeDropdown?.visibility == View.VISIBLE) {
            hideMirrorModeDropdown()
        } else {
            showMirrorModeDropdown()
        }
        scheduleOverlayBarCollapse()
    }

    private fun showMirrorModeDropdown() {
        val root = overlayRoot ?: return
        val switcher = mirrorModeSwitcher ?: return
        if (!bridge.manager.canSwitchMirrorLauncher()) return
        val dropdown = mirrorModeDropdown ?: buildMirrorModeDropdown().also {
            root.addView(it)
            mirrorModeDropdown = it
        }
        refreshMirrorModeSwitcher()
        dropdown.visibility = View.VISIBLE
        dropdown.bringToFront()
        root.post {
            val rootLoc = IntArray(2)
            val switchLoc = IntArray(2)
            root.getLocationOnScreen(rootLoc)
            switcher.getLocationOnScreen(switchLoc)
            dropdown.measure(
                View.MeasureSpec.makeMeasureSpec(root.width, View.MeasureSpec.AT_MOST),
                View.MeasureSpec.makeMeasureSpec(root.height, View.MeasureSpec.AT_MOST),
            )
            val width = dropdown.measuredWidth.coerceAtLeast(switcher.width)
            val height = dropdown.measuredHeight
            val x = (switchLoc[0] - rootLoc[0]).coerceIn(0, (root.width - width).coerceAtLeast(0))
            val below = switchLoc[1] - rootLoc[1] + switcher.height + dp(4)
            val y = if (below + height <= root.height) {
                below
            } else {
                (switchLoc[1] - rootLoc[1] - height - dp(4)).coerceAtLeast(0)
            }
            dropdown.layoutParams = FrameLayout.LayoutParams(width, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                leftMargin = x
                topMargin = y
            }
        }
        cancelOverlayBarCollapse()
    }

    private fun hideMirrorModeDropdown() {
        mirrorModeDropdown?.visibility = View.GONE
    }

    private fun buildMirrorModeDropdown(): LinearLayout {
        fun modeItem(simple: Boolean) = TextView(appContext).apply {
            text = MirrorLauncherPolicy.label(simple)
            gravity = Gravity.CENTER
            includeFontPadding = false
            isClickable = true
            isFocusable = true
            contentDescription = MirrorLauncherPolicy.label(simple)
            setOnClickListener { switchMirrorLauncher(simple) }
        }
        val mirror = modeItem(false)
        val simple = modeItem(true)
        mirrorModeMirror = mirror
        mirrorModeSimple = simple
        return LinearLayout(appContext).apply {
            orientation = LinearLayout.VERTICAL
            visibility = View.GONE
            elevation = dp(10).toFloat()
            background = GradientDrawable().apply {
                cornerRadius = dp(12).toFloat()
                setColor(Color.argb(230, 20, 24, 32))
                setStroke(dp(1), Color.argb(50, 255, 255, 255))
            }
            addView(mirror, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
            addView(simple, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        }
    }

    private fun applyMirrorModeSwitcherMetrics(metrics: FloatingWindowGeometry.OverlayMetrics) {
        val switcher = mirrorModeSwitcher ?: return
        val chipHeight = (metrics.buttonSize * 0.78f).roundToInt().coerceAtLeast(dp(16))
        switcher.layoutParams = LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.WRAP_CONTENT,
            chipHeight,
        ).apply {
            marginStart = metrics.buttonGap
            gravity = Gravity.CENTER_VERTICAL
        }
        val chipTextSize = chipHeight * 0.42f
        switcher.setTextSize(TypedValue.COMPLEX_UNIT_PX, chipTextSize)
        switcher.setPadding(dp(6), 0, dp(6), 0)
        styleMirrorModeChip(switcher, selected = true, compact = true)
        applyMirrorModeDropdownMetrics(chipHeight, chipTextSize)
    }

    private fun applyMirrorModeDropdownMetrics(chipHeight: Int, chipTextSize: Float) {
        val dropdown = mirrorModeDropdown ?: return
        dropdown.background = GradientDrawable().apply {
            cornerRadius = (chipHeight / 2f).coerceAtLeast(dp(8).toFloat())
            setColor(Color.argb(230, 20, 24, 32))
            setStroke(dp(1), Color.argb(50, 255, 255, 255))
        }
        listOf(mirrorModeMirror, mirrorModeSimple).forEach { chip ->
            chip ?: return@forEach
            chip.layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                chipHeight,
            )
            chip.setTextSize(TypedValue.COMPLEX_UNIT_PX, chipTextSize)
            chip.setPadding(dp(8), 0, dp(8), 0)
        }
    }

    private fun styleMirrorModeChip(
        chip: TextView?,
        selected: Boolean,
        compact: Boolean = false,
    ) {
        chip ?: return
        val radius = if (compact) {
            (chip.layoutParams?.height?.takeIf { it > 0 } ?: dp(18)) / 2f
        } else {
            dp(12).toFloat()
        }
        chip.background = GradientDrawable().apply {
            cornerRadius = radius
            setColor(if (selected) Color.argb(180, 255, 255, 255) else Color.TRANSPARENT)
        }
        chip.setTextColor(if (selected) Color.rgb(16, 23, 34) else Color.WHITE)
        chip.alpha = if (selected) 1f else 0.8f
    }

    private fun updateOverlayBarMetrics(
        bar: LinearLayout,
        metrics: FloatingWindowGeometry.OverlayMetrics,
    ) {
        bar.layoutParams = (bar.layoutParams as? FrameLayout.LayoutParams)?.apply {
            height = metrics.actionBarHeight
        } ?: return
        bar.background = overlayBarBackground(metrics.actionBarHeight)
        for (index in 0 until bar.childCount) {
            val child = bar.getChildAt(index)
            if (child === mirrorModeSwitcher) {
                applyMirrorModeSwitcherMetrics(metrics)
                continue
            }
            val button = child as? ImageButton ?: continue
            button.layoutParams = LinearLayout.LayoutParams(
                metrics.buttonSize,
                metrics.buttonSize,
            ).apply {
                if (index > 0) marginStart = metrics.buttonGap
            }
            val padding = (metrics.buttonSize * 0.2f).toInt().coerceAtLeast(1)
            button.setPadding(padding, padding, padding, padding)
        }
        refreshMirrorModeSwitcher()
    }

    private fun saveOverlayPosition(params: WindowManager.LayoutParams) {
        prefs.edit().putInt("x", params.x).putInt("y", params.y).apply()
    }

    private fun layoutContentSize(): Pair<Int, Int> {
        val mode = bridge.manager.chosenMode
        if (mode == ProjectionMode.WINDOW_APP || mode == ProjectionMode.MIRROR_BIT) {
            if (expectedWidth > 0 && expectedHeight > 0) {
                return expectedWidth to expectedHeight
            }
            if (mode == ProjectionMode.WINDOW_APP) {
                bridge.manager.fusion.state.value.windowSize?.let {
                    if (it.first > 0 && it.second > 0) return it
                }
            }
            return IccoaManager.SMALL_WINDOW_DISPLAY_WIDTH to
                IccoaManager.SMALL_WINDOW_DISPLAY_HEIGHT
        }
        if (expectedWidth > 0 && expectedHeight > 0) return expectedWidth to expectedHeight
        if (bridge.videoWidth > 0 && bridge.videoHeight > 0) {
            return bridge.videoWidth to bridge.videoHeight
        }
        return 16 to 9
    }

    private fun updateOverlaySize() {
        val root = overlayRoot ?: return
        val params = overlayParams ?: return
        val metrics = overlayMetrics()
        if (params.width != metrics.contentWidth || params.height != metrics.contentHeight) {
            params.width = metrics.contentWidth
            params.height = metrics.contentHeight
            overlayBar?.let { updateOverlayBarMetrics(it, metrics) }
            overlayHandle?.let { updateCollapsedOverlayHandleMetrics(it, metrics) }
            overlayBottomHandle?.let { handle ->
                (handle.getChildAt(0))?.let { updateBottomHomeHandleMetrics(handle, it, metrics) }
            }
            runCatching { windowManager.updateViewLayout(root, params) }
            clampOverlay()
        }
    }

    private fun clampOverlay() {
        val root = overlayRoot ?: return
        val params = overlayParams ?: return
        val dm = appContext.resources.displayMetrics
        params.x = params.x.coerceIn(0, (dm.widthPixels - params.width).coerceAtLeast(0))
        params.y = params.y.coerceIn(0, (dm.heightPixels - params.height).coerceAtLeast(0))
        runCatching { windowManager.updateViewLayout(root, params) }
    }

    private fun requestDisplayModeToggle() {
        if (currentDevice.isBlank() || currentApp < 0) return
        val sent = bridge.manager.changeAppDisplayMode(currentDevice, currentApp)
        AppLog.i(
            "ICCOA host request display mode toggle app=$currentApp device=$currentDevice sent=$sent",
        )
    }

    private fun canExpandCurrentApp(): Boolean = ClassicWindowPolicy.canExpand(
        allowedSwitchMode = allowedSwitchMode,
        nativeFullscreen = displayModeName.contains("FULLSCREEN"),
        rejected = currentApp in fullscreenRejectedApps,
    )

    private fun requestWindowToFullscreen() {
        val appId = currentApp
        if (appId < 0 || !canExpandCurrentApp() ||
            fullscreenTogglePendingApp == appId
        ) return
        if (displayModeName.contains("FULLSCREEN")) {
            // The phone already produces a fullscreen stream for this app; enlarge locally
            // instead of asking the phone to switch modes (which unsupported apps toast on).
            updateUserRequestedFullscreen(true)
            expandedNativeFullscreen = true
            fullscreenTogglePendingApp = -1
            main.removeCallbacks(fullscreenToggleTimeoutRunnable)
            AppLog.i("ICCOA expand native fullscreen stream locally app=$appId")
            syncHost()
            return
        }
        updateUserRequestedFullscreen(true)
        expandedNativeFullscreen = false
        fullscreenTogglePendingApp = appId
        main.removeCallbacks(fullscreenToggleTimeoutRunnable)
        main.postDelayed(fullscreenToggleTimeoutRunnable, FULLSCREEN_TOGGLE_TIMEOUT_MS)
        requestDisplayModeToggle()
    }

    /**
     * Window -> classic requires a fresh SDK work-mode negotiation. Keep the current floating
     * window on screen with its last rendered frame until the new classic stream is ready.
     */
    fun beginClassicReconnect() {
        if (classicTransitionActive || bridge.manager.chosenMode != ProjectionMode.WINDOW_APP) return
        cancelHostTransition("classic-reconnect")
        val host: ViewGroup = overlayRoot ?: parentRef?.get() ?: return
        classicTransitionActive = true
        classicTransitionStartedAt = SystemClock.elapsedRealtime()
        classicTransitionFrameCheck = false
        updateUserRequestedFullscreen(false)
        expandedNativeFullscreen = false
        fullscreenTogglePendingApp = -1
        main.removeCallbacks(fullscreenToggleTimeoutRunnable)
        cancelPendingRebind()
        cancelOverlayBarCollapse()
        overlayBar?.animate()?.cancel()
        overlayHandle?.animate()?.cancel()
        overlayBar?.visibility = View.INVISIBLE
        overlayHandle?.visibility = View.INVISIBLE
        overlayBottomHandle?.visibility = View.INVISIBLE
        removeReturnButton()

        val layer = FrameLayout(appContext).apply {
            isClickable = true
            isFocusable = true
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
        }
        val label = TextView(appContext).apply {
            text = appContext.getString(R.string.iccoa_switching_classic)
            setTextColor(Color.WHITE)
            textSize = 13f
            gravity = Gravity.CENTER
            setPadding(dp(14), dp(8), dp(14), dp(8))
            background = GradientDrawable().apply {
                cornerRadius = dp(20).toFloat()
                setColor(Color.argb(200, 0, 0, 0))
                setStroke(dp(1), Color.argb(55, 255, 255, 255))
            }
        }
        layer.addView(
            label,
            FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT,
                Gravity.CENTER,
            ),
        )
        host.addView(layer, FrameLayout.LayoutParams(-1, -1))
        classicTransitionLayer = layer
        captureClassicTransitionSnapshot()
        main.removeCallbacks(classicTransitionTicker)
        main.postDelayed(classicTransitionTicker, 120L)
        AppLog.i("ICCOA classic transition begin; holding current floating window")
    }

    private fun captureClassicTransitionSnapshot() {
        val useSurface = overlayRoot != null
        val surfaceView = view as? SurfaceView
        val activity = activityRef?.get()
        val width: Int
        val height: Int
        if (useSurface) {
            width = surfaceView?.width ?: 0
            height = surfaceView?.height ?: 0
        } else {
            val decor = activity?.window?.decorView
            width = decor?.width ?: 0
            height = decor?.height ?: 0
        }
        if ((useSurface && surfaceView == null) || (!useSurface && activity == null) ||
            width <= 0 || height <= 0
        ) return
        val bitmap = runCatching {
            Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
        }.getOrNull() ?: return
        val listener = PixelCopy.OnPixelCopyFinishedListener { result ->
            val layer = classicTransitionLayer
            if (result == PixelCopy.SUCCESS && classicTransitionActive &&
                classicTransitionSnapshot == null && layer != null
            ) {
                val image = ImageView(appContext).apply {
                    scaleType = ImageView.ScaleType.FIT_XY
                    setImageBitmap(bitmap)
                    importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
                }
                classicTransitionSnapshot = image
                layer.addView(
                    image,
                    0,
                    FrameLayout.LayoutParams(-1, -1),
                )
            } else if (!bitmap.isRecycled) {
                bitmap.recycle()
            }
        }
        try {
            if (useSurface) {
                PixelCopy.request(surfaceView!!, bitmap, listener, main)
            } else {
                PixelCopy.request(activity!!.window, bitmap, listener, main)
            }
        } catch (t: Throwable) {
            bitmap.recycle()
            AppLog.w("ICCOA classic transition snapshot failed: $t")
        }
    }

    private fun checkClassicTransitionFrame() {
        if (!classicTransitionActive || classicTransitionFrameCheck) return
        val surfaceView = view as? SurfaceView
        val width = surfaceView?.width ?: 0
        val height = surfaceView?.height ?: 0
        if (surfaceView == null || width <= 0 || height <= 0) {
            main.removeCallbacks(classicTransitionTicker)
            main.postDelayed(classicTransitionTicker, 120L)
            return
        }
        val bitmap = runCatching {
            Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
        }.getOrNull()
        if (bitmap == null) {
            main.removeCallbacks(classicTransitionTicker)
            main.postDelayed(classicTransitionTicker, 120L)
            return
        }
        classicTransitionFrameCheck = true
        val listener = PixelCopy.OnPixelCopyFinishedListener { result ->
            classicTransitionFrameCheck = false
            var hasPicture = false
            if (classicTransitionActive && result == PixelCopy.SUCCESS) {
                val pixels = IntArray(width * height)
                bitmap.getPixels(pixels, 0, width, 0, 0, width, height)
                hasPicture = RecoveryPolicy.hasPicture(pixels)
            }
            if (!bitmap.isRecycled) bitmap.recycle()
            if (hasPicture) {
                AppLog.i("ICCOA classic transition first frame ready")
                finishClassicTransition("first-frame")
            } else if (classicTransitionActive) {
                main.removeCallbacks(classicTransitionTicker)
                main.postDelayed(classicTransitionTicker, 120L)
            }
        }
        try {
            PixelCopy.request(surfaceView, bitmap, listener, main)
        } catch (t: Throwable) {
            classicTransitionFrameCheck = false
            bitmap.recycle()
            AppLog.w("ICCOA classic transition frame check failed: $t")
            main.removeCallbacks(classicTransitionTicker)
            main.postDelayed(classicTransitionTicker, 120L)
        }
    }

    private fun finishClassicTransition(reason: String) {
        if (!classicTransitionActive) return
        val elapsed = SystemClock.elapsedRealtime() - classicTransitionStartedAt
        AppLog.i("ICCOA classic transition finish reason=$reason elapsed=${elapsed}ms")
        val hadOverlay = overlayRoot != null
        removeClassicTransitionLayer()
        if (hadOverlay) removeOverlay()
        syncHost()
    }

    private fun removeClassicTransitionLayer() {
        main.removeCallbacks(classicTransitionTicker)
        classicTransitionActive = false
        classicTransitionFrameCheck = false
        val layer = classicTransitionLayer
        if (layer != null && layer.parent is ViewGroup) {
            (layer.parent as ViewGroup).removeView(layer)
        }
        classicTransitionLayer = null
        classicTransitionSnapshot = null
    }

    fun returnToWindow() {
        val mode = bridge.manager.chosenMode
        if (mode != ProjectionMode.WINDOW_APP && mode != ProjectionMode.MIRROR_BIT) return
        if (!ClassicWindowPolicy.canReturnLocally(
                expandedNativeFullscreen,
                allowedSwitchMode,
            )
        ) return
        val restorePhoneWindow = MirrorWindowPolicy.shouldTogglePhoneBackToWindow(
            chosenMode = mode,
            currentModeName = displayModeName,
            lastWindowModeName = lastWindowModeName,
            allowedSwitchMode = allowedSwitchMode,
        )
        if (expandedNativeFullscreen) {
            updateUserRequestedFullscreen(false)
            expandedNativeFullscreen = false
            AppLog.i("ICCOA return native fullscreen stream to floating window")
            if (restorePhoneWindow) requestDisplayModeToggle()
            syncHost()
            return
        }
        if (!allowedSwitchMode) return
        updateUserRequestedFullscreen(false)
        fullscreenTogglePendingApp = -1
        main.removeCallbacks(fullscreenToggleTimeoutRunnable)
        requestDisplayModeToggle()
        syncHost()
    }

    private fun updateUserRequestedFullscreen(value: Boolean) {
        if (userRequestedFullscreen == value) return
        userRequestedFullscreen = value
        onUserRequestedFullscreenChanged?.invoke(value)
    }

    private fun sessionConnected(): Boolean =
        bridge.manager.isSessionActive &&
            bridge.state.value.phase ==
            com.andrerinas.openheadunit.connection.IcocaLinkState.Phase.Connected

    fun onSessionEnded() {
        cancelHostTransition("session-ended")
        setTouchGuard(false, null)
        touchGuardGesture = false
        fusionAppListOpen = false
        fusionHasApp = false
        displayRecoveryWasActive = false
        displayRecoveryRetries = 0
        overlayMinimized = false
        removeCapsule()
        if (overlayRoot != null) removeOverlay()
        if (classicTransitionActive) return
        syncHost()
    }

    private fun canKeepMinimizedCapsule(): Boolean {
        if (!sessionConnected() || !AppPermissions.isOverlayGranted(appContext)) return false
        val mode = bridge.manager.chosenMode
        return mode == ProjectionMode.WINDOW_APP || mode == ProjectionMode.MIRROR_BIT
    }

    private fun minimizeOverlayToCapsule() {
        if (overlayRoot == null && !viewInOverlay) return
        overlayParams?.let { params ->
            saveOverlayPosition(params)
            overlayCapsuleAnchorX = params.x
            overlayCapsuleAnchorY = params.y
            overlayCapsuleAnchorWidth =
                if (params.width > 0) params.width else overlayRoot?.width ?: 0
            overlayCapsuleAnchorHeight =
                if (params.height > 0) params.height else overlayRoot?.height ?: 0
            overlayCapsuleDockRight = OverlayCapsulePolicy.dockRight(
                windowX = overlayCapsuleAnchorX,
                windowWidth = overlayCapsuleAnchorWidth,
                screenWidth = appContext.resources.displayMetrics.widthPixels,
            )
        }
        overlayMinimized = true
        AppLog.i(
            "ICCOA floating window minimize mode=${bridge.manager.chosenMode} " +
                "app=$currentApp",
        )
        removeOverlay()
        showCapsule()
        updateReturnButton()
    }

    private fun restoreOverlayFromCapsule() {
        overlayMinimized = false
        removeCapsule()
        AppLog.i("ICCOA floating window restore from capsule app=$currentApp")
        syncHost()
    }

    private fun showCapsule() {
        if (!canKeepMinimizedCapsule()) {
            overlayMinimized = false
            removeCapsule()
            return
        }
        val existing = overlayCapsule
        if (existing != null) {
            updateCapsuleContent()
            resizeCapsuleToContent(keepCenter = true)
            return
        }
        val padding = dp(12)
        val iconSize = dp(28)
        val closeSize = dp(22)
        val mediaSize = dp(26)
        val capsule = LinearLayout(appContext).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(10), dp(6), dp(10), dp(6))
            background = ContextCompat.getDrawable(appContext, R.drawable.bg_capsule_card)
            elevation = dp(2).toFloat()
            contentDescription = "展开悬浮窗"
        }
        val infoRow = LinearLayout(appContext).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT,
                LinearLayout.LayoutParams.WRAP_CONTENT,
            )
        }
        val iconHost = FrameLayout(appContext).apply {
            layoutParams = LinearLayout.LayoutParams(iconSize, iconSize)
        }
        val icon = ImageView(appContext).apply {
            scaleType = ImageView.ScaleType.CENTER_CROP
            layoutParams = FrameLayout.LayoutParams(iconSize, iconSize)
            clipToOutline = true
            outlineProvider = object : ViewOutlineProvider() {
                override fun getOutline(view: View, outline: Outline) {
                    outline.setRoundRect(0, 0, view.width, view.height, view.width / 4f)
                }
            }
        }
        val smallIcon = ImageView(appContext).apply {
            scaleType = ImageView.ScaleType.CENTER_CROP
            visibility = View.GONE
            layoutParams = FrameLayout.LayoutParams(dp(14), dp(14), Gravity.BOTTOM or Gravity.END)
            clipToOutline = true
            outlineProvider = object : ViewOutlineProvider() {
                override fun getOutline(view: View, outline: Outline) {
                    outline.setOval(0, 0, view.width, view.height)
                }
            }
        }
        iconHost.addView(icon)
        iconHost.addView(smallIcon)
        val titleMaxWidth = capsuleTitleMaxWidth()
        val titles = LinearLayout(appContext).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT,
                LinearLayout.LayoutParams.WRAP_CONTENT,
            ).apply {
                marginStart = dp(8)
                marginEnd = dp(8)
            }
        }
        val label = TextView(appContext).apply {
            setTextColor(Color.rgb(17, 17, 17))
            textSize = 14f
            typeface = android.graphics.Typeface.DEFAULT_BOLD
            maxLines = 1
            maxWidth = titleMaxWidth
            ellipsize = android.text.TextUtils.TruncateAt.END
        }
        val subtitle = TextView(appContext).apply {
            setTextColor(Color.rgb(102, 102, 102))
            textSize = 12f
            maxLines = 1
            maxWidth = titleMaxWidth
            ellipsize = android.text.TextUtils.TruncateAt.END
            visibility = View.GONE
        }
        titles.addView(label)
        titles.addView(subtitle)
        val divider = View(appContext).apply {
            setBackgroundColor(Color.argb(40, 0, 0, 0))
            layoutParams = LinearLayout.LayoutParams(dp(1), dp(16))
        }
        val close = ImageButton(appContext).apply {
            setImageResource(R.drawable.ic_capsule_close)
            background = ContextCompat.getDrawable(appContext, R.drawable.bg_capsule_close)
            scaleType = ImageView.ScaleType.CENTER_INSIDE
            contentDescription = "关闭悬浮窗"
            setPadding(dp(3), dp(3), dp(3), dp(3))
            layoutParams = LinearLayout.LayoutParams(closeSize, closeSize).apply {
                marginStart = dp(6)
            }
            setOnClickListener { closeCurrentWindow() }
        }
        infoRow.addView(iconHost)
        infoRow.addView(titles)
        infoRow.addView(divider)
        infoRow.addView(close)

        fun mediaButton(iconRes: Int, description: String, backgroundRes: Int, action: () -> Unit) =
            ImageButton(appContext).apply {
                setImageResource(iconRes)
                background = ContextCompat.getDrawable(appContext, backgroundRes)
                scaleType = ImageView.ScaleType.CENTER_INSIDE
                contentDescription = description
                setPadding(dp(4), dp(4), dp(4), dp(4))
                layoutParams = LinearLayout.LayoutParams(mediaSize, mediaSize)
                setOnClickListener { action() }
            }
        val prev = mediaButton(
            R.drawable.ic_capsule_media_prev,
            "上一首",
            R.drawable.bg_capsule_media,
        ) { bridge.sendMediaKey(UCarCommon.KeyCodeType.KEY_CODE_MEDIA_PREVIOUS) }
        val play = mediaButton(
            R.drawable.ic_media_play,
            "播放",
            R.drawable.bg_capsule_media_play,
        ) {
            val playing = bridge.music.value?.isPlaying == true
            bridge.sendMediaKey(
                if (playing) UCarCommon.KeyCodeType.KEY_CODE_MEDIA_PAUSE
                else UCarCommon.KeyCodeType.KEY_CODE_MEDIA_PLAY,
            )
        }
        val next = mediaButton(
            R.drawable.ic_capsule_media_next,
            "下一首",
            R.drawable.bg_capsule_media,
        ) { bridge.sendMediaKey(UCarCommon.KeyCodeType.KEY_CODE_MEDIA_NEXT) }
        val musicRow = LinearLayout(appContext).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER
            visibility = View.GONE
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT,
                LinearLayout.LayoutParams.WRAP_CONTENT,
            )
            setPadding(0, dp(6), 0, 0)
            addView(prev)
            addView(
                play,
                LinearLayout.LayoutParams(mediaSize, mediaSize).apply {
                    marginStart = dp(12)
                    marginEnd = dp(12)
                },
            )
            addView(next)
        }
        capsule.addView(infoRow)
        capsule.addView(musicRow)
        overlayCapsule = capsule
        overlayCapsuleIcon = icon
        overlayCapsuleSmallIcon = smallIcon
        overlayCapsuleLabel = label
        overlayCapsuleSubtitle = subtitle
        overlayCapsuleClose = close
        overlayCapsuleMusicRow = musicRow
        overlayCapsulePlay = play
        overlayCapsulePrev = prev
        overlayCapsuleNext = next
        updateCapsuleContent()

        val dm = appContext.resources.displayMetrics
        val capsuleWidth = measureCapsuleWidth(capsule)
        val params = WindowManager.LayoutParams(
            capsuleWidth,
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL or
                WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
            PixelFormat.TRANSLUCENT,
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            val capsuleHeight = capsule.measuredHeight.coerceAtLeast(dp(40))
            val (capsuleX, capsuleY) = capsulePositionOnLastWindow(
                capsuleWidth = capsuleWidth,
                capsuleHeight = capsuleHeight,
                screenWidth = dm.widthPixels,
                screenHeight = dm.heightPixels,
                padding = padding,
            )
            x = capsuleX
            y = capsuleY
        }
        overlayCapsuleParams = params
        bindCapsuleTouch(capsule)
        try {
            windowManager.addView(capsule, params)
        } catch (t: Throwable) {
            AppLog.w("ICCOA floating capsule add failed: $t")
            clearCapsuleRefs()
            overlayMinimized = false
            return
        }
        clampCapsule()
        capsule.post { clampCapsule() }
        AppLog.i(
            "ICCOA floating capsule shown mode=${bridge.manager.chosenMode} " +
                "x=${params.x} y=${params.y} right=$overlayCapsuleDockRight",
        )
    }

    private fun updateCapsuleContent() {
        val icon = overlayCapsuleIcon ?: return
        val label = overlayCapsuleLabel ?: return
        val subtitle = overlayCapsuleSubtitle ?: return
        val smallIcon = overlayCapsuleSmallIcon ?: return
        val musicRow = overlayCapsuleMusicRow ?: return
        val play = overlayCapsulePlay ?: return
        val fusion = bridge.manager.fusion.state.value
        val app = fusion.apps.firstOrNull { it.id == currentApp }
        val appTitle = when {
            bridge.manager.chosenMode == ProjectionMode.MIRROR_BIT &&
                bridge.manager.isSimpleLauncherActive -> "极简"
            bridge.manager.chosenMode == ProjectionMode.MIRROR_BIT -> "手机镜像"
            !app?.label.isNullOrBlank() -> app?.label.orEmpty()
            fusion.phoneName.isNotBlank() -> fusion.phoneName
            else -> "悬浮窗"
        }
        val music = bridge.music.value
        val navigation = bridge.navigation.value
        val content = OverlayCapsulePolicy.content(
            currentApp = currentApp,
            appTitle = appTitle,
            music = music?.let {
                OverlayCapsuleMusic(
                    appId = it.appId,
                    title = it.title,
                    artist = it.artistName,
                    hasCover = it.cover?.isNotEmpty() == true,
                    playing = it.isPlaying,
                    destroyed = it.isDestroyed,
                )
            },
            navigation = navigation?.let {
                OverlayCapsuleNavigation(
                    appId = navigationAppId(it),
                    navigating = it.isNavigating,
                    title1 = it.title1,
                    title2 = it.title2,
                    distance = it.distance,
                    distanceUnit = it.distanceUnit,
                    operation = it.operation,
                    where = it.where,
                )
            },
        )
        val appBitmap = when {
            currentApp >= 0 -> fusion.icons[currentApp]
            else -> fusion.phoneIcon
        } ?: fusion.phoneIcon
        icon.imageTintList = null
        icon.colorFilter = null
        when (content.kind) {
            OverlayCapsuleKind.MUSIC -> {
                val cover = decodeBitmap(music?.cover)
                if (cover != null) {
                    icon.setImageBitmap(cover)
                    icon.outlineProvider = ovalOutline()
                } else {
                    bindAppIcon(icon, appBitmap)
                }
            }
            OverlayCapsuleKind.NAVIGATION -> {
                val direction = decodeBitmap(navigation?.directionIcon)
                if (direction != null) {
                    icon.setImageBitmap(direction)
                    icon.colorFilter = ColorMatrixColorFilter(
                        ColorMatrix(
                            floatArrayOf(
                                -1f, 0f, 0f, 0f, 255f,
                                0f, -1f, 0f, 0f, 255f,
                                0f, 0f, -1f, 0f, 255f,
                                0f, 0f, 0f, 1f, 0f,
                            ),
                        ),
                    )
                    icon.outlineProvider = roundedIconOutline()
                } else {
                    icon.setImageResource(R.drawable.ic_capsule_nav)
                    icon.outlineProvider = roundedIconOutline()
                }
            }
            OverlayCapsuleKind.APP -> bindAppIcon(icon, appBitmap)
        }
        if (content.showSmallAppIcon && appBitmap != null) {
            smallIcon.setImageBitmap(appBitmap)
            smallIcon.visibility = View.VISIBLE
        } else {
            smallIcon.visibility = View.GONE
        }
        label.text = content.title
        if (content.subtitle.isNullOrBlank()) {
            subtitle.visibility = View.GONE
        } else {
            subtitle.text = content.subtitle
            subtitle.visibility = View.VISIBLE
        }
        musicRow.visibility = if (content.showMusicControls) View.VISIBLE else View.GONE
        play.setImageResource(if (content.playing) R.drawable.ic_media_pause else R.drawable.ic_media_play)
        play.contentDescription = if (content.playing) "暂停" else "播放"
        overlayCapsule?.post { resizeCapsuleToContent(keepCenter = true) }
    }

    private fun bindCapsuleTouch(capsule: LinearLayout) {
        val slop = ViewConfiguration.get(appContext).scaledTouchSlop
        var downX = 0f
        var downY = 0f
        var startX = 0
        var startY = 0
        var moved = false
        var touchingAction = false
        capsule.setOnTouchListener { _, event ->
            val params = overlayCapsuleParams ?: return@setOnTouchListener false
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    touchingAction = capsuleActionHit(event)
                    if (touchingAction) return@setOnTouchListener false
                    downX = event.rawX
                    downY = event.rawY
                    startX = params.x
                    startY = params.y
                    moved = false
                    true
                }
                MotionEvent.ACTION_MOVE -> {
                    if (touchingAction) return@setOnTouchListener false
                    val dx = event.rawX - downX
                    val dy = event.rawY - downY
                    if (kotlin.math.abs(dx) > slop || kotlin.math.abs(dy) > slop) moved = true
                    if (moved) {
                        params.x = startX + dx.toInt()
                        params.y = startY + dy.toInt()
                        clampCapsule()
                    }
                    true
                }
                MotionEvent.ACTION_UP -> {
                    if (touchingAction) {
                        touchingAction = false
                        return@setOnTouchListener false
                    }
                    if (moved) {
                        overlayCapsuleDockRight = OverlayCapsulePolicy.dockRight(
                            windowX = params.x,
                            windowWidth = capsule.width.coerceAtLeast(params.width),
                            screenWidth = appContext.resources.displayMetrics.widthPixels,
                        )
                    } else {
                        restoreOverlayFromCapsule()
                    }
                    true
                }
                MotionEvent.ACTION_CANCEL -> {
                    touchingAction = false
                    true
                }
                else -> false
            }
        }
    }

    private fun capsuleActionHit(event: MotionEvent): Boolean {
        val musicVisible = overlayCapsuleMusicRow?.visibility == View.VISIBLE
        val actions = listOf(
            overlayCapsuleClose,
            overlayCapsulePrev.takeIf { musicVisible },
            overlayCapsulePlay.takeIf { musicVisible },
            overlayCapsuleNext.takeIf { musicVisible },
        )
        return actions.any { view ->
            view != null && view.visibility == View.VISIBLE && hitView(view, event)
        }
    }

    private fun hitView(view: View, event: MotionEvent): Boolean {
        val loc = IntArray(2)
        view.getLocationOnScreen(loc)
        return event.rawX >= loc[0] && event.rawX <= loc[0] + view.width &&
            event.rawY >= loc[1] && event.rawY <= loc[1] + view.height
    }

    private fun navigationAppId(info: UCarCommon.NavigationInfo): Int =
        runCatching { info.javaClass.getMethod("getAppId").invoke(info) as Int }
            .getOrDefault(currentApp)

    private fun decodeBitmap(bytes: ByteArray?): Bitmap? {
        if (bytes == null || bytes.isEmpty()) return null
        return runCatching { BitmapFactory.decodeByteArray(bytes, 0, bytes.size) }.getOrNull()
    }

    private fun bindAppIcon(icon: ImageView, bitmap: Bitmap?) {
        icon.outlineProvider = roundedIconOutline()
        if (bitmap != null) {
            icon.setImageBitmap(bitmap)
        } else {
            icon.setImageResource(R.drawable.ic_pip)
            icon.imageTintList = ColorStateList.valueOf(Color.rgb(51, 51, 51))
        }
    }

    private fun roundedIconOutline() = object : ViewOutlineProvider() {
        override fun getOutline(view: View, outline: Outline) {
            outline.setRoundRect(0, 0, view.width, view.height, view.width / 4f)
        }
    }

    private fun ovalOutline() = object : ViewOutlineProvider() {
        override fun getOutline(view: View, outline: Outline) {
            outline.setOval(0, 0, view.width, view.height)
        }
    }

    private fun clearCapsuleRefs() {
        overlayCapsule = null
        overlayCapsuleIcon = null
        overlayCapsuleSmallIcon = null
        overlayCapsuleLabel = null
        overlayCapsuleSubtitle = null
        overlayCapsuleClose = null
        overlayCapsuleMusicRow = null
        overlayCapsulePlay = null
        overlayCapsulePrev = null
        overlayCapsuleNext = null
        overlayCapsuleParams = null
    }

    private fun capsulePositionOnLastWindow(
        capsuleWidth: Int,
        capsuleHeight: Int,
        screenWidth: Int,
        screenHeight: Int,
        padding: Int,
    ): Pair<Int, Int> {
        val windowWidth = overlayCapsuleAnchorWidth.takeIf { it > 0 }
            ?: overlayParams?.width
            ?: capsuleWidth
        val windowHeight = overlayCapsuleAnchorHeight.takeIf { it > 0 }
            ?: overlayParams?.height
            ?: capsuleHeight
        val windowX = if (overlayCapsuleAnchorWidth > 0) {
            overlayCapsuleAnchorX
        } else {
            overlayParams?.x ?: prefs.getInt("x", padding)
        }
        val windowY = if (overlayCapsuleAnchorHeight > 0) {
            overlayCapsuleAnchorY
        } else {
            overlayParams?.y ?: prefs.getInt("y", padding)
        }
        return OverlayCapsulePolicy.centerOnWindow(
            windowX = windowX,
            windowY = windowY,
            windowWidth = windowWidth,
            windowHeight = windowHeight,
            capsuleWidth = capsuleWidth,
            capsuleHeight = capsuleHeight,
            screenWidth = screenWidth,
            screenHeight = screenHeight,
            padding = padding,
        )
    }

    private fun capsuleTitleMaxWidth(): Int {
        val dm = appContext.resources.displayMetrics
        val reserved = dp(10) * 2 + dp(28) + dp(8) * 2 + dp(1) + dp(6) + dp(22)
        return (OverlayCapsulePolicy.maxWidth(dm.widthPixels, dp(12)) - reserved).coerceAtLeast(dp(48))
    }

    private fun measureCapsuleWidth(capsule: View): Int {
        val dm = appContext.resources.displayMetrics
        val padding = dp(12)
        val maxWidth = OverlayCapsulePolicy.maxWidth(dm.widthPixels, padding)
        overlayCapsuleLabel?.maxWidth = capsuleTitleMaxWidth()
        overlayCapsuleSubtitle?.maxWidth = capsuleTitleMaxWidth()
        capsule.measure(
            View.MeasureSpec.makeMeasureSpec(maxWidth, View.MeasureSpec.AT_MOST),
            View.MeasureSpec.makeMeasureSpec(dm.heightPixels, View.MeasureSpec.AT_MOST),
        )
        return OverlayCapsulePolicy.width(
            contentWidth = capsule.measuredWidth,
            minWidth = dp(96),
            maxWidth = maxWidth,
        )
    }

    private fun resizeCapsuleToContent(keepCenter: Boolean) {
        val capsule = overlayCapsule ?: return
        val params = overlayCapsuleParams ?: return
        val newWidth = measureCapsuleWidth(capsule)
        if (params.width != newWidth) {
            if (keepCenter && params.width > 0) {
                val centerX = params.x + params.width / 2
                params.x = centerX - newWidth / 2
            }
            params.width = newWidth
            params.height = WindowManager.LayoutParams.WRAP_CONTENT
            runCatching { windowManager.updateViewLayout(capsule, params) }
        }
        clampCapsule()
    }

    private fun clampCapsule() {
        val capsule = overlayCapsule ?: return
        val params = overlayCapsuleParams ?: return
        val dm = appContext.resources.displayMetrics
        val padding = dp(12)
        val width = if (params.width > 0) params.width else capsule.width.coerceAtLeast(dp(96))
        val height = if (capsule.height > 0) capsule.height else dp(40)
        params.x = OverlayCapsulePolicy.x(params.x, dm.widthPixels, width, padding)
        params.y = OverlayCapsulePolicy.y(params.y, dm.heightPixels, height, padding)
        overlayCapsuleDockRight = OverlayCapsulePolicy.dockRight(params.x, width, dm.widthPixels)
        runCatching { windowManager.updateViewLayout(capsule, params) }
    }

    private fun removeCapsule() {
        val capsule = overlayCapsule ?: return
        runCatching { windowManager.removeView(capsule) }
            .onFailure { AppLog.w("ICCOA floating capsule remove failed: $it") }
        clearCapsuleRefs()
    }

    private fun closeCurrentWindow() {
        AppLog.i(
            "ICCOA floating window close mode=${bridge.manager.chosenMode} " +
                "device=$currentDevice app=$currentApp",
        )
        updateUserRequestedFullscreen(false)
        expandedNativeFullscreen = false
        overlayMinimized = false
        fullscreenTogglePendingApp = -1
        main.removeCallbacks(fullscreenToggleTimeoutRunnable)
        removeCapsule()
        removeOverlay()
        displayVisible = false
        if (currentApp >= 0) {
            bridge.manager.stopCurrentDisplayApp()
        } else {
            bridge.manager.minimizeApp()
        }
        syncHost()
    }

    private fun attachToActivity() {
        if (overlayRoot != null) removeOverlay()
        val activity = activityRef?.get() ?: return
        if (activity.isFinishing || activity.isDestroyed) return
        val container = containerRef?.get() ?: return
        val params = activityLayoutParams(container)
        if (view.parent !== container) {
            attachSdkView(container, params, index = 0)
        } else if (view.layoutParams.width != params.width ||
            view.layoutParams.height != params.height
        ) {
            view.layoutParams = params
        }
        viewInOverlay = false
        containerRef?.get()?.let { pinActivitySurface(it) }
        if (activityForeground && view.parent === container) resumeSdkView()
    }

    private fun physicalDisplaySize(): Pair<Int, Int> {
        val metrics = android.util.DisplayMetrics()
        val activity = activityRef?.get()
        @Suppress("DEPRECATION")
        val display = activity?.display ?: windowManager.defaultDisplay
        display.getRealMetrics(metrics)
        return metrics.widthPixels to metrics.heightPixels
    }

    private fun pinActivitySurface(container: FrameLayout) {
        if (view.parent !== container) return
        val display = physicalDisplaySize()
        val loc = IntArray(2)
        container.getLocationOnScreen(loc)
        val frame = ProjectionWindowPolicy.pinnedFrame(
            containerScreenX = loc[0],
            containerScreenY = loc[1],
            containerWidth = container.width,
            containerHeight = container.height,
            displayWidth = display.first,
            displayHeight = display.second,
        )
        view.translationX = frame.translationX.toFloat()
        view.translationY = frame.translationY.toFloat()
        container.clipChildren = false
    }

    private fun activityLayoutParams(container: FrameLayout): FrameLayout.LayoutParams {
        if (container.width <= 0 || container.height <= 0) {
            return FrameLayout.LayoutParams(-1, -1, Gravity.CENTER)
        }
        val mode = bridge.manager.chosenMode
        val fullScreenOutput = mode == 0 ||
            mode == ProjectionMode.NORMAL ||
            mode == ProjectionMode.FULL_APP ||
            displayModeName.contains("FULLSCREEN")
        if (fullScreenOutput) {
            // Full-screen projection must fill the Activity even when car-system drawers,
            // climate panels or transient insets resize the content container.
            val display = physicalDisplaySize()
            if (ProjectionWindowPolicy.needsFullscreenRestore(
                    container.width,
                    container.height,
                    display.first,
                    display.second,
                )
            ) {
                return FrameLayout.LayoutParams(display.first, display.second, Gravity.TOP or Gravity.START)
            }
            return FrameLayout.LayoutParams(-1, -1, Gravity.CENTER)
        }
        val bounds = ProjectionLayout.sdkBounds(
            container.width,
            container.height,
            layoutContentSize(),
        ) ?: (container.width to container.height)
        return FrameLayout.LayoutParams(bounds.first, bounds.second, Gravity.CENTER)
    }

    private fun attachSdkView(
        parent: ViewGroup,
        params: ViewGroup.LayoutParams,
        index: Int = -1,
    ) {
        if (view.parent === parent) {
            if (params != view.layoutParams) view.layoutParams = params
            if (!viewResumed) resumeSdkView()
            return
        }
        bridge.manager.pauseCastForSurfaceMove()
        pauseSdkView()
        (view.parent as? ViewGroup)?.removeView(view)
        if (index >= 0) parent.addView(view, index, params) else parent.addView(view, params)
        resumeSdkView()
        view.post {
            applySdkSurfaceCornerRadius(if (viewInOverlay) overlayCornerRadius else 0)
        }
    }

    private fun applySdkSurfaceCornerRadius(radius: Int) {
        val surfaceView = view as? SurfaceView ?: return
        val cornerRadius = if (radius > 0) radius.toFloat() else 0f
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S &&
            applySurfaceViewCornerRadius(surfaceView, cornerRadius)
        ) {
            return
        }
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.S) {
            surfaceView.outlineProvider = object : ViewOutlineProvider() {
                override fun getOutline(view: View, outline: Outline) {
                    outline.setRoundRect(0, 0, view.width, view.height, cornerRadius)
                }
            }
            surfaceView.clipToOutline = radius > 0
            surfaceView.invalidateOutline()
            return
        }
        applySurfaceControlCornerRadius(surfaceView, cornerRadius)
    }

    /**
     * SurfaceView keeps its own corner radius and uses it for both the child Surface and the
     * rectangular hole punched in the parent window. Setting only SurfaceControl's radius left
     * that parent hole square, which visibly filled the four rounded corners.
     */
    private fun applySurfaceViewCornerRadius(surfaceView: SurfaceView, radius: Float): Boolean {
        val native = runCatching {
            SurfaceCornerNative.setCornerRadius(surfaceView, radius)
        }.getOrDefault(false)
        if (native) {
            AppLog.i("ICCOA SurfaceView corner radius applied native=${radius}px")
            return true
        }

        val bypassed = runCatching {
            HiddenApiBypass.invoke(
                SurfaceView::class.java,
                surfaceView,
                "setCornerRadius",
                radius,
            )
        }
        if (bypassed.isSuccess) {
            AppLog.i("ICCOA SurfaceView corner radius applied bypass=${radius}px")
            return true
        }

        val invoked = runCatching {
            val method = SurfaceView::class.java.getDeclaredMethod(
                "setCornerRadius",
                Float::class.javaPrimitiveType,
            )
            method.isAccessible = true
            method.invoke(surfaceView, radius)
        }
        if (invoked.isSuccess) {
            AppLog.i("ICCOA SurfaceView corner radius applied reflection=${radius}px")
            return true
        }

        val fieldSet = runCatching {
            val field = SurfaceView::class.java.getDeclaredField("mCornerRadius")
            field.isAccessible = true
            field.setFloat(surfaceView, radius)
            surfaceView.invalidate()
        }
        if (fieldSet.isSuccess) {
            AppLog.i("ICCOA SurfaceView corner radius applied field=${radius}px")
            return true
        }

        AppLog.w(
            "ICCOA SurfaceView corner radius unavailable: " +
                "${bypassed.exceptionOrNull()} / " +
                "${invoked.exceptionOrNull()} / ${fieldSet.exceptionOrNull()}",
        )
        return false
    }

    private fun applySurfaceControlCornerRadius(surfaceView: SurfaceView, radius: Float) {
        val surfaceControl = runCatching { surfaceView.surfaceControl }
            .getOrNull() ?: return
        runCatching {
            val transaction = SurfaceControl.Transaction()
            val setCornerRadius = SurfaceControl.Transaction::class.java.getDeclaredMethod(
                "setCornerRadius",
                SurfaceControl::class.java,
                Float::class.javaPrimitiveType,
            )
            setCornerRadius.isAccessible = true
            setCornerRadius.invoke(transaction, surfaceControl, radius)
            SurfaceControl.Transaction::class.java.getMethod("apply").invoke(transaction)
        }.onFailure {
            AppLog.w("ICCOA SDK surface corner radius failed: $it")
        }
    }

    private fun resumeSdkView() {
        if (viewResumed) return
        runCatching { sdkType.getMethod("onResume").invoke(view) }
            .onSuccess { viewResumed = true }
            .onFailure { AppLog.w("ICCOA SDK view resume failed: $it") }
    }

    private fun pauseSdkView() {
        if (!viewResumed) return
        runCatching { sdkType.getMethod("onPause").invoke(view) }
            .onFailure { AppLog.w("ICCOA SDK view pause failed: $it") }
        viewResumed = false
    }

    private fun removeOverlay() {
        cancelHostTransition("remove-overlay")
        val root = overlayRoot ?: return
        cancelOverlayBarCollapse()
        fullscreenTogglePendingApp = -1
        main.removeCallbacks(fullscreenToggleTimeoutRunnable)
        removeClassicTransitionLayer()
        overlayBar?.animate()?.cancel()
        overlayHandle?.animate()?.cancel()
        overlayBottomHandle?.getChildAt(0)?.animate()?.cancel()
        bridge.manager.pauseCastForSurfaceMove()
        pauseSdkView()
        val content = overlayContent
        if (content != null && view.parent === content) content.removeView(view)
        runCatching { windowManager.removeView(root) }
            .onFailure { AppLog.w("ICCOA floating window remove failed: $it") }
        overlayRoot = null
        overlayContent = null
        overlayBar = null
        overlayHandle = null
        overlayBottomHandle = null
        overlayBarCollapsed = false
        overlayParams = null
        expandButton = null
        mirrorModeSwitcher = null
        mirrorModeDropdown = null
        mirrorModeMirror = null
        mirrorModeSimple = null
        viewInOverlay = false
        if (!overlayMinimized) overlayEstablished = overlayEstablished && sessionConnected()
    }

    private fun updateReturnButton() {
        val mode = bridge.manager.chosenMode
        val overlayAllowed = AppPermissions.isOverlayGranted(appContext)
        val fromClassic = ProjectionMode.canReturnFromClassic(mode, bridge.manager.commonModes) &&
            !viewInOverlay && !overlayMinimized && overlayAllowed
        val canReturnToWindow = displayModeName.contains("WINDOW") ||
            bridge.manager.fusion.state.value.active != null || mode == ProjectionMode.MIRROR_BIT
        val fromExpandedWindow =
            (mode == ProjectionMode.WINDOW_APP || mode == ProjectionMode.MIRROR_BIT) &&
                !viewInOverlay && !overlayMinimized && canReturnToWindow &&
                ClassicWindowPolicy.canReturnLocally(expandedNativeFullscreen, allowedSwitchMode) &&
                overlayAllowed
        val eligible = fromClassic || fromExpandedWindow
        if (!eligible) {
            removeReturnButton()
            return
        }
        val activity = activityRef?.get() ?: return
        val parent = parentRef?.get() ?: return
        val action = if (fromClassic) "classic-to-window" else "fullscreen-to-window"
        val existing = returnButton
        if (existing != null && existing.parent === parent && returnButtonAction == action) {
            existing.visibility = View.VISIBLE
            return
        }
        removeReturnButton()
        val button = ImageButton(activity).apply {
            setImageResource(R.drawable.ic_pip)
            imageTintList = ColorStateList.valueOf(Color.argb(242, 255, 255, 255))
            background = ContextCompat.getDrawable(activity, R.drawable.bg_fusion_dock_action)
            scaleType = ImageView.ScaleType.FIT_CENTER
            setPadding(dp(16), dp(16), dp(16), dp(16))
            contentDescription =
                if (fromClassic) activity.getString(R.string.fusion_window_switch) else "回到小窗"
            setOnClickListener { view ->
                if (fromClassic) switchClassicToWindow(view) else returnToWindow()
            }
        }
        val capsule = FrameLayout(activity).apply {
            background = ContextCompat.getDrawable(activity, R.drawable.bg_fusion_dock_capsule)
            elevation = dp(6).toFloat()
            addView(button, FrameLayout.LayoutParams(dp(68), dp(68)))
        }
        val lp = if (fromClassic) {
            FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.WRAP_CONTENT,
                FrameLayout.LayoutParams.WRAP_CONTENT,
                Gravity.TOP or Gravity.START,
            ).apply {
                setMargins(dp(14), dp(14), 0, 0)
            }
        } else {
            FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.WRAP_CONTENT,
                FrameLayout.LayoutParams.WRAP_CONTENT,
                Gravity.TOP or Gravity.END,
            ).apply {
                setMargins(0, dp(14), dp(14), 0)
            }
        }
        parent.addView(capsule, lp)
        returnButton = capsule
        returnButtonAction = action
    }

    private fun switchClassicToWindow(view: View) {
        view.isEnabled = false
        Settings(appContext).projectionMode = ProjectionMode.WINDOW
        if (!bridge.reconnectForModeChange()) {
            view.isEnabled = true
            return
        }
        Toast.makeText(appContext, R.string.iccoa_mode_saved, Toast.LENGTH_LONG).show()
    }

    private fun removeReturnButton() {
        val button = returnButton ?: return
        (button.parent as? ViewGroup)?.removeView(button)
        returnButton = null
        returnButtonAction = null
    }

    private fun dp(value: Int): Int = (value * density).toInt().coerceAtLeast(1)
}
