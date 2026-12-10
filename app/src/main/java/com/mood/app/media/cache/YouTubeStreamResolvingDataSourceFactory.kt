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
) {
    fun wrap(delegate: DataSource.Factory): DataSource.Factory =
        DataSource.Factory {
            var resolvingRef: YouTubeResolvingDataSource? = null
            val chunkedUpstream = YouTubeChunkedRangeDataSource(
                upstream = delegate.createDataSource(),
                chunkSizeBytes = YouTubeChunkedRangeDataSource.DEFAULT_CHUNK_SIZE_BYTES,
                initialChunkSizeBytes = YouTubeChunkedRangeDataSource.DEFAULT_INITIAL_CHUNK_SIZE_BYTES,
                onChunkRetryRefreshUri = { _, _ -> resolvingRef?.refreshActiveWatchUri() },
            )
            YouTubeResolvingDataSource(
                upstream = chunkedUpstream,
                streamResolver = streamResolver,
            ).also { resolvingRef = it }
        }
}

@OptIn(UnstableApi::class)
internal class YouTubeResolvingDataSource(
    private val upstream: DataSource,
    private val streamResolver: YouTubeAudioStreamResolver,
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
        val firstResolvedSpec = buildResolvedSpec(dataSpec, rawUri)
        return try {
            upstream.open(firstResolvedSpec)
        } catch (error: IOException) {
            if (isRetryableOpenError(error)) {
                runCatching { upstream.close() }
                streamResolver.invalidate(rawUri)
                val freshSpec = buildResolvedSpec(dataSpec, rawUri)
                upstream.open(freshSpec)
            } else {
                throw error
            }
        }
    }

    internal fun refreshActiveWatchUri(): Uri? {
        val rawWatchUrl = lastRawWatchUrl ?: return null
        streamResolver.invalidate(rawWatchUrl)
        return try {
            Uri.parse(streamResolver.resolveAudioUrlBlocking(rawWatchUrl))
        } catch (_: Exception) {
            null
        }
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

    private fun buildResolvedSpec(original: DataSpec, rawUri: String): DataSpec {
        val resolvedUrl = streamResolver.resolveAudioUrlBlocking(rawUri)
        return original.buildUpon()
            .setUri(Uri.parse(resolvedUrl))
            .build()
    }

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
    }
}
