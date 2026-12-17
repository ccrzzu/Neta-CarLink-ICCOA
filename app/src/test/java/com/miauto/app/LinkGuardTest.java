package com.miauto.app;

import org.junit.Test;
import static org.junit.Assert.*;

public class LinkGuardTest {
    private final LinkGuard guard = new LinkGuard();

    @Test public void coldUsbCannotUsePlaceholderCanvas() {
        assertFalse(guard.canStart(0, 720, false));
        assertFalse(guard.canStart(1920, 1, false));
        assertTrue(guard.canStart(1920, 720, false));
    }

    @Test public void duplicateAttachDuringInitOrPairingCannotRestart() {
        int first = guard.beginInit();
        assertFalse(guard.canStart(1920, 720, false));
        assertFalse(guard.mayAdvertise(false));
        assertTrue(guard.finishInit(first));
        guard.negotiating = true;
        assertFalse(guard.mayAdvertise(false));
        assertFalse(guard.canStart(1920, 720, false));
    }

    @Test public void lateSuccessAfterTimeoutCannotCompleteNextInit() {
        int first = guard.beginInit();
        assertTrue(guard.finishInit(first));
        int second = guard.beginInit();
        assertFalse(guard.finishInit(first));
        assertTrue(guard.finishInit(second));
        assertFalse(guard.finishInit(second));
    }

    @Test public void stopInvalidatesInit() {
        int ticket = guard.beginInit();
        guard.invalidate();
        assertFalse(guard.finishInit(ticket));
    }

    @Test public void stopThenReadyCancelsPendingEnd() {
        guard.connected("a");
        assertTrue(guard.beginEnding(true));
        assertFalse(guard.beginEnding(true));
        assertFalse(guard.mayAdvertise(false));
        guard.connected("a");
        assertFalse(guard.ending);
        assertFalse(guard.mayAdvertise(true));
    }

    @Test public void disconnectThenStopDoesNotScheduleAnotherEnd() {
        guard.clearSession();
        assertFalse(guard.beginEnding(false));
        assertTrue(guard.mayAdvertise(false));
    }

    @Test public void userPauseSurvivesSessionCleanup() {
        guard.paused = true;
        guard.clearSession();
        assertFalse(guard.mayAdvertise(false));
        assertFalse(guard.canStart(1920, 720, false));
        guard.paused = false;
        assertTrue(guard.mayAdvertise(false));
    }

    @Test public void previousPhoneCannotClearNewSession() {
        guard.connected("first");
        guard.clearSession();
        guard.connected("second");
        assertTrue(guard.foreign("first"));
        assertFalse(guard.foreign("second"));
        assertFalse(guard.foreign(null));
    }
}
