package com.miauto.app

enum class ProjectionMode(val label: String, val preferred: Int) {
    CLASSIC("经典投屏", 1),
    FULL("融合投屏（应用全屏）", 4),
    WINDOW("融合投屏（应用小窗）", 8),
    MIRROR("手机镜像", 256);

    // Probe every local capability without changing the user's selection.
    // MULTI_SCREEN_BIT is advertised only so diagnostics can see whether the phone
    // returns it; choose() never selects that exclusive work mode.
    // SIMPLE_LAUNCHER_BIT is advertised so mirror mode can start virtual app 11.
    // choose() still prefers MIRROR_BIT; the overlay switches 10/11 at runtime.
    val advertised: Int get() =
        NORMAL or FULL_APP or WINDOW_APP or MIRROR_BIT or MULTI_SCREEN_BIT or SIMPLE_LAUNCHER_BIT

    fun capability(common: Int): String = when {
        common < 0 -> "等待协商"
        this == MIRROR -> if (common and MIRROR_BIT != 0) "已协商镜像能力" else "未协商出镜像"
        this == WINDOW && common and WINDOW_APP == 0 ->
            if (common and FULL_APP != 0) "有应用全屏，未协商出应用小窗" else "未协商出应用小窗"
        this == FULL && common and FULL_APP == 0 -> "未协商出应用全屏"
        common and (FULL_APP or WINDOW_APP) != 0 -> "有共同融合模式"
        else -> "未协商出融合模式"
    }

    fun choose(common: Int): Int = when {
        common < 0 -> 0
        common and preferred and advertised != 0 -> preferred
        common and NORMAL != 0 -> NORMAL
        else -> 0
    }

    companion object {
        const val MIRROR_BIT = 256
        const val NORMAL = 1
        const val FULL_APP = 4
        const val WINDOW_APP = 8
        const val MULTI_SCREEN_BIT = 64
        const val SIMPLE_LAUNCHER_BIT = 512
        const val NORMAL_CAST_VIRTUAL_APP_ID = 12
        const val MIRROR_VIRTUAL_APP_ID = 10
        const val SIMPLE_LAUNCHER_VIRTUAL_APP_ID = 11

        fun isNormalCastVirtualApp(id: Int) = id == NORMAL_CAST_VIRTUAL_APP_ID
        /** Window session can start virtual app 12 without renegotiating NORMAL_CAST. */
        fun startsClassicInWindowSession(mode: Int, appId: Int) =
            mode == WINDOW_APP && isNormalCastVirtualApp(appId)
        fun needsOverlayPermission(mode: ProjectionMode) =
            mode == WINDOW || mode == MIRROR
        fun canReturnFromClassic(mode: Int, commonModes: Int) =
            mode == NORMAL && commonModes >= 0 && (commonModes and WINDOW_APP) != 0
        /**
         * The 1.7 SDK combines this flag with its last video-source orientation before sending
         * the raw displayMode value to the phone. Compensate for that source orientation so
         * window mode emits a consistent window request after landscape apps too.
         */
        fun useDefaultOrientation(
            mode: Int,
            landscape: Boolean,
            sourcePortrait: Boolean = true,
        ): Boolean = mode != WINDOW_APP || ((!landscape) == sourcePortrait)

        fun from(value: String?) = values().firstOrNull { it.name == value } ?: CLASSIC
        fun describe(bits: Int) = listOfNotNull(
            "手机镜像".takeIf { bits and MIRROR_BIT != 0 },
            "经典投屏".takeIf { bits and NORMAL != 0 },
            "应用全屏".takeIf { bits and FULL_APP != 0 },
            "应用小窗".takeIf { bits and WINDOW_APP != 0 },
            "多屏投屏".takeIf { bits and MULTI_SCREEN_BIT != 0 },
            "极简投屏".takeIf { bits and SIMPLE_LAUNCHER_BIT != 0 }
        ).joinToString(" / ").ifEmpty { "无可选投屏模式" }

        fun multiScreenProbe(common: Int) = when {
            common < 0 -> "等待协商"
            common and MULTI_SCREEN_BIT != 0 -> "已协商出"
            else -> "未协商出"
        }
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
    val windowSize: Pair<Int, Int>? = null,
    val status: String = "",
    val phoneName: String = "",
    val phoneIcon: android.graphics.Bitmap? = null,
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

    fun callback(id: Int, visible: Boolean, state: String, display: String? = null,
                 width: Int = 0, height: Int = 0): FusionState {
        if (pending != null && pending != id) return this
        if (visible) {
            val size = when {
                mode != ProjectionMode.WINDOW_APP -> null
                display == "PORTRAIT_FULLSCREEN" || display == "LANDSCAPE_FULLSCREEN" -> null
                width > 0 && height > 0 && display in listOf("PORTRAIT_WINDOW", "LANDSCAPE_WINDOW") ->
                    width to height
                active == id -> windowSize
                else -> null
            }
            return copy(active = id, pending = null, windowSize = size, status = "手机已上报前台应用")
        }
        if (id != active && id != pending) return this
        return copy(windowSize = windowSize.takeUnless { active == id }, active = active?.takeUnless { it == id }, pending = pending?.takeUnless { it == id },
            status = "应用已离开前台（$state）")
    }
}
