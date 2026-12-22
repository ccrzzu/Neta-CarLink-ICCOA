package com.andrerinas.openheadunit.utils

import java.io.File
import java.text.SimpleDateFormat
import java.util.Locale
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class DailyHistoryTest {
    @get:Rule val folder = TemporaryFolder()
    private val dir get() = folder.root
    private fun time(date: String) = SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.US).parse(date)!!.time

    @Test fun separatesMidnightAndDeletesOnlyExpiredDaysAcrossYearBoundary() {
        val store = DailyHistory(dir)
        val last = time("2026-12-31 23:59")
        val next = time("2027-01-01 00:00")
        store.refresh(last)
        store.append("$last before")
        store.refresh(next)
        store.append("$next after")
        store.append("$last delayed")
        assertEquals("$last before\n$last delayed\n", String(store.read("2026-12-31")))
        assertEquals("$next after\n", String(store.read("2027-01-01")))
        store.refresh(time("2027-01-06 23:59"))
        assertEquals(2, store.dates().size)
        val other = File(dir, "notes.txt").apply { writeText("other") }
        store.refresh(time("2027-01-07 00:00"))
        assertEquals(listOf("2027-01-01"), store.dates())
        assertFalse(File(dir, "2026-12-31.log").exists())
        assertTrue(other.exists())
    }

    @Test fun upgradeSplitsLegacyLogsAndRestartPrunesExpiredDays() {
        val a = time("2026-12-20 01:00")
        val b = time("2026-12-21 01:00")
        File(dir, "previous.log").writeText("0 expired\n$a one\n")
        File(dir, "current.log").writeText("$a two\n$b three\n")
        DailyHistory(dir).refresh(b)
        assertEquals(setOf("2026-12-20.log","2026-12-21.log"),dir.list()!!.toSet())
        val store = DailyHistory(dir)
        store.refresh(time("2026-12-27 08:00"))
        assertEquals(listOf("2026-12-21"), store.dates())
        assertEquals("$b three\n", String(store.read("2026-12-21")))
    }

    @Test fun defaultLimitRotatesAtTenMiBAndContinuesWriting() {
        val store = DailyHistory(dir)
        val now = time("2026-12-21 12:00")
        store.refresh(now)
        val file = File(dir, "2026-12-21.log")
        val line = "$now ".padEnd(1023, 'x')
        file.bufferedWriter().use { out -> repeat(10 * 1024 - 1) { out.appendLine(line) } }
        store.append(line)
        assertEquals(10L * 1024 * 1024, file.length())
        store.append("$now latest")
        assertTrue(file.length() in (5L * 1024 * 1024 - 1024)..(5L * 1024 * 1024))
        assertEquals("$now latest", file.useLines { it.last() })
    }

    @Test fun capacityKeepsRecentCompleteUtf8Lines() {
        val store = DailyHistory(dir, 128)
        val now = time("2026-12-20 12:00")
        store.refresh(now)
        repeat(30) { store.append("$now 消息 $it") }
        val data = store.read("2026-12-20")
        assertTrue(data.size <= 160)
        assertTrue(String(data).endsWith("$now 消息 29\n"))
        assertTrue(String(data).trimEnd().lines().all { it.startsWith("$now 消息 ") })
    }

    @Test fun dailyFilesRetainMoreThanSixThousandLinesAndNeverReadUnrelatedFiles() {
        val store = DailyHistory(dir)
        val now = time("2026-12-21 12:00")
        store.refresh(now)
        val file = File(dir, "2026-12-21.log")
        file.bufferedWriter().use { out -> repeat(6500) { out.appendLine("$now event $it") } }
        store.append("$now latest")
        File(dir, "notes.log").writeText("unrelated")
        assertEquals(listOf("2026-12-21"), store.dates())
        assertEquals(6501, String(store.read("2026-12-21")).trimEnd().lines().size)
        assertTrue(runCatching { store.read("../notes") }.isFailure)
    }
}
