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
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Media3 [DataSource.Factory] that lazily resolves canonical YouTube watch URLs into fresh
 * progressive audio stream URLs and automatically invalidates + retries once when an IP-bound or
 * expired CDN URL returns HTTP 403 / 410 (e.g. after switching Wi-Fi <-> cellular).
 */
@OptIn(UnstableApi::class)
@Singleton
class YouTubeStreamResolvingDataSourceFactory @Inject constructor(
    private val streamResolver: YouTubeAudioStreamResolver,
) {
    fun wrap(delegate: DataSource.Factory): DataSource.Factory =
        DataSource.Factory {
            YouTubeResolvingDataSource(
                upstream = delegate.createDataSource(),
                streamResolver = streamResolver,
            )
        }
}

@OptIn(UnstableApi::class)
internal class YouTubeResolvingDataSource(
    private val upstream: DataSource,
    private val streamResolver: YouTubeAudioStreamResolver,
) : DataSource {

    override fun addTransferListener(transferListener: TransferListener) {
        upstream.addTransferListener(transferListener)
    }

    override fun open(dataSpec: DataSpec): Long {
        val rawUri = dataSpec.uri.toString()
        if (!YouTubeMapper.isYouTubeWatchUrl(rawUri)) {
            return upstream.open(dataSpec)
        }

        val firstResolvedSpec = buildResolvedSpec(dataSpec, rawUri)
        return try {
            upstream.open(firstResolvedSpec)
        } catch (httpError: HttpDataSource.InvalidResponseCodeException) {
            if (httpError.responseCode == HTTP_FORBIDDEN || httpError.responseCode == HTTP_GONE) {
                runCatching { upstream.close() }
                streamResolver.invalidate(rawUri)
                val freshSpec = buildResolvedSpec(dataSpec, rawUri)
                upstream.open(freshSpec)
            } else {
                throw httpError
            }
        }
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
        upstream.close()
    }

    private companion object {
        const val HTTP_FORBIDDEN = 403
        const val HTTP_GONE = 410
    }
}
