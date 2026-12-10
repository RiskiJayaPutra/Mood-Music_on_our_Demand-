package com.mood.app.media.cache

import android.net.Uri
import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.HttpDataSource
import androidx.media3.datasource.TransferListener
import java.io.IOException
import java.net.SocketTimeoutException
import java.util.Locale

/**
 * Media3 [DataSource] decorator that splits unbounded (or large) `*.googlevideo.com` progressive
 * HTTP transfers into HTTP Range chunks (supporting a smaller [initialChunkSizeBytes] for faster
 * first-byte playback / interactive seeks and [chunkSizeBytes] default 1.5 MiB for chunks 2..N)
 * to bypass YouTube's single-request progressive throttling while reporting exact remaining
 * `contentLength` from `Content-Range` / `Content-Length` headers so
 * [androidx.media3.exoplayer.offline.DownloadManager] tracks progress accurately.
 *
 * When [onChunkRetryRefreshUri] is provided and a chunk 2+ open fails with a retryable error
 * (HTTP 403 / 410 / 503 or [SocketTimeoutException]), it refreshes the active CDN URI once per
 * chunk and retries the exact byte range seamlessly.
 *
 * Non-`googlevideo.com` URIs and bounded requests smaller than the effective initial chunk size
 * pass straight through to [upstream].
 */
