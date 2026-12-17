package com.miauto.app;

/** Main-thread policy. A USB enumeration event is never permission to restart a running SDK. */
final class LinkGuard {
    static final int USER_DISCONNECT = 11;
    private int initTicket;
    private boolean initializing;
    private String device;
    boolean paused;
    boolean ending;
    boolean negotiating;

    boolean canStart(int width, int height, boolean active) {
        return width > 1 && height > 1 && !active && !initializing && !paused && !ending && !negotiating;
    }

    int beginInit() {
        initializing = true;
        return ++initTicket;
    }

    boolean finishInit(int ticket) {
        if (!initializing || ticket != initTicket) return false;
        initializing = false;
        return true;
    }

    boolean initializing() { return initializing; }

    void invalidate() {
        initializing = false;
        initTicket++;
        clearSession();
    }

    void connected(String id) {
        if (id != null && !id.isEmpty()) device = id;
        ending = false;
        negotiating = false;
    }

    boolean beginEnding(boolean active) {
        if (!active || ending || paused) return false;
        ending = true;
        return true;
    }

    boolean foreign(String id) {
        return device != null && id != null && !id.isEmpty() && !device.equals(id);
    }

    void clearSession() {
        device = null;
        ending = false;
        negotiating = false;
    }

    boolean mayAdvertise(boolean active) {
        return !active && !paused && !ending && !initializing && !negotiating;
    }
}
