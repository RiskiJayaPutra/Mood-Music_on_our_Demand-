# MOOD (Music On Our Demand) V1 — Design Document

> **As-Built V1 Update (Shipped on `feat/mood-v1` → `main`):**
> Selama implementasi & pengujian perangkat fisik V1, beberapa komponen inti di-upgrade melampaui draf awal di bawah:
> - **Sumber Musik**: Bermigrasi dari Jamendo API v3.0 ke **YouTube Music / YouTube via `NewPipeExtractor v0.27.1`** (`data/remote/youtube/*`, `YouTubeStreamResolvingDataSourceFactory`) sehingga lagu berlisensi mainstream tersedia tanpa API key dan stream URL ter-resolve secara lazy saat playback/download.
> - **Firebase Compatibility**: `firebase-bom` di-upgrade ke `35.2.0` agar `protolite-well-known-types` kompatibel dengan `protobuf-javalite` milik `NewPipeExtractor`.
> - **Smart Autoplay & Personalisasi Home**: Ditambahkan `SpotifyStyleTrackRecommender` (30s positive play / early-skip bandit feedback, artist spacing, like & history affinity) serta tabel Room v2 `track_affinities` (`MIGRATION_1_2`) untuk menyalakan section **Sering Kamu Putar** dan **Mungkin Kamu Suka** di `HomeScreen`.

## 1. Intent & Why
**MOOD** adalah aplikasi streaming musik Android mirip Spotify yang berfokus pada pengalaman memilih dan mendengarkan musik berdasarkan suasana hati (*mood*), dengan dukungan penuh pemutaran di latar belakang dan pengunduhan lagu untuk diputar secara offline.

Tujuan V1 adalah menghadirkan aplikasi pemutar musik Android yang utuh, legal, stabil, dan cepat dipakai oleh pengguna terdaftar (skala user kecil), tanpa harus membangun server backend musik sendiri.

---

## 2. Goals, Non-Goals & Anti-Goals