@OptIn(UnstableApi::class)
class YouTubeChunkedRangeDataSource(
    private val upstream: DataSource,
    private val chunkSizeBytes: Long = DEFAULT_CHUNK_SIZE_BYTES,
    private val initialChunkSizeBytes: Long = chunkSizeBytes,
    private val onChunkRetryRefreshUri: ((failedUri: Uri, error: IOException) -> Uri?)? = null,
) : DataSource {

    private var chunkedMode: Boolean = false
    private var chunkOpen: Boolean = false
    private var singleStreamFallback: Boolean = false
    private var originalDataSpec: DataSpec? = null
    private var activeUri: Uri? = null
    private var currentPosition: Long = 0L
    private var requestedEndPosition: Long = C.LENGTH_UNSET.toLong()
    private var knownTotalLength: Long = C.LENGTH_UNSET.toLong()
    private var currentChunkRequestedLength: Long = 0L
    private var bytesReadInCurrentChunk: Long = 0L
    private var lastResponseHeaders: Map<String, List<String>> = emptyMap()

    override fun addTransferListener(transferListener: TransferListener) {
        upstream.addTransferListener(transferListener)
    }

    override fun open(dataSpec: DataSpec): Long {
        resetState()

        val effectiveInitialChunkSize = resolveInitialChunkSizeBytes()
        val shouldChunk = chunkSizeBytes > 0L &&
            effectiveInitialChunkSize > 0L &&
            dataSpec.httpMethod == DataSpec.HTTP_METHOD_GET &&
            isGoogleVideoHost(dataSpec.uri) &&
            (dataSpec.length == C.LENGTH_UNSET.toLong() || dataSpec.length > effectiveInitialChunkSize)

        if (!shouldChunk) {
            chunkedMode = false
            return upstream.open(dataSpec)
        }

        chunkedMode = true
        originalDataSpec = dataSpec
        activeUri = dataSpec.uri
        val startPosition = dataSpec.position.coerceAtLeast(0L)
        currentPosition = startPosition
        requestedEndPosition = if (dataSpec.length != C.LENGTH_UNSET.toLong()) {
            startPosition + dataSpec.length
        } else {
            C.LENGTH_UNSET.toLong()
        }

        val firstChunkLength = if (dataSpec.length != C.LENGTH_UNSET.toLong()) {
            minOf(effectiveInitialChunkSize, dataSpec.length)
        } else {
            effectiveInitialChunkSize
        }
        val firstChunkSpec = dataSpec.buildUpon()
            .setPosition(startPosition)
            .setLength(firstChunkLength)
            .build()

        val openedBytes = try {
            upstream.open(firstChunkSpec)
        } catch (error: HttpDataSource.InvalidResponseCodeException) {
            if (error.responseCode == HTTP_RANGE_NOT_SATISFIABLE) {
                val totalFrom416 = parseTotalLengthFromRangeNotSatisfiable(error.headerFields)
                if (totalFrom416 != null && startPosition >= totalFrom416) {
                    runCatching { upstream.close() }
                    knownTotalLength = totalFrom416
                    chunkOpen = false
                    return 0L
                }
            }
            throw error
        }

        chunkOpen = true
        currentChunkRequestedLength = firstChunkLength
        bytesReadInCurrentChunk = 0L

        val headers = upstream.responseHeaders
        lastResponseHeaders = headers

        val totalFromContentRange = parseTotalLengthFromContentRange(headers)
        val contentLengthHeader = parseContentLengthHeader(headers)

        when {
            totalFromContentRange != null -> {
                knownTotalLength = totalFromContentRange
            }
            openedBytes > firstChunkLength -> {
                // Upstream ignored Range (200 OK full stream).
                knownTotalLength = startPosition + openedBytes
                singleStreamFallback = true
            }
            contentLengthHeader != null && contentLengthHeader > firstChunkLength -> {
                knownTotalLength = startPosition + contentLengthHeader
                singleStreamFallback = true
            }
            openedBytes in 0L until firstChunkLength -> {
                // Entire remaining file fits in the first chunk.
                knownTotalLength = startPosition + openedBytes
            }
            contentLengthHeader != null && contentLengthHeader in 0L until firstChunkLength -> {
                knownTotalLength = startPosition + contentLengthHeader
            }
            else -> {
                knownTotalLength = C.LENGTH_UNSET.toLong()
            }
        }

        val effectiveEnd = effectiveEndPosition()
        return if (effectiveEnd != C.LENGTH_UNSET.toLong()) {
            (effectiveEnd - startPosition).coerceAtLeast(0L)
        } else {
            dataSpec.length
        }
    }

    override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
        if (length == 0) return 0
        if (!chunkedMode) {
            return upstream.read(buffer, offset, length)
        }

        while (true) {
            if (hasReachedEndOfTransfer()) {
                return C.RESULT_END_OF_INPUT
            }
            if (!chunkOpen && !openNextChunk()) {
                return C.RESULT_END_OF_INPUT
            }

            val bytesRead = upstream.read(buffer, offset, length)
            if (bytesRead != C.RESULT_END_OF_INPUT) {
                currentPosition += bytesRead
                bytesReadInCurrentChunk += bytesRead
                return bytesRead
            }

            val previousRead = bytesReadInCurrentChunk
            val previousRequested = currentChunkRequestedLength
            closeCurrentChunk()

            if (singleStreamFallback || hasReachedEndOfTransfer()) {
                return C.RESULT_END_OF_INPUT
            }
            if (knownTotalLength == C.LENGTH_UNSET.toLong() && previousRead < previousRequested) {
                return C.RESULT_END_OF_INPUT
            }
            if (previousRead == 0L) {
                return C.RESULT_END_OF_INPUT
            }
        }
    }

    override fun getUri(): Uri? =
        if (chunkedMode) upstream.uri ?: activeUri ?: originalDataSpec?.uri else upstream.uri

    override fun getResponseHeaders(): Map<String, List<String>> =
        if (chunkedMode) {
            if (chunkOpen) upstream.responseHeaders else lastResponseHeaders
        } else {
            upstream.responseHeaders
        }

    override fun close() {
        try {
            if (!chunkedMode || chunkOpen) {
                upstream.close()
            }
        } finally {
            resetState()
        }
    }

    private fun openNextChunk(): Boolean {
        val baseSpec = originalDataSpec ?: return false
        val endPosition = effectiveEndPosition()
        if (endPosition != C.LENGTH_UNSET.toLong() && currentPosition >= endPosition) {
            return false
        }

        val remaining = if (endPosition != C.LENGTH_UNSET.toLong()) {
            endPosition - currentPosition
        } else {
            C.LENGTH_UNSET.toLong()
        }
        val nextChunkLength = if (remaining != C.LENGTH_UNSET.toLong()) {
            minOf(chunkSizeBytes, remaining)
        } else {
            chunkSizeBytes
        }
        if (nextChunkLength <= 0L) return false

        var retriedWithFreshUri = false
        while (true) {
            val chunkUri = activeUri ?: baseSpec.uri
            val nextSpec = baseSpec.buildUpon()
                .setUri(chunkUri)
                .setPosition(currentPosition)
                .setLength(nextChunkLength)
                .build()

            try {
                val openedBytes = upstream.open(nextSpec)
                val headers = upstream.responseHeaders

                if (currentPosition > 0L) {
                    val hasContentRange = findHeaderValue(headers, "Content-Range") != null
                    val responseCode = (upstream as? HttpDataSource)?.responseCode
                    val contentLengthHeader = parseContentLengthHeader(headers)
                    val ignoredRange = !hasContentRange && (
                        responseCode == HTTP_OK ||
                            openedBytes > nextChunkLength ||
                            (contentLengthHeader != null && contentLengthHeader > nextChunkLength)
                        )
                    if (ignoredRange) {
                        runCatching { upstream.close() }
                        chunkOpen = false
                        throw IOException("Server ignored Range header for chunk at $currentPosition")
                    }
                }

                chunkOpen = true
                currentChunkRequestedLength = nextChunkLength
                bytesReadInCurrentChunk = 0L
                lastResponseHeaders = headers
                if (knownTotalLength == C.LENGTH_UNSET.toLong()) {
                    parseTotalLengthFromContentRange(headers)?.let { total ->
                        knownTotalLength = total
                    }
                }
                return openedBytes != 0L
            } catch (error: HttpDataSource.InvalidResponseCodeException) {
                if (error.responseCode == HTTP_RANGE_NOT_SATISFIABLE) {
                    val totalFrom416 = parseTotalLengthFromRangeNotSatisfiable(error.headerFields)
                    val atOrPastEof = knownTotalLength == C.LENGTH_UNSET.toLong() ||
                        currentPosition >= knownTotalLength ||
                        (totalFrom416 != null && currentPosition >= totalFrom416)
                    if (atOrPastEof) {
                        runCatching { upstream.close() }
                        chunkOpen = false
                        knownTotalLength = totalFrom416 ?: currentPosition
                        return false
                    }
                }
                if (!retriedWithFreshUri && isRetryableChunkError(error)) {
                    val refreshedUri = tryRefreshChunkUri(chunkUri, error)
                    if (refreshedUri != null) {
                        activeUri = refreshedUri
                        retriedWithFreshUri = true
                        continue
                    }
                }
                throw error
            } catch (error: IOException) {
                if (!retriedWithFreshUri && isRetryableChunkError(error)) {
                    val refreshedUri = tryRefreshChunkUri(chunkUri, error)
                    if (refreshedUri != null) {
                        activeUri = refreshedUri
                        retriedWithFreshUri = true
                        continue
                    }
                }
                throw error
            }
        }
    }

    private fun tryRefreshChunkUri(failedUri: Uri, error: IOException): Uri? {
        val callback = onChunkRetryRefreshUri ?: return null
        runCatching { upstream.close() }
        chunkOpen = false
        return callback(failedUri, error)
    }

    private fun resolveInitialChunkSizeBytes(): Long =
        if (initialChunkSizeBytes > 0L && chunkSizeBytes > 0L) {
            minOf(initialChunkSizeBytes, chunkSizeBytes)
        } else {
            chunkSizeBytes
        }

    private fun isRetryableChunkError(error: Throwable): Boolean {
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

    private fun closeCurrentChunk() {
        if (chunkOpen) {
            chunkOpen = false
            upstream.close()
        }
    }

    private fun effectiveEndPosition(): Long = when {
        knownTotalLength != C.LENGTH_UNSET.toLong() && requestedEndPosition != C.LENGTH_UNSET.toLong() ->
            minOf(knownTotalLength, requestedEndPosition)
        knownTotalLength != C.LENGTH_UNSET.toLong() -> knownTotalLength
        else -> requestedEndPosition
    }

    private fun hasReachedEndOfTransfer(): Boolean {
        val end = effectiveEndPosition()
        return end != C.LENGTH_UNSET.toLong() && currentPosition >= end
    }

    private fun resetState() {
        chunkedMode = false
        chunkOpen = false
        singleStreamFallback = false
        originalDataSpec = null
        activeUri = null
        currentPosition = 0L
        requestedEndPosition = C.LENGTH_UNSET.toLong()
        knownTotalLength = C.LENGTH_UNSET.toLong()
        currentChunkRequestedLength = 0L
        bytesReadInCurrentChunk = 0L
        lastResponseHeaders = emptyMap()
    }

    companion object {
        const val DEFAULT_INITIAL_CHUNK_SIZE_BYTES = 524_288L // 512 KiB
        const val DEFAULT_CHUNK_SIZE_BYTES = 1_572_864L // 1.5 MiB
        private const val HTTP_OK = 200
        private const val HTTP_FORBIDDEN = 403
        private const val HTTP_GONE = 410
        private const val HTTP_RANGE_NOT_SATISFIABLE = 416
        private const val HTTP_SERVICE_UNAVAILABLE = 503
        private const val MAX_CAUSE_DEPTH = 8
        private val CONTENT_RANGE_REGEX = Regex("^bytes\\s+(\\d+)-(\\d+)/(\\d+|\\*)$", RegexOption.IGNORE_CASE)
        private val CONTENT_RANGE_UNSATISFIABLE_REGEX = Regex("^bytes\\s+\\*/(\\d+)$", RegexOption.IGNORE_CASE)

        internal fun isGoogleVideoHost(uri: Uri?): Boolean {
            val host = uri?.host?.lowercase(Locale.US)?.trim().orEmpty()
            return host == "googlevideo.com" || host.endsWith(".googlevideo.com")
        }

        internal fun parseTotalLengthFromContentRange(headers: Map<String, List<String>>): Long? {
            val raw = findHeaderValue(headers, "Content-Range") ?: return null
            val match = CONTENT_RANGE_REGEX.matchEntire(raw) ?: return null
            val totalStr = match.groupValues[3]
            if (totalStr == "*") return null
            return totalStr.toLongOrNull()?.takeIf { it >= 0L }
        }

        private fun parseTotalLengthFromRangeNotSatisfiable(headers: Map<String, List<String>>): Long? {
            val raw = findHeaderValue(headers, "Content-Range") ?: return null
            val match = CONTENT_RANGE_UNSATISFIABLE_REGEX.matchEntire(raw) ?: return null
            return match.groupValues[1].toLongOrNull()?.takeIf { it >= 0L }
        }

        private fun parseContentLengthHeader(headers: Map<String, List<String>>): Long? =
            findHeaderValue(headers, "Content-Length")?.toLongOrNull()?.takeIf { it >= 0L }

        private fun findHeaderValue(headers: Map<String, List<String>>, name: String): String? {
            for ((key, values) in headers) {
                if (key.equals(name, ignoreCase = true)) {
                    val value = values.firstOrNull { !it.isNullOrBlank() }?.trim()
                    if (!value.isNullOrEmpty()) return value
                }
            }
            return null
        }
    }
}
