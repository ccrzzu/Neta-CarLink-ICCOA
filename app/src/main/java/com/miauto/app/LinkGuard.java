package com.miauto.app;

/** Main-thread policy. A USB enumeration event is never permission to restart a running SDK. */
final class LinkGuard {
    static final int USER_DISCONNECT = 11;
    static final long CONFIRM_MS = 450;

    boolean canConfirmDisconnect(boolean active, int parameter) {
        return active && !paused && !ending && !negotiating && parameter == -1;
    }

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

    boolean canRecoverVideo(boolean active, boolean unplugged, boolean confirming, boolean retryPending) {
        return active && !unplugged && !confirming && !retryPending
                && !paused && !ending && !negotiating && !initializing;
    }

    boolean canReinitialize(boolean active, boolean pendingDisconnect, boolean retryPending,
                            boolean usbBusy, long quietMs) {
        return mayAdvertise(active) && device == null && !pendingDisconnect && !retryPending
                && !usbBusy && quietMs >= IDLE_MS;
    }

    boolean canPrepareMode(boolean changed, boolean unplugged, boolean usbBusy, long quietMs) {
        return paused && changed && unplugged && !usbBusy && quietMs >= IDLE_MS
                && !initializing && !ending && !negotiating && device == null;
    }

    static final long IDLE_MS = 3000;

    boolean mayAdvertise(boolean active) {
        return !active && !paused && !ending && !initializing && !negotiating;
    }
}
