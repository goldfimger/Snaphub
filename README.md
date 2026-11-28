# Snaphub

**Snaphub** adalah aplikasi Android modern berbasis **Kotlin**, **Jetpack Compose**, dan **Material You (Monet)** untuk mengunduh video, gambar, dan audio dari berbagai tautan web serta media sosial.

Dikembangkan oleh **Goldfimger**.

---

## Fitur Utama

- **Material You (Monet) Dynamic Theme**  
  Mengikuti palet warna wallpaper perangkat pada Android 12+ (`dynamicLightColorScheme` / `dynamicDarkColorScheme`), dengan skema warna fallback modern untuk Android di bawah 12.
- **Splash Screen API & Animasi Kustom**  
  Menggunakan `androidx.core:core-splashscreen` agar tidak ada layar putih kosong saat dibuka, dilanjutkan layar splash animasi logo Snaphub selama 1,5 detik.
- **Pop-up Downloader via Share Intent (`ACTION_SEND`)**  
  Bagikan tautan langsung dari aplikasi media sosial lain ke **Snaphub** untuk memunculkan *Modal Bottom Sheet* transparan berisi parsing URL, pratinjau media, dan daftar pilihan kualitas/ukuran unduhan tanpa membuka aplikasi secara penuh.
- **Tab Browser Bawaan (`WebView`)**  
  Dilengkapi bilah URL/pencarian, kontrol navigasi, *bookmark* cepat, pemindai DOM JavaScript, serta penyadapan *stream* jaringan *real-time* (`onLoadResource`) dan pemulihan otomatis jika renderer Chromium terhenti (`onRenderProcessGone`).
- **Tab Media (Download Manager)**  
  - **Sedang Diunduh**: Antrean latar belakang berbasis `WorkManager` (serta opsi `DownloadManager` sistem) dengan progres persentase, kecepatan unduh *real-time*, jeda/lanjutkan (*HTTP Range*), dan batal.
  - **Selesai**: Galeri media terfilter (*Semua*, *Video*, *Gambar*, *Audio*), pratinjau thumbnail, tombol **Open** untuk memutar langsung di dalam aplikasi (video, audio, dan gambar), serta menu **titik tiga** berisi **Share**, **Informasi File**, dan **Hapus**.
- **Tab Setting**  
  - **Lokasi Penyimpanan**: Default ke `/storage/emulated/0/Snaphub` melalui MediaStore / **Storage Access Framework (SAF)** dengan opsi ubah folder & reset default.
  - **Manajemen Izin**: Status langsung izin notifikasi (`POST_NOTIFICATIONS`) dan akses penyimpanan beserta pintasan permintaan izin & pengaturan aplikasi.
  - **Manajemen Cache**: Perhitungan ukuran cache akurat beserta tombol **Hapus Cache**.
  - **Informasi Storage**: Visualisasi ruang penyimpanan perangkat (*Terpakai* vs *Tersedia* vs *Total*).
  - **Tentang Aplikasi & Donate**: Informasi versi, developer **Goldfimger**, serta dukungan via **QRIS**.

---

## Arsitektur & Teknologi

- **UI**: Jetpack Compose + Material 3 + Navigation Compose (adaptif `NavigationBar` & `NavigationRail`)
- **Arsitektur**: MVVM (`ViewModel` + `StateFlow`) + Repository Layer
- **Database & Preferensi**: Room (`SnaphubDatabase`) & Jetpack DataStore Preferences
- **Background & Jaringan**: WorkManager (`MediaDownloadWorker`), OkHttp, Coil
- **Ekstraktor Modular**: Antarmuka `MediaExtractorRepository` & `ExtractorPlugin` sehingga mudah dihubungkan dengan parser eksternal seperti `youtubedl-android` atau API ekstraktor kustom.

```text
app/src/main/java/com/example/
├── MainActivity.kt
├── ShareReceiverActivity.kt
├── SnaphubApplication.kt
├── data/
│   ├── download/      # DownloadCoordinator, MediaDownloadWorker
│   ├── extractor/     # MediaExtractorRepository, ExtractorPlugin
│   ├── local/         # Room Database, DAO, DownloadEntity
│   └── preferences/   # SettingsRepository (DataStore, Cache, StatFs)
├── domain/model/      # MediaModels
├── ui/
│   ├── browser/       # BrowserScreen & BrowserViewModel
│   ├── components/    # MediaQualityBottomSheet
│   ├── media/         # MediaScreen, MediaPreviewDialog, MediaViewModel
│   ├── navigation/    # SnaphubMainShell
│   ├── preview/       # SnaphubPreviews (@Preview Compose)
│   ├── settings/      # SettingsScreen & SettingsViewModel
│   ├── splash/        # SnaphubSplashScreen
│   └── theme/         # Monet Color, Theme, Typography
└── util/              # FormatUtils
```

---

## Build Lokal

Proyek ini menggunakan **Gradle 9.3.1** dan **JDK 21**.

```bash
# Menjalankan unit test JVM
gradle :app:testDebugUnitTest --tests com.example.ExampleUnitTest

# Build Debug APK
gradle :app:assembleDebug
```

> Untuk menampilkan gambar QRIS asli yang dapat dipindai pada dialog Donate, letakkan berkas gambar QRIS Anda di `app/src/main/res/drawable/qris_donate.jpg` sebelum build.

---

## CI/CD & GitHub Release

Tersedia dua workflow GitHub Actions di `.github/workflows/`:

1. **`android.yml` (Android CI Build)**  
   Otomatis berjalan saat `push` atau `pull_request` ke cabang `main`/`master` untuk menjalankan unit test (JDK 21) dan mengunggah artefak `snaphub-debug-apk`.
2. **`release.yml` (Release APK to GitHub)**  
   Otomatis membuat **GitHub Release** beserta file `.apk` (`release` & `debug`) ketika Anda:
   - Mem-push tag versi (contoh: `git tag v1.0.0 && git push origin v1.0.0`), **atau**
   - Menjalankannya secara manual dari tab **Actions → Release APK → Run workflow**.

   *(Opsional)* Untuk menandatangani APK rilis dengan keystore Anda sendiri, tambahkan GitHub Repository Secrets berikut:
   - `KEYSTORE_BASE64`: Isi file `.jks` yang di-encode Base64 (dengan alias `upload`)
   - `STORE_PASSWORD`: Password keystore
   - `KEY_PASSWORD`: Password key alias `upload`
