# NitipYuk — laporan implementasi

**Sistem Pemesanan Titip Beli Lokal untuk Lingkungan Kost dan Kampus**

Mata kuliah: Pemrograman Internet

Status dokumen: laporan teknis berdasarkan implementasi dan bukti lokal yang tercatat hingga 29 November 2026.

## 1. Pendahuluan

NitipYuk menargetkan koordinasi titip beli antara pemesan dan pelari di lingkungan kost dan kampus. Aplikasi menyediakan alur pembuatan permintaan, penerimaan oleh pelari, pemenuhan, komunikasi, dan konfirmasi. Laporan ini menjelaskan sistem yang benar-benar diimplementasikan; hasil LAN, usability, dan penerimaan rilis yang belum diuji ditandai sebagai belum tersedia.

Tujuan teknisnya adalah menerapkan komunikasi jaringan berbasis socket, stream, dan multithreading dalam alur aplikasi desktop yang memiliki data bersama. Batas scope utama mencakup autentikasi, siklus order, pemenuhan, chat peserta order, notifikasi, penemuan server UDP sebagai petunjuk, bukti JPEG/PNG, proposal anggaran, persistensi SQLite, serta pemulihan koneksi. Pembayaran sungguhan, TLS untuk penggunaan data nyata, cloud, dan publikasi internet bukan bagian dari prototipe.

## 2. Perancangan sistem

### 2.1 Use case

Diagram formal tersedia di [USE_CASE_DIAGRAM.svg](USE_CASE_DIAGRAM.svg) dan sumber editnya di [USE_CASE_DIAGRAM.puml](USE_CASE_DIAGRAM.puml). Pemesan dan pelari adalah peran dalam konteks masing-masing order; satu akun dapat berperan berbeda pada order lain. Server memvalidasi identitas, kepesertaan, hak akses, versi, batas nilai, dan transisi.

### 2.2 Arsitektur

Klien JavaFX berkomunikasi langsung dengan server Java melalui TCP. Kontrak bersama mendefinisikan envelope JSON versi tertentu di dalam frame panjang-terbatas. TCP menjaga urutan byte, sementara `FrameCodec` memulihkan batas pesan aplikasi. Server membatasi sesi, worker, antrean, deadline baca/tulis, dan payload. Klien menjalankan operasi jaringan pada worker dan memutakhirkan JavaFX melalui event UI, sehingga permintaan jaringan tidak dijalankan pada JavaFX Application Thread.

Server adalah otoritas tunggal untuk akun, sesi koneksi, order, status, idempotensi, anggaran, chat, notifikasi, dan bukti. SQLite menyimpan perubahan bisnis, riwayat, serta hasil idempotensi dalam batas transaksi yang disetujui. Hashing kata sandi dilakukan di luar write lock. Event dipublikasikan setelah commit. UDP hanya mengembalikan kandidat server yang tidak dipercaya; pengguna tetap memilih endpoint dan melakukan koneksi TCP secara eksplisit.

### 2.3 Komponen utama

- `client`: JavaFX FXML/CSS, controller, layanan jaringan asinkron, dan pemulihan tampilan.
- `shared`: envelope, validasi skema, framing TCP, kontrak tindakan, dan payload biner.
- `server`: `TcpServer`, dispatcher/handler, layanan domain, koordinasi tulis, SQLite, sesi autentikasi, push, discovery UDP, dan worker expiry.

Pemetaan kelas, metode, konsep perkuliahan, dan tes tercatat di [CODE_WALKTHROUGH.md](CODE_WALKTHROUGH.md). Keputusan desain ada di [ARCHITECTURE.md](../ARCHITECTURE.md); detail kontrak jaringan ada di [PROTOCOL.md](../PROTOCOL.md).

## 3. Implementasi

Klien memulai dari layar koneksi dengan endpoint manual dan discovery lokal opsional, kemudian menyediakan autentikasi dan tampilan order. Server memvalidasi setiap permintaan berdasarkan sesi yang terikat pada koneksi. Transisi order menggunakan versi yang diharapkan, aturan legal, dan hasil idempotensi agar retry setelah respons hilang tidak menggandakan mutasi. Alamat pengantaran hanya diberikan kepada peserta yang berwenang.

