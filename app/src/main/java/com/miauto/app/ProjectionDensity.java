package com.miauto.app;

final class ProjectionDensity {
    // This head unit reports 320 physical DPI for a 15.6-inch 1080p panel.
    static int resolve(int w, int h, int logical, int physical, int request) {
        boolean suspect = Math.max(w,h) == 1920 && Math.min(w,h) == 1080
                && logical == 160 && physical == 320;
        int value = suspect ? request : physical > 0 ? physical : logical;
        return Math.max(120, Math.min(640, value));
    }
}
