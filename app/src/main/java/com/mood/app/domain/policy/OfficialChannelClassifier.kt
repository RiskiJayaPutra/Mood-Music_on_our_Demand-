package com.mood.app.domain.policy

import com.mood.app.domain.model.ChannelTrustTier
import com.mood.app.domain.model.Track
import com.mood.app.domain.model.TrackCatalogSource
import java.net.URI
import java.util.concurrent.ConcurrentHashMap

/**
 * Cloud-synced channel trust registry entry applied as an O(1) dynamic overlay on
 * [OfficialChannelClassifier]. When [deleted] is `true`, any existing override for [channelId]
 * is removed so local deterministic heuristics resume cleanly.
 */
data class CloudTrustOverride(
    val channelId: String,
    val trustTier: ChannelTrustTier,
    val deleted: Boolean = false,
)

/**
 * Deterministic classifier separating official licensed Art Tracks & official artist/label channels
 * from fan reuploads, unofficial lyrics videos, covers, nightcore, and sped-up channels.
 *
 * Accounts for verified NewPipeExtractor v0.27.1 behaviors:
 * - `MUSIC_SONGS` results always report `isUploaderVerified == false` even though they are
 *   YouTube Music licensed Art Tracks.
 * - `VIDEOS` / `StreamInfo.relatedItems` collapse Verified Artist and generic 100K+ Verified into
 *   a single boolean, so large fan lyrics channels return `isUploaderVerified == true` and MUST
 *   be checked against unofficial blocklists BEFORE honoring the verified badge.
 */
object OfficialChannelClassifier {

    private val TOPIC_SUFFIX_REGEX = Regex("\\s*-\\s*topic$", RegexOption.IGNORE_CASE)
    private val VEVO_REGEX = Regex("([A-Za-z0-9]vevo$|\\bvevo\\b)", RegexOption.IGNORE_CASE)
    private val cloudTrustOverrides = ConcurrentHashMap<String, ChannelTrustTier>()

    /**
     * Applies a batch of cloud-synced channel trust overrides into the thread-safe O(1) registry.
     * Blank channel IDs are ignored. Returns the number of valid entries processed.
     */
    fun applyCloudTrustDelta(entries: List<CloudTrustOverride>): Int {
        var applied = 0
        for (entry in entries) {
            val normalizedId = normalizeChannelId(entry.channelId) ?: continue
            if (entry.deleted) {
                cloudTrustOverrides.remove(normalizedId)
            } else {
                cloudTrustOverrides[normalizedId] = entry.trustTier
            }
            applied++
        }
        return applied
    }

    /**
     * Clears all dynamically synced cloud channel trust overrides.
     */
    fun clearCloudTrustOverrides() {
        cloudTrustOverrides.clear()
    }

    /**
     * Returns the count of active cloud-synced channel trust overrides.
     */
    fun cloudTrustOverrideCount(): Int = cloudTrustOverrides.size

    /** Unofficial lyrics hubs, reupload channels, cover channels, and remix aggregators. */
    private val UNOFFICIAL_CHANNEL_REGEX = Regex(
        pattern = "(\\b(lyrics?|lirik|indolirik|the\\s*lirik|lyric\\s*video|7clouds|syrebralvibes|vibe\\s*music|" +
            "latin\\s*hype|cloudkid|trap\\s*nation|bass\\s*nation|nightcore|sped\\s*up|" +
            "speed\\s*up|slowed|reverb|karaoke|instrumental\\s*cover|piano\\s*cover|" +
            "guitar\\s*cover|acoustic\\s*cover|fan\\s*made|reupload|musik\\s*lirik|" +
            "lagu\\s*lirik|gudang\\s*lagu|indo\\s*lyrics?|chill\\s*tracks|aesthetic\\s*music|" +
            "unique\\s*vibes|taj\\s*tracks|cassis|shadow\\s*music|lyrics\\s*zone|top\\s*lyrics|" +
            "musik\\s*indo\\s*lirik|lagu\\s*hits\\s*lirik|cover\\s*musik|dj\\s*remix|" +
            "dj\\s*tiktok|dj\\s*viral)\\b|lirik\\d*$|lyrics\\d*$)",
        option = RegexOption.IGNORE_CASE,
    )

