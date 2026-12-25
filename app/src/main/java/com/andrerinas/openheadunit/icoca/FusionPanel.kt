package com.andrerinas.openheadunit.icoca

import android.app.Activity
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.TextView
import android.widget.Toast
import androidx.recyclerview.widget.GridLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.andrerinas.openheadunit.R
import com.miauto.app.FusionController
import com.miauto.app.fusionColumns
import com.miauto.app.fusionRows
import com.miauto.app.FusionState
import com.miauto.app.PhoneApp
import com.miauto.app.ProjectionMode
import com.miauto.app.rankApps

/**
 * White app-list page ported from the reference APK.
 *
 * The APK uses horizontally paged fragments. Here the same header/grid style is a single
 * vertical RecyclerView, so the list always scrolls down instead of swiping left.
 */
internal class FusionPanel(
    activity: Activity,
    private val controller: FusionController,
    private val onClassicCast: () -> Unit = {},
) {
    private val host = activity.findViewById<FrameLayout>(R.id.projection_host)
    private val stage = activity.findViewById<FrameLayout>(R.id.projection_container)
    private val panel = activity.findViewById<View>(R.id.fusion_panel)
    private val apps = activity.findViewById<RecyclerView>(R.id.fusion_apps)
    private val phoneIcon = activity.findViewById<ImageView>(R.id.fusion_phone_icon)
    private val heading = activity.findViewById<TextView>(R.id.fusion_heading)
    private val status = activity.findViewById<TextView>(R.id.fusion_status)
    private val refresh = activity.findViewById<View>(R.id.fusion_refresh)
    private val toggle = activity.findViewById<View>(R.id.fusion_toggle)
    private val prefs = activity.getSharedPreferences("fusion_desktop", 0)
    private val density = host.resources.displayMetrics.density
    private val layoutManager = GridLayoutManager(activity, 4)

    private var ordered = emptyList<PhoneApp>()
    private var pinned = emptyList<Int>()
    private var recent = emptyList<Int>()
    private var last = FusionState()
    private var expanded = true
    private var cellHeight = (112 * density).toInt().coerceAtLeast(1)
    private var compactCells = false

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
                if (ProjectionMode.needsClassicModeReconnect(last.mode, app.id)) {
                    onClassicCast()
                } else {
                    // Match the reference APK: every icon tap sends startApp again, including
                    // an already-active app, so switching back to a previous app never becomes a no-op.
                    controller.launchApp(last.epoch, app.id)
                }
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
        host.addOnLayoutChangeListener { _, _, _, _, _, _, _, _, _ -> layout() }
        toggle.setOnClickListener {
            expanded = true
            layout()
        }
        FusionButtonDrag(host, toggle, prefs)
        activity.findViewById<View>(R.id.fusion_close).setOnClickListener {
            expanded = false
            layout()
        }
        refresh.setOnClickListener { controller.refresh(last.epoch) }
    }

    private fun layout() {
        val open = last.enabled && expanded
        val windowed = open && last.mode == ProjectionMode.WINDOW_APP
        panel.visibility = if (open) View.VISIBLE else View.GONE
        toggle.visibility = if (last.enabled && !open) View.VISIBLE else View.GONE
        if (open && host.width > 0) {
            val panelWidth = if (windowed) (host.width / 3).coerceAtLeast(1) else host.width
            if (panel.layoutParams.width != panelWidth) {
                panel.layoutParams = panel.layoutParams.apply { width = panelWidth }
            }
        }
        val stageMargin = if (windowed) panel.layoutParams.width else 0
        val stageParams = stage.layoutParams as FrameLayout.LayoutParams
        if (stageParams.marginStart != stageMargin || stageParams.marginEnd != 0) {
            stageParams.marginStart = stageMargin
            stageParams.marginEnd = 0
            stage.layoutParams = stageParams
        }
        if (open) panel.post { updateGrid() }
    }

    private fun updateGrid() {
        val width = apps.width
        val height = apps.height
        if (width <= 0 || height <= 0) return
        val landscape = host.resources.configuration.screenWidthDp >=
            host.resources.configuration.screenHeightDp
        val windowed = last.mode == ProjectionMode.WINDOW_APP
        // Mode, not transient panel layout state, owns the grid shape. The window sidebar is
        // always three columns; full-screen uses eight landscape or five portrait columns.
        val columns = fusionColumns(last.mode, landscape)
        val rows = fusionRows(last.mode, landscape)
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
        if (state.active != previous.active && state.active == null) expanded = true
        if (state.active != null &&
            (previous.active != state.active || previous.pending == state.active && state.pending == null) &&
            (state.mode == ProjectionMode.FULL_APP || state.mode == ProjectionMode.WINDOW_APP)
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
        status.visibility =
            if (state.apps.isNotEmpty() && state.status.startsWith("可用应用")) View.GONE
            else View.VISIBLE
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
        panel.post { updateGrid() }
    }

    private fun read(key: String) = prefs.getString("$key.${last.profile}", null)
        .orEmpty().split(',').mapNotNull { it.toIntOrNull() }

    private fun save(key: String, values: List<Int>) {
        prefs.edit().putString("$key.${last.profile}", values.joinToString(",")).apply()
    }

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
