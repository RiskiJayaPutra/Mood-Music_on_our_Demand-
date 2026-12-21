package com.mood.app.domain.model

sealed interface AppUpdateStatus {
    data class NotConfigured(
        val currentVersionName: String,
        val currentVersionCode: Int,
    ) : AppUpdateStatus

    data class UpToDate(
        val currentVersionName: String,
        val currentVersionCode: Int,
    ) : AppUpdateStatus

    data class UpdateAvailable(
        val currentVersionName: String,
        val currentVersionCode: Int,
        val latestVersionName: String,
        val latestVersionCode: Int,
        val downloadUrl: String,
        val releaseNotes: String,
        val minRequiredVersionCode: Int = 0,
        val isMandatory: Boolean = false,
        val title: String = "",
        val message: String = "",
        val apkUrl: String = "",
        val sha256: String = "",
    ) : AppUpdateStatus {
        /** Direct HTTPS APK URL when available, or empty if only a release page URL exists. */
        fun resolvedDirectApkUrl(): String {
            val candidate = apkUrl.trim()
            if (candidate.isNotEmpty()) return candidate
            val fallback = downloadUrl.trim()
            return if (fallback.lowercase().substringBefore('?').endsWith(".apk")) fallback else ""
        }
    }

    data class Error(
        val message: String,
    ) : AppUpdateStatus
}

sealed interface AppUpdateDownloadState {
    data object Idle : AppUpdateDownloadState

    data class Downloading(
        val downloadedBytes: Long,
        val totalBytes: Long,
        val percent: Int,
    ) : AppUpdateDownloadState

    data object Verifying : AppUpdateDownloadState

    data class ReadyToInstall(
        val apkFilePath: String,
        val verifiedSha256: String,
    ) : AppUpdateDownloadState

    data class NeedsInstallPermission(
        val apkFilePath: String,
    ) : AppUpdateDownloadState

    data class Error(
        val message: String,
        val fallbackUrl: String = "",
    ) : AppUpdateDownloadState
}

object AppUpdatePolicy {
    fun isMandatoryUpdate(
        currentVersionCode: Int,
        latestVersionCode: Int,
        minRequiredVersionCode: Int,
        mandatoryFlag: Boolean,
    ): Boolean {
        return currentVersionCode < minRequiredVersionCode ||
            (mandatoryFlag && currentVersionCode < latestVersionCode)
    }

    fun isValidSha256Hex(raw: String): Boolean {
        val normalized = raw.trim()
        if (normalized.length != 64) return false
        return normalized.all { it in '0'..'9' || it in 'a'..'f' || it in 'A'..'F' }
    }
}
