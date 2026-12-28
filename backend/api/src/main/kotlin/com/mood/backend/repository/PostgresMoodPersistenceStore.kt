package com.mood.backend.repository

import com.mood.backend.model.AppReleaseResponse
import com.mood.backend.model.ChannelTrustEntryDto
import com.mood.backend.model.PlaybackEventDto
import com.mood.backend.model.RemoteStreamConfigDto
import com.mood.backend.model.SharedLyricTranslationDto
import com.mood.backend.service.IndexedCatalogTrack
import com.mood.backend.service.TitleNormalizer
import com.zaxxer.hikari.HikariConfig
import com.zaxxer.hikari.HikariDataSource
import java.io.Closeable
import java.net.URI
import java.net.URLDecoder
import java.nio.charset.StandardCharsets
import java.sql.Timestamp
import java.time.Instant
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.builtins.serializer
import kotlinx.serialization.json.Json
import org.slf4j.LoggerFactory

/**
 * Production PostgreSQL / Supabase persistence store backed by HikariCP.
 * Configured with `prepareThreshold=0` for Supabase Transaction Pooler (`:6543`) compatibility,
 * and strictly uses parameterized PreparedStatements everywhere.
 */
class PostgresMoodPersistenceStore(
    private val dataSource: HikariDataSource,
    private val json: Json = Json { ignoreUnknownKeys = true },
) : MoodPersistenceStore, Closeable {

    override val backendKind: String = "postgresql"

    private val stringListSerializer = ListSerializer(String.serializer())

    override fun loadTrustEntries(limit: Int): List<ChannelTrustEntryDto> {
        val sql = """
            SELECT channel_id, channel_name, trust_tier, is_verified, deleted, updated_at_ms
            FROM public.channel_trust_registry
            ORDER BY updated_at_ms ASC, channel_id ASC
            LIMIT ?
        """.trimIndent()
        val result = mutableListOf<ChannelTrustEntryDto>()
        dataSource.connection.use { conn ->
            conn.prepareStatement(sql).use { ps ->
                ps.setInt(1, limit.coerceIn(1, 50_000))
                ps.executeQuery().use { rs ->
                    while (rs.next()) {
                        result += ChannelTrustEntryDto(
                            channelId = rs.getString("channel_id"),
                            channelName = rs.getString("channel_name"),
                            trustTier = rs.getString("trust_tier"),
                            isVerified = rs.getBoolean("is_verified"),
                            deleted = rs.getBoolean("deleted"),
                            updatedAtMs = rs.getLong("updated_at_ms"),
                        )
                    }
                }
            }
        }
        return result
    }

    override fun upsertTrustEntry(entry: ChannelTrustEntryDto) {
        val sql = """
            INSERT INTO public.channel_trust_registry
                (channel_id, channel_name, trust_tier, is_verified, deleted, updated_at, updated_at_ms)
            VALUES (?, ?, ?, ?, ?, now(), ?)
            ON CONFLICT (channel_id) DO UPDATE SET
                channel_name = EXCLUDED.channel_name,
                trust_tier = EXCLUDED.trust_tier,
                is_verified = EXCLUDED.is_verified,
                deleted = EXCLUDED.deleted,
                updated_at = now(),
                updated_at_ms = EXCLUDED.updated_at_ms
        """.trimIndent()
        dataSource.connection.use { conn ->
            conn.prepareStatement(sql).use { ps ->
                ps.setString(1, entry.channelId)
                ps.setString(2, entry.channelName)
                ps.setString(3, entry.trustTier)
                ps.setBoolean(4, entry.isVerified)
                ps.setBoolean(5, entry.deleted)
                ps.setLong(6, entry.updatedAtMs)
                ps.executeUpdate()
            }
        }
    }

    override fun upsertCanonicalTrack(indexedTrack: IndexedCatalogTrack) {
        val track = indexedTrack.track
        val ensureChannelSql = """
            INSERT INTO public.channel_trust_registry
                (channel_id, channel_name, trust_tier, is_verified, deleted, updated_at, updated_at_ms)
            VALUES (?, ?, ?, ?, false, now(), ?)
            ON CONFLICT (channel_id) DO NOTHING
        """.trimIndent()
        val upsertTrackSql = """
            INSERT INTO public.canonical_tracks
                (primary_video_id, isrc, title, normalized_title, artist_name, channel_id, trust_tier,
                 release_year, duration_sec, loudness_lufs, bpm, energy, valence, updated_at)
            VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, now())
            ON CONFLICT (primary_video_id) DO UPDATE SET
                title = EXCLUDED.title,
                normalized_title = EXCLUDED.normalized_title,
                artist_name = EXCLUDED.artist_name,
                trust_tier = EXCLUDED.trust_tier,
                duration_sec = EXCLUDED.duration_sec,
                updated_at = now()
        """.trimIndent()
        dataSource.connection.use { conn ->
            val previousAutoCommit = conn.autoCommit
            conn.autoCommit = false
            try {
                conn.prepareStatement(ensureChannelSql).use { ps ->
                    ps.setString(1, track.channelId)
                    ps.setString(2, indexedTrack.channelName.ifBlank { track.artistName })
                    ps.setString(3, track.trustTier)
                    ps.setBoolean(4, track.trustTier != "NON_OFFICIAL")
                    ps.setLong(5, System.currentTimeMillis())
                    ps.executeUpdate()
                }
                conn.prepareStatement(upsertTrackSql).use { ps ->
                    ps.setString(1, track.primaryVideoId)
                    ps.setString(2, track.isrc)
                    ps.setString(3, track.title)
                    ps.setString(4, TitleNormalizer.coreTitle(track.title))
                    ps.setString(5, track.artistName)
                    ps.setString(6, track.channelId)
                    ps.setString(7, track.trustTier)
                    if (track.releaseYear != null) ps.setInt(8, track.releaseYear) else ps.setNull(8, java.sql.Types.SMALLINT)
                    ps.setInt(9, track.durationSec.coerceAtLeast(1))
                    if (track.loudnessLufs != null) ps.setDouble(10, track.loudnessLufs) else ps.setNull(10, java.sql.Types.DOUBLE)
                    if (track.bpm != null) ps.setDouble(11, track.bpm) else ps.setNull(11, java.sql.Types.DOUBLE)
                    if (track.energy != null) ps.setDouble(12, track.energy) else ps.setNull(12, java.sql.Types.DOUBLE)
                    if (track.valence != null) ps.setDouble(13, track.valence) else ps.setNull(13, java.sql.Types.DOUBLE)
                    ps.executeUpdate()
                }
                conn.commit()
            } catch (ex: Throwable) {
                runCatching { conn.rollback() }
                throw ex
            } finally {
                runCatching { conn.autoCommit = previousAutoCommit }
            }
        }
    }

    override fun getSharedLyricTranslation(trackId: String, targetLang: String): SharedLyricTranslationDto? {
        val sql = """
            SELECT track_id, target_lang, source_lang, translated_lines::text, romanized_lines::text
            FROM public.shared_lyric_translations
            WHERE track_id = ? AND target_lang = ?
            LIMIT 1
        """.trimIndent()
        dataSource.connection.use { conn ->
            conn.prepareStatement(sql).use { ps ->
                ps.setString(1, trackId)
                ps.setString(2, targetLang)
                ps.executeQuery().use { rs ->
                    if (!rs.next()) return null
                    val translated = json.decodeFromString(stringListSerializer, rs.getString(4))
                    val romanized = json.decodeFromString(stringListSerializer, rs.getString(5))
                    return SharedLyricTranslationDto(
                        trackId = rs.getString(1),
                        targetLang = rs.getString(2),
                        sourceLang = rs.getString(3),
                        translatedLines = translated,
                        romanizedLines = romanized,
                    )
                }
            }
        }
    }

    override fun upsertSharedLyricTranslation(translation: SharedLyricTranslationDto, updatedBy: String?) {
        val sql = """
            INSERT INTO public.shared_lyric_translations
                (track_id, target_lang, source_lang, line_count, translated_lines, romanized_lines, updated_by, updated_at)
            VALUES (?, ?, ?, ?, ?::jsonb, ?::jsonb, ?, now())
            ON CONFLICT (track_id, target_lang) DO UPDATE SET
                source_lang = EXCLUDED.source_lang,
                line_count = EXCLUDED.line_count,
                translated_lines = EXCLUDED.translated_lines,
                romanized_lines = EXCLUDED.romanized_lines,
                updated_by = EXCLUDED.updated_by,
                updated_at = now()
        """.trimIndent()
        dataSource.connection.use { conn ->
            conn.prepareStatement(sql).use { ps ->
                ps.setString(1, translation.trackId)
                ps.setString(2, translation.targetLang)
                ps.setString(3, translation.sourceLang)
                ps.setInt(4, translation.translatedLines.size)
                ps.setString(5, json.encodeToString(stringListSerializer, translation.translatedLines))
                ps.setString(6, json.encodeToString(stringListSerializer, translation.romanizedLines))
                if (updatedBy != null) {
                    ps.setString(7, updatedBy)
                } else {
                    ps.setNull(7, java.sql.Types.VARCHAR)
                }
                ps.executeUpdate()
            }
        }
    }

    override fun getActiveRelease(): AppReleaseResponse? {
        val sql = """
            SELECT version_code, version_name, min_required_version_code, mandatory, title, message,
                   release_notes, download_url, apk_url, sha256, data_saver_itags, high_quality_itags
            FROM public.app_releases
            WHERE active = true
            ORDER BY version_code DESC
            LIMIT 1
        """.trimIndent()
        dataSource.connection.use { conn ->
            conn.prepareStatement(sql).use { ps ->
                ps.executeQuery().use { rs ->
                    if (!rs.next()) return null
                    val dataSaver = (rs.getArray("data_saver_itags")?.array as? Array<*>)
                        ?.mapNotNull { (it as? Number)?.toInt() }
                        .orEmpty()
                    val highQuality = (rs.getArray("high_quality_itags")?.array as? Array<*>)
                        ?.mapNotNull { (it as? Number)?.toInt() }
                        .orEmpty()
                    return AppReleaseResponse(
                        versionCode = rs.getInt("version_code"),
                        versionName = rs.getString("version_name"),
                        minRequiredVersionCode = rs.getInt("min_required_version_code"),
                        mandatory = rs.getBoolean("mandatory"),
                        title = rs.getString("title"),
                        message = rs.getString("message"),
                        releaseNotes = rs.getString("release_notes"),
                        downloadUrl = rs.getString("download_url"),
                        apkUrl = rs.getString("apk_url"),
                        sha256 = rs.getString("sha256"),
                        streamConfig = RemoteStreamConfigDto(
                            dataSaverItags = dataSaver,
                            highQualityItags = highQuality,
                        ),
                    )
                }
            }
        }
    }

    override fun upsertRelease(release: AppReleaseResponse) {
        val sql = """
            INSERT INTO public.app_releases
                (version_code, version_name, min_required_version_code, mandatory, title, message,
                 release_notes, download_url, apk_url, sha256, data_saver_itags, high_quality_itags,
                 active, published_at)
            VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, true, now())
            ON CONFLICT (version_code) DO UPDATE SET
                version_name = EXCLUDED.version_name,
                min_required_version_code = EXCLUDED.min_required_version_code,
                mandatory = EXCLUDED.mandatory,
                title = EXCLUDED.title,
                message = EXCLUDED.message,
                release_notes = EXCLUDED.release_notes,
                download_url = EXCLUDED.download_url,
                apk_url = EXCLUDED.apk_url,
                sha256 = EXCLUDED.sha256,
                data_saver_itags = EXCLUDED.data_saver_itags,
                high_quality_itags = EXCLUDED.high_quality_itags,
                active = true
        """.trimIndent()
        dataSource.connection.use { conn ->
            val dataSaverArray = conn.createArrayOf("int4", release.streamConfig.dataSaverItags.toTypedArray())
            val highQualityArray = conn.createArrayOf("int4", release.streamConfig.highQualityItags.toTypedArray())
            try {
                conn.prepareStatement(sql).use { ps ->
                    ps.setInt(1, release.versionCode)
                    ps.setString(2, release.versionName)
                    ps.setInt(3, release.minRequiredVersionCode)
                    ps.setBoolean(4, release.mandatory)
                    ps.setString(5, release.title)
                    ps.setString(6, release.message)
                    ps.setString(7, release.releaseNotes)
                    ps.setString(8, release.downloadUrl)
                    ps.setString(9, release.apkUrl)
                    ps.setString(10, release.sha256)
                    ps.setArray(11, dataSaverArray)
                    ps.setArray(12, highQualityArray)
                    ps.executeUpdate()
                }
            } finally {
                runCatching { dataSaverArray.free() }
                runCatching { highQualityArray.free() }
            }
        }
    }

    override fun appendPlaybackEvent(userId: String, event: PlaybackEventDto): Boolean {
        val sql = """
            INSERT INTO public.playback_events
                (user_id, event_id, video_id, title, artist_name, channel_id, played_ms,
                 duration_ms, local_hour, outcome, played_at)
            VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
            ON CONFLICT (user_id, event_id) DO NOTHING
        """.trimIndent()
        dataSource.connection.use { conn ->
            conn.prepareStatement(sql).use { ps ->
                ps.setString(1, userId)
                ps.setString(2, event.eventId)
                ps.setString(3, event.videoId)
                ps.setString(4, event.title)
                ps.setString(5, event.artistName)
                ps.setString(6, event.channelId)
                ps.setLong(7, event.playedMs)
                ps.setLong(8, event.durationMs)
                ps.setInt(9, event.localHour)
                ps.setString(10, event.outcome)
                ps.setTimestamp(11, Timestamp.from(Instant.ofEpochMilli(event.playedAtMs)))
                return ps.executeUpdate() > 0
            }
        }
    }

    override fun loadPlaybackEvents(userId: String, sinceMs: Long): List<PlaybackEventDto> {
        val sql = """
            SELECT event_id, video_id, title, artist_name, channel_id, played_ms, duration_ms,
                   local_hour, outcome, played_at
            FROM public.playback_events
            WHERE user_id = ? AND played_at >= ?
            ORDER BY played_at DESC
            LIMIT 2000
        """.trimIndent()
        val result = mutableListOf<PlaybackEventDto>()
        dataSource.connection.use { conn ->
            conn.prepareStatement(sql).use { ps ->
                ps.setString(1, userId)
                ps.setTimestamp(2, Timestamp.from(Instant.ofEpochMilli(sinceMs)))
                ps.executeQuery().use { rs ->
                    while (rs.next()) {
                        result += PlaybackEventDto(
                            eventId = rs.getString("event_id"),
                            videoId = rs.getString("video_id"),
                            title = rs.getString("title"),
                            artistName = rs.getString("artist_name"),
                            channelId = rs.getString("channel_id"),
                            playedMs = rs.getLong("played_ms"),
                            durationMs = rs.getLong("duration_ms"),
                            localHour = rs.getInt("local_hour"),
                            outcome = rs.getString("outcome"),
                            playedAtMs = rs.getTimestamp("played_at").time,
                        )
                    }
                }
            }
        }
        return result
    }

    override fun close() {
        dataSource.close()
    }

    internal data class ParsedJdbcConfig(
        val jdbcUrl: String,
        val username: String?,
        val password: String?,
    )

    companion object {
        private val logger = LoggerFactory.getLogger(PostgresMoodPersistenceStore::class.java)

        internal fun parseDatabaseUrl(
            rawUrl: String,
            envUser: String? = null,
            envPassword: String? = null,
        ): ParsedJdbcConfig {
            val trimmed = rawUrl.trim()
            val normalizedForUri = when {
                trimmed.startsWith("jdbc:postgresql://", ignoreCase = true) ->
                    "postgresql://" + trimmed.substring("jdbc:postgresql://".length)
                trimmed.startsWith("postgresql://", ignoreCase = true) ->
                    "postgresql://" + trimmed.substring("postgresql://".length)
                trimmed.startsWith("postgres://", ignoreCase = true) ->
                    "postgresql://" + trimmed.substring("postgres://".length)
                else -> throw IllegalArgumentException(
                    "Unsupported DATABASE_URL scheme; expected jdbc:postgresql://, postgresql://, or postgres://"
                )
            }

            val uri = URI(normalizedForUri)
            val host = uri.host?.takeIf { it.isNotBlank() }
                ?: throw IllegalArgumentException("DATABASE_URL is missing a valid host")

            var uriUser: String? = null
            var uriPassword: String? = null
            val rawUserInfo = uri.rawUserInfo
            if (!rawUserInfo.isNullOrEmpty()) {
                val colonIdx = rawUserInfo.indexOf(':')
                if (colonIdx >= 0) {
                    uriUser = URLDecoder.decode(rawUserInfo.substring(0, colonIdx), StandardCharsets.UTF_8)
                    uriPassword = URLDecoder.decode(rawUserInfo.substring(colonIdx + 1), StandardCharsets.UTF_8)
                } else {
                    uriUser = URLDecoder.decode(rawUserInfo, StandardCharsets.UTF_8)
                }
            }

            val portPart = if (uri.port > 0) ":${uri.port}" else ""
            val pathPart = uri.rawPath.orEmpty().ifBlank { "/postgres" }
            val queryPart = uri.rawQuery?.takeIf { it.isNotBlank() }?.let { "?$it" }.orEmpty()
            val cleanJdbcUrl = "jdbc:postgresql://$host$portPart$pathPart$queryPart"

            val resolvedUser = envUser?.trim()?.takeIf { it.isNotEmpty() } ?: uriUser?.takeIf { it.isNotEmpty() }
            val resolvedPassword = envPassword?.takeIf { it.isNotEmpty() } ?: uriPassword?.takeIf { it.isNotEmpty() }

            return ParsedJdbcConfig(
                jdbcUrl = cleanJdbcUrl,
                username = resolvedUser,
                password = resolvedPassword,
            )
        }

        /**
         * Creates a [PostgresMoodPersistenceStore] when `DATABASE_URL` (JDBC, `postgresql://`, or `postgres://`)
         * is configured in the environment, or returns `null` for standalone in-memory mode when unset.
         *
         * Fails fast when `DATABASE_URL` is configured but invalid/unreachable unless
         * `ALLOW_IN_MEMORY_FALLBACK=true` is explicitly set.
         */
        fun fromEnvironmentOrNull(env: (String) -> String? = System::getenv): PostgresMoodPersistenceStore? {
            val rawUrl = env("DATABASE_URL")?.trim().orEmpty()
            if (rawUrl.isEmpty()) return null

            val allowFallback = env("ALLOW_IN_MEMORY_FALLBACK").equals("true", ignoreCase = true)
            return try {
                val parsed = parseDatabaseUrl(
                    rawUrl = rawUrl,
                    envUser = env("DATABASE_USER"),
                    envPassword = env("DATABASE_PASSWORD"),
                )
                val config = HikariConfig().apply {
                    jdbcUrl = parsed.jdbcUrl
                    parsed.username?.let { username = it }
                    parsed.password?.let { password = it }
                    maximumPoolSize = (env("DATABASE_MAX_POOL")?.toIntOrNull() ?: 8).coerceIn(2, 20)
                    connectionTimeout = 5_000L
                    idleTimeout = 60_000L
                    maxLifetime = 900_000L
                    // Required for Supabase PgBouncer Transaction Pooler (:6543)
                    addDataSourceProperty("prepareThreshold", "0")
                    if (!parsed.jdbcUrl.contains("sslmode=", ignoreCase = true)) {
                        addDataSourceProperty("sslmode", "require")
                    }
                }
                PostgresMoodPersistenceStore(HikariDataSource(config))
            } catch (err: Exception) {
                if (allowFallback) {
                    logger.error(
                        "Failed to initialize PostgreSQL store; falling back to in-memory (ALLOW_IN_MEMORY_FALLBACK=true): {}",
                        err.message
                    )
                    null
                } else {
                    logger.error("Failed to initialize PostgreSQL store from DATABASE_URL: {}", err.message)
                    throw IllegalStateException(
                        "PostgreSQL persistence initialization failed (set ALLOW_IN_MEMORY_FALLBACK=true to allow fallback)",
                        err
                    )
                }
            }
        }
    }
}
