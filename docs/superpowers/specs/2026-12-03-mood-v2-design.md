# MOOD (Music On Our Demand) V2 — Design & Roadmap Specification

## 1. Baseline (V1 → V2)
MOOD V1 (`main` @ `9f8a00a`) telah menyediakan fondasi aplikasi streaming musik Android berbasis Kotlin + Jetpack Compose + Material 3 + Hilt + Room `v2` (`MIGRATION_1_2`) + Firebase Auth/Firestore + Media3 (`1.10.1`) + YouTube Music (`NewPipeExtractor v0.27.1`), lengkap dengan pemutaran offline, Spotify-style Next/Autoplay (`SpotifyStyleTrackRecommender`), dan personalisasi Home (*Sering Kamu Putar* & *Mungkin Kamu Suka*).

MOOD V2 berfokus mengubah pemutar dari "berfungsi solid" menjadi "pengalaman dengar kelas profesional" secara bertahap lewat *vertical slices* (Step 1–Step 7).

---

## 2. Roadmap Vertikal MOOD V2

### Step 1 — Layar Settings & Kontrol Preferensi
- **Tujuan**: Pusat kontrol pemutaran, audio, download, dan storage per user.
- **Fitur**:
  - Toggle **Autoplay Next Music** (aktif default).
  - Pilihan **Kualitas Streaming & Download** (*High Quality M4A* vs *Data Saver*).
  - Toggle **Download via Wi-Fi Only**.
  - Info ukuran cache streaming + tombol **Hapus Stream Cache**, serta info total ukuran unduhan offline.
- **Arsitektur**:
  - `UserSettings` model + `UserSettingsDataSource` (Preferences DataStore) → terhubung ke `YouTubeMapper.selectBestAudioStream`, `PlayerControllerManager` (`shouldAutoRecommendLocked`), dan `DownloadManager` requirements.

### Step 2 — Smart Queue Management (*Play Next, Add to Queue, Reorder*)
- **Tujuan**: Kendali penuh atas antrean tanpa memutus lagu yang sedang berputar.
- **Fitur**:
  - Aksi **"Putar Berikutnya (*Play Next*)"** dan **"Tambahkan ke Antrean"** pada menu aksi track di Home, Search, Library, dan PlaylistDetail.
  - *Drag-to-reorder* serta hapus item di `QueueBottomSheet`.
- **Arsitektur**:
  - `PlayerControllerManager.enqueueNext(track)` & `addToQueue(track)` & `moveQueueItem(from, to)` & `removeQueueItem(index)` mematuhi aturan *dual-source queue sync* Media3 `Timeline` dan *shuffle space*.

### Step 3 — Live Synced Lyrics (LRCLIB + Offline Cache)
- **Tujuan**: Lirik sinkron (*time-synced LRC*) di `NowPlayingScreen`, tetap tersedia offline setelah di-cache.
- **Fitur**:
  - Fetch lirik otomatis berdasarkan judul, artis, & durasi dari API lirik publik gratis (LRCLIB).
  - *Auto-scroll* lirik mengikuti posisi playhead Media3 + **tap baris lirik untuk seek**.
  - Fallback rapi ke lirik teks polos (*plain lyrics*) atau state kosong jika tidak tersedia.
- **Arsitektur**:
  - Tabel Room `cached_lyrics` (`MIGRATION_2_3`) + `LyricsRepository` + tab/panel lirik di `NowPlayingScreen`.

### Step 4 — Audio Engine Polish (*Loudness, Sleep Timer, Crossfade*)
- **Tujuan**: Kenyamanan audio harian saat mendengarkan katalog YouTube yang tingkat volumenya beragam.
- **Fitur**:
  - **Loudness Normalization** (membatasi lonjakan keras/pelan antar upload).
  - **Sleep Timer** (15m / 30m / 60m / *Akhir Lagu*) dengan *fade-out* halus pada gain player tanpa mengubah volume sistem.
  - **Crossfade Opsional** antar track (nonaktif otomatis bila `RepeatMode.ONE`).

### Step 5 — Upgrade Search & Offline Massal
- **Tujuan**: Pencarian lebih cepat & pengelolaan unduhan playlist lebih praktis.
- **Fitur**:
  - **Recent Search History** per `uid` (tersimpan di Room/DataStore, bisa dihapus).
  - Filter cepat hasil pencarian: **Songs / Playlists / Artists**.
  - Tap nama artis di `NowPlayingScreen` untuk langsung membuka halaman/pencarian karya artis tersebut.
  - Tombol **"Download All"** di `PlaylistDetailScreen` & *Liked Songs*.

### Step 6 — Personalisasi V2 (*Time-of-Day Mix & Cloud Taste Sync*)
- **Tujuan**: Konteks waktu lokal & sinkronisasi selera antar perangkat.
- **Fitur**:
  - **Time-of-Day Shelf** di Home (*Morning Boost / Focus Afternoon / Late Night Chill*) menggunakan bucketing waktu lokal di kode (bukan SQL).
  - **Cloud Sync Affinity** ke Firestore (`users/{uid}/affinities`) dengan strategi merge aman.
  - **Share Track Card / Deep Link** untuk membagikan lagu yang sedang diputar.

### Step 7 — MOOD Insights (*Recap*) & Android Home Widget (Glance)
- **Tujuan**: Statistik pribadi & kontrol cepat dari luar aplikasi.
- **Fitur**:
  - Halaman **MOOD Insights**: total menit dengar, *Top Tracks*, *Top Artists*, dan distribusi mood dari Room `TrackAffinityEntity`.
  - **Home Screen Widget** (`androidx.glance:glance-appwidget`): Play/Pause/Next + pintasan Mood favorit langsung dari launcher.

---

## 3. Prinsip Arsitektur V2 (Guardrails)
- **Clean Architecture**: Layer `domain` tetap Pure Kotlin (bebas import Android/Media3/Room/Firebase).
- **Safe Room Migrations**: Setiap penambahan entitas (`cached_lyrics`, `search_history`, dll.) wajib menyertakan `Migration` eksplisit + uji migrasi agar data offline user tidak hilang.
- **Verification**: Setiap step dikerjakan sebagai slice teruji (`:app:testDebugUnitTest`, `:app:assembleDebug`, dan uji perangkat fisik bila terhubung) sebelum lanjut ke step berikutnya.
