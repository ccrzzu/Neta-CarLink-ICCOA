package com.andrerinas.openheadunit.icoca

/** Use the same stage for initial negotiation and subsequent window changes. */
internal object ProjectionLayout {
    enum class Scale { AUTO, FIT, COVER, STRETCH }

    fun sdkBounds(w: Int, h: Int, content: Pair<Int, Int>?): Pair<Int, Int>? {
        if (w <= 0 || h <= 0) return null
        if (content == null || content.first <= 0 || content.second <= 0) return w to h
        val scale = minOf(w.toDouble() / content.first, h.toDouble() / content.second)
        return Math.round(content.first * scale).toInt().coerceIn(1, w) to
            Math.round(content.second * scale).toInt().coerceIn(1, h)
    }

    fun transform(w: Int, h: Int, videoW: Int, videoH: Int, mode: Scale): Pair<Float, Float> {
        val x = w.toFloat() / videoW
        val y = h.toFloat() / videoH
        val factor = when (mode) {
            Scale.AUTO, Scale.FIT -> minOf(x, y)
            Scale.COVER -> maxOf(x, y)
            Scale.STRETCH -> return 1f to 1f
        }
        return factor / x to factor / y
    }

    fun coordinate(position: Float, extent: Int, target: Int) =
        (position * target / extent).toInt().coerceIn(0, target - 1)

    fun showCards(width: Int, height: Int, enabled: Boolean = false) =
        // Reserve the cards only when the remaining stage can still show a 2:1 frame.
        enabled && width >= 800 && height - cardHeight(width) >= width / 2

    private fun cardHeight(width: Int) = (width * 300f / 1568f).toInt().coerceIn(180, 340)

    private fun aligned(px: Int) = (px / 16 * 16).coerceAtLeast(16)

    fun stageHeight(width: Int, height: Int, enabled: Boolean = false): Int {
        if (!showCards(width, height, enabled)) return height
        val bar = cardHeight(width)
        return aligned(height - bar)
    }

    fun videoSize(width: Int, height: Int, longLimit: Int = 0, shortLimit: Int = 0,
                  cards: Boolean = false, allowUpscale: Boolean = false): Pair<Int, Int>? {
        if (width < 16 || height < 16) return null
        val stage = stageHeight(width, height, cards)
        val limitScale = if (longLimit <= 0 || shortLimit <= 0) 1.0 else minOf(
            longLimit.toDouble() / maxOf(width, stage),
            shortLimit.toDouble() / minOf(width, stage),
        )
        val scale = if (allowUpscale) limitScale else minOf(1.0, limitScale)
        // AVC uses even dimensions. Keep native 1080 lines instead of cropping to 1072.
        fun even(px: Int) = ((px * scale + 1e-6).toInt() / 2 * 2).coerceAtLeast(16)
        return even(width) to even(stage)
    }
}
