package com.andrerinas.openheadunit.icoca

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ClassicWindowPolicyTest {
    @Test
    fun nativeFullscreenCanExpandWithoutPhoneModeSwitch() {
        assertTrue(
            ClassicWindowPolicy.canExpand(
                allowedSwitchMode = false,
                nativeFullscreen = true,
                rejected = false,
            ),
        )
        assertTrue(
            ClassicWindowPolicy.canExpand(
                allowedSwitchMode = true,
                nativeFullscreen = false,
                rejected = false,
            ),
        )
        assertFalse(
            ClassicWindowPolicy.canExpand(
                allowedSwitchMode = false,
                nativeFullscreen = false,
                rejected = false,
            ),
        )
        assertFalse(
            ClassicWindowPolicy.canExpand(
                allowedSwitchMode = true,
                nativeFullscreen = true,
                rejected = true,
            ),
        )
    }

    @Test
    fun localFullscreenReturnDoesNotNeedPhoneModeSwitch() {
        assertTrue(
            ClassicWindowPolicy.canReturnLocally(
                expandedNativeFullscreen = true,
                allowedSwitchMode = false,
            ),
        )
        assertFalse(
            ClassicWindowPolicy.canReturnLocally(
                expandedNativeFullscreen = false,
                allowedSwitchMode = false,
            ),
        )
        assertTrue(
            ClassicWindowPolicy.canReturnLocally(
                expandedNativeFullscreen = false,
                allowedSwitchMode = true,
            ),
        )
    }
}
