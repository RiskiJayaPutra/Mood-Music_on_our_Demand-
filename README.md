# MOOD (Music On Our Demand)

Native Android music streaming & offline download app built with Kotlin, Jetpack Compose, Material 3, Hilt, Room (`v2`), Firebase, AndroidX Media3 (`1.10.1`), and YouTube Music discovery/streaming via NewPipeExtractor (`v0.27.1`).

## Features (V1)

- Firebase Auth (Email/Password & Google Sign-In via Credential Manager) + Cloud Firestore library sync (`liked_tracks`, `playlists`).
- YouTube Music discovery, search, curated playlists, and lazy `ResolvingDataSource` streaming + offline caching/downloads (`DownloadService` + `DownloadManager`).
- Spotify-style Next Music & Autoplay recommender (`SpotifyStyleTrackRecommender`) with 30-second positive/early-skip bandit feedback persisted in Room `TrackAffinityEntity` and personalized Home shelves (*Sering Kamu Putar* & *Mungkin Kamu Suka*).

## Local Setup

1. **JDK & Android SDK**
   - Requires JDK 17 (`JAVA_HOME` pointing to JDK 17, e.g. `Microsoft\jdk-17.0.17.10-hotspot`).
   - Requires Android SDK (`compileSdk 36`, `minSdk 26`, `targetSdk 35`).
2. **Configuration (`local.properties`)**
   - Set `sdk.dir=<path-to-android-sdk>` in `local.properties` (git-ignored).
   - No music API key is required for YouTube Music extraction (`JAMENDO_CLIENT_ID` in `local.properties` is legacy/optional).
3. **Firebase (`app/google-services.json`)**
   - Place your Firebase Android config file at `app/google-services.json` (git-ignored).
   - Register your debug/release keystore SHA-1 in Firebase Console for Google Sign-In.

## Build & Test

```powershell
.\gradlew.bat :app:testDebugUnitTest
.\gradlew.bat :app:assembleDebug
```
