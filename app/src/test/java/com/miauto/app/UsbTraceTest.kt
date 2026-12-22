package com.miauto.app

import org.junit.Assert.*
import org.junit.Test

class UsbTraceTest {
    @Test fun onlyKnownFieldsSurvive() {
        assertEquals(" ret=-71 expected=16384 offset=8192", UsbTrace.details(
            "bulkTransferIn error, ret = -71 , expect len = 16384 , offset = 8192 serial=1234"))
        assertEquals(" ret=-1 exception=IOException", UsbTrace.details(
            "java.io.IOException: retry bulkTransferIn error, ret = -1 device=private"))
        assertEquals(" expected=100 received=32", UsbTrace.details(
            "bulkTransferIn catch exception Expect bulkTransferIn 100 bytes, but received 32 bytes"))
        assertEquals("", UsbTrace.details("payload=010203 ret=1234567"))
        assertEquals(" resetResult=false", UsbTrace.details("reset usb connection is false serial=private"))
    }

    @Test fun nativeErrorsAndTimeoutSourcesAreIdentifiable() {
        val line = "E/USBIO: bulkRead: ioctl returns -1 (Protocol error) serial=private"
        assertEquals("bulkRead: ioctl returns", CastTrace.classify(line))
        assertEquals(" ioctlResult=-1 reason=Protocol_error", UsbTrace.details(line))
        assertEquals(" ioctlResult=-1", UsbTrace.details("bulkWrite: ioctl returns -1 (private)"))
        assertEquals("onHeartBeatTimeout", CastTrace.classify("I/easylog_UCarAdapter: onHeartBeatTimeout"))
        assertEquals("onConnectTimeout", CastTrace.classify("I/UCarAdapter: onConnectTimeout"))
        assertEquals("connect time out in cast phase (usb) disconnect",
            CastTrace.classify("I/UCarAdapter: connect time out in cast phase (usb), try disconnect link"))
    }

    @Test fun markersAreDistinctFromNormalTraffic() {
        assertEquals("heart beat time out", CastTrace.classify("E/TimerManager: heart beat time out"))
        assertTrue(UsbTrace.diagnostic("send heart beat error disconnect"))
        assertTrue(UsbTrace.diagnostic("bulkTransferIn catch exception retry bulkTransferIn error"))
        assertFalse(UsbTrace.diagnostic("bulkTransfer"))
        assertFalse(UsbTrace.recovering("stopAOAConnectThread"))
        assertTrue(UsbTrace.recovering("startAOAConnectThread"))
        assertFalse(UsbTrace.recovering("disconnect"))
    }

    @Test fun replayObservedTimingAndBoundDeviceSnapshots() {
        val timeline = UsbTrace.Timeline()
        assertEquals(" sinceReadErrorMs=0", timeline.timing("bulkTransferIn error", 1000))
        assertTrue(timeline.snapshotDue(1000))
        assertFalse(timeline.snapshotDue(1087))
        assertEquals(" sinceReadErrorMs=92", timeline.timing("notify connect error", 1092))
        assertEquals(" sinceReadErrorMs=6026", timeline.timing("Timeout", 7026))
        assertTrue(timeline.snapshotDue(7026))
        assertEquals(" sinceReadErrorMs=11998", timeline.timing("reset usb connection", 12998))
        timeline.timing("initUsbDevice success", 13000)
        assertEquals("", timeline.timing("disconnect", 13100))
    }

    @Test fun onlyRecentRecoveryOnSamePendingAccessoryCanPostponeOneScan() {
        val gate = UsbRefreshGate()
        val reason = UsbRefreshGate.Trigger.DISCONNECTED
        val ticket = gate.arm(2003, 1, 1000)
        assertEquals(0L, gate.yieldForRecovery(reason, true, 6000, -1))
        assertEquals(0L, gate.yieldForRecovery(reason, true, 6000, 3999))
        assertEquals(0L, gate.yieldForRecovery(reason, false, 6000, 5900))
        assertEquals(0L, gate.yieldForRecovery(UsbRefreshGate.Trigger.FAILED, true, 6000, 5900))
        assertEquals(1900L, gate.yieldForRecovery(reason, true, 6000, 5900))
        assertEquals(0L, gate.yieldForRecovery(reason, true, 7900, 7899))
        assertTrue(gate.current(ticket, 2003, 1))
        assertFalse(gate.current(ticket, 2005, 1))
        gate.cancel()
        assertFalse(gate.current(ticket, 2003, 1))
        assertTrue(gate.takeRetry(true))
        assertFalse(gate.takeRetry(true))
    }
}
