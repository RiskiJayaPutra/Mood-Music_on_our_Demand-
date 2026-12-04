package com.mood.app.data.remote.update

import com.mood.app.BuildConfig
import com.mood.app.domain.diagnostics.AppDiagnosticLogger
import com.mood.app.domain.diagnostics.DiagnosticSeverity
import com.mood.app.domain.model.AppUpdateStatus
import com.mood.app.domain.repository.AppUpdateChecker
import java.net.URI
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import okhttp3.OkHttpClient
import okhttp3.Request

@Serializable
internal data class RemoteUpdateManifestDto(
    val versionCode: Int = 0,
    val versionName: String = "",
    val downloadUrl: String = "",
    val releaseNotes: String = "",
)

/**
 * Fetches a lightweight JSON manifest from [manifestUrl] to detect newer MOOD APK releases.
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
) : AppUpdateChecker {

    @Inject
    constructor(
        okHttpClient: OkHttpClient,
        json: Json,
        diagnosticLogger: AppDiagnosticLogger,
    ) : this(
        okHttpClient = okHttpClient,
        json = json,
        manifestUrl = BuildConfig.UPDATE_MANIFEST_URL,
        currentVersionCode = BuildConfig.VERSION_CODE,
        currentVersionName = BuildConfig.VERSION_NAME,
        diagnosticLogger = diagnosticLogger,
        allowCleartextForTesting = false,
    )

    override suspend fun checkForUpdate(): AppUpdateStatus {
        val trimmedUrl = manifestUrl.trim()
        if (trimmedUrl.isEmpty()) {
            return AppUpdateStatus.NotConfigured(
                currentVersionName = currentVersionName,
                currentVersionCode = currentVersionCode,
            )
        }

        if (!isAllowedManifestUrl(trimmedUrl, allowCleartextForTesting)) {
            return AppUpdateStatus.Error("URL manifest update tidak valid")
        }

        return withContext(Dispatchers.IO) {
            try {
                val request = Request.Builder()
                    .url(trimmedUrl)
                    .get()
                    .build()

                okHttpClient.newCall(request).execute().use { response ->
                    if (!response.isSuccessful) {
                        val msg = "Gagal memeriksa update (HTTP ${response.code})"
                        diagnosticLogger?.record(DiagnosticSeverity.WARN, TAG, msg)
                        return@withContext AppUpdateStatus.Error(msg)
                    }
                    val body = response.body?.string().orEmpty().trim()
                    if (body.isEmpty()) {
                        return@withContext AppUpdateStatus.Error("Manifest update kosong")
                    }
                    val dto = json.decodeFromString(RemoteUpdateManifestDto.serializer(), body)
                    if (dto.versionCode <= currentVersionCode) {
                        return@withContext AppUpdateStatus.UpToDate(
                            currentVersionName = currentVersionName,
                            currentVersionCode = currentVersionCode,
                        )
                    }
                    if (!isSecureHttpsUrl(dto.downloadUrl)) {
                        return@withContext AppUpdateStatus.Error("Tautan unduhan update tidak aman")
                    }
                    AppUpdateStatus.UpdateAvailable(
                        currentVersionName = currentVersionName,
                        currentVersionCode = currentVersionCode,
                        latestVersionName = dto.versionName.ifBlank { dto.versionCode.toString() },
                        latestVersionCode = dto.versionCode,
                        downloadUrl = dto.downloadUrl.trim(),
                        releaseNotes = dto.releaseNotes.trim(),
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

    private companion object {
        const val TAG = "AppUpdate"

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

        fun isSecureHttpsUrl(raw: String): Boolean {
            val trimmed = raw.trim()
            if (trimmed.isEmpty()) return false
            val uri = runCatching { URI(trimmed) }.getOrNull() ?: return false
            return uri.scheme.equals("https", ignoreCase = true) && !uri.host.isNullOrBlank()
        }
    }
}
