package com.miauto.app;

import org.junit.Test;
import static org.junit.Assert.*;

public class AudioRecoveryTest {
    private final AudioRecovery audio = new AudioRecovery();

    @Test public void retriesAreBoundedEvenWithRepeatedDenials() {
        audio.music(true, 0);
        for (int i = 1; i <= 6; i++) {
            assertFalse(audio.takeRearm(i * 4000 - 1));
            assertTrue(audio.takeRearm(i * 4000));
            audio.focus(-4, i * 4000);
        }
        assertFalse(audio.takeRearm(30000));
        audio.focus(1, 31000);
        audio.focus(-5, 32000);
        assertFalse(audio.takeRearm(32999));
        assertTrue(audio.takeRearm(33000));
    }

    @Test public void noInterferenceDuringTransientLossOrCalls() {
        audio.music(true, 0);
        for (int state : new int[]{0, 1, -2, -3}) {
            audio.focus(state, 0);
            assertFalse(audio.takeRearm(5000));
        }
        audio.focus(-1, 0);
        audio.call(AudioRecovery.IP, false, true, 100);
        assertFalse(audio.takeRearm(5000));
        audio.call(AudioRecovery.IP, false, false, 6000);
        assertTrue(audio.takeRearm(10000));
    }

    @Test public void waitsForBothSourcesAndSendsOnlyOnce() {
        audio.music(true, 0);
        audio.call(AudioRecovery.MODEM, true, true, 100);
        audio.music(false, 200);
        audio.call(AudioRecovery.IP, false, true, 300);
        audio.call(AudioRecovery.MODEM, true, false, 400);
        assertFalse(audio.takeResume(2500));
        audio.call(AudioRecovery.IP, false, false, 3000);
        assertFalse(audio.takeResume(4499));
        assertTrue(audio.takeResume(4500));
        assertFalse(audio.takeResume(4600));
    }

    @Test public void manualPauseOrPhoneResumeCancelsPlay() {
        for (boolean manual : new boolean[]{true, false}) {
            audio.music(true, 0);
            audio.call(AudioRecovery.IP, true, true, 100);
            audio.music(false, 200);
            audio.call(AudioRecovery.IP, true, false, 300);
            if (manual) audio.cancel();
            else audio.music(true, 400);
            assertFalse(audio.takeResume(2000));
        }
    }

    @Test public void pausedBeforeCallOrStaleResumeNeverPlays() {
        audio.music(false, 0);
        audio.call(AudioRecovery.MODEM, true, true, 100);
        audio.call(AudioRecovery.MODEM, true, false, 200);
        assertFalse(audio.takeResume(2000));
        audio.music(true, 3000);
        audio.call(AudioRecovery.IP, false, true, 3100);
        audio.music(false, 3200);
        audio.call(AudioRecovery.IP, false, false, 3300);
        assertFalse(audio.takeResume(9000));
    }
}
