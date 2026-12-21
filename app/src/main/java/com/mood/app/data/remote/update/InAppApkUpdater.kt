package com.mood.app.data.remote.update

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.provider.Settings
import androidx.core.content.FileProvider
import com.mood.app.di.MediaOkHttpClient
import com.mood.app.domain.diagnostics.AppDiagnosticLogger
import com.mood.app.domain.diagnostics.DiagnosticSeverity
import com.mood.app.domain.model.AppUpdateDownloadState
import com.mood.app.domain.model.AppUpdatePolicy
import com.mood.app.domain.model.AppUpdateStatus
import com.mood.app.domain.repository.AppUpdateInstaller
import dagger.hilt.android.qualifiers.ApplicationContext
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.net.URI
import java.security.MessageDigest
import java.util.concurrent.atomic.AtomicReference
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.withContext
import okhttp3.Call
import okhttp3.OkHttpClient
import okhttp3.Request

/**
 * Downloads MOOD release APKs in-app with HTTPS host enforcement, APK magic-byte validation,
 * streaming SHA-256 verification, and Android PackageInstaller handoff via FileProvider.
 */
@Singleton
class InAppApkUpdater internal constructor(
    private val okHttpClient: OkHttpClient,
    private val updatesDir: File,
    private val canInstallProvider: () -> Boolean,
    private val launchInstallerAction: (File) -> Boolean,
    private val openUnknownSourcesAction: () -> Boolean,
    private val diagnosticLogger: AppDiagnosticLogger? = null,
    private val allowCleartextForTesting: Boolean = false,
) : AppUpdateInstaller {

    @Inject
    constructor(
        @ApplicationContext context: Context,
        @MediaOkHttpClient okHttpClient: OkHttpClient,
        diagnosticLogger: AppDiagnosticLogger,
    ) : this(
        okHttpClient = okHttpClient,
        updatesDir = File(context.cacheDir, UPDATES_DIR_NAME),
        canInstallProvider = {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                context.packageManager.canRequestPackageInstalls()
            } else {
                true
            }
        },
        launchInstallerAction = { apkFile -> launchApkInstaller(context, apkFile) },
        openUnknownSourcesAction = { openInstallPermissionSettings(context) },
        diagnosticLogger = diagnosticLogger,
        allowCleartextForTesting = false,
    )

    private val _downloadState = MutableStateFlow<AppUpdateDownloadState>(AppUpdateDownloadState.Idle)
    override val downloadState: StateFlow<AppUpdateDownloadState> = _downloadState.asStateFlow()

    private val activeCall = AtomicReference<Call?>(null)

    override fun supportsInAppDownload(update: AppUpdateStatus.UpdateAvailable): Boolean {
        val url = update.resolvedDirectApkUrl()
        return url.isNotEmpty() && isAllowedApkUrl(url, allowCleartextForTesting)
    }

    override suspend fun downloadAndVerify(
        update: AppUpdateStatus.UpdateAvailable,
    ): AppUpdateDownloadState {
        val directUrl = update.resolvedDirectApkUrl()
        val fallbackUrl = update.downloadUrl.trim().ifBlank { directUrl }
        if (directUrl.isEmpty() || !isAllowedApkUrl(directUrl, allowCleartextForTesting)) {
            val error = AppUpdateDownloadState.Error(
                message = "Tautan APK langsung belum tersedia. Gunakan browser untuk mengunduh.",
                fallbackUrl = fallbackUrl,
            )
            _downloadState.value = error
            return error
        }

        val expectedSha256 = update.sha256.trim().lowercase()
        if (expectedSha256.isNotEmpty() && !AppUpdatePolicy.isValidSha256Hex(expectedSha256)) {
            val error = AppUpdateDownloadState.Error(
                message = "Checksum SHA-256 pada manifest tidak valid.",
                fallbackUrl = fallbackUrl,
            )
            _downloadState.value = error
            return error
        }

        return withContext(Dispatchers.IO) {
            var partFile: File? = null
            try {
                if (!updatesDir.exists() && !updatesDir.mkdirs()) {
                    throw IOException("Gagal menyiapkan folder cache pembaruan")
                }
                cleanupStaleUpdates(updatesDir)

                val safeVersionCode = update.latestVersionCode.coerceAtLeast(0)
                val targetFile = File(updatesDir, "mood-update-v$safeVersionCode.apk")
                partFile = File(updatesDir, "mood-update-v$safeVersionCode.apk.part")

                // Ensure resolved files stay strictly inside updatesDir
                val canonicalDir = updatesDir.canonicalPath
                if (!targetFile.canonicalPath.startsWith(canonicalDir + File.separator) ||
                    !partFile.canonicalPath.startsWith(canonicalDir + File.separator)
                ) {
                    throw SecurityException("Lokasi berkas pembaruan tidak aman")
                }

                _downloadState.value = AppUpdateDownloadState.Downloading(
                    downloadedBytes = 0L,
                    totalBytes = -1L,
                    percent = 0,
                )

                val request = Request.Builder()
                    .url(directUrl)
                    .get()
                    .build()

                val call = okHttpClient.newCall(request)
                activeCall.set(call)

                call.execute().use { response ->
                    val finalUrl = response.request.url.toString()
                    if (!isAllowedApkUrl(finalUrl, allowCleartextForTesting)) {
                        throw SecurityException("Pengalihan unduhan ke domain tidak tepercaya ditolak")
                    }
                    if (!response.isSuccessful) {
                        throw IOException("Server menolak unduhan (HTTP ${response.code})")
                    }
                    val body = response.body ?: throw IOException("Respons unduhan APK kosong")
                    val totalBytes = body.contentLength()
                    if (totalBytes > MAX_APK_BYTES) {
                        throw IOException("Ukuran APK melebihi batas aman")
                    }

                    val digest = MessageDigest.getInstance("SHA-256")
                    val buffer = ByteArray(DOWNLOAD_BUFFER_BYTES)
                    var downloadedBytes = 0L
                    var lastEmittedPercent = -1
                    var lastEmitTimeMs = 0L
                    val headerBytes = ByteArray(4)
                    var headerRead = 0

                    FileOutputStream(partFile).use { output ->
                        body.byteStream().use { input ->
                            while (true) {
                                ensureActive()
                                val read = input.read(buffer)
                                if (read <= 0) break

                                if (headerRead < 4) {
                                    val copyLen = minOf(4 - headerRead, read)
                                    System.arraycopy(buffer, 0, headerBytes, headerRead, copyLen)
                                    headerRead += copyLen
                                }

                                downloadedBytes += read
                                if (downloadedBytes > MAX_APK_BYTES) {
                                    throw IOException("Ukuran berkas APK melebihi batas aman")
                                }

                                digest.update(buffer, 0, read)
                                output.write(buffer, 0, read)

                                val percent = if (totalBytes > 0L) {
                                    ((downloadedBytes * 100L) / totalBytes).toInt().coerceIn(0, 100)
                                } else {
                                    -1
                                }
                                val now = System.currentTimeMillis()
                                if (percent != lastEmittedPercent || now - lastEmitTimeMs >= PROGRESS_THROTTLE_MS) {
                                    lastEmittedPercent = percent
                                    lastEmitTimeMs = now
                                    _downloadState.value = AppUpdateDownloadState.Downloading(
                                        downloadedBytes = downloadedBytes,
                                        totalBytes = totalBytes,
                                        percent = percent,
                                    )
                                }
                            }
                        }
                        output.flush()
                    }

                    if (headerRead < 4 || !isApkZipHeader(headerBytes)) {
                        throw IOException("Berkas yang diunduh bukan paket APK yang valid")
                    }

                    _downloadState.value = AppUpdateDownloadState.Verifying
                    val actualSha256 = digest.digest().joinToString("") { "%02x".format(it) }
                    if (expectedSha256.isNotEmpty() && !constantTimeHexEquals(actualSha256, expectedSha256)) {
                        partFile.delete()
                        diagnosticLogger?.record(
                            DiagnosticSeverity.ERROR,
                            TAG,
                            "APK SHA-256 mismatch for v${update.latestVersionName}",
                        )
                        val mismatchError = AppUpdateDownloadState.Error(
                            message = "Verifikasi keamanan SHA-256 gagal. Berkas dihapus otomatis.",
                            fallbackUrl = fallbackUrl,
                        )
                        _downloadState.value = mismatchError
                        return@withContext mismatchError
                    }

                    if (targetFile.exists()) {
                        targetFile.delete()
                    }
                    if (!partFile.renameTo(targetFile)) {
                        partFile.copyTo(targetFile, overwrite = true)
                        partFile.delete()
                    }

                    val nextState = if (canInstallProvider()) {
                        AppUpdateDownloadState.ReadyToInstall(
                            apkFilePath = targetFile.absolutePath,
                            verifiedSha256 = actualSha256,
                        )
                    } else {
                        AppUpdateDownloadState.NeedsInstallPermission(
                            apkFilePath = targetFile.absolutePath,
                        )
                    }
                    _downloadState.value = nextState
                    nextState
                }
            } catch (ce: CancellationException) {
                partFile?.delete()
                _downloadState.value = AppUpdateDownloadState.Idle
                throw ce
            } catch (t: Throwable) {
                partFile?.delete()
                val msg = t.message?.takeIf { it.isNotBlank() } ?: "Gagal mengunduh pembaruan APK"
                diagnosticLogger?.record(DiagnosticSeverity.WARN, TAG, msg)
                val error = AppUpdateDownloadState.Error(
                    message = msg,
                    fallbackUrl = fallbackUrl,
                )
                _downloadState.value = error
                error
            } finally {
                activeCall.set(null)
            }
        }
    }

    override fun cancelDownload() {
        activeCall.getAndSet(null)?.cancel()
        _downloadState.value = AppUpdateDownloadState.Idle
    }

    override fun resetState() {
        activeCall.getAndSet(null)?.cancel()
        _downloadState.value = AppUpdateDownloadState.Idle
    }

    override fun canInstallPackages(): Boolean = canInstallProvider()

    override fun launchInstaller(apkFilePath: String): Boolean {
        val file = File(apkFilePath)
        if (!file.exists() || !file.isFile) return false
        val canonicalDir = runCatching { updatesDir.canonicalPath }.getOrNull() ?: return false
        val canonicalFile = runCatching { file.canonicalPath }.getOrNull() ?: return false
        if (!canonicalFile.startsWith(canonicalDir + File.separator)) return false
        if (!canInstallProvider()) {
            _downloadState.value = AppUpdateDownloadState.NeedsInstallPermission(apkFilePath)
            return false
        }
        return launchInstallerAction(file)
    }

    override fun openUnknownSourcesSettings(): Boolean = openUnknownSourcesAction()

    private fun cleanupStaleUpdates(dir: File) {
        dir.listFiles()?.forEach { child ->
            if (child.isFile && (child.name.endsWith(".apk") || child.name.endsWith(".part"))) {
                child.delete()
            }
        }
    }

    internal companion object {
        const val TAG = "InAppApkUpdater"
        const val UPDATES_DIR_NAME = "updates"
        const val APK_MIME_TYPE = "application/vnd.android.package-archive"
        const val MAX_APK_BYTES = 150L * 1024L * 1024L
        private const val DOWNLOAD_BUFFER_BYTES = 32 * 1024
        private const val PROGRESS_THROTTLE_MS = 120L

        fun isAllowedApkUrl(raw: String, allowCleartextForTesting: Boolean): Boolean {
            val trimmed = raw.trim()
            if (trimmed.isEmpty()) return false
            val uri = runCatching { URI(trimmed) }.getOrNull() ?: return false
            val scheme = uri.scheme?.lowercase() ?: return false
            val host = uri.host?.lowercase()?.takeIf { it.isNotBlank() } ?: return false
            if (scheme == "http") {
                return allowCleartextForTesting
            }
            if (scheme != "https") return false
            return host in OkHttpAppUpdateChecker.TRUSTED_DOWNLOAD_HOSTS
        }

        fun isApkZipHeader(bytes: ByteArray): Boolean {
            return bytes.size >= 4 &&
                bytes[0] == 0x50.toByte() &&
                bytes[1] == 0x4B.toByte() &&
                bytes[2] == 0x03.toByte() &&
                bytes[3] == 0x04.toByte()
        }

        fun constantTimeHexEquals(a: String, b: String): Boolean {
            return MessageDigest.isEqual(
                a.lowercase().toByteArray(Charsets.UTF_8),
                b.lowercase().toByteArray(Charsets.UTF_8),
            )
        }

        private fun launchApkInstaller(context: Context, apkFile: File): Boolean =
            runCatching {
                val apkUri = FileProvider.getUriForFile(
                    context,
                    "${context.packageName}.fileprovider",
                    apkFile,
                )
                val installIntent = Intent(Intent.ACTION_VIEW).apply {
                    setDataAndType(apkUri, APK_MIME_TYPE)
                    addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                }
                context.startActivity(installIntent)
                true
            }.getOrDefault(false)

        private fun openInstallPermissionSettings(context: Context): Boolean =
            runCatching {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                    val intent = Intent(
                        Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
                        Uri.parse("package:${context.packageName}"),
                    ).apply {
                        addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                    }
                    context.startActivity(intent)
                    true
                } else {
                    false
                }
            }.getOrDefault(false)
    }
}
