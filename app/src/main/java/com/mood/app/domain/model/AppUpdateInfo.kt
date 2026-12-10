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
    ) : AppUpdateStatus

    data class Error(
        val message: String,
    ) : AppUpdateStatus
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
}
