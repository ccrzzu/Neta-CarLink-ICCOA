package com.miauto.app;

import org.junit.Test;
import static org.junit.Assert.*;

public class VideoStopTest {
    private final VideoStop stop = new VideoStop();

    @Test public void lateReadyPreservesSessionEvenAfterGracePeriod() {
        assertTrue(stop.begin(1, 100));
        assertTrue(stop.waiting(1599));
        assertFalse(stop.waiting(1600));
        assertFalse(stop.canClean(1, 1600, false, false));
        assertFalse(stop.canClean(1, 2500, true, false));
        stop.ready(2600);
        assertFalse(stop.pending());
        assertTrue(stop.report().contains("1 次 · 最近 2500 ms"));
        assertFalse(stop.canClean(1, 3000, true, true));
    }

    @Test public void requireRemovalAndIndependentConfirmationInSameSession() {
        stop.begin(1, 0);
        assertFalse(stop.canClean(1, 1499, true, true));
        assertFalse(stop.canClean(1, 1500, false, true));
        assertFalse(stop.canClean(1, 1500, true, false));
        assertFalse(stop.canClean(2, 1500, true, true));
        assertTrue(stop.canClean(1, 1500, true, true));
        stop.finish(true);
        stop.finish(false);
        assertTrue(stop.report().contains("超时清理  1 次"));
        assertTrue(stop.report().contains("确认断开  0 次"));
    }

    @Test public void repeatedStopsAndSdkDisconnectCountOnce() {
        stop.begin(4, 300);
        assertFalse(stop.begin(4, 400));
        stop.finish(false);
        stop.finish(false);
        assertFalse(stop.pending());
        assertTrue(stop.report().contains("视频通道停止  1 次"));
        assertTrue(stop.report().contains("确认断开  1 次"));
        assertTrue(stop.report().contains("超时清理  0 次"));
    }

    @Test public void noSpontaneousRecoveryCreditForLocalRetryOrUserExit() {
        stop.begin(1, 0);
        stop.localAttempt();
        stop.ready(5000);
        stop.begin(1, 6000);
        stop.clear();
        stop.ready(6100);
        assertTrue(stop.report().contains("WFD_READY）  0 次"));
    }

    @Test public void localAttemptsCannotStartANewStopWindow() {
        stop.begin(1, 0);
        int first = stop.currentStop();
        stop.localAttempt();
        assertFalse(stop.begin(1, 5000));
        assertEquals(first, stop.currentStop());
        stop.ready(6000);
        assertEquals(0, stop.currentStop());
        stop.begin(1, 7000);
        assertNotEquals(first, stop.currentStop());
    }

    @Test public void channelStopDoesNotBlockAudioOrEndTheLink() {
        LinkGuard guard = new LinkGuard();
        guard.connected("phone");
        stop.begin(1, 100);
        assertFalse(guard.ending);
        assertTrue(guard.canRecoverVideo(true, false, false, false));
        assertFalse(guard.canRecoverVideo(true, true, false, false));
    }
}