### Goals (V1)
- **Autentikasi Wajib**: Semua pengguna harus login terlebih dahulu (Email/Password atau Google Sign-In via Firebase Auth); sesi persisten otomatis hingga user logout.
- **Katalog & Streaming Legal**: Streaming katalog lagu, artis, album, dan kurasi mood/genre dari **Jamendo API v3.0**.
- **Pengalaman Berbasis Mood**: Pemilih *Mood* cepat di Home (*Chill, Focus, Happy, Sad, Energetic, Romantic*) yang memfilter katalog dan memengaruhi aksen visual pemutar.
- **Pemutar Musik Utuh**: *MiniPlayer* persisten di atas navigasi bawah, layar *Now Playing* penuh (artwork + palet warna dinamis, play/pause, seekbar, next/prev, shuffle, repeat, antrean/*queue*, tombol like & download), serta kontrol notifikasi/lockscreen & audio focus via `MediaSessionService`.
- **Offline Download di Folder Aplikasi**: Lagu yang diunduh tersimpan di folder privat aplikasi (`Android/data/<package>/files/Music/downloads`) menggunakan Media3 `DownloadService` + `DownloadManager`, sehingga tetap dapat diputar tanpa internet.
- **Sinkronisasi User (Small Scale)**: *Liked Songs* dan *Custom Playlists* tersinkronisasi per akun di Cloud Firestore, dengan cache lokal di Room agar tetap responsif saat offline.

### Non-Goals (Ditunda ke V2+)
- Akun tamu (*guest mode*) atau pemakaian tanpa login.
- Ekspor file audio ke folder publik `Music/MOOD/` (`MediaStore`) agar tampil di File Manager umum.
- Fitur lirik tersinkronisasi, equalizer DSP kustom, crossfade, Google Cast, Android Auto, atau Home Widget (Glance).
- Backend server streaming sendiri / upload lagu oleh user.
- Fitur sosial (follow user lain, collaborative playlist, listening party).

### Anti-Goals (Yang Harus Dihindari)
- Jangan membuat atau melepas instance `ExoPlayer` di dalam composable/list item.
- Jangan mengandalkan `WorkManager` custom Worker untuk mengelola download audio (wajib memakai `DownloadService` + `DownloadManager` Media3).
- Jangan mencampur dependensi Android/Media3/Room/Firebase ke dalam layer `domain`.
- Jangan menyimpan `JAMENDO_CLIENT_ID` secara hardcoded di source code yang di-commit (gunakan `local.properties` + `BuildConfig`).

---

## 3. Constraints & Keputusan Pengguna
- **Platform**: Android Native (Kotlin 100%, Jetpack Compose, Material 3), `minSdk 26`, `targetSdk 35` (compileSdk 35/36 sesuai SDK lokal).
- **Sumber Musik**: Jamendo API v3.0 (`https://api.jamendo.com/v3.0/`), membutuhkan `client_id` gratis (non-komersial). Hanya track dengan izin `audiodownload_allowed == true` (atau URL download valid) yang bisa diunduh.
- **Auth & Cloud Data**: Firebase Auth (Email/Password + Google Sign-In via Credential Manager) + Cloud Firestore (`users/{uid}/liked_tracks`, `users/{uid}/playlists`).
- **Penyimpanan Offline**: Folder privat aplikasi (`getExternalFilesDir(Environment.DIRECTORY_MUSIC)/downloads` → `Android/data/<package>/files/Music/downloads`). Data terhapus otomatis bila aplikasi di-uninstall; tidak butuh izin storage runtime di Android 10+.
- **Batasan TargetSdk 35+**:
  - `MediaSessionService` menggunakan `foregroundServiceType="mediaPlayback"` + izin `FOREGROUND_SERVICE_MEDIA_PLAYBACK` & `POST_NOTIFICATIONS` (runtime Android 13+).
  - `DownloadService` menggunakan `foregroundServiceType="dataSync"` + `WorkManagerScheduler` (resumable bila terkena batas 6 jam atau syarat jaringan).

---

## 4. Approaches Considered

| Opsi | Deskripsi | Trade-off | Keputusan |
| :--- | :--- | :--- | :--- |
| **1. Single-Module Clean Architecture (Feature-based packages di `:app`)** | Satu modul Gradle `:app` dengan pemisahan paket ketat (`core/`, `domain/`, `data/`, `media/`, `feature/`, `di/`). | Build cepat, minim boilerplate Gradle, tetap menjaga aturan dependensi bersih untuk Room + Firestore + Media3 + Jamendo. Mudah dipecah ke multi-module di masa depan. | **Dipilih** |
| **2. Multi-Module Clean Architecture (`:app`, `:core:*`, `:feature:*`)** | Modul Gradle terpisah per layer dan fitur. | Isolasi kompilasi sangat ketat, tetapi lambat di setup awal dan berlebihan (*over-engineered*) untuk skala V1. | Ditolak |
| **3. Simple MVVM (UI → ViewModel → Repository)** | Tanpa layer UseCase & batas domain terpisah. | Cepat di awal, namun ViewModel cepat membengkak karena harus menyatukan state Jamendo, Room, Firestore, dan Media3. | Ditolak |

---

## 5. Tech Stack & Package Structure

### Tech Stack
- **Build & DI**: Gradle Kotlin DSL + Version Catalog (`libs.versions.toml`), Hilt (`hilt-android`, `hilt-navigation-compose`).
- **UI**: Jetpack Compose + Material 3, Navigation Compose (multi-backstack antar tab), Coil 3 (image loading + Palette/color extraction untuk gradien Now Playing), Edge-to-Edge.
- **Media**: AndroidX Media3 (`media3-exoplayer`, `media3-session`, `media3-datasource-okhttp`, `media3-exoplayer-workmanager`, `media3-ui`).
- **Network**: Retrofit + OkHttp + `kotlinx-serialization-json`.
- **Local Persistence**: Room (track cache, liked/playlist local mirror, recent plays) + Preferences DataStore (last played track ID, position, shuffle/repeat mode, last selected mood).
- **Backend**: Firebase BOM (`firebase-auth`, `firebase-firestore`) + Android Credential Manager (`androidx.credentials`) untuk Google Sign-In.
- **Testing**: JUnit / Kotest, MockK, `kotlinx-coroutines-test`, Turbine (untuk Flow).

### Package Layout (`com.mood.app`)
```text
com.mood.app/
├── domain/                    # Pure Kotlin (NO Android/Media3/Room/Firebase imports)
│   ├── model/                 # Track, Playlist, MoodCategory, UserProfile, DownloadStatus, PlaybackState
│   ├── repository/            # AuthRepository, MusicRepository, LibraryRepository, DownloadRepository, PlayerRepository
│   └── usecase/               # GetTracksByMoodUseCase, SearchTracksUseCase, ToggleLikeUseCase, DownloadTrackUseCase, dll.
├── data/
│   ├── remote/jamendo/        # JamendoApiService, DTOs, ApiKeyInterceptor
│   ├── remote/firebase/       # FirebaseAuthDataSource, FirestoreLibraryDataSource
│   ├── local/db/              # MoodDatabase, Entities, DAOs (TrackDao, PlaylistDao, HistoryDao)
│   ├── local/prefs/           # PlaybackPreferences (DataStore)
│   └── repository/            # Implementasi Repository + mapper DTO/Entity <-> Domain
├── media/
│   ├── service/               # MoodPlaybackService (MediaSessionService), MoodDownloadService (DownloadService)
│   ├── controller/            # PlayerControllerManager (MediaController lifecycle & StateFlow bridge)
│   ├── download/              # Media3 DownloadManager, DownloadTracker (membaca DownloadIndex), Cache provider
│   └── audio/                 # AudioAttributes (USAGE_MEDIA, CONTENT_TYPE_MUSIC), handleAudioFocus, handleAudioBecomingNoisy
├── feature/
│   ├── auth/                  # LoginScreen, RegisterScreen, AuthViewModel
│   ├── home/                  # HomeScreen (Mood Chips + Trending + Mood Feed), HomeViewModel
│   ├── search/                # SearchScreen (debounced query + Mood/Genre filter), SearchViewModel
│   ├── library/               # LibraryScreen (Liked Songs, Playlists, Downloaded), PlaylistDetailScreen
│   └── player/                # MiniPlayerBar, NowPlayingScreen, QueueBottomSheet, PlayerViewModel
├── ui/
│   ├── theme/                 # Dark-first Spotify/Mood color tokens, Typography, Shapes
│   ├── components/            # TrackRow, MoodChip, AlbumCard, ShimmerPlaceholder, ErrorState
│   └── navigation/            # MoodNavHost, TopLevelDestination (Home, Search, Library), AuthGate
└── di/                        # NetworkModule, DatabaseModule, FirebaseModule, MediaModule, RepositoryModule
```

---

## 6. Arsitektur Alur Data & Komponen Inti

### A. Auth & Data Sync Flow (Offline-First & Multi-Account Safe)
1. `MainActivity` mengamati `AuthRepository.currentUser` (`StateFlow<User?>`).
2. Jika `null` → tampilkan alur `Auth` (Login/Register/Google Sign-In). Setelah login berhasil → masuk ke `MainScaffold` (Home/Search/Library + MiniPlayer).
3. **Firestore Offline Queue + Denormalized Snapshots → Room**:
   - `LibraryRepository` memanfaatkan **offline persistence bawaan Firestore SDK** + snapshot listener yang memproyeksikan perubahan ke **Room** (`liked_tracks`, `playlists`, `history`) berpartisi `userId` (`uid`).
   - Mutasi saat offline (like/unlike, buat/ubah playlist) otomatis mengantre di cache offline Firestore dan tersinkronisasi ke cloud begitu koneksi kembali (Room di-update secara optimis / lewat snapshot lokal).
   - Dokumen Firestore `users/{uid}/liked_tracks/{trackId}` dan `users/{uid}/playlists/{playlistId}` (menyimpan array `tracks` terurut) menyimpan **snapshot metadata `Track` ter-denormalisasi** (`id`, `title`, `artistName`, `albumName`, `durationSec`, `artworkUrl`, `streamUrl`, `downloadUrl`, `isDownloadAllowed`) sehingga perangkat baru/offline langsung bisa menampilkan Library tanpa memanggil ulang Jamendo API.
4. **Kebijakan Logout (Simpan per Akun `uid`)**:
   - Semua tabel library & riwayat di Room (`liked_tracks`, `playlists`, `history`, serta tabel relasi kepemilikan download `user_downloads`) dipartisi berdasarkan `uid`.
   - Saat logout: `PlayerControllerManager` menghentikan playback, listener Firestore dilepas, dan sesi DataStore user aktif direset; namun **file download di `Android/data/...` dan cache Room milik `uid` tersebut tetap disimpan** agar ketika user yang sama login kembali, seluruh lagu offline & library langsung tersedia. Akun lain yang login di HP yang sama hanya melihat data dan daftar download milik `uid`-nya sendiri (penghapusan fisik dari `DownloadManager` hanya dilakukan bila tidak ada lagi `uid` yang mereferensikan `trackId` tersebut).

### B. Media3 Playback & Offline Cache Architecture
- **Single Playback Owner**: `MoodPlaybackService` (`MediaSessionService`) memiliki 1 instance `ExoPlayer` dan 1 `MediaSession`.
  - Konfigurasi `AudioAttributes`: `USAGE_MEDIA`, `CONTENT_TYPE_MUSIC`, `setAudioAttributes(attrs, true)` (handle audio focus otomatis), `setHandleAudioBecomingNoisy(true)`.
  - State posisi terakhir & antrean disimpan berkala / saat pause ke DataStore (scoped per `uid`) agar tahan *process death*.
- **Download & Cache Sharing (Penting agar Offline Jalan Mulus)**:
  - `DownloadCache` menggunakan `SimpleCache` di `getExternalFilesDir(Environment.DIRECTORY_MUSIC)/downloads` dengan `NoOpCacheEvictor` (agar file unduhan tidak pernah terhapus otomatis oleh LRU).
  - `ExoPlayer` memakai `CacheDataSource.Factory` yang membaca dari `DownloadCache` terlebih dahulu (`setCacheWriteDataSinkFactory(null)` untuk playback biasa atau memakai `LeastRecentlyUsedCacheEvictor` terpisah untuk stream cache di `cacheDir/media_stream_cache`), sehingga jika sebuah track sudah diunduh, `ExoPlayer` otomatis memutar file lokal dari folder `Android/data/.../files/Music/downloads` tanpa kuota internet meskipun diputar lewat URI Jamendo yang sama.
  - `DownloadTracker` mengamati `DownloadManager.Listener` + `DownloadIndex` dan menggabungkannya dengan tabel `user_downloads` (berdasarkan `uid` aktif) untuk mengekspos `Flow<Map<String, DownloadState>>` (Queued, Downloading + progress %, Completed, Failed).
  - `MoodDownloadService` memakai `WorkManagerScheduler(context, "mood_downloads")`.

### C. Jamendo API Integration & Curated Playlists
- Base URL: `https://api.jamendo.com/v3.0/`
- Endpoint utama:
  - `GET /tracks/` dengan parameter `client_id`, `format=json`, `limit`, `offset`, `fuzzytags` (untuk Mood seperti `chill`, `energetic`, `happy`, `sad`, `focus`, `romantic`), `order=popularity_total` / `popularity_week`, `search`, `audioformat=mp32`.
  - `GET /playlists/` & `GET /playlists/tracks/` untuk **Playlist Kurasi Jamendo** yang tampil di `HomeScreen` (kartu playlist) dan dapat dibuka melalui `PlaylistDetailScreen` dalam mode *read-only* (putarkan semua, antrekan, like, atau download lagu yang diizinkan), berbeda dengan user playlist di `LibraryScreen` yang mendukung mode *editable* (rename, tambah/hapus lagu).
- Mapping domain `Track`: `id`, `title`, `artistName`, `albumName`, `albumId`, `durationSec`, `artworkUrl`, `streamUrl` (`audio`), `downloadUrl` (`audiodownload`), `isDownloadAllowed` (`audiodownload_allowed`).

### D. UI & Navigation Structure (Dark-First Spotify Style)
- **Tema**: Dark-first surface (`#0D0F14` background, `#171A21` elevated surface, aksen dinamis per Mood aktif / warna dominan artwork di Now Playing).
- **Bottom Navigation (3 Tab)**: `Home` (Mood Chips + Curated Playlists + Mood/Trending Track Feed), `Search`, `Library`.
- **Shared Detail Route**: `PlaylistDetailScreen(playlistId, source = REMOTE_JAMENDO | USER_LIBRARY)` mendukung mode read-only untuk playlist kurasi Jamendo dan mode editable untuk playlist buatan user.
- **Persistent MiniPlayer**: Menempel tepat di atas `NavigationBar` saat ada `currentTrack != null`; tap membuka `NowPlayingScreen` (full-screen sheet/route dengan *predictive back*).
- **Edge-to-Edge**: Seluruh layar menangani `WindowInsets` (`statusBars`, `navigationBars`, `ime`) agar tidak tertutup system bar.

---

## 7. Keputusan Builder (*Left to the Builder*)
- Pemilihan detail versi library di `libs.versions.toml` (Media3 `1.10.1`, Compose BOM terbaru, Firebase BOM terbaru, Room, Hilt).
- Penentuan aturan *Firestore Security Rules* dasar (`allow read, write: if request.auth != null && request.auth.uid == userId`).
- Detail animasi transisi MiniPlayer → NowPlaying, debounce duration di Search (mis. `400ms`), dan jumlah item per halaman pagination Jamendo (mis. `20`).
- Struktur unit test untuk UseCases, ViewModels, dan Repository mappers.

---

## 8. Risiko & Mitigasi
1. **Jamendo `audiodownload_allowed == false` pada beberapa lagu**: Sembunyikan/nonaktifkan tombol download atau tampilkan indikator "Stream only" agar tidak gagal download 403/kosong.
2. **Jamendo `client_id` belum tersedia di mesin lokal**: Sediakan placeholder konfigurasi di `local.properties` (`JAMENDO_CLIENT_ID=...`) + instruksi singkat di `README.md`, serta mock/fallback error state yang jelas jika key kosong.
3. **Konflik `google-services.json` saat build awal**: Dokumentasikan penempatan `app/google-services.json` dari Firebase Console, dan pastikan build variant tetap jelas penanganannya.
4. **TargetSdk 35 Foreground Service Crash**: Pastikan izin `FOREGROUND_SERVICE`, `FOREGROUND_SERVICE_MEDIA_PLAYBACK`, `FOREGROUND_SERVICE_DATA_SYNC`, dan runtime permission `POST_NOTIFICATIONS` ditangani sebelum memulai service/download.