    /** Unofficial title markers (fan lyrics, karaoke, cover, nightcore, sped-up, reactions). */
    private val UNOFFICIAL_TITLE_REGEX = Regex(
        pattern = "\\b(lyrics?\\s*video|lirik\\s*lagu|with\\s*lyrics|karaoke|minus\\s*one|" +
            "cover\\s*by|covered\\s*by|fan\\s*made|sped\\s*up|speed\\s*up|nightcore|" +
            "slowed\\s*(\\+|and|&)\\s*reverb|8d\\s*audio|bass\\s*boosted|unofficial|" +
            "reaction|tutorial|chord|guitar\\s*lesson|tiktok\\s*version|jedag\\s*jedug|" +
            "dj\\s*viral|dj\\s*slow|koplo\\s*remix)\\b",
        option = RegexOption.IGNORE_CASE,
    )

    private val OFFICIAL_LYRIC_VIDEO_REGEX = Regex(
        pattern = "\\bofficial\\s+lyric\\s+video\\b",
        option = RegexOption.IGNORE_CASE,
    )

    private val OFFICIAL_TITLE_SIGNAL_REGEX = Regex(
        pattern = "\\bofficial\\s+(music\\s+video|video|audio|mv|visualizer|lyric\\s+video)\\b",
        option = RegexOption.IGNORE_CASE,
    )

    private val OFFICIAL_CHANNEL_SIGNAL_REGEX = Regex(
        pattern = "(\\s*-\\s*topic$|\\bofficial\\b|\\bvevo\\b|\\brecords\\b|\\bmusic\\b|\\bmusik\\b|\\brecordings\\b|\\bentertainment\\b)",
        option = RegexOption.IGNORE_CASE,
    )

    /** Normalized names of trusted Indonesian & Global record labels and official studio channels. */
    private val TRUSTED_OFFICIAL_LABEL_NAMES = setOf(
        "musica studio s",
        "musica studios",
        "trinity optima production",
        "sony music entertainment indonesia",
        "sony music indonesia",
        "warner music indonesia",
        "universal music indonesia",
        "hits records",
        "aquarius musikindo",
        "nagaswara official video",
        "nagaswara",
        "sun eater",
        "juni records",
        "demajors",
        "pro m",
        "pelangi records",
        "alfa records",
        "ascada musik",
        "88rising",
        "hybe labels",
        "smtown",
        "jyp entertainment",
        "yg entertainment",
        "starship",
        "1thek",
        "atlantic records",
        "republic records",
        "interscope records",
        "columbia records",
        "rca records",
        "xl recordings",
        "fueled by ramen",
        "island records",
        "def jam recordings",
        "capitol records",
        "warner records",
        "sony music",
        "universal music",
        "spinnin records",
        "monstercat",
        "bbc radio 1",
        "colors",
        "npr music",
        "vevo",
    )

