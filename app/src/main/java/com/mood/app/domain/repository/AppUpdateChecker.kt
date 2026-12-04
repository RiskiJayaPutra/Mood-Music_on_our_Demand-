package com.mood.app.domain.repository

import com.mood.app.domain.model.AppUpdateStatus

/**
 * Checks an optional release manifest endpoint for newer MOOD APK builds.
 */
fun interface AppUpdateChecker {
    suspend fun checkForUpdate(): AppUpdateStatus
}
