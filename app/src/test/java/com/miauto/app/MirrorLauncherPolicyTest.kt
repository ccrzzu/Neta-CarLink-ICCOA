package com.miauto.app

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class MirrorLauncherPolicyTest {
    @Test
    fun switcherAppearsOnlyAfterMirrorNegotiatesSimpleLauncher() {
        assertFalse(MirrorLauncherPolicy.canSwitch(ProjectionMode.MIRROR_BIT, -1))
        assertFalse(MirrorLauncherPolicy.canSwitch(ProjectionMode.MIRROR_BIT, 256))
        assertTrue(MirrorLauncherPolicy.canSwitch(ProjectionMode.MIRROR_BIT, 256 or 512))
        assertFalse(MirrorLauncherPolicy.canSwitch(ProjectionMode.WINDOW_APP, 512))
        assertFalse(MirrorLauncherPolicy.canSwitch(ProjectionMode.NORMAL, 512))
    }

    @Test
    fun runtimeSwitchUsesVirtualAppsTenAndEleven() {
        assertEquals(10, MirrorLauncherPolicy.virtualAppId(false))
        assertEquals(11, MirrorLauncherPolicy.virtualAppId(true))
        assertEquals("镜像", MirrorLauncherPolicy.label(false))
        assertEquals("极简", MirrorLauncherPolicy.label(true))
        assertTrue(MirrorLauncherPolicy.isLauncherApp(10))
        assertTrue(MirrorLauncherPolicy.isLauncherApp(11))
        assertFalse(MirrorLauncherPolicy.isLauncherApp(12))
        assertEquals("等待协商", MirrorLauncherPolicy.probe(-1))
        assertEquals("未协商出", MirrorLauncherPolicy.probe(256))
        assertEquals("已协商出", MirrorLauncherPolicy.probe(256 or 512))
    }
}