    fun classify(
        title: String,
        uploaderName: String,
        uploaderUrl: String? = null,
        isUploaderVerified: Boolean = false,
        catalogSource: TrackCatalogSource = TrackCatalogSource.UNKNOWN,
        artworkUrl: String = "",
        isSquareArtThumbnail: Boolean = false,
        description: String? = null,
        category: String? = null,
        subscriberCount: Long = -1L,
        channelId: String? = null,
    ): ChannelTrustTier {
        if (catalogSource == TrackCatalogSource.LOCAL_DEVICE) {
            return ChannelTrustTier.LOCAL_DEVICE
        }

        if (cloudTrustOverrides.isNotEmpty()) {
            val resolvedChannelId = normalizeChannelId(channelId)
                ?: normalizeChannelId(extractChannelId(uploaderUrl))
            if (resolvedChannelId != null) {
                cloudTrustOverrides[resolvedChannelId]?.let { return it }
            }
        }

        val rawUploader = uploaderName.trim()
        val isTrustedLabel = isTrustedLabelChannel(rawUploader)
        val isVevo = VEVO_REGEX.containsMatchIn(rawUploader)
        val isTopic = isArtistTopicChannel(rawUploader)
        val isAutoGeneratedArtTrack = !description.isNullOrBlank() &&
            description.contains("Provided to YouTube by", ignoreCase = true) &&
            description.contains("Auto-generated by YouTube", ignoreCase = true)
        val isSquareArtHost = isSquareArtThumbnail ||
            artworkUrl.contains("lh3.googleusercontent.com", ignoreCase = true)

        // Step 1: Hard demote unofficial channels & fan titles FIRST (even if verified 100K+!)
        val hasUnofficialChannel = rawUploader.isNotBlank() &&
            !isTrustedLabel &&
            !isVevo &&
            !isTopic &&
            UNOFFICIAL_CHANNEL_REGEX.containsMatchIn(rawUploader)
        if (hasUnofficialChannel) {
            return ChannelTrustTier.NON_OFFICIAL
        }

        val isOfficialLyricVideoTitle = OFFICIAL_LYRIC_VIDEO_REGEX.containsMatchIn(title)
        val hasUnofficialTitle = UNOFFICIAL_TITLE_REGEX.containsMatchIn(title) &&
            !(isOfficialLyricVideoTitle && (isTrustedLabel || isVevo || isTopic || isUploaderVerified))

        // Step 2: Official Art Tracks (YouTube Music licensed catalog / "- Topic" / "Provided to YouTube by")
        if (isAutoGeneratedArtTrack) {
            return ChannelTrustTier.OFFICIAL_ART_TRACK
        }
        if (catalogSource == TrackCatalogSource.YOUTUBE_MUSIC_SONGS && !hasUnofficialTitle) {
            return ChannelTrustTier.OFFICIAL_ART_TRACK
        }
        if (isTopic && !hasUnofficialTitle) {
            return ChannelTrustTier.OFFICIAL_ART_TRACK
        }
        if (isSquareArtHost && !hasUnofficialTitle && catalogSource != TrackCatalogSource.YOUTUBE_WEB_VIDEOS) {
            return ChannelTrustTier.OFFICIAL_ART_TRACK
        }

        if (hasUnofficialTitle) {
            return ChannelTrustTier.NON_OFFICIAL
        }

        // Step 3: Official Artist Channels, VEVO, and Trusted Official Labels
        if (isVevo || isTrustedLabel) {
            return ChannelTrustTier.OFFICIAL_CHANNEL
        }

        // Step 3b: YouTube Music curated Song Radio (RDAMVM{videoId}) — NewPipeExtractor's
        // PlaylistInfo omits the Verified badge and serves 4:3 i.ytimg thumbnails even for
        // genuine Official Artist Channels (e.g. One Direction, Tulus, The Weeknd, King Gnu).
        // Unofficial lyric/cover/remix/nightcore channels & titles were already hard-demoted above.
        if (catalogSource == TrackCatalogSource.YOUTUBE_RADIO_MIX && rawUploader.isNotBlank()) {
            return ChannelTrustTier.OFFICIAL_CHANNEL
        }

        if (isUploaderVerified) {
            val hasExplicitOfficialTitle = OFFICIAL_TITLE_SIGNAL_REGEX.containsMatchIn(title)
            val uploaderMatchesArtistInTitle = uploaderMatchesTitleArtist(rawUploader, title)
            val isVerifiedMusicArtist = category.equals("Music", ignoreCase = true) &&
                subscriberCount >= 50_000L
            if (hasExplicitOfficialTitle || uploaderMatchesArtistInTitle || isVerifiedMusicArtist) {
                return ChannelTrustTier.OFFICIAL_CHANNEL
            }
        }

        // Step 4: Everything else is NON_OFFICIAL
        return ChannelTrustTier.NON_OFFICIAL
    }

