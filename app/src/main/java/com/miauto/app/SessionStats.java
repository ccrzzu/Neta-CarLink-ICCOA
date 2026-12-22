package com.miauto.app;

/** Process-local counters. Preserve the first snapshot when SDK reports 5 then 1. */
final class SessionStats {
    private long since = -1;
    private int connections, drops, normalBindings, blackRetries, channelRetries, videoFailures;
    private long boundEpoch = -1, recoveryStart = -1, latestPictureMs = -1;

    void outputStarted(long epoch, long now, boolean automatic) {
        if (epoch != boundEpoch) {
            boundEpoch = epoch;
            if (!automatic) recoveryStart = -1;
        } else if (!automatic) {
            normalBindings++;
            recoveryStart = now;
        }
    }

    void retry(boolean channelStopped, long now) {
        if (channelStopped) channelRetries++;
        else blackRetries++;
        if (recoveryStart < 0) recoveryStart = now;
    }

    void pictureConfirmed(long now) {
        if (recoveryStart >= 0 && now >= recoveryStart) latestPictureMs = now - recoveryStart;
        recoveryStart = -1;
    }

    void cancelTiming() { recoveryStart = -1; }
    private long removedAt = -1;
    private long interrupted = -1, total, longest, latest;
    private int recovered;

    void castReady(long now) {
        if (interrupted < 0 || since < interrupted || removedAt >= 0) return;
        long elapsed = now - interrupted;
        interrupted = -1;
        if (elapsed < 0 || elapsed > 60000) return;
        latest = elapsed;
        total += elapsed;
        longest = Math.max(longest, elapsed);
        recovered++;
    }

    private int removals, quickReturns;

    void detached(long now) {
        if (since < 0 || removedAt >= 0) return;
        removedAt = now;
        if (interrupted < 0 || interrupted < since) interrupted = now;
        removals++;
    }

    void attached(long now) {
        if (removedAt >= 0 && now >= removedAt && now - removedAt <= 10000) quickReturns++;
        else if (removedAt >= 0) interrupted = -1;
        removedAt = -1;
    }

    private String pending, last;
    private long duration;

    void connected(long now) {
        if (since < 0) {
            connections++;
            if (removedAt >= 0) interrupted = -1;
            removedAt = -1;
            since = now;
        }
        pending = null;
    }

    void channelRestored() { pending = null; }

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

    void videoFailure() { videoFailures++; cancelTiming(); }

    String report(long now) {
        return "本次运行 · USB 连接 " + connections + " 次 · ICCOA 意外断开 " + drops
                + " 次 · 会话中 USB 移除 " + removals + " 次 · 10 秒内重新接入 " + quickReturns
                + " 次\n正常画面重新绑定  " + normalBindings + " 次"
                + "\n黑屏重绑尝试  " + blackRetries + " 次"
                + "\n视频通道异常重绑尝试  " + channelRetries + " 次"
                + "\n视频恢复失败  " + videoFailures + " 次"
                + "\n最近画面恢复耗时（采样确认）  " + (latestPictureMs < 0 ? "暂无" : latestPictureMs + " ms") + "\n"
                + (recovered == 0 ? "快速接入后恢复投屏　暂无完成记录" :
                    String.format(java.util.Locale.ROOT, "快速接入后恢复投屏 %d 次 · 最近 %.1f 秒 · 平均 %.1f 秒 · 最长 %.1f 秒",
                            recovered, latest / 1000d, total / 1000d / recovered, longest / 1000d))
                + "\n" + (since >= 0 ? "当前连接 " : "上次连接 ") + (since >= 0 ? now - since : duration) / 1000
                + " 秒\n最近断开  " + (last == null ? "暂无" : last);
    }
}
