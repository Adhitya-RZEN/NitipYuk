# NitipYuk

**Sistem Pemesanan Titip Beli Lokal untuk Lingkungan Kost dan Kampus**  
Tagline: Titip mudah, bantu sesama.  
Mata kuliah: Pemrograman Internet | Baseline 27 November 2026

Dokumen inisialisasi v1.0 memuat spesifikasi dan aset referensi. WP-00 menyediakan fondasi build Maven dan uji awal JavaFX, SQLite JDBC, dan Gson. Lihat [ROADMAP](docs/ROADMAP.md) untuk status verifikasi.

## Build dan uji di Windows

Gunakan Eclipse Temurin JDK 21 x64. Versi acuan WP-00 adalah 21.0.13.1+2. Arahkan `JAVA_HOME` ke direktori JDK. Perintah `mvnw.cmd --version` menampilkan versi Java yang benar-benar dipakai Maven. Pada unduhan pertama, wrapper dan build memerlukan akses HTTPS ke Maven Central.

Buka PowerShell di folder proyek yang berisi `pom.xml` dan `mvnw.cmd`. Di workspace ini, folder tersebut adalah `NitipYuk` di bawah root Git.

```powershell
.\mvnw.cmd --version
.\mvnw.cmd -B -ntp clean verify
```

Untuk menjalankan server auth di loopback dengan basis data SQLite lokal, build lalu jalankan entry point server. Binding default hanya ke `127.0.0.1:5050`; gunakan argumen `--db` untuk memisahkan basis data uji dari `data/nitipyuk.sqlite`.

```powershell
.\mvnw.cmd -B -ntp -pl server -am package
$sqlite = Join-Path $env:USERPROFILE '.m2\repository\org\xerial\sqlite-jdbc\3.54.1.0\sqlite-jdbc-3.54.1.0.jar'
$gson = Join-Path $env:USERPROFILE '.m2\repository\com\google\code\gson\gson\2.15.0\gson-2.15.0.jar'
& (Join-Path $env:JAVA_HOME 'bin/java.exe') -cp "server/target/classes;shared/target/classes;$sqlite;$gson" id.nitipyuk.server.AuthenticationServerApplication --bind 127.0.0.1 --port 5050 --db data/nitipyuk.sqlite
```

Untuk menjalankan jendela JavaFX di desktop Windows, instal dulu artefak reactor ke cache Maven lokal agar peluncuran modul klien dapat menemukan `shared`.

```powershell
.\mvnw.cmd -B -ntp install
.\mvnw.cmd -B -ntp -pl client javafx:run
```

Jendela **NitipYuk** menampilkan alur koneksi server, masuk, pendaftaran, beranda dan profil. Tutup jendela untuk mengakhiri proses Maven. Akun uji harus menggunakan data sintetis dan server harus berada pada loopback atau jaringan privat/local. Perintah berikut menjalankan entry point uji konsol setelah build.

```powershell
& (Join-Path $env:JAVA_HOME 'bin/java.exe') -cp 'server/target/classes' id.nitipyuk.server.ServerSmoke
```

Uji konsol mencetak pesan dan keluar. Uji JDBC menggunakan basis data dalam memori. `client` dan `server` bergantung pada `shared`. Versi, lisensi, dan bukti verifikasi dependensi dicatat di [BASELINE_NOTES](docs/BASELINE_NOTES.md).

Materi dosen dan referensi desain hanya untuk penggunaan internal. Git mengabaikan aset asli, data lokal, log, hasil build, dan bukti pengujian lokal di `evidence/`.

## Indeks dokumen
| Dokumen | Otoritas |
|---|---|
| [ASSESSMENT](docs/academic/ASSESSMENT.md) | Tugas, penilaian, pemetaan materi |
| [PRODUCT](docs/PRODUCT.md) | Visi, scope, operasi produk |
| [REQUIREMENTS](docs/REQUIREMENTS.md) | FR, NFR, state machine, invariants |
| [ARCHITECTURE](docs/ARCHITECTURE.md) | ADR, data, concurrency, security |
| [PROTOCOL](docs/PROTOCOL.md) | Kontrak komunikasi |
| [DESIGN](docs/DESIGN.md) | Desain v0.4 dan UI states |
| [TESTING](docs/TESTING.md) | Acceptance, evidence dan gates |
| [ROADMAP](docs/ROADMAP.md) | Work packages dan tasklist kanonis |
| [CODE_WALKTHROUGH](docs/academic/CODE_WALKTHROUGH.md) | Rencana bahan belajar anggota |
| [DEMO_GUIDE](docs/academic/DEMO_GUIDE.md) | Rencana demonstrasi |
| [BASELINE_NOTES](docs/BASELINE_NOTES.md) | Rekonsiliasi, keputusan baru, unresolved |
| [SOURCE_MANIFEST](docs/SOURCE_MANIFEST.md) | Asal, integritas dan batas penggunaan aset |

## Anggota
- I Dewa Bagus Widiartha Utama
- Mustofa Arif
- Muhammad Adhitya Nugraha
- I Made Indra Dwi Payana

Peran formal bukan bukti kontribusi. Catat pekerjaan yang benar-benar dilakukan masing-masing, termasuk review, pengujian, dokumentasi, serta pemahaman kode.

## Status

[ROADMAP](docs/ROADMAP.md) mencatat hasil WP-00 dan status paket berikutnya. Deadline dan format pengumpulan masih menunggu informasi dosen. Angka performa dalam spesifikasi adalah target rancangan.
