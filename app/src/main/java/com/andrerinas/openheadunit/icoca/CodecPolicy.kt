package com.andrerinas.openheadunit.icoca

import android.media.MediaCodecList
import android.os.Build

internal data class DecoderLimits(val any: Double?, val hardware: Double?) {
    fun allowsHevc(choice: String, fps: Int) = when (choice) {
        "H.265" -> (any ?: 0.0) >= fps
        "Auto" -> (hardware ?: 0.0) >= fps
        else -> false
    }

    companion object {
        fun read(mime: String, width: Int, height: Int): DecoderLimits {
            if (Build.VERSION.SDK_INT < 21) return DecoderLimits(null, null)
            val rates = runCatching {
                MediaCodecList(MediaCodecList.REGULAR_CODECS).codecInfos.mapNotNull { codec ->
                    runCatching {
                        if (codec.isEncoder || mime !in codec.supportedTypes) return@mapNotNull null
                        val caps = codec.getCapabilitiesForType(mime).videoCapabilities
                        val rate = caps.getSupportedFrameRatesFor(width, height).upper
                        if (!rate.isFinite() || rate <= 0) return@mapNotNull null
                        rate to (Build.VERSION.SDK_INT >= 29 && codec.isHardwareAccelerated)
                    }.getOrNull()
                }
            }.getOrDefault(emptyList())
            return DecoderLimits(rates.maxOfOrNull { it.first },
                rates.filter { it.second }.maxOfOrNull { it.first })
        }
    }
}
