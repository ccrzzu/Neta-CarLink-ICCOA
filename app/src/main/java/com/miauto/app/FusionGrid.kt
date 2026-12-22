package com.miauto.app

internal data class FusionGrid(val columns: Int, val rows: Int) {
    val capacity get() = columns * rows
    companion object {
        fun fit(widthDp: Int, heightDp: Int) = FusionGrid(
            (widthDp / 120).coerceIn(1, 7), (heightDp / 112).coerceIn(1, 4)
        )
    }
}

internal fun rankApps(apps: List<PhoneApp>, pinned: List<Int>, recent: List<Int>): List<PhoneApp> {
    val rank = (pinned + recent).distinct().withIndex().associate { it.value to it.index }
    return apps.sortedBy { rank[it.id] ?: Int.MAX_VALUE }
}
