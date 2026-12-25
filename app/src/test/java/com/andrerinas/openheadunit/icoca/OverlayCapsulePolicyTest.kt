package com.andrerinas.openheadunit.icoca

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class OverlayCapsulePolicyTest {
    @Test
    fun widthFollowsContentWithinScreenBounds() {
        assertEquals(168, OverlayCapsulePolicy.width(contentWidth = 120, minWidth = 168, maxWidth = 1896))
        assertEquals(246, OverlayCapsulePolicy.width(contentWidth = 246, minWidth = 168, maxWidth = 1896))
        assertEquals(1896, OverlayCapsulePolicy.width(contentWidth = 2200, minWidth = 168, maxWidth = 1896))
        assertEquals(1896, OverlayCapsulePolicy.maxWidth(screenWidth = 1920, padding = 12))
    }

    @Test
    fun centersOnTheLastFloatingWindow() {
        val (x, y) = OverlayCapsulePolicy.centerOnWindow(
            windowX = 715,
            windowY = 21,
            windowWidth = 457,
            windowHeight = 1015,
            capsuleWidth = 615,
            capsuleHeight = 52,
            screenWidth = 2460,
            screenHeight = 1080,
            padding = 12,
        )
        assertEquals(636, x)
        assertEquals(502, y)
    }

    @Test
    fun keepsCapsuleInsideScreenPadding() {
        assertTrue(OverlayCapsulePolicy.dockRight(windowX = 1200, windowWidth = 480, screenWidth = 1920))
        assertFalse(OverlayCapsulePolicy.dockRight(windowX = 40, windowWidth = 480, screenWidth = 1920))
        assertEquals(12, OverlayCapsulePolicy.x(preferredX = -20, screenWidth = 1920, capsuleWidth = 480, padding = 12))
        assertEquals(1428, OverlayCapsulePolicy.x(preferredX = 2000, screenWidth = 1920, capsuleWidth = 480, padding = 12))
        assertEquals(12, OverlayCapsulePolicy.y(preferredY = -20, screenHeight = 1080, capsuleHeight = 52, padding = 12))
        assertEquals(1016, OverlayCapsulePolicy.y(preferredY = 2000, screenHeight = 1080, capsuleHeight = 52, padding = 12))
    }

    @Test
    fun musicWinsWhenCurrentAppIsPlayingWithCover() {
        val content = OverlayCapsulePolicy.content(
            currentApp = 12,
            appTitle = "网易云音乐",
            music = OverlayCapsuleMusic(
                appId = 12,
                title = "晴天",
                artist = "周杰伦",
                hasCover = true,
                playing = true,
            ),
            navigation = OverlayCapsuleNavigation(
                appId = 12,
                navigating = true,
                title1 = "200 米",
                title2 = "右转进入人民路",
                distance = "200",
                distanceUnit = "米",
                operation = "右转",
                where = "人民路",
            ),
        )
        assertEquals(OverlayCapsuleKind.MUSIC, content.kind)
        assertEquals("晴天", content.title)
        assertEquals("周杰伦", content.subtitle)
        assertTrue(content.showMusicControls)
        assertTrue(content.showSmallAppIcon)
    }

    @Test
    fun navigationUsesTitleOrDistanceFallback() {
        val titled = OverlayCapsulePolicy.content(
            currentApp = 8,
            appTitle = "百度地图",
            music = null,
            navigation = OverlayCapsuleNavigation(
                appId = 8,
                navigating = true,
                title1 = "保持直行",
                title2 = "无名路",
                distance = null,
                distanceUnit = null,
                operation = null,
                where = null,
            ),
        )
        assertEquals(OverlayCapsuleKind.NAVIGATION, titled.kind)
        assertEquals("保持直行", titled.title)
        assertEquals("无名路", titled.subtitle)
        assertFalse(titled.showMusicControls)

        val distance = OverlayCapsulePolicy.content(
            currentApp = 8,
            appTitle = "百度地图",
            music = OverlayCapsuleMusic(
                appId = 8,
                title = "晴天",
                artist = "周杰伦",
                hasCover = false,
                playing = true,
            ),
            navigation = OverlayCapsuleNavigation(
                appId = 8,
                navigating = true,
                title1 = " ",
                title2 = null,
                distance = "350",
                distanceUnit = "米",
                operation = "左转",
                where = "中山路",
            ),
        )
        assertEquals("350 米", distance.title)
        assertEquals("左转 中山路", distance.subtitle)
    }

    @Test
    fun otherAppMediaDoesNotReplaceCurrentCapsule() {
        val content = OverlayCapsulePolicy.content(
            currentApp = 8,
            appTitle = "百度地图",
            music = OverlayCapsuleMusic(
                appId = 12,
                title = "晴天",
                artist = "周杰伦",
                hasCover = true,
                playing = true,
            ),
            navigation = OverlayCapsuleNavigation(
                appId = 9,
                navigating = true,
                title1 = "200 米",
                title2 = null,
                distance = "200",
                distanceUnit = "米",
                operation = null,
                where = null,
            ),
        )
        assertEquals(OverlayCapsuleKind.APP, content.kind)
        assertEquals("百度地图", content.title)
        assertEquals(null, content.subtitle)
        assertFalse(content.showMusicControls)
        assertFalse(content.showSmallAppIcon)
    }
}
