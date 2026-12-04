<div align="center">

<img src="app/src/main/res/mipmap-xxxhdpi/ic_launcher_round.webp" alt="MOOD Logo" width="112" height="112" />

# MOOD — Music On Our Demand

**Aplikasi pemutar & streaming musik Android native modern dengan personalisasi suasana, audio DSP canggih, unduhan offline, pemutar musik lokal, dan sinkronisasi lintas perangkat.**

[![Version](https://img.shields.io/badge/version-3.4.0-1DB954?style=for-the-badge)](app/build.gradle.kts)
[![Kotlin](https://img.shields.io/badge/Kotlin-2.3.20-7F52FF?style=for-the-badge&logo=kotlin&logoColor=white)](gradle/libs.versions.toml)
[![Jetpack Compose](https://img.shields.io/badge/Jetpack%20Compose-2026.03.01-4285F4?style=for-the-badge&logo=jetpackcompose&logoColor=white)](gradle/libs.versions.toml)
[![Media3](https://img.shields.io/badge/Media3-1.10.1-3DDC84?style=for-the-badge&logo=android&logoColor=black)](gradle/libs.versions.toml)
[![Min SDK](https://img.shields.io/badge/API-26%2B%20(Target%2035)-0F172A?style=for-the-badge)](app/build.gradle.kts)
[![Unit Tests](https://img.shields.io/badge/Unit%20Tests-183%20Passing-16A34A?style=for-the-badge)](app/src/test)

[Fitur Utama](#-fitur-utama) · [Arsitektur](#-arsitektur) · [Tech Stack](#-tech-stack) · [Setup Lokal](#-setup-lokal) · [Build & Test](#-build--test) · [Riwayat Rilis](#-riwayat-rilis)

</div>

---

## Sekilas Tentang MOOD

**MOOD (Music On Our Demand)** dibangun sepenuhnya dengan **Kotlin**, **Jetpack Compose Material 3**, dan **AndroidX Media3** menggunakan arsitektur Clean Architecture (UI → Domain → Data). Aplikasi ini memadukan eksplorasi musik berbasis suasana (*mood*), rekomendasi otomatis yang belajar dari kebiasaan mendengarkan pengguna, pemrosesan audio DSP *real-time*, penyimpanan offline, serta dukungan penuh musik lokal perangkat dalam antarmuka 100% Bahasa Indonesia.

---

## ✨ Fitur Utama

### 🎧 Eksplorasi & Personalisasi Cerdas
- **Jelajahi Suasana & MOOD Mixer** — Pilih suasana (*Fokus, Santai, Senang, Sedih, Energi, Workout, Romantis*) atau padukan 2 mood lengkap dengan *Energy Slider* dan anti-duplikasi artis berulang.
- **Rekomendasi Adaptif (Bandit Feedback)** — Mencatat sinyal *positive play* (≥30 detik) dan *early skip* ke Room Database (`TrackAffinityEntity`) untuk mengkurasi rak **Sering Kamu Putar**, **Mungkin Kamu Suka**, kurasi berdasarkan waktu lokal (*Pagi / Siang / Sore / Malam*), **MOOD Radio**, dan **Autoplay Next Music**.
- **MOOD Insights** — Rekap personal menampilkan total menit dengar, distribusi jam dengar favorit, Top Artis, Top Lagu, serta ekspor kartu visual PNG siap bagikan.

### 🎛️ Audio Engine & DSP Real-Time
- **Streaming Adaptif Media3 `1.10.1`** — Resolusi URL *on-demand* dengan `ResolvingDataSource`, cache segmen LRU, dan pemilihan bitrate audio (`Hemat`, `Normal`, `Tinggi`).
- **Equalizer 5-Band & Bass Boost** — Pemroses audio biquad *zero-allocation* dengan *soft-limiter* (`tanh`) dan manajemen *headroom* untuk mencegah *clipping*.
- **Kontrol Pemutaran Lengkap** — Normalisasi volume (`LoudnessEnhancer`), **Crossfade** antar lagu, pengaturan kecepatan & nada (*speed/pitch*), serta **Sleep Timer** dengan *fade-out* halus.

### 📱 Pengalaman Now Playing & UI Modern (`v3.4.0`)
- **Now Playing Interaktif** — `HorizontalPager` antrean dengan gestur *pull-down-to-collapse*, *double-tap* seek `±10d`, warna latar dinamis dari palet sampul album, serta *badge* mini aktif (`15m`, `1.25x`, `EQ`, jumlah antrean).
- **MiniPlayer Ergonomis** — Geser kiri/kanan untuk *Skip Next/Previous* dengan *haptic latch* dan geser ke bawah untuk menutup pemutar.
- **Lirik Tersinkronisasi (LRCLIB)** — Sorotan baris otomatis, ketuk baris untuk loncat waktu, dan tahan baris untuk membagikan kartu visual kutipan lirik.
- **Manajemen Pustaka & Multi-Select** — Tahan item untuk memilih banyak lagu/playlist/unduhan sekaligus, *drag-to-reorder* antrean & playlist buatan pengguna, tombol **Acak (Shuffle)**, serta dialog konfirmasi aman sebelum aksi destruktif atau unduhan massal.

### 🌐 Offline, Musik Lokal & Ekosistem Android
- **Unduhan Offline** — Unduh lagu satuan maupun massal (`DownloadService` + `DownloadManager`) dengan opsi khusus Wi-Fi dan manajemen penyimpanan langsung dari Pengaturan.
- **Pemutar Musik Lokal Perangkat** — Memindai file MP3, FLAC, dan M4A perangkat via `MediaStore` dengan `ContentObserver` otomatis.
- **Sinkronisasi Cloud & Backup Portabel** — Autentikasi Firebase (Email/Password & Google Sign-In via Credential Manager), sinkronisasi Cloud Firestore, *Cross-Device Resume*, serta Ekspor/Impor backup portabel `.mood.json`.
- **Android Auto & Home Widget** — Integrasi *browse tree* Android Auto dan widget layar utama berbasis **Jetpack Glance**.

---

## 🏛️ Arsitektur

MOOD menerapkan **Clean Architecture** dengan pemisahan layer tegas, aliran data reaktif searah (*Unidirectional Data Flow*), dan injeksi dependensi melalui **Hilt**.

```mermaid
flowchart LR
    subgraph UI["Presentation Layer (Jetpack Compose + Material 3)"]
        Screens["Screens & Modals\nHome · Search · Library\nNowPlaying · Insights · Settings"]
        VM["ViewModels\nStateFlow + Channel Events"]
        Widget["Glance Widget &\nAndroid Auto"]
    end

    subgraph Domain["Domain Layer (Pure Kotlin)"]
        Models["Domain Models\nTrack · Playlist · MoodCategory"]
        UseCases["Use Cases & Engines\nRecommender · MoodMix\nBatchDownload · Radio"]
        Repos["Repository Contracts"]
    end

    subgraph Data["Data & Media Layer"]
        Media3["Media3 ExoPlayer\nMoodPlaybackService · DSP EQ\nDownloadService"]
        Local["Room DB v6 · DataStore\nMediaStore Local Audio"]
        Remote["NewPipeExtractor (YTM)\nLRCLIB Lyrics · Firebase\nAuth & Cloud Firestore"]
    end

    Screens --> VM
    Widget --> Repos
    VM --> UseCases
    VM --> Repos
    UseCases --> Repos
    Repos -. implements .-> Media3
    Repos -. implements .-> Local
    Repos -. implements .-> Remote
```

---

## 🛠️ Tech Stack

| Kategori | Teknologi & Versi |
| :--- | :--- |
| **Bahasa & Build** | Kotlin `2.3.20`, Android Gradle Plugin `9.0.1`, KSP `2.3.6`, Gradle Version Catalog |
| **UI & Navigasi** | Jetpack Compose BOM `2026.03.01`, Material 3, Navigation Compose `2.9.0` (Type-Safe), Coil 3 `3.1.0`, Palette `1.0.0` |
| **Audio & Media** | AndroidX Media3 `1.10.1` (`ExoPlayer`, `MediaSessionService`, `DownloadService`, `OkHttpDataSource`), Custom Biquad DSP |
| **Widget & Car** | Jetpack Glance `1.1.1`, Android Auto `MediaLibraryService` |
| **Data & Offline** | Room `2.7.1` (migrasi skema `v1`–`v6` terekspor), Preferences DataStore `1.1.4`, WorkManager `2.10.1` |
| **Cloud & Auth** | Firebase BOM `35.2.0` (Auth + Cloud Firestore), Android Credential Manager `1.5.0`, Google Identity `1.1.1` |
| **Ekstraksi & Jaringan** | NewPipeExtractor `v0.27.1`, Retrofit `2.11.0`, OkHttp `4.12.0`, Kotlinx Serialization `1.8.0` |
| **Dependency Injection** | Dagger Hilt `2.59.2` |
| **Testing** | JUnit 4 `4.13.2`, MockK `1.13.17`, Turbine `1.2.0`, Coroutines Test `1.10.2`, Robolectric `4.14.1` |

---

## 📂 Struktur Proyek

```text
.
├── app/
│   ├── schemas/                     # Ekspor skema Room DB (v1 - v6)
│   └── src/
│       ├── main/java/com/mood/app/
│       │   ├── data/                # Room DAO/Entity, DataStore, Firestore, NewPipe, MediaStore, LRCLIB
│       │   ├── di/                  # Hilt Modules (App, Database, Media, Network, Repository)
│       │   ├── domain/              # Pure Kotlin Models, Repository Interfaces, UseCases, Recommender
│       │   ├── feature/             # Fitur UI modular (auth, home, search, library, player, insights, settings, widget)
│       │   ├── media/               # Media3 PlaybackService, DSP Equalizer, Crossfade, DownloadService, Auto
│       │   └── ui/                  # Theme Material 3, Navigation Graph, Reusable Components
│       └── test/                    # 31 suite unit test (183 test terverifikasi)
├── firestore.rules                  # Aturan keamanan Cloud Firestore per-user & shared playlist
├── gradle/libs.versions.toml        # Manajemen dependensi terpusat
├── local.properties.example         # Template konfigurasi SDK lokal
└── keystore.properties.example      # Template konfigurasi signing release
```

---

## 🚀 Setup Lokal

> [!IMPORTANT]
> Demi keamanan, seluruh kredensial sensitif (`app/google-services.json`, `local.properties`, `keystore.properties`, dan file `*.jks` / `*.keystore`) **tidak disimpan** di repositori ini dan sudah difilter di `.gitignore`.

### Prasyarat
- **JDK 17** (`JAVA_HOME` diarahkan ke JDK 17)
- **Android Studio** terbaru / Android SDK (`compileSdk 36`, `targetSdk 35`, `minSdk 26`)

### Langkah Konfigurasi
1. **Clone repositori**
   ```bash
   git clone https://github.com/RiskiJayaPutra/Mood-Music_on_our_Demand-.git
   cd Mood-Music_on_our_Demand-
   ```
2. **Buat `local.properties`** dari [local.properties.example](local.properties.example) lalu arahkan ke path Android SDK lokal Anda:
   ```properties
   sdk.dir=C:\\Users\\<USER>\\AppData\\Local\\Android\\Sdk
   ```
3. **Tambahkan konfigurasi Firebase**
   - Unduh `google-services.json` dari Firebase Console dan letakkan di `app/google-services.json`.
   - Aktifkan **Email/Password** dan **Google Sign-In** pada Firebase Authentication, lalu daftarkan SHA-1 keystore debug/release Anda.
   - Terapkan aturan keamanan dari [firestore.rules](firestore.rules) ke project Cloud Firestore Anda.
4. *(Opsional)* **Konfigurasi Signing Release**
   - Salin [keystore.properties.example](keystore.properties.example) menjadi `keystore.properties` dan isi informasi keystore Anda untuk membangun APK release bertanda tangan.

---

## 🧪 Build & Test

Jalankan perintah berikut dari root proyek:

```powershell
# Menjalankan seluruh 183 unit test
.\gradlew.bat :app:testDebugUnitTest

# Membangun Debug APK
.\gradlew.bat :app:assembleDebug

# Membangun Release APK (R8 minify & shrink resources)
.\gradlew.bat :app:assembleRelease
```

Output APK tersedia di:
- Debug: `app/build/outputs/apk/debug/app-debug.apk`
- Release: `app/build/outputs/apk/release/app-release.apk`

---

## 📦 Riwayat Rilis

| Versi | Fokus Utama |
| :---: | :--- |
| **`v3.4.0`** | Overhaul UI/UX menyeluruh (13 item): modularisasi `NowPlaying` + `HorizontalPager` + *pull-down-to-collapse*, `MiniPlayer` swipe-to-skip, unified `MoodModalBottomSheet`, `TrackRow` declutter, `PullToRefresh`, drag-to-reorder playlist, target sentuh ≥48dp, haptic feedback, dan standarisasi 100% Bahasa Indonesia. |
| **`v3.3.2`** | Audio DSP *soft-limiter* (`tanh`) & *headroom* anti-clipping, perbaikan *loudness neutral*, MediaStore `ContentObserver` + thumbnail API 29+, *fallback pagination* NewPipe, optimasi ViewModel `WhileSubscribed`, dan ShareCard off-main-thread. |
| **`v3.3.1`** | Room DB `v6` (*per-bucket* Insights duration + timezone dinamis), dukungan Unicode non-Latin, MOOD Radio *offline fallback*, *atomic search request*, dan pembaruan ringkasan unduhan batch. |
| **`v3.3.0`** | Hardening produksi: Room `v5` dengan skema terekspor, proteksi korupsi DataStore, Firestore ACK/diff sync, Android Auto folder expansion, stabilitas crossfade + shuffle, *cross-device resume throttle*, dan Glance widget snapshot. |
| **`v3.2.0`** | Multi-select massal (*bulk delete/download/playlist*), dialog konfirmasi aksi destruktif & unduhan massal, serta perbaikan navigasi & UX antrean. |
| **`v3.1.0`** | Perbaikan fondasi keamanan & keandalan pasca-audit awal V3. |
| **`v3.0.0`** | Rilis fitur MOOD V3: Equalizer 5-band, MOOD Mixer, Pemutar Musik Lokal HP, MOOD Insights, Android Auto, Glance Widget, Lirik LRCLIB, dan Backup `.mood.json`. |

---

<div align="center">
  Dibuat dengan ❤️ menggunakan Kotlin & Jetpack Compose untuk pengalaman mendengarkan musik tanpa batas.
</div>
