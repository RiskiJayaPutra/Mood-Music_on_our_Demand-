package com.mood.app.media.controller

import com.mood.app.data.remote.youtube.YouTubeAudioStreamResolver
import com.mood.app.data.remote.youtube.YouTubeMapper
import com.mood.app.domain.model.LyricsState
import com.mood.app.domain.model.RepeatMode
import com.mood.app.domain.model.Track
import com.mood.app.domain.repository.LyricsRepository
import java.util.Collections
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.firstOrNull
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

/**
 * Handles proactive background pre-warming for upcoming playback:
 * 1. Pre-resolves the next YouTube stream URL ~15s before track end for zero-gap transitions.
 * 2. Pre-caches lyrics into Room in the background after a positive listen (`>= 30s`) to enrich
 *    offline lyrics display and instant Stage 1 Search by Lyrics.
 */
internal class NextTrackPreResolver(
    private val scope: CoroutineScope,
    private val audioStreamResolver: YouTubeAudioStreamResolver?,
    private val lyricsRepository: LyricsRepository?,
) {
    private var preresolveJob: Job? = null
    private var lastPreresolvedKey: String? = null
    private val preCachedLyricTrackIds = Collections.synchronizedSet(LinkedHashSet<String>())

    fun resolveNextUpcomingTrack(
        queue: List<Track>,
        currentIndex: Int,
        repeatMode: RepeatMode,
    ): Track? {
        if (queue.isEmpty() || currentIndex !in queue.indices) return null
        return when {
            currentIndex + 1 in queue.indices -> queue[currentIndex + 1]
            repeatMode == RepeatMode.ALL && queue.size > 1 -> queue.first()
            else -> null
        }
    }

    fun maybePreresolveNextTrack(
        currentTrackId: String?,
        nextTrack: Track?,
        isOfflineMode: Boolean,
        isPlayableOffline: (Track) -> Boolean,
    ) {
        val resolver = audioStreamResolver ?: return
        if (isOfflineMode) return
        val target = nextTrack ?: return
        if (target.isLocalDeviceTrack) return
        if (!YouTubeMapper.isYouTubeWatchUrl(target.streamUrl)) return

        val preresolveKey = "${currentTrackId.orEmpty()}->${target.id}"
        if (lastPreresolvedKey == preresolveKey) return
        lastPreresolvedKey = preresolveKey

        preresolveJob?.cancel()
        preresolveJob = scope.launch(Dispatchers.IO) {
            if (isPlayableOffline(target)) return@launch
            runCatching { resolver.resolveAudioUrl(target.streamUrl) }
        }
    }

    fun preCacheLyricsInBackground(
        track: Track,
        isOfflineMode: Boolean,
    ) {
        val repo = lyricsRepository ?: return
        if (track.isLocalDeviceTrack || isOfflineMode) return
        synchronized(preCachedLyricTrackIds) {
            if (!preCachedLyricTrackIds.add(track.id)) return
            if (preCachedLyricTrackIds.size > MAX_PRECACHED_LYRICS_SESSION) {
                val iter = preCachedLyricTrackIds.iterator()
                if (iter.hasNext()) {
                    iter.next()
                    iter.remove()
                }
            }
        }
        scope.launch(Dispatchers.IO) {
            runCatching {
                withTimeoutOrNull(LYRIC_PRECACHE_TIMEOUT_MS) {
                    repo.observeLyrics(track).firstOrNull { it !is LyricsState.Loading }
                }
            }
        }
    }

    fun cancelPreresolve() {
        preresolveJob?.cancel()
        preresolveJob = null
        lastPreresolvedKey = null
    }

    fun clearSession() {
        cancelPreresolve()
        preCachedLyricTrackIds.clear()
    }

    private companion object {
        const val MAX_PRECACHED_LYRICS_SESSION = 64
        const val LYRIC_PRECACHE_TIMEOUT_MS = 6_000L
    }
}
