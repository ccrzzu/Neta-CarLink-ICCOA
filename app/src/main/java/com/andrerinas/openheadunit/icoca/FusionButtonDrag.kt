package com.andrerinas.openheadunit.icoca

import android.content.SharedPreferences
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import kotlin.math.abs

/** Fractions of the available travel keep the button reachable after resizing. */
internal class ButtonAxis(container: Int, button: Int, inset: Float) {
    private val travel = (container - button).coerceAtLeast(0).toFloat()
    private val edge = inset.coerceIn(0f, travel / 2)
    private val span = (travel - 2 * edge).coerceAtLeast(0f)
    fun limit(value: Float) = value.coerceIn(edge, travel - edge)
    fun restore(fraction: Float, initial: Float) =
        if (fraction in 0f..1f) edge + fraction * span else limit(initial)
    fun fraction(value: Float) = if (span > 0) (limit(value) - edge) / span else 0.5f
}

internal class FusionButtonDrag(
    private val host: View,
    private val button: View,
    private val prefs: SharedPreferences,
    handles: List<View> = listOf(button),
) {
    private val slop = ViewConfiguration.get(button.context).scaledTouchSlop
    private val inset = 8f * button.resources.displayMetrics.density
    private var startX = 0f
    private var startY = 0f
    private var originX = 0f
    private var originY = 0f
    private var dragging = false
    private var cancelled = false
    private var activeHandle: View? = null
    private fun horizontal() = ButtonAxis(host.width, button.width, inset)
    private fun vertical() = ButtonAxis(host.height, button.height, inset)

    private fun restore() {
        if (button.width == 0 || button.height == 0) return
        button.x = horizontal().restore(prefs.getFloat("toggle_x", -1f), button.left.toFloat())
        button.y = vertical().restore(prefs.getFloat("toggle_y", -1f), button.top.toFloat())
    }

    init {
        val reposition = View.OnLayoutChangeListener { _, _, _, _, _, _, _, _, _ ->
            if (!dragging) restore()
        }
        host.addOnLayoutChangeListener(reposition)
        button.addOnLayoutChangeListener(reposition)
        handles.forEach { handle ->
            handle.setOnTouchListener { view, event ->
                when (event.actionMasked) {
                    MotionEvent.ACTION_DOWN -> {
                        startX = event.rawX
                        startY = event.rawY
                        originX = button.x
                        originY = button.y
                        cancelled = false
                        dragging = false
                        activeHandle = view
                        view.isPressed = true
                        view.parent?.requestDisallowInterceptTouchEvent(true)
                    }
                    MotionEvent.ACTION_POINTER_DOWN, MotionEvent.ACTION_CANCEL -> {
                        cancelled = true
                        dragging = false
                        view.isPressed = false
                        activeHandle = null
                        restore()
                    }
                    MotionEvent.ACTION_MOVE, MotionEvent.ACTION_UP -> if (!cancelled) {
                        val dx = event.rawX - startX
                        val dy = event.rawY - startY
                        if (abs(dx) > slop || abs(dy) > slop) dragging = true
                        if (dragging) {
                            button.x = horizontal().limit(originX + dx)
                            button.y = vertical().limit(originY + dy)
                        }
                        if (event.actionMasked == MotionEvent.ACTION_UP) {
                            view.isPressed = false
                            if (dragging) {
                                prefs.edit().putFloat("toggle_x", horizontal().fraction(button.x))
                                    .putFloat("toggle_y", vertical().fraction(button.y)).apply()
                            } else activeHandle?.performClick()
                            dragging = false
                            activeHandle = null
                        }
                    }
                }
                true
            }
        }
    }
}
