package com.andrerinas.openheadunit.utils

import java.io.File
import java.io.RandomAccessFile
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale
import java.util.TimeZone

/** Access only under the journal's disk lock. Dates follow the head unit's local calendar. */
internal class DailyHistory(private val dir: File, private val maxBytes: Long = 10L * 1024 * 1024) {
    private val format = SimpleDateFormat("yyyy-MM-dd", Locale.US)
    private val daily = Regex("""\d{4}-\d{2}-\d{2}\.log""")
    private var today = ""
    private var first = ""
    private var initialized = false

    fun day(time: Long) = format.format(Date(time))
    fun dateOf(line: String) = line.substringBefore(' ').toLongOrNull()?.let(::day)
    fun retained(day: String) = day in first..today

    fun refresh(now: Long) {
        format.timeZone = TimeZone.getDefault()
        val date = day(now)
        if (initialized && date == today) return
        dir.mkdirs()
        today = date
        val calendar = Calendar.getInstance(format.timeZone, Locale.US)
        calendar.timeInMillis = now
        calendar.add(Calendar.DAY_OF_MONTH, -6)
        first = day(calendar.timeInMillis)
        dir.listFiles()?.filter { daily.matches(it.name) && it.nameWithoutExtension < first }
            ?.forEach { it.delete() }
        if (!initialized) migrate()
        initialized = true
    }

    private fun migrate() {
        val legacy = listOf("previous.log", "current.log").map { File(dir, it) }.filter { it.isFile }
        if (legacy.isEmpty()) return
        // Replace each day atomically so an interrupted upgrade can safely be retried.
        legacy.flatMap { it.readLines() }.groupBy { dateOf(it) }.forEach { (date, lines) ->
            if (date != null && retained(date)) {
                val file = File(dir, "$date.log")
                val existing = if (file.exists()) file.readLines() else emptyList()
                replace(file) { tmp ->
                    tmp.bufferedWriter().use { out ->
                        (lines + existing).distinct().sorted().forEach { out.appendLine(it) }
                    }
                }
            }
        }
        legacy.forEach { it.delete() }
    }

    private fun replace(file: File, write: (File) -> Unit) {
        val tmp = File(dir, "journal.tmp")
        try {
            write(tmp)
            check(tmp.renameTo(file))
        } finally { tmp.delete() }
    }

    fun append(line: String) {
        val date = dateOf(line) ?: return
        if (!retained(date)) return
        val file = File(dir, "$date.log")
        if (file.length() >= maxBytes) {
            // Drop the oldest half at a line boundary, preserving recent events on noisy days.
            replace(file) { tmp ->
                RandomAccessFile(file, "r").use { input ->
                    input.seek(input.length() - maxBytes / 2)
                    input.readLine()
                    tmp.outputStream().use { out ->
                        val buffer = ByteArray(8192)
                        while (true) {
                            val count = input.read(buffer)
                            if (count < 0) break
                            out.write(buffer, 0, count)
                        }
                    }
                }
            }
        }
        file.appendText(line + "\n")
    }

    fun dates() = dir.listFiles().orEmpty().filter { daily.matches(it.name) && retained(it.nameWithoutExtension) }
        .map { it.nameWithoutExtension }

    fun read(date: String): ByteArray {
        require(daily.matches("$date.log") && retained(date))
        val file = File(dir, "$date.log")
        return if (file.isFile) file.readBytes() else byteArrayOf()
    }
}
