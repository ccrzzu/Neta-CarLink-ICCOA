package com.andrerinas.openheadunit.view

/** Preserve explicit choices. ICCOA defaults to SurfaceView. For Android Auto only the verified DiLink 5.1 gets direct surface output by default. */
object ProjectionRendererPolicy {
    fun forIccoa(mode: Int?): Int = if (mode == null || mode == 0) 0 else 1

    fun resolve(storedMode: Int?, model: String): Int {
        if (storedMode in 0..2) return storedMode!!
        return if (model.equals("DiLink5.1", ignoreCase = true)) 0 else 1
    }
}
