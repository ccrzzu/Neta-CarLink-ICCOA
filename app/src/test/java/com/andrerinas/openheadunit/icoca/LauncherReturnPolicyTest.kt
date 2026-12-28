package com.andrerinas.openheadunit.icoca

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class LauncherReturnPolicyTest {
    @Test
    fun activeSessionBehindProjectionReturnsToProjection() {
        assertTrue(LauncherReturnPolicy.shouldOpenProjection(true, false))
    }

    @Test
    fun projectionForegroundReturnsHomeAndDisconnectedSessionStaysHome() {
        assertFalse(LauncherReturnPolicy.shouldOpenProjection(false, false))
        assertFalse(LauncherReturnPolicy.shouldOpenProjection(true, true))
    }
}
