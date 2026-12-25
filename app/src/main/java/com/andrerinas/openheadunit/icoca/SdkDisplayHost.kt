package com.andrerinas.openheadunit.icoca

import android.app.Activity
import android.content.Context
import android.content.res.ColorStateList
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.Outline
import android.graphics.PixelFormat
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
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
import com.miauto.app.ProjectionMode
import java.lang.ref.WeakReference
import java.lang.reflect.Proxy
import java.util.concurrent.atomic.AtomicInteger
import kotlin.math.min
import kotlin.math.roundToInt

private const val OVERLAY_BAR_IDLE_MS = 4000L
private const val FULLSCREEN_TOGGLE_TIMEOUT_MS = 1400L
private const val CLASSIC_TRANSITION_TIMEOUT_MS = 10_000L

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
    private var overlayBarCollapsed = false
    private var overlayParams: WindowManager.LayoutParams? = null
    private var overlayCornerRadius = dp(22)
    private var viewInOverlay = false
    private var displayModeName = ""
    private var expectedWidth = 0
    private var expectedHeight = 0
    private var currentDevice = ""
    private var currentApp = -1
    private var allowedSwitchMode = true
    private var displayVisible = true
    private var lastEpoch = -1L
    private var overlayPermissionLogged = false
    private var returnButton: ImageButton? = null
    private var returnButtonAction: String? = null
    private var expandButton: ImageButton? = null
    private var pendingRebind: Runnable? = null
    private var lastHealthRebind = 0L
    private var lastBlackRebind = 0L
    private var blackFrameSamples = 0
    private val collapseOverlayBarRunnable = Runnable { collapseOverlayBar() }
    private var userRequestedFullscreen = false
    private var expandedNativeFullscreen = false
    private var lastFusionPending: Int? = null
    private val fullscreenRejectedApps = mutableSetOf<Int>()
    private var fullscreenTogglePendingApp = -1
    private val fullscreenToggleTimeoutRunnable = Runnable {
        val appId = fullscreenTogglePendingApp
        fullscreenTogglePendingApp = -1
        if (appId >= 0 && currentApp == appId &&
            bridge.manager.chosenMode == ProjectionMode.WINDOW_APP &&
            !classicTransitionActive && !displayModeName.contains("FULLSCREEN")
        ) {
            fullscreenRejectedApps.add(appId)
            userRequestedFullscreen = false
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
        if (classicTransitionActive) return
        if (viewInOverlay && shouldShowOverlay()) {
            updateOverlaySize()
            scheduleRebind("overlay-resumed", 150L)
            return
        }
        attachToActivity()
        scheduleRebind("activity-resumed", 120L)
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
        if (classicTransitionActive) return
        if (!viewInOverlay) bridge.manager.onProjectionBackgrounded()
    }

    fun activityFocusChanged(activity: Activity, hasFocus: Boolean) {
        if (!hasFocus || activityRef?.get() !== activity) return
        if (classicTransitionActive) return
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
            val containerSizeChanged = view.width > 0 && view.height > 0 &&
                (view.width != surfaceWidth || view.height != surfaceHeight)
            if (current.width != next.width || current.height != next.height || containerSizeChanged) {
                view.layoutParams = next
                scheduleRebind(if (containerSizeChanged) "container-size" else "layout-size", 120L)
            }
        }
    }

    fun configurationChanged() {
        if (classicTransitionActive) return
        if (viewInOverlay) {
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
        if (!activityForeground && !viewInOverlay) return
        if (!view.isAttachedToWindow || view.width <= 0 || view.height <= 0) return
        if (bridge.state.value.phase ==
            com.andrerinas.openheadunit.connection.IcocaLinkState.Phase.Connected &&
            !bridge.manager.isCasting
        ) {
            scheduleRebind("not-casting", 0L)
        }
    }

    /** PixelCopy watchdog for a decoder that reports casting but is outputting black frames. */
    fun observeFrame(frame: android.graphics.Bitmap) {
        if (classicTransitionActive) return
        if (!viewInOverlay && !activityForeground) return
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

    fun onFusionState(state: FusionState) {
        val pending = state.pending
        if (pending != null && pending != lastFusionPending) {
            userRequestedFullscreen = false
            expandedNativeFullscreen = false
            fullscreenTogglePendingApp = -1
            main.removeCallbacks(fullscreenToggleTimeoutRunnable)
        }
        lastFusionPending = pending
        if (classicTransitionActive) return
        if (bridge.manager.chosenMode != ProjectionMode.WINDOW_APP) return
        state.windowSize?.let {
            if (it.first > 0 && it.second > 0) {
                expectedWidth = it.first
                expectedHeight = it.second
            }
        }
        syncHost()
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
        } else {
            displayVisible = false
            currentApp = -1
            userRequestedFullscreen = false
            expandedNativeFullscreen = false
            fullscreenTogglePendingApp = -1
            main.removeCallbacks(fullscreenToggleTimeoutRunnable)
            if (classicTransitionActive) return
            syncHost()
            return
        }
        val fullScreen = displayModeName.contains("FULLSCREEN")
        if (fullScreen && appId == fullscreenTogglePendingApp) {
            fullscreenTogglePendingApp = -1
            main.removeCallbacks(fullscreenToggleTimeoutRunnable)
            if (userRequestedFullscreen) fullscreenRejectedApps.remove(appId)
        }
        val canSwitchMode = allowedSwitchMode && appId !in fullscreenRejectedApps
        expandButton?.let {
            it.isEnabled = canSwitchMode
            it.alpha = if (canSwitchMode) 1f else 0.35f
        }
        if (appId != previousApp) {
            userRequestedFullscreen = false
            expandedNativeFullscreen = false
            fullscreenTogglePendingApp = -1
            main.removeCallbacks(fullscreenToggleTimeoutRunnable)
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
        userRequestedFullscreen = false
        expandedNativeFullscreen = false
        fullscreenRejectedApps.clear()
        fullscreenTogglePendingApp = -1
        main.removeCallbacks(fullscreenToggleTimeoutRunnable)
        lastEpoch = -1L
        displayModeName = ""
        expectedWidth = 0
        expectedHeight = 0
        currentDevice = ""
        currentApp = -1
        displayVisible = false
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
        if (shouldShowOverlay()) {
            showOverlay()
        } else {
            attachToActivity()
        }
        updateReturnButton()
    }

    private fun shouldShowOverlay(): Boolean {
        val mode = bridge.manager.chosenMode
        if (mode == ProjectionMode.WINDOW_APP) {
            // While the phone is in window mode we own the outer frame. If the phone starts an
            // app in landscape/fullscreen, keep showing that stream inside the same portrait
            // floating window until the driver explicitly taps expand.
            if (userRequestedFullscreen) return false
            if (!displayVisible) return false
            if (displayModeName.contains("WINDOW") ||
                displayModeName.contains("FULLSCREEN")
            ) return true
            return bridge.manager.fusion.state.value.active != null
        }
        if (mode == ProjectionMode.MIRROR_BIT) {
            if (displayModeName.contains("FULLSCREEN")) return false
            // Mirror also arrives with an app-display callback carrying the rotated region size.
            // Wait for it instead of briefly opening an overlay using the landscape car canvas.
            return displayVisible && expectedWidth > 0 && expectedHeight > 0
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
            return
        }

        val metrics = overlayMetrics()
        val root = FrameLayout(appContext).apply {
            background = GradientDrawable().apply {
                cornerRadius = overlayCornerRadius.toFloat()
                setColor(Color.rgb(8, 11, 17))
            }
            elevation = dp(18).toFloat()
            clipToOutline = true
        }
        val bar = buildOverlayBar(metrics)
        val handle = buildCollapsedOverlayHandle(metrics)
        val homeHandle = buildBottomHomeHandle(metrics)
        val content = FrameLayout(appContext).apply {
            setBackgroundColor(Color.BLACK)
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
            // First-ever popup docks left. Once the driver drags it, preserve the chosen
            // position for the next app/session instead of snapping back after every open.
            x = prefs.getInt("x", dp(12))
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
        updateReturnButton()
        AppLog.i(
            "ICCOA floating window shown mode=${bridge.manager.chosenMode} " +
                "size=${params.width}x${params.height} x=${params.x} y=${params.y}",
        )
    }

    private fun overlayMetrics(): FloatingWindowGeometry.OverlayMetrics {
        val dm = appContext.resources.displayMetrics
        val source = layoutContentSize()
        return FloatingWindowGeometry.overlayMetrics(
            sourceWidth = source.first,
            sourceHeight = source.second,
            displayWidth = dm.widthPixels,
            displayHeight = dm.heightPixels,
            minWindowWidth = dp(220),
        )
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
        val expand = iconButton(R.drawable.ic_window_expand, "全屏") {
            if (allowedSwitchMode) requestWindowToFullscreen()
        }.also {
            val canSwitchMode = allowedSwitchMode && currentApp !in fullscreenRejectedApps
            it.isEnabled = canSwitchMode
            it.alpha = if (canSwitchMode) 1f else 0.35f
            expandButton = it
        }
        addOverlayButton(bar, expand, metrics, first = false)
        val close = iconButton(R.drawable.ic_close_white, "关闭") {
            closeCurrentWindow()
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
            val button = target is ImageButton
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
                    } else if (!button && allowedSwitchMode) {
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
            bar.getChildAt(index).setOnTouchListener(dragTouch)
        }
        return bar
    }

    private fun overlayBarBackground(height: Int) = GradientDrawable().apply {
        setColor(Color.argb(179, 0, 0, 0))
        setStroke(dp(1), Color.argb(38, 255, 255, 255))
        cornerRadius = min(dp(24).toFloat(), height / 2f)
    }

    private fun buildCollapsedOverlayHandle(
        metrics: FloatingWindowGeometry.OverlayMetrics,
    ): LinearLayout {
        val handle = LinearLayout(appContext).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER
            visibility = View.GONE
            alpha = 0f
            elevation = dp(8).toFloat()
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
        val height = metrics.actionBarHeight.coerceAtLeast(1)
        val width = (height * 1.25f).roundToInt().coerceAtLeast(1)
        handle.layoutParams = FrameLayout.LayoutParams(
            width,
            height,
            Gravity.TOP or Gravity.CENTER_HORIZONTAL,
        ).apply {
            topMargin = dp(10)
        }
        handle.background = overlayBarBackground(height)
        handle.removeAllViews()
        val dotSize = maxOf(dp(1), (height * 0.11f).roundToInt())
        val dotGap = maxOf(dp(1), (dotSize * 0.8f).roundToInt())
        repeat(3) { index ->
            handle.addView(
                View(appContext).apply {
                    background = GradientDrawable().apply {
                        shape = GradientDrawable.OVAL
                        setColor(Color.argb(235, 255, 255, 255))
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
        val touchWidth = (metrics.contentWidth * 0.62f).roundToInt().coerceAtLeast(1)
        val touchHeight = maxOf(dp(20), (metrics.contentWidth * 0.14f).roundToInt())
        handle.layoutParams = FrameLayout.LayoutParams(
            touchWidth,
            touchHeight,
            Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL,
        )
        val lineWidth = (metrics.contentWidth * 0.28f).roundToInt().coerceAtLeast(1)
        val lineHeight = maxOf(dp(1), (metrics.contentWidth * 0.008f).roundToInt())
        line.layoutParams = FrameLayout.LayoutParams(
            lineWidth,
            lineHeight,
            Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL,
        ).apply {
            bottomMargin = maxOf(dp(1), (metrics.contentWidth * 0.03f).roundToInt())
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
            (overlayMetrics().contentWidth * 0.10f).roundToInt(),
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

    private fun updateOverlayBarMetrics(
        bar: LinearLayout,
        metrics: FloatingWindowGeometry.OverlayMetrics,
    ) {
        bar.layoutParams = (bar.layoutParams as? FrameLayout.LayoutParams)?.apply {
            height = metrics.actionBarHeight
        } ?: return
        bar.background = overlayBarBackground(metrics.actionBarHeight)
        for (index in 0 until bar.childCount) {
            val button = bar.getChildAt(index) as? ImageButton ?: continue
            button.layoutParams = LinearLayout.LayoutParams(
                metrics.buttonSize,
                metrics.buttonSize,
            ).apply {
                if (index > 0) marginStart = metrics.buttonGap
            }
            val padding = (metrics.buttonSize * 0.2f).toInt().coerceAtLeast(1)
            button.setPadding(padding, padding, padding, padding)
        }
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

    private fun requestWindowToFullscreen() {
        val appId = currentApp
        if (appId < 0 || appId in fullscreenRejectedApps ||
            fullscreenTogglePendingApp == appId
        ) return
        if (displayModeName.contains("FULLSCREEN")) {
            // The phone already produces a fullscreen stream for this app; enlarge locally
            // instead of asking the phone to switch modes (which unsupported apps toast on).
            userRequestedFullscreen = true
            expandedNativeFullscreen = true
            fullscreenTogglePendingApp = -1
            main.removeCallbacks(fullscreenToggleTimeoutRunnable)
            AppLog.i("ICCOA expand native fullscreen stream locally app=$appId")
            syncHost()
            return
        }
        userRequestedFullscreen = true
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
        val host: ViewGroup = overlayRoot ?: parentRef?.get() ?: return
        classicTransitionActive = true
        classicTransitionStartedAt = SystemClock.elapsedRealtime()
        classicTransitionFrameCheck = false
        userRequestedFullscreen = false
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
        if (!allowedSwitchMode) return
        if (expandedNativeFullscreen) {
            userRequestedFullscreen = false
            expandedNativeFullscreen = false
            AppLog.i("ICCOA return native fullscreen stream to floating window")
            syncHost()
            return
        }
        userRequestedFullscreen = false
        fullscreenTogglePendingApp = -1
        main.removeCallbacks(fullscreenToggleTimeoutRunnable)
        requestDisplayModeToggle()
    }

    private fun closeCurrentWindow() {
        AppLog.i(
            "ICCOA floating window close mode=${bridge.manager.chosenMode} " +
                "device=$currentDevice app=$currentApp",
        )
        userRequestedFullscreen = false
        expandedNativeFullscreen = false
        fullscreenTogglePendingApp = -1
        main.removeCallbacks(fullscreenToggleTimeoutRunnable)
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
        if (activityForeground && view.parent === container) resumeSdkView()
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
        pauseSdkView()
        (view.parent as? ViewGroup)?.removeView(view)
        if (index >= 0) parent.addView(view, index, params) else parent.addView(view, params)
        resumeSdkView()
        view.post {
            applySdkSurfaceCornerRadius(if (viewInOverlay) overlayCornerRadius else 0)
        }
    }

    private fun applySdkSurfaceCornerRadius(radius: Int) {
        if (Build.VERSION.SDK_INT < 31) {
            val surfaceView = view as? SurfaceView ?: return
            surfaceView.outlineProvider = object : ViewOutlineProvider() {
                override fun getOutline(view: View, outline: Outline) {
                    val r = if (radius > 0) radius.toFloat() else 0f
                    outline.setRoundRect(0, 0, view.width, view.height, r)
                }
            }
            surfaceView.clipToOutline = radius > 0
            surfaceView.invalidateOutline()
            return
        }
        val surfaceControl = runCatching { (view as? SurfaceView)?.surfaceControl }
            .getOrNull() ?: return
        runCatching {
            val transaction = SurfaceControl.Transaction()
            val setCornerRadius = SurfaceControl.Transaction::class.java.getDeclaredMethod(
                "setCornerRadius",
                SurfaceControl::class.java,
                Float::class.javaPrimitiveType,
            )
            setCornerRadius.isAccessible = true
            setCornerRadius.invoke(transaction, surfaceControl, radius.toFloat())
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
        val root = overlayRoot ?: return
        cancelOverlayBarCollapse()
        fullscreenTogglePendingApp = -1
        main.removeCallbacks(fullscreenToggleTimeoutRunnable)
        removeClassicTransitionLayer()
        overlayBar?.animate()?.cancel()
        overlayHandle?.animate()?.cancel()
        overlayBottomHandle?.getChildAt(0)?.animate()?.cancel()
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
        viewInOverlay = false
    }

    private fun updateReturnButton() {
        val mode = bridge.manager.chosenMode
        val overlayAllowed = AppPermissions.isOverlayGranted(appContext)
        val fromClassic = ProjectionMode.canReturnFromClassic(mode, bridge.manager.commonModes) &&
            !viewInOverlay && overlayAllowed
        val canReturnToWindow = displayModeName.contains("WINDOW") ||
            bridge.manager.fusion.state.value.active != null || mode == ProjectionMode.MIRROR_BIT
        val fromExpandedWindow =
            (mode == ProjectionMode.WINDOW_APP || mode == ProjectionMode.MIRROR_BIT) &&
                !viewInOverlay && canReturnToWindow && allowedSwitchMode &&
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
            imageTintList = ColorStateList.valueOf(Color.WHITE)
            background = ContextCompat.getDrawable(activity, R.drawable.fusion_toggle_background)
            contentDescription =
                if (fromClassic) activity.getString(R.string.fusion_window_switch) else "回到小窗"
            elevation = dp(8).toFloat()
            setOnClickListener { view ->
                if (fromClassic) switchClassicToWindow(view) else returnToWindow()
            }
        }
        val lp = if (fromClassic) {
            FrameLayout.LayoutParams(dp(48), dp(48), Gravity.TOP or Gravity.START).apply {
                setMargins(dp(14), dp(14), 0, 0)
            }
        } else {
            FrameLayout.LayoutParams(dp(48), dp(48), Gravity.TOP or Gravity.END).apply {
                setMargins(0, dp(14), dp(14), 0)
            }
        }
        parent.addView(button, lp)
        returnButton = button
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
