package com.miauto.app

/** ICCOA 1.5 work-mode bits. The callback is already the intersection with the phone. */
enum class ProjectionMode(val label: String, val advertised: Int, val preferred: Int) {
    CLASSIC("经典投屏", 1, 1),
    PROBE("融合投屏能力检测", 13, 1),
    FULL("融合投屏（应用全屏）", 5, 4),
    WINDOW("融合投屏（应用窗口）", 13, 8);

    fun capability(common: Int): String = when {
        this == CLASSIC -> "经典模式未检测融合能力"
        common < 0 -> "等待协商"
        this == WINDOW && common and WINDOW_APP == 0 ->
            if (common and FULL_APP != 0) "有应用全屏，未协商出应用窗口" else "未协商出应用窗口"
        this == FULL && common and FULL_APP == 0 -> "未协商出应用全屏"
        common and (FULL_APP or WINDOW_APP) != 0 -> "有共同融合模式"
        else -> "未协商出融合模式"
    }

    fun choose(common: Int): Int = when {
        common and preferred != 0 -> preferred
        common and NORMAL != 0 -> NORMAL
        this == PROBE && common and FULL_APP != 0 -> FULL_APP
        this == PROBE && common and WINDOW_APP != 0 -> WINDOW_APP
        else -> 0
    }

    companion object {
        const val NORMAL = 1
        const val FULL_APP = 4
        const val WINDOW_APP = 8
        fun from(value: String?) = values().firstOrNull { it.name == value } ?: CLASSIC
        fun describe(bits: Int) = listOfNotNull(
            "经典投屏".takeIf { bits and NORMAL != 0 },
            "应用全屏".takeIf { bits and FULL_APP != 0 },
            "应用窗口".takeIf { bits and WINDOW_APP != 0 }
        ).joinToString(" / ").ifEmpty { "无可选投屏模式" }
    }
}

data class PhoneApp(val id: Int, val label: String)

data class FusionState(
    val epoch: Long = -1,
    val mode: Int = 0,
    val apps: List<PhoneApp> = emptyList(),
    val profile: String = "",
    val icons: Map<Int, android.graphics.Bitmap> = emptyMap(),
    val loading: Boolean = false,
    val pending: Int? = null,
    val active: Int? = null,
    val status: String = "",
) {
    val enabled get() = mode == ProjectionMode.FULL_APP || mode == ProjectionMode.WINDOW_APP
    val waitingForApp get() = enabled && active == null
    fun launchFailed(id: Int, sent: Boolean): FusionState {
        if (pending != id) return this
        return copy(pending = null, status =
            if (sent) "手机未确认启动，请检查手机或重试" else "启动请求失败，请重试")
    }

    fun canLaunch(session: Long, id: Int) = enabled && session == epoch && pending == null &&
        !loading && apps.any { it.id == id }

    fun updatedList(list: List<PhoneApp>?): FusionState {
        val entries = list.orEmpty().distinctBy { it.id }.sortedByDescending {
            it.label.contains("百度地图") || it.label.contains("Baidu Maps", true)
        }
        return copy(apps = entries, loading = false, status = when {
            list == null -> "应用列表请求失败，请重试"
            entries.isEmpty() -> "手机未提供可用应用"
            else -> "可用应用 ${entries.size} 个"
        })
    }

    fun callback(id: Int, visible: Boolean, state: String): FusionState {
        if (pending != null && pending != id) return this
        if (visible) return copy(active = id, pending = null, status = "手机已上报前台应用")
        if (id != active && id != pending) return this
        return copy(active = active?.takeUnless { it == id }, pending = pending?.takeUnless { it == id },
            status = "应用已离开前台（$state）")
    }
}
