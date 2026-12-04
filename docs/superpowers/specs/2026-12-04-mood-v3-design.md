# MOOD (Music On Our Demand) V3 Architecture & Roadmap Spec

**Date:** 2026-12-04  
**Branch:** `feat/mood-v3` (branched from `feat/mood-v2` @ `f96cdce`)  
**Target Baseline:** `compileSdk = 36`, `targetSdk = 35`, `minSdk = 26`, Media3 `1.10.1`, Compose BOM `2026.03.01`, Room v4, Jetpack Glance `1.1.1`.

## Goals
1. **Community Release Readiness (~30+ users):** Consistent release keystore signing, R8 shrinking/obfuscation, per-UID Firestore security rules, lightweight in-app update manifest checking, and shareable redacted diagnostic reports.
2. **Pro Audio Tuning:** In-app 5-band Equalizer, Bass Boost, presets, and playback speed/pitch control bound to Media3 audio session.
3. **Hybrid Local + Streaming Library:** `MediaStore` scanner for device MP3/FLAC/M4A files playable alongside streaming tracks with LRCLIB lyric matching.
4. **Social Playlist Sharing & Visual Cards:** Unlisted `mood://playlist/{shareId}` snapshots and generated visual Now Playing / Lyric Quote / Insights share cards.
5. **MOOD Radio & Mood Mixer:** Continuous track radio & customizable multi-mood energy blending.
6. **Portable Backup & Android Auto Readiness:** `.mood.json` library export/import, optional cross-device resume, and `MediaLibraryService` browse tree.
7. **Visual & Gesture Polish:** Palette adaptive album-art backdrop and player swipe/double-tap gestures.

## Vertical Slices
| Step | Scope | Key Modules / Files | Verification Gate |
| --- | --- | --- | --- |
| **Step 0** | Release signing, R8 rules, `firestore.rules`, redacted `AppDiagnosticLogger`, `AppUpdateChecker`, Settings UI integration | `app/build.gradle.kts`, `proguard-rules.pro`, `firestore.rules`, `core/diagnostics/*`, `feature/settings/*` | Unit tests + `:app:assembleDebug` + `:app:assembleRelease` |
| **Step 1** | Audio Effects (5-band Equalizer, BassBoost, presets) + Playback Speed/Pitch | `media/audio/*`, `UserSettings`, `NowPlayingScreen`, `SettingsScreen` | Audio/Prefs unit tests + APK build |
| **Step 2** | Local Device Audio Scanner (`MediaStore`) + Hybrid Queue & Library tab | `data/local/media/*`, `LibraryScreen`, `SearchScreen` | Scanner/Repo unit tests + APK build |
| **Step 3** | Shared Playlist Links (`shared_playlists`) + Visual Share Card Generator | `FirestoreLibraryDataSource`, `MoodNavHost`, `ShareCardRenderer` | Deep-link & card render tests + APK build |
| **Step 4** | MOOD Radio ("Start Radio") + Custom Mood Mixer | `SpotifyStyleTrackRecommender`, `HomeScreen`, `PlayerControllerManager` | Recommender & VM tests + APK build |
| **Step 5** | JSON Backup/Restore + Cross-Device Resume + Android Auto Browse Tree | `BackupUseCase`, `MoodPlaybackService` | Serialization & service tests + APK build |
| **Step 6** | Palette Adaptive Backdrop + Player Swipe/Tap Gestures | `NowPlayingScreen`, `MiniPlayer`, `LyricsSheet` | UI state tests + final release verification |
