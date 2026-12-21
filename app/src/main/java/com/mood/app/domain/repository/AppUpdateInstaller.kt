package com.mood.app.domain.repository

import com.mood.app.domain.model.AppUpdateDownloadState
import com.mood.app.domain.model.AppUpdateStatus
import kotlinx.coroutines.flow.StateFlow

/**
 * Downloads a verified APK release in-app and hands it off to the Android Package Installer.
 */
interface AppUpdateInstaller {
    val downloadState: StateFlow<AppUpdateDownloadState>

    fun supportsInAppDownload(update: AppUpdateStatus.UpdateAvailable): Boolean

    suspend fun downloadAndVerify(update: AppUpdateStatus.UpdateAvailable): AppUpdateDownloadState

    fun cancelDownload()

    fun resetState()

    fun canInstallPackages(): Boolean

    fun launchInstaller(apkFilePath: String): Boolean

    fun openUnknownSourcesSettings(): Boolean
}
