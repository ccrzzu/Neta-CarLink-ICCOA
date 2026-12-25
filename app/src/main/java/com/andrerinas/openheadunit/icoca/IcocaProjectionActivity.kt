package com.andrerinas.openheadunit.icoca

import android.content.Context
import android.content.Intent
import android.content.res.ColorStateList
import android.content.res.Configuration
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Color
import android.graphics.ColorMatrix
import android.graphics.ColorMatrixColorFilter
import android.graphics.drawable.GradientDrawable
import android.net.Uri
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.provider.Settings as AndroidSettings
import android.view.MotionEvent
import android.view.SurfaceView
import android.view.PixelCopy
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.widget.FrameLayout
import android.widget.ImageButton
import android.widget.ImageView
import android.widget.ProgressBar
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.andrerinas.openheadunit.App
import com.andrerinas.openheadunit.R
import com.andrerinas.openheadunit.connection.IcocaBridge
import com.andrerinas.openheadunit.connection.IcocaLinkState
import com.andrerinas.openheadunit.utils.AppLog
import com.andrerinas.openheadunit.utils.AppPermissions
import com.andrerinas.openheadunit.utils.Settings
import com.andrerinas.openheadunit.utils.SystemUI
import com.miauto.app.ProjectionMode
import com.ucar.vehiclesdk.UCarCommon
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.Calendar
import java.util.Locale

/**
 * Host for the ICCOA CarLink phone stream (2:1, positioned just above Neta S's bottom card
 * rounded corners with flat edges + static-locked ambient wallpaper color blend + top frosted
 * phone-only music player & time/lunar capsule).
 */
class IcocaProjectionActivity : AppCompatActivity() {

    private lateinit var bridge: IcocaBridge
    private var renderer: View? = null
    private val settings by lazy { Settings(this) }
    private val preferences by lazy { getSharedPreferences(Settings.PREFS_NAME, MODE_PRIVATE) }
    private val modeListener = android.content.SharedPreferences.OnSharedPreferenceChangeListener { _, key ->
        if (key == "show-top-cards") {
            lastWindowWidth = 0
            rootView?.let { updateWindow(it) }
        }
    }
    private var topZone: View? = null
    private var bottomSpacer: View? = null
    private var seamTop: View? = null
    private var seamBot: View? = null
    private var hintView: View? = null
    private var projectionContainer: FrameLayout? = null
    private var projectionHost: FrameLayout? = null
    private var overlaySideCards: android.widget.LinearLayout? = null
    private var overlayWallpaper: View? = null
    private var fusionPanel: FusionPanel? = null
    private var rootView: View? = null
    private val ambientDrawable = AmbientMeshDrawable()
    private var lastBaseTopColor: Int = Color.rgb(24, 29, 42)
    private var lastBaseBotColor: Int = Color.rgb(16, 20, 28)
    private var lastAccentLeft: Int = Color.rgb(74, 118, 224)
    private var lastAccentRight: Int = Color.rgb(154, 96, 218)
    private var lastAccentMid: Int = Color.rgb(52, 168, 154)
    private var overlayCardsDocked: Boolean = false
    private var overlayBackdropApplied: Boolean = false
    private var musicCardHomeParams: ViewGroup.LayoutParams? = null
    private var clockCardHomeParams: ViewGroup.LayoutParams? = null
    private var envCardHomeParams: ViewGroup.LayoutParams? = null

    // Top-zone multi-mode views (MODE_DUAL / MODE_CLOCK / MODE_HIDDEN)
    private var topCardsContainer: View? = null
    private var pureClockContainer: View? = null
    private var pureClockCard: View? = null
    private var pureClockTime: TextView? = null
    private var pureClockSep: View? = null
    private var pureClockDate: TextView? = null
    private var pureClockSub: TextView? = null
    private var btnToggleCards: TextView? = null
    private var topCardMode: Int = MODE_DUAL
    private var musicCard: View? = null
    private var musicParticleWave: MusicParticleWaveView? = null
    private var envCard: View? = null
    private var envParticleWave: MusicParticleWaveView? = null
    private var envWeatherIcon: TextView? = null
    private var envWeatherTemp: TextView? = null
    private var envWeatherDesc: TextView? = null
    private var envSep: View? = null
    private var envCompass: CompassAltitudeView? = null
    private var envHeading: TextView? = null
    private var envGeo: TextView? = null
    private var infoCapsule: View? = null
    private var clockParticleWave: MusicParticleWaveView? = null
    private var navCard: View? = null
    private var navParticleWave: MusicParticleWaveView? = null
    private var navDirection: ImageView? = null
    private var navStatus: TextView? = null
    private var navTitle: TextView? = null
    private var navSubtitle: TextView? = null
    private var navDetail: TextView? = null
    private var lastNavCardVisible: Boolean = false
    private var musicSource: TextView? = null
    private var musicTitle: TextView? = null
    private var musicArtist: TextView? = null
    private var mediaControls: android.widget.LinearLayout? = null
    private var btnPrev: ImageButton? = null
    private var btnPlayPause: ImageButton? = null
    private var btnNext: ImageButton? = null
    private var clockTime: TextView? = null
    private var clockSub: TextView? = null
    private var dateSolar: TextView? = null
    private var dateLunar: TextView? = null
    private var infoSep: View? = null

    private var ambientLocked: Boolean = false
    private var sampleScheduled: Boolean = false
    private var isLightAmbient: Boolean = false
    private var lastAmbientSampleMs: Long = 0L
    private var ambientInitialized: Boolean = false

