package com.miauto.app

import org.junit.Assert.*
import org.junit.Test

class ProjectionModeTest {
    @Test fun windowSizeTracksOnlyTheActiveWindow() {
        val state = FusionState(mode = ProjectionMode.WINDOW_APP, pending = 42)
        val shown = state.callback(42, true, "STARTED", "PORTRAIT_WINDOW", 1410, 2820)
        assertEquals(1410 to 2820, shown.windowSize)
        assertEquals(shown.windowSize, shown.callback(42, true, "RESUMED").windowSize)
        assertEquals(shown, shown.callback(7, false, "STOPPED"))
        assertNull(shown.callback(42, false, "STOPPED").windowSize)
        assertNull(shown.callback(42, true, "RESUMED", "LANDSCAPE_FULLSCREEN", 800, 480).windowSize)
        assertNull(state.copy(mode = ProjectionMode.FULL_APP)
            .callback(42, true, "STARTED", "PORTRAIT_WINDOW", 1410, 2820).windowSize)
    }

    @Test fun mirrorRequiresPhoneBitAndDoesNotOpenFusionGrid() {
        val mirror = ProjectionMode.MIRROR
        assertEquals(256, mirror.choose(257))
        assertEquals(1, mirror.choose(13))
        assertEquals(0, mirror.choose(8))
        assertFalse(FusionState(mode = 256).enabled)
    }

    @Test fun manualExitAllowsModePreparationOnlyAfterQuietPhysicalRemoval() {
        val guard = LinkGuard()
        guard.paused = true
        assertFalse(guard.canPrepareMode(true, false, false, 5000))
        assertFalse(guard.canPrepareMode(true, true, true, 5000))
        assertFalse(guard.canPrepareMode(true, true, false, 2999))
        assertFalse(guard.canPrepareMode(false, true, false, 5000))
        assertTrue(guard.canPrepareMode(true, true, false, 3000))
        guard.negotiating = true
        assertFalse(guard.canPrepareMode(true, true, false, 5000))
    }

    @Test fun neverSelectUnsupportedOrUnadvertisedModes() {
        for (setting in ProjectionMode.values()) for (mask in 0..1023) {
            val selected = setting.choose(mask)
            assertTrue(selected in listOf(0, 1, 4, 8, 256))
            assertEquals(selected, selected and mask and setting.advertised)
            if (mask and setting.advertised and (setting.preferred or 1) != 0) assertNotEquals(0, selected)
        }
    }

    @Test fun allModesAdvertiseLocalCapabilitiesAndOldProbeDefaultsToClassic() {
        assertEquals(ProjectionMode.CLASSIC, ProjectionMode.from("PROBE"))
        assertEquals(ProjectionMode.CLASSIC, ProjectionMode.from("unknown"))
        assertEquals(ProjectionMode.CLASSIC, ProjectionMode.from(null))
        assertTrue(ProjectionMode.isNormalCastVirtualApp(12))
        assertFalse(ProjectionMode.isNormalCastVirtualApp(11))
        assertTrue(ProjectionMode.startsClassicInWindowSession(ProjectionMode.WINDOW_APP, 12))
        assertFalse(ProjectionMode.startsClassicInWindowSession(ProjectionMode.FULL_APP, 12))
        assertFalse(ProjectionMode.startsClassicInWindowSession(ProjectionMode.WINDOW_APP, 11))
        assertTrue(ProjectionMode.canReturnFromClassic(ProjectionMode.NORMAL, 13))
        assertFalse(ProjectionMode.canReturnFromClassic(ProjectionMode.NORMAL, 5))
        assertFalse(ProjectionMode.canReturnFromClassic(ProjectionMode.NORMAL, -1))
        assertFalse(ProjectionMode.useDefaultOrientation(ProjectionMode.WINDOW_APP, true))
        assertTrue(ProjectionMode.useDefaultOrientation(ProjectionMode.WINDOW_APP, false))
        assertTrue(ProjectionMode.useDefaultOrientation(ProjectionMode.WINDOW_APP, true, false))
        assertFalse(ProjectionMode.useDefaultOrientation(ProjectionMode.WINDOW_APP, false, false))
        assertTrue(ProjectionMode.useDefaultOrientation(ProjectionMode.FULL_APP, true))
        for (mode in ProjectionMode.values()) {
            assertEquals(845, mode.advertised)
            assertEquals(0, mode.choose(-1))
            assertEquals(0, mode.choose(ProjectionMode.MULTI_SCREEN_BIT))
            assertEquals(0, mode.choose(ProjectionMode.SIMPLE_LAUNCHER_BIT))
        }
        assertEquals(1, ProjectionMode.CLASSIC.choose(269))
        assertEquals(1, ProjectionMode.CLASSIC.choose(333))
        assertEquals(1, ProjectionMode.CLASSIC.choose(845))
        assertEquals("有共同融合模式", ProjectionMode.CLASSIC.capability(13))
        assertEquals(0, ProjectionMode.CLASSIC.choose(12))
        assertEquals("等待协商", ProjectionMode.multiScreenProbe(-1))
        assertEquals("未协商出", ProjectionMode.multiScreenProbe(269))
        assertEquals("已协商出", ProjectionMode.multiScreenProbe(333))
        assertEquals("手机镜像 / 经典投屏 / 应用全屏 / 应用小窗 / 多屏投屏", ProjectionMode.describe(333))
        assertEquals(
            "手机镜像 / 经典投屏 / 应用全屏 / 应用小窗 / 多屏投屏 / 极简投屏",
            ProjectionMode.describe(845),
        )
        assertEquals(256, ProjectionMode.MIRROR.choose(256 or 512))
        assertEquals(0, ProjectionMode.MIRROR.choose(512))
    }

