package com.miauto.app

import org.junit.Assert.assertEquals
import org.junit.Test

class FusionGridTest {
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
