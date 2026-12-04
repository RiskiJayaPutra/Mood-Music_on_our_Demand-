package com.mood.app.media.cache

import android.net.Uri
import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.TransferListener

/**
 * Classifies whether a [Uri] points to device-local media that should read directly without disk caching.
 */
object LocalUriClassifier {
    fun isLocalMediaUri(uri: Uri?): Boolean {
        val scheme = uri?.scheme?.lowercase() ?: return false
        return scheme == "content" || scheme == "file"
    }
}

/**
 * Routes `content://` and `file://` requests directly to [localFactory] while forwarding network
 * URIs to [remoteCacheFactory] so local audio files never duplicate into the Media3 stream cache.
 */
@OptIn(UnstableApi::class)
class LocalBypassDataSourceFactory(
    private val localFactory: DataSource.Factory,
    private val remoteCacheFactory: DataSource.Factory,
) : DataSource.Factory {

    override fun createDataSource(): DataSource = LocalBypassDataSource(
        localFactory = localFactory,
        remoteCacheFactory = remoteCacheFactory,
    )
}

@OptIn(UnstableApi::class)
private class LocalBypassDataSource(
    private val localFactory: DataSource.Factory,
    private val remoteCacheFactory: DataSource.Factory,
) : DataSource {

    private val transferListeners = mutableListOf<TransferListener>()
    private var localSource: DataSource? = null
    private var remoteSource: DataSource? = null
    private var activeSource: DataSource? = null

    override fun addTransferListener(transferListener: TransferListener) {
        transferListeners += transferListener
        localSource?.addTransferListener(transferListener)
        remoteSource?.addTransferListener(transferListener)
    }

    override fun open(dataSpec: DataSpec): Long {
        val target = if (LocalUriClassifier.isLocalMediaUri(dataSpec.uri)) {
            localSource ?: localFactory.createDataSource().also { created ->
                transferListeners.forEach(created::addTransferListener)
                localSource = created
            }
        } else {
            remoteSource ?: remoteCacheFactory.createDataSource().also { created ->
                transferListeners.forEach(created::addTransferListener)
                remoteSource = created
            }
        }
        activeSource = target
        return target.open(dataSpec)
    }

    override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
        val source = activeSource ?: return C.RESULT_END_OF_INPUT
        return source.read(buffer, offset, length)
    }

    override fun getUri(): Uri? = activeSource?.uri

    override fun getResponseHeaders(): Map<String, List<String>> =
        activeSource?.responseHeaders.orEmpty()

    override fun close() {
        val source = activeSource
        activeSource = null
        source?.close()
    }
}
