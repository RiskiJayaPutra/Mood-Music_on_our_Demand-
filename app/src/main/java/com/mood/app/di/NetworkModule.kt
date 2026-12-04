package com.mood.app.di

import com.mood.app.BuildConfig
import com.mood.app.data.remote.jamendo.JamendoApiService
import com.mood.app.data.remote.jamendo.JamendoAuthInterceptor
import com.mood.app.data.remote.lyrics.LrcLibClient
import com.mood.app.data.remote.lyrics.OkHttpLrcLibClient
import com.mood.app.data.remote.youtube.NewPipeYouTubeAudioStreamResolver
import com.mood.app.data.remote.youtube.NewPipeYouTubeMusicClient
import com.mood.app.data.remote.youtube.YouTubeAudioStreamResolver
import com.mood.app.data.remote.youtube.YouTubeMusicClient
import com.mood.app.data.repository.MusicRepositoryImpl
import com.mood.app.domain.repository.MusicRepository
import dagger.Binds
import dagger.Module
import dagger.Provides
import dagger.hilt.InstallIn
import dagger.hilt.components.SingletonComponent
import java.util.concurrent.TimeUnit
import javax.inject.Singleton
import kotlinx.serialization.json.Json
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.logging.HttpLoggingInterceptor
import retrofit2.Retrofit
import retrofit2.converter.kotlinx.serialization.asConverterFactory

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

    companion object {
        private const val TIMEOUT_SECONDS = 20L
        private val CLIENT_ID_QUERY_REGEX = Regex("([?&]client_id=)[^&\\s]+")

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
        fun provideJamendoAuthInterceptor(): JamendoAuthInterceptor =
            JamendoAuthInterceptor { BuildConfig.JAMENDO_CLIENT_ID }

        @Provides
        @Singleton
        fun provideOkHttpClient(
            authInterceptor: JamendoAuthInterceptor,
        ): OkHttpClient {
            val loggingInterceptor = HttpLoggingInterceptor { message ->
                val redacted = CLIENT_ID_QUERY_REGEX.replace(message, "$1***")
                HttpLoggingInterceptor.Logger.DEFAULT.log(redacted)
            }.apply {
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
                .addInterceptor(authInterceptor)
                .addInterceptor(loggingInterceptor)
                .build()
        }

        @Provides
        @Singleton
        fun provideRetrofit(
            okHttpClient: OkHttpClient,
            json: Json,
        ): Retrofit = Retrofit.Builder()
            .baseUrl(JamendoApiService.BASE_URL)
            .client(okHttpClient)
            .addConverterFactory(json.asConverterFactory("application/json".toMediaType()))
            .build()

        @Provides
        @Singleton
        fun provideJamendoApiService(retrofit: Retrofit): JamendoApiService =
            retrofit.create(JamendoApiService::class.java)
    }
}
