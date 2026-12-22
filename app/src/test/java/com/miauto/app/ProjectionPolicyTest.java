package com.miauto.app;

import org.junit.Test;
import static org.junit.Assert.*;

public class ProjectionPolicyTest {
    @Test public void onlyOverrideSuspectPanel() {
        assertEquals(132, ProjectionDensity.resolve(1920,1080,160,320,132));
        assertEquals(140, ProjectionDensity.resolve(1080,1920,160,320,140));
        assertEquals(141, ProjectionDensity.resolve(1920,1080,160,141,132));
        assertEquals(320, ProjectionDensity.resolve(2560,1440,160,320,132));
    }

    @Test public void countRemovalAcrossSessionEndOnce() {
        SessionStats stats = new SessionStats();
        stats.detached(0);
        stats.connected(100);
        stats.detached(200);
        stats.detached(210);
        stats.ended(250,false,"usb","snapshot");
        stats.attached(500);
        stats.attached(510);
        stats.connected(600);
        stats.detached(700);
        stats.attached(20000);
        assertTrue(stats.report(21000).contains("USB 移除 2 次 · 10 秒内重新接入 1 次"));
    }
}
