package com.mood.app.di

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.core.handlers.ReplaceFileCorruptionHandler
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.emptyPreferences
import androidx.datastore.preferences.preferencesDataStoreFile
import androidx.room.Room
import com.mood.app.data.local.db.DownloadOwnershipDao
import com.mood.app.data.local.db.LibraryDao
import com.mood.app.data.local.db.LyricsDao
import com.mood.app.data.local.db.MoodDatabase
import com.mood.app.data.local.prefs.PlaybackPreferencesDataSource
import com.mood.app.data.local.prefs.UserSettingsDataSource
import dagger.Module
import dagger.Provides
import dagger.hilt.InstallIn
import dagger.hilt.android.qualifiers.ApplicationContext
import dagger.hilt.components.SingletonComponent
import javax.inject.Singleton

/**
 * Hilt module providing local Room database, DAOs, and DataStore playback preferences.
 */
@Module
@InstallIn(SingletonComponent::class)
object DatabaseModule {

    private const val PLAYBACK_PREFS_NAME = "mood_playback_prefs"

    @Provides
    @Singleton
    fun provideMoodDatabase(
        @ApplicationContext context: Context,
    ): MoodDatabase = Room.databaseBuilder(
        context,
        MoodDatabase::class.java,
        MoodDatabase.DATABASE_NAME,
    )
        .addMigrations(
            MoodDatabase.MIGRATION_1_2,
            MoodDatabase.MIGRATION_2_3,
            MoodDatabase.MIGRATION_3_4,
            MoodDatabase.MIGRATION_4_5,
            MoodDatabase.MIGRATION_5_6,
            MoodDatabase.MIGRATION_6_7,
            MoodDatabase.MIGRATION_7_8,
            MoodDatabase.MIGRATION_8_9,
            MoodDatabase.MIGRATION_9_10,
        )
        .build()

    @Provides
    @Singleton
    fun provideLibraryDao(database: MoodDatabase): LibraryDao =
        database.libraryDao()

    @Provides
    @Singleton
    fun provideDownloadOwnershipDao(database: MoodDatabase): DownloadOwnershipDao =
        database.downloadOwnershipDao()

    @Provides
    @Singleton
    fun provideLyricsDao(database: MoodDatabase): LyricsDao =
        database.lyricsDao()

    @Provides
    @Singleton
    fun providePlaybackDataStore(
        @ApplicationContext context: Context,
    ): DataStore<Preferences> = PreferenceDataStoreFactory.create(
        corruptionHandler = ReplaceFileCorruptionHandler { emptyPreferences() },
        produceFile = { context.preferencesDataStoreFile(PLAYBACK_PREFS_NAME) },
    )

    @Provides
    @Singleton
    fun providePlaybackPreferencesDataSource(
        dataStore: DataStore<Preferences>,
    ): PlaybackPreferencesDataSource = PlaybackPreferencesDataSource(dataStore)

    @Provides
    @Singleton
    fun provideUserSettingsDataSource(
        dataStore: DataStore<Preferences>,
    ): UserSettingsDataSource = UserSettingsDataSource(dataStore)
}
