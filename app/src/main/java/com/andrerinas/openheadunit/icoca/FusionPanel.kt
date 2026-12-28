package com.andrerinas.openheadunit.icoca

import android.app.Activity
import android.content.Intent
import android.content.res.ColorStateList
import android.graphics.Color
import android.graphics.Rect
import android.graphics.drawable.GradientDrawable
import android.net.Uri
import android.provider.Settings as AndroidSettings
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.ImageButton
import android.widget.ImageView
import android.widget.TextView
import android.widget.Toast
import androidx.recyclerview.widget.GridLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.andrerinas.openheadunit.App
import com.andrerinas.openheadunit.R
import com.andrerinas.openheadunit.utils.AppPermissions
import com.andrerinas.openheadunit.utils.Settings
import com.miauto.app.FusionController
import com.miauto.app.fusionColumns
import com.miauto.app.fusionRows
import com.miauto.app.FusionState
import com.miauto.app.PhoneApp
import com.miauto.app.ProjectionMode
import com.miauto.app.rankApps
import kotlin.math.roundToInt

/**
 * Full-screen app-list page and translucent windowed sidebar ported from the reference APK.
 *
 * The APK uses horizontally paged fragments. Here the same header/grid style is a single
 * vertical RecyclerView, so the list always scrolls down instead of swiping left.
 */
