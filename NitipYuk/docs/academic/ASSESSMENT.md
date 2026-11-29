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

## Academic traceability (implemented code and evidence, 29 November 2026)

The lecture materials below are the concepts used in the code. The project implements direct Java sockets, streams and threads as requested; the table maps those ideas to the actual classes and tests. Passing loopback tests is not evidence of LAN performance or usability. See `CODE_WALKTHROUGH.md` for the end-to-end explanation and production-stage test distinction.

| Topic | Source / pages (PDF page numbers) | Actual implementation | Verification evidence and limit |
|---|---|---|---|
| Stream I/O, read/write/close | Java_IO_Stream_EN pp.7–11, 15 | `shared/protocol/FrameCodec.read`/`write`; client `network/TcpClient.readLoop`/`writeLoop`; server `network/TcpServer` session loops | `FrameCodecTest`, `TcpClientTest`, `TcpServerTest`, `P1TcpIntegrationTest`; fragmented/malformed and real loopback TCP evidence |
| Byte streams and binary transfer | Java_IO_Stream_EN pp.14–19 | `FrameCodec.encodeBinaryPayload`/`decodeBinaryPayload`; `attachment/ReceiptValidator.validate`; `AttachmentService.upload`/`download` | `ReceiptValidatorTest`, `AttachmentServiceTest`, two-case `P1TcpIntegrationTest`, and production `M4ProductionP1StageFxTest`; JPEG/PNG, limits, hash, persisted byte equality and no partial row/result after an interrupted TCP frame; attachments use SQLite BLOBs rather than filesystem streams |
| Buffering and framing | Java_IO_Stream_EN pp.21–24 | Bounded frame codec and bounded client/server outbound queues in `TcpClient` and `TcpServer` | `FrameCodecTest`, `TcpClientTest`, `TcpServerTest`; the code uses explicit socket `InputStream`/`OutputStream` framing, not `BufferedInputStream`/`BufferedOutputStream` |
| Character data and encoding | Java_IO_Stream_EN pp.26–31 | `ProtocolEnvelope` JSON over UTF-8 frames in `FrameCodec` | `FrameCodecTest`, `TcpServerTest`; JSON is byte-encoded UTF-8, not a character-reader socket protocol |
| Threads, `Runnable`, task lifecycle | Pertemuan 6 - Multithreading.pdf | `TcpServer.acceptLoop`, bounded pool creation, per-session reader/writer; `TcpClient` reader/writer/event loops; `SessionEventPublisher` | `TcpServerTest`, `P1TcpIntegrationTest`, `CoalescedUiEventsTest`; bounded loopback sessions and slow-reader isolation, not the AC-07 normal-LAN benchmark |
| Race conditions and synchronization | Pertemuan 6 - Multithreading.pdf | `WriteCoordinator.write`; conditional transitions in `OrderService`; versioned `BudgetService.propose`/`decide`; synchronized session write/queue coordination | `OrderTcpIntegrationTest`, `BudgetServiceTest`, `P1TcpIntegrationTest`; concurrent-winner and transaction assertions inspect responses and persisted state |
| TCP `Socket`/`ServerSocket`, full duplex | Pertemuan 10 - Socket Programming pp.5–9, 14–22 | `TcpClient.connect`; `TcpServer.acceptLoop`; split read and write loops; post-commit events | `TcpClientTest`, `TcpServerTest`, `P1TcpIntegrationTest`, and three-session production JavaFX/TCP/SQLite stage run |
| UDP datagram discovery | Pertemuan 10 - Socket Programming pp.26–36 | `UdpDiscoveryClient.discover`; `UdpDiscoveryServer` bounded receive/respond loop; `AuthenticationController.discoverServers` | `UdpDiscoveryClientTest`, `UdpDiscoveryServerTest` verify loopback, nonce, malformed packet and timeout cases. `ProductionStageLifecycleFxTest.productionConnectionStageDisplaysAndSelectsAValidatedLoopbackCandidate` verifies that the production screen displays and selects a nonce-matched loopback candidate, copies it into manual fields, and does not auto-connect. Supported private-LAN AC-17 remains NOT RUN. |
| JavaFX background tasks and event dispatch | JavaFX implementation materials; AC-13 | `AuthenticationService.submit`; async `AuthenticationController`/`MarketplaceController` handlers return changes through `Platform.runLater` | `MarketplaceDelayedResponseFxTest` is a scripted-peer responsiveness/recovery test. `M4ProductionP1StageFxTest` is the production Stage → TCP → SQLite flow. |
| Database transactions, authentication and retry | Product requirements and persistence/authentication teaching context | `WriteCoordinator`, `IdempotencyStore`, `PasswordHasher`, `AuthenticationRequestHandler`, `MessagingService`, `AttachmentService`, `BudgetService` | `SqliteDatabaseTest`, `PasswordHasherTest`, `AuthenticationTcpTest`, focused service tests, and `P1TcpIntegrationTest`; write callbacks perform SQL only, while hashing and network I/O occur outside the write lock |

Additional lecturer module: https://ramads.github.io/mk/prognet/ (earlier access only verified Module 1 via search index; full site contents not independently reverified for this package). Do not use superseded unr.am/PILAB link as source. Recheck relevant modules if access is available; use supplied PDFs as concrete teaching references.

## Required submission and suggested report
Official submission: report (background, system design / use case, implementation), source code. The current formal use case artifact is `USE_CASE_DIAGRAM.svg`, with editable `USE_CASE_DIAGRAM.puml`; it describes the implemented server/client scope and per-order contextual roles. Proposed structure, not lecturer mandated: BAB I Pendahuluan (background/problem/objective/scope); BAB II Perancangan (actual use case diagram, system architecture, data, UI); BAB III Implementasi (actual classes, stream/thread/socket explanation, screenshots, testing results and limitations); BAB IV Penutup; append run guide, actual contributions and evidence. `CODE_WALKTHROUGH.md`, `DEMO_GUIDE.md`, and `MANUAL_RELEASE_CHECKS.md` provide supporting materials. No fictional test outcomes; describe only implemented features. Present group and individual understanding. Maintain contribution evidence tied to actual activity, not nominal assignment. The local source archive includes tracked project files only; do not treat it as evidence of an individual's contribution.