    @Test fun specificModesPreferRequestedBitOrFallBackToClassic() {
        assertEquals(4, ProjectionMode.FULL.choose(13))
        assertEquals(8, ProjectionMode.WINDOW.choose(13))
        assertEquals(1, ProjectionMode.WINDOW.choose(5))
        assertEquals(1, ProjectionMode.FULL.choose(9))
        assertEquals(0, ProjectionMode.WINDOW.choose(4))
    }

    @Test fun onlyWindowAndMirrorNeedOverlayPermission() {
        assertFalse(ProjectionMode.needsOverlayPermission(ProjectionMode.CLASSIC))
        assertFalse(ProjectionMode.needsOverlayPermission(ProjectionMode.FULL))
        assertTrue(ProjectionMode.needsOverlayPermission(ProjectionMode.WINDOW))
        assertTrue(ProjectionMode.needsOverlayPermission(ProjectionMode.MIRROR))
    }

    @Test fun distinguishesFullscreenOnlyFromSuccessfulWindowNegotiation() {
        assertEquals("等待协商", ProjectionMode.WINDOW.capability(-1))
        assertEquals("未协商出应用小窗", ProjectionMode.WINDOW.capability(1))
        assertEquals("有应用全屏，未协商出应用小窗", ProjectionMode.WINDOW.capability(5))
        assertEquals("有共同融合模式", ProjectionMode.WINDOW.capability(13))
    }

    private val ready = FusionState(5, 8).updatedList(listOf(
        PhoneApp(11, "音乐"), PhoneApp(22, "百度地图"), PhoneApp(11, "重复")))

    @Test fun appIdsAreScopedToTheCurrentPhoneListAndEpoch() {
        assertEquals(listOf(22, 11), ready.apps.map { it.id })
        assertTrue(ready.canLaunch(5, 22))
        assertFalse(ready.canLaunch(4, 22))
        assertFalse(ready.canLaunch(5, 99))
        assertFalse(ready.copy(loading = true).canLaunch(5, 11))
        assertFalse(ready.copy(pending = 11).canLaunch(5, 22))
        assertFalse(ready.copy(mode = 1).canLaunch(5, 22))
        assertFalse(ready.updatedList(null).canLaunch(5, 22))
        assertFalse(ready.updatedList(emptyList()).canLaunch(5, 22))
    }

    @Test fun launchRequiresConfirmationAndStaleEventsCannotOverwriteNewSelection() {
        val waiting = ready.copy(pending = 22)
        assertTrue(waiting.waitingForApp)
        assertEquals(waiting, waiting.callback(11, true, "RESUMED"))
        val active = waiting.callback(22, true, "RESUMED")
        assertFalse(active.waitingForApp)
        assertNull(active.pending)
        assertEquals(22, active.active)
        assertEquals(active, active.launchFailed(22, true))
        assertEquals(active, active.callback(11, false, "STOPPED"))
        assertTrue(active.callback(22, false, "STOPPED").waitingForApp)
        assertFalse(FusionState().waitingForApp)
    }

    @Test fun failedOrUnconfirmedLaunchCanBeRetried() {
        for (sent in listOf(true, false)) {
            val result = ready.copy(pending = 22).launchFailed(22, sent)
            assertTrue(result.canLaunch(5, 22))
            assertNull(result.active)
            assertTrue(result.status.contains(if (sent) "未确认" else "失败"))
        }
    }
}
