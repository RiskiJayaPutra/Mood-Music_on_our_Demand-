package com.mood.backend.repository

import com.mood.backend.model.AppReleaseResponse
import com.mood.backend.model.CanonicalTrackDto
import com.mood.backend.model.ChannelTrustEntryDto
import com.mood.backend.model.PlaybackEventDto
import com.mood.backend.model.SharedLyricTranslationDto
import com.mood.backend.service.IndexedCatalogTrack
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CopyOnWriteArrayList

/**
 * Persistence abstraction backing [com.mood.backend.service.MoodBackendServices].
 * - [InMemoryMoodPersistenceStore] runs standalone / in tests without an external DB.
 * - [PostgresMoodPersistenceStore] connects Ktor to Supabase PostgreSQL + pgvector via HikariCP.
 */
interface MoodPersistenceStore {
    val backendKind: String

    fun loadTrustEntries(limit: Int = 10_000): List<ChannelTrustEntryDto>
    fun upsertTrustEntry(entry: ChannelTrustEntryDto)

    fun upsertCanonicalTrack(indexedTrack: IndexedCatalogTrack)

    fun getSharedLyricTranslation(trackId: String, targetLang: String): SharedLyricTranslationDto?
    fun upsertSharedLyricTranslation(translation: SharedLyricTranslationDto, updatedBy: String? = null)

    fun getActiveRelease(): AppReleaseResponse?
    fun upsertRelease(release: AppReleaseResponse)

    fun appendPlaybackEvent(userId: String, event: PlaybackEventDto): Boolean
    fun loadPlaybackEvents(userId: String, sinceMs: Long): List<PlaybackEventDto>
}

class InMemoryMoodPersistenceStore : MoodPersistenceStore {
    override val backendKind: String = "in-memory"

    private val trustEntries = ConcurrentHashMap<String, ChannelTrustEntryDto>()
    private val translations = ConcurrentHashMap<String, SharedLyricTranslationDto>()
    private val releases = ConcurrentHashMap<Int, AppReleaseResponse>()
    private val userEvents = ConcurrentHashMap<String, CopyOnWriteArrayList<PlaybackEventDto>>()
    private val seenEventKeys = ConcurrentHashMap.newKeySet<String>()

    override fun loadTrustEntries(limit: Int): List<ChannelTrustEntryDto> =
        trustEntries.values
            .sortedWith(compareBy<ChannelTrustEntryDto> { it.updatedAtMs }.thenBy { it.channelId })
            .take(limit.coerceAtLeast(1))

    override fun upsertTrustEntry(entry: ChannelTrustEntryDto) {
        trustEntries[entry.channelId] = entry
    }

    override fun upsertCanonicalTrack(indexedTrack: IndexedCatalogTrack) {
        // Catalog cache is kept in MoodBackendServices memory in standalone mode.
    }

    override fun getSharedLyricTranslation(trackId: String, targetLang: String): SharedLyricTranslationDto? =
        translations["$trackId|$targetLang"]

    override fun upsertSharedLyricTranslation(translation: SharedLyricTranslationDto, updatedBy: String?) {
        translations["${translation.trackId}|${translation.targetLang}"] = translation
    }

    override fun getActiveRelease(): AppReleaseResponse? =
        releases.values.maxByOrNull { it.versionCode }

    override fun upsertRelease(release: AppReleaseResponse) {
        releases[release.versionCode] = release
    }

    override fun appendPlaybackEvent(userId: String, event: PlaybackEventDto): Boolean {
        val key = "$userId:${event.eventId}"
        if (!seenEventKeys.add(key)) return false
        userEvents.computeIfAbsent(userId) { CopyOnWriteArrayList() }.add(event)
        return true
    }

    override fun loadPlaybackEvents(userId: String, sinceMs: Long): List<PlaybackEventDto> =
        userEvents[userId].orEmpty().filter { it.playedAtMs >= sinceMs }
}