    /**
     * Lightweight inference for legacy pre-v4.0.0 Room/Firestore snapshots missing explicit trust tier.
     */
    fun inferFromLegacySnapshot(
        id: String,
        title: String,
        artistName: String,
        artworkUrl: String,
        streamUrl: String,
    ): ChannelTrustTier {
        if (id.startsWith(Track.LOCAL_TRACK_ID_PREFIX) ||
            streamUrl.startsWith("content://", ignoreCase = true) ||
            streamUrl.startsWith("file://", ignoreCase = true)
        ) {
            return ChannelTrustTier.LOCAL_DEVICE
        }
        if (hasUnofficialSignal(title, artistName)) {
            return ChannelTrustTier.NON_OFFICIAL
        }
        if (isArtistTopicChannel(artistName) ||
            artworkUrl.contains("lh3.googleusercontent.com", ignoreCase = true)
        ) {
            return ChannelTrustTier.OFFICIAL_ART_TRACK
        }
        val normalizedArtist = normalizeName(artistName)
        if (VEVO_REGEX.containsMatchIn(artistName) || normalizedArtist in TRUSTED_OFFICIAL_LABEL_NAMES) {
            return ChannelTrustTier.OFFICIAL_CHANNEL
        }
        return ChannelTrustTier.UNKNOWN_LEGACY
    }

    fun hasUnofficialSignal(title: String, channelOrArtist: String): Boolean {
        val normChannel = normalizeName(channelOrArtist)
        if (normChannel in TRUSTED_OFFICIAL_LABEL_NAMES ||
            VEVO_REGEX.containsMatchIn(channelOrArtist) ||
            isArtistTopicChannel(channelOrArtist)
        ) {
            return false
        }
        if (channelOrArtist.isNotBlank() && UNOFFICIAL_CHANNEL_REGEX.containsMatchIn(channelOrArtist)) {
            return true
        }
        return UNOFFICIAL_TITLE_REGEX.containsMatchIn(title) &&
            !OFFICIAL_LYRIC_VIDEO_REGEX.containsMatchIn(title)
    }

    /**
     * Extracts canonical YouTube channel identifier (`UC...` or `@handle`) from an uploader URL.
     */
    fun extractChannelId(uploaderUrl: String?): String? {
        if (uploaderUrl.isNullOrBlank()) return null
        val uri = runCatching { URI(uploaderUrl.trim()) }.getOrNull() ?: return null
        val segments = uri.path.orEmpty().trim('/').split('/').filter { it.isNotBlank() }
        if (segments.isEmpty()) return null
        return when {
            segments.size >= 2 && segments[0].equals("channel", ignoreCase = true) -> segments[1]
            segments[0].startsWith("@") -> segments[0]
            segments.size >= 2 && (segments[0].equals("c", ignoreCase = true) || segments[0].equals("user", ignoreCase = true)) ->
                segments[1]
            else -> segments.lastOrNull()
        }?.takeIf { it.isNotBlank() }
    }

