package com.miauto.app;

/** A stopped video channel is not a terminal ICCOA state. Owned by the main thread. */
final class VideoStop {
    static final long GRACE_MS = 1500;
    private long since = -1, epoch, lastReadyMs = -1;
    private boolean attempted;
    private int stops, spontaneous, disconnected, cleaned;

    int currentStop() { return pending() ? stops : 0; }

    boolean pending() { return since >= 0; }

    boolean begin(long session, long now) {
        if (pending()) return false;
        epoch = session;
        since = now;
        attempted = false;
        stops++;
        return true;
    }

    boolean waiting(long now) { return pending() && now - since < GRACE_MS; }

    boolean canClean(long session, long now, boolean removed, boolean verifiedAbsent) {
        return pending() && epoch == session && !waiting(now) && removed && verifiedAbsent;
    }

    void localAttempt() { if (pending()) attempted = true; }

    void ready(long now) {
        if (pending() && !attempted) {
            spontaneous++;
            lastReadyMs = now - since;
        }
        clear();
    }

    void finish(boolean timeout) {
        if (!pending()) return;
        if (timeout) cleaned++;
        else disconnected++;
        clear();
    }

    void clear() { since = -1; }

    String report() {
        return "视频通道停止  " + stops + " 次"
                + "\n通道自行恢复（WFD_READY）  " + spontaneous + " 次 · 最近 "
                + (lastReadyMs < 0 ? "暂无" : lastReadyMs + " ms")
                + "\n通道停止后 SDK 确认断开  " + disconnected + " 次"
                + "\n通道停止后超时清理  " + cleaned + " 次";
    }
}
