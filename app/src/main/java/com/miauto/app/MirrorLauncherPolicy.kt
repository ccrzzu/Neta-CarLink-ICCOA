package com.miauto.app

/**
 * Mirror and simple-launcher are sibling fusion-window casts. The HU stays on
 * MIRROR_WINDOW_CAST and switches by starting virtual app 10 or 11, matching the
 * reference overlay dropdown.
 */
object MirrorLauncherPolicy {
    const val MIRROR_APP_ID = 10
    const val SIMPLE_LAUNCHER_APP_ID = 11

    @JvmStatic
    fun isLauncherApp(appId: Int): Boolean =
        appId == MIRROR_APP_ID || appId == SIMPLE_LAUNCHER_APP_ID

    @JvmStatic
    fun canSwitch(chosenMode: Int, commonModes: Int): Boolean =
        chosenMode == ProjectionMode.MIRROR_BIT &&
            commonModes >= 0 &&
            commonModes and ProjectionMode.SIMPLE_LAUNCHER_BIT != 0

    @JvmStatic
    fun virtualAppId(simpleLauncher: Boolean): Int =
        if (simpleLauncher) SIMPLE_LAUNCHER_APP_ID else MIRROR_APP_ID

    @JvmStatic
    fun label(simpleLauncher: Boolean): String =
        if (simpleLauncher) "极简" else "镜像"

    @JvmStatic
    fun probe(common: Int): String = when {
        common < 0 -> "等待协商"
        common and ProjectionMode.SIMPLE_LAUNCHER_BIT != 0 -> "已协商出"
        else -> "未协商出"
    }
}
