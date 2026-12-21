package com.mood.app.di

import com.mood.app.BuildConfig
import com.mood.app.data.remote.lyrics.LrcLibClient
import com.mood.app.data.remote.lyrics.OkHttpLrcLibClient
import com.mood.app.data.remote.metadata.HybridMusicGraphEnricher
import com.mood.app.data.remote.youtube.NewPipeYouTubeAudioStreamResolver
import com.mood.app.data.remote.youtube.NewPipeYouTubeMusicClient
import com.mood.app.data.remote.youtube.YouTubeAudioStreamResolver
import com.mood.app.data.remote.youtube.YouTubeMusicClient
import com.mood.app.data.repository.MusicRepositoryImpl
import com.mood.app.domain.recommendation.MusicGraphEnricher
import com.mood.app.domain.repository.MusicRepository
import dagger.Binds
import dagger.Module
import dagger.Provides
import dagger.hilt.InstallIn
import dagger.hilt.components.SingletonComponent
import java.util.concurrent.TimeUnit
import javax.inject.Singleton
import kotlinx.serialization.json.Json
import okhttp3.OkHttpClient
import okhttp3.logging.HttpLoggingInterceptor

/**
 * Hilt module wiring serialization, YouTube Music extraction, and binding [MusicRepository].
 */
@Module
@InstallIn(SingletonComponent::class)
abstract class NetworkModule {

    @Binds
    @Singleton
    abstract fun bindMusicRepository(impl: MusicRepositoryImpl): MusicRepository

    @Binds
    @Singleton
    abstract fun bindYouTubeMusicClient(impl: NewPipeYouTubeMusicClient): YouTubeMusicClient

    @Binds
    @Singleton
    abstract fun bindYouTubeAudioStreamResolver(
        impl: NewPipeYouTubeAudioStreamResolver,
    ): YouTubeAudioStreamResolver

    @Binds
    @Singleton
    abstract fun bindLrcLibClient(impl: OkHttpLrcLibClient): LrcLibClient

    @Binds
    @Singleton
    abstract fun bindMusicGraphEnricher(impl: HybridMusicGraphEnricher): MusicGraphEnricher

    companion object {
        private const val TIMEOUT_SECONDS = 20L

        @Provides
        @Singleton
        fun provideJson(): Json = Json {
            ignoreUnknownKeys = true
            coerceInputValues = true
            isLenient = true
            explicitNulls = false
        }

        @Provides
        @Singleton
        fun provideOkHttpClient(): OkHttpClient {
            val loggingInterceptor = HttpLoggingInterceptor().apply {
                level = if (BuildConfig.DEBUG) {
                    HttpLoggingInterceptor.Level.BASIC
                } else {
                    HttpLoggingInterceptor.Level.NONE
                }
                redactHeader("Authorization")
            }
            return OkHttpClient.Builder()
                .connectTimeout(TIMEOUT_SECONDS, TimeUnit.SECONDS)
                .readTimeout(TIMEOUT_SECONDS, TimeUnit.SECONDS)
                .writeTimeout(TIMEOUT_SECONDS, TimeUnit.SECONDS)
                .addInterceptor(loggingInterceptor)
                .build()
        }
    }
}