    /**
     * Checks whether a verified uploader name corresponds to the artist performing the track
     * (positive evidence required: `"Artist - Song"` match, artist token match in title, or
     * explicit official channel/label suffix without unofficial channel signals).
     */
    private fun uploaderMatchesTitleArtist(uploaderName: String, title: String): Boolean {
        val cleanUploader = normalizeName(uploaderName)
            .removeSuffix(" official")
            .removeSuffix(" music")
            .removeSuffix(" channel")
            .trim()
        if (cleanUploader.length < 2) return false

        val normalizedTitle = normalizeName(title)
        if (" $normalizedTitle ".contains(" $cleanUploader ")) return true

        // If title uses "Artist - Track" format, verify the artist half matches uploader;
        // otherwise a verified non-artist channel uploading "Adele - All I Ask" is rejected.
        val dashIdx = title.indexOf(" - ")
        if (dashIdx > 0) {
            val left = normalizeName(title.substring(0, dashIdx))
            val right = normalizeName(title.substring(dashIdx + 3))
            return (left.length >= 2 && (" $left ".contains(" $cleanUploader ") || " $cleanUploader ".contains(" $left "))) ||
                (right.length >= 2 && " $right ".contains(" $cleanUploader "))
        }

        // No " - " separator: require positive evidence instead of blindly trusting any verified uploader.
        val titleTokens = normalizedTitle.split(" ").filter { it.length >= 3 }.toSet()
        val uploaderTokens = cleanUploader.split(" ").filter { it.length >= 3 }
        if (uploaderTokens.isNotEmpty() && uploaderTokens.any { it in titleTokens }) {
            return true
        }

        return OFFICIAL_CHANNEL_SIGNAL_REGEX.containsMatchIn(uploaderName) &&
            !UNOFFICIAL_CHANNEL_REGEX.containsMatchIn(uploaderName)
    }

    /**
     * Returns `true` when [rawUploader] is a known official record label or a YouTube multi-channel
     * collab containing one (e.g., `"HITS Records and Mahalini"`).
     */
    internal fun isTrustedLabelChannel(rawUploader: String): Boolean {
        if (rawUploader.isBlank()) return false
        val normalizedFull = normalizeName(rawUploader)
        if (normalizedFull in TRUSTED_OFFICIAL_LABEL_NAMES) return true
        val segments = rawUploader.split(COLLAB_UPLOADER_SPLIT_REGEX)
        if (segments.size > 1) {
            return segments.any { seg -> normalizeName(seg) in TRUSTED_OFFICIAL_LABEL_NAMES }
        }
        return false
    }

    /**
     * Extracts the collaborating artist name from a multi-channel label uploader such as
     * `"HITS Records and Mahalini"` -> `"Mahalini"`, or `null` when only the label is present.
     */
    internal fun extractCollabArtistFromLabelUploader(rawUploader: String): String? {
        val segments = rawUploader.split(COLLAB_UPLOADER_SPLIT_REGEX)
            .map { it.trim() }
            .filter { it.isNotBlank() }
        if (segments.size < 2) return null
        val nonLabel = segments.firstOrNull { seg -> normalizeName(seg) !in TRUSTED_OFFICIAL_LABEL_NAMES }
            ?: return null
        return nonLabel
            .replace(OFFICIAL_CHANNEL_SUFFIX_CLEANUP_REGEX, "")
            .trim()
            .takeIf { it.length >= 2 }
    }

    private val COLLAB_UPLOADER_SPLIT_REGEX = Regex("\\s+and\\s+|\\s*&\\s*|\\s*,\\s*", RegexOption.IGNORE_CASE)
    private val OFFICIAL_CHANNEL_SUFFIX_CLEANUP_REGEX = Regex(
        pattern = "\\s+(official(\\s+youtube)?(\\s+channel)?|music|musik|channel)$",
        option = RegexOption.IGNORE_CASE,
    )

    /**
     * Returns `true` for genuine artist auto-generated `"- Topic"` channels while excluding
     * YouTube's generic `"Release - Topic"` umbrella channel.
     */
    internal fun isArtistTopicChannel(rawUploader: String): Boolean {
        val trimmed = rawUploader.trim()
        if (!TOPIC_SUFFIX_REGEX.containsMatchIn(trimmed)) return false
        val prefix = trimmed.replace(TOPIC_SUFFIX_REGEX, "").trim()
        return prefix.isNotEmpty() && !prefix.equals("Release", ignoreCase = true)
    }

    private fun normalizeChannelId(raw: String?): String? =
        raw?.trim()?.takeIf { it.isNotEmpty() }

    private fun normalizeName(raw: String): String =
        DomainTextNormalizer.normalizeBasic(raw)
}
