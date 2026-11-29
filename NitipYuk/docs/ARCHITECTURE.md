# Architecture baseline (Phase 03)

## ADR register
| ID | Decision |
|---|---|
| ADR-001 | Eclipse Temurin Java 21 LTS |
| ADR-002 | JavaFX 21, FXML, JavaFX CSS |
| ADR-003 | Centralized server, modular monolith |
| ADR-004 | Persistent TCP connection per client instance |
| ADR-005 | Length-prefixed UTF-8 JSON + binary frame |
| ADR-006 | Bounded platform threads, Runnable and ExecutorService |
| ADR-007 | SQLite + Xerial JDBC, direct SQL |
| ADR-008 | Shared synchronized write coordinator + conditional SQL + transaction |
| ADR-009 | Server-authoritative business rules |
| ADR-010 | Connection-bound session, re-login on reconnect |
| ADR-011 | PBKDF2-HMAC-SHA256, >=600000 iterations, random salt; measure cost |
| ADR-012 | Persistent idempotency |
| ADR-013 | Maven Wrapper multi-module client/server/shared |
| ADR-014 | Simple MVC + client services/state |
| ADR-015 | Private LAN/loopback, synthetic data only for raw TCP |
| ADR-016 | Receipt BLOB in SQLite, one per order <=5 MiB |
| ADR-017 | jpackage self-contained Windows application image |

Gson and JUnit Jupiter; CI optional GitHub Actions workflow as planned, no remote actions without approval. Exact versions/checksums to be pinned during WP-00. Review prior desktop assignment if provided; don't silently migrate mandated stack. No Spring, ORM, Redis, Docker, JWT, public cloud or Java native object deserialization.

```mermaid
flowchart TD
 A[JavaFX clients] <-->|TCP frames| B[Network / session handlers]
 B --> C[Request router / authorization]
 C --> D[Domain services]
 D --> E[JDBC repositories / transaction coordinator]
 E --> F[(SQLite local server disk)]
```
Client: FXML/CSS → controller/state → typed services → network client → Socket. Background I/O and callbacks on JavaFX thread via Platform.runLater; reject obsolete callbacks on session changes and maintain lifecycle cleanup. Shared module contains contracts, DTO, enums and codec; neither client nor server imports the other, no UI/DB/domain services in shared. Maven standard src/main/java, src/main/resources, src/test/java. Server executable console, not admin UI. Client same executable for all roles.

## Concurrency and resources
Server acceptor accepts connections; admission bounded (initial 16 active sessions, configurable). Each session has one reader/handler and one writer with bounded outbound queue (bound by bytes as well as items, configure/test in WP-01). Separate reader/writer capacity or explicit paired thread ownership; do not run both in a pool sized only to session count. Reject/close excess connections, reclaim slots after EOF/error/timeout. Writer exclusively owns output stream, serializes response/event frames, closes on prolonged blocked write; Java socket read timeout is not a write timeout. Use watchdog/close to break blocked I/O and total-frame deadlines for slow trickle clients. Client has one receive loop and single writer; requestId correlation and event dispatch, bounded pending map. Never perform socket writes or password hashing inside write coordinator. Release database transaction/lock before enqueueing events. Queue saturation closes slow session; canonical state recovered by refresh. No unbounded thread/queue creation. Exact resource limits below and in PROTOCOL are initial targets.

## Data storage
SQLite only on server local disk. Enable foreign_keys per connection, use prepared statements, short transactions, bounded busy timeout; evaluate WAL at WP-02 (not required by default). Apply versioned SQL migrations; rollback on failure. No shared drive direct access. Serialize writes through one coordinator (including history, expiry, messages etc.), conditional updates with status/owner/version/deadline predicate as appropriate. Reads use short-lived connections; avoid holding read transaction during socket I/O. Store epoch UTC timestamps (choose one consistent unit, proposed milliseconds); UI uses local time. Money signed 64-bit integers with application caps and checked addition. ID UUID, human order code unique (generate server-side). Username canonical normalized and unique; use one documented normalization policy. Do not expose password hash. 

