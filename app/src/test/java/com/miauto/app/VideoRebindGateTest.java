package com.miauto.app;

import org.junit.Test;
import static org.junit.Assert.*;

public class VideoRebindGateTest {
    @Test public void spacingAndRollingWindowSurviveNewChecks() {
        VideoRebindGate gate = new VideoRebindGate();
        assertTrue(gate.acquire(0, true));
        assertFalse(gate.acquire(2999, true));
        assertTrue(gate.acquire(3000, true));
        assertTrue(gate.acquire(6000, true));
        assertEquals(21000, gate.delay(9000));
        assertFalse(gate.acquire(29999, true));
        assertTrue(gate.acquire(30000, true));
        assertFalse(gate.acquire(32999, true));
        assertTrue(gate.acquire(33000, true));
    }

    @Test public void usbTransitionDoesNotConsumeBudget() {
        VideoRebindGate gate = new VideoRebindGate();
        LinkGuard link = new LinkGuard();
        assertFalse(link.canRecoverVideo(false, false, false, false));
        assertFalse(link.canRecoverVideo(true, true, false, false));
        assertFalse(link.canRecoverVideo(true, false, true, false));
        assertFalse(link.canRecoverVideo(true, false, false, true));
        link.negotiating = true;
        assertFalse(gate.acquire(10, link.canRecoverVideo(true, false, false, false)));
        link.connected("phone");
        assertTrue(gate.acquire(11, link.canRecoverVideo(true, false, false, false)));
        link.beginEnding(true);
        assertFalse(link.canRecoverVideo(true, false, false, false));
    }

    @Test public void firstCastAndNewSessionsDoNotCountAsNormalRebindings() {
        SessionStats stats = new SessionStats();
        stats.outputStarted(1, 5, false);
        stats.pictureConfirmed(100);
        assertTrue(stats.report(100).contains("采样确认）  暂无"));
        stats.outputStarted(1, 200, false);
        stats.pictureConfirmed(580);
        stats.outputStarted(2, 1000, false);
        stats.pictureConfirmed(1010);
        assertTrue(stats.report(1020).contains("正常画面重新绑定  1 次"));
        assertTrue(stats.report(1020).contains("380 ms"));
    }

    @Test public void measureThroughRetriesWithoutCountingThemAsLifecycleBindings() {
        SessionStats stats = new SessionStats();
        stats.outputStarted(1, 5, false);
        stats.retry(false, 100);
        stats.outputStarted(1, 120, true);
        stats.retry(true, 3100);
        stats.outputStarted(1, 3200, true);
        stats.pictureConfirmed(3700);
        stats.retry(false, 8000);
        stats.videoFailure();
        stats.pictureConfirmed(10000);
        String report = stats.report(10000);
        assertTrue(report.contains("正常画面重新绑定  0 次"));
        assertTrue(report.contains("黑屏重绑尝试  2 次"));
        assertTrue(report.contains("视频通道异常重绑尝试  1 次"));
        assertTrue(report.contains("视频恢复失败  1 次"));
        assertTrue(report.contains("3600 ms"));
    }
}
