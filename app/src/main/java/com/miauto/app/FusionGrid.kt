package com.miauto.app

internal data class FusionGrid(val columns: Int, val rows: Int) {
    val capacity get() = columns * rows
    companion object {
        fun fit(widthDp: Int, heightDp: Int) = FusionGrid(
            (widthDp / 120).coerceIn(1, 7), (heightDp / 112).coerceIn(1, 4)
        )
    }
}

internal fun fusionColumns(mode: Int, landscape: Boolean): Int = when {
    mode == ProjectionMode.WINDOW_APP -> 3
    landscape -> 8
    else -> 5
}

internal fun fusionRows(mode: Int, landscape: Boolean): Int = when {
    mode == ProjectionMode.WINDOW_APP -> 6
    landscape -> 5
    else -> 7
}

internal fun rankApps(apps: List<PhoneApp>, pinned: List<Int>, recent: List<Int>): List<PhoneApp> {
    val rank = (pinned + recent).distinct().withIndex().associate { it.value to it.index }
    return apps.sortedBy { rank[it.id] ?: Int.MAX_VALUE }
}
