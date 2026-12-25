package com.andrerinas.openheadunit.icoca

/**
 * Window-mode apps stay in the floating window until the driver taps expand.
 * If the phone is already sending a fullscreen stream, enlarge or shrink locally.
 */
internal object ClassicWindowPolicy {
    fun canExpand(
        allowedSwitchMode: Boolean,
        nativeFullscreen: Boolean,
        rejected: Boolean,
    ): Boolean = !rejected && (allowedSwitchMode || nativeFullscreen)

    fun canReturnLocally(
        expandedNativeFullscreen: Boolean,
        allowedSwitchMode: Boolean,
    ): Boolean = expandedNativeFullscreen || allowedSwitchMode
}
