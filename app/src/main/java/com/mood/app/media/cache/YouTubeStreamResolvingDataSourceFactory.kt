package com.mood.app.media.cache

import android.net.Uri
import androidx.annotation.OptIn
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.ResolvingDataSource
import com.mood.app.data.remote.youtube.YouTubeAudioStreamResolver
import com.mood.app.data.remote.youtube.YouTubeMapper
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Media3 [DataSource.Factory] wrapping [ResolvingDataSource] to lazily resolve canonical YouTube
 * watch URLs into fresh progressive audio stream URLs during playback and offline downloads.
 */
@OptIn(UnstableApi::class)
@Singleton
class YouTubeStreamResolvingDataSourceFactory @Inject constructor(
    private val streamResolver: YouTubeAudioStreamResolver,
) {
    fun wrap(delegate: DataSource.Factory): DataSource.Factory {
        return ResolvingDataSource.Factory(delegate) { dataSpec ->
            val rawUri = dataSpec.uri.toString()
            if (YouTubeMapper.isYouTubeWatchUrl(rawUri)) {
                val resolvedUrl = streamResolver.resolveAudioUrlBlocking(rawUri)
                dataSpec.buildUpon()
                    .setUri(Uri.parse(resolvedUrl))
                    .build()
            } else {
                dataSpec
            }
        }
    }
}
