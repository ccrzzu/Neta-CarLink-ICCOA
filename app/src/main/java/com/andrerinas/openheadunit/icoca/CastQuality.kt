package com.andrerinas.openheadunit.icoca

import android.content.Context
import android.media.MediaCodecList
import android.media.MediaFormat
import com.andrerinas.openheadunit.utils.Settings

data class CastQuality(val width: Int, val height: Int, val dpi: Int, val fps: Int, val hevc: Boolean = false) {
    override fun toString() = "${width}×$height · $dpi DPI · $fps FPS"

    companion object {
        fun automaticDpi(context: Context): Int =
            context.resources.displayMetrics.densityDpi.takeIf { it > 0 } ?: 160

        @JvmStatic fun read(context: Context, width: Int, height: Int): CastQuality {
            val settings = Settings(context)
            val tier = Settings.Resolution.fromId(settings.resolutionId) ?: Settings.Resolution.AUTO
            val base = select(width, height, tier.width, tier.height, settings.dpiPixelDensity,
                automaticDpi(context), settings.fpsLimit, ::supportsAvc, settings.showTopCards)
            val choice = settings.videoCodec
            if (choice == "H.264") return base
            val limits = DecoderLimits.read("video/hevc", base.width, base.height)
            return base.copy(hevc = limits.allowsHevc(choice, base.fps))
        }

        internal fun select(w: Int, h: Int, maxW: Int, maxH: Int, density: Int, panelDpi: Int,
                            fps: Int, supported: (Int, Int, Int) -> Boolean, cards: Boolean = false): CastQuality {
            val rate = if (fps == 30) 30 else 60
            val dpi = (if (density > 0) density else panelDpi).coerceIn(110, 640)
            val requested = requireNotNull(ProjectionLayout.videoSize(w, h, maxW, maxH, cards))
            // Only step down. Never enlarge a low-resolution panel to match a preset.
            for ((x, y) in listOf(requested, ProjectionLayout.videoSize(w, h, 2560, 1440, cards)!!,
                    ProjectionLayout.videoSize(w, h, 1920, 1080, cards)!!).distinct()) {
                if (x > requested.first || y > requested.second) continue
                if (maxOf(x, y) <= 1920 && minOf(x, y) <= 1080 || supported(x, y, rate))
                    return CastQuality(x, y, dpi, rate)
            }
            error("Missing AVC fallback")
        }

        private fun supportsAvc(w: Int, h: Int, rate: Int): Boolean = runCatching {
            MediaCodecList(MediaCodecList.REGULAR_CODECS).codecInfos.any { codec ->
                !codec.isEncoder && codec.supportedTypes.contains(MediaFormat.MIMETYPE_VIDEO_AVC) &&
                    runCatching {
                        codec.getCapabilitiesForType(MediaFormat.MIMETYPE_VIDEO_AVC)
                            .videoCapabilities.areSizeAndRateSupported(w, h, rate.toDouble())
                    }.getOrDefault(false)
            }
        }.getOrDefault(false)
    }
}
