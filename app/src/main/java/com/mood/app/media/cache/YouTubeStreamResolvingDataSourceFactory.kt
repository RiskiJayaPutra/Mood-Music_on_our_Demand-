package com.mood.app.media.cache

import android.net.Uri
import androidx.annotation.OptIn
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.HttpDataSource
import androidx.media3.datasource.TransferListener
import com.mood.app.data.remote.youtube.YouTubeAudioStreamResolver
import com.mood.app.data.remote.youtube.YouTubeMapper
import com.mood.app.domain.diagnostics.AppDiagnosticLogger
import com.mood.app.domain.diagnostics.DiagnosticSeverity
import java.io.IOException
import java.net.SocketTimeoutException
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Media3 [DataSource.Factory] that lazily resolves canonical YouTube watch URLs into fresh
 * progressive audio stream URLs and automatically invalidates + retries once when an IP-bound,
 * expired, or transiently failing CDN URL returns HTTP 403 / 410 / 503 or [SocketTimeoutException]
 * (e.g. after switching Wi-Fi <-> cellular or during a CDN edge stall on seek).
 */
@OptIn(UnstableApi::class)
@Singleton
class YouTubeStreamResolvingDataSourceFactory @Inject constructor(
    private val streamResolver: YouTubeAudioStreamResolver,
    private val diagnosticLogger: AppDiagnosticLogger? = null,
) {
    constructor(streamResolver: YouTubeAudioStreamResolver) : this(
        streamResolver = streamResolver,
        diagnosticLogger = null,
    )

    fun wrap(
        delegate: DataSource.Factory,
        onStreamCacheEvict: ((cacheKey: String) -> Unit)? = null,
    ): DataSource.Factory =
        DataSource.Factory {
            var resolvingRef: YouTubeResolvingDataSource? = null
            val chunkedUpstream = YouTubeChunkedRangeDataSource(
                upstream = delegate.createDataSource(),
                chunkSizeBytes = YouTubeChunkedRangeDataSource.DEFAULT_CHUNK_SIZE_BYTES,
                initialChunkSizeBytes = YouTubeChunkedRangeDataSource.DEFAULT_INITIAL_CHUNK_SIZE_BYTES,
                onChunkRetryRefreshUri = { failedUri, _ ->
                    resolvingRef?.refreshActiveWatchUri(failedUri)
                },
            )
            YouTubeResolvingDataSource(
                upstream = chunkedUpstream,
                streamResolver = streamResolver,
                onStreamCacheEvict = onStreamCacheEvict,
                diagnosticLogger = diagnosticLogger,
            ).also { resolvingRef = it }
        }
}

