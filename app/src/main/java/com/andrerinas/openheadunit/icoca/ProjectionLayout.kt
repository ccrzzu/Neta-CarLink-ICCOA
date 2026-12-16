package com.andrerinas.openheadunit.icoca

/** Use the same stage for initial negotiation and subsequent window changes. */
internal object ProjectionLayout {
    fun showCards(width: Int, height: Int) =
        height > width / 2 + 64 && height >= 320

    private fun aligned(px: Int) = (px / 16 * 16).coerceAtLeast(16)

    fun stageHeight(width: Int, height: Int): Int {
        if (!showCards(width, height)) return height
        val bar = (width * 300f / 1568f).toInt().coerceIn(180, 340)
        return aligned(height - bar)
    }

    fun videoSize(width: Int, height: Int): Pair<Int, Int>? {
        if (width < 16 || height < 16) return null
        val w = aligned(width)
        val h = aligned(stageHeight(width, height))
        val pixels = w.toDouble() * h
        if (pixels <= 1_450_000) return w to h
        val scale = kotlin.math.sqrt(1_400_000.0 / pixels)
        return aligned((w * scale).toInt()) to aligned((h * scale).toInt())
    }
}
