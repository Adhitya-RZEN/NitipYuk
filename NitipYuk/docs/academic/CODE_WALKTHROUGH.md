# Code walkthrough — implemented M0–M4 traceability

This is an implementation map for the current code, not a claim about individual student contributions. The links below identify code paths and verification artifacts that exist as of 29 November 2026. A team member should still run the demonstrations and explain the path in their own words. Record actual contribution, date, and supporting evidence separately; formal roles and commit authorship alone do not establish participation.

| Topic | Actual code path | Verification evidence | Explanation for presentation (Indonesian) |
|---|---|---|---|
| TCP sockets and framed stream I/O | `server/.../network/TcpServer.acceptLoop`, session `readLoop`/`writeLoop`; `client/.../network/TcpClient.connect`, `readLoop`/`writeLoop`; `shared/.../protocol/FrameCodec.read`/`write` | `FrameCodecTest`, `TcpServerTest`, `TcpClientTest`, `P1TcpIntegrationTest` | TCP mengirim aliran byte, bukan pesan terpisah. `FrameCodec` membaca header dan panjang payload supaya batas tiap pesan aplikasi tetap jelas walau data terpecah atau tergabung saat dibaca. |
| UTF-8 JSON and protocol validation | `FrameCodec.read`/`write`, `ProtocolEnvelope`, `TcpServer.Session.processRequest` | `FrameCodecTest`, `TcpServerTest`, `P1TcpIntegrationTest` | Payload JSON dikodekan sebagai UTF-8 di dalam frame yang dibatasi ukuran dan jenisnya. Input yang rusak atau tidak sesuai skema ditolak sebelum diproses sebagai aksi aplikasi. |
| Binary streams and receipt integrity | `FrameCodec.encodeBinaryPayload`/`decodeBinaryPayload`; `server/.../attachment/ReceiptValidator.validate`; `AttachmentService.upload`/`download`; `P1RequestHandler.upload`/`download` | `ReceiptValidatorTest`, `AttachmentServiceTest`, `P1TcpIntegrationTest`, `M4ProductionP1StageFxTest` | Bukti belanja dikirim sebagai metadata dan byte biner. Server memeriksa format serta batas ukuran, memverifikasi hash, lalu menyimpan blob dan hasil idempotensi dalam satu transaksi. Tes integrasi membandingkan byte sumber dan hasil unduhan. |
| Threads, `Runnable`, and bounded concurrency | `TcpServer.acceptLoop`, `fixedBoundedPool`, per-session `readLoop`/`writeLoop`; `SessionEventPublisher`; client `TcpClient.readLoop`/`writeLoop`/`eventLoop` | `TcpServerTest`, `P1TcpIntegrationTest`, `CoalescedUiEventsTest` | Server menerima koneksi dan memakai pool serta antrean berbatas. Satu loop membaca dan satu loop menulis per sesi agar frame tidak saling menyela; klien lambat dibatasi deadline dan antrean. |
| Race conditions, transactions, and idempotency | `persistence/WriteCoordinator.write`, `IdempotencyStore`; `order/OrderService.accept`/`transition`; `order/BudgetService.propose`/`decide`; `messaging/MessagingService.send` | `OrderTcpIntegrationTest`, `BudgetServiceTest`, `MessagingServiceTest`, `AttachmentServiceTest`, `P1TcpIntegrationTest` | Mutasi penting memakai transaksi dan pemeriksaan versi di server. Riwayat serta hasil idempotensi disimpan bersama perubahan. Jika dua aksi bersaing, kondisi database menentukan satu hasil yang sah dan klien menerima konflik untuk memuat ulang data. |
| Authentication and server-side authorization | `auth/AuthenticationRequestHandler.register`/`login`; `security/PasswordHasher.hash`/`verify`; `security/SessionRegistry`; `network/P1RequestHandler` | `AuthenticationTcpTest`, `PasswordHasherTest`, `SessionRegistryTest`, `P1TcpIntegrationTest` | Server mengikat identitas ke sesi koneksi yang telah diautentikasi; identitas dari payload tidak dipercaya. Hash kata sandi dibuat di luar transaksi tulis, dan setiap pembacaan atau perubahan P1 memeriksa peran peserta di server. |
| UDP discovery | `client/.../discovery/UdpDiscoveryClient.discover`/`discoverAt`; `server/.../discovery/UdpDiscoveryServer.start` and receive loop; `AuthenticationController.discoverServers` | `UdpDiscoveryClientTest`, `UdpDiscoveryServerTest`; production stage uses manual endpoint entry | UDP hanya memberi kandidat alamat server. Klien memeriksa balasan dan nonce, lalu tetap harus membuat koneksi TCP dan autentikasi; alamat dapat dimasukkan manual. Tes paket berjalan di loopback, belum membuktikan penemuan pada LAN yang didukung. |
| JavaFX asynchronous work and UI updates | `auth/AuthenticationService.submit`; `AuthenticationController` async completion handlers; `MarketplaceController` async request handlers and `Platform.runLater` | `MarketplaceDelayedResponseFxTest` (scripted peer); `M4ProductionP1StageFxTest` (production TCP/SQLite); `ProductionStageLifecycleFxTest` | Permintaan jaringan dijalankan di worker, bukan JavaFX Application Thread. Hasil dipindahkan kembali ke thread UI; tes delayed response memastikan layar tetap responsif dan respons lama tidak mengganti tampilan yang lebih baru. |

## Demonstration map

1. Run `mvnw.cmd -o -B -ntp -pl shared -am -Dtest=FrameCodecTest test` to show split/coalesced framing and malformed-frame handling.
2. Run `mvnw.cmd -o -B -ntp -pl server -am -Dtest=P1TcpIntegrationTest test` to show independent authenticated TCP sessions, committed push, privacy checks, reconnect refresh, attachment integrity and slow-reader isolation.
3. Run the M4 opt-in JavaFX test with the isolated loopback server settings in `TESTING.md` to show the production requester, runner and observer Stages through SQLite. Its file chooser is injected for deterministic automation; the Stage, controller, TCP service and server are production code.
4. Run `MarketplaceDelayedResponseFxTest` separately to demonstrate scripted-peer UI recovery. It is client behavior evidence, not backend integration evidence.

The production JavaFX discovery-candidate selection screen has not yet been exercised in a Stage run. The supported private-LAN discovery criterion, normal-LAN push latency workload, usability study, hosted CI, packaging, and active-JDBC shutdown case are not claimed as passed; see `TESTING.md` and `ROADMAP.md`.

## Walkthrough questions

Use the traceability rows above to answer the following using the current implementation:

1. From a JavaFX action to a server response, which service and socket methods execute, where is the frame boundary recovered, and where is state persisted?
2. Why use TCP for order and chat traffic and UDP for discovery? Why does TCP not preserve application message boundaries? What do flush and close accomplish?
3. Which server tasks accept, read, and write? How are session capacity and queues bounded? What happens to a slow or disconnected client, and why must networking stay off the JavaFX thread?
4. How do conditional updates, versions, write transactions, history, and idempotency prevent duplicate or contradictory outcomes?
5. Which server checks authorize an order action? What prevents self-claim, expired offers, spoofed identity, and private-address leakage?
6. What if the server commits but the response is lost? How does a retry use the same operation identity, what survives restart, and how does reconnect refresh state?
7. How is a receipt transferred and checked? What happens to malformed, unsupported, oversized, or interrupted content?

Each group member should keep an honest record of the work they personally performed and be able to explain at least one complete path. This document intentionally makes no unsupported claim about individual involvement.
