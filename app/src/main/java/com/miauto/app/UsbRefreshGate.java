package com.miauto.app;

/** Main-thread USB discovery. The SDK receiver already handles accessory re-enumeration. */
final class UsbRefreshGate {
    enum Trigger {
        REPLUG(10000), DISCONNECTED(5000), FAILED(1200), STALLED(0);
        // STALLED fires after the negotiation watchdog has already waited 30 seconds.
        final long waitMs;
        Trigger(long waitMs) { this.waitMs = waitMs; }
    }

    static final long STALL_MS = 30000;
    private Integer progress;

    boolean advanced(int value) {
        if (progress != null && progress == value) return false;
        progress = value;
        return true;
    }

    void clearProgress() { progress = null; }

    boolean attached(boolean replug, boolean aoa) {
        // Switching the same phone to accessory mode must not replenish its retry.
        if (aoa) return false;
        resetBudget();
        return replug;
    }

    long waitFor(Trigger reason, long now) {
        return Math.max(reason.waitMs, delay(now));
    }

    // Passive logcat hints can postpone one AOA fallback but must never veto it indefinitely.
    private boolean yielded;
    private long armedAt;
    long yieldForRecovery(Trigger reason, boolean accessory, long now, long recoveryAt) {
        if (yielded || !accessory || reason != Trigger.DISCONNECTED || recoveryAt < armedAt
                || recoveryAt < 0 || recoveryAt > now || now - recoveryAt >= 2000) return 0;
        yielded = true;
        return 2000 - (now - recoveryAt);
    }

    private long next;
    private long generation;
    private int target;
    private long epoch;

    void sent(long now) { next = now + 2000; }
    long delay(long now) { return Math.max(0, next - now); }

    long arm(int device, long session, long now) {
        armedAt = now;
        yielded = false;
        target = device;
        epoch = session;
        return ++generation;
    }

    boolean current(long ticket, int device, long session) {
        return ticket == generation && device == target && session == epoch;
    }

    void cancel() { generation++; }

    private boolean retried;

    void resetBudget() { retried = false; }

    boolean takeRetry(boolean present) {
        if (!present || retried) return false;
        retried = true;
        return true;
    }
}
