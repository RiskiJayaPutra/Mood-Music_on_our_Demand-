<div align="center">

<img src="app/src/main/res/mipmap-xxxhdpi/ic_launcher_round.png" alt="MOOD Application Logo" width="112" height="112" />

# MOOD — Music On Our Demand

**Native Android music streaming, local audio playback, real-time DSP, and hybrid cloud recommendation platform built with Kotlin, Jetpack Compose, AndroidX Media3, and Ktor.**

[![Version](https://img.shields.io/badge/version-6.0.0-111111?style=flat-square)](app/build.gradle.kts)
[![Kotlin](https://img.shields.io/badge/Kotlin-2.3.20-111111?style=flat-square)](gradle/libs.versions.toml)
[![Jetpack Compose](https://img.shields.io/badge/Compose%20BOM-2026.03.01-111111?style=flat-square)](gradle/libs.versions.toml)
[![Media3](https://img.shields.io/badge/Media3-1.10.1-111111?style=flat-square)](gradle/libs.versions.toml)
[![Android API](https://img.shields.io/badge/API-26%2B%20(Target%2035)-111111?style=flat-square)](app/build.gradle.kts)
[![Test Suite](https://img.shields.io/badge/Tests-495%20Passing-111111?style=flat-square)](app/src/test)

[Download APK](#download) | [Overview](#overview) | [Key Capabilities](#key-capabilities) | [Architecture](#architecture) | [Tech Stack](#tech-stack) | [Repository Layout](#repository-layout) | [Security Model](#security-model) | [Local Setup](#local-setup) | [Build & Verification](#build-and-verification) | [Release History](#release-history)

</div>

---

## Download

| Release | Version Code | Minimum Android | Size | Release Package |
| :---: | :---: | :---: | :---: | :--- |
| **`v6.0.0`** | `27` | Android 8.0 (API 26) | `6.40 MB` | [Download via GitHub Releases](https://github.com/RiskiJayaPutra/Mood-Music_on_our_Demand-/releases/latest) |

- **SHA-256 (`MOOD-v6.0.0.apk`)**: `1C7E8A7AA97805C18EF5E792325B36C0C80B4E642731337B3E16BC174A0904B7`
- **Installation**: Download `MOOD-v6.0.0.apk` from the latest GitHub Release (or update directly inside MOOD via the SHA-256 verified In-App Updater), allow installation from unknown sources if prompted, and install directly over any previous MOOD version. Release binaries are distributed via GitHub Releases rather than committed into the Git source tree.

---

## Overview

**MOOD (Music On Our Demand)** is a production-oriented Android music player and streaming client designed around Clean Architecture (`UI -> Domain -> Data`), unidirectional state flow, deterministic audio engineering, and offline-first reliability.

The repository contains two coordinated subsystems:

1. **Android Client (`app/`)**: Native Kotlin and Jetpack Compose application supporting official-first music discovery, context-aware recommendation and smart shuffle, real-time 5-band biquad DSP, dual-slot crossfade, Room `v9` queue, download-origin, and lyric translation persistence, Wi-Fi auto-sync LRU offline downloads, resumable SHA-256 in-app APK updates, local device audio management, multi-line synced lyrics with aligned romanization/Indonesian translation and Ultra-HD share card generation, responsive Jetpack Glance widgets, and Android Auto integration.
2. **Optional Hybrid Cloud Backend (`backend/`)**: Three-tier backend reference stack (Cloudflare Workers Edge Gateway, Google Cloud Run Kotlin/Ktor API, and Supabase PostgreSQL 16 with `pgvector` HNSW and Row-Level Security). The Android app remains fully functional standalone when no cloud endpoint is configured and seamlessly activates hybrid features when `MOOD_CLOUD_API_URL` is provided.

---

## Key Capabilities

### 1. Official-First Catalog, 4-Tier Search, and Anti-Duplication

- **Channel Trust Classification (`OfficialChannelClassifier`)**: Distinguishes YouTube Music licensed Art Tracks (`MUSIC_SONGS`, `- Topic`), Official Artist Channels (OAC), VEVO, and curated Indonesian/global record labels from unofficial lyrics reuploads, nightcore/sped-up channels, and fan covers. Supports O(1) dynamic runtime overrides synchronized from the cloud trust registry.
- **Discovery Visibility Policy (`TrackVisibilityPolicy`)**: Enforces official-first ranking across Home, pre-search recommendations, curated playlists, Autoplay Next Music, MOOD Radio, and Smart Shuffle. Non-official uploads appear on discovery surfaces only if explicitly liked by the user.
- **4-Tier Query-Intent Search (`SearchTracksUseCase`)**: Explicit user searches preserve full flexibility for artist covers and regional indie tracks while still prioritizing official releases:
  1. Exact title + requested artist match (Official)
  2. Exact title + requested artist match (Non-Official / Live, merging video results when song matches are scarce)
  3. Official original-artist release
  4. Other non-official matches, deduplicated by `(coreTitle, primaryArtist)`
- **Cross-Channel Core Song Deduplication (`CoreSongTitleDeduplicator`)**: Normalizes track titles by stripping uploader prefixes, `(Official Video)`, `(Lyrics)`, `(Cover)`, `(Acoustic)`, `(Live)`, and quality tags so Autoplay, Radio, and Smart Shuffle never queue another channel's upload of the currently playing, queued, or recently played song.
- **Context-Aware Next Music & Smart Shuffle**: Combines seed vibe/era/language similarity, 6-hour/24-hour artist and track cooldowns, exploration budget, and local time-of-day affinity buckets (`Morning`, `Afternoon`, `Evening`, `Late Night`) so recommendations adapt to the active track rather than looping only the user's most-played songs.

### 2. Media3 Playback Engine and Real-Time Audio DSP

- **Per-Track Loudness Normalization**: Extracts per-track `loudnessDb` metadata during stream resolution, attaches `EXTRA_LOUDNESS_DB` through `MediaItemMapper`, and applies session-guarded gain compensation via `MoodLoudnessNormalizer`.
- **Zero-Allocation 5-Band Equalizer & Bass Boost**: Custom biquad IIR filter bank (`MoodEqualizerAudioProcessor`) and dedicated fade gain line (`MoodFadeAudioProcessor`) with `tanh` soft-limiting and headroom control, supporting `PCM_16BIT`, `PCM_24BIT`, `PCM_32BIT`, and `PCM_FLOAT` streams.
- **Dual-Slot Crossfade & Gapless Protection**: Supports smooth crossfades even with linearized Shuffle enabled while automatically skipping crossfade on consecutive tracks from the same non-generic album (`CrossfadePolicy.isSameAlbumTransition`).
- **Adaptive Bitrate & Stream Resilience**: Prefers Opus/WebM (`itag 251`) and high-bitrate M4A (`itag 141`/`140`) on `HIGH`, efficient low-bitrate streams on `DATA_SAVER`, and automatic Wi-Fi vs. metered cellular switching on `AUTO`. Includes bounded cache-invalidation retry on CDN HTTP `403`/`410`/`503` and `SocketTimeoutException`.
- **Android Auto & System Media Integration**: Declares `automotive_app_desc.xml`, exposes structured browse trees via `MediaLibraryService`, supports Android 13+ lock-screen `onPlaybackResumption()`, and handles voice search via `onSearch()` and `onGetSearchResult()`.

### 3. Motion UI, Multi-Line Lyrics, and Ultra-HD Share Studio

- **60fps Motion Choreography (`MoodMotion`)**: Draw-phase animations (`graphicsLayer`, `DrawModifierNode` shimmer, draw-only animated equalizer bars), `SharedTransitionLayout` single-line search bar morphing into the Active Search screen with 10-item search history, and full `LocalReducedMotion` accessibility compliance.
- **Dedicated Artist & Album Detail Views**: Type-safe `ArtistDetail` and `AlbumDetail` routes backed by `ChannelInfo` and `PlaylistInfo` metadata.
- **Multi-Line Lyric Picker & Timing Offset**: Unified `LazyColumn` selection for both synced LRC and plain lyrics (`LyricSelectionPolicy`: 2-tap contiguous range, 1 to 5 lines, max 260 characters, auto-scroll pause during selection) plus manual synced timing offset controls (`-2.0s` to `+2.0s` in `250ms` increments).
- **Ultra-HD Offscreen Share Studio (`ShareCardRenderer` & `ShareStudioSheet`)**:
  - Live `0.5x` off-main WYSIWYG preview and pixel-exact `1.0x` lossless PNG export across **3 native ratios**: Story `9:16` (`1080x1920` with Instagram/WhatsApp safe zones), Feed `4:5` (`1080x1350`), and Square `1:1` (`1080x1080`).
  - **5 editorial presets**: *Aura Kaca*, *Editorial*, *Vinyl*, *Warna Penuh* (WCAG 2.1 contrast solver `>= 4.5:1`), and *Minimalis* (OLED black).
  - High-resolution artwork pipeline (`ArtworkUrlUpgrader`: Google Art `=w1200-h1200-l95-rj`, `maxresdefault` fallback cascade, automatic 4:3 letterbox black-bar removal, local `MediaMetadataRetriever` embedded cover extraction, 16-stop smoothstep gradients, 3.5% monochrome film grain anti-banding, and dynamic optical lyric scaling).
  - Direct export to Android Sharesheet, Instagram Story (`ADD_TO_STORY`), gallery (`Pictures/MOOD` via `MediaStore`), and clipboard.

### 4. Offline-First Storage, Local Audio, Widgets, and Themes

- **Room `v9` Persistence**: UID-partitioned local database with exported schemas (`v1` to `v9`) and verified migrations, including `persisted_queue` so custom and "Play Next" queues survive cold process restarts, `cached_lyric_translations` for offline translated/romanized lyrics, and `user_downloads.downloadOrigin` (`MANUAL` vs `AUTO_WIFI`) for safe Wi-Fi Auto-Sync LRU rotation.
- **Global Offline-Only Mode & Download Hygiene**: One-tap offline switch confining playback to local audio and verified offline downloads; synchronous `downloadOverWifiOnly` enforcement at `DownloadManager` startup; completion verification via `DownloadIndex` (`Download.STATE_COMPLETED`).
- **Local Music Power-User Features**: `MediaStore` scanner with `ContentObserver`, folder browser and folder exclusion list (to exclude voice notes or call recordings), uppercase format badges (`FLAC`, `WAV`, `MP3`, `M4A`, `OPUS`), and sibling `.lrc` sidecar lyrics loading.
- **Smart Auto-Playlists & Insights**: Automatically generates playable mixes (*Paling Sering Diputar*, *Favorit Terlupakan*, *Mix Malam*) and computes personal listening insights across four local time-of-day buckets synchronized to Firestore via chunked `WriteBatch`.
- **Responsive Glance Widget & Adaptive UI**: `SizeMode.Responsive` home screen widget (`2x2`, `4x1`, `4x2`, `4x3`) with binder-budget-safe downsampled artwork (`160x160`) and Like action; **MOOD Dark**, **AMOLED Pure Black (`#000000`)**, and **Light** themes; adaptive Material 3 `NavigationRail` on screens `>= 600dp`; shared Coil 3 `SingletonImageLoader` (100 MB disk cache + local `loadThumbnail` fetcher); and portable `.mood.json` backup export/import.

---

## Architecture

### Android Client (Clean Architecture)

```mermaid
flowchart LR
    subgraph UI["Presentation Layer (Jetpack Compose + Material 3)"]
        Screens["Screens & Modals\nHome, Search, Library, Artist, Album\nNowPlaying, ShareStudio, Insights, Settings"]
        VM["ViewModels\nStateFlow & One-Shot Events"]
        Surfaces["Glance Widget &\nAndroid Auto"]
    end

    subgraph Domain["Domain Layer (Pure Kotlin)"]
        Models["Models\nTrack, Playlist, ArtistDetail, AlbumDetail"]
        Policies["Policies & Engines\nOfficialChannelClassifier, TrackVisibilityPolicy\nCoreSongTitleDeduplicator, LyricSelectionPolicy\nSpotifyStyleTrackRecommender, SmartAutoPlaylistGenerator"]
        Contracts["Repository Interfaces & Use Cases"]
    end

    subgraph Data["Data & Media Layer"]
        Media3["Media3 1.10.1\nMoodPlaybackService, DSP Processors\nDownloadService, SleepTimerController"]
        Local["Room DB v7, DataStore Preferences\nMediaStore Local Audio & .lrc Sidecars"]
        Remote["NewPipeExtractor, LRCLIB\nFirebase Auth & Firestore\nMoodCloudApiClient (Optional)"]
    end

    Screens --> VM
    Surfaces --> Contracts
    VM --> Policies
    VM --> Contracts
    Policies --> Contracts
    Contracts -. implemented by .-> Media3
    Contracts -. implemented by .-> Local
    Contracts -. implemented by .-> Remote
```

### Hybrid Cloud Backend (Optional Tier)

```mermaid
flowchart LR
    App["MOOD Android App v4.0.0\nFirebase ID Token + App Check"] --> Edge["Cloudflare Workers Edge\nRS256 JWKS, ETag 304, Rate Limit"]
    App --> Firebase["Firebase Auth & Cloud Firestore\nOwner-Partitioned Sync"]
    Edge --> Ktor["Google Cloud Run API (Kotlin/Ktor)\nCatalog, Recommender, Fallback, Lyrics, Events, Insights"]
    Ktor --> Postgres["Supabase PostgreSQL 16 + pgvector\nHNSW 128-dim Embeddings & RLS"]
    Edge --> Redis["Upstash Redis\nSliding-Window Rate Limit"]
```

For full backend API contracts, PostgreSQL schema details, and deployment instructions, see [backend/README.md](backend/README.md).

---

## Tech Stack

| Layer | Technology & Version |
| :--- | :--- |
| Language & Build | Kotlin `2.3.20`, Android Gradle Plugin `9.0.1`, Gradle `9.1.0`, KSP `2.3.6`, JDK `17` |
| Android UI & Navigation | Jetpack Compose BOM `2026.03.01`, Material 3, Navigation Compose `2.9.0` (Type-Safe), Coil 3 `3.1.0`, Palette `1.0.0` |
| Audio & Playback | AndroidX Media3 `1.10.1` (`ExoPlayer`, `MediaLibraryService`, `DownloadService`, `OkHttpDataSource`), Custom Biquad & Fade DSP |
| Widgets & Automotive | Jetpack Glance `1.1.1` (`SizeMode.Responsive`), Android Auto `MediaLibraryService` |
| Local Persistence | Room `2.7.1` (Schema `v1` to `v7`), Preferences DataStore `1.1.4`, WorkManager `2.10.1` |
| Auth, Sync & Networking | Firebase BOM `35.2.0` (Auth, Firestore), Credential Manager `1.5.0`, OkHttp `4.12.0`, Kotlinx Serialization `1.8.0`, NewPipeExtractor `v0.27.1` |
| Dependency Injection | Dagger Hilt `2.59.2` |
| Cloud Backend (`backend/`) | Ktor `3.1.1` (Netty), PostgreSQL 16 + `pgvector` (HNSW + RLS), Cloudflare Workers (TypeScript), Upstash Redis |
| Automated Testing | JUnit `4.13.2`, MockK `1.13.17`, Turbine `1.2.0`, Coroutines Test `1.10.2`, Robolectric `4.14.1`, `ktor-server-test-host` `3.1.1` |

---

## Repository Layout

```text
.
├── app/
│   ├── build.gradle.kts                     # Android build config, R8 release signing, BuildConfig fields
│   ├── schemas/                             # Exported Room database schemas (v1 through v7)
│   └── src/
│       ├── main/
│       │   ├── AndroidManifest.xml          # Services, FileProvider, Instagram Story queries, Android Auto metadata
│       │   ├── res/                         # Ultra-HD monochrome launcher icons, themes, XML configs
│       │   └── java/com/mood/app/
│       │       ├── data/                    # Room DAOs/Entities, DataStore, Firestore, NewPipe, MediaStore, Cloud API client
│       │       ├── di/                      # Hilt modules (App, Database, Media, Network, Repository)
│       │       ├── domain/                  # Pure Kotlin models, policies, recommenders, lyric selection, repository contracts
│       │       ├── feature/                 # Modular UI features (auth, home, search, library, artist, album, player, insights, settings, widget)
│       │       ├── media/                   # Media3 service, DSP processors, download tracker, queue & sleep-timer controllers
│       │       └── ui/                      # Material 3 themes (Dark/AMOLED/Light), motion tokens, navigation, Share Studio
│       └── test/                            # 40 JVM/Robolectric test suites (235 tests)
├── backend/
│   ├── README.md                            # Backend API contract reference and production deployment guide
│   ├── .env.example                         # Placeholder environment template (no real credentials)
│   ├── api/                                 # Standalone Gradle Kotlin/Ktor Cloud Run service + Dockerfile + integration tests
│   ├── edge-worker/                         # Cloudflare Workers Edge Gateway (JWT/App Check, ETag cache, rate limiting)
│   └── supabase/migrations/                 # PostgreSQL 16 + pgvector HNSW + RLS migration SQL
├── firestore.rules                          # Cloud Firestore security rules with field, URL, and key-count validation
├── gradle/libs.versions.toml                # Centralized dependency version catalog
├── local.properties.example                 # Local SDK & optional cloud API URL template
└── keystore.properties.example              # Release signing keystore template
```

---

## Security Model

- **Zero Secrets in Version Control**: `app/google-services.json`, `local.properties`, `keystore.properties`, `backend/.env`, and `*.jks`/`*.keystore` files are excluded via `.gitignore`.
- **Cloud Firestore Rules ([firestore.rules](firestore.rules))**: Strictly enforces `request.auth.uid == userId` ownership, validates track URL schemes (`https://` or `http://`, rejecting `javascript:`/`data:`), enforces non-negative integer constraints across all four time-of-day listening buckets, caps affinity document keys (`<= 32`), and disables `list` enumeration on unlisted `shared_playlists`.
- **Cloud Backend Hardening**: Enforces RS256 JWKS verification for Firebase Auth and App Check tokens at the Edge Worker, constant-time shared-secret verification between Edge and Cloud Run, strict video ID regex validation to prevent SSRF, atomic SHA-256 `Idempotency-Key` enforcement on playback event ingestion (`422` on payload mismatch, `409` on in-flight duplicates), and PostgreSQL Row-Level Security on every table.
- **Client Network Safety**: `MoodCloudConfig` rejects cleartext HTTP URLs in production (allowing cleartext exclusively on strict loopback authorities for automated tests) and performs zero cloud requests when `MOOD_CLOUD_API_URL` is blank.

---

## Local Setup

### Prerequisites

- **JDK 17** (`JAVA_HOME` configured to JDK 17)
- **Android SDK** with `compileSdk 36`, `targetSdk 35`, and `minSdk 26`
- **Firebase Project** (Authentication + Cloud Firestore)

### Configuration Steps

1. **Clone the repository**:
   ```bash
   git clone https://github.com/RiskiJayaPutra/Mood-Music_on_our_Demand-.git
   cd Mood-Music_on_our_Demand-
   ```
2. **Configure `local.properties`** from [local.properties.example](local.properties.example):
   ```properties
   sdk.dir=C:\\Users\\<USER>\\AppData\\Local\\Android\\Sdk
   # Optional: enable hybrid cloud backend integration
   # MOOD_CLOUD_API_URL=https://api.example.com
   ```
3. **Configure Firebase**:
   - Place your downloaded `google-services.json` at `app/google-services.json`.
   - Enable **Email/Password** and **Google Sign-In** in Firebase Authentication and register your debug/release SHA-1 fingerprints.
   - Deploy [firestore.rules](firestore.rules) to Cloud Firestore.
4. *(Optional)* **Configure Release Signing**:
   - Copy [keystore.properties.example](keystore.properties.example) to `keystore.properties` and populate your release keystore credentials.

---

## Build and Verification

Run the following commands from the repository root (PowerShell on Windows):

```powershell
# Run all 393 Android unit & Robolectric tests (63 suites)
.\gradlew.bat :app:testDebugUnitTest

# Run all 21 Ktor Cloud Backend HTTP & security tests (3 suites)
.\gradlew.bat -p backend\api test

# Assemble Debug APK
.\gradlew.bat :app:assembleDebug

# Assemble minified & resource-shrunk Release APK (with lintVitalRelease)
.\gradlew.bat :app:assembleRelease
```

### Build Outputs

- **Debug APK**: `app/build/outputs/apk/debug/app-debug.apk`
- **Release APK**: `app/build/outputs/apk/release/app-release.apk`

### Installing to a Connected Android Device via ADB

```powershell
adb install -r app\build\outputs\apk\release\app-release.apk
adb shell am start -n com.mood.app/.MainActivity
```

---

## Release History

| Version | Highlights |
| :---: | :--- |
| **`v6.0.0`** | Major Feature & Cloud Release: Added Spotify-style Swipe-to-Queue on `TrackRow`, Room `v10` (`MIGRATION_9_10`) persisting `persisted_queue.isUserQueued` across cold restarts and `followed_artists` for the new Library Artists tab + Follow button and Deezer Related Artists shelf on `ArtistDetailScreen`; added 5-mode Tune Your Up Next (`UpNextTuning`) in `SpotifyStyleTrackRecommender` & `QueueBottomSheet`; added zero-API-key Spotify & YouTube/YTM URL Playlist Importer (`ExternalPlaylistImportClient`, `ImportExternalPlaylistUseCase`, `ImportPlaylistSheet`) with live matching progress; added permissionless Bluetooth Auto-EQ (`BluetoothAudioDeviceObserver`, `BluetoothAutoEqCoordinator`, and per-device presets in `AudioEffectsBottomSheet`); upgraded `InsightsScreen` into MOOD Wrapped with monthly/3-month/yearly/all-time period filters, hero portrait card, and dominant vibe badge; added Japanese Romaji-to-Hiragana lyric search (`LyricRomanizer.romajiToHiragana`), persisted `"Lewati versi ini"` skip-update option, and `gradlew` executable CI fix; and built full MOOD Jam real-time WebSocket Listening Party + XSS-safe OpenGraph Universal Shared Playlist web preview (`GET /share/playlist/{shareId}` + `mood://playlist/shared/{shareId}` Android deep-link) across Ktor `backend/api`, Cloudflare Edge Worker, and Android `MoodJamClient`. |
| **`v5.6.0`** | 3-Zone Spotify-Style Queue, Real Artist Portraits & Smart Search v2: Rebuilt manual queue insertion into a 3-zone FIFO model (`QueueMutationCoordinator`, `PlayerControllerManager`, `PlaybackState`, `QueueBottomSheet`) so "Tambahkan ke Antrean" inserts strictly after the current track in FIFO order (`1 -> 2 -> 3 -> 4..8`) ahead of playlist/autoplay tails, promotes autoplay duplicates without cloning, locks Zone 1 during Shuffle/skip-rerank/refresh, and renders inline section headers ("Antrean Kamu" vs "Putar Otomatis Berikutnya") without breaking drag-and-drop; replaced the hardcoded person icon on `NowPlayingAboutArtistCard` ("Tentang artis") with a 6h-cached artist portrait resolver (`YouTubeCatalogService` + Deezer `picture_xl` + multi-URL `ArtistAvatar` fallback cascade) across Now Playing, `ArtistDetailScreen`, Search, and `InsightsScreen`, added a record-label channel identity guard (`HITS Records`, `BBC Radio 1`, etc.), and wired Search/Insights artist clicks directly to `ArtistDetailScreen`; upgraded Search with Deezer `/search/track` song popularity hints, `TrackAffinity` + history personalization in `TrackVisibilityPolicy`, strict typo `didYouMean` triggering, expanded ID/EN/non-music autocomplete filtering, parallel language-adaptive lyric search + romaji matching (`LyricSnippetMatcher` + 8-candidate `SearchTracksByLyricsUseCase`), Deezer-enriched Artist Search with superstar typo prioritization, and Spotify-style Top Artist Card in the Songs tab. |
| **`v5.5.0`** | Full-Stack Audit & Hardening: Fixed Light & AMOLED theme token leakage across screens/sheets/bars, backward artwork swipe desync in `NowPlayingArtworkPager`, `Modifier.Node` migration (`pressScale`/`entranceReveal`), `drawWithCache` & Glance IPC throttling, shared `CollectUiEvents` & `LazyListDragDropState`, `ForceDarkContent` + 48dp touch targets, and removed ~545 LOC of dead UI code; hardened Media3 with `launchFutureResult` on all 6 session callbacks, background `DownloadManager` fallback for API 26+ `WifiOfflineSyncWorker`, zero main-thread SQLite/`runBlocking` ANR risks, dual-player crossfade & `DownloadTracker` battery-drain + `waitingForWifi` `StateFlow` conflation fixes, re-enabled 30s background lyric pre-caching, and `itag`-preserving mid-stream retries; hardened `firestore.rules`, fail-closed SHA-256 + hop-by-hop redirect validation in `InAppApkUpdater`, D2D Firebase Auth backup exclusions, composite-PK `trimTranslations`, Mood pagination off-by-one, cancellable OkHttp extensions, and pure domain `SearchTracksByLyricsUseCase`; unified `DomainTextNormalizer` + O(1) `MutableCoreTitleIndex`, fixed 3 recommender scoring/pacing bugs & `TimeOfDayRecommender` bucket scoring, and completed `UserSettings` backup coverage; and hardened Cloud Backend / Edge Worker / Supabase (fixed `android-ci.yml` + strict Edge Worker `tsconfig.json`, 30s JWKS cooldown & pre-auth IP rate limiting, Cloudflare cache & header hygiene, PostgreSQL insights/URI/transaction fixes, SQL migration `0003`, SSRF/413/edge-secret guards, and 8 new backend security tests). |
| **`v5.4.0`** | Spotify-Grade Discovery & Smart Search Overhaul: Resolved two live-QA P0 regressions by classifying curated `RDAMVM` AutoMix items via `TrackCatalogSource.YOUTUBE_RADIO_MIX` (preserving strict unofficial channel/title blocks while preventing official `RDAMVM` tracks from dropping as `NON_OFFICIAL`) and replacing raw truncation in `YouTubeRadioService.sliceRelatedBundle` with stratified official-first provenance interleaving; extracted real performing artists on official record-label uploads (`HITS Records`, `Musica Studios`, etc.) in `YouTubeMapper`; added Multi-Artist Taste-Intersection signature hit discovery (`discoverTasteIntersectionHits` + `getArtistTopHits` with real global `externalPopularityRank` and peer rotation), 5-slot anti-boring unplayed discovery pacing, and True Skip-Pivot tail replacement in `PlayerControllerManager`; and upgraded Search to skip unnecessary `VIDEOS` blending when official studio matches exist, collapse reverse-order fan lyric uploads, rank artist queries by real streaming popularity, filter non-music autocomplete junk, and power Pre-Search recommendations through `SpotifyStyleTrackRecommender`. |
| **`v5.3.0`** | Next-Track Intelligence Upgrade: Added zero-API-key `HybridMusicGraphEnricher` running iTunes Search (`primaryGenreName` + exact `releaseYear`) and Deezer Public Artist Graph (`/artist/{id}/related`) in parallel with `RDAMVM` behind strict timeouts and bounded LRU caches; added `RELATED_ARTIST_GRAPH` hybrid fusion in `YouTubeRadioService` pulling official songs from up to 3 collaborative peer artists; introduced `GenreFamily` taxonomy and `genreAffinityScore` in `TrackContextExtractor`; activated Session Trajectory Window (last 2-3 `>=30s` listens), Room `morning/afternoon/evening/lateNightListenMs` Time-of-Day personal & contextual scoring, and `seedLanguage == UNKNOWN` match fix in `SpotifyStyleTrackRecommender`; and hardened `AutoplayRadioCoordinator.selectCompatibleTasteSeeds` to reject genre/vibe-clashing likes. |
| **`v5.2.1`** | Single-Artist Monopoly Prevention on Next / Autoplay: Capped seed-artist dominance in `YouTubeRadioService` (`MAX_SAME_ARTIST_IN_RADIO_BUNDLE = 4`) and gated StreamInfo related, contextual non-seed discovery search, and 2-hop expansion on `nonSeedOfficialCount` so artist-heavy `RDAMVM` mixes cannot starve other artists; enforced per-artist pre-capping before `SAMPLING_TOP_K` temperature sampling plus cross-batch 6-track recent artist penalties in `SpotifyStyleTrackRecommender` (preserving up to 2-3 spaced hits per artist without adjacent repeats or infinite artist loops); and updated `AutoplayRadioCoordinator` emergency fallback to search `"<artist> similar songs"` first. |
| **`v5.2.0`** | Track 2 Production Cloud Backend & Android Wiring: Connected Ktor `backend/api` (`5.2.0`) to Supabase PostgreSQL via `HikariCP` + `PostgresMoodPersistenceStore` (`prepareThreshold=0` for Transaction Pooler `:6543`) with automatic standalone fallback and SQL migration `0002_mood_v5_shared_translations_and_releases.sql`; replaced placeholder stream fallback with `PipedHttpStreamFallbackResolver` (allowlisted HTTPS upstreams + SSRF protection); added Shared Lyric Translation Cache (`GET/PUT /v1/lyrics/{trackId}/translation`), Dynamic App Release endpoint (`GET /v1/app/release` with `ETag` `304`), Lazy Catalog Ingestion on playback telemetry batches, and Cloudflare Edge Worker route updates; and wired `MoodCloudApiClient` & `MoodCloudSyncCoordinator` actively into Android startup trust-registry sync, shared cloud lyric translations, and stream fallback recovery. |
| **`v5.1.0`** | Track 1 Android Logic Polish: Instant Next stream pre-resolve on Wi-Fi/HIGH after Autoplay append & Play Next while preserving cellular Data Saver 15s guard; `LyricTranslationClient` chorus deduplication + automatic drift-detection binary-split alignment (1:1 timestamp fidelity) and persisted `defaultLyricDisplayMode` preference across songs; Room `v9` (`MIGRATION_8_9`) adding `user_downloads.downloadOrigin` (`MANUAL` vs `AUTO_WIFI`) powering `WifiOfflineSyncPlanner` LRU rotation without ever touching manual downloads; process-scoped resumable `InAppApkUpdater` (HTTP `206` Range resume + full SHA-256 verification) and `StreamItagConfigRegistry` runtime `itag` priority overrides from `release-manifest.json`. |
| **`v5.0.1`** | Next-Track & Recommendation Queue Fix: Fixed stuck Next button on Search/non-official single-track queues by never caching completed-empty recommendation `Deferred`s in `AutoplayRadioCoordinator`; added multi-tier anti-dead-end candidate fallbacks (`RD{videoId}` standard YouTube Mix when `RDAMVM` is empty, fan-upload title artist extraction in `YouTubeRadioService`, artist search fallback, and Official trending fallback); enabled manual Next to advance past `RepeatMode.ONE` (matching Spotify/YouTube Music); switched Search *Rekomendasi Cepat* and Home *Mungkin Kamu Suka* clicks to single-track seed queues so Next adapts to the chosen song while keeping *Lanjutkan Mendengarkan*, *Sering Kamu Putar*, and *Mix Waktu* sequential; and added a Next-button spinner plus `"Menyiapkan lagu berikutnya..."` feedback when lookup exceeds 1s. |
| **`v5.0.0`** | Phase 4 High-Value Features: SHA-256 verified In-App Update Downloader & Installer (`InAppApkUpdater` with HTTPS host allowlist, APK magic-byte check, streaming SHA-256 verification, FileProvider handoff, and live progress UI in `ForceUpdateScreen` and Settings); Smart Auto-Cache / Wi-Fi Offline Sync (`WifiOfflineSyncPlanner`, `WifiOfflineSyncWorker`, and DataStore-driven `WifiOfflineSyncScheduler` constrained to unmetered Wi-Fi + battery-not-low with 15/25/50 track cap and 250 MB storage guard); Lyrics Romanization & Indonesian Translation (`LyricRomanizer` offline Japanese Kana/Hepburn & Korean Hangul/Revised Romanization, `LyricTranslationClient` batch JP/KR/EN -> ID + Kanji romanization, Room `v8` `cached_lyric_translations` with `MIGRATION_7_8`, and `Asli` / `Romaji` / `Terjemahan ID` / `Romaji + ID` pills in `FullScreenLyricsOverlay`). |
| **`v4.4.0`** | Phase 3 Structural Refactoring & Performance: Split 3 largest core files with zero behavior change (`PlayerControllerManager` -> `QueueMutationCoordinator` + `AutoplayRadioCoordinator` + `NextTrackPreResolver`; `ShareCardRenderer` `2,391 -> 696` LOC -> `ArtworkPaletteSampler` + `LyricCardPainter` + `VinylCardPainter` + `StatsCardPainter` + `ShareCardSharer`; `YouTubeMusicClient` `1,539 -> 284` LOC -> `YouTubeSearchService` + `YouTubeRadioService` + `YouTubeCatalogService`); embedded ART Baseline Profile (`androidx.profileinstaller` + `baseline-prof.txt` -> `assets/dexopt/baseline.prof`); eliminated 500ms tick recompositions on `NowPlayingArtworkPager` and `ShareStudioSheet`; cut Insights Share Studio bitmap RAM by ~90% (`320px` thumbnail decoding + disposal cleanup); and added `app/src/androidTest` device smoke test suite (`MoodDeviceSmokeTest`). |
| **`v4.3.0`** | Phase 2 Algorithm & Performance Upgrade: Home recommendations upgraded to YouTube Radio AutoMix (`RDAMVM`) multi-seed provenance with automatic Official trending backfill; Next-Track provenance-aware `viewCount=0` scoring, Session Neighbor Language Inference for Indonesian/multilingual tracks, skip-adaptive exploration cadence (`1/3` -> `1/5`), and Smart Shuffle vibe continuity; Search popularity tie-breaker for identical Official titles, clickable typo-correction banner (*Mungkin maksud Anda*), Indonesian lyric contraction expansion, and background lyric pre-caching on positive listens (`>30s`); plus `PlaybackErrorFormatter` extraction and explicit Compose `contentType` slot reuse across all Library lists. |
| **`v4.2.1`** | Search by Lyrics (`Lirik` tab + automatic lyric detection on `Lagu` with local Room index, Official-First YouTube lookup, and parallel LRCLIB quote verification); Source error elimination via `itag 250` (70 kbps Opus) cellular priority, ranked multi-itag HTTP 403/503 failover, quality-scoped `streamCache` isolation (`HIGH` vs `DATA_SAVER`), and recovery cache eviction; clean `onTaskRemoved` playback and notification teardown on Android Recents swipe-dismiss; multi-seed post-filter backfill fixing sparse Search recommendations; enhanced redacted Crash & Storage Diagnostic Reports; and GitHub Actions CI (`android-ci.yml` + `release-apk.yml`). |
| **`v4.2.0`** | Adaptive Taste Graph recommendation engine with multi-seed (`A+B+C->D`) taste blending, `viewCount` popularity floor, adaptive user language learning with South Asian/Middle Eastern anti-drift hard-gate, and 2–3 spaced popular songs per artist; YouTube Music `RDAMVM` Radio provenance integration; compact/fuzzy same-song deduplication across channels and variants; 4-layer Data Saver featuring `AUTO` cellular bitrate default, tiered `226px`/`544px`/`1080px` artwork loading, skip-safe ExoPlayer `LoadControl`, and configurable Smart Audio Cache (`300 MB` / `500 MB` / `1 GB`). |
| **`v4.1.0`** | Parallel provenance-preserving Next-Track engine with 20-minute LRU cache, strict language isolation (Indonesian, English, Japanese, Korean, Mandarin), tiered fast-skip penalties, 500-row skip/cooldown affinity recall, 3-track sliding-window Smart Shuffle anti-clustering, and dynamic MOOD Radio; 150ms Live Autocomplete search with 5-minute LRU cache, Indonesian colloquial/typo normalization (`hati2`, `yg`, `gak`, Levenshtein-1), version-aware dedup (`live`/`acoustic`), and multi-word local audio search; LRCLIB title/artist/duration validation, Indonesian/K-Pop label upload parsing, `[offset:]` & Enhanced LRC support, and 24-hour negative caching; proactive Next-Track Stream Pre-Resolution (20s lookahead), adaptive chunked range downloads (`512 KiB` -> `1.5 MiB`) with mid-transfer 403/timeout recovery, `onPlayerError` auto-recovery, offline playlist sync protection, and non-dismissible Force Update Gate (`release-manifest.json` + Firestore `app_config/release`). |
| **`v4.0.0`** | Official-First & Non-Official Liked-Only discovery engine with cross-channel core-title deduplication and 4-tier query-intent search; 60fps `MoodMotion` home overhaul (Mood Mixer removed from Home) and `SharedTransitionLayout` single-line search with history; 1 to 5-line Lyric Picker (synced & plain) and Ultra-HD Share Studio (`9:16`, `4:5`, `1:1`, 5 editorial presets, direct IG Story, `Pictures/MOOD` export); active `EXTRA_LOUDNESS_DB` normalization, Opus/AUTO quality, crossfade with shuffle + same-album gapless exclusion, 24/32-bit PCM DSP; Room `v7` cold-restart `persisted_queue`, Global Offline Mode, Coil 3 `SingletonImageLoader`, Artist/Album detail screens, responsive Glance widget with artwork, local folder exclude + `.lrc`, lyric timing offset, Smart Auto-Playlists, Dark/AMOLED/Light themes, adaptive `NavigationRail`, monochrome HD branding, and Cloud Backend v4.0 stack (`backend/`). |
| **`v3.5.0`** | Context-first smart recommendation engine, artist/track cooldowns, exploration budget, and linearized Smart Shuffle. |
| **`v3.4.0`** | Major UI/UX overhaul: modularized `NowPlaying` with `HorizontalPager` and pull-down-to-collapse, `MiniPlayer` swipe-to-skip, unified `MoodModalBottomSheet`, drag-to-reorder playlists, 48dp touch targets, and full Indonesian localization. |
| **`v3.3.x`** | Audio DSP `tanh` soft-limiter & headroom control, Room `v5`–`v6` migrations with time-of-day buckets, `ContentObserver` MediaStore updates, off-main ShareCard rendering, and Android Auto browse tree hardening. |
| **`v3.0.0` – `v3.2.0`** | Core MOOD v3 foundation: 5-band Equalizer, local device audio playback, MOOD Insights, LRCLIB synced lyrics, Glance widget, bulk multi-select actions, and `.mood.json` portable backup. |
