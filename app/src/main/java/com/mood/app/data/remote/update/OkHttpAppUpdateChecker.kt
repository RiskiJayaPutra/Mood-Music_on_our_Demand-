package com.mood.app.data.remote.update

import com.google.firebase.firestore.FirebaseFirestore
import com.mood.app.BuildConfig
import com.mood.app.data.remote.awaitCancellableResponse
import com.mood.app.data.remote.youtube.StreamItagConfigRegistry
import com.mood.app.di.MediaOkHttpClient
import com.mood.app.domain.diagnostics.AppDiagnosticLogger
import com.mood.app.domain.diagnostics.DiagnosticSeverity
import com.mood.app.domain.model.AppUpdatePolicy
import com.mood.app.domain.model.AppUpdateStatus
import com.mood.app.domain.repository.AppUpdateChecker
import java.net.URI
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.tasks.await
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import okhttp3.OkHttpClient
import okhttp3.Request

@Serializable
internal data class RemoteStreamConfigDto(
    val dataSaverItags: List<Int> = emptyList(),
    val highQualityItags: List<Int> = emptyList(),
)

@Serializable
internal data class RemoteUpdateManifestDto(
    val versionCode: Int = 0,
    val versionName: String = "",
    val downloadUrl: String = "",
    val apkUrl: String = "",
    val sha256: String = "",
    val releaseNotes: String = "",
    val minRequiredVersionCode: Int = 0,
    val mandatory: Boolean = false,
    val title: String = "",
    val message: String = "",
    val streamConfig: RemoteStreamConfigDto? = null,
)

/**
 * Fetches a lightweight JSON manifest from [manifestUrl] and optionally checks Cloud Firestore
 * (`app_config/release`) to detect newer MOOD APK releases and enforce mandatory updates.
 */
