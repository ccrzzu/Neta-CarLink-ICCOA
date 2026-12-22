package com.miauto.app;

import org.junit.Test;
import static org.junit.Assert.*;

public class DriveRegressionTest {
    @Test public void focusModeCanRevert() {
        assertEquals(3, AudioRecovery.musicGain(true));
        assertEquals(1, AudioRecovery.musicGain(false));
    }

    @Test public void staleScanIsDelayedDuringReenumeration() {
        UsbRefreshGate gate = new UsbRefreshGate();
        assertEquals(0, gate.delay(10000));
        gate.sent(10000);
        assertEquals(1300, gate.delay(10700));
        assertEquals(0, gate.delay(12100));
    }

    @Test public void castTimingIgnoresDuplicateAndVideoOnlyCallbacks() {
        SessionStats stats = new SessionStats();
        stats.connected(0);
        stats.castReady(500);
        stats.detached(1000);
        stats.ended(1065,false,"usb","active");
        stats.attached(2643);
        stats.connected(12000);
        stats.castReady(12750);
        stats.castReady(15000);
        stats.detached(20000);
        stats.ended(20050,false,"usb","active");
        stats.attached(21000);
        stats.connected(39000);
        stats.castReady(40200);
        String s = stats.report(41000);
        assertTrue(s, s.contains("恢复投屏 2 次"));
        assertTrue(s, s.contains("平均 16.0 秒 · 最长 20.2 秒"));
    }

    @Test public void longUnplugIsNotARecovery() {
        SessionStats stats = new SessionStats();
        stats.connected(0);
        stats.detached(100);
        stats.ended(200,false,"usb","active");
        stats.attached(20000);
        stats.connected(21000);
        stats.castReady(22000);
        assertTrue(stats.report(23000).contains("暂无完成记录"));
    }

    @Test public void oldFallbackCannotScanAfterRapidReplugOrPairing() {
        UsbRefreshGate gate = new UsbRefreshGate();
        long old = gate.arm(3004, 1, 0);
        assertFalse(gate.current(old, 3005, 1));
        assertFalse(gate.current(old, 3004, 2));
        long replacement = gate.arm(3004, 1, 0);
        assertFalse(gate.current(old, 3004, 1));
        assertTrue(gate.current(replacement, 3004, 1));
        gate.cancel();
        assertFalse(gate.current(replacement, 3004, 1));
    }

    @Test public void allFallbacksShareOneRetryAndRequirePresence() {
        UsbRefreshGate gate = new UsbRefreshGate();
        assertFalse(gate.takeRetry(false));
        assertTrue(gate.takeRetry(true));
        gate.cancel();
        assertFalse(gate.takeRetry(true));
        gate.resetBudget();
        assertTrue(gate.takeRetry(true));
    }

    @Test public void onlyOrdinaryReplugStartsAttachWatchdog() {
        UsbRefreshGate gate = new UsbRefreshGate();
        assertFalse(gate.attached(false, false));
        assertTrue(gate.takeRetry(true));
        assertFalse(gate.attached(true, true));
        assertFalse(gate.takeRetry(true));
        assertTrue(gate.attached(true, false));
        assertTrue(gate.takeRetry(true));
    }

    @Test public void fallbackTimingRespectsPreviousScan() {
        UsbRefreshGate gate = new UsbRefreshGate();
        assertEquals(10000, gate.waitFor(UsbRefreshGate.Trigger.REPLUG, 3000));
        assertEquals(5000, gate.waitFor(UsbRefreshGate.Trigger.DISCONNECTED, 3000));
        assertEquals(1200, gate.waitFor(UsbRefreshGate.Trigger.FAILED, 3000));
        assertEquals(30000, UsbRefreshGate.STALL_MS);
        assertEquals(0, gate.waitFor(UsbRefreshGate.Trigger.STALLED, 30000));
        gate.sent(40000);
        assertEquals(1800, gate.waitFor(UsbRefreshGate.Trigger.FAILED, 40200));
    }

    @Test public void repeatedProgressDoesNotPostponeStallWatchdog() {
        UsbRefreshGate gate = new UsbRefreshGate();
        assertTrue(gate.advanced(10));
        assertFalse(gate.advanced(10));
        assertTrue(gate.advanced(20));
        assertFalse(gate.advanced(20));
        gate.clearProgress();
        assertTrue(gate.advanced(20));
    }

    @Test public void requireStableIdleBeforeDeinit() {
        LinkGuard guard = new LinkGuard();
        assertFalse(guard.canReinitialize(false, false, false, false, 2999));
        assertTrue(guard.canReinitialize(false, false, false, false, 3000));
        assertFalse(guard.canReinitialize(true, false, false, false, 4000));
        assertFalse(guard.canReinitialize(false, true, false, false, 4000));
        assertFalse(guard.canReinitialize(false, false, true, false, 4000));
        assertFalse(guard.canReinitialize(false, false, false, true, 4000));
    }

    @Test public void lifecycleTransitionsBlockReinitEvenAfterQuietPeriod() {
        LinkGuard guard = new LinkGuard();
        int ticket = guard.beginInit();
        assertFalse(guard.canReinitialize(false, false, false, false, 5000));
        guard.finishInit(ticket);
        guard.negotiating = true;
        assertFalse(guard.canReinitialize(false, false, false, false, 5000));
        guard.connected("phone");
        assertFalse(guard.canReinitialize(false, false, false, false, 5000));
        guard.beginEnding(true);
        assertFalse(guard.canReinitialize(false, false, false, false, 5000));
        guard.clearSession();
        guard.paused = true;
        assertFalse(guard.canReinitialize(false, false, false, false, 5000));
    }

    @Test public void onlyUnconfirmedNonManualLossCanWait() {
        LinkGuard guard = new LinkGuard();
        assertFalse(guard.canConfirmDisconnect(false, -1));
        guard.connected("phone");
        assertTrue(guard.canConfirmDisconnect(true, -1));
        assertFalse(guard.canConfirmDisconnect(true, LinkGuard.USER_DISCONNECT));
        assertFalse(guard.canConfirmDisconnect(true, 10003));
        guard.beginEnding(true);
        assertFalse(guard.canConfirmDisconnect(true, -1));
    }
}
