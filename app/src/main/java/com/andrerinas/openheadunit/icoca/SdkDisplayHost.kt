package com.andrerinas.openheadunit.icoca

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.content.res.ColorStateList
import android.graphics.Color
import android.graphics.Outline
import android.graphics.PixelFormat
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.provider.Settings as AndroidSettings
import android.view.Gravity
import android.view.MotionEvent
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
import androidx.core.content.ContextCompat
import com.andrerinas.openheadunit.R
import com.andrerinas.openheadunit.utils.AppLog
import com.miauto.app.FusionState
import com.miauto.app.IccoaManager
import com.miauto.app.ProjectionMode
import java.lang.ref.WeakReference
import java.lang.reflect.Proxy
import kotlin.math.min
import kotlin.math.roundToInt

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
    private val sdkType = Class.forName(
        if (Build.VERSION.SDK_INT >= 30) "com.ucar.vehiclesdk.UCarSurfaceView"
        else "com.ucar.vehiclesdk.UCarGLSurfaceView",
    )

    val view: View = sdkType.getConstructor(Context::class.java)
        .newInstance(appContext) as View
    private val provider: Any =
        sdkType.getMethod("getSurfaceProvider").invoke(view)!!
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
                    val width = view.width.takeIf { it > 0 } ?: surfaceWidth
                    val height = view.height.takeIf { it > 0 } ?: surfaceHeight
                    main.post {
                        cancelPendingRebind()
                        bindProvider(width, height, force = true)
                    }
                }
                null
            }
            "surfaceChanged" -> {
                val width = (args?.getOrNull(1) as? Int) ?: 0
                val height = (args?.getOrNull(2) as? Int) ?: 0
                if (args?.getOrNull(0) === provider) {
                    surfaceWidth = width
                    surfaceHeight = height
                    main.post {
                        cancelPendingRebind()
                        bindProvider(width, height)
                    }
                }
                null
            }
            "surfaceDestroyed" -> {
                if (args?.getOrNull(0) === provider) {
                    main.post {
                        cancelPendingRebind()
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
    private var overlayParams: WindowManager.LayoutParams? = null
    private var overlayBarHeight = dp(44)
    private var overlayCornerRadius = dp(22)
    private var viewInOverlay = false
    private var manualFullscreen = false
    private var manualWindow = false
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
    private var expandButton: ImageButton? = null
    private var pendingRebind: Runnable? = null
    private var lastHealthRebind = 0L
    private var lastBlackRebind = 0L
    private var blackFrameSamples = 0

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
        syncHost()
    }

    fun activityResumed(activity: Activity) {
        if (activityRef?.get() !== activity) return
        activityForeground = true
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
        if (!viewInOverlay && view.parent != null) pauseSdkView()
        updateReturnButton()
    }

    fun activityFocusChanged(activity: Activity, hasFocus: Boolean) {
        if (!hasFocus || activityRef?.get() !== activity) return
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
        if (activityRef?.get() !== activity || viewInOverlay) return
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
        val mode = bridge.manager.chosenMode
        if (mode == ProjectionMode.MIRROR_BIT) {
            displayVisible = true
            syncHost()
        } else if (mode == ProjectionMode.WINDOW_APP) {
            syncHost()
        }
    }

    fun onFusionState(state: FusionState) {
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
        if (epoch != lastEpoch) {
            lastEpoch = epoch
            manualFullscreen = false
            manualWindow = false
        }
        if (show && appId != currentApp) manualWindow = false
        currentDevice = phoneId.orEmpty()
        if (show) currentApp = appId
        this.allowedSwitchMode = allowedSwitchMode
        displayVisible = show
        displayModeName = displayMode.orEmpty()
        if (show && width > 0 && height > 0) {
            expectedWidth = width
            expectedHeight = height
        }
        AppLog.i(
            "ICCOA host display app=$appId show=$show mode=$displayModeName " +
                "size=${width}x$height state=$state switch=$allowedSwitchMode",
        )
        if (!show && currentApp == appId) {
            currentApp = -1
        }
        expandButton?.let {
            it.isEnabled = allowedSwitchMode
            it.alpha = if (allowedSwitchMode) 1f else 0.35f
        }
        syncHost()
    }

    override fun onDisplayReset() {
        lastEpoch = -1L
        manualFullscreen = false
        manualWindow = false
        displayModeName = ""
        expectedWidth = 0
        expectedHeight = 0
        currentDevice = ""
        currentApp = -1
        displayVisible = false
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
        if (shouldShowOverlay()) {
            showOverlay()
        } else {
            attachToActivity()
        }
        updateReturnButton()
    }

    private fun shouldShowOverlay(): Boolean {
        val mode = bridge.manager.chosenMode
        if (mode == ProjectionMode.MIRROR_BIT) {
            // Mirror also arrives with an app-display callback carrying the rotated region size.
            // Wait for it instead of briefly opening an overlay using the landscape car canvas.
            return !manualFullscreen && displayVisible && expectedWidth > 0 && expectedHeight > 0
        }
        if (mode != ProjectionMode.WINDOW_APP) return false
        if (manualWindow) return displayVisible
        if (manualFullscreen) return false
        if (displayModeName.contains("FULLSCREEN")) return false
        if (displayModeName.contains("WINDOW")) return displayVisible
        return bridge.manager.fusion.state.value.active != null
    }

    private fun showOverlay() {
        if (!AndroidSettings.canDrawOverlays(appContext)) {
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

        val (contentW, contentH) = overlayContentSize()
        val buttonSize = min(dp(36), (contentW / 6).coerceAtLeast(dp(22)))
        val root = FrameLayout(appContext).apply {
            background = GradientDrawable().apply {
                cornerRadius = overlayCornerRadius.toFloat()
                setColor(Color.rgb(8, 11, 17))
            }
            elevation = dp(18).toFloat()
            clipToOutline = true
        }
        val bar = buildOverlayBar(buttonSize)
        val content = FrameLayout(appContext).apply {
            setBackgroundColor(Color.BLACK)
        }
        root.addView(bar, FrameLayout.LayoutParams(-1, overlayBarHeight, Gravity.TOP))
        root.addView(
            content,
            FrameLayout.LayoutParams(-1, -1, Gravity.TOP).apply {
                topMargin = overlayBarHeight
            },
        )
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
        overlayRoot = root
        overlayContent = content

        val params = WindowManager.LayoutParams(
            contentW,
            contentH + overlayBarHeight,
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL or
                WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
            PixelFormat.TRANSLUCENT,
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            // Both fusion window and mirror dock to the left edge on creation. Dragging can
            // move the current window, but the next popup starts on the left again.
            x = dp(12)
            y = prefs.getInt("y", dp(72))
        }
        overlayParams = params
        try {
            windowManager.addView(root, params)
        } catch (t: Throwable) {
            AppLog.w("ICCOA floating window add failed: $t")
            overlayRoot = null
            overlayContent = null
            overlayParams = null
            attachToActivity()
            return
        }
        clampOverlay()
        attachSdkView(content, FrameLayout.LayoutParams(-1, -1))
        viewInOverlay = true
        updateReturnButton()
        AppLog.i(
            "ICCOA floating window shown mode=${bridge.manager.chosenMode} " +
                "size=${params.width}x${params.height} x=${params.x} y=${params.y}",
        )
    }

    private fun buildOverlayBar(buttonSize: Int): LinearLayout {
        fun circleBackground() = GradientDrawable().apply {
            shape = GradientDrawable.OVAL
            setColor(Color.argb(68, 255, 255, 255))
            setStroke(dp(1), Color.argb(92, 255, 255, 255))
        }
        fun iconButton(icon: Int, description: String, action: () -> Unit) =
            ImageButton(appContext).apply {
                setImageResource(icon)
                imageTintList = ColorStateList.valueOf(Color.WHITE)
                background = circleBackground()
                scaleType = ImageView.ScaleType.FIT_CENTER
                setPadding(dp(6), dp(6), dp(6), dp(6))
                contentDescription = description
                setOnClickListener { action() }
            }

        val bar = LinearLayout(appContext).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(4), 0, dp(4), 0)
            setBackgroundColor(Color.argb(235, 16, 21, 29))
        }
        val home = iconButton(R.drawable.ic_window_home, "手机主页") {
            bridge.manager.sendWindowKey(com.ucar.vehiclesdk.UCarCommon.KeyCodeType.KEY_CODE_MAIN)
        }
        bar.addView(home, LinearLayout.LayoutParams(buttonSize, buttonSize))
        val back = iconButton(R.drawable.ic_arrow_back_white, "手机返回") {
            bridge.manager.sendWindowKey(com.ucar.vehiclesdk.UCarCommon.KeyCodeType.KEY_CODE_BACK)
        }
        bar.addView(back, LinearLayout.LayoutParams(buttonSize, buttonSize).apply {
            marginStart = dp(3)
        })
        val title = TextView(appContext).apply {
            text = if (bridge.manager.chosenMode == ProjectionMode.MIRROR_BIT) "手机镜像" else "融合小窗"
            textSize = 13f
            setTextColor(Color.WHITE)
            gravity = Gravity.CENTER
            maxLines = 1
            setPadding(dp(2), 0, dp(2), 0)
        }
        bar.addView(title, LinearLayout.LayoutParams(0, -1, 1f))
        val expand = iconButton(R.drawable.ic_window_expand, "全屏") {
            if (allowedSwitchMode) enterFullscreen()
        }.also {
            it.isEnabled = allowedSwitchMode
            it.alpha = if (allowedSwitchMode) 1f else 0.35f
            expandButton = it
        }
        bar.addView(expand, LinearLayout.LayoutParams(buttonSize, buttonSize))
        val close = iconButton(R.drawable.ic_close_white, "关闭") {
            closeCurrentWindow()
        }
        bar.addView(close, LinearLayout.LayoutParams(buttonSize, buttonSize).apply {
            marginStart = dp(3)
        })

        val slop = ViewConfiguration.get(appContext).scaledTouchSlop
        var downX = 0f
        var downY = 0f
        var startX = 0
        var startY = 0
        var moved = false
        bar.setOnTouchListener { _, event ->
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
                    if (!moved && allowedSwitchMode) enterFullscreen()
                    if (moved) {
                        prefs.edit().putInt("y", params.y).apply()
                    }
                    true
                }
                MotionEvent.ACTION_CANCEL -> true
                else -> false
            }
        }
        return bar
    }

    private fun overlayContentSize(): Pair<Int, Int> {
        val dm = appContext.resources.displayMetrics
        val source = layoutContentSize()
        // Match the reference APK: small windows use 85% of the display short edge,
        // independent of whether the test device is physically portrait or landscape.
        val longSide = maxOf(dm.widthPixels, dm.heightPixels)
        val shortSide = minOf(dm.widthPixels, dm.heightPixels)
        val maxW = longSide.coerceAtLeast(dp(220))
        // Dynamic window size: the complete popup (content + operation bar) uses 90% of
        // the display short edge, so it always fits both landscape and portrait screens.
        val totalWindowH = (shortSide * 0.90f).toInt()
        val maxContentH = (totalWindowH - overlayBarHeight).coerceAtLeast(dp(140))
        val scale = min(maxW.toFloat() / source.first, maxContentH.toFloat() / source.second)
        // Keep the phone-reported aspect ratio exact on every car density.
        return (source.first * scale).roundToInt().coerceAtLeast(1) to
            (source.second * scale).roundToInt().coerceAtLeast(1)
    }

    private fun layoutContentSize(): Pair<Int, Int> {
        val mode = bridge.manager.chosenMode
        if (mode == ProjectionMode.WINDOW_APP || mode == ProjectionMode.MIRROR_BIT) {
            return IccoaManager.SMALL_WINDOW_DISPLAY_WIDTH to
                IccoaManager.SMALL_WINDOW_DISPLAY_HEIGHT
        }
        if (expectedWidth > 0 && expectedHeight > 0) return expectedWidth to expectedHeight
        if (mode == ProjectionMode.WINDOW_APP) {
            bridge.manager.fusion.state.value.windowSize?.let {
                if (it.first > 0 && it.second > 0) return it
            }
        }
        if (bridge.videoWidth > 0 && bridge.videoHeight > 0) {
            return bridge.videoWidth to bridge.videoHeight
        }
        return 16 to 9
    }

    private fun updateOverlaySize() {
        val root = overlayRoot ?: return
        val params = overlayParams ?: return
        val (contentW, contentH) = overlayContentSize()
        val totalH = contentH + overlayBarHeight
        if (params.width != contentW || params.height != totalH) {
            params.width = contentW
            params.height = totalH
            overlayContent?.layoutParams?.let {
                it.height = contentH
                overlayContent?.layoutParams = it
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

    private fun enterFullscreen() {
        manualFullscreen = true
        manualWindow = false
        removeOverlay()
        val activity = activityRef?.get()
        if (activity != null && !activity.isFinishing && activityForeground) {
            attachToActivity()
        } else {
            val intent = IcocaProjectionActivity.intent(appContext).apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_REORDER_TO_FRONT)
                putExtra(IcocaProjectionActivity.EXTRA_OPEN_FROM_WINDOW, true)
            }
            runCatching { appContext.startActivity(intent) }
                .onFailure { AppLog.w("ICCOA fullscreen launch failed: $it") }
        }
        updateReturnButton()
    }

    fun returnToWindow() {
        val mode = bridge.manager.chosenMode
        if (mode != ProjectionMode.WINDOW_APP && mode != ProjectionMode.MIRROR_BIT) return
        if (!allowedSwitchMode) return
        manualFullscreen = false
        manualWindow = true
        syncHost()
    }

    private fun closeCurrentWindow() {
        AppLog.i(
            "ICCOA floating window close mode=${bridge.manager.chosenMode} " +
                "device=$currentDevice app=$currentApp",
        )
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
            manualFullscreen ||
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
            if (view.isAttachedToWindow && view.width > 0 && view.height > 0) {
                bindProvider(view.width, view.height)
            }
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
        pauseSdkView()
        val content = overlayContent
        if (content != null && view.parent === content) content.removeView(view)
        runCatching { windowManager.removeView(root) }
            .onFailure { AppLog.w("ICCOA floating window remove failed: $it") }
        overlayRoot = null
        overlayContent = null
        overlayParams = null
        expandButton = null
        viewInOverlay = false
    }

    private fun updateReturnButton() {
        val mode = bridge.manager.chosenMode
        val canReturnToWindow = manualFullscreen || displayModeName.contains("WINDOW") ||
            bridge.manager.fusion.state.value.active != null || mode == ProjectionMode.MIRROR_BIT
        val eligible = (mode == ProjectionMode.WINDOW_APP || mode == ProjectionMode.MIRROR_BIT) &&
            !viewInOverlay && canReturnToWindow && allowedSwitchMode &&
            AndroidSettings.canDrawOverlays(appContext)
        if (!eligible) {
            removeReturnButton()
            return
        }
        val activity = activityRef?.get() ?: return
        val parent = parentRef?.get() ?: return
        val existing = returnButton
        if (existing != null && existing.parent === parent) {
            existing.visibility = View.VISIBLE
            return
        }
        removeReturnButton()
        val button = ImageButton(activity).apply {
            setImageResource(R.drawable.ic_pip)
            imageTintList = ColorStateList.valueOf(Color.WHITE)
            background = ContextCompat.getDrawable(activity, R.drawable.fusion_toggle_background)
            contentDescription = "回到小窗"
            elevation = dp(8).toFloat()
            setOnClickListener { returnToWindow() }
        }
        val lp = FrameLayout.LayoutParams(dp(48), dp(48), Gravity.TOP or Gravity.END).apply {
            setMargins(0, dp(14), dp(14), 0)
        }
        parent.addView(button, lp)
        returnButton = button
    }

    private fun removeReturnButton() {
        val button = returnButton ?: return
        (button.parent as? ViewGroup)?.removeView(button)
        returnButton = null
    }

    private fun dp(value: Int): Int = (value * density).toInt().coerceAtLeast(1)
}
