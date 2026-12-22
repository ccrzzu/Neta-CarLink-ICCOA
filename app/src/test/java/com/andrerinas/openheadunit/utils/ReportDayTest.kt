package com.andrerinas.openheadunit.utils

import java.text.SimpleDateFormat
import java.util.Locale
import org.junit.Assert.*
import org.junit.Test

class ReportDayTest {
    @Test fun latestOrExplicitDayOnly() {
        val dates = listOf("2026-12-31", "2027-01-02")
        assertEquals("2027-01-02", DiagnosticJournal.chooseDate(dates, null))
        assertEquals("2026-12-31", DiagnosticJournal.chooseDate(dates, dates.first()))
        assertNull(DiagnosticJournal.chooseDate(dates, "2027-01-01"))
        assertNull(DiagnosticJournal.chooseDate(emptyList(), null))
    }

    @Test fun boundsUseLogTimesEvenWhenWrittenOutOfOrder() {
        val day = ReportDay()
        val format = SimpleDateFormat("yyyy-MM-dd HH:mm:ss.SSS", Locale.US)
        fun add(time: String) = day.add("${format.parse("2026-12-21 $time")!!.time} message")
        add("16:59:00.990")
        add("08:00:12.123")
        add("12:05:00.000")
        val header = day.timeHeader().lines()
        assertTrue(header.first().startsWith("日志起始时间：2026-12-21 08:00:12.123 "))
        assertTrue(header.last().startsWith("日志结束时间：2026-12-21 16:59:00.990 "))
    }

    @Test fun noInventedTimesForEmptyDay() {
        assertEquals("日志起始时间：暂无记录\n日志结束时间：暂无记录", ReportDay().timeHeader())
    }
}
