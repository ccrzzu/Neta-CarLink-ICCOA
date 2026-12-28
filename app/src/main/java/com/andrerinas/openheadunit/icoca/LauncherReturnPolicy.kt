package com.andrerinas.openheadunit.icoca

/** Decides when a launcher tap should bypass the settings home and reopen casting. */
internal object LauncherReturnPolicy {
    fun shouldOpenProjection(sessionActive: Boolean, projectionForeground: Boolean): Boolean =
        sessionActive && !projectionForeground
}
