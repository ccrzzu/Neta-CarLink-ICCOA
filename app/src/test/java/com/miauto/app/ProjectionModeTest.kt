package com.miauto.app

import org.junit.Assert.*
import org.junit.Test

class ProjectionModeTest {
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
        for (setting in ProjectionMode.values()) for (mask in 0..255) {
            val selected = setting.choose(mask)
            assertTrue(selected in listOf(0, 1, 4, 8))
            assertEquals(selected, selected and mask and setting.advertised)
            if (mask and (if (setting == ProjectionMode.PROBE) 13 else (setting.preferred or 1)) != 0) assertNotEquals(0, selected)
        }
    }

    @Test fun classicAndProbePreferNormalAndKeepBothFusionBitsVisibleInProbe() {
        assertEquals(ProjectionMode.CLASSIC, ProjectionMode.from("unknown"))
        assertEquals(ProjectionMode.CLASSIC, ProjectionMode.from(null))
        assertEquals(1, ProjectionMode.CLASSIC.advertised)
        assertEquals(13, ProjectionMode.PROBE.advertised)
        assertEquals(1, ProjectionMode.PROBE.choose(13))
        assertEquals(0, ProjectionMode.CLASSIC.choose(12))
        assertEquals(4, ProjectionMode.PROBE.choose(12))
    }

    @Test fun specificModesPreferRequestedBitOrFallBackToClassic() {
        assertEquals(4, ProjectionMode.FULL.choose(13))
        assertEquals(13, ProjectionMode.WINDOW.advertised)
        assertEquals(8, ProjectionMode.WINDOW.choose(13))
        assertEquals(1, ProjectionMode.WINDOW.choose(5))
        assertEquals(1, ProjectionMode.FULL.choose(9))
        assertEquals(0, ProjectionMode.WINDOW.choose(4))
    }

    @Test fun distinguishesFullscreenOnlyFromSuccessfulWindowNegotiation() {
        assertEquals("等待协商", ProjectionMode.WINDOW.capability(-1))
        assertEquals("未协商出应用窗口", ProjectionMode.WINDOW.capability(1))
        assertEquals("有应用全屏，未协商出应用窗口", ProjectionMode.WINDOW.capability(5))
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
