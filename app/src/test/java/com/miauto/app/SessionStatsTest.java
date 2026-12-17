package com.miauto.app;

import org.junit.Test;
import static org.junit.Assert.*;

public class SessionStatsTest {
    @Test public void repeatedEventsKeepOriginalSnapshotAndDuration() {
        SessionStats stats = new SessionStats();
        stats.connected(0);
        stats.connected(2000);
        stats.stopping("before");
        stats.stopping("after");
        stats.ended(5000, true, "reason", "after");
        stats.ended(7000, true, "duplicate", "after");
        String report = stats.report(8000);
        assertTrue(report.contains("reason · before"));
        assertTrue(report.contains("意外断开 1 次"));
        assertTrue(report.contains("上次连接 5 秒"));
    }

    @Test public void resumedChannelDiscardsPendingSnapshot() {
        SessionStats stats = new SessionStats();
        stats.connected(1);
        stats.stopping("old");
        stats.connected(3);
        stats.ended(4, false, "manual", "latest");
        assertTrue(stats.report(5).contains("manual · latest"));
        assertTrue(stats.report(5).contains("意外断开 0 次"));
    }

    @Test public void invalidDensityIsUnknown() {
        assertEquals(0, DeviceDisplay.validatedPhysicalDpi(Float.NaN, 160));
        assertEquals(0, DeviceDisplay.validatedPhysicalDpi(900, 160));
        assertEquals(0, DeviceDisplay.validatedPhysicalDpi(160, 0));
    }

    @Test public void physicalDensityUsesBothAxes() {
        assertEquals(200, DeviceDisplay.validatedPhysicalDpi(160, 250));
    }
}
