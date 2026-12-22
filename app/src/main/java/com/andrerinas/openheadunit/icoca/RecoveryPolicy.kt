package com.andrerinas.openheadunit.icoca

internal class RecoveryPolicy {
    enum class Action { DONE, CHECK_AGAIN, DEFER, REBIND, GIVE_UP }

    private var misses = 0
    private var retries = 0
    private var unknown = 0

    fun evaluate(picture: Boolean?, ready: Boolean, casting: Boolean, canRetry: Boolean = true): Action {
        // A failed PixelCopy and a late SDK callback alone cannot prove a black screen.
        if (picture == null && casting && !ready) {
            misses = 0
            return if (++unknown < 3) Action.CHECK_AGAIN else Action.GIVE_UP
        }
        return sample(visible(picture, ready, casting), canRetry)
    }

    // Two independent samples before disturbing a decoder that may still be warming up.
    fun sample(fresh: Boolean, canRetry: Boolean = true): Action = when {
        fresh -> Action.DONE
        ++misses < 2 -> Action.CHECK_AGAIN
        retries >= 2 -> Action.GIVE_UP
        !canRetry -> Action.DEFER
        else -> {
            retries++
            misses = 0
            Action.REBIND
        }
    }

    // A static image alone cannot distinguish a frozen decoder from a parked car.
    class Monitor {
        enum class Signal { OK, STATIC, VERIFY_BLACK, VERIFY_CHANNEL }
        private var previous: Int? = null
        private var repeated = 0
        private var black = 0
        private var stoppedAt: Long? = null

        fun frame(pixels: IntArray, textureAdvanced: Boolean): Signal {
            val hash = pixels.contentHashCode()
            repeated = if (!textureAdvanced && previous == hash) repeated + 1 else 0
            previous = hash
            black = if (hasPicture(pixels)) 0 else black + 1
            return when {
                black == 2 -> Signal.VERIFY_BLACK
                black == 0 && repeated == 4 -> Signal.STATIC
                else -> Signal.OK
            }
        }

        fun channel(now: Long, casting: Boolean): Signal {
            if (casting) stoppedAt = null
            else if (stoppedAt == null) stoppedAt = now
            val since = stoppedAt ?: return Signal.OK
            return if (now - since >= 1500) Signal.VERIFY_CHANNEL else Signal.OK
        }
    }

    companion object {
        fun retrySurface(attempt: Int) = attempt in 0 until 5

        // SDK onSurfaceReady can lag actual output by seconds. Prefer sampled video.
        fun visible(picture: Boolean?, ready: Boolean, started: Boolean) =
            started && (picture ?: ready)

        fun bindDelay(elapsed: Long, wrongOrientation: Boolean): Long =
            minOf(if (wrongOrientation) 700L else 120L, (700L - elapsed).coerceAtLeast(0))

        // An unchanged map is legitimate. Only a near-black image is evidence of missing video.
        fun hasPicture(rgb: IntArray) = rgb.any {
            (it and 255) > 16 || ((it shr 8) and 255) > 16 || ((it shr 16) and 255) > 16
        }
    }
}
