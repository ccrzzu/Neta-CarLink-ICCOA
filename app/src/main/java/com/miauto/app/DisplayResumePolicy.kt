package com.miauto.app

/**
 * Reverse camera and other car overlays background the projection page. The phone then
 * reports the fusion app as stopped. That stop is part of our own pause, so the pending
 * restore must survive until the surface is ready again.
 */
internal object DisplayResumePolicy {
    @JvmStatic
    fun keepPendingOnAppStop(
        backgrounded: Boolean,
        pending: Boolean,
        pendingAppId: Int,
        stoppedAppId: Int,
    ): Boolean = backgrounded && pending && pendingAppId >= 0 && pendingAppId == stoppedAppId

    @JvmStatic
    fun restoreWithStartApp(mode: Int): Boolean =
        mode == ProjectionMode.FULL_APP || mode == ProjectionMode.WINDOW_APP

    @JvmStatic
    fun restoreOnBlackFrame(allowAfterBackground: Boolean, reason: String): Boolean =
        reason != "black-frame" || allowAfterBackground

    /**
     * Keep the app currently shown in the foreground. The phone can deliver a stale
     * STOPPED/DESTROYED callback with show=true after the next app has already started;
     * that terminal callback must not replace the active app used for background recovery.
     */
    @JvmStatic
    fun currentAppAfter(currentAppId: Int, eventAppId: Int, active: Boolean): Int = when {
        active -> eventAppId
        currentAppId == eventAppId -> -1
        else -> currentAppId
    }

    /** Keep the last fusion app across a reverse-camera stop; skip virtual cast and mirror ids. */
    @JvmStatic
    fun rememberApp(appId: Int): Boolean =
        appId >= 0 &&
            appId != ProjectionMode.NORMAL_CAST_VIRTUAL_APP_ID &&
            appId != MIRROR_APP_ID &&
            appId != SIMPLE_LAUNCHER_APP_ID

    const val MIRROR_APP_ID = 10
    const val SIMPLE_LAUNCHER_APP_ID = 11
}
