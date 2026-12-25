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
import com.miauto.app.PhoneApp
import kotlin.math.roundToInt

/** Large app icon and caption on the fusion app-list page. */
internal class FusionShortcut(context: Context) : LinearLayout(context) {
    private fun dp(value: Int) = (value * resources.displayMetrics.density).roundToInt()

    var compact: Boolean = false
        set(value) {
            if (field == value) return
            field = value
            background = shortcutBackground()
            requestLayout()
        }

    private val artwork = FrameLayout(context)
    private val icon = ImageView(context)
    private val initial = TextView(context)
    private val pin = TextView(context)
    private val caption = TextView(context)

    init {
        orientation = VERTICAL
        gravity = Gravity.CENTER
        isFocusable = true
        isClickable = true
        background = shortcutBackground()

        icon.scaleType = ImageView.ScaleType.FIT_CENTER
        icon.outlineProvider = object : ViewOutlineProvider() {
            override fun getOutline(view: View, outline: Outline) {
                outline.setRoundRect(0, 0, view.width, view.height, view.width * 0.22f)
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
            setTextColor(0xffffd582.toInt())
            background = GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                setColor(0xff152235.toInt())
                setStroke(dp(1), 0xffd7b67a.toInt())
            }
        }
        artwork.addView(pin, FrameLayout.LayoutParams(dp(24), dp(24), Gravity.TOP or Gravity.END))
        addView(artwork, LayoutParams(dp(80), dp(80)))

        caption.apply {
            gravity = Gravity.CENTER
            textSize = 15f
            includeFontPadding = false
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
            setTextColor(0xffffffff.toInt())
        }
        addView(caption, LayoutParams(-1, -2))
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val width = MeasureSpec.getSize(widthMeasureSpec)
        val height = MeasureSpec.getSize(heightMeasureSpec)
        val captionHeight = caption.lineHeight.coerceAtLeast(dp(20))
        val availableHeight =
            (height - captionHeight - dp(if (compact) 6 else 12)).coerceAtLeast(dp(28))
        val availableWidth =
            (width - dp(if (compact) 12 else 16)).coerceAtLeast(dp(28))
        val fit = minOf(availableWidth, availableHeight)
        // Keep the window icons small; the narrower four-column sidebar tightens their spacing.
        val factor = if (compact) 0.58f else 0.72f
        val maxIcon = dp(if (compact) 40 else 92)
        val size = minOf((fit * factor).roundToInt(), maxIcon).coerceAtLeast(dp(24))
        artwork.layoutParams = (artwork.layoutParams as LayoutParams).apply {
            this.width = size
            this.height = size
        }
        (caption.layoutParams as LayoutParams).topMargin = dp(if (compact) 5 else 8)
        caption.textSize = if (compact) 12f else 15f
        initial.setTextSize(android.util.TypedValue.COMPLEX_UNIT_PX, size * 0.42f)
        val pinSize = (size * 0.22f).roundToInt().coerceIn(dp(20), dp(34))
        pin.layoutParams = FrameLayout.LayoutParams(pinSize, pinSize, Gravity.TOP or Gravity.END)
        super.onMeasure(widthMeasureSpec, heightMeasureSpec)
    }

    fun show(app: PhoneApp, bitmap: Bitmap?, pinned: Boolean, active: Boolean) {
        caption.text = app.label
        caption.setTextColor(
            when {
                active -> 0xff9dccff.toInt()
                else -> 0xffffffff.toInt()
            },
        )
        pin.visibility = if (pinned) VISIBLE else GONE
        contentDescription = if (pinned) "${app.label} · 已置顶" else app.label
        icon.setImageBitmap(bitmap)
        initial.visibility = if (bitmap == null) VISIBLE else GONE
        if (bitmap == null) {
            initial.text = String(Character.toChars(app.label.ifEmpty { "?" }.codePointAt(0)))
            val colors = intArrayOf(0xff3275a8.toInt(), 0xff287e7c.toInt(), 0xff705ca7.toInt(), 0xff995770.toInt())
            initial.background = GradientDrawable(
                GradientDrawable.Orientation.TL_BR,
                intArrayOf(colors[app.id and 3], 0xff253952.toInt()),
            ).apply {
                cornerRadius = dp(16).toFloat()
            }
        }
    }

    private fun shortcutBackground() = RippleDrawable(
        ColorStateList.valueOf(0x33ffffff),
        null,
        GradientDrawable().apply {
            cornerRadius = dp(14).toFloat()
            setColor(0x22ffffff)
        },
    )
}
