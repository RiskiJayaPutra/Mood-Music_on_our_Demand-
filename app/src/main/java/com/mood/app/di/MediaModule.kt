package com.mood.app.di

import android.content.Context
import androidx.annotation.OptIn
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.offline.DownloadManager
import androidx.media3.exoplayer.offline.DownloadNotificationHelper
import androidx.media3.exoplayer.scheduler.Requirements
import com.mood.app.data.local.prefs.UserSettingsDataSource
import com.mood.app.data.repository.DownloadRepositoryImpl
import com.mood.app.data.repository.PlayerRepositoryImpl
import com.mood.app.domain.repository.DownloadRepository
import com.mood.app.domain.repository.PlayerRepository
import com.mood.app.media.cache.MediaCacheProvider
import com.mood.app.media.download.DownloadCommandDispatcher
import com.mood.app.media.download.Media3DownloadCommandDispatcher
import com.mood.app.media.service.MoodDownloadService
import dagger.Binds
import dagger.Module
import dagger.Provides
import dagger.hilt.InstallIn
import dagger.hilt.android.qualifiers.ApplicationContext
import dagger.hilt.components.SingletonComponent
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import javax.inject.Qualifier
import javax.inject.Singleton
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeoutOrNull
import okhttp3.ConnectionPool
import okhttp3.Dispatcher
import okhttp3.OkHttpClient

/**
 * Qualifier for the clean [OkHttpClient] used by Media3 streaming and offline downloads,
 * intentionally omitting Jamendo API key/error interceptors so CDN redirects are untouched.
 */
@Qualifier
@Retention(AnnotationRetention.BINARY)
annotation class MediaOkHttpClient

/**
 * Hilt module wiring Media3 networking, offline download stack, and binding [PlayerRepository] / [DownloadRepository].
 */
@Module
@InstallIn(SingletonComponent::class)
abstract class MediaModule {

    @Binds
    @Singleton
    abstract fun bindPlayerRepository(impl: PlayerRepositoryImpl): PlayerRepository

    @Binds
    @Singleton
    abstract fun bindDownloadRepository(impl: DownloadRepositoryImpl): DownloadRepository

    @Binds
    @Singleton
    @OptIn(UnstableApi::class)
    abstract fun bindDownloadCommandDispatcher(
        impl: Media3DownloadCommandDispatcher,
    ): DownloadCommandDispatcher

    companion object {
        private const val MEDIA_CONNECT_TIMEOUT_SECONDS = 20L
        private const val MEDIA_READ_TIMEOUT_SECONDS = 30L
        private const val MEDIA_WRITE_TIMEOUT_SECONDS = 20L
        private const val MEDIA_MAX_IDLE_CONNECTIONS = 8
        private const val MEDIA_KEEP_ALIVE_MINUTES = 5L
        private const val MEDIA_MAX_REQUESTS = 32
        private const val MEDIA_MAX_REQUESTS_PER_HOST = 12
        private const val DOWNLOAD_THREAD_POOL_SIZE = 4
        private const val MAX_PARALLEL_DOWNLOADS = 3
        private const val INITIAL_SETTINGS_READ_TIMEOUT_MS = 500L

        @Provides
        @Singleton
        @MediaOkHttpClient
        fun provideMediaOkHttpClient(): OkHttpClient = OkHttpClient.Builder()
            .connectionPool(
                ConnectionPool(
                    MEDIA_MAX_IDLE_CONNECTIONS,
                    MEDIA_KEEP_ALIVE_MINUTES,
                    TimeUnit.MINUTES,
                ),
            )
            .dispatcher(
                Dispatcher().apply {
                    maxRequests = MEDIA_MAX_REQUESTS
                    maxRequestsPerHost = MEDIA_MAX_REQUESTS_PER_HOST
                },
            )
            .retryOnConnectionFailure(true)
            .connectTimeout(MEDIA_CONNECT_TIMEOUT_SECONDS, TimeUnit.SECONDS)
            .readTimeout(MEDIA_READ_TIMEOUT_SECONDS, TimeUnit.SECONDS)
            .writeTimeout(MEDIA_WRITE_TIMEOUT_SECONDS, TimeUnit.SECONDS)
            .followRedirects(true)
            .followSslRedirects(true)
            .build()

        @Provides
        @Singleton
        @OptIn(UnstableApi::class)
        fun provideDownloadManager(
            @ApplicationContext context: Context,
            mediaCacheProvider: MediaCacheProvider,
            userSettingsDataSource: UserSettingsDataSource,
        ): DownloadManager {
            // Read persisted Wi-Fi-only preference synchronously before DownloadManager starts
            // queued transfers so cellular downloads never race ahead on cold app launch.
            val initialWifiOnly = runCatching {
                runBlocking(Dispatchers.IO) {
                    withTimeoutOrNull(INITIAL_SETTINGS_READ_TIMEOUT_MS) {
                        userSettingsDataSource.settings.first().downloadOverWifiOnly
                    }
                }
            }.getOrNull() ?: false
            return DownloadManager(
                context,
                mediaCacheProvider.databaseProvider,
                mediaCacheProvider.downloadCache,
                mediaCacheProvider.resolvingUpstreamDataSourceFactory,
                Executors.newFixedThreadPool(DOWNLOAD_THREAD_POOL_SIZE),
            ).apply {
                maxParallelDownloads = MAX_PARALLEL_DOWNLOADS
                requirements = Requirements(
                    if (initialWifiOnly) Requirements.NETWORK_UNMETERED else Requirements.NETWORK,
                )
            }
        }

        @Provides
        @Singleton
        @OptIn(UnstableApi::class)
        fun provideDownloadNotificationHelper(
            @ApplicationContext context: Context,
        ): DownloadNotificationHelper = DownloadNotificationHelper(
            context,
            MoodDownloadService.CHANNEL_ID,
        )
    }
}
