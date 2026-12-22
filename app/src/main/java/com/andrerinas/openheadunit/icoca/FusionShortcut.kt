package com.andrerinas.openheadunit.icoca

import android.content.Context
import android.content.res.ColorStateList
import android.graphics.Bitmap
import android.graphics.Outline
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.RippleDrawable
import android.text.TextUtils
import android.view.Gravity
import android.view.View
import android.view.ViewOutlineProvider
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import com.andrerinas.openheadunit.R
import com.miauto.app.PhoneApp
import kotlin.math.roundToInt

/** The full cell stays tappable; only the icon and caption are visible at rest. */
internal class FusionShortcut(context: Context) : LinearLayout(context) {
    private fun dp(n: Int) = (n * resources.displayMetrics.density).roundToInt()
    private val artwork = FrameLayout(context)
    private val icon = ImageView(context)
    private val initial = TextView(context)
    private val pin = TextView(context)
    private val caption = TextView(context)

    init {
        orientation = VERTICAL
        gravity = Gravity.CENTER
        isFocusable = true
        val mask = GradientDrawable().apply {
            cornerRadius = dp(24).toFloat()
            setColor(0xffffffff.toInt())
        }
        background = RippleDrawable(ColorStateList.valueOf(0x338ccfff), null, mask)

        icon.scaleType = ImageView.ScaleType.FIT_CENTER
        icon.outlineProvider = object : ViewOutlineProvider() {
            override fun getOutline(view: View, outline: Outline) {
                outline.setRoundRect(0, 0, view.width, view.height, view.width * 0.23f)
            }
        }
        icon.clipToOutline = true
        artwork.addView(icon, FrameLayout.LayoutParams(-1, -1))
        initial.gravity = Gravity.CENTER
        initial.includeFontPadding = false
        initial.setTextColor(0xffffffff.toInt())
        artwork.addView(initial, FrameLayout.LayoutParams(-1, -1))
        pin.apply {
            text = "★"
            gravity = Gravity.CENTER
            includeFontPadding = false
            setTextSize(android.util.TypedValue.COMPLEX_UNIT_DIP, 12f)
            setTextColor(0xffffd582.toInt())
            background = GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                setColor(0xff112138.toInt())
                setStroke(dp(1), 0xffd7b67a.toInt())
            }
        }
        artwork.addView(pin, FrameLayout.LayoutParams(dp(20), dp(20), Gravity.TOP or Gravity.END))
        addView(artwork, LayoutParams(dp(60), dp(60)))

        caption.apply {
            gravity = Gravity.CENTER
            textSize = 15f
            includeFontPadding = false
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
            setShadowLayer(dp(3).toFloat(), 0f, 1f, 0x88000000.toInt())
        }
        addView(caption, LayoutParams(-1, -2))
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val w = MeasureSpec.getSize(widthMeasureSpec)
        val h = MeasureSpec.getSize(heightMeasureSpec)
        val gap = dp(if (h >= dp(130)) 12 else 9)
        val size = minOf(w - dp(18), h - caption.lineHeight - gap - dp(18), dp(76))
            .coerceAtLeast(dp(24))
        artwork.layoutParams.apply { width = size; height = size }
        (caption.layoutParams as LayoutParams).topMargin = gap
        val font = size * 0.44f
        if (initial.textSize != font) initial.setTextSize(android.util.TypedValue.COMPLEX_UNIT_PX, font)
        super.onMeasure(widthMeasureSpec, heightMeasureSpec)
    }

    fun show(app: PhoneApp, bitmap: Bitmap?, pinned: Boolean, active: Boolean) {
        caption.text = app.label
        caption.setTextColor(if (active) 0xff76e6d3.toInt() else 0xffedf5ff.toInt())
        pin.visibility = if (pinned) VISIBLE else GONE
        contentDescription = if (pinned) "${app.label} · ${context.getString(R.string.fusion_pinned)}" else app.label
        icon.setImageBitmap(bitmap)
        initial.visibility = if (bitmap == null) VISIBLE else GONE
        if (bitmap == null) {
            initial.text = String(Character.toChars(app.label.ifEmpty { "?" }.codePointAt(0)))
            val colors = intArrayOf(0xff3275a8.toInt(), 0xff287e7c.toInt(), 0xff705ca7.toInt(), 0xff995770.toInt())
            val accent = colors[app.id and 3]
            initial.background = GradientDrawable(GradientDrawable.Orientation.TL_BR,
                intArrayOf(accent, 0xff253952.toInt())).apply { cornerRadius = dp(15).toFloat() }
        }
    }
}
