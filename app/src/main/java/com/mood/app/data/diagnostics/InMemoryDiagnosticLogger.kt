package com.mood.app.data.diagnostics

import com.mood.app.domain.diagnostics.AppDiagnosticLogger
import com.mood.app.domain.diagnostics.DiagnosticEntry
import com.mood.app.domain.diagnostics.DiagnosticRedactor
import com.mood.app.domain.diagnostics.DiagnosticSeverity
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Thread-safe bounded ring buffer keeping the latest redacted runtime diagnostic events in memory.
 */
@Singleton
class InMemoryDiagnosticLogger(
    private val maxEntries: Int = DEFAULT_MAX_ENTRIES,
    private val clock: () -> Long = System::currentTimeMillis,
) : AppDiagnosticLogger {

    @Inject
    constructor() : this(maxEntries = DEFAULT_MAX_ENTRIES, clock = System::currentTimeMillis)

    private val lock = Any()
    private val buffer = ArrayDeque<DiagnosticEntry>(maxEntries.coerceAtLeast(1))

    override fun record(
        severity: DiagnosticSeverity,
        tag: String,
        message: String,
    ) {
        val cleanTag = DiagnosticRedactor.redact(tag).ifBlank { "MOOD" }
        val cleanMessage = DiagnosticRedactor.redact(message)
        if (cleanMessage.isBlank()) return

        val entry = DiagnosticEntry(
            timestampMs = clock(),
            severity = severity,
            tag = cleanTag,
            message = cleanMessage,
        )
        synchronized(lock) {
            if (buffer.size >= maxEntries) {
                buffer.removeFirst()
            }
            buffer.addLast(entry)
        }
    }

    override fun entriesSnapshot(): List<DiagnosticEntry> = synchronized(lock) {
        buffer.toList()
    }

    override fun clear() {
        synchronized(lock) {
            buffer.clear()
        }
    }

    companion object {
        const val DEFAULT_MAX_ENTRIES = 120
    }
}
