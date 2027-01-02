package com.mood.app.data.remote.update

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.provider.Settings
import androidx.core.content.FileProvider
import com.mood.app.data.remote.awaitCancellableResponse
import com.mood.app.di.ApplicationScope
import com.mood.app.di.MediaOkHttpClient
import com.mood.app.domain.diagnostics.AppDiagnosticLogger
import com.mood.app.domain.diagnostics.DiagnosticSeverity
import com.mood.app.domain.model.AppUpdateDownloadState
import com.mood.app.domain.model.AppUpdatePolicy
import com.mood.app.domain.model.AppUpdateStatus
import com.mood.app.domain.repository.AppUpdateInstaller
import dagger.hilt.android.qualifiers.ApplicationContext
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.IOException
import java.net.URI
import java.security.MessageDigest
import java.util.concurrent.atomic.AtomicReference
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.withContext
import okhttp3.Call
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response

/**
 * Downloads MOOD release APKs in-app on an optional process-lifetime scope with HTTPS host
 * enforcement, HTTP 206 `Range` resume for interrupted downloads, APK magic-byte validation,
 * full-file SHA-256 verification, and Android PackageInstaller handoff via FileProvider.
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
    private val backgroundScope: CoroutineScope? = null,
) : AppUpdateInstaller {

    @Inject
    constructor(
        @ApplicationContext context: Context,
        @MediaOkHttpClient okHttpClient: OkHttpClient,
        diagnosticLogger: AppDiagnosticLogger,
        @ApplicationScope applicationScope: CoroutineScope,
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
        backgroundScope = applicationScope,
    )

    private val _downloadState = MutableStateFlow<AppUpdateDownloadState>(AppUpdateDownloadState.Idle)
    override val downloadState: StateFlow<AppUpdateDownloadState> = _downloadState.asStateFlow()

    private val activeCall = AtomicReference<Call?>(null)
    private val activeJob = AtomicReference<Deferred<AppUpdateDownloadState>?>(null)

    private val noRedirectClient: OkHttpClient by lazy {
        okHttpClient.newBuilder()
            .followRedirects(false)
            .followSslRedirects(false)
            .build()
    }

    override fun supportsInAppDownload(update: AppUpdateStatus.UpdateAvailable): Boolean {
        val url = update.resolvedDirectApkUrl()
        val sha256 = update.sha256.trim()
        return url.isNotEmpty() &&
            isAllowedApkUrl(url, allowCleartextForTesting) &&
            AppUpdatePolicy.isValidSha256Hex(sha256)
    }

    override suspend fun downloadAndVerify(
        update: AppUpdateStatus.UpdateAvailable,
    ): AppUpdateDownloadState {
        val bgScope = backgroundScope ?: return executeDownloadAndVerify(update)
        while (true) {
            val existing = activeJob.get()
            if (existing != null && existing.isActive) {
                return existing.await()
            }
            val candidate = bgScope.async(Dispatchers.IO, start = CoroutineStart.LAZY) {
                executeDownloadAndVerify(update)
            }
            if (activeJob.compareAndSet(existing, candidate)) {
                return try {
                    candidate.start()
                    candidate.await()
                } finally {
                    activeJob.compareAndSet(candidate, null)
                }
            } else {
                candidate.cancel()
            }
        }
    }

    private suspend fun executeDownloadAndVerify(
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
        if (!AppUpdatePolicy.isValidSha256Hex(expectedSha256)) {
            val error = AppUpdateDownloadState.Error(
                message = "Berkas pembaruan tidak memiliki data keamanan yang valid. Coba unduh lewat browser.",
                fallbackUrl = fallbackUrl,
            )
            _downloadState.value = error
            return error
        }

        return withContext(Dispatchers.IO) {
            var partFile: File? = null
            var preservePartForResume = false
            try {
                if (!updatesDir.exists() && !updatesDir.mkdirs()) {
                    throw IOException("Gagal menyiapkan folder cache pembaruan")
                }

                val safeVersionCode = update.latestVersionCode.coerceAtLeast(0)
                val targetName = "mood-update-v$safeVersionCode.apk"
                val partName = "$targetName.part"
                cleanupStaleUpdates(updatesDir, keepFileNames = setOf(targetName, partName))

                val targetFile = File(updatesDir, targetName)
                partFile = File(updatesDir, partName)

                // Ensure resolved files stay strictly inside updatesDir
                val canonicalDir = updatesDir.canonicalPath
                if (!targetFile.canonicalPath.startsWith(canonicalDir + File.separator) ||
                    !partFile.canonicalPath.startsWith(canonicalDir + File.separator)
                ) {
                    throw SecurityException("Lokasi berkas pembaruan tidak aman")
                }

                // If a previously downloaded full APK for this exact version exists & matches SHA-256, reuse it!
                if (targetFile.exists() && targetFile.isFile && targetFile.length() > 4L) {
                    val existingHash = verifyFileIntegrityAndSha256(targetFile, expectedSha256)
                    if (existingHash != null) {
                        val ready = if (canInstallProvider()) {
                            AppUpdateDownloadState.ReadyToInstall(targetFile.absolutePath, existingHash)
                        } else {
                            AppUpdateDownloadState.NeedsInstallPermission(targetFile.absolutePath)
                        }
                        _downloadState.value = ready
                        return@withContext ready
                    } else {
                        targetFile.delete()
                    }
                }

                val existingPartBytes = if (partFile.exists() && partFile.isFile) {
                    partFile.length().takeIf { it in 1L until MAX_APK_BYTES } ?: run {
                        partFile.delete()
                        0L
                    }
                } else {
                    0L
                }

                _downloadState.value = AppUpdateDownloadState.Downloading(
                    downloadedBytes = existingPartBytes,
                    totalBytes = -1L,
                    percent = 0,
                )

                downloadWithResumeSupport(
                    directUrl = directUrl,
                    partFile = partFile,
                    resumeOffset = existingPartBytes,
                    allowRetryWithoutRange = true,
                )

                _downloadState.value = AppUpdateDownloadState.Verifying
                val actualSha256 = verifyFileIntegrityAndSha256(partFile, expectedSha256)
                if (actualSha256 == null) {
                    partFile.delete()
                    diagnosticLogger?.record(
                        DiagnosticSeverity.ERROR,
                        TAG,
                        "APK integrity/SHA-256 verification failed for v${update.latestVersionName}",
                    )
                    val mismatchError = AppUpdateDownloadState.Error(
                        message = "Verifikasi keamanan berkas gagal. Berkas dihapus otomatis.",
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
            } catch (ce: CancellationException) {
                partFile?.delete()
                _downloadState.value = AppUpdateDownloadState.Idle
                throw ce
            } catch (t: Throwable) {
                // Keep partial file on transient network IOException so the next retry resumes via HTTP 206.
                preservePartForResume = t is IOException &&
                    (partFile?.length() ?: 0L) in 4L until MAX_APK_BYTES &&
                    !t.message.orEmpty().contains("bukan paket APK", ignoreCase = true) &&
                    !t.message.orEmpty().contains("melebihi batas", ignoreCase = true)
                if (!preservePartForResume) {
                    partFile?.delete()
                }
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

    private suspend fun downloadWithResumeSupport(
        directUrl: String,
        partFile: File,
        resumeOffset: Long,
        allowRetryWithoutRange: Boolean,
    ) {
        var retryWithoutRange = false
        openValidatedResponse(directUrl, resumeOffset).use { response ->
            val finalUrl = response.request.url.toString()
            if (!isAllowedApkUrl(finalUrl, allowCleartextForTesting)) {
                throw SecurityException("Pengalihan unduhan ke domain tidak tepercaya ditolak")
            }

            if (response.code == 416 && resumeOffset > 0L && allowRetryWithoutRange) {
                retryWithoutRange = true
                return@use
            }

            if (!response.isSuccessful) {
                val errorMessage = if (response.code == 404) {
                    "Berkas pembaruan belum tersedia di server. Coba lagi sebentar atau unduh lewat browser."
                } else {
                    "Gagal mengunduh pembaruan dari server. Coba lagi sebentar."
                }
                throw IOException(errorMessage)
            }

            val isPartialResume = response.code == 206 && resumeOffset > 0L
            val body = response.body ?: throw IOException("Respons unduhan APK kosong")
            val contentLength = body.contentLength()
            val totalBytes = if (isPartialResume) {
                parseTotalBytesFromContentRange(response.header("Content-Range"))
                    ?: if (contentLength > 0L) resumeOffset + contentLength else -1L
            } else {
                contentLength
            }
            if (totalBytes > MAX_APK_BYTES) {
                throw IOException("Ukuran APK melebihi batas aman")
            }

            val buffer = ByteArray(DOWNLOAD_BUFFER_BYTES)
            var downloadedBytes = if (isPartialResume) resumeOffset else 0L
            var lastEmittedPercent = -1
            var lastEmitTimeMs = 0L

            FileOutputStream(partFile, isPartialResume).use { output ->
                body.byteStream().use { input ->
                    while (true) {
                        currentCoroutineContext().ensureActive()
                        val read = input.read(buffer)
                        if (read <= 0) break

                        downloadedBytes += read
                        if (downloadedBytes > MAX_APK_BYTES) {
                            throw IOException("Ukuran berkas APK melebihi batas aman")
                        }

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
        }
        if (retryWithoutRange) {
            partFile.delete()
            downloadWithResumeSupport(
                directUrl = directUrl,
                partFile = partFile,
                resumeOffset = 0L,
                allowRetryWithoutRange = false,
            )
        }
    }

    private suspend fun openValidatedResponse(
        initialUrl: String,
        resumeOffset: Long,
    ): Response {
        var currentUrl = initialUrl
        var redirectHops = 0
        while (true) {
            currentCoroutineContext().ensureActive()
            if (!isAllowedApkUrl(currentUrl, allowCleartextForTesting)) {
                throw SecurityException("Pengalihan unduhan ke domain tidak tepercaya ditolak")
            }
            val requestBuilder = Request.Builder()
                .url(currentUrl)
                .get()
            if (resumeOffset > 0L) {
                requestBuilder.header("Range", "bytes=$resumeOffset-")
            }

            val call = noRedirectClient.newCall(requestBuilder.build())
            activeCall.set(call)
            val response = call.awaitCancellableResponse()
            if (response.code in REDIRECT_STATUS_CODES) {
                val location = response.header("Location")?.trim()
                val resolvedRedirectUrl = location
                    ?.takeIf { it.isNotEmpty() }
                    ?.let { loc -> response.request.url.resolve(loc)?.toString() }
                response.close()
                if (resolvedRedirectUrl.isNullOrBlank()) {
                    throw IOException("Pengalihan unduhan APK tidak memiliki tujuan yang valid")
                }
                redirectHops++
                if (redirectHops > MAX_REDIRECT_HOPS) {
                    throw IOException("Terlalu banyak pengalihan unduhan APK")
                }
                if (!isAllowedApkUrl(resolvedRedirectUrl, allowCleartextForTesting)) {
                    throw SecurityException("Pengalihan unduhan ke domain tidak tepercaya ditolak")
                }
                currentUrl = resolvedRedirectUrl
                continue
            }
            return response
        }
    }

    /**
     * Validates APK ZIP magic header (`PK\x03\x04`) and computes full-file SHA-256, comparing
     * constant-time against [expectedSha256] (fail-closed: blank or invalid checksums are rejected).
     * Returns the verified hex digest or `null` if invalid/mismatched.
     */
    private fun verifyFileIntegrityAndSha256(file: File, expectedSha256: String): String? {
        if (!AppUpdatePolicy.isValidSha256Hex(expectedSha256)) {
            return null
        }
        if (!file.exists() || !file.isFile || file.length() < 4L || file.length() > MAX_APK_BYTES) {
            return null
        }
        val digest = MessageDigest.getInstance("SHA-256")
        val header = ByteArray(4)
        var headerRead = 0
        val buffer = ByteArray(DOWNLOAD_BUFFER_BYTES)
        FileInputStream(file).use { input ->
            while (true) {
                val read = input.read(buffer)
                if (read <= 0) break
                if (headerRead < 4) {
                    val copyLen = minOf(4 - headerRead, read)
                    System.arraycopy(buffer, 0, header, headerRead, copyLen)
                    headerRead += copyLen
                }
                digest.update(buffer, 0, read)
            }
        }
        if (headerRead < 4 || !isApkZipHeader(header)) {
            return null
        }
        val actualSha256 = digest.digest().joinToString("") { "%02x".format(it) }
        if (!constantTimeHexEquals(actualSha256, expectedSha256)) {
            return null
        }
        return actualSha256
    }

    override fun cancelDownload() {
        activeCall.getAndSet(null)?.cancel()
        activeJob.getAndSet(null)?.cancel()
        _downloadState.value = AppUpdateDownloadState.Idle
    }

    override fun resetState() {
        val current = _downloadState.value
        if (current !is AppUpdateDownloadState.Downloading && current !is AppUpdateDownloadState.Verifying) {
            _downloadState.value = AppUpdateDownloadState.Idle
        }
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

    private fun cleanupStaleUpdates(dir: File, keepFileNames: Set<String>) {
        dir.listFiles()?.forEach { child ->
            if (child.isFile &&
                child.name !in keepFileNames &&
                (child.name.endsWith(".apk") || child.name.endsWith(".part"))
            ) {
                child.delete()
            }
        }
    }

    internal companion object {
        const val TAG = "InAppApkUpdater"
        const val UPDATES_DIR_NAME = "updates"
        const val APK_MIME_TYPE = "application/vnd.android.package-archive"
        const val MAX_APK_BYTES = 150L * 1024L * 1024L
        private const val MAX_REDIRECT_HOPS = 5
        private val REDIRECT_STATUS_CODES = setOf(301, 302, 303, 307, 308)
        private const val DOWNLOAD_BUFFER_BYTES = 32 * 1024
        private const val PROGRESS_THROTTLE_MS = 120L

        fun parseTotalBytesFromContentRange(header: String?): Long? {
            if (header.isNullOrBlank()) return null
            val slashIdx = header.lastIndexOf('/')
            if (slashIdx < 0 || slashIdx == header.lastIndex) return null
            return header.substring(slashIdx + 1).trim().toLongOrNull()?.takeIf { it > 0L }
        }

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
