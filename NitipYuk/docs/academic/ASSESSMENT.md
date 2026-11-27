# Official coursework and assessment
Source: `assignment/assignment.png` and `assignment/assessment.png` (27 Nov 2026 uploads); `assignment/assignment-initial.png` corroborates task. See SOURCE_MANIFEST for originals and PDFs. Preserve distinction between explicit lecturer instructions and our suggested implementation.

## Tugas (transcription)
- Membuat program yang mengimplementasikan komunikasi jaringan.
- Program memuat semua materi yang telah dibahas di Kelas: Stream, Multithreading, Socket.
- Silahkan cari topik yang menarik yang dapat menyelesaikan permasalahan di sekitar.
- Topik antar kelompok berbeda.

## Penilaian (transcription)
- Pengumpulan: Laporan yang berisi Latar Belakang, Perancangan Sistem (Usecase), Implementasi; Sourcecode program.
- Presentasi: Penilaian dilakukan secara kelompok dan pribadi.
- Poin Penilaian: Implementasi semua materi; Pemahaman terhadap program; Running program; Keterlibatan anggota kelompok.

No platform, deadline, weighting, file format or presentation duration specified by these slides. UDP not independently named as mandatory, but taught in socket module; promote discovery as P1 target to reduce coverage risk. Topic uniqueness not independently verified. Do not claim lecturer approved stack or additional features.

## Academic traceability (planned; add actual class/method/test evidence later)
| Topic | Source / pages (PDF page numbers) | Planned implementation | Test/demo |
|---|---|---|---|
| Stream I/O, read/write/close | Java_IO_Stream_EN pp.7–11, 15 | socket I/O and resource cleanup | TCP exchange/disconnect |
| Byte stream / file stream | Java_IO_Stream_EN pp.14–19 | binary frame and FileInputStream/FileOutputStream for receipt | AC-16 SHA-256 equality |
| Buffered streams and chaining | Java_IO_Stream_EN pp.21–24 | buffered data streams, flush frames | AT-05, AC-16 |
| Character stream | Java_IO_Stream_EN pp.26–31 | bounded UTF-8 JSON payload conversion, text logs | AC-02, AC-15 |
| Threads, Runnable, lifecycle | Pertemuan 6 - Multithreading.pdf | acceptor and bounded session handlers/writers | AC-07/08 |
| Race condition/synchronization | Pertemuan 6 - Multithreading.pdf | synchronized write coordinator, atomic acceptance | AC-04, AT-02 |
| TCP Socket/ServerSocket, full duplex | Pertemuan 10 - Socket Programming pp.5–9, 14–22 | persistent sockets, request/response/event | AC-02/07/15 |
| UDP DatagramSocket/Packet | Pertemuan 10 - Socket Programming pp.26–36 | LAN discovery (P1) | AC-17 |

Additional lecturer module: https://ramads.github.io/mk/prognet/ (earlier access only verified Module 1 via search index; full site contents not independently reverified for this package). Do not use superseded unr.am/PILAB link as source. Recheck relevant modules if access is available; use supplied PDFs as concrete teaching references.

## Required submission and suggested report
Official submission: report (background, system design / use case, implementation), source code. Proposed structure, not lecturer mandated: BAB I Pendahuluan (background/problem/objective/scope); BAB II Perancangan (actual use case diagram, system architecture, data, UI); BAB III Implementasi (actual classes, stream/thread/socket explanation, screenshots, testing results and limitations); BAB IV Penutup; append run guide, actual contributions and evidence. No fictional test outcomes; describe only implemented features. Present group and individual understanding. Maintain contribution evidence tied to actual activity, not nominal assignment.
