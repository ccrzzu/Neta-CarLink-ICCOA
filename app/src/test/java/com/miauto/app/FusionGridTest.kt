package com.miauto.app

import org.junit.Assert.assertEquals
import org.junit.Test

class FusionGridTest {
    @Test fun windowGridNeverChangesWithTransientOrientation() {
        val window = ProjectionMode.WINDOW_APP
        assertEquals(3, fusionColumns(window, landscape = true))
        assertEquals(3, fusionColumns(window, landscape = false))
        assertEquals(4, fusionRows(window, landscape = true))
        assertEquals(4, fusionRows(window, landscape = false))
    }

    @Test fun fullScreenGridUsesFixedLandscapeAndPortraitCounts() {
        val full = ProjectionMode.FULL_APP
        assertEquals(8, fusionColumns(full, landscape = true))
        assertEquals(5, fusionColumns(full, landscape = false))
    }

    @Test fun fullScreenColumnsFollowTheVisibleWidth() {
        val full = ProjectionMode.FULL_APP
        assertEquals(8, fusionColumns(full, landscape = true, widthDp = 1920))
        assertEquals(7, fusionColumns(full, landscape = true, widthDp = 1440))
        assertEquals(6, fusionColumns(full, landscape = true, widthDp = 1280))
        assertEquals(5, fusionColumns(full, landscape = true, widthDp = 1080))
        assertEquals(4, fusionColumns(full, landscape = true, widthDp = 960))
        assertEquals(3, fusionColumns(full, landscape = true, widthDp = 720))
        assertEquals(1, fusionColumns(full, landscape = true, widthDp = 180))
    }

    @Test fun fullScreenRowsShrinkBeforeIconsWouldShrink() {
        val full = ProjectionMode.FULL_APP
        assertEquals(5, fusionRows(full, landscape = true, heightDp = 1080))
        assertEquals(3, fusionRows(full, landscape = true, heightDp = 540))
        assertEquals(2, fusionRows(full, landscape = true, heightDp = 400))
        assertEquals(7, fusionRows(full, landscape = false, heightDp = 1920))
    }

    @Test fun adaptToNarrowAndLandscapePanels() {
        assertEquals(1, FusionGrid.fit(0, 0).capacity)
        assertEquals(2, FusionGrid.fit(256, 480).columns)
        assertEquals(FusionGrid(4, 3), FusionGrid.fit(510, 340))
        assertEquals(28, FusionGrid.fit(1920, 960).capacity)
    }

    @Test fun keepsRoomBetweenIconsOnPortraitAndWideScreens() {
        assertEquals(FusionGrid(3, 4), FusionGrid.fit(368, 760))
        assertEquals(FusionGrid(6, 3), FusionGrid.fit(800, 420))
        assertEquals(FusionGrid(1, 2), FusionGrid.fit(186, 300))
    }

    @Test fun pinnedThenRecentWithOriginalOrderForRest() {
        val apps = (1..5).map { PhoneApp(it, "App $it") }
        assertEquals(listOf(4, 2, 5, 1, 3),
            rankApps(apps, listOf(4, 2), listOf(5, 2, 99)).map { it.id })
    }
}