Chat dan notifikasi dikirim kepada peserta order setelah persistensi commit. Bukti dibatasi ukuran dan formatnya, diperiksa sebagai gambar, disimpan sebagai BLOB, dan diverifikasi byte/hash saat diambil. Proposal anggaran yang masih menunggu keputusan tidak mengganti anggaran aktif. Discovery UDP tidak mengirim kredensial dan tidak menggantikan autentikasi TCP.

Run instructions untuk source dan paket Windows ada di [README.md](../../README.md). Skrip [package-windows.ps1](../../scripts/package-windows.ps1) membangun runtime terpisah dengan `jlink` dan application image dengan `jpackage`.

## 4. Verifikasi dan hasil

| Area | Bukti tercatat | Hasil dan batas |
|---|---|---|
| Fondasi dan regresi | WP-10 `mvnw.cmd -o -B -ntp clean verify`; ringkasan di [ROADMAP.md](../ROADMAP.md) | 173 tes lulus, 4 tes GUI opt-in dilewati oleh run default; empat metode GUI kemudian lulus dalam invocation terpisah yang didukung. Hosted CI tidak dijalankan. |
| TCP, persistensi, lifecycle M3–M4 | `OrderTcpIntegrationTest`, `P1TcpIntegrationTest`, dan tiga sesi JavaFX produksi → TCP → SQLite yang direkam di roadmap | Cakupan lokal mencakup order, history, chat, notifikasi, budget, dan receipt; ini bukan bukti AC-15 normal-LAN atau AC-17 private-LAN. |
| Edit dan recovery | `ProductionStageLifecycleFxTest` serta pemeriksaan observer; tes shutdown expiry worker saat write JDBC aktif | Submit Edit produksi, konsistensi transaksi, dan shutdown tertarget lulus sesuai bukti WP-10. |
| App image Windows M6 | Build offline menghasilkan image klien dan server, runtime terbundel, `manifest.txt`, dan `package.log` pada `dist/wp-11/20261129-183219/` | Client Stage terbuka dan server memulai SQLite terisolasi. Sandbox proses Codex menghalangi permintaan TCP dari UI ke server; packaged JavaFX → TCP → SQLite belum diverifikasi dalam WP-11. Perangkat bersih belum tersedia. |

Regresi penuh tidak diulang pada WP-11 karena perubahan hanya dokumentasi dan otomasi packaging. Perintah packaging membangun reactor dengan `-DskipTests`; hasil itu adalah bukti build, bukan hasil tes.

## 5. Batasan dan status penerimaan

- G3 **PARTIAL / NOT PASSED**: AC-15 normal-LAN latency dan AC-17 discovery pada LAN privat yang didukung masih NOT RUN. AC-14 memerlukan lima peserta nyata; studi belum dilakukan.
- G4 **NOT ASSESSABLE**: dokumen otoritatif belum menetapkan kriteria atau prosedurnya.
- Clean-device smoke belum dijalankan pada perangkat Windows kedua tanpa JDK. Hosted CI juga NOT RUN.
- Uji koneksi app image dari UI ke server tidak dapat diselesaikan dalam sandbox proses Codex. Lakukan kembali di host lokal di luar proses sandbox sesuai [MANUAL_RELEASE_CHECKS.md](MANUAL_RELEASE_CHECKS.md), memakai database sintetis baru.
- Prototipe memakai raw TCP dan tidak memberi kerahasiaan transport untuk data nyata. Jalankan hanya dengan data sintetis sampai transport TLS dan kontrol rilis terkait tersedia.

**Kesimpulan:** fondasi aplikasi, implementasi lokal, bukti regresi M0–M5, dan artefak delivery Windows sudah terdokumentasi. Status ini tidak menyatakan G3/G4 atau penerimaan rilis akhir telah lulus.

## Lampiran kontribusi individu

Setiap anggota harus menambahkan uraian pekerjaan yang benar-benar dilakukan, tanggal, hasil yang dapat diperiksa, dan bukti pendukung sebelum pengumpulan. Dokumen proyek, peran formal, commit authorship, atau laporan ini tidak menetapkan kontribusi perorangan. Bagian ini sengaja tidak mengarang pembagian kerja.
