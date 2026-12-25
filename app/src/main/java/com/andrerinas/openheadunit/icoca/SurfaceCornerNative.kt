package com.andrerinas.openheadunit.icoca

import android.view.View

internal object SurfaceCornerNative {
    init {
        System.loadLibrary("surface_corner")
    }

    external fun setCornerRadius(view: View, radius: Float): Boolean
}
