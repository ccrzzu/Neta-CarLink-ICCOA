package com.miauto.app

import org.junit.Assert.*
import org.junit.Test

class CastPerformanceTest {
    @Test fun usesRealElapsedInterval() {
        val counter = RateCounter()
        assertNull(counter.sample(1000, 42))
        assertEquals(59.8, counter.sample(6000, 341)!!, 0.001)
        assertEquals(0.0, counter.sample(8000, 341)!!, 0.001)
    }

    @Test fun dropsResetOrStaleSamples() {
        val counter = RateCounter()
        assertNull(counter.sample(1000, 500))
        assertNull(counter.sample(3000, 1))
        assertNull(counter.sample(17000, 301))
        assertEquals(30.0, counter.sample(19000, 361)!!, 0.001)
    }

    @Test fun usesInclusiveCropAndRejectsInvalidDimensions() {
        assertEquals("1920×1080", decodedSize(1920, 1088, 0, 0, 1919, 1079))
        assertEquals("1280×720", decodedSize(1280, 720, 1, 0, 1300, 750))
        assertNull(decodedSize(0, 0, null, null, null, null))
    }

    @Test fun vendorNamesAreScopedToCodecPrefixes() {
        assertEquals("高通 Qualcomm", decoderVendor("OMX.qcom.video.decoder.avc"))
        assertEquals("高通 Qualcomm", decoderVendor("c2.qti.hevc.decoder"))
        assertEquals("联发科 MediaTek", decoderVendor("OMX.MTK.VIDEO.DECODER.AVC"))
        assertEquals("未知", decoderVendor("custom.qti.example"))
    }

    @Test fun vendorAloneCannotProveHardwareDecode() {
        val name = "c2.qti.avc.decoder"
        assertEquals("无法判断", inferredUnit(name, DecodeKind.UNCONFIRMED))
        assertTrue(inferredUnit(name, DecodeKind.SOFTWARE).startsWith("CPU"))
        assertTrue(inferredUnit(name, DecodeKind.HARDWARE).contains("可能为 VPU"))
        assertFalse(inferredUnit("unknown", DecodeKind.HARDWARE).contains("VPU"))
        assertTrue(inferredUnit("c2.android.avc.decoder", DecodeKind.UNCONFIRMED).contains("可能为 CPU"))
    }

    @Test fun windowAccelerationIsIndependentOfRendererAndDecoder() {
        assertTrue(ProjectionViewInfo("SurfaceView", true).lines().contains("已开启"))
        assertTrue(ProjectionViewInfo("TextureView", false).lines().contains("未开启"))
        assertTrue(ProjectionViewInfo().lines().contains("暂无法读取"))
    }
}
