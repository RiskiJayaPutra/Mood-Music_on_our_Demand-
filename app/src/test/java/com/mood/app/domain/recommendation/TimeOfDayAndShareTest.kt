package com.mood.app.domain.recommendation

import com.mood.app.domain.model.Track
import com.mood.app.domain.model.TrackAffinity
import com.mood.app.domain.model.TrackShareHelper
import java.time.Instant
import java.time.ZoneId
import java.time.ZonedDateTime
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class TimeOfDayAndShareTest {

    @Test
    fun timeOfDayRecommender_mapsHourBucketsAndPrefersMatchingLocalHours() {
        val jakarta = ZoneId.of("Asia/Jakarta")
        val morningInstant = ZonedDateTime.of(2026, 12, 3, 8, 30, 0, 0, jakarta).toInstant().toEpochMilli()
        val nightInstant = ZonedDateTime.of(2026, 12, 3, 23, 30, 0, 0, jakarta).toInstant().toEpochMilli()

        val morningRecommender = TimeOfDayRecommender(
            zoneId = jakarta,
            hourProvider = { 8 },
        )
        assertEquals(TimeOfDayBucket.MORNING, morningRecommender.currentBucket(5))
        assertEquals(TimeOfDayBucket.AFTERNOON, morningRecommender.currentBucket(14))
        assertEquals(TimeOfDayBucket.EVENING, morningRecommender.currentBucket(19))
        assertEquals(TimeOfDayBucket.LATE_NIGHT, morningRecommender.currentBucket(2))
        assertEquals(TimeOfDayBucket.LATE_NIGHT, morningRecommender.currentBucket(23))

        // Same UTC instant maps differently under UTC vs Asia/Jakarta (+7h), proving local zone bucketing
        val utcRecommender = TimeOfDayRecommender(zoneId = ZoneId.of("UTC"), hourProvider = { 1 })
        assertEquals(TimeOfDayBucket.MORNING, morningRecommender.bucketForTimestamp(morningInstant))
        assertEquals(TimeOfDayBucket.LATE_NIGHT, utcRecommender.bucketForTimestamp(morningInstant))

        val nightHeavy = sampleTrack("night-fav", artist = "Night Artist")
        val morningTrack = sampleTrack("morn-fav", artist = "Morning Artist")
        val fallback = sampleTrack("fallback-1", artist = "Pop Artist")

        val mix = morningRecommender.buildMix(
            affinities = listOf(
                TrackAffinity(
                    track = nightHeavy,
                    positivePlayCount = 4,
                    earlySkipCount = 0,
                    totalListenMs = 400_000L,
                    lastPlayedAt = nightInstant,
                ),
                TrackAffinity(
                    track = morningTrack,
                    positivePlayCount = 3,
                    earlySkipCount = 0,
                    totalListenMs = 300_000L,
                    lastPlayedAt = morningInstant,
                ),
            ),
            likedTracks = emptyList(),
            fallbackTracks = listOf(fallback),
        )

        assertEquals(TimeOfDayBucket.MORNING, mix.bucket)
        assertEquals("morn-fav", mix.tracks.first().id)
        assertEquals(listOf("morn-fav", "night-fav", "fallback-1"), mix.tracks.map { it.id })
    }

    @Test
    fun timeOfDayRecommender_scoresPersistedPerBucketMsAndNormalizesTopicArtists() {
        val jakarta = ZoneId.of("Asia/Jakarta")
        val nightInstant = ZonedDateTime.of(2026, 12, 3, 23, 30, 0, 0, jakarta).toInstant().toEpochMilli()
        val morningRecommender = TimeOfDayRecommender(
            zoneId = jakarta,
            hourProvider = { 8 },
        )

        val morningHabitPlayedOnceAtNight = sampleTrack("morn-habit", artist = "Tulus - Topic")
        val nightOnlyTrack = sampleTrack("night-only", artist = "Night Artist")
        val secondTulus = sampleTrack("tulus-2", artist = "Tulus")
        val thirdTulus = sampleTrack("tulus-3", artist = "TulusVEVO")

        val mix = morningRecommender.buildMix(
            affinities = listOf(
                TrackAffinity(
                    track = nightOnlyTrack,
                    positivePlayCount = 5,
                    earlySkipCount = 0,
                    totalListenMs = 1_000_000L,
                    lastPlayedAt = nightInstant,
                    lateNightListenMs = 1_000_000L,
                ),
                TrackAffinity(
                    track = morningHabitPlayedOnceAtNight,
                    positivePlayCount = 5,
                    earlySkipCount = 0,
                    totalListenMs = 1_000_000L,
                    lastPlayedAt = nightInstant,
                    morningListenMs = 900_000L,
                    lateNightListenMs = 100_000L,
                ),
                TrackAffinity(
                    track = secondTulus,
                    positivePlayCount = 4,
                    earlySkipCount = 0,
                    totalListenMs = 800_000L,
                    lastPlayedAt = nightInstant,
                    morningListenMs = 800_000L,
                ),
                TrackAffinity(
                    track = thirdTulus,
                    positivePlayCount = 3,
                    earlySkipCount = 0,
                    totalListenMs = 600_000L,
                    lastPlayedAt = nightInstant,
                    morningListenMs = 600_000L,
                ),
            ),
            likedTracks = emptyList(),
            fallbackTracks = emptyList(),
            limit = 3,
        )

        assertEquals("morn-habit", mix.tracks.first().id)
        assertEquals(
            "Tulus - Topic, Tulus, and TulusVEVO must share the same normalized artist cap of 2",
            listOf("morn-habit", "tulus-2", "night-only"),
            mix.tracks.map { it.id },
        )
    }

    @Test
    fun trackShareHelper_formatsLinksAndValidatesSafeDeepLinkUrisOnly() {
        val track = sampleTrack("dQw4w9WgXcQ", artist = "Rick")
        val sharedText = TrackShareHelper.formatShareText(track)
        assertTrue(sharedText.contains("mood://track/dQw4w9WgXcQ"))
        assertTrue(sharedText.contains("https://music.youtube.com/watch?v=dQw4w9WgXcQ"))

        assertEquals("dQw4w9WgXcQ", TrackShareHelper.parseDeepLinkTrackId("mood://track/dQw4w9WgXcQ"))
        assertEquals("abc123XYZ", TrackShareHelper.parseDeepLinkTrackId("https://mood.app/track/abc123XYZ"))
        assertEquals(
            "dQw4w9WgXcQ",
            TrackShareHelper.parseDeepLinkTrackId("https://music.youtube.com/watch?v=dQw4w9WgXcQ&si=123"),
        )
        assertEquals("abc123XYZ", TrackShareHelper.parseDeepLinkTrackId("https://youtu.be/abc123XYZ"))

        // Security checks: reject unsafe schemes, wrong hosts, traversal, or too-short ids
        assertNull(TrackShareHelper.parseDeepLinkTrackId("file:///etc/passwd"))
        assertNull(TrackShareHelper.parseDeepLinkTrackId("javascript:alert(1)"))
        assertNull(TrackShareHelper.parseDeepLinkTrackId("mood://playlist/abc123XYZ"))
        assertNull(TrackShareHelper.parseDeepLinkTrackId("mood://track/../secret"))
        assertNull(TrackShareHelper.parseDeepLinkTrackId("https://evil.com/watch?v=dQw4w9WgXcQ"))
        assertNull(TrackShareHelper.parseDeepLinkTrackId("mood://track/123"))
    }

    private fun sampleTrack(id: String, artist: String) = Track(
        id = id,
        title = "Title $id",
        artistName = artist,
        albumName = "Album",
        albumId = "alb-$id",
        durationSec = 180,
        artworkUrl = "https://img.example.com/$id.jpg",
        streamUrl = "https://www.youtube.com/watch?v=$id",
        downloadUrl = null,
        isDownloadAllowed = false,
    )
}
