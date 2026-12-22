package com.miauto.app;

/** Main-thread state for one projection epoch. All times use elapsedRealtime. */
final class AudioRecovery {
    static int musicGain(boolean mix) {
        return mix ? android.media.AudioManager.AUDIOFOCUS_GAIN_TRANSIENT_MAY_DUCK
                : android.media.AudioManager.AUDIOFOCUS_GAIN;
    }

    static final int MODEM = 1, IP = 2, RING = 4;
    private int reported, streams;
    private Boolean playing;
    private boolean eligible;
    private long resumeAt, focusSince, lastAttempt = -4000;
    private int focus = Integer.MIN_VALUE, attempts;

    void music(Boolean value, long now) {
        if (Boolean.TRUE.equals(value) && !Boolean.TRUE.equals(playing)) {
            focusSince = now;
            attempts = 0;
            if (resumeAt != 0) cancel();
        }
        playing = value;
        if (value == null) cancel();
    }

    void focus(int event, long now) {
        focus = event;
        focusSince = now;
        if (event == 1) attempts = 0;
    }

    void call(int source, boolean fromInfo, boolean active, long now) {
        boolean before = (reported | streams) != 0;
        if (fromInfo) reported = active ? reported | source : reported & ~source;
        else streams = active ? streams | source : streams & ~source;
        boolean after = (reported | streams) != 0;
        if (!before && after) {
            eligible = Boolean.TRUE.equals(playing);
            resumeAt = 0;
        } else if (before && !after) {
            eligible = eligible && Boolean.FALSE.equals(playing);
            resumeAt = eligible ? now + 1500 : 0;
            focusSince = now;
        }
    }

    void cancel() {
        eligible = false;
        resumeAt = 0;
    }

    boolean takeResume(long now) {
        if (resumeAt == 0 || now < resumeAt) return false;
        boolean play = now - resumeAt < 3000 && Boolean.FALSE.equals(playing);
        cancel();
        return play;
    }

    boolean takeRearm(long now) {
        if ((reported | streams) != 0 || resumeAt != 0 || !Boolean.TRUE.equals(playing)) return false;
        if (focus != -1 && focus != -4 && focus != -5 && focus != Integer.MIN_VALUE) return false;
        if (attempts >= 6 || now - lastAttempt < 4000 || now - focusSince < (focus == -5 ? 1000 : 4000)) return false;
        attempts++;
        lastAttempt = now;
        return true;
    }

    @Override public String toString() {
        return "musicFocus=" + (focus == Integer.MIN_VALUE ? "none" : focus) + " retries=" + attempts
                + "/6 callInfo=" + reported + " callStreams=" + streams + " eligible=" + eligible
                + " pendingPlay=" + (resumeAt != 0);
    }
}
