package com.miauto.app;

/** Main-thread diagnostics only. No route, destination, coordinates or phone ID in reports. */
final class NavigationStats {
    interface TimeLabel { String get(); }
    private long epoch = -1, connectedAt, lastAt, nextLog;
    private String device, previousDevice;
    private Boolean state, first, before;
    private int count, empty;
    private String started = "暂无", stopped = "暂无", previous = "暂无", removed = "暂无";
    private long endedAt = -1, firstMs, activeMs = -1;

    void connected(long session, String id, long now) {
        if (epoch != session) {
            epoch = session;
            connectedAt = now;
            state = first = null;
            activeMs = -1;
            count = empty = 0;
            started = stopped = "暂无";
            device = null;
        }
        if (id != null && !id.isEmpty()) device = id;
    }

    // Log changes immediately and throttle unchanged reports, even if SDK reports per second.
    boolean sample(long session, Boolean value, long now, TimeLabel time) {
        if (session != epoch || epoch < 0) return false;
        if (value == null) return ++empty == 1;
        boolean changed = !value.equals(state);
        if (first == null) {
            first = value;
            firstMs = now - connectedAt;
        }
        if (value && activeMs < 0) activeMs = now - connectedAt;
        if (changed && value) started = time.get();
        if (changed && Boolean.TRUE.equals(state)) stopped = time.get();
        state = value;
        count++;
        lastAt = now;
        if (!changed && now < nextLog) return false;
        nextLog = now + 30000;
        return true;
    }

    private static String label(Boolean value) {
        return value == null ? "未上报" : value ? "导航中" : "未导航";
    }

    String current(long now) {
        if (epoch < 0) return "未连接";
        return label(state) + " · 有效上报 " + count + " 次 · 空回调 " + empty + " 次"
                + (state == null ? "" : " · 距上次上报 " + (now - lastAt) / 1000 + " 秒");
    }

    void removed(long now, String time) {
        if (epoch >= 0) removed = time + " · " + current(now);
    }

    void ended(long now, String time) {
        if (epoch < 0) return;
        previous = time + " · " + current(now);
        previousDevice = device;
        before = state;
        endedAt = now;
        epoch = -1;
    }

    String reconnect() {
        if (epoch < 0 || endedAt < 0) return "暂无";
        if (previousDevice == null || device == null) return "手机身份未确认";
        if (!device.equals(previousDevice)) return "手机已更换";
        if (connectedAt - endedAt > 60000) return "连接间隔超过 60 秒";
        String result = "断开前" + label(before) + " · 首次" + label(first);
        if (first != null) result += "（连接后 " + firstMs + " ms）";
        if (Boolean.TRUE.equals(before)) {
            result += activeMs < 0 ? " · 尚未检测到导航" : " · 连接后 " + activeMs + " ms 检测到导航";
        }
        return result;
    }

    String report(long now) {
        return "导航诊断\n当前导航（SDK）  " + current(now)
                + "\n本次连接观测到导航开始／停止  " + started + " / " + stopped
                + "\n最近 USB 移除时  " + removed
                + "\n上次会话结束前  " + previous
                + "\n短时重连  " + reconnect();
    }
}
