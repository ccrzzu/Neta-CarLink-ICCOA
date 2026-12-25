package com.andrerinas.openheadunit.icoca

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class OverlayNavCardPolicyTest {
    @Test
    fun hidesWhenNotNavigating() {
        val content = OverlayNavCardPolicy.content(
            navigating = false,
            title1 = "300米后",
            title2 = "右转进入人民路",
            distance = "300",
            distanceUnit = "米",
            operation = "右转",
            where = "人民路",
        )
        assertFalse(content.visible)
        assertEquals("", content.title)
        assertNull(content.subtitle)
        assertNull(content.detail)
    }

    @Test
    fun prefersDistanceThenRoadAndDestination() {
        val content = OverlayNavCardPolicy.content(
            navigating = true,
            title1 = "300米后",
            title2 = "右转进入人民路",
            distance = "300",
            distanceUnit = "米",
            operation = "右转",
            where = "人民路",
        )
        assertTrue(content.visible)
        assertEquals("300 米", content.title)
        assertEquals("300米后", content.subtitle)
        assertEquals("人民路", content.detail)
    }

    @Test
    fun fallsBackToTitleAndOperation() {
        val titled = OverlayNavCardPolicy.content(
            navigating = true,
            title1 = "保持直行",
            title2 = "无名路",
            distance = null,
            distanceUnit = null,
            operation = null,
            where = "公司",
        )
        assertEquals("保持直行", titled.title)
        assertEquals("无名路", titled.subtitle)
        assertEquals("公司", titled.detail)

        val action = OverlayNavCardPolicy.content(
            navigating = true,
            title1 = " ",
            title2 = null,
            distance = "350",
            distanceUnit = "米",
            operation = "左转",
            where = "中山路",
        )
        assertEquals("350 米", action.title)
        assertEquals("左转", action.subtitle)
        assertEquals("中山路", action.detail)
    }

    @Test
    fun usesNavigatingPlaceholderWhenFieldsEmpty() {
        val content = OverlayNavCardPolicy.content(
            navigating = true,
            title1 = null,
            title2 = null,
            distance = null,
            distanceUnit = null,
            operation = null,
            where = null,
        )
        assertTrue(content.visible)
        assertEquals("导航中", content.title)
        assertNull(content.subtitle)
        assertNull(content.detail)
    }
}
