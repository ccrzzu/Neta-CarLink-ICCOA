package com.miauto.app;

import org.junit.Test;
import static org.junit.Assert.*;

public class AudioFocusPolicyTest {
    @Test public void musicKeepsLongTermGainLikeTheReferenceApp() {
        AudioFocusPolicy.Spec music = AudioFocusPolicy.music();
        assertEquals(AudioFocusPolicy.USAGE_MEDIA, music.usage);
        assertEquals(AudioFocusPolicy.CONTENT_MUSIC, music.contentType);
        assertEquals(AudioFocusPolicy.GAIN, music.focusGain);
        assertEquals(AudioFocusPolicy.STREAM_MUSIC, music.streamType);
    }

    @Test public void mixedPromptsDuckInsteadOfPausingMusic() {
        assertEquals(AudioFocusPolicy.GAIN_TRANSIENT_MAY_DUCK, AudioFocusPolicy.notification(true).focusGain);
        assertEquals(AudioFocusPolicy.GAIN_TRANSIENT_MAY_DUCK, AudioFocusPolicy.system(true).focusGain);
        assertEquals(AudioFocusPolicy.GAIN_TRANSIENT_MAY_DUCK, AudioFocusPolicy.ring(true).focusGain);
        assertEquals(AudioFocusPolicy.USAGE_ASSISTANCE_SONIFICATION, AudioFocusPolicy.system(true).usage);
        assertEquals(AudioFocusPolicy.STREAM_SYSTEM, AudioFocusPolicy.system(true).streamType);
    }

    @Test public void exclusivePromptsStillPauseWhenMixingIsOff() {
        assertEquals(AudioFocusPolicy.GAIN_TRANSIENT, AudioFocusPolicy.notification(false).focusGain);
        assertEquals(AudioFocusPolicy.GAIN_TRANSIENT, AudioFocusPolicy.system(false).focusGain);
        assertEquals(AudioFocusPolicy.GAIN_TRANSIENT, AudioFocusPolicy.ring(false).focusGain);
    }
}
