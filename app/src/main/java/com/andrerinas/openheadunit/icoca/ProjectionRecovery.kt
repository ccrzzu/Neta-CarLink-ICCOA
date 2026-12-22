package com.andrerinas.openheadunit.icoca

import android.graphics.Bitmap
import android.graphics.Color
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.view.Gravity
import android.view.PixelCopy
import android.view.Surface
import android.view.SurfaceView
import android.view.TextureView
import android.view.View
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.TextView
import com.andrerinas.openheadunit.connection.IcocaBridge
import com.andrerinas.openheadunit.connection.IcocaLinkState
import com.andrerinas.openheadunit.utils.AppLog

/** Main-thread owner of the local video output. Never starts or disconnects a phone session. */
internal class ProjectionRecovery(
    private val bridge: IcocaBridge,
    stage: FrameLayout,
    private val bindCurrent: () -> Unit,
) {
    private val manager get() = bridge.manager
    private val main = Handler(Looper.getMainLooper())
    private val active get() = bridge.ownsSurface(this)
    private val online get() = !manager.isEnding && bridge.state.value.phase == IcocaLinkState.Phase.Connected
    private var view: View? = null
    private var surface: Surface? = null
    private var width = 0
    private var height = 0
    private var generation = 0
    private var bound = false
    private var pendingSince = -1L
    private var policy = RecoveryPolicy()
    private var checking = false
    private var textureGeneration = -1
    private var epoch = -1L
    private var captureId = 0
    private var focused = false
    private var exhausted = false
    private var beganAt = 0L
    private var textureAdvanced = false
    private var monitor = RecoveryPolicy.Monitor()
    private var surfaceAttempts = 0
    private var waiting = false
    private val ambientPixels = IntArray(64 * 32)

    private fun log(event: String) {
        AppLog.i("ICCOA recovery session=${manager.sessionEpoch} cast=${manager.castGeneration} $event")
    }

    fun focusChanged(hasFocus: Boolean) {
        focused = hasFocus
        if (active) manager.projectionState(if (hasFocus) "前台有焦点" else "前台失焦")
        log("focus=$hasFocus bound=$bound")
        if (!active || !online || !focused) return
        if (bound && surface?.isValid != true) surfaceLost()
        if (!bound) {
            bindCurrent()
            awaitSurface()
        } else if (!checking) startChecks("focus")
    }

    fun surfaceLost() {
        detach()
        if (active && online) awaitSurface()
    }

    private fun awaitSurface() {
        if (waiting || !active || !online) return
        waiting = true
        surfaceAttempts = 0
        main.postDelayed(surfaceRetry, 700)
    }

    private val surfaceRetry = object : Runnable {
        override fun run() {
            if (!waiting || !active || !online) return
            if (bound && surface?.isValid == true) {
                waiting = false
                return
            }
            if (!RecoveryPolicy.retrySurface(surfaceAttempts)) {
                waiting = false
                log("surface timeout, waiting for lifecycle callback")
                return
            }
            surfaceAttempts++
            log("surface retry=$surfaceAttempts")
            bindCurrent()
            if (waiting) main.postDelayed(this, 700)
        }
    }

    private fun stopWaiting() {
        waiting = false
        main.removeCallbacks(surfaceRetry)
    }

    private val monitoring get() = active && focused && online && bound && !checking &&
        epoch == manager.sessionEpoch

    private var lastStopId = 0

    // A new SDK video stop gets its own checks, still subject to the shared rebind limit.
    fun checkChannel() {
        if (!monitoring) return
        if (surface?.isValid != true) {
            surfaceLost()
            return
        }
        val stopId = manager.videoStopId
        if (stopId != 0 && lastStopId != stopId) {
            lastStopId = stopId
            exhausted = false
        }
        if (exhausted) return
        if (monitor.channel(SystemClock.uptimeMillis(), manager.isCasting) ==
            RecoveryPolicy.Monitor.Signal.VERIFY_CHANNEL) startChecks("channel stopped")
    }

    // Reuse the existing ambient-light sample instead of copying a second full frame.
    fun observeFrame(frame: Bitmap) {
        if (manager.fusion.waitingForApp || !monitoring || frame.width != 64 || frame.height != 32) return
        frame.getPixels(ambientPixels, 0, 64, 0, 0, 64, 32)
        val signal = monitor.frame(ambientPixels, textureAdvanced)
        textureAdvanced = false
        if (manager.isCasting && RecoveryPolicy.hasPicture(ambientPixels)) {
            exhausted = false
            manager.notePictureConfirmed()
        }
        when (signal) {
            RecoveryPolicy.Monitor.Signal.VERIFY_BLACK -> if (!exhausted) startChecks("black samples")
            RecoveryPolicy.Monitor.Signal.STATIC ->
                log("unchanged samples, casting=${manager.isCasting} ready=${manager.isFrameReady}, preserving output")
            else -> Unit
        }
    }

    private val preview = ImageView(stage.context).apply {
        scaleType = ImageView.ScaleType.FIT_XY
        alpha = .5f
    }
    private val cover = FrameLayout(stage.context).apply {
        visibility = View.GONE
        isClickable = true
        setBackgroundColor(Color.BLACK)
        addView(preview, FrameLayout.LayoutParams(-1, -1))
        addView(TextView(context).apply {
            text = "正在恢复投屏…"
            textSize = 20f
            setTextColor(Color.WHITE)
            setBackgroundColor(0xAA000000.toInt())
            setPadding(24, 12, 24, 12)
        }, FrameLayout.LayoutParams(-2, -2, Gravity.CENTER))
        stage.addView(this, stage.childCount - 1, FrameLayout.LayoutParams(-1, -1))
    }

    private var cachedAspect = 0f
    private fun usableFrame(frame: Bitmap): Boolean {
        val sample = Bitmap.createScaledBitmap(frame, 32, 18, true)
        val pixels = IntArray(576)
        sample.getPixels(pixels, 0, 32, 0, 0, 32, 18)
        if (sample !== frame) sample.recycle()
        return RecoveryPolicy.hasPicture(pixels)
    }

    private val expire = Runnable { clearPreview() }
    private fun clearPreview() {
        captureId++
        main.removeCallbacks(expire)
        cover.animate().cancel()
        cover.visibility = View.GONE
        preview.setImageDrawable(null)
    }

    fun resume() {
        bridge.claimSurface(this)
        manager.projectionState(if (focused) "前台有焦点" else "前台失焦")
        log("resume")
        awaitSurface()
        if (epoch != manager.sessionEpoch || !online) clearPreview()
        if (preview.drawable != null) {
            cover.alpha = 1f
            cover.visibility = View.VISIBLE
            main.postDelayed(expire, 2200)
        }
    }

    fun pause() {
        if (active) manager.projectionState("暂停")
        log("pause bound=$bound")
        stopWaiting()
        val current = view
        if (active && bound && online && current != null && cover.visibility != View.VISIBLE) {
            clearPreview()
            val id = captureId
            epoch = manager.sessionEpoch
            val scale = minOf(1f, 640f / width, 360f / height)
            readFrame(current, (width * scale).toInt().coerceAtLeast(1),
                (height * scale).toInt().coerceAtLeast(1)) { frame ->
                if (frame != null && id == captureId && epoch == manager.sessionEpoch && online) {
                    if (!usableFrame(frame)) {
                        log("discard black preview")
                        return@readFrame
                    }
                    cachedAspect = frame.width.toFloat() / frame.height
                    preview.setImageBitmap(frame)
                    if (active) {
                        cover.alpha = 1f
                        cover.visibility = View.VISIBLE
                        main.postDelayed(expire, 2200)
                    }
                }
            }
            main.postDelayed(expire, 15000)
        } else clearPreview()
        detach()
        bridge.releaseSurface(this)
    }

    fun destroy() {
        stopWaiting()
        detach()
        bridge.releaseSurface(this)
        clearPreview()
        main.removeCallbacksAndMessages(null)
    }

    private fun detach() {
        generation++
        main.removeCallbacks(bindTask)
        main.removeCallbacks(probe)
        pendingSince = -1
        checking = false
        if (bound && active) manager.onSurfaceDestroyed()
        bound = false
        surface = null
        view = null
    }

    fun disconnected() {
        stopWaiting()
        checking = false
        generation++
        main.removeCallbacks(probe)
        clearPreview()
        epoch = -1
    }

    fun appVisible(session: Long) {
        if (session == manager.sessionEpoch && bound && active && online && !checking) startChecks("fusion app")
    }

    fun connected() {
        if (!active || epoch == manager.sessionEpoch) return
        epoch = manager.sessionEpoch
        clearPreview()
        if (bound) startChecks("connected") else awaitSurface()
    }

    fun bind(target: View, output: Surface, w: Int, h: Int) {
        if (preview.drawable != null && h > 0 && kotlin.math.abs(w.toFloat()/h - cachedAspect) > 0.03f)
            clearPreview()
        if (!active || w <= 0 || h <= 0) return
        if (surface !== output || view !== target) detach()
        else if (width == w && height == h && (bound || pendingSince >= 0)) return
        log("surface=${target.javaClass.simpleName} size=${w}x$h valid=${output.isValid}")
        view = target
        surface = output
        width = w
        height = h
        val now = SystemClock.uptimeMillis()
        if (pendingSince < 0) pendingSince = now
        val mismatch = (w > h) != (bridge.videoWidth > bridge.videoHeight)
        main.removeCallbacks(bindTask)
        main.postDelayed(bindTask, RecoveryPolicy.bindDelay(now - pendingSince, mismatch))
    }

    private val bindTask = Runnable {
        pendingSince = -1
        val output = surface ?: return@Runnable
        if (!active) return@Runnable
        if (!output.isValid) {
            if (bound) surfaceLost()
            awaitSurface()
            return@Runnable
        }
        stopWaiting()
        bound = true
        manager.setSurface(output, width, height)
        if (online && !checking) startChecks("surface")
    }

    private fun startChecks(reason: String) {
        lastStopId = manager.videoStopId
        beganAt = SystemClock.uptimeMillis()
        manager.noteAction(reason)
        log("checking reason=$reason")
        exhausted = false
        monitor = RecoveryPolicy.Monitor()
        generation++
        epoch = manager.sessionEpoch
        checking = true
        policy = RecoveryPolicy()
        scheduleProbe()
    }

    fun textureUpdated() {
        if (active && bound) {
            textureAdvanced = true
            textureGeneration = manager.castGeneration
        }
    }

    private fun scheduleProbe(delay: Long? = null) {
        main.removeCallbacks(probe)
        main.postDelayed(probe, delay ?: if (cover.visibility == View.VISIBLE &&
            SystemClock.uptimeMillis() - beganAt < 200) 220L else 800L)
    }

    private val probe = Runnable {
        val target = view ?: return@Runnable
        if (!active || !online || !checking || epoch != manager.sessionEpoch) return@Runnable
        if (!focused) {
            checking = false
            return@Runnable
        }
        if (manager.fusion.waitingForApp && manager.isCasting) {
            checking = false
            clearPreview()
            return@Runnable
        }
        val ticket = generation
        val cast = manager.castGeneration
        readFrame(target, 32, 18) { frame ->
            if (!active || !checking || ticket != generation || !online || epoch != manager.sessionEpoch) return@readFrame
            if (!focused) {
                checking = false
                return@readFrame
            }
            if (cast != manager.castGeneration) {
                scheduleProbe()
                return@readFrame
            }
            val ready = manager.isFrameReady || (target is TextureView && textureGeneration == cast)
            val picture = frame?.let {
                val pixels = IntArray(32 * 18)
                it.getPixels(pixels, 0, 32, 0, 0, 32, 18)
                RecoveryPolicy.hasPicture(pixels)
            }
            // PixelCopy may be unavailable. A valid SDK callback still counts on those devices.
            // Early check only removes the overlay. Preserve the recovery retry budget.
            if (cover.visibility == View.VISIBLE && SystemClock.uptimeMillis() - beganAt < 700 &&
                (picture != true || !ready || !manager.isCasting)) {
                log("early probe picture=$picture ready=$ready")
                scheduleProbe(580L)
                return@readFrame
            }
            if (!manager.videoLinkStable()) {
                log("skip video recovery while USB link is unsettled")
                checking = false
                monitor = RecoveryPolicy.Monitor()
                return@readFrame
            }
            val delay = manager.videoRetryDelay()
            val action = policy.evaluate(picture, ready, manager.isCasting, delay == 0L)
            log("ready=$ready picture=$picture action=$action elapsedMs=${SystemClock.uptimeMillis() - beganAt}")
            when (action) {
                RecoveryPolicy.Action.DONE -> {
                    if (picture == true) manager.notePictureConfirmed()
                    checking = false
                    if (cover.visibility == View.VISIBLE) {
                        cover.animate().alpha(0f).setDuration(150).withEndAction { clearPreview() }.start()
                    } else clearPreview()
                }
                RecoveryPolicy.Action.CHECK_AGAIN -> scheduleProbe()
                RecoveryPolicy.Action.DEFER -> {
                    log("video rebind cooldown remainingMs=$delay")
                    scheduleProbe(delay.coerceIn(100L, 2000L))
                }
                RecoveryPolicy.Action.REBIND -> {
                    lastStopId = manager.videoStopId
                    val output = surface ?: return@readFrame
                    if (!output.isValid) {
                        surfaceLost()
                        return@readFrame
                    }
                    if (manager.retryVideo(output, width, height, epoch, cast)) scheduleProbe()
                    else {
                        checking = false
                        monitor = RecoveryPolicy.Monitor()
                    }
                }
                RecoveryPolicy.Action.GIVE_UP -> {
                    // Inconclusive sampling must not suppress a later WFD_STOPPED.
                    if (picture == false || !manager.isCasting) manager.noteVideoFailure()
                    exhausted = picture != null || !manager.isCasting
                    checking = false
                    clearPreview()
                }
            }
        }
    }

    private fun readFrame(target: View, w: Int, h: Int, result: (Bitmap?) -> Unit) {
        if (target is SurfaceView && Build.VERSION.SDK_INT >= 24 && target.holder.surface.isValid) {
            val bitmap = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
            try {
                PixelCopy.request(target, bitmap, { code ->
                    result(bitmap.takeIf { code == PixelCopy.SUCCESS })
                }, main)
                return
            } catch (_: IllegalArgumentException) {
                // The holder became invalid during the transition.
            }
        }
        result(runCatching { (target as? TextureView)?.getBitmap(w, h) }.getOrNull())
    }
}
