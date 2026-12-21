package com.mood.app.di

import com.mood.app.data.diagnostics.InMemoryDiagnosticLogger
import com.mood.app.data.local.media.MediaStoreLocalAudioRepository
import com.mood.app.data.remote.firebase.AuthDataSource
import com.mood.app.data.remote.firebase.FirebaseAuthDataSource
import com.mood.app.data.remote.firebase.FirestoreLibraryDataSource
import com.mood.app.data.remote.firebase.LibraryRemoteDataSource
import com.mood.app.data.remote.update.InAppApkUpdater
import com.mood.app.data.remote.update.OkHttpAppUpdateChecker
import com.mood.app.data.repository.AuthRepositoryImpl
import com.mood.app.data.repository.LibraryRepositoryImpl
import com.mood.app.data.repository.LyricsRepositoryImpl
import com.mood.app.data.repository.RemoteSyncSession
import com.mood.app.data.repository.SettingsRepositoryImpl
import com.mood.app.domain.diagnostics.AppDiagnosticLogger
import com.mood.app.domain.recommendation.ListeningInsightsCalculator
import com.mood.app.domain.recommendation.SpotifyStyleTrackRecommender
import com.mood.app.domain.recommendation.TimeOfDayRecommender
import com.mood.app.domain.repository.AppUpdateChecker
import com.mood.app.domain.repository.AppUpdateInstaller
import com.mood.app.domain.repository.AuthRepository
import com.mood.app.domain.repository.DownloadRepository
import com.mood.app.domain.repository.LibraryRepository
import com.mood.app.domain.repository.LocalAudioRepository
import com.mood.app.domain.repository.LyricsRepository
import com.mood.app.domain.repository.MusicRepository
import com.mood.app.domain.repository.PlayerRepository
import com.mood.app.domain.repository.SettingsRepository
import com.mood.app.domain.usecase.DownloadTrackBatchUseCase
import com.mood.app.domain.usecase.DownloadTrackUseCase
import com.mood.app.domain.usecase.GetTracksByMoodUseCase
import com.mood.app.domain.usecase.LibraryBackupUseCase
import com.mood.app.domain.usecase.SearchTracksUseCase
import com.mood.app.domain.usecase.SignOutUseCase
import com.mood.app.domain.usecase.StartTrackRadioUseCase
import com.mood.app.domain.usecase.ToggleLikeTrackUseCase
import com.mood.app.media.download.DownloadCommandDispatcher
import dagger.Binds
import dagger.Module
import dagger.Provides
import dagger.hilt.InstallIn
import dagger.hilt.components.SingletonComponent
import javax.inject.Singleton

/**
 * Hilt module binding Firebase data sources, Auth/Library repositories, and domain use cases.
 */
@Module
@InstallIn(SingletonComponent::class)
abstract class RepositoryModule {

    @Binds
    @Singleton
    abstract fun bindAuthDataSource(impl: FirebaseAuthDataSource): AuthDataSource

    @Binds
    @Singleton
    abstract fun bindLibraryRemoteDataSource(impl: FirestoreLibraryDataSource): LibraryRemoteDataSource

    @Binds
    @Singleton
    abstract fun bindAuthRepository(impl: AuthRepositoryImpl): AuthRepository

    @Binds
    @Singleton
    abstract fun bindLibraryRepository(impl: LibraryRepositoryImpl): LibraryRepository

    @Binds
    @Singleton
    abstract fun bindRemoteSyncSession(impl: LibraryRepositoryImpl): RemoteSyncSession

    @Binds
    @Singleton
    abstract fun bindSettingsRepository(impl: SettingsRepositoryImpl): SettingsRepository

    @Binds
    @Singleton
    abstract fun bindLyricsRepository(impl: LyricsRepositoryImpl): LyricsRepository

    @Binds
    @Singleton
    abstract fun bindAppDiagnosticLogger(impl: InMemoryDiagnosticLogger): AppDiagnosticLogger

    @Binds
    @Singleton
    abstract fun bindAppUpdateChecker(impl: OkHttpAppUpdateChecker): AppUpdateChecker

    @Binds
    @Singleton
    abstract fun bindAppUpdateInstaller(impl: InAppApkUpdater): AppUpdateInstaller

    @Binds
    @Singleton
    abstract fun bindLocalAudioRepository(impl: MediaStoreLocalAudioRepository): LocalAudioRepository

    companion object {
        @Provides
        fun provideGetTracksByMoodUseCase(
            musicRepository: MusicRepository,
        ): GetTracksByMoodUseCase = GetTracksByMoodUseCase(musicRepository)

        @Provides
        fun provideSearchTracksUseCase(
            musicRepository: MusicRepository,
        ): SearchTracksUseCase = SearchTracksUseCase(musicRepository)

        @Provides
        fun provideToggleLikeTrackUseCase(
            authRepository: AuthRepository,
            libraryRepository: LibraryRepository,
        ): ToggleLikeTrackUseCase = ToggleLikeTrackUseCase(authRepository, libraryRepository)

        @Provides
        fun provideDownloadTrackUseCase(
            authRepository: AuthRepository,
            downloadRepository: DownloadRepository,
        ): DownloadTrackUseCase = DownloadTrackUseCase(authRepository, downloadRepository)

        @Provides
        fun provideDownloadTrackBatchUseCase(
            authRepository: AuthRepository,
            downloadTrackUseCase: DownloadTrackUseCase,
        ): DownloadTrackBatchUseCase = DownloadTrackBatchUseCase(authRepository, downloadTrackUseCase)

        @Provides
        @Singleton
        fun provideTimeOfDayRecommender(): TimeOfDayRecommender = TimeOfDayRecommender()

        @Provides
        @Singleton
        fun provideListeningInsightsCalculator(): ListeningInsightsCalculator =
            ListeningInsightsCalculator()

        @Provides
        fun provideStartTrackRadioUseCase(
            musicRepository: MusicRepository,
            authRepository: AuthRepository,
            libraryRepository: LibraryRepository,
            playerRepository: PlayerRepository,
            recommender: SpotifyStyleTrackRecommender,
        ): StartTrackRadioUseCase = StartTrackRadioUseCase(
            musicRepository = musicRepository,
            authRepository = authRepository,
            libraryRepository = libraryRepository,
            playerRepository = playerRepository,
            recommender = recommender,
        )

        @Provides
        fun provideLibraryBackupUseCase(
            libraryRepository: LibraryRepository,
            settingsRepository: SettingsRepository,
        ): LibraryBackupUseCase = LibraryBackupUseCase(
            libraryRepository = libraryRepository,
            settingsRepository = settingsRepository,
        )

        @Provides
        fun provideSignOutUseCase(
            playerRepository: PlayerRepository,
            authRepository: AuthRepository,
            downloadCommandDispatcher: DownloadCommandDispatcher,
        ): SignOutUseCase = SignOutUseCase(
            playerRepository = playerRepository,
            authRepository = authRepository,
            pauseDownloads = downloadCommandDispatcher::pauseAllDownloads,
        )
    }
}