internal class FusionPanel(
    private val activity: Activity,
    private val controller: FusionController,
    private val onFullscreenListVisibility: (Boolean) -> Unit = {},
) {
    private val host = activity.findViewById<FrameLayout>(R.id.projection_host)
    private val stage = activity.findViewById<FrameLayout>(R.id.projection_container)
    private val panel = activity.findViewById<View>(R.id.fusion_panel)
    private val header = activity.findViewById<View>(R.id.fusion_header)
    private val apps = activity.findViewById<RecyclerView>(R.id.fusion_apps)
    private val phoneIcon = activity.findViewById<ImageView>(R.id.fusion_phone_icon)
    private val heading = activity.findViewById<TextView>(R.id.fusion_heading)
    private val status = activity.findViewById<TextView>(R.id.fusion_status)
    private val refresh = activity.findViewById<ImageButton>(R.id.fusion_refresh)
    private val close = activity.findViewById<ImageButton>(R.id.fusion_close)
    private val dock = activity.findViewById<View>(R.id.fusion_dock)
    private val modeSwitch = activity.findViewById<ImageButton>(R.id.fusion_mode_switch)
    private val modeSwitchAlt = activity.findViewById<ImageButton>(R.id.fusion_mode_switch_alt)
    private val toggle = activity.findViewById<View>(R.id.fusion_toggle)
    private val prefs = activity.getSharedPreferences("fusion_desktop", 0)
    private var pendingModeReconnect: ProjectionMode? = null
    private val density = host.resources.displayMetrics.density
    private val layoutManager = GridLayoutManager(activity, 3)

    private var ordered = emptyList<PhoneApp>()
    private var pinned = emptyList<Int>()
    private var recent = emptyList<Int>()
    private var last = FusionState()
    private var expanded = true
    private var windowFullscreen = false
    private var cellHeight = (112 * density).toInt().coerceAtLeast(1)
    private var compactCells = false
    private var styledWindowed: Boolean? = null

    private val adapter = object : RecyclerView.Adapter<AppHolder>() {
        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): AppHolder {
            val shortcut = FusionShortcut(parent.context)
            return AppHolder(shortcut)
        }

        override fun onBindViewHolder(holder: AppHolder, position: Int) {
            val app = ordered[position]
            val shortcut = holder.shortcut
            shortcut.compact = compactCells
            shortcut.layoutParams = RecyclerView.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                cellHeight,
            )
            shortcut.show(
                app,
                last.icons[app.id],
                pinned = app.id in pinned,
                active = last.active == app.id,
            )
            shortcut.isEnabled = last.canLaunch(last.epoch, app.id)
            shortcut.alpha = if (shortcut.isEnabled || last.pending == app.id) 1f else 0.55f
            shortcut.setOnClickListener {
                // Match the reference APK: every icon tap sends startApp again, including
                // an already-active app, so switching back to a previous app never becomes a no-op.
                if (FusionListPolicy.closesOnLaunch(last.mode)) {
                    expanded = false
                    layout()
                }
                controller.launchApp(last.epoch, app.id)
            }
            shortcut.setOnLongClickListener {
                pin(app.id)
                true
            }
        }

        override fun getItemCount(): Int = ordered.size
    }

    init {
        apps.layoutManager = layoutManager
        apps.adapter = adapter
        apps.addOnLayoutChangeListener { _, _, _, _, _, _, _, _, _ -> updateGrid() }
        panel.addOnLayoutChangeListener { _, _, _, _, _, _, _, _, _ -> updateGrid() }
        host.addOnLayoutChangeListener { _, _, _, _, _, _, _, _, _ -> layout() }
        status.isSelected = true
        toggle.setOnClickListener {
            expanded = !expanded
            layout()
        }
        FusionButtonDrag(host, dock, prefs, listOf(dock, modeSwitch, modeSwitchAlt, toggle))
        modeSwitch.setOnClickListener { switchToDestination(0) }
        modeSwitchAlt.setOnClickListener { switchToDestination(1) }
        close.setOnClickListener {
            expanded = false
            layout()
        }
        refresh.setOnClickListener { controller.refresh(last.epoch) }
    }

    fun onWindowFullscreen(fullscreen: Boolean) {
        if (windowFullscreen == fullscreen) return
        windowFullscreen = fullscreen
        if (FusionListPolicy.hideOnWindowFullscreen(last.mode, fullscreen)) {
            expanded = false
        } else if (FusionListPolicy.reopenOnWindowReturn(last.mode, fullscreen)) {
            expanded = true
        }
        layout()
    }

    fun onHostResume() {
        val target = pendingModeReconnect ?: return
        if (FusionModeSwitchPolicy.needsOverlayPermission(target) &&
            !AppPermissions.isOverlayGranted(activity)
        ) {
            return
        }
        pendingModeReconnect = null
        reconnectForMode()
    }

    private fun switchToDestination(index: Int) {
        val target = FusionModeSwitchPolicy.destinations(last.mode).getOrNull(index) ?: return
        Settings(activity).projectionMode = target
        if (FusionModeSwitchPolicy.needsOverlayPermission(target) &&
            !AppPermissions.isOverlayGranted(activity)
        ) {
            pendingModeReconnect = target
            Toast.makeText(activity, R.string.iccoa_overlay_needed_toast, Toast.LENGTH_LONG).show()
            openOverlayPermissionSettings()
            return
        }
        reconnectForMode()
    }

    private fun reconnectForMode() {
        modeSwitch.isEnabled = false
        modeSwitchAlt.isEnabled = false
        if (!App.provide(activity).icocaBridge.reconnectForModeChange()) {
            modeSwitch.isEnabled = true
            modeSwitchAlt.isEnabled = true
            return
        }
        Toast.makeText(activity, R.string.iccoa_mode_saved, Toast.LENGTH_LONG).show()
    }

    private fun openOverlayPermissionSettings() {
        val uri = Uri.parse("package:${activity.packageName}")
        try {
            activity.startActivity(Intent(AndroidSettings.ACTION_MANAGE_OVERLAY_PERMISSION, uri))
        } catch (_: Exception) {
            try {
                activity.startActivity(Intent(AndroidSettings.ACTION_MANAGE_OVERLAY_PERMISSION))
            } catch (_: Exception) {
                activity.startActivity(Intent(AndroidSettings.ACTION_APPLICATION_DETAILS_SETTINGS, uri))
            }
        }
    }

    private fun layout() {
        val open = last.enabled && expanded &&
            !FusionListPolicy.hideOnWindowFullscreen(last.mode, windowFullscreen)
        val windowed = open && last.mode == ProjectionMode.WINDOW_APP
        val showDock = FusionModeSwitchPolicy.showsDock(last.mode)
        val showToggle = FusionModeSwitchPolicy.showsAppToggle(last.mode)
        panel.visibility = if (open) View.VISIBLE else View.GONE
        dock.visibility = if (showDock) View.VISIBLE else View.GONE
        toggle.visibility = if (showToggle) View.VISIBLE else View.GONE
        val dockClearance = 0
        if (apps.paddingBottom != dockClearance) {
            apps.setPadding(apps.paddingLeft, apps.paddingTop, apps.paddingRight, dockClearance)
        }
        updateModeSwitch()
        stylePanel(windowed)
        val viewport = if (host.width > 0) visibleViewport() else null
        if (open && viewport != null) {
            val panelWidth = if (windowed) {
                FusionSidebarPolicy.panelWidth(viewport.width(), density).coerceAtLeast(1)
            } else {
                viewport.width().coerceAtLeast(1)
            }
            val sideMargin = if (windowed) FusionSidebarPolicy.panelMarginPx(density) else 0
            val verticalMargin = if (windowed) dp(20) else 0
            val panelHeight = if (windowed) {
                (viewport.height() - verticalMargin * 2).coerceAtLeast(1)
            } else {
                viewport.height().coerceAtLeast(1)
            }
            val leftMargin = viewport.left + sideMargin
            val topMargin = viewport.top + verticalMargin
            val lp = panel.layoutParams as FrameLayout.LayoutParams
            if (lp.width != panelWidth || lp.height != panelHeight ||
                lp.leftMargin != leftMargin || lp.topMargin != topMargin ||
                lp.rightMargin != 0 || lp.bottomMargin != 0 ||
                lp.gravity != (Gravity.TOP or Gravity.START)
            ) {
                lp.gravity = Gravity.TOP or Gravity.START
                lp.width = panelWidth
                lp.height = panelHeight
                lp.leftMargin = leftMargin
                lp.topMargin = topMargin
                lp.rightMargin = 0
                lp.bottomMargin = 0
                panel.layoutParams = lp
            }
        }
        layoutDock()
        // The projection stage always fills the host; the sidebar floats above it so an
        // expanded app never gets squeezed into the strip right of the app list.
        val stageParams = stage.layoutParams as FrameLayout.LayoutParams
        if (stageParams.marginStart != 0 || stageParams.marginEnd != 0) {
            stageParams.marginStart = 0
            stageParams.marginEnd = 0
            stage.layoutParams = stageParams
        }
        if (open) panel.postOnAnimation { updateGrid() }
        onFullscreenListVisibility(open && last.mode == ProjectionMode.FULL_APP)
    }

    private fun layoutDock() {
        val lp = dock.layoutParams as? FrameLayout.LayoutParams ?: return
        val gravity = Gravity.BOTTOM or Gravity.START
        val left = dp(16)
        val bottom = dp(80)
        if (lp.gravity != gravity || lp.leftMargin != left ||
            lp.topMargin != 0 || lp.bottomMargin != bottom
        ) {
            lp.gravity = gravity
            lp.leftMargin = left
            lp.topMargin = 0
            lp.bottomMargin = bottom
            dock.layoutParams = lp
        }
    }

    private fun visibleViewport(): Rect {
        val hostWidth = host.width.coerceAtLeast(1)
        val hostHeight = host.height.coerceAtLeast(1)
        val decor = activity.window?.decorView
        if (decor == null || decor.width <= 0 || decor.height <= 0) {
            return Rect(0, 0, hostWidth, hostHeight)
        }
        val decorLoc = IntArray(2)
        val hostLoc = IntArray(2)
        decor.getLocationOnScreen(decorLoc)
        host.getLocationOnScreen(hostLoc)
        val left = (decorLoc[0] - hostLoc[0]).coerceIn(0, hostWidth)
        val top = (decorLoc[1] - hostLoc[1]).coerceIn(0, hostHeight)
        val right = (decorLoc[0] + decor.width - hostLoc[0]).coerceIn(left, hostWidth)
        val bottom = (decorLoc[1] + decor.height - hostLoc[1]).coerceIn(top, hostHeight)
        return if (right > left && bottom > top) Rect(left, top, right, bottom)
        else Rect(0, 0, hostWidth, hostHeight)
    }

    private fun stylePanel(windowed: Boolean) {
        if (styledWindowed == windowed) {
            if (last.mode == ProjectionMode.WINDOW_APP ||
                last.mode == ProjectionMode.FULL_APP ||
                last.mode == ProjectionMode.MIRROR_BIT
            ) {
                host.setBackgroundColor(Color.TRANSPARENT)
                if (last.mode == ProjectionMode.FULL_APP || last.mode == ProjectionMode.MIRROR_BIT) {
                    stage.setBackgroundColor(Color.TRANSPARENT)
                }
            }
            return
        }
        styledWindowed = windowed
        // Let the Activity wallpaper show through both the window sidebar and fullscreen list.
        host.setBackgroundColor(Color.TRANSPARENT)
        panel.setBackgroundColor(Color.TRANSPARENT)
        if (!windowed) stage.setBackgroundColor(Color.TRANSPARENT)
        panel.clipToOutline = false
        styleCapsuleHeader(fullscreen = !windowed)
        if (windowed) {
            apps.background = GradientDrawable().apply {
                cornerRadius = dp(24).toFloat()
                setColor(Color.argb(224, 18, 21, 28))
                setStroke(dp(1), Color.argb(36, 255, 255, 255))
            }
            apps.clipToOutline = true
        } else {
            apps.background = null
            apps.clipToOutline = false
        }
    }

    private fun styleCapsuleHeader(fullscreen: Boolean) {
        val headerHeight = dp(if (fullscreen) 80 else 64)
        header.background = GradientDrawable(
            GradientDrawable.Orientation.TL_BR,
            intArrayOf(
                Color.argb(230, 42, 45, 52),
                Color.argb(214, 22, 24, 30),
            ),
        ).apply {
            cornerRadius = headerHeight / 2f
            setStroke(dp(1), Color.argb(42, 255, 255, 255))
        }
        header.clipToOutline = true
        header.elevation = dp(2).toFloat()
        (header.layoutParams as? android.widget.LinearLayout.LayoutParams)?.let {
            val side = if (fullscreen) dp(16) else 0
            it.marginStart = side
            it.marginEnd = side
            it.topMargin = if (fullscreen) dp(12) else 0
            it.bottomMargin = dp(if (fullscreen) 8 else 12)
            it.height = headerHeight
            header.layoutParams = it
        }
        header.setPadding(
            dp(if (fullscreen) 18 else 14),
            0,
            dp(if (fullscreen) 12 else 8),
            0,
        )
        resizeCapsuleView(phoneIcon, dp(if (fullscreen) 36 else 30))
        resizeCapsuleView(refresh, dp(if (fullscreen) 52 else 44))
        resizeCapsuleView(close, dp(if (fullscreen) 52 else 44))
        phoneIcon.background = phoneIcon.context.getDrawable(
            R.drawable.bg_fusion_phone_halo,
        )
        phoneIcon.setPadding(dp(2), dp(2), dp(2), dp(2))
        heading.setTextColor(Color.argb(246, 255, 255, 255))
        status.setTextColor(Color.argb(208, 226, 236, 250))
        heading.setTextSize(android.util.TypedValue.COMPLEX_UNIT_SP, if (fullscreen) 20f else 18f)
        status.setTextSize(android.util.TypedValue.COMPLEX_UNIT_SP, if (fullscreen) 14f else 13f)
        refresh.background = refresh.context.getDrawable(
            R.drawable.bg_fusion_capsule_action,
        )
        close.background = close.context.getDrawable(
            R.drawable.bg_fusion_capsule_action,
        )
        refresh.imageTintList = ColorStateList(
            arrayOf(
                intArrayOf(-android.R.attr.state_enabled),
                intArrayOf(),
            ),
            intArrayOf(
                Color.argb(92, 255, 255, 255),
                Color.argb(236, 255, 255, 255),
            ),
        )
        close.imageTintList = ColorStateList.valueOf(
            Color.argb(236, 255, 255, 255),
        )
    }

    private fun resizeCapsuleView(view: View, size: Int) {
        val lp = view.layoutParams
        if (lp.width == size && lp.height == size) return
        lp.width = size
        lp.height = size
        view.layoutParams = lp
    }

    private fun updateGrid() {
        val width = apps.width
        val height = apps.height
        if (width <= 0 || height <= 0) return
        val landscape = host.resources.configuration.screenWidthDp >=
            host.resources.configuration.screenHeightDp
        val windowed = last.mode == ProjectionMode.WINDOW_APP
        val widthDp = (width / density).roundToInt().coerceAtLeast(1)
        val heightDp = (height / density).roundToInt().coerceAtLeast(1)
        // The sidebar stays three compact columns. Full-screen keeps a fixed large icon and
        // derives its column/row count from the actually visible viewport, so half-screen
        // windows drop columns instead of clipping the right side.
        val columns = fusionColumns(last.mode, landscape, widthDp)
        val rows = fusionRows(last.mode, landscape, heightDp)
        val nextHeight = (height / rows).coerceAtLeast((96 * density).toInt())
        if (layoutManager.spanCount != columns || cellHeight != nextHeight ||
            compactCells != windowed
        ) {
            layoutManager.spanCount = columns
            cellHeight = nextHeight
            compactCells = windowed
            adapter.notifyDataSetChanged()
        }
    }

    fun render(state: FusionState) {
        val previous = last
        if (state.epoch != previous.epoch) expanded = true
        if (FusionListPolicy.reopenWhenIdle(state.mode)) {
            if (state.active != previous.active && state.active == null) expanded = true
            if (state.pending == null && previous.pending != null && state.active == null) {
                expanded = true
            }
        }
        if (FusionListPolicy.closesOnLaunch(state.mode) &&
            state.active != null &&
            (previous.active != state.active ||
                previous.pending == state.active && state.pending == null)
        ) {
            expanded = false
        }

        last = state
        val reset = state.epoch != previous.epoch || state.profile != previous.profile
        if (reset) {
            pinned = read("pins")
            recent = read("recent")
        }
        if (state.active != null && state.active != previous.active) {
            recent = (listOf(state.active) + recent).distinct().take(12)
            save("recent", recent)
        }

        heading.text = state.phoneName.ifBlank { "手机应用" }
        phoneIcon.imageTintList = null
        phoneIcon.setImageResource(R.drawable.ucar)

        layout()
        status.text = state.status
        val showStatus = state.status.isNotBlank() &&
            !(state.apps.isNotEmpty() && state.status.startsWith("可用应用"))
        heading.visibility = if (showStatus) View.GONE else View.VISIBLE
        status.visibility = if (showStatus) View.VISIBLE else View.GONE
        if (showStatus && (!status.isSelected || state.status != previous.status)) {
            status.isSelected = false
            status.isSelected = true
        }
        refresh.isEnabled = !state.loading && state.pending == null
        val next = rankApps(state.apps, pinned, recent)
        when {
            reset || ordered != next -> {
                ordered = next
                adapter.notifyDataSetChanged()
            }
            previous.icons != state.icons || previous.pending != state.pending ||
                previous.active != state.active || previous.loading != state.loading -> {
                if (ordered.isNotEmpty()) adapter.notifyItemRangeChanged(0, ordered.size)
            }
        }
        panel.postOnAnimation { updateGrid() }
    }

    private fun read(key: String) = prefs.getString("$key.${last.profile}", null)
        .orEmpty().split(',').mapNotNull { it.toIntOrNull() }

    private fun save(key: String, values: List<Int>) {
        prefs.edit().putString("$key.${last.profile}", values.joinToString(",")).apply()
    }

    private fun updateModeSwitch() {
        val destinations = FusionModeSwitchPolicy.destinations(last.mode)
        bindModeSwitch(modeSwitch, destinations.getOrNull(0))
        bindModeSwitch(modeSwitchAlt, destinations.getOrNull(1))
    }

    private fun bindModeSwitch(button: ImageButton, target: ProjectionMode?) {
        button.isEnabled = target != null
        button.visibility = if (target != null) View.VISIBLE else View.GONE
        when (target) {
            ProjectionMode.WINDOW -> {
                button.setImageResource(R.drawable.ic_fusion_to_window)
                button.contentDescription = activity.getString(R.string.fusion_window_switch)
            }
            ProjectionMode.MIRROR -> {
                button.setImageResource(R.drawable.ic_fusion_to_mirror)
                button.contentDescription = activity.getString(R.string.fusion_mirror_switch)
            }
            else -> {
                button.setImageResource(R.drawable.ic_fusion_to_fullscreen)
                button.contentDescription = activity.getString(R.string.fusion_fullscreen_switch)
            }
        }
        button.imageTintList = ColorStateList.valueOf(Color.argb(242, 255, 255, 255))
    }

    private fun dp(value: Int): Int = (value * density).roundToInt()

    private fun pin(id: Int) {
        val add = id !in pinned
        pinned = if (add) listOf(id) + pinned else pinned - id
        save("pins", pinned)
        Toast.makeText(
            host.context,
            if (add) R.string.fusion_pinned else R.string.fusion_unpinned,
            Toast.LENGTH_SHORT,
        ).show()
        ordered = rankApps(last.apps, pinned, recent)
        adapter.notifyDataSetChanged()
    }

    private class AppHolder(val shortcut: FusionShortcut) : RecyclerView.ViewHolder(shortcut)
}
