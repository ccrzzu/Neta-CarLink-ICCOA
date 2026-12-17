package com.andrerinas.openheadunit.icoca

import org.junit.Assert.*
import org.junit.Test

class CodecPolicyTest {
    private val limits = DecoderLimits(60.0, 30.0)
    @Test fun defaultDoesNotAdvertiseHevc() = assertFalse(limits.allowsHevc("H.264", 30))
    @Test fun automaticRequiresHardwareAtTargetRate() {
        assertTrue(limits.allowsHevc("Auto", 30))
        assertFalse(limits.allowsHevc("Auto", 60))
    }
    @Test fun preferredAllowsReportedDecoder() {
        assertTrue(limits.allowsHevc("H.265", 60))
        assertFalse(DecoderLimits(30.0, null).allowsHevc("H.265", 60))
    }
    @Test fun missingCapabilitiesKeepAvc() {
        for (choice in listOf("Auto", "H.265")) assertFalse(DecoderLimits(null, null).allowsHevc(choice, 30))
    }
}
