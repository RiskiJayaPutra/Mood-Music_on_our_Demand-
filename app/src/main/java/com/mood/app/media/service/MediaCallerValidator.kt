package com.mood.app.media.service

import android.content.Context
import android.content.pm.ApplicationInfo
import android.content.pm.PackageManager
import android.os.Build
import android.os.Process
import java.security.MessageDigest

/**
 * Validates external [androidx.media3.session.MediaLibraryService] callers so arbitrary
 * zero-permission third-party apps cannot enumerate the user's private library or hijack playback.
 *
 * Allows:
 * 1. MOOD itself (`callerPackage == context.packageName`).
 * 2. Platform system UID callers (`SYSTEM_UID`, `BLUETOOTH_UID`, `myUid`).
 * 3. Known trusted media hosts (Android Auto, SystemUI, Google Assistant, Wear OS, Bluetooth)
 *    verified to be pre-installed system apps OR signed with a known trusted Google certificate.
 */
object MediaCallerValidator {

    private val ALLOWED_EXTERNAL_PACKAGES: Set<String> = setOf(
        "com.android.systemui",
        "com.android.bluetooth",
        "com.google.android.bluetooth",
        "com.google.android.projection.gearhead",
        "com.google.android.googlequicksearchbox",
        "com.google.android.wearable.app",
        "com.samsung.android.app.watchmanager",
        "com.android.car.media",
        "com.google.android.apps.automotive.media",
        "com.android.mediacontroller",
    )

    // Well-known Google / Android Auto / Wear OS release signing certificate SHA-256 digests.
    private val TRUSTED_GOOGLE_CERT_SHA256: Set<String> = setOf(
        "f0fd6c5b410f25cb25c3b53346c8972fae30f8ee7411df910480ad6b2d60db83",
        "1975b2f17177bc89a5dff31f9e64a6cae281a53dc1d1d59b1d147fe1c82afa00",
        "38918a453d07199354f8b19af05ec6562ced5788", // legacy SHA-1 fallback ignored when hashing SHA-256
    )

    fun isTrustedPackageName(
        callerPackage: String,
        selfPackage: String,
    ): Boolean {
        if (callerPackage.isBlank()) return false
        if (callerPackage == selfPackage) return true
        return callerPackage in ALLOWED_EXTERNAL_PACKAGES
    }

    fun isTrustedCaller(
        context: Context,
        callerPackage: String,
        callerUid: Int = -1,
    ): Boolean {
        if (callerPackage == context.packageName) return true
        if (callerUid == Process.SYSTEM_UID || callerUid == Process.myUid()) return true
        if (!isTrustedPackageName(callerPackage, context.packageName)) return false

        return runCatching {
            val appInfo = context.packageManager.getApplicationInfo(callerPackage, 0)
            val flags = appInfo.flags
            val isSystemApp = (flags and ApplicationInfo.FLAG_SYSTEM) != 0 ||
                (flags and ApplicationInfo.FLAG_UPDATED_SYSTEM_APP) != 0
            if (isSystemApp) return@runCatching true

            val certHashes = extractSigningCertSha256(context.packageManager, callerPackage)
            certHashes.any { it in TRUSTED_GOOGLE_CERT_SHA256 }
        }.getOrDefault(false)
    }

    @Suppress("DEPRECATION")
    private fun extractSigningCertSha256(
        packageManager: PackageManager,
        packageName: String,
    ): List<String> {
        val signatures = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            val info = packageManager.getPackageInfo(
                packageName,
                PackageManager.GET_SIGNING_CERTIFICATES,
            )
            info.signingInfo?.apkContentsSigners?.toList().orEmpty()
        } else {
            val info = packageManager.getPackageInfo(packageName, PackageManager.GET_SIGNATURES)
            info.signatures?.toList().orEmpty()
        }
        val digest = MessageDigest.getInstance("SHA-256")
        return signatures.map { sig ->
            digest.reset()
            digest.digest(sig.toByteArray()).joinToString("") { "%02x".format(it) }
        }
    }
}
