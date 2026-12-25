package com.miauto.app

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class DisplayResumePolicyTest {
    @Test
    fun reverseStopKeepsTheArmedRestore() {
        assertTrue(
            DisplayResumePolicy.keepPendingOnAppStop(
                backgrounded = true,
                pending = true,
                pendingAppId = 495275221,
                stoppedAppId = 495275221,
            ),
        )
    }

    @Test
    fun foregroundStopStillCancelsRestore() {
        assertFalse(
            DisplayResumePolicy.keepPendingOnAppStop(
                backgrounded = false,
                pending = true,
                pendingAppId = 495275221,
                stoppedAppId = 495275221,
            ),
        )
    }

    @Test
    fun otherAppStopDoesNotKeepRestore() {
        assertFalse(
            DisplayResumePolicy.keepPendingOnAppStop(
                backgrounded = true,
                pending = true,
                pendingAppId = 495275221,
                stoppedAppId = 12,
            ),
        )
    }

    @Test
    fun fusionModesRelaunchWithStartApp() {
        assertTrue(DisplayResumePolicy.restoreWithStartApp(ProjectionMode.FULL_APP))
        assertTrue(DisplayResumePolicy.restoreWithStartApp(ProjectionMode.WINDOW_APP))
        assertFalse(DisplayResumePolicy.restoreWithStartApp(ProjectionMode.NORMAL))
        assertFalse(DisplayResumePolicy.restoreWithStartApp(ProjectionMode.MIRROR_BIT))
    }

    @Test
    fun blackFrameRelaunchOnlyAfterReverse() {
        assertFalse(DisplayResumePolicy.restoreOnBlackFrame(false, "black-frame"))
        assertTrue(DisplayResumePolicy.restoreOnBlackFrame(true, "black-frame"))
        assertTrue(DisplayResumePolicy.restoreOnBlackFrame(false, "surface-ready"))
    }

    @Test
    fun remembersFusionAppsOnly() {
        assertTrue(DisplayResumePolicy.rememberApp(495275221))
        assertFalse(DisplayResumePolicy.rememberApp(ProjectionMode.NORMAL_CAST_VIRTUAL_APP_ID))
        assertFalse(DisplayResumePolicy.rememberApp(DisplayResumePolicy.MIRROR_APP_ID))
        assertFalse(DisplayResumePolicy.rememberApp(DisplayResumePolicy.SIMPLE_LAUNCHER_APP_ID))
        assertFalse(DisplayResumePolicy.rememberApp(-1))
    }
}