@Singleton
class OkHttpAppUpdateChecker(
    private val okHttpClient: OkHttpClient,
    private val json: Json,
    private val manifestUrl: String,
    private val currentVersionCode: Int,
    private val currentVersionName: String,
    private val diagnosticLogger: AppDiagnosticLogger? = null,
    private val allowCleartextForTesting: Boolean = false,
    private val firestore: FirebaseFirestore? = null,
) : AppUpdateChecker {

    @Inject
    constructor(
        @MediaOkHttpClient okHttpClient: OkHttpClient,
        json: Json,
        diagnosticLogger: AppDiagnosticLogger,
        firestore: FirebaseFirestore,
    ) : this(
        okHttpClient = okHttpClient,
        json = json,
        manifestUrl = BuildConfig.UPDATE_MANIFEST_URL,
        currentVersionCode = BuildConfig.VERSION_CODE,
        currentVersionName = BuildConfig.VERSION_NAME,
        diagnosticLogger = diagnosticLogger,
        allowCleartextForTesting = false,
        firestore = firestore,
    )

    override suspend fun checkForUpdate(): AppUpdateStatus {
        val trimmedUrl = manifestUrl.trim()
        if (trimmedUrl.isEmpty() && firestore == null) {
            return AppUpdateStatus.NotConfigured(
                currentVersionName = currentVersionName,
                currentVersionCode = currentVersionCode,
            )
        }

        val httpStatus: AppUpdateStatus? = if (trimmedUrl.isEmpty()) {
            null
        } else {
            checkHttpManifest(trimmedUrl)
        }

        val firestoreUpdate = checkFirestoreReleaseConfig(trimmedUrl)

        val httpUpdate = httpStatus as? AppUpdateStatus.UpdateAvailable
        val mergedUpdate = mergeUpdateCandidates(
            currentVersionCode = currentVersionCode,
            httpUpdate = httpUpdate,
            firestoreUpdate = firestoreUpdate,
        )
        if (mergedUpdate != null) {
            return mergedUpdate
        }

        return httpStatus ?: AppUpdateStatus.NotConfigured(
            currentVersionName = currentVersionName,
            currentVersionCode = currentVersionCode,
        )
    }

    private suspend fun checkHttpManifest(trimmedUrl: String): AppUpdateStatus {
        if (!isAllowedManifestUrl(trimmedUrl, allowCleartextForTesting)) {
            return AppUpdateStatus.Error("URL manifest update tidak valid")
        }

        return withContext(Dispatchers.IO) {
            try {
                val request = Request.Builder()
                    .url(trimmedUrl)
                    .get()
                    .build()

                okHttpClient.newCall(request).awaitCancellableResponse().use { response ->
                    if (!response.isSuccessful) {
                        val msg = "Gagal memeriksa update (HTTP ${response.code})"
                        diagnosticLogger?.record(DiagnosticSeverity.WARN, TAG, msg)
                        return@withContext AppUpdateStatus.Error(msg)
                    }
                    val rawBody = response.body
                        ?: return@withContext AppUpdateStatus.Error("Manifest update kosong")
                    val body = readBoundedUtf8(rawBody.byteStream(), MAX_MANIFEST_BYTES).trim()
                    if (body.isEmpty()) {
                        return@withContext AppUpdateStatus.Error("Manifest update kosong")
                    }
                    val dto = json.decodeFromString(RemoteUpdateManifestDto.serializer(), body)
                    dto.streamConfig?.let { streamCfg ->
                        StreamItagConfigRegistry.applyOverrides(
                            dataSaverItags = streamCfg.dataSaverItags,
                            highQualityItags = streamCfg.highQualityItags,
                        )
                    }
                    if (dto.versionCode <= currentVersionCode) {
                        return@withContext AppUpdateStatus.UpToDate(
                            currentVersionName = currentVersionName,
                            currentVersionCode = currentVersionCode,
                        )
                    }
                    if (!isTrustedDownloadUrl(dto.downloadUrl, trimmedUrl)) {
                        return@withContext AppUpdateStatus.Error("Tautan unduhan update tidak aman")
                    }
                    val rawSha256 = dto.sha256.trim().lowercase()
                    val hasInvalidSha256 = rawSha256.isNotEmpty() && !AppUpdatePolicy.isValidSha256Hex(rawSha256)
                    if (hasInvalidSha256) {
                        diagnosticLogger?.record(
                            DiagnosticSeverity.WARN,
                            TAG,
                            "Checksum SHA-256 pada manifest tidak valid; unduhan APK in-app dinonaktifkan",
                        )
                    }
                    val sanitizedSha256 = if (!hasInvalidSha256 && rawSha256.isNotEmpty()) rawSha256 else ""
                    val sanitizedApkUrl = if (hasInvalidSha256) {
                        ""
                    } else {
                        dto.apkUrl.trim().takeIf { raw ->
                            raw.isNotEmpty() && isTrustedDownloadUrl(raw, trimmedUrl)
                        }.orEmpty()
                    }
                    val isMandatory = AppUpdatePolicy.isMandatoryUpdate(
                        currentVersionCode = currentVersionCode,
                        latestVersionCode = dto.versionCode,
                        minRequiredVersionCode = dto.minRequiredVersionCode,
                        mandatoryFlag = dto.mandatory,
                    )
                    AppUpdateStatus.UpdateAvailable(
                        currentVersionName = currentVersionName,
                        currentVersionCode = currentVersionCode,
                        latestVersionName = dto.versionName.ifBlank { dto.versionCode.toString() },
                        latestVersionCode = dto.versionCode,
                        downloadUrl = dto.downloadUrl.trim(),
                        releaseNotes = dto.releaseNotes.trim(),
                        minRequiredVersionCode = dto.minRequiredVersionCode,
                        isMandatory = isMandatory,
                        title = dto.title.trim(),
                        message = dto.message.trim(),
                        apkUrl = sanitizedApkUrl,
                        sha256 = sanitizedSha256,
                    )
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (t: Throwable) {
                val msg = t.message?.takeIf { it.isNotBlank() } ?: "Gagal terhubung ke server update"
                diagnosticLogger?.record(DiagnosticSeverity.WARN, TAG, msg)
                AppUpdateStatus.Error(msg)
            }
        }
    }

    private suspend fun checkFirestoreReleaseConfig(
        manifestUrl: String,
    ): AppUpdateStatus.UpdateAvailable? {
        val db = firestore ?: return null
        return try {
            val snapshot = withTimeoutOrNull(FIRESTORE_CHECK_TIMEOUT_MS) {
                db.collection(COLLECTION_APP_CONFIG)
                    .document(DOCUMENT_RELEASE)
                    .get()
                    .await()
            } ?: return null

            if (!snapshot.exists()) return null

            val versionCode = (snapshot.getLong("versionCode") ?: return null).toInt()
            if (versionCode <= currentVersionCode) return null

            val downloadUrl = snapshot.getString("downloadUrl")?.trim().orEmpty()
            if (!isTrustedDownloadUrl(downloadUrl, manifestUrl)) {
                diagnosticLogger?.record(
                    DiagnosticSeverity.WARN,
                    TAG,
                    "Tautan unduhan pada Firestore app_config/release tidak aman",
                )
                return null
            }

            val versionName = snapshot.getString("versionName")?.trim().orEmpty()
                .ifBlank { versionCode.toString() }
            val minRequiredVersionCode = (snapshot.getLong("minRequiredVersionCode") ?: 0L).toInt()
            val mandatoryFlag = snapshot.getBoolean("mandatory") ?: false
            val title = snapshot.getString("title")?.trim().orEmpty()
            val message = snapshot.getString("message")?.trim().orEmpty()
            val releaseNotes = snapshot.getString("releaseNotes")?.trim().orEmpty()
            val rawApkUrl = snapshot.getString("apkUrl")?.trim().orEmpty()
            val rawSha256 = snapshot.getString("sha256")?.trim()?.lowercase().orEmpty()
            val hasInvalidSha256 = rawSha256.isNotEmpty() && !AppUpdatePolicy.isValidSha256Hex(rawSha256)
            if (hasInvalidSha256) {
                diagnosticLogger?.record(
                    DiagnosticSeverity.WARN,
                    TAG,
                    "Checksum SHA-256 pada Firestore app_config/release tidak valid; unduhan APK in-app dinonaktifkan",
                )
            }
            val sanitizedSha256 = if (!hasInvalidSha256 && rawSha256.isNotEmpty()) rawSha256 else ""
            val sanitizedApkUrl = if (hasInvalidSha256) {
                ""
            } else {
                rawApkUrl.takeIf { it.isNotEmpty() && isTrustedDownloadUrl(it, manifestUrl) }.orEmpty()
            }
            val isMandatory = AppUpdatePolicy.isMandatoryUpdate(
                currentVersionCode = currentVersionCode,
                latestVersionCode = versionCode,
                minRequiredVersionCode = minRequiredVersionCode,
                mandatoryFlag = mandatoryFlag,
            )

            AppUpdateStatus.UpdateAvailable(
                currentVersionName = currentVersionName,
                currentVersionCode = currentVersionCode,
                latestVersionName = versionName,
                latestVersionCode = versionCode,
                downloadUrl = downloadUrl,
                releaseNotes = releaseNotes,
                minRequiredVersionCode = minRequiredVersionCode,
                isMandatory = isMandatory,
                title = title,
                message = message,
                apkUrl = sanitizedApkUrl,
                sha256 = sanitizedSha256,
            )
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Throwable) {
            // Ignore Firestore permission/network/offline errors so HTTP manifest remains resilient.
            null
        }
    }

    internal companion object {
        const val TAG = "AppUpdate"
        const val MAX_MANIFEST_BYTES = 64 * 1024
        const val FIRESTORE_CHECK_TIMEOUT_MS = 4_000L
        const val COLLECTION_APP_CONFIG = "app_config"
        const val DOCUMENT_RELEASE = "release"

        val TRUSTED_DOWNLOAD_HOSTS: Set<String> = setOf(
            "github.com",
            "objects.githubusercontent.com",
            "release-assets.githubusercontent.com",
            "raw.githubusercontent.com",
        )

        fun mergeUpdateCandidates(
            currentVersionCode: Int,
            httpUpdate: AppUpdateStatus.UpdateAvailable?,
            firestoreUpdate: AppUpdateStatus.UpdateAvailable?,
        ): AppUpdateStatus.UpdateAvailable? {
            if (httpUpdate == null) return firestoreUpdate
            if (firestoreUpdate == null) return httpUpdate

            val primary = when {
                firestoreUpdate.latestVersionCode > httpUpdate.latestVersionCode -> firestoreUpdate
                httpUpdate.latestVersionCode > firestoreUpdate.latestVersionCode -> httpUpdate
                firestoreUpdate.isMandatory && !httpUpdate.isMandatory -> firestoreUpdate
                httpUpdate.isMandatory && !firestoreUpdate.isMandatory -> httpUpdate
                else -> firestoreUpdate
            }
            val secondary = if (primary === firestoreUpdate) httpUpdate else firestoreUpdate

            val mergedMinRequired = maxOf(
                httpUpdate.minRequiredVersionCode,
                firestoreUpdate.minRequiredVersionCode,
            )
            val mergedMandatory = httpUpdate.isMandatory ||
                firestoreUpdate.isMandatory ||
                AppUpdatePolicy.isMandatoryUpdate(
                    currentVersionCode = currentVersionCode,
                    latestVersionCode = primary.latestVersionCode,
                    minRequiredVersionCode = mergedMinRequired,
                    mandatoryFlag = false,
                )

            val sameVersionSecondary = secondary.takeIf { it.latestVersionCode == primary.latestVersionCode }
            return primary.copy(
                minRequiredVersionCode = mergedMinRequired,
                isMandatory = mergedMandatory,
                title = primary.title.ifBlank { secondary.title },
                message = primary.message.ifBlank { secondary.message },
                releaseNotes = primary.releaseNotes.ifBlank { secondary.releaseNotes },
                apkUrl = primary.apkUrl.ifBlank { sameVersionSecondary?.apkUrl.orEmpty() },
                sha256 = primary.sha256.ifBlank { sameVersionSecondary?.sha256.orEmpty() },
            )
        }

        fun readBoundedUtf8(stream: java.io.InputStream, maxBytes: Int): String {
            val buffer = ByteArray(4096)
            val out = java.io.ByteArrayOutputStream()
            var total = 0
            while (true) {
                val read = stream.read(buffer)
                if (read <= 0) break
                total += read
                if (total > maxBytes) {
                    throw java.io.IOException("Ukuran manifest update terlalu besar")
                }
                out.write(buffer, 0, read)
            }
            return out.toString(Charsets.UTF_8.name())
        }

        fun isAllowedManifestUrl(raw: String, allowCleartextForTesting: Boolean): Boolean {
            val uri = runCatching { URI(raw) }.getOrNull() ?: return false
            val scheme = uri.scheme?.lowercase() ?: return false
            val host = uri.host?.lowercase() ?: return false
            if (host.isBlank()) return false
            return when (scheme) {
                "https" -> true
                "http" -> allowCleartextForTesting
                else -> false
            }
        }

        fun isTrustedDownloadUrl(raw: String, manifestUrl: String): Boolean {
            val trimmed = raw.trim()
            if (trimmed.isEmpty()) return false
            val uri = runCatching { URI(trimmed) }.getOrNull() ?: return false
            if (!uri.scheme.equals("https", ignoreCase = true)) return false
            val host = uri.host?.lowercase()?.takeIf { it.isNotBlank() } ?: return false
            if (host in TRUSTED_DOWNLOAD_HOSTS) return true
            if (manifestUrl.isBlank()) return false
            val manifestHost = runCatching { URI(manifestUrl).host?.lowercase() }.getOrNull()
            return manifestHost != null && host == manifestHost
        }
    }
}
