package com.mood.app.domain.diagnostics

import com.mood.app.domain.model.UserSettings
import java.time.Instant
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter

enum class DiagnosticSeverity {
    INFO,
    WARN,
    ERROR,
}

data class DiagnosticEntry(
    val timestampMs: Long,
    val severity: DiagnosticSeverity,
    val tag: String,
    val message: String,
)

/**
 * Records non-sensitive runtime diagnostics for troubleshooting playback and network issues.
 */
interface AppDiagnosticLogger {
    fun record(
        severity: DiagnosticSeverity,
        tag: String,
        message: String,
    )

    fun entriesSnapshot(): List<DiagnosticEntry>

    fun clear()
}

/**
 * Strips tokens, API keys, and email addresses before logs are retained or exported.
 */
object DiagnosticRedactor {
    private val QUERY_SECRET_REGEX = Regex(
        "((?:^|[?&\\s])(?:client_id|token|access_token|api_key|key)=)[^&\\s]+",
        RegexOption.IGNORE_CASE,
    )
    private val BEARER_REGEX = Regex("(Authorization:\\s*Bearer\\s+|Bearer\\s+)[A-Za-z0-9._~+/=-]+", RegexOption.IGNORE_CASE)
    private val GOOGLE_API_KEY_REGEX = Regex("AIza[0-9A-Za-z_-]{20,}")
    private val EMAIL_REGEX = Regex("[A-Za-z0-9._%+-]+@[A-Za-z0-9.-]+\\.[A-Za-z]{2,}")

    fun redact(raw: String): String {
        var sanitized = raw.trim()
        if (sanitized.isEmpty()) return ""
        sanitized = QUERY_SECRET_REGEX.replace(sanitized, "$1***")
        sanitized = BEARER_REGEX.replace(sanitized, "$1***")
        sanitized = GOOGLE_API_KEY_REGEX.replace(sanitized, "AIza***")
        sanitized = EMAIL_REGEX.replace(sanitized, "***@***")
        return sanitized
    }
}

/**
 * Formats a concise, privacy-safe plain-text report suitable for sharing via Android Sharesheet.
 */
object DiagnosticReportFormatter {
    private val ISO_FORMATTER = DateTimeFormatter.ISO_INSTANT
    private const val MAX_CRASH_EXCERPT_CHARS = 2_400

    fun formatReport(
        appVersionName: String,
        appVersionCode: Int,
        buildType: String,
        deviceSummary: String,
        settings: UserSettings,
        entries: List<DiagnosticEntry>,
        streamCacheUsedBytes: Long? = null,
        offlineDownloadsUsedBytes: Long? = null,
        lastCrashLog: String? = null,
    ): String = buildString {
        appendLine("MOOD Diagnostic Report")
        appendLine("App: v$appVersionName ($appVersionCode) [$buildType]")
        appendLine("Device: ${DiagnosticRedactor.redact(deviceSummary)}")
        appendLine(
            "Settings: quality=${settings.audioQuality.name}, autoplay=${settings.autoplayEnabled}, " +
                "wifiOnly=${settings.downloadOverWifiOnly}, normalize=${settings.loudnessNormalizationEnabled}, " +
                "crossfadeSec=${settings.crossfadeDurationSec}, streamCacheMaxMb=${settings.streamCacheMaxMb}",
        )
        if (streamCacheUsedBytes != null || offlineDownloadsUsedBytes != null) {
            val cacheMb = formatMb(streamCacheUsedBytes ?: 0L)
            val offlineMb = formatMb(offlineDownloadsUsedBytes ?: 0L)
            appendLine("Storage: streamCache=${cacheMb}MB/${settings.streamCacheMaxMb}MB, offline=${offlineMb}MB")
        }
        appendLine("Events (${entries.size}):")
        if (entries.isEmpty()) {
            appendLine("- (none recorded)")
        } else {
            entries.forEach { entry ->
                val ts = ISO_FORMATTER.format(Instant.ofEpochMilli(entry.timestampMs).atOffset(ZoneOffset.UTC))
                val msg = DiagnosticRedactor.redact(entry.message)
                appendLine("- [$ts] [${entry.severity.name}] ${entry.tag}: $msg")
            }
        }
        val cleanCrash = lastCrashLog?.let(DiagnosticRedactor::redact)?.takeIf { it.isNotBlank() }
        if (cleanCrash != null) {
            appendLine("Last Uncaught Crash:")
            appendLine(cleanCrash.take(MAX_CRASH_EXCERPT_CHARS))
        }
    }.trimEnd()

    private fun formatMb(bytes: Long): String {
        val safeBytes = bytes.coerceAtLeast(0L)
        return String.format(java.util.Locale.US, "%.1f", safeBytes / (1024.0 * 1024.0))
    }
}
