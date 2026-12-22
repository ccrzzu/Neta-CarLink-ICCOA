package com.miauto.app;

import org.junit.Test;
import static org.junit.Assert.*;

public class NavigationStatsTest {
    private final NavigationStats nav = new NavigationStats();

    @Test public void missingAndEmptyCallbacksAreNotStops() {
        nav.connected(1, "private", 0);
        assertTrue(nav.current(0).contains("未上报"));
        nav.sample(1, null, 1, () -> "empty");
        assertTrue(nav.current(2).contains("未上报"));
        nav.sample(1, false, 3, () -> "initial");
        assertTrue(nav.current(3).contains("未导航"));
        assertFalse(nav.report(3).contains("initial"));
        nav.sample(1, true, 4, () -> "start");
        nav.sample(1, null, 5, () -> "unknown");
        assertTrue(nav.current(5).contains("导航中"));
        nav.sample(1, false, 6, () -> "stop");
        assertTrue(nav.report(6).contains("start / stop"));
        assertFalse(nav.report(6).contains("private"));
    }

    @Test public void usbRemovalAndFinalStateRemainDistinct() {
        nav.connected(1, "a", 0);
        nav.sample(1, true, 100, () -> "start");
        nav.removed(200, "usb");
        nav.sample(1, false, 240, () -> "stop");
        nav.ended(280, "end");
        nav.connected(2, "a", 500);
        assertTrue(nav.report(500).contains("usb · 导航中"));
        assertTrue(nav.report(500).contains("end · 未导航"));
        assertFalse(nav.sample(1, true, 600, () -> "late"));
        assertTrue(nav.current(600).contains("未上报"));
    }

    @Test public void reconnectKeepsFirstStatusAndDelayAcrossDuplicateConnected() {
        nav.connected(3, "phone", 10);
        nav.sample(3, true, 50, () -> "start");
        nav.ended(100, "end");
        nav.connected(4, "phone", 2000);
        assertTrue(nav.reconnect().contains("首次未上报"));
        nav.sample(4, false, 2300, () -> "idle");
        nav.connected(4, "phone", 2400);
        nav.sample(4, true, 5100, () -> "back");
        assertTrue(nav.reconnect().contains("首次未导航（连接后 300 ms）"));
        assertTrue(nav.reconnect().contains("3100 ms 检测到导航"));
        assertFalse(nav.report(5200).contains("phone"));
    }

    @Test public void noInferenceForUnknownDifferentOrLongSeparatedSessions() {
        nav.connected(1, null, 0);
        nav.ended(100, "end");
        nav.connected(2, "a", 200);
        assertTrue(nav.reconnect().contains("未确认"));
        nav.ended(300, "end");
        nav.connected(3, "b", 400);
        assertTrue(nav.reconnect().contains("更换"));
        nav.ended(500, "end");
        nav.connected(4, "b", 60501);
        assertTrue(nav.reconnect().contains("超过"));
    }

    @Test public void logThrottlingStillCountsReports() {
        nav.connected(1, "a", 0);
        assertTrue(nav.sample(1, true, 0, () -> "start"));
        assertFalse(nav.sample(1, true, 500, () -> "same"));
        assertTrue(nav.sample(1, true, 30000, () -> "same"));
        assertTrue(nav.current(32000).contains("有效上报 3 次"));
        assertTrue(nav.current(32000).contains("距上次上报 2 秒"));
    }
}
