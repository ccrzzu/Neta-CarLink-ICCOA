package com.miauto.app;

import java.util.ArrayDeque;

/** Main-thread, manager-owned history. Lifecycle surface bindings never enter this gate. */
final class VideoRebindGate {
    private final ArrayDeque<Long> attempts = new ArrayDeque<>();

    long delay(long now) {
        while (!attempts.isEmpty() && now - attempts.peekFirst() >= 30000L) attempts.removeFirst();
        if (attempts.isEmpty()) return 0;
        long earliest = attempts.peekLast() + 3000L;
        if (attempts.size() >= 3) earliest = Math.max(earliest, attempts.peekFirst() + 30000L);
        return Math.max(0L, earliest - now);
    }

    boolean acquire(long now, boolean stable) {
        if (!stable || delay(now) > 0) return false;
        attempts.addLast(now);
        return true;
    }
}
