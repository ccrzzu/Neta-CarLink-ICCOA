package com.miauto.app;

/**
 * HU focus mapping borrowed from the reference CarLink app.
 *
 * Music holds long-term GAIN. Navigation and notification sounds request MAY_DUCK, so the SDK
 * receives CAN_DUCK and keeps the music player running. Transient loss pauses that player.
 */
final class AudioFocusPolicy {
    static final int GAIN = 1;
    static final int GAIN_TRANSIENT = 2;
    static final int GAIN_TRANSIENT_MAY_DUCK = 3;
    static final int GAIN_TRANSIENT_EXCLUSIVE = 4;

    static final int USAGE_MEDIA = 1;
    static final int USAGE_VOICE_COMMUNICATION = 2;
    static final int USAGE_NOTIFICATION = 5;
    static final int USAGE_NOTIFICATION_RINGTONE = 6;
    static final int USAGE_ASSISTANCE_NAVIGATION_GUIDANCE = 12;
    static final int USAGE_ASSISTANCE_SONIFICATION = 13;
    static final int USAGE_ASSISTANT = 16;

    static final int CONTENT_SPEECH = 1;
    static final int CONTENT_MUSIC = 2;
    static final int CONTENT_SONIFICATION = 4;

    static final int STREAM_VOICE_CALL = 0;
    static final int STREAM_SYSTEM = 1;
    static final int STREAM_RING = 2;
    static final int STREAM_MUSIC = 3;
    static final int STREAM_NOTIFICATION = 5;

    static final class Spec {
        final int usage;
        final int contentType;
        final int focusGain;
        final int streamType;

        Spec(int usage, int contentType, int focusGain, int streamType) {
            this.usage = usage;
            this.contentType = contentType;
            this.focusGain = focusGain;
            this.streamType = streamType;
        }
    }

    static Spec music() {
        return new Spec(USAGE_MEDIA, CONTENT_MUSIC, GAIN, STREAM_MUSIC);
    }

    static Spec notification(boolean mix) {
        return new Spec(
                USAGE_NOTIFICATION,
                CONTENT_SONIFICATION,
                mix ? GAIN_TRANSIENT_MAY_DUCK : GAIN_TRANSIENT,
                STREAM_NOTIFICATION);
    }

    static Spec system(boolean mix) {
        return new Spec(
                USAGE_ASSISTANCE_SONIFICATION,
                CONTENT_SONIFICATION,
                mix ? GAIN_TRANSIENT_MAY_DUCK : GAIN_TRANSIENT,
                STREAM_SYSTEM);
    }

    static Spec ring(boolean mix) {
        return new Spec(
                USAGE_NOTIFICATION_RINGTONE,
                CONTENT_SONIFICATION,
                mix ? GAIN_TRANSIENT_MAY_DUCK : GAIN_TRANSIENT,
                STREAM_RING);
    }

    static Spec tts() {
        return new Spec(
                USAGE_ASSISTANCE_NAVIGATION_GUIDANCE,
                CONTENT_SPEECH,
                GAIN_TRANSIENT_MAY_DUCK,
                STREAM_MUSIC);
    }

    static Spec call() {
        return new Spec(
                USAGE_VOICE_COMMUNICATION,
                CONTENT_SPEECH,
                GAIN_TRANSIENT,
                STREAM_VOICE_CALL);
    }

    static Spec assistant() {
        return new Spec(USAGE_ASSISTANT, CONTENT_SPEECH, GAIN_TRANSIENT_EXCLUSIVE, STREAM_MUSIC);
    }
}
