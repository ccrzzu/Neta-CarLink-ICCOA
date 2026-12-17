package com.miauto.app;

/** Process-local counters. Preserve the first snapshot when SDK reports 5 then 1. */
final class SessionStats {
    private long since = -1;
    private int connections, drops, retries;
    private String pending, last;
    private long duration;

    void connected(long now) {
        if (since < 0) {
            connections++;
            since = now;
        }
        pending = null;
    }

    void stopping(String snapshot) {
        if (since >= 0 && pending == null) pending = snapshot;
    }

    void ended(long now, boolean abnormal, String reason, String snapshot) {
        if (since < 0) return;
        duration = now - since;
        since = -1;
        if (abnormal) drops++;
        last = reason + " · " + (pending == null ? snapshot : pending);
        pending = null;
    }

    void retry() { retries++; }

    String report(long now) {
        return "本次运行 · USB 连接 " + connections + " 次 · 意外断开 " + drops
                + " 次 · 视频重绑尝试 " + retries + " 次\n"
                + (since >= 0 ? "当前连接 " : "上次连接 ") + (since >= 0 ? now - since : duration) / 1000
                + " 秒\n最近断开  " + (last == null ? "暂无" : last);
    }
}
