package com.mood.app.data.remote.cloud

import com.mood.app.domain.model.ChannelTrustTier
import com.mood.app.domain.policy.CloudTrustOverride
import com.mood.app.domain.policy.OfficialChannelClassifier
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/**
 * Outcome of synchronizing the dynamic channel trust registry delta from MOOD Cloud.
 */
sealed interface CloudTrustSyncOutcome {
    data class Applied(
        val appliedCount: Int,
        val etag: String,
        val serverTimeMs: Long,
    ) : CloudTrustSyncOutcome

    data class NotModified(
        val etag: String?,
    ) : CloudTrustSyncOutcome

    data object Disabled : CloudTrustSyncOutcome

    data class Unavailable(
        val reason: String,
    ) : CloudTrustSyncOutcome
}

/**
 * Coordinates ETag-cached delta synchronization of the cloud channel trust registry and applies
 * received updates directly into [OfficialChannelClassifier.applyCloudTrustDelta].
 */
@Singleton
class MoodCloudSyncCoordinator @Inject constructor(
    private val cloudApiClient: MoodCloudApiClient,
) {
    private val syncMutex = Mutex()

    @Volatile
    private var cachedEtag: String? = null

    @Volatile
    private var cachedLastSyncMs: Long = 0L

    val currentEtag: String?
        get() = cachedEtag

    val lastSyncMs: Long
        get() = cachedLastSyncMs

    /**
     * Fetches incremental trust registry changes since [lastSyncMs] using [currentEtag] in
     * `If-None-Match`, applying additions, updates, and tombstones into [OfficialChannelClassifier].
     */
    suspend fun syncTrustRegistryDelta(
        limit: Int = MoodCloudApiClient.DEFAULT_DELTA_LIMIT,
    ): CloudTrustSyncOutcome {
        if (!cloudApiClient.isEnabled) {
            return CloudTrustSyncOutcome.Disabled
        }

        return syncMutex.withLock {
            when (
                val result = cloudApiClient.fetchTrustRegistryDelta(
                    sinceMs = cachedLastSyncMs,
                    limit = limit,
                    previousEtag = cachedEtag,
                )
            ) {
                is TrustDeltaResult.Updated -> {
                    val overrides = result.entries.mapNotNull(::toCloudTrustOverride)
                    val appliedCount = OfficialChannelClassifier.applyCloudTrustDelta(overrides)
                    if (result.etag.isNotBlank()) {
                        cachedEtag = result.etag
                    }
                    val maxEntryTimestamp = result.entries.maxOfOrNull { it.updatedAtMs } ?: 0L
                    cachedLastSyncMs = maxOf(cachedLastSyncMs, result.serverTimeMs, maxEntryTimestamp)
                    CloudTrustSyncOutcome.Applied(
                        appliedCount = appliedCount,
                        etag = cachedEtag.orEmpty(),
                        serverTimeMs = result.serverTimeMs,
                    )
                }

                is TrustDeltaResult.NotModified -> {
                    result.etag?.takeIf { it.isNotBlank() }?.let { cachedEtag = it }
                    CloudTrustSyncOutcome.NotModified(etag = cachedEtag)
                }

                is TrustDeltaResult.Unavailable -> CloudTrustSyncOutcome.Unavailable(
                    reason = result.reason,
                )
            }
        }
    }

    /**
     * Resets cached ETag and sync timestamp cursor, optionally clearing active classifier overrides.
     */
    fun resetSyncCursor(clearClassifierOverrides: Boolean = false) {
        cachedEtag = null
        cachedLastSyncMs = 0L
        if (clearClassifierOverrides) {
            OfficialChannelClassifier.clearCloudTrustOverrides()
        }
    }

    private fun toCloudTrustOverride(entry: ChannelTrustEntryDto): CloudTrustOverride? {
        val cleanChannelId = entry.channelId.trim()
        if (cleanChannelId.isEmpty()) return null
        if (entry.deleted) {
            return CloudTrustOverride(
                channelId = cleanChannelId,
                trustTier = ChannelTrustTier.NON_OFFICIAL,
                deleted = true,
            )
        }
        val parsedTier = parseTrustTier(entry.trustTier) ?: return null
        return CloudTrustOverride(
            channelId = cleanChannelId,
            trustTier = parsedTier,
            deleted = false,
        )
    }

    private fun parseTrustTier(rawTier: String): ChannelTrustTier? {
        val normalized = rawTier.trim()
        if (normalized.isEmpty()) return null
        return ChannelTrustTier.entries.firstOrNull { tier ->
            tier.name.equals(normalized, ignoreCase = true)
        }
    }
}