    // Music playback state (phone ICCOA source only)
    private var localPlaying: Boolean = false
    private var lastTrackKey: String? = null
    private val nightModeReceiver = object : android.content.BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            if (intent?.action == com.andrerinas.openheadunit.aap.AapService.ACTION_NIGHT_MODE_CHANGED) {
                val isNight = intent.getBooleanExtra("isNight", !isLightAmbient)
                AppLog.i("ICCOA projection: received NIGHT_MODE_CHANGED isNight=$isNight -> re-sampling ambient")
                ambientLocked = false
                // 车机刚切完主题，手机端地图可能延迟 0.5~1.5s 才变色，连采两次确保立刻跟上
                uiHandler.postDelayed({ sampleAmbientOnce(force = true) }, 450L)
                uiHandler.postDelayed({ sampleAmbientOnce(force = true) }, 1500L)
            }
        }
    }
    private var isNightReceiverRegistered: Boolean = false

    private val uiHandler = Handler(Looper.getMainLooper())
    private val ticker = object : Runnable {
        override fun run() {
            bridge.sdkDisplayHost.checkHealth()
            updateClockAndDate()
            rootView?.let { updateWindow(it) }
            updateOverlayBackdrop()
            val now = android.os.SystemClock.elapsedRealtime()
            if (now - lastAmbientSampleMs >= 2000L) {
                sampleAmbientOnce(force = false)
            }
            uiHandler.postDelayed(this, 1000L)
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        setContentView(R.layout.activity_icoca_projection)

        bridge = App.provide(this).icocaBridge
        rootView = findViewById(R.id.icoca_root)
        applySystemUiMode()
        topZone = findViewById(R.id.top_ambient_zone)
        bottomSpacer = findViewById(R.id.bottom_ambient_spacer)
        seamTop = findViewById(R.id.seam_top)
        seamBot = findViewById(R.id.seam_bot)
        hintView = findViewById(R.id.icoca_hint)
        projectionContainer = findViewById(R.id.projection_container)
        projectionHost = findViewById(R.id.projection_host)
        overlaySideCards = findViewById(R.id.overlay_side_cards)
        overlayWallpaper = findViewById(R.id.overlay_wallpaper)
        projectionContainer?.addOnLayoutChangeListener { _, _, _, _, _, _, _, _, _ ->
            bridge.sdkDisplayHost.activityLayoutChanged(this)
        }
        bridge.sdkDisplayHost.attachActivity(
            this,
            requireNotNull(projectionContainer),
            findViewById(R.id.projection_host),
        )
        fusionPanel = FusionPanel(this, bridge.manager.fusion) { listOpen ->
            bridge.sdkDisplayHost.setFusionAppListOpen(listOpen)
            updateOverlayBackdrop()
        }
        bridge.sdkDisplayHost.onUserRequestedFullscreenChanged = { fullscreen ->
            fusionPanel?.onWindowFullscreen(fullscreen)
            updateOverlayBackdrop()
        }

        topCardsContainer = findViewById(R.id.top_cards_container)
        pureClockContainer = findViewById(R.id.pure_clock_container)
        pureClockCard = findViewById(R.id.pure_clock_card)
        pureClockTime = findViewById(R.id.pure_clock_time)
        pureClockSep = findViewById(R.id.pure_clock_sep)
        pureClockDate = findViewById(R.id.pure_clock_date)
        pureClockSub = findViewById(R.id.pure_clock_sub)
        btnToggleCards = findViewById(R.id.btn_toggle_cards)
        musicCard = findViewById(R.id.music_card)
        musicParticleWave = findViewById(R.id.music_particle_wave)
        envCard = findViewById(R.id.env_card)
        envParticleWave = findViewById(R.id.env_particle_wave)
        envWeatherIcon = findViewById(R.id.env_weather_icon)
        envWeatherTemp = findViewById(R.id.env_weather_temp)
        envWeatherDesc = findViewById(R.id.env_weather_desc)
        envSep = findViewById(R.id.env_sep)
        envCompass = findViewById(R.id.env_compass)
        envHeading = findViewById(R.id.env_heading)
        envGeo = findViewById(R.id.env_geo)
        infoCapsule = findViewById(R.id.info_capsule)
        clockParticleWave = findViewById(R.id.clock_particle_wave)
        navCard = findViewById(R.id.nav_card)
        navParticleWave = findViewById(R.id.nav_particle_wave)
        navDirection = findViewById(R.id.nav_direction)
        navStatus = findViewById(R.id.nav_status)
        navTitle = findViewById(R.id.nav_title)
        navSubtitle = findViewById(R.id.nav_subtitle)
        navDetail = findViewById(R.id.nav_detail)
        musicSource = findViewById(R.id.music_source)
        musicTitle = findViewById(R.id.music_title)
        musicArtist = findViewById(R.id.music_artist)
        mediaControls = findViewById(R.id.media_controls)
        btnPrev = findViewById(R.id.btn_prev)
        btnPlayPause = findViewById(R.id.btn_play_pause)
        btnNext = findViewById(R.id.btn_next)
        clockTime = findViewById(R.id.clock_time)
        clockSub = findViewById(R.id.clock_sub)
        dateSolar = findViewById(R.id.date_solar)
        dateLunar = findViewById(R.id.date_lunar)
        infoSep = findViewById(R.id.info_sep)

        musicParticleWave?.apply {
            setAudioReactive(true)
            setParticleDensity(1f)
            setMotionOffset(0.16f)
        }
        envParticleWave?.apply {
            setAudioReactive(false)
            setParticleDensity(0.58f)
            setMotionOffset(0.47f)
            setPlaying(true)
        }
        clockParticleWave?.apply {
            setAudioReactive(false)
            setParticleDensity(0.52f)
            setMotionOffset(0.79f)
            setPlaying(true)
        }
        navParticleWave?.apply {
            setAudioReactive(false)
            setParticleDensity(0.5f)
            setMotionOffset(0.31f)
            setPlaying(true)
        }

        applyCardTheme(isLight = false)
        updateClockAndDate()

        val prefs = getSharedPreferences("netas_ui", Context.MODE_PRIVATE)
        topCardMode = if (prefs.contains("top_card_mode")) {
            prefs.getInt("top_card_mode", MODE_DUAL).coerceIn(MODE_DUAL, MODE_HIDDEN)
        } else {
            if (prefs.getBoolean("show_top_cards", true)) MODE_DUAL else MODE_HIDDEN
        }
        applyTopCardMode()

        // Transient hints & gesture controls: keep screen free of permanent text buttons
        val disconnectBtn = findViewById<View>(R.id.icoca_disconnect)
        val hideModeHintRunnable = Runnable {
            btnToggleCards?.animate()?.alpha(0f)?.setDuration(250)?.withEndAction {
                btnToggleCards?.visibility = View.GONE
            }?.start()
        }
        val hideDisconnectRunnable = Runnable {
            disconnectBtn?.animate()?.alpha(0f)?.setDuration(250)?.withEndAction {
                disconnectBtn.visibility = View.GONE
            }?.start()
        }
        fun flashModeHint() {
            val tv = btnToggleCards ?: return
            tv.removeCallbacks(hideModeHintRunnable)
            tv.animate().cancel()
            tv.alpha = 0f
            tv.visibility = View.VISIBLE
            tv.animate().alpha(0.85f).setDuration(150).start()
            tv.postDelayed(hideModeHintRunnable, 1200)
        }
        fun showDisconnectBriefly() {
            val btn = disconnectBtn ?: return
            btn.removeCallbacks(hideDisconnectRunnable)
            btn.animate().cancel()
            btn.alpha = 0f
            btn.visibility = View.VISIBLE
            btn.animate().alpha(0.92f).setDuration(180).start()
            btn.postDelayed(hideDisconnectRunnable, 3500)
        }
        fun hideDisconnectNow() {
            val btn = disconnectBtn ?: return
            btn.removeCallbacks(hideDisconnectRunnable)
            if (btn.visibility == View.VISIBLE) {
                hideDisconnectRunnable.run()
            }
        }

        val topGestureDetector = android.view.GestureDetector(
            this,
            object : android.view.GestureDetector.SimpleOnGestureListener() {
                override fun onDown(e: MotionEvent): Boolean = true

                override fun onSingleTapConfirmed(e: MotionEvent): Boolean {
                    ambientLocked = false
                    sampleAmbientOnce()
                    return true
                }

                override fun onFling(
                    e1: MotionEvent?,
                    e2: MotionEvent,
                    velocityX: Float,
                    velocityY: Float,
                ): Boolean {
                    val start = e1 ?: return false
                    val dx = e2.x - start.x
                    val dy = e2.y - start.y
                    val minSwipe = 80f
                    if (kotlin.math.abs(dx) > kotlin.math.abs(dy) && kotlin.math.abs(dx) > minSwipe) {
                        // Horizontal swipe: cycle top card mode
                        topCardMode = if (dx < 0) (topCardMode + 1) % 3 else (topCardMode + 2) % 3
                        prefs.edit().putInt("top_card_mode", topCardMode).apply()
                        applyTopCardMode()
                        flashModeHint()
                        return true
                    } else if (kotlin.math.abs(dy) > minSwipe) {
                        // Swipe down: reveal disconnect button; swipe up: hide it
                        if (dy > 0) showDisconnectBriefly() else hideDisconnectNow()
                        return true
                    }
                    return false
                }
            },
        )
        topZone?.setOnTouchListener { _, event ->
            topGestureDetector.onTouchEvent(event)
            true
        }

        // Media controls -> direct ICCOA key events to phone
        btnPrev?.setOnClickListener {
            bridge.sendMediaKey(UCarCommon.KeyCodeType.KEY_CODE_MEDIA_PREVIOUS)
        }
        btnPlayPause?.setOnClickListener {
            // Samsung CarLink often reports isPlaying=false even while playing;
            // toggle locally and send explicit PAUSE / PLAY key events.
            val key = if (localPlaying) {
                UCarCommon.KeyCodeType.KEY_CODE_MEDIA_PAUSE
            } else {
                UCarCommon.KeyCodeType.KEY_CODE_MEDIA_PLAY
            }
            bridge.sendMediaKey(key)
            localPlaying = !localPlaying
            musicParticleWave?.setPlaying(localPlaying)
            btnPlayPause?.setImageResource(
                if (localPlaying) R.drawable.ic_media_pause else R.drawable.ic_media_play,
            )
        }
        btnNext?.setOnClickListener {
            bridge.sendMediaKey(UCarCommon.KeyCodeType.KEY_CODE_MEDIA_NEXT)
        }

        // Tap bottom ambient area to manually re-sample after changing phone wallpaper
        bottomSpacer?.setOnClickListener {
            ambientLocked = false
            sampleAmbientOnce()
        }

        rootView?.addOnLayoutChangeListener { v, _, _, _, _, _, _, _, _ ->
            updateWindow(v)
        }

        findViewById<View>(R.id.icoca_disconnect).setOnClickListener {
            AppLog.i("ICCOA projection: disconnect tapped")
            bridge.disconnectSession()
            finish()
        }

        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.STARTED) {
                launch {
                    val manager = bridge.manager
                    var probe = com.miauto.app.DecoderProbe()
                    var generation = -1
                    while (true) {
                        kotlinx.coroutines.delay(2000)
                        val adapter = manager.activeDecoderOwner() ?: continue
                        val epoch = manager.sessionEpoch
                        if (generation != manager.castGeneration) {
                            generation = manager.castGeneration
                            probe = com.miauto.app.DecoderProbe()
                        }
                        val output = renderer ?: continue
                        if (output.windowToken == null) continue
                        val viewInfo = com.miauto.app.ProjectionViewInfo(
                            output.javaClass.simpleName,
                            output.isHardwareAccelerated,
                        )
                        val snapshot = withContext(Dispatchers.IO) { probe.capture(adapter, null, viewInfo) }
                        if (renderer === output && manager.isCasting && manager.sessionEpoch == epoch &&
                            manager.castGeneration == generation) {
                            manager.performance.record(epoch, generation, snapshot)
                            manager.recordMirrorDecoder(generation, snapshot)
                        }
                    }
                }
                launch {
                    bridge.manager.fusion.state.collect { state ->
                        fusionPanel?.render(state)
                        bridge.sdkDisplayHost.onFusionState(state)
                        updateOverlayBackdrop()
                    }
                }
                launch {
                    bridge.state.collect { state ->
                        if (state.phase != IcocaLinkState.Phase.Connected) {
                            ambientLocked = false
                        } else {
                            updateRenderer()
                        }
                        hintView?.visibility =
                            if (state.phase == IcocaLinkState.Phase.Connected) View.GONE else View.VISIBLE
                    }
                }
                launch {
                    bridge.music.collect { info ->
                        renderMusicInfo(info)
                    }
                }
                launch {
                    bridge.navigation.collect { info ->
                        renderOverlayNavCard(info)
                    }
                }
            }
        }
        promptOverlayPermissionIfNeeded()
    }

    private fun promptOverlayPermissionIfNeeded() {
        if (!ProjectionMode.needsOverlayPermission(settings.projectionMode) ||
            AppPermissions.isOverlayGranted(this)
        ) return
        MaterialAlertDialogBuilder(this, R.style.DarkAlertDialog)
            .setTitle(R.string.iccoa_overlay_title)
            .setMessage(R.string.iccoa_overlay_message)
            .setPositiveButton(R.string.iccoa_overlay_open) { _, _ -> openOverlayPermissionSettings() }
            .setNegativeButton(android.R.string.cancel, null)
            .show()
    }

    private fun openOverlayPermissionSettings() {
        val uri = Uri.parse("package:$packageName")
        try {
            startActivity(Intent(AndroidSettings.ACTION_MANAGE_OVERLAY_PERMISSION, uri))
        } catch (_: Exception) {
            try {
                startActivity(Intent(AndroidSettings.ACTION_MANAGE_OVERLAY_PERMISSION))
            } catch (_: Exception) {
                startActivity(Intent(AndroidSettings.ACTION_APPLICATION_DETAILS_SETTINGS, uri))
            }
        }
    }

    private fun applyTopCardMode() {
        topCardsContainer?.visibility = if (topCardMode == MODE_DUAL) View.VISIBLE else View.GONE
        pureClockContainer?.visibility = if (topCardMode == MODE_CLOCK) View.VISIBLE else View.GONE
        btnToggleCards?.text = when (topCardMode) {
            MODE_DUAL -> "⇄ 双卡模式"
            MODE_CLOCK -> "⇄ 纯净时钟"
            else -> "⇄ 纯净壁纸"
        }
    }

    private fun renderMusicInfo(info: UCarCommon.MusicInfo?) {
        if (info == null || info.isDestroyed) {
            localPlaying = false
            lastTrackKey = null
            musicSource?.text = "● 手机播放源"
            musicTitle?.text = "暂无播放"
            musicArtist?.text = "等待手机音乐"
            btnPlayPause?.setImageResource(R.drawable.ic_media_play)
            musicParticleWave?.setPlaying(false)
            return
        }

        val title = info.title?.takeIf { it.isNotBlank() } ?: "未知曲目"
        val artist = info.artistName?.takeIf { it.isNotBlank() }
            ?: info.albumName?.takeIf { it.isNotBlank() }
            ?: "手机播放源"
        val lyric = info.lyrics?.trim()?.replace("\n", " ")?.takeIf { it.isNotBlank() }

        val totalMs = info.totalTimesMs.coerceAtLeast(0L)
        musicSource?.text = if (totalMs > 0L) "● 手机播放源 · ${formatDuration(totalMs)}" else "● 手机播放源"
        musicTitle?.text = title
        musicArtist?.text = if (lyric != null) "♪ $lyric" else artist

        // When a new track arrives, assume it is playing unless user pauses it
        val trackKey = listOf(
            title,
            info.artistName?.trim().orEmpty(),
            info.albumName?.trim().orEmpty(),
        ).joinToString(separator = "\u0000")
        val trackChanged = trackKey != lastTrackKey
        if (trackChanged) {
            lastTrackKey = trackKey
            localPlaying = true
        } else if (info.isPlaying) {
            localPlaying = true
        }

        btnPlayPause?.setImageResource(
            if (localPlaying) R.drawable.ic_media_pause else R.drawable.ic_media_play,
        )
        musicParticleWave?.setPlaying(localPlaying)
        if (trackChanged) {
            AppLog.i("ICCOA music: title=\"$title\" artist=\"$artist\"")
        }
    }

    private fun formatDuration(ms: Long): String {
        val totalSec = (ms / 1000L).coerceAtLeast(0L)
        val min = totalSec / 60L
        val sec = totalSec % 60L
        return String.format(Locale.US, "%02d:%02d", min, sec)
    }

    private fun updateClockAndDate() {
        val cal = Calendar.getInstance()
        val hh = cal.get(Calendar.HOUR_OF_DAY)
        val mm = cal.get(Calendar.MINUTE)
        val month = cal.get(Calendar.MONTH) + 1
        val day = cal.get(Calendar.DAY_OF_MONTH)
        val timeStr = String.format(Locale.US, "%02d:%02d", hh, mm)
        val weekday = ChineseLunar.formatWeekday(cal)
        val solar = "${month}月${day}日"
        val lunar = ChineseLunar.formatLunar(cal.timeInMillis)

        clockTime?.text = timeStr
        clockSub?.text = weekday
        dateSolar?.text = solar
        dateLunar?.text = lunar

        pureClockTime?.text = timeStr
        pureClockDate?.text = "$solar · $weekday"
        pureClockSub?.text = lunar
    }

    private fun deriveAccentColor(baseColor: Int, isLight: Boolean): Int {
        val hsv = FloatArray(3)
        Color.colorToHSV(baseColor, hsv)
        hsv[1] = (hsv[1] * 1.45f).coerceIn(0.45f, 0.85f)
        hsv[2] = if (isLight) hsv[2].coerceIn(0.35f, 0.58f) else hsv[2].coerceIn(0.75f, 0.96f)
        return Color.HSVToColor(hsv)
    }

    private fun applyCardTheme(isLight: Boolean) {
        isLightAmbient = isLight
        val cardRadius = dpToPx(22f)
        val accent = deriveAccentColor(lastBaseTopColor, isLight)
        val ar = Color.red(accent)
        val ag = Color.green(accent)
        val ab = Color.blue(accent)

        // Deep layered glass gradient with subtle accent tint & elevated shadow
        val cardTopBg = if (isLight) {
            Color.argb(156, 255, 255, 255)
        } else {
            Color.argb(128, (ar * 0.22f + 14).toInt(), (ag * 0.22f + 16).toInt(), (ab * 0.22f + 24).toInt())
        }
        val cardBotBg = if (isLight) {
            Color.argb(112, (ar * 0.16f + 218).toInt(), (ag * 0.16f + 220).toInt(), (ab * 0.16f + 230).toInt())
        } else {
            Color.argb(168, 8, 10, 18)
        }
        val cardStrokeColor = if (isLight) {
            Color.argb(185, 255, 255, 255)
        } else {
            Color.argb(92, (ar * 0.55f + 115).toInt(), (ag * 0.55f + 115).toInt(), (ab * 0.55f + 115).toInt())
        }
        val strokePx = dpToPx(1.25f).toInt().coerceAtLeast(1)
        val elevPx = dpToPx(14f)

        fun makeGlass(): GradientDrawable = GradientDrawable(
            GradientDrawable.Orientation.TOP_BOTTOM,
            intArrayOf(cardTopBg, cardBotBg),
        ).apply {
            shape = GradientDrawable.RECTANGLE
            cornerRadius = cardRadius
            setStroke(strokePx, cardStrokeColor)
        }
        listOf(musicCard, envCard, infoCapsule, pureClockCard, navCard).forEach { card ->
            card?.background = makeGlass()
            card?.elevation = elevPx
        }

        val primaryText = if (isLight) Color.argb(242, 18, 24, 48) else Color.argb(245, 255, 255, 255)
        val secondaryText = if (isLight) Color.argb(176, 28, 36, 66) else Color.argb(184, 226, 232, 248)
        val accentSepColor = Color.argb(if (isLight) 120 else 145, ar, ag, ab)

        musicTitle?.setTextColor(primaryText)
        musicArtist?.setTextColor(secondaryText)
        musicSource?.setTextColor(accent)
        envWeatherTemp?.setTextColor(primaryText)
        envWeatherDesc?.setTextColor(accent)
        envSep?.setBackgroundColor(accentSepColor)
        envCompass?.setThemeColors(primaryText, accent)
        envHeading?.setTextColor(primaryText)
        envGeo?.setTextColor(secondaryText)
        clockTime?.setTextColor(primaryText)
        clockSub?.setTextColor(accent)
        dateSolar?.setTextColor(primaryText)
        dateLunar?.setTextColor(secondaryText)
        navStatus?.setTextColor(accent)
        navTitle?.setTextColor(primaryText)
        navSubtitle?.setTextColor(secondaryText)
        navDetail?.setTextColor(secondaryText)
        if (navDirection?.drawable != null && navDirection?.tag != NAV_ICON_BITMAP) {
            navDirection?.imageTintList = ColorStateList.valueOf(primaryText)
        }
        pureClockTime?.setTextColor(primaryText)
        pureClockDate?.setTextColor(primaryText)
        pureClockSub?.setTextColor(accent)
        btnToggleCards?.setTextColor(secondaryText)
        infoSep?.setBackgroundColor(accentSepColor)
        pureClockSep?.setBackgroundColor(accentSepColor)
        musicParticleWave?.setAccentColor(accent)
        envParticleWave?.setAccentColor(accent)
        clockParticleWave?.setAccentColor(accent)
        navParticleWave?.setAccentColor(accent)

        val controlPillBg = if (isLight) Color.argb(122, 255, 255, 255) else Color.argb(38, 255, 255, 255)
        val controlPillStroke = if (isLight) Color.argb(130, 255, 255, 255) else Color.argb(32, 255, 255, 255)
        val playBtnBg = if (isLight) Color.argb(224, 24, 30, 56) else Color.argb(230, 255, 255, 255)
        val playIconTint = if (isLight) Color.WHITE else Color.rgb(24, 30, 56)

        fun makeCircle(color: Int): GradientDrawable = GradientDrawable().apply {
            shape = GradientDrawable.OVAL
            setColor(color)
        }

        mediaControls?.background = GradientDrawable().apply {
            shape = GradientDrawable.RECTANGLE
            cornerRadius = dpToPx(60f)
            setColor(controlPillBg)
            setStroke(dpToPx(1f).toInt().coerceAtLeast(1), controlPillStroke)
        }
        mediaControls?.elevation = dpToPx(2f)

        btnPrev?.background = null
        btnNext?.background = null
        btnPlayPause?.background = makeCircle(playBtnBg)

        btnPrev?.imageTintList = ColorStateList.valueOf(primaryText)
        btnNext?.imageTintList = ColorStateList.valueOf(primaryText)
        btnPlayPause?.imageTintList = ColorStateList.valueOf(playIconTint)
    }

    private fun colorDistance(c1: Int, c2: Int): Int {
        return kotlin.math.abs(Color.red(c1) - Color.red(c2)) +
            kotlin.math.abs(Color.green(c1) - Color.green(c2)) +
            kotlin.math.abs(Color.blue(c1) - Color.blue(c2))
    }

    private fun updateRenderer() {
        val stage = projectionContainer ?: return
        val host = bridge.sdkDisplayHost
        renderer = host.view
        host.attachActivity(this, stage, findViewById(R.id.projection_host))
        bridge.lastStage = "${host.view.javaClass.simpleName} · unified-host"
        AppLog.i("ICCOA renderer ${host.view.javaClass.simpleName} unified-host")
    }

    private fun sampleAmbientOnce(force: Boolean = false) {
        if (bridge.sdkDisplayHost.overlayBackdropVisible()) return
        val current = renderer as? SurfaceView ?: return
        if (android.os.Build.VERSION.SDK_INT < 24 || !current.holder.surface.isValid) return
        lastAmbientSampleMs = android.os.SystemClock.elapsedRealtime()
        val frame = Bitmap.createBitmap(64, 32, Bitmap.Config.ARGB_8888)
        try {
            PixelCopy.request(current, frame, { result ->
                if (result == PixelCopy.SUCCESS && renderer === current && isForeground) {
                    bridge.sdkDisplayHost.observeFrame(frame)
                    applyAmbientFrame(frame, force)
                } else frame.recycle()
            }, uiHandler)
        } catch (_: IllegalArgumentException) {
            frame.recycle()
        }
    }

    private fun applyAmbientFrame(bmp: Bitmap, force: Boolean) {
        if (bridge.sdkDisplayHost.overlayBackdropVisible()) {
            bmp.recycle()
            return
        }
        try {
            val topColor = averageRegion(bmp, 2, 0, 62, 2)
            val botColor = averageRegion(bmp, 2, 30, 62, 32)
            // Avoid locking onto an all-black frame before CarLink finishes rendering
            if (isNearlyBlack(topColor) && isNearlyBlack(botColor)) return

            val luma = 0.299 * Color.red(topColor) + 0.587 * Color.green(topColor) + 0.114 * Color.blue(topColor)
            val newIsLight = luma >= 140.0
            val changed = !ambientInitialized || force ||
                newIsLight != isLightAmbient ||
                colorDistance(topColor, lastBaseTopColor) >= 24 ||
                colorDistance(botColor, lastBaseBotColor) >= 24
            if (!changed) return

            val leftAccent = averageRegion(bmp, 2, 0, 22, 10)
            val rightAccent = averageRegion(bmp, 42, 0, 62, 10)
            val midAccent = averageRegion(bmp, 20, 22, 44, 32)
            lastBaseTopColor = topColor
            lastBaseBotColor = botColor
            lastAccentLeft = leftAccent
            lastAccentRight = rightAccent
            lastAccentMid = midAccent
            ambientInitialized = true

            if (rootView?.background !== ambientDrawable) {
                rootView?.background = ambientDrawable
            }
            ambientDrawable.animateToColors(topColor, botColor, leftAccent, rightAccent, midAccent)
            ambientDrawable.startDrift()
            seamTop?.background = GradientDrawable(
                GradientDrawable.Orientation.TOP_BOTTOM,
                intArrayOf(topColor, Color.argb(0, Color.red(topColor), Color.green(topColor), Color.blue(topColor))),
            )
            seamBot?.background = GradientDrawable(
                GradientDrawable.Orientation.BOTTOM_TOP,
                intArrayOf(botColor, Color.argb(0, Color.red(botColor), Color.green(botColor), Color.blue(botColor))),
            )
            applyCardTheme(isLight = newIsLight)
            ambientLocked = true
        } finally {
            bmp.recycle()
        }
    }

    private fun averageRegion(bmp: Bitmap, x0: Int, y0: Int, x1: Int, y1: Int): Int {
        var r = 0L
        var g = 0L
        var b = 0L
        var n = 0L
        for (y in y0 until y1.coerceAtMost(bmp.height)) {
            for (x in x0 until x1.coerceAtMost(bmp.width)) {
                val p = bmp.getPixel(x, y)
                r += Color.red(p)
                g += Color.green(p)
                b += Color.blue(p)
                n++
            }
        }
        if (n == 0L) return Color.rgb(26, 30, 36)
        return Color.rgb((r / n).toInt(), (g / n).toInt(), (b / n).toInt())
    }

    private fun isNearlyBlack(c: Int): Boolean =
        Color.red(c) < 8 && Color.green(c) < 8 && Color.blue(c) < 8

    private fun updateOverlayBackdrop() {
        val show = bridge.sdkDisplayHost.overlayBackdropVisible()
        val host = projectionHost
        val stage = projectionContainer
        if (show) {
            host?.setBackgroundColor(Color.TRANSPARENT)
            stage?.setBackgroundColor(Color.TRANSPARENT)
            (host?.parent as? View)?.setBackgroundColor(Color.TRANSPARENT)
            overlayWallpaper?.visibility = View.VISIBLE
            ambientDrawable.pauseDrift()
            if (!overlayBackdropApplied) {
                applyCardTheme(isLight = false)
                overlayBackdropApplied = true
                refreshEnvWeatherIfNeeded()
            }
            dockOverlayCards(bridge.sdkDisplayHost.overlayCardsVisible())
            renderOverlayNavCard(bridge.navigation.value)
        } else if (overlayCardsDocked || overlayBackdropApplied) {
            overlayBackdropApplied = false
            overlayWallpaper?.visibility = View.GONE
            dockOverlayCards(false)
            renderOverlayNavCard(bridge.navigation.value)
            host?.setBackgroundColor(Color.rgb(16, 23, 34))
            stage?.setBackgroundColor(Color.BLACK)
            if (rootView?.background === ambientDrawable) {
                ambientDrawable.startDrift()
            }
        }
    }

    private fun dockOverlayCards(show: Boolean) {
        val stack = overlaySideCards ?: return
        val home = topCardsContainer as? android.widget.LinearLayout ?: return
        val music = musicCard ?: return
        val clock = infoCapsule ?: return
        val weather = envCard ?: return
        if (show == overlayCardsDocked) {
            stack.visibility = if (show) View.VISIBLE else View.GONE
            renderOverlayNavCard(bridge.navigation.value)
            return
        }
        if (show) {
            musicCardHomeParams = music.layoutParams
            clockCardHomeParams = clock.layoutParams
            envCardHomeParams = weather.layoutParams
            (music.parent as? ViewGroup)?.removeView(music)
            (clock.parent as? ViewGroup)?.removeView(clock)
            (weather.parent as? ViewGroup)?.removeView(weather)
            stack.addView(
                clock,
                android.widget.LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    dpToPx(OverlaySideCardsPolicy.CLOCK_HEIGHT_DP.toFloat()).toInt(),
                ).apply { bottomMargin = dpToPx(OverlaySideCardsPolicy.GAP_DP.toFloat()).toInt() },
            )
            stack.addView(
                weather,
                android.widget.LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    dpToPx(OverlaySideCardsPolicy.WEATHER_HEIGHT_DP.toFloat()).toInt(),
                ).apply { bottomMargin = dpToPx(OverlaySideCardsPolicy.GAP_DP.toFloat()).toInt() },
            )
            stack.addView(
                music,
                android.widget.LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    dpToPx(OverlaySideCardsPolicy.MUSIC_HEIGHT_DP.toFloat()).toInt(),
                ),
            )
            stack.visibility = View.VISIBLE
            overlayCardsDocked = true
        } else {
            stack.removeView(music)
            stack.removeView(clock)
            stack.removeView(weather)
            stack.visibility = View.GONE
            home.addView(music, 0, musicCardHomeParams ?: music.layoutParams)
            home.addView(weather, home.childCount.coerceAtMost(2), envCardHomeParams ?: weather.layoutParams)
            home.addView(clock, clockCardHomeParams ?: clock.layoutParams)
            overlayCardsDocked = false
        }
        renderOverlayNavCard(bridge.navigation.value)
    }

    private fun renderOverlayNavCard(info: UCarCommon.NavigationInfo?) {
        val card = navCard ?: return
        val content = OverlayNavCardPolicy.content(
            navigating = info?.isNavigating == true,
            title1 = info?.title1,
            title2 = info?.title2,
            distance = info?.distance,
            distanceUnit = info?.distanceUnit,
            operation = info?.operation,
            where = info?.where,
        )
        val show = overlayCardsDocked && content.visible
        card.visibility = if (show) View.VISIBLE else View.GONE
        if (show != lastNavCardVisible) {
            lastNavCardVisible = show
            AppLog.i("ICCOA overlay nav card visible=$show title=${content.title}")
        }
        if (!show) return
        navTitle?.text = content.title
        bindNavLine(navSubtitle, content.subtitle)
        bindNavLine(navDetail, content.detail)
        bindNavDirection(info?.directionIcon)
    }

    private fun bindNavLine(view: TextView?, value: String?) {
        if (view == null) return
        if (value.isNullOrBlank()) {
            view.visibility = View.GONE
        } else {
            view.text = value
            view.visibility = View.VISIBLE
        }
    }

    private fun bindNavDirection(bytes: ByteArray?) {
        val icon = navDirection ?: return
        val bitmap = bytes?.takeIf { it.isNotEmpty() }?.let {
            runCatching { BitmapFactory.decodeByteArray(it, 0, it.size) }.getOrNull()
        }
        if (bitmap != null) {
            icon.setImageBitmap(bitmap)
            icon.imageTintList = null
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
            icon.tag = NAV_ICON_BITMAP
        } else {
            icon.setImageResource(R.drawable.ic_capsule_nav)
            icon.colorFilter = null
            icon.imageTintList = ColorStateList.valueOf(
                if (isLightAmbient) Color.argb(242, 18, 24, 48) else Color.argb(245, 255, 255, 255),
            )
            icon.tag = NAV_ICON_FALLBACK
        }
    }

    private fun updateSplitLayout(rootW: Int, rootH: Int) {
        if (rootW <= 0 || rootH <= 0) return
        updateOverlayBackdrop()
        val proj = findViewById<View>(R.id.projection_host)
        val overlayBackdrop = bridge.sdkDisplayHost.overlayBackdropVisible()
        val showAmbient = !overlayBackdrop && ProjectionLayout.showCards(rootW, rootH, settings.showTopCards)
        val targetProjH = ProjectionLayout.stageHeight(rootW, rootH, settings.showTopCards)
        val vis = if (showAmbient) View.VISIBLE else View.GONE
        topZone?.visibility = vis
        bottomSpacer?.visibility = View.GONE
        seamTop?.visibility = vis
        seamBot?.visibility = View.GONE
        val desiredH = if (showAmbient) targetProjH else ViewGroup.LayoutParams.MATCH_PARENT
        val lp = proj.layoutParams
        if (lp.height != desiredH) {
            lp.height = desiredH
            proj.layoutParams = lp
        }
        // Scale typography and controls proportionally to rootW (1568px = 1.0x for 300px top bar)
        if (showAmbient) {
            val s = (rootW / 1568f).coerceIn(0.45f, 1.5f)
            fun px(v: Float): Int = (v * s).toInt().coerceAtLeast(1)

            musicSource?.setTextSize(android.util.TypedValue.COMPLEX_UNIT_PX, 22f * s)
            musicTitle?.setTextSize(android.util.TypedValue.COMPLEX_UNIT_PX, 52f * s)
            musicArtist?.setTextSize(android.util.TypedValue.COMPLEX_UNIT_PX, 30f * s)

            envWeatherIcon?.setTextSize(android.util.TypedValue.COMPLEX_UNIT_PX, 48f * s)
            envWeatherTemp?.setTextSize(android.util.TypedValue.COMPLEX_UNIT_PX, 56f * s)
            envWeatherDesc?.setTextSize(android.util.TypedValue.COMPLEX_UNIT_PX, 30f * s)
            envHeading?.setTextSize(android.util.TypedValue.COMPLEX_UNIT_PX, 30f * s)
            envGeo?.setTextSize(android.util.TypedValue.COMPLEX_UNIT_PX, 26f * s)
            envCompass?.let { c ->
                val clp = c.layoutParams
                val targetSize = px(72f)
                if (clp.width != targetSize || clp.height != targetSize) {
                    clp.width = targetSize
                    clp.height = targetSize
                    c.layoutParams = clp
                }
            }
            clockTime?.setTextSize(android.util.TypedValue.COMPLEX_UNIT_PX, 64f * s)
            clockSub?.setTextSize(android.util.TypedValue.COMPLEX_UNIT_PX, 28f * s)
            dateSolar?.setTextSize(android.util.TypedValue.COMPLEX_UNIT_PX, 40f * s)
            dateLunar?.setTextSize(android.util.TypedValue.COMPLEX_UNIT_PX, 28f * s)
            pureClockTime?.setTextSize(android.util.TypedValue.COMPLEX_UNIT_PX, 104f * s)
            pureClockDate?.setTextSize(android.util.TypedValue.COMPLEX_UNIT_PX, 44f * s)
            pureClockSub?.setTextSize(android.util.TypedValue.COMPLEX_UNIT_PX, 26f * s)
            btnToggleCards?.setTextSize(android.util.TypedValue.COMPLEX_UNIT_PX, 20f * s)

            pureClockSep?.let { sep ->
                val slp = sep.layoutParams
                val targetH = px(104f)
                if (slp.height != targetH) {
                    slp.height = targetH
                    sep.layoutParams = slp
                }
            }

            fun resizeBtn(btn: ImageButton?, sizePx: Int, padPx: Int) {
                btn ?: return
                val blp = btn.layoutParams
                if (blp.width != sizePx || blp.height != sizePx) {
                    blp.width = sizePx
                    blp.height = sizePx
                    btn.layoutParams = blp
                }
                btn.setPadding(padPx, padPx, padPx, padPx)
            }
            resizeBtn(btnPrev, px(78f), px(20f))
            resizeBtn(btnPlayPause, px(88f), px(22f))
            resizeBtn(btnNext, px(78f), px(20f))

        }
    }

    private fun dpToPx(dp: Float): Float = dp * resources.displayMetrics.density

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        ambientLocked = false
        bridge.sdkDisplayHost.configurationChanged()
        applySystemUiMode()
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
    }

    override fun onStart() {
        super.onStart()
        AppLog.i("ICCOA projection onStart")
        isForeground = true
        lastWindowWidth = 0
        rootView?.let { updateWindow(it) }
        preferences.registerOnSharedPreferenceChangeListener(modeListener)
        updateRenderer()
        if (!isNightReceiverRegistered) {
            androidx.core.content.ContextCompat.registerReceiver(
                this,
                nightModeReceiver,
                android.content.IntentFilter(com.andrerinas.openheadunit.aap.AapService.ACTION_NIGHT_MODE_CHANGED),
                androidx.core.content.ContextCompat.RECEIVER_NOT_EXPORTED,
            )
            isNightReceiverRegistered = true
        }
        uiHandler.removeCallbacks(ticker)
        uiHandler.post(ticker)
    }

    override fun onStop() {
        bridge.sdkDisplayHost.activityStopped(this)
        preferences.unregisterOnSharedPreferenceChangeListener(modeListener)
        AppLog.i("ICCOA projection onStop")
        isForeground = false
        if (isNightReceiverRegistered) {
            try { unregisterReceiver(nightModeReceiver) } catch (_: Throwable) {}
            isNightReceiverRegistered = false
        }
        uiHandler.removeCallbacks(ticker)
        super.onStop()
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        bridge.sdkDisplayHost.activityFocusChanged(this, hasFocus)
        applySystemUiMode()
    }

    private var carGpsListener: android.location.LocationListener? = null

    private fun startCarGpsForwarding() {
        if (carGpsListener != null) return
        try {
            val lm = getSystemService(Context.LOCATION_SERVICE) as? android.location.LocationManager ?: return
            val bridge = App.provide(this).icocaBridge
            val listener = android.location.LocationListener { loc ->
                bridge.sendGpsLocation(loc)
                updateEnvGeo(loc)
            }
            carGpsListener = listener
            if (lm.isProviderEnabled(android.location.LocationManager.GPS_PROVIDER)) {
                lm.requestLocationUpdates(android.location.LocationManager.GPS_PROVIDER, 1000L, 1f, listener)
            }
            lm.getLastKnownLocation(android.location.LocationManager.GPS_PROVIDER)?.let {
                bridge.sendGpsLocation(it)
                updateEnvGeo(it)
            }
            AppLog.i("ICCOA: car GPS forwarding started (1Hz -> phone)")
        } catch (t: Throwable) {
            AppLog.w("ICCOA: car GPS forwarding unavailable: ${t.message}")
        }
    }

    private fun stopCarGpsForwarding() {
        val l = carGpsListener ?: return
        carGpsListener = null
        try {
            val lm = getSystemService(Context.LOCATION_SERVICE) as? android.location.LocationManager
            lm?.removeUpdates(l)
        } catch (_: Throwable) {
        }
    }

    private var lastEnvWeatherFetchMs: Long = 0L

    private fun updateEnvGeo(loc: android.location.Location) {
        val dirs = arrayOf("正北", "东北", "正东", "东南", "正南", "西南", "正西", "西北")
        if (loc.hasBearing()) {
            val deg = ((Math.round(loc.bearing) % 360) + 360) % 360
            val dir = dirs[((Math.round(loc.bearing / 45f) % 8) + 8) % 8]
            envCompass?.setBearing(loc.bearing)
            envHeading?.text = String.format(Locale.US, "%s · %03d°", dir, deg)
        } else {
            envHeading?.text = "定位中"
        }
        val alt = if (loc.hasAltitude()) "${Math.round(loc.altitude)} m" else "-- m"
        envGeo?.text = "● ▲ $alt"
    }

    private fun refreshEnvWeatherIfNeeded() {
        val prefs = getSharedPreferences("icoca_ui", MODE_PRIVATE)
        val cachedTemp = prefs.getString("weather_temp", null)
        val cachedDesc = prefs.getString("weather_desc", null)
        val cachedIcon = prefs.getString("weather_icon", null)
        if (cachedTemp != null && cachedDesc != null && cachedIcon != null) {
            envWeatherTemp?.text = cachedTemp
            envWeatherDesc?.text = cachedDesc
            envWeatherIcon?.text = cachedIcon
        }
        val now = System.currentTimeMillis()
        if (now - lastEnvWeatherFetchMs < 15 * 60 * 1000L) return
        lastEnvWeatherFetchMs = now

        lifecycleScope.launch(Dispatchers.IO) {
            try {
                var lat = 29.5630
                var lon = 106.5516
                try {
                    val lm = getSystemService(Context.LOCATION_SERVICE) as? android.location.LocationManager
                    val loc = lm?.getLastKnownLocation(android.location.LocationManager.GPS_PROVIDER)
                        ?: lm?.getLastKnownLocation(android.location.LocationManager.NETWORK_PROVIDER)
                    if (loc != null) {
                        lat = loc.latitude
                        lon = loc.longitude
                    }
                } catch (_: Throwable) {
                }
                val url = java.net.URL(
                    String.format(
                        Locale.US,
                        "https://api.open-meteo.com/v1/forecast?latitude=%.4f&longitude=%.4f&current=temperature_2m,weather_code&timezone=auto",
                        lat,
                        lon,
                    ),
                )
                val conn = (url.openConnection() as java.net.HttpURLConnection).apply {
                    connectTimeout = 5000
                    readTimeout = 5000
                }
                val body = conn.inputStream.bufferedReader().use { it.readText() }
                val cur = org.json.JSONObject(body).optJSONObject("current") ?: return@launch
                val tempText = "${Math.round(cur.optDouble("temperature_2m", 20.0)).toInt()}°"
                val (icon, desc) = when (cur.optInt("weather_code", 0)) {
                    0 -> "☀" to "晴"
                    1, 2 -> "⛅" to "多云"
                    3 -> "☁" to "阴"
                    45, 48 -> "🌫" to "雾"
                    51, 53, 55, 56, 57 -> "🌦" to "毛毛雨"
                    61, 63, 65, 66, 67, 80, 81, 82 -> "🌧" to "小雨"
                    71, 73, 75, 77, 85, 86 -> "❄" to "雪"
                    95, 96, 99 -> "⛈" to "雷阵雨"
                    else -> "⛅" to "多云"
                }
                prefs.edit()
                    .putString("weather_temp", tempText)
                    .putString("weather_desc", desc)
                    .putString("weather_icon", icon)
                    .apply()
                withContext(Dispatchers.Main) {
                    envWeatherIcon?.text = icon
                    envWeatherTemp?.text = tempText
                    envWeatherDesc?.text = desc
                }
            } catch (_: Throwable) {
            }
        }
    }

    override fun dispatchKeyEvent(event: android.view.KeyEvent): Boolean {
        if (event.keyCode == android.view.KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE) {
            if (event.action == android.view.KeyEvent.ACTION_DOWN) {
                AppLog.i("ICCOA projection: steering PLAY_PAUSE -> toggle")
                btnPlayPause?.performClick()
            }
            return true
        }
        val ucarKey = when (event.keyCode) {
            android.view.KeyEvent.KEYCODE_MEDIA_NEXT -> UCarCommon.KeyCodeType.KEY_CODE_MEDIA_NEXT
            android.view.KeyEvent.KEYCODE_MEDIA_PREVIOUS -> UCarCommon.KeyCodeType.KEY_CODE_MEDIA_PREVIOUS
            android.view.KeyEvent.KEYCODE_MEDIA_PLAY -> UCarCommon.KeyCodeType.KEY_CODE_MEDIA_PLAY
            android.view.KeyEvent.KEYCODE_MEDIA_PAUSE -> UCarCommon.KeyCodeType.KEY_CODE_MEDIA_PAUSE
            else -> null
        }
        if (ucarKey != null) {
            if (event.action == android.view.KeyEvent.ACTION_DOWN) {
                AppLog.i("ICCOA projection: steering keyCode=${event.keyCode} -> $ucarKey")
                App.provide(this).icocaBridge.sendMediaKey(ucarKey)
            }
            return true
        }
        return super.dispatchKeyEvent(event)
    }

    override fun onResume() {
        super.onResume()
        bridge.sdkDisplayHost.activityResumed(this)
        fusionPanel?.onHostResume()
        applySystemUiMode()
        if (bridge.sdkDisplayHost.overlayBackdropVisible()) {
            ambientDrawable.pauseDrift()
        } else {
            ambientDrawable.startDrift()
        }
        musicParticleWave?.startAnimation()
        envParticleWave?.startAnimation()
        clockParticleWave?.startAnimation()
        navParticleWave?.startAnimation()
        startCarGpsForwarding()
        if (settings.showTopCards || bridge.sdkDisplayHost.overlayBackdropVisible()) {
            refreshEnvWeatherIfNeeded()
        }
    }

    override fun onPause() {
        bridge.sdkDisplayHost.activityPaused(this)
        super.onPause()
        ambientDrawable.pauseDrift()
        musicParticleWave?.stopAnimation()
        envParticleWave?.stopAnimation()
        clockParticleWave?.stopAnimation()
        navParticleWave?.stopAnimation()
        stopCarGpsForwarding()
    }

    override fun onDestroy() {
        bridge.sdkDisplayHost.detachActivity(this)
        renderer = null
        ambientDrawable.release()
        uiHandler.removeCallbacks(ticker)
        super.onDestroy()
    }

    private var lastWindowWidth = 0
    private var lastWindowHeight = 0

    private fun updateWindow(root: View) {
        val w = root.width - root.paddingLeft - root.paddingRight
        val h = root.height - root.paddingTop - root.paddingBottom
        if (w <= 0 || h <= 0) return
        if (w != lastWindowWidth || h != lastWindowHeight) {
            lastWindowWidth = w
            lastWindowHeight = h
            updateSplitLayout(w, h)
            AppLog.i("ICCOA window ${root.width}x${root.height} usable ${w}x$h cards=${ProjectionLayout.showCards(w,h, settings.showTopCards)}")
        }
        restoreProjectionFullscreen()
    }

    private fun applySystemUiMode() {
        val root = rootView ?: return
        com.andrerinas.openheadunit.utils.SystemUI.apply(
            window = window,
            root = root,
            mode = settings.fullscreenMode,
            overlaySystemBars = true,
        ) {
            updateWindow(root)
        }
        restoreProjectionFullscreen()
    }

    private fun restoreProjectionFullscreen() {
        val display = physicalDisplaySize()
        val decor = window.decorView
        val windowWidth = decor.width.takeIf { it > 0 } ?: rootView?.width ?: 0
        val windowHeight = decor.height.takeIf { it > 0 } ?: rootView?.height ?: 0
        if (!ProjectionWindowPolicy.needsFullscreenRestore(
                windowWidth,
                windowHeight,
                display.first,
                display.second,
            )
        ) {
            pinProjectionContent(display)
            return
        }
        window.addFlags(
            WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or
                WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
        )
        window.setLayout(display.first, display.second)
        window.attributes = window.attributes.apply {
            width = display.first
            height = display.second
            x = 0
            y = 0
            gravity = android.view.Gravity.TOP or android.view.Gravity.START
        }
        pinProjectionContent(display)
        AppLog.i(
            "ICCOA keep projection fullscreen window=${windowWidth}x$windowHeight " +
                "display=${display.first}x${display.second}",
        )
    }

    private fun pinProjectionContent(display: Pair<Int, Int>) {
        val root = rootView ?: return
        val loc = IntArray(2)
        window.decorView.getLocationOnScreen(loc)
        val frame = ProjectionWindowPolicy.pinnedFrame(
            containerScreenX = loc[0],
            containerScreenY = loc[1],
            containerWidth = window.decorView.width.takeIf { it > 0 } ?: root.width,
            containerHeight = window.decorView.height.takeIf { it > 0 } ?: root.height,
            displayWidth = display.first,
            displayHeight = display.second,
        )
        val lp = root.layoutParams
        if (frame.pinned) {
            if (lp.width != frame.width || lp.height != frame.height) {
                lp.width = frame.width
                lp.height = frame.height
                root.layoutParams = lp
            }
        } else if (lp.width != ViewGroup.LayoutParams.MATCH_PARENT ||
            lp.height != ViewGroup.LayoutParams.MATCH_PARENT
        ) {
            lp.width = ViewGroup.LayoutParams.MATCH_PARENT
            lp.height = ViewGroup.LayoutParams.MATCH_PARENT
            root.layoutParams = lp
        }
        root.translationX = frame.translationX.toFloat()
        root.translationY = frame.translationY.toFloat()
        (root.parent as? ViewGroup)?.clipChildren = false
        (window.decorView as? ViewGroup)?.clipChildren = false
        bridge.sdkDisplayHost.activityLayoutChanged(this)
    }

    private fun physicalDisplaySize(): Pair<Int, Int> {
        val metrics = android.util.DisplayMetrics()
        @Suppress("DEPRECATION")
        (display ?: windowManager.defaultDisplay).getRealMetrics(metrics)
        return metrics.widthPixels to metrics.heightPixels
    }

    companion object {
        private const val MODE_DUAL = 0
        private const val MODE_CLOCK = 1
        private const val MODE_HIDDEN = 2
        private const val NAV_ICON_BITMAP = "nav-icon-bitmap"
        private const val NAV_ICON_FALLBACK = "nav-icon-fallback"
        const val EXTRA_OPEN_FROM_WINDOW = "open_from_window"

        @Volatile
        var isForeground: Boolean = false
            private set

        fun intent(context: Context): Intent = Intent(context, IcocaProjectionActivity::class.java)
    }
}
