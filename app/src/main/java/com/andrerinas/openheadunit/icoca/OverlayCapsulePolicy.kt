package com.andrerinas.openheadunit.icoca

/**
 * Minimized capsule keeps the last floating-window center. Width is a quarter of the display,
 * then clamped so the capsule stays fully on screen.
 */
internal enum class OverlayCapsuleKind { APP, MUSIC, NAVIGATION }

internal data class OverlayCapsuleMusic(
    val appId: Int,
    val title: String?,
    val artist: String?,
    val hasCover: Boolean,
    val playing: Boolean,
    val destroyed: Boolean = false,
)

internal data class OverlayCapsuleNavigation(
    val appId: Int,
    val navigating: Boolean,
    val title1: String?,
    val title2: String?,
    val distance: String?,
    val distanceUnit: String?,
    val operation: String?,
    val where: String?,
)

internal data class OverlayCapsuleContent(
    val kind: OverlayCapsuleKind,
    val title: String,
    val subtitle: String?,
    val showMusicControls: Boolean,
    val playing: Boolean,
    val showSmallAppIcon: Boolean,
)

internal object OverlayCapsulePolicy {
    fun width(contentWidth: Int, minWidth: Int, maxWidth: Int): Int {
        val max = maxWidth.coerceAtLeast(minWidth)
        return contentWidth.coerceIn(minWidth, max)
    }

    fun maxWidth(screenWidth: Int, padding: Int): Int =
        (screenWidth - padding * 2).coerceAtLeast(1)

    fun content(
        currentApp: Int,
        appTitle: String,
        music: OverlayCapsuleMusic?,
        navigation: OverlayCapsuleNavigation?,
    ): OverlayCapsuleContent {
        if (music != null &&
            !music.destroyed &&
            music.appId == currentApp &&
            !music.title.isNullOrBlank() &&
            music.hasCover
        ) {
            return OverlayCapsuleContent(
                kind = OverlayCapsuleKind.MUSIC,
                title = music.title.trim(),
                subtitle = music.artist?.trim()?.takeIf { it.isNotEmpty() },
                showMusicControls = true,
                playing = music.playing,
                showSmallAppIcon = true,
            )
        }
        if (navigation != null && navigation.navigating && navigation.appId == currentApp) {
            return OverlayCapsuleContent(
                kind = OverlayCapsuleKind.NAVIGATION,
                title = navigationTitle(navigation),
                subtitle = navigationSubtitle(navigation),
                showMusicControls = false,
                playing = false,
                showSmallAppIcon = true,
            )
        }
        return OverlayCapsuleContent(
            kind = OverlayCapsuleKind.APP,
            title = appTitle,
            subtitle = null,
            showMusicControls = false,
            playing = false,
            showSmallAppIcon = false,
        )
    }

    private fun navigationTitle(navigation: OverlayCapsuleNavigation): String {
        navigation.title1?.trim()?.takeIf { it.isNotEmpty() }?.let { return it }
        val distance = navigation.distance?.trim().orEmpty()
        val unit = navigation.distanceUnit?.trim().orEmpty()
        return when {
            distance.isNotEmpty() && unit.isNotEmpty() -> "$distance $unit"
            distance.isNotEmpty() -> distance
            unit.isNotEmpty() -> unit
            else -> "导航中"
        }
    }

    private fun navigationSubtitle(navigation: OverlayCapsuleNavigation): String? {
        navigation.title2?.trim()?.takeIf { it.isNotEmpty() }?.let { return it }
        val operation = navigation.operation?.trim().orEmpty()
        val where = navigation.where?.trim().orEmpty()
        return listOf(operation, where).filter { it.isNotEmpty() }.joinToString(" ").ifBlank { null }
    }

    fun dockRight(windowX: Int, windowWidth: Int, screenWidth: Int): Boolean =
        windowX + windowWidth / 2 >= screenWidth / 2

    fun x(preferredX: Int, screenWidth: Int, capsuleWidth: Int, padding: Int): Int {
        val maxX = (screenWidth - capsuleWidth - padding).coerceAtLeast(padding)
        return preferredX.coerceIn(padding, maxX)
    }

    fun y(preferredY: Int, screenHeight: Int, capsuleHeight: Int, padding: Int): Int {
        val maxY = (screenHeight - capsuleHeight - padding).coerceAtLeast(padding)
        return preferredY.coerceIn(padding, maxY)
    }

    fun centerOnWindow(
        windowX: Int,
        windowY: Int,
        windowWidth: Int,
        windowHeight: Int,
        capsuleWidth: Int,
        capsuleHeight: Int,
        screenWidth: Int,
        screenHeight: Int,
        padding: Int,
    ): Pair<Int, Int> {
        val preferredX = windowX + (windowWidth - capsuleWidth) / 2
        val preferredY = windowY + (windowHeight - capsuleHeight) / 2
        return x(preferredX, screenWidth, capsuleWidth, padding) to
            y(preferredY, screenHeight, capsuleHeight, padding)
    }
}
