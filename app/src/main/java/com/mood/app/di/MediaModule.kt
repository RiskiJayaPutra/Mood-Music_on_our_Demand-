package com.mood.app.di

import com.mood.app.data.repository.PlayerRepositoryImpl
import com.mood.app.domain.repository.PlayerRepository
import dagger.Binds
import dagger.Module
import dagger.Provides
import dagger.hilt.InstallIn
import dagger.hilt.components.SingletonComponent
import java.util.concurrent.TimeUnit
import javax.inject.Qualifier
import javax.inject.Singleton
import okhttp3.OkHttpClient

/**
 * Qualifier for the clean [OkHttpClient] used by Media3 streaming and offline downloads,
 * intentionally omitting Jamendo API key/error interceptors so CDN redirects are untouched.
 */
@Qualifier
@Retention(AnnotationRetention.BINARY)
annotation class MediaOkHttpClient

/**
 * Hilt module wiring Media3 networking and binding [PlayerRepository].
 */
@Module
@InstallIn(SingletonComponent::class)
abstract class MediaModule {

    @Binds
    @Singleton
    abstract fun bindPlayerRepository(impl: PlayerRepositoryImpl): PlayerRepository

    companion object {
        private const val MEDIA_CONNECT_TIMEOUT_SECONDS = 20L
        private const val MEDIA_READ_TIMEOUT_SECONDS = 30L
        private const val MEDIA_WRITE_TIMEOUT_SECONDS = 20L

        @Provides
        @Singleton
        @MediaOkHttpClient
        fun provideMediaOkHttpClient(): OkHttpClient = OkHttpClient.Builder()
            .connectTimeout(MEDIA_CONNECT_TIMEOUT_SECONDS, TimeUnit.SECONDS)
            .readTimeout(MEDIA_READ_TIMEOUT_SECONDS, TimeUnit.SECONDS)
            .writeTimeout(MEDIA_WRITE_TIMEOUT_SECONDS, TimeUnit.SECONDS)
            .followRedirects(true)
            .followSslRedirects(true)
            .build()
    }
}
