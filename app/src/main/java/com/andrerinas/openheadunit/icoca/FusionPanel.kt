package com.andrerinas.openheadunit.icoca

import android.app.Activity
import android.view.View
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import com.andrerinas.openheadunit.R
import android.view.ViewGroup
import android.widget.Toast
import androidx.viewpager.widget.PagerAdapter
import androidx.viewpager.widget.ViewPager
import com.miauto.app.FusionGrid
import com.miauto.app.PhoneApp
import com.miauto.app.rankApps
import com.miauto.app.FusionController
import com.miauto.app.FusionState
import com.miauto.app.ProjectionMode

/** Window mode reserves real space beside the Surface so the existing touch transform stays valid. */
internal class FusionPanel(activity: Activity, private val controller: FusionController) {
    private val host = activity.findViewById<FrameLayout>(R.id.projection_host)
    private val stage = activity.findViewById<FrameLayout>(R.id.projection_container)
    private val panel = activity.findViewById<View>(R.id.fusion_panel)
    private val pager = activity.findViewById<ViewPager>(R.id.fusion_pages)
    private val dots = activity.findViewById<TextView>(R.id.fusion_dots)
    private val prefs = activity.getSharedPreferences("fusion_desktop", 0)
    private val density = host.resources.displayMetrics.density
    private val tiles = mutableMapOf<Int, FusionShortcut>()
    private var grid = FusionGrid(1, 1)
    private var ordered = emptyList<PhoneApp>()
    private var pinned = emptyList<Int>()
    private var recent = emptyList<Int>()
    private val status = activity.findViewById<TextView>(R.id.fusion_status)
    private val refresh = activity.findViewById<View>(R.id.fusion_refresh)
    private val toggle = activity.findViewById<View>(R.id.fusion_toggle)
    private var last = FusionState()
    private var expanded = true

    init {
        pager.addOnLayoutChangeListener { _, left, top, right, bottom, _, _, _, _ ->
            val next = FusionGrid.fit(((right - left) / density).toInt(), ((bottom - top) / density).toInt())
            if (next != grid) {
                grid = next
                rebuild()
            }
        }
        pager.addOnPageChangeListener(object : ViewPager.SimpleOnPageChangeListener() {
            override fun onPageSelected(position: Int) = updateDots(position)
        })
        host.addOnLayoutChangeListener { _, _, _, _, _, _, _, _, _ -> layout() }
        toggle.setOnClickListener { expanded = true; layout() }
        FusionButtonDrag(host, toggle, prefs)
        activity.findViewById<View>(R.id.fusion_close).setOnClickListener { expanded = false; layout() }
        refresh.setOnClickListener { controller.refresh(last.epoch) }
    }

    private fun layout() {
        val open = last.enabled && expanded
        panel.visibility = if (open) View.VISIBLE else View.GONE
        toggle.visibility = if (last.enabled && !open) View.VISIBLE else View.GONE
        if (host.width <= 0) return
        val windowed = open && last.mode == ProjectionMode.WINDOW_APP
        val width = if (windowed) (host.width / 3).coerceIn((208*density).toInt(), (280*density).toInt())
            else host.width
        val panelWidth = width.coerceAtMost(host.width)
        if (panel.layoutParams.width != panelWidth) {
            panel.layoutParams = panel.layoutParams.apply { this.width = panelWidth }
        }
        val margin = if (windowed && host.width > panelWidth) panelWidth else 0
        val params = stage.layoutParams as FrameLayout.LayoutParams
        if (androidx.core.view.MarginLayoutParamsCompat.getMarginEnd(params) != margin) {
            androidx.core.view.MarginLayoutParamsCompat.setMarginEnd(params, margin)
            stage.layoutParams = params
        }
    }

    fun render(state: FusionState) {
        if (state.epoch != last.epoch) expanded = true
        if (state.active != last.active && state.active == null) expanded = true
        if (state.mode == ProjectionMode.FULL_APP && state.active != null &&
            (last.active != state.active || last.pending == state.active && state.pending == null)) expanded = false
        val previous = last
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
        layout()
        status.text = state.status
        status.visibility = if (state.apps.isNotEmpty() && state.status.startsWith("可用应用"))
            View.INVISIBLE else View.VISIBLE
        refresh.isEnabled = !state.loading && state.pending == null
        val next = rankApps(state.apps, pinned, recent)
        if (reset || ordered != next) {
            ordered = next
            rebuild(reset || state.active != previous.active)
        } else {
            val interactionChanged = previous.pending != state.pending ||
                previous.active != state.active || previous.loading != state.loading
            ordered.forEach { app ->
                if (interactionChanged || state.icons[app.id] !== previous.icons[app.id])
                    tiles[app.id]?.let { bind(it, app) }
            }
        }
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
        Toast.makeText(host.context, if (add) R.string.fusion_pinned else R.string.fusion_unpinned,
            Toast.LENGTH_SHORT).show()
        ordered = rankApps(last.apps, pinned, recent)
        rebuild(true)
    }

    private fun updateDots(position: Int) {
        val count = pager.adapter?.count ?: 0
        dots.text = when {
            count <= 1 -> ""
            count > 7 || pager.width < dp(240) -> "${position + 1} / $count"
            else -> (0 until count).joinToString("  ") { if (it == position) "●" else "○" }
        }
    }

    private fun dp(value: Int) = (value * density).toInt()

    private fun rebuild(first: Boolean = false) {
        val index = if (first) 0 else pager.currentItem
        tiles.clear()
        val pages = ordered.chunked(grid.capacity)
        pager.adapter = object : PagerAdapter() {
            override fun getCount() = pages.size
            override fun isViewFromObject(view: View, obj: Any) = view === obj
            override fun instantiateItem(container: ViewGroup, position: Int): Any {
                val page = LinearLayout(container.context).apply { orientation = LinearLayout.VERTICAL }
                val entries = pages[position]
                repeat(grid.rows) { row ->
                    val strip = LinearLayout(container.context)
                    page.addView(strip, LinearLayout.LayoutParams(-1, 0, 1f))
                    repeat(grid.columns) { col ->
                        val app = entries.getOrNull(row * grid.columns + col)
                        val child = if (app == null) View(strip.context) else tile(app)
                        strip.addView(child, LinearLayout.LayoutParams(0, -1, 1f).apply {
                            setMargins(dp(3), dp(3), dp(3), dp(3))
                        })
                    }
                }
                container.addView(page)
                return page
            }
            override fun destroyItem(container: ViewGroup, position: Int, obj: Any) {
                pages[position].forEach { tiles.remove(it.id) }
                container.removeView(obj as View)
            }
        }
        pager.setCurrentItem(index.coerceAtMost(pages.lastIndex.coerceAtLeast(0)), false)
        updateDots(pager.currentItem)
    }

    private fun tile(app: PhoneApp) = FusionShortcut(host.context).apply {
        setOnClickListener {
            if (last.active == app.id) {
                expanded = false
                layout()
            } else controller.launchApp(last.epoch, app.id)
        }
        setOnLongClickListener { pin(app.id); true }
        tiles[app.id] = this
        bind(this, app)
    }

    private fun bind(tile: FusionShortcut, app: PhoneApp) = with(tile) {
        show(app, last.icons[app.id], app.id in pinned, last.active == app.id)
        isEnabled = last.canLaunch(last.epoch, app.id)
        alpha = if (isEnabled || last.pending == app.id) 1f else 0.55f
    }
}
