package com.miauto.app

internal data class FusionGrid(val columns: Int, val rows: Int) {
    val capacity get() = columns * rows
    companion object {
        fun fit(widthDp: Int, heightDp: Int) = FusionGrid(
            (widthDp / 120).coerceIn(1, 7), (heightDp / 112).coerceIn(1, 4)
        )
    }
}

private const val FULL_CELL_MIN_WIDTH_DP = 200
private const val FULL_CELL_MIN_HEIGHT_DP = 160

internal fun fusionColumns(mode: Int, landscape: Boolean, widthDp: Int = 0): Int = when {
    mode == ProjectionMode.WINDOW_APP -> 3
    widthDp > 0 -> (widthDp / FULL_CELL_MIN_WIDTH_DP).coerceIn(1, 8)
    landscape -> 8
    else -> 5
}

internal fun fusionRows(mode: Int, landscape: Boolean, heightDp: Int = 0): Int = when {
    mode == ProjectionMode.WINDOW_APP -> 4
    heightDp > 0 -> (heightDp / FULL_CELL_MIN_HEIGHT_DP).coerceIn(1, if (landscape) 5 else 7)
    landscape -> 5
    else -> 7
}

internal fun rankApps(apps: List<PhoneApp>, pinned: List<Int>, recent: List<Int>): List<PhoneApp> {
    val rank = (pinned + recent).distinct().withIndex().associate { it.value to it.index }
    return apps.sortedBy { rank[it.id] ?: Int.MAX_VALUE }
}