| Table | Fields / constraints (conceptual; finalize migration) |
|---|---|
| users | id PK, normalized username UNIQUE, display_name, password_hash incl algorithm/salt/iterations, timestamps |
| orders | id PK, public code UNIQUE, requester FK, nullable runner FK, title/details/purchase_location/private_delivery_address/notes, budget, fee, nullable actual, status, deadline, version, created/updated/accepted timestamps; CHECK requester != runner, nonnegative money, status validity and relevant runner/actual consistency |
| order_status_history | id PK, order FK, nullable system actor FK, old/new status, reason, time; created with mutation |
| processed_operations | actor FK + operation_id composite PK, action + normalized payload fingerprint, outcome, timestamps; bounded response metadata, no credentials/private file bytes; retain for prototype lifetime |
| schema_version | migration version |
| messages (P1) | id PK, order FK, sender FK, text, time; paginated stable order; exact send result/idempotency stored in the same transaction |
| attachments (P1) | id PK, order FK UNIQUE for the prototype receipt, uploader FK, MIME, length, SHA-256, BLOB, time; operation result stored atomically; validate bytes before write lock |
| budget_requests (P1) | id PK, order FK, proposer FK, proposed amount, state, decision time, version; partial unique index permits one PENDING/order while retaining decisions |

Notification list P1 is derived from authorized persisted status, message, receipt and budget-request history. The notification_reads table stores only account-scoped read markers; it does not duplicate notification content. User records have nullable owner-only university, faculty, department, study_program, entry_year and bio columns, migrated additively so existing accounts remain valid with null defaults. DASHBOARD_SUMMARY derives requested-active, helped-active and available totals in one SQLite read statement so the counts share one database snapshot. For accepted order mutation, history and successful operation outcome commit together. Example atomic acceptance predicate: `WHERE id=? AND status='OPEN' AND runner_id IS NULL AND requester_id<>? AND expires_at>? AND version=?` with runner assignment, status and version increment in UPDATE. Bind current server time inside write operation. Zero rows => conflict, not success. Expiry/cancellation/edit competing for same order must use equivalent atomic conditions. For rejected deterministic mutation outcomes decide persisted vs nonpersisted in WP-01/02; at minimum committed success is replayable; transient failure never recorded as success. Payload collision rejected. Status lookup NOT_FOUND does not prove in-flight original failed; retry same ID, not new ID.

M4 application events are published only after the committing service returns and its writer transaction has closed. Session delivery maps use authenticated connection-to-user state and the existing bounded per-session event queue/single socket writer. Each queued private event is tagged with the exact authentication generation and discarded if logout, expiry or account change superseded it before write; events already on the stream precede that connection's logout response. Queue-byte accounting includes the in-flight write, and an individual frame cannot exceed the binary limit; defaults allow one maximum receipt frame plus bounded queued traffic. Event loss on disconnect is expected; reconnect reauthentication refreshes canonical orders, messages, receipts, and derived notifications. A binary upload is fully framed and validated (size, signature, decoder, dimensions, digest) before acquiring the writer lock; a download copies authorized BLOB metadata/bytes then closes its read connection before queueing/writing. No network I/O, image decode, or hashing may occur while the SQLite write coordinator is held. UDP discovery is a bounded, rate-limited, private-interface-only candidate hint and never establishes an authenticated session.

## Security
Server validates schema, length, ownership/session and transitions on every call; public DTO allowlist. Password hash PBKDF2-HMAC-SHA256, per-account random salt, versioned parameters; constant-time comparison; login attempt rate limiting and bounded password work; avoid logging raw credentials. Session binds to one connection; logout invalidates, reconnect login again, no password persistence in client. Default bind loopback; explicit configured private LAN bind, restricted firewall with user approval. Raw TCP uses synthetic credentials/addresses only, cannot protect confidentiality; TLS mandatory for real data, outside current release. UDP discovery is untrusted hint only, no credentials. Check JPEG/PNG signature/decoder and size/dimension limits, authorize upload/download, safe filenames, no path traversal or partial writes. Log safe request IDs/status and error classifications, not payloads or secrets. 

## Packaging / deployment
Local development on localhost, LAN integration with server + 3 desktop clients, >=10 automated test sessions. No public bind/router forwarding, no cloud needed. jpackage application image on Windows with bundled runtime, verify on clean device; native installer optional. No claim of verified packaging until actual execution. 
