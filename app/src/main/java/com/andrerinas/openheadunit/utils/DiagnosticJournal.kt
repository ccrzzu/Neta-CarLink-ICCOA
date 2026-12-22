package com.andrerinas.openheadunit.utils

import android.content.Context
import java.io.File
import java.util.ArrayDeque

/** Producers never do disk I/O. Keep queued messages available to exports even if storage fails. */
internal object DiagnosticJournal {
    private val queueLock = Object()
    private val pending = ArrayDeque<String>()
    private val failed = ArrayDeque<String>()
    private val diskLock = Any()
    @Volatile private var history: DailyHistory? = null
    private var writing: String? = null

    @Synchronized fun init(context: Context) {
        if (history != null) return
        val store = DailyHistory(File(context.filesDir, "diagnostics"))
        history = store
        Thread({
            synchronized(diskLock) { runCatching { store.refresh(System.currentTimeMillis()) } }
            while (true) {
                val line = synchronized(queueLock) {
                    while (pending.isEmpty()) {
                        try { queueLock.wait() } catch (_: InterruptedException) { return@Thread }
                    }
                    pending.removeFirst().also { writing = it }
                }
                synchronized(diskLock) {
                    runCatching {
                        store.refresh(System.currentTimeMillis())
                        store.append(line)
                    }.onFailure {
                        if (failed.size == 6000) failed.removeFirst()
                        failed.addLast(line)
                    }
                    synchronized(queueLock) { writing = null }
                }
            }
        }, "MiAuto-diagnostic-journal").apply { isDaemon = true; start() }
    }

    fun record(priority: Int, message: String) {
        if (history == null) return
        val timestamp = System.currentTimeMillis()
        message.lineSequence().take(40).forEach { raw ->
            val safe = DiagnosticReportRedactor.redact(raw, "", "") ?: return@forEach
            val line = "$timestamp [$priority] $safe"
            synchronized(queueLock) {
                if (pending.size == 2048) pending.removeFirst()
                pending.addLast(line)
                queueLock.notify()
            }
        }
    }

    private fun memory(store: DailyHistory): Map<String, List<String>> {
        val queued = synchronized(queueLock) { listOfNotNull(writing) + pending }
        return (failed + queued).groupBy { store.dateOf(it).orEmpty() }.filterKeys(store::retained)
    }

    fun availableDates(): List<String> = synchronized(diskLock) {
        val store = history ?: return emptyList()
        store.refresh(System.currentTimeMillis())
        (store.dates() + memory(store).keys).distinct().sortedDescending()
    }

    /** Release the disk lock before redaction or writing to a user-selected destination. */
    fun export(selected: String?, header: (String) -> Unit, accept: (String) -> Unit) {
        val date = chooseDate(availableDates(), selected) ?: return
        val store = history ?: return
        val (bytes, extra) = synchronized(diskLock) {
            store.read(date) to memory(store)[date].orEmpty()
        }
        header(date)
        bytes.inputStream().bufferedReader().useLines { it.forEach(accept) }
        extra.forEach(accept)
    }

    internal fun chooseDate(dates: List<String>, selected: String?): String? =
        if (selected == null) dates.maxOrNull() else selected.takeIf { it in dates }
}
