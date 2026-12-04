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
    ) : AppUpdateStatus

    data class Error(
        val message: String,
    ) : AppUpdateStatus
}