@OptIn(UnstableApi::class)
internal class YouTubeResolvingDataSource(
    private val upstream: DataSource,
    private val streamResolver: YouTubeAudioStreamResolver,
    private val onStreamCacheEvict: ((cacheKey: String) -> Unit)? = null,
    private val diagnosticLogger: AppDiagnosticLogger? = null,
) : DataSource {

    @Volatile
    private var lastRawWatchUrl: String? = null

    override fun addTransferListener(transferListener: TransferListener) {
        upstream.addTransferListener(transferListener)
    }

    override fun open(dataSpec: DataSpec): Long {
        val rawUri = dataSpec.uri.toString()
        if (!YouTubeMapper.isYouTubeWatchUrl(rawUri)) {
            lastRawWatchUrl = null
            return upstream.open(dataSpec)
        }

        lastRawWatchUrl = rawUri
        val canSwitchAlternateStream = dataSpec.position == 0L
        val firstRoundCandidates = resolveCandidateUrlsWithExtractionRetry(rawUri)
            .take(if (canSwitchAlternateStream) MAX_CANDIDATES_FIRST_ROUND else 1)

        var lastRetryableError: IOException? = null
        val triedUrls = LinkedHashSet<String>()

        for ((index, candidateUrl) in firstRoundCandidates.withIndex()) {
            triedUrls.add(candidateUrl)
            val candidateSpec = buildSpecForUrl(dataSpec, candidateUrl)
            try {
                val opened = upstream.open(candidateSpec)
                if (index > 0) {
                    evictCacheKeyIfPresent(dataSpec)
                    recordStreamEvent(
                        severity = DiagnosticSeverity.WARN,
                        rawUri = rawUri,
                        candidateUrl = candidateUrl,
                        detail = "failover_succeeded attempt=${index + 1}",
                    )
                }
                return opened
            } catch (error: IOException) {
                if (!isRetryableOpenError(error)) {
                    throw error
                }
                runCatching { upstream.close() }
                recordStreamEvent(
                    severity = DiagnosticSeverity.WARN,
                    rawUri = rawUri,
                    candidateUrl = candidateUrl,
                    detail = "retryable_open_error code=${httpCodeOrType(error)} attempt=${index + 1}",
                )
                if (canSwitchAlternateStream) {
                    streamResolver.markStreamUrlFailed(rawUri, candidateUrl)
                }
                lastRetryableError = error
            }
        }

        // All first-round candidates failed with a retryable error: invalidate, re-extract once,
        // and try fresh stream URLs (avoiding already-failed URLs when alternatives exist).
        evictCacheKeyIfPresent(dataSpec)
        streamResolver.invalidate(rawUri)
        val freshCandidates = resolveCandidateUrlsOrThrow(rawUri)
        val prioritizedFresh = freshCandidates.filterNot { it in triedUrls }
            .ifEmpty { freshCandidates }
            .take(if (canSwitchAlternateStream) MAX_CANDIDATES_SECOND_ROUND else 1)

        for (freshUrl in prioritizedFresh) {
            val freshSpec = buildSpecForUrl(dataSpec, freshUrl)
            try {
                return upstream.open(freshSpec)
            } catch (error: IOException) {
                if (!isRetryableOpenError(error)) {
                    throw error
                }
                runCatching { upstream.close() }
                if (canSwitchAlternateStream) {
                    streamResolver.markStreamUrlFailed(rawUri, freshUrl)
                }
                lastRetryableError = error
            }
        }

        throw lastRetryableError ?: IOException("Unable to open resolved YouTube audio stream for $rawUri")
    }

    internal fun refreshActiveWatchUri(failedUri: Uri? = null): Uri? {
        val rawWatchUrl = lastRawWatchUrl ?: return null
        val failedUrl = failedUri?.toString()
        if (!failedUrl.isNullOrBlank()) {
            streamResolver.markStreamUrlFailed(rawWatchUrl, failedUrl)
        }
        streamResolver.invalidate(rawWatchUrl)
        return try {
            val candidates = streamResolver.resolveAudioCandidateUrlsBlocking(rawWatchUrl)
                .filter { it.isNotBlank() }
                .distinct()
            if (candidates.isEmpty()) return null
            val failedItag = failedUrl?.let(::extractItag)
            val selectedUrl = if (failedItag != null) {
                val matching = candidates.filter { extractItag(it) == failedItag }
                matching.firstOrNull { it != failedUrl } ?: matching.firstOrNull() ?: return null
            } else {
                candidates.firstOrNull { it != failedUrl } ?: candidates.first()
            }
            Uri.parse(selectedUrl)
        } catch (_: Exception) {
            null
        }
    }

    private fun extractItag(url: String): String? =
        ITAG_PARAM_REGEX.find(url)?.groupValues?.getOrNull(1)

    private fun resolveCandidateUrlsWithExtractionRetry(rawUri: String): List<String> =
        try {
            resolveCandidateUrlsOrThrow(rawUri)
        } catch (firstError: IOException) {
            streamResolver.invalidate(rawUri)
            resolveCandidateUrlsOrThrow(rawUri)
        }

    private fun resolveCandidateUrlsOrThrow(rawUri: String): List<String> {
        val urls = try {
            streamResolver.resolveAudioCandidateUrlsBlocking(rawUri)
                .filter { it.isNotBlank() }
                .distinct()
        } catch (io: IOException) {
            throw io
        } catch (error: Exception) {
            throw IOException("Failed to extract YouTube audio stream for $rawUri: ${error.message}", error)
        }
        if (urls.isEmpty()) {
            throw IOException("No playable YouTube audio stream candidates for $rawUri")
        }
        return urls
    }

    private fun evictCacheKeyIfPresent(dataSpec: DataSpec) {
        val key = dataSpec.key?.takeIf { it.isNotBlank() } ?: return
        onStreamCacheEvict?.invoke(key)
    }

    private fun recordStreamEvent(
        severity: DiagnosticSeverity,
        rawUri: String,
        candidateUrl: String,
        detail: String,
    ) {
        val logger = diagnosticLogger ?: return
        val videoId = YouTubeMapper.extractYouTubeVideoId(rawUri) ?: "unknown"
        val itag = extractItag(candidateUrl) ?: "?"
        logger.record(
            severity = severity,
            tag = "StreamResolver",
            message = "video=$videoId itag=$itag $detail",
        )
    }

    private fun httpCodeOrType(error: Throwable): String =
        if (error is HttpDataSource.InvalidResponseCodeException) {
            "HTTP_${error.responseCode}"
        } else {
            error.javaClass.simpleName
        }

    private fun isRetryableOpenError(error: Throwable): Boolean {
        if (error is HttpDataSource.InvalidResponseCodeException) {
            return error.responseCode == HTTP_FORBIDDEN ||
                error.responseCode == HTTP_GONE ||
                error.responseCode == HTTP_SERVICE_UNAVAILABLE
        }
        var current: Throwable? = error
        var depth = 0
        while (current != null && depth < MAX_CAUSE_DEPTH) {
            if (current is SocketTimeoutException) {
                return true
            }
            current = current.cause
            depth++
        }
        return false
    }

    private fun buildSpecForUrl(original: DataSpec, resolvedUrl: String): DataSpec =
        original.buildUpon()
            .setUri(Uri.parse(resolvedUrl))
            .build()

    override fun read(buffer: ByteArray, offset: Int, length: Int): Int =
        upstream.read(buffer, offset, length)

    override fun getUri(): Uri? = upstream.uri

    override fun getResponseHeaders(): MutableMap<String, MutableList<String>> =
        upstream.responseHeaders

    override fun close() {
        lastRawWatchUrl = null
        upstream.close()
    }

    private companion object {
        const val HTTP_FORBIDDEN = 403
        const val HTTP_GONE = 410
        const val HTTP_SERVICE_UNAVAILABLE = 503
        const val MAX_CAUSE_DEPTH = 8
        const val MAX_CANDIDATES_FIRST_ROUND = 4
        const val MAX_CANDIDATES_SECOND_ROUND = 2
        val ITAG_PARAM_REGEX = Regex("[?&]itag=(\\d+)")
    }
}
