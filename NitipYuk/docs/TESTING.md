# Verification plan
Use JUnit Jupiter for pure logic, framing, persistence, actual TCP integration, deterministic concurrency and recovery. Temporary DB/ports, seeded synthetic data, bounded test deadlines, resource cleanup. No tests that only mock network for claims of socket correctness. Concurrency use barrier/latch simultaneous requests and repeated rounds, assert server responses AND DB/history. No sleeps as sole synchronization. Independent review, fix regressions, rerun relevant suites. Capture commands, environment, actual counts/errors, artifacts, commit/hash where available; never fabricate results.

| AC | Evidence required |
|---|---|
| AC-01 | Valid register/login/logout/profile; invalid and duplicate username cases |
| AC-02 | Create valid order persists and appears in list; invalid input/edit |
| AC-03 | Other user accepts valid offer; self/expired rejected |
| AC-04 | Simultaneous claim: one success, one assignment/history |
| AC-05 | OPEN→COMPLETED; correct actor and amount/status each step |
| AC-06 | Legal cancellation succeeds, illegal rejected, expiry tests |
| AC-07 | >=10 active concurrent clients, record p95 and workload |
| AC-08 | Disconnect/reconnect/re-login, refresh; other clients unaffected |
| AC-09 | Lost response, retry same operation ID, no duplicate; collision rejected |
| AC-10 | Restart preserves committed orders, users and operation history |
| AC-11 | Unauthorized reads/mutations rejected, private delivery address not leaked |
| AC-12 | Malformed input/frame rejected without server crash |
| AC-13 | Delayed server does not freeze UI; loading and unknown outcome state |
| AC-14 | 4/5 real usability participants create order unaided (record protocol/results; not simulated) |
| AC-15 | P1 authorized chat persisted, online push <=2 s on normal LAN, offline fetch |
| AC-16 | P1 receipt source/target SHA-256 identical; truncation/oversize/unauthorized rejected |
| AC-17 | P1 UDP discovery succeeds on supported private LAN, manual fallback on failure (new academic target) |

| AT | Additional architecture proof |
|---|---|
| AT-01 | concurrent claims (AC-04) |
| AT-02 | claim vs cancel/edit/expiry race; no contradictory terminal state |
| AT-03 | stale expectedVersion rejected; UI fetches current data |
| AT-04 | commit before response, response lost, replay/id collision (AC-09) |
| AT-05 | TCP split/coalesced frame reads and interleaved response/event parsing |
| AT-06 | negative/oversized length, unknown type, malformed UTF-8/JSON |
| AT-07 | slow/trickle reader/writer isolation, queue and session capacity, timeout cleanup |
| AT-08 | forced transaction failure rolls back order, history, operation record |
| AT-09 | reconnect correct canonical data (AC-08) |
| AT-10 | session-bound identity; cross-account payload forgery/authorization tests |
| AT-11 | receipt integrity (AC-16) |
| AT-12 | JavaFX UI thread isolation (AC-13) |
| AT-13 | Dashboard totals derive from one server-side read snapshot and refresh on participant order-change events |
| AT-14 | Nullable profile-field migration preserves existing users; server validation and owner-only profile access hold |

Additional verification: verify password hash format and no plaintext/logging; PBKDF2 performance measured independently; SQL parameterization/constraints; normal server shutdown; order totals overflow and deadline boundary; budget P1 approval/reject/duplicate/authorization; binary frame max limits and invalid image; runtime screenshots at available screen bounds/scaling; keyboard focus and contrast; jpackage application image on clean Windows; LAN multi-machine with private network only. AC-07 p95<=1 s for ordinary core requests, measured with documented workload; separate login/hash/file timing. NFR-03 target only if P1 implemented. Mark manual tests NOT RUN if infrastructure/participants unavailable; do not claim PASS.

### G3 applicability to M4

The M4 feature decision evaluates AC-15–17 plus the approved P1 budget and receipt rules. AC-15 requires participant-only persisted chat, exact retry without duplicates, offline history/notification refresh, post-commit push, and measured delivery within two seconds under a documented normal-LAN workload. AC-16 requires source/target byte equality, database persistence, supported JPEG/PNG validation, bounded framing, authorization, replay behavior, and no partial row/file after truncation or interruption. AC-17 requires a supported private-LAN discovery exchange with nonce/source/port validation and manual endpoint fallback, plus malformed packet and timeout behavior; loopback-only tests do not prove the LAN criterion. Budget coverage requires concurrent proposal/decision/fulfillment conflict tests, active budget unchanged while pending/rejected, atomic approval/version/history/idempotency, signed-64-bit overflow checks, and cleared pending state at fulfillment/cancellation.

**Evidence status on 29 November 2026:** server/service and shared/client loopback tests cover chat authorization and replay, post-commit push, notification refresh after reconnect, binary receipt validation/persistence/byte equality, an interrupted TCP binary frame with no attachment or idempotency row, budget authorization/races/rollback, UDP malformed/oversized/nonce/timeout handling, and resource cleanup. The WP-10 clean offline regression passed 173 tests; four display-dependent JavaFX methods were skipped by default and then passed in their supported opt-in runs. The actual M4 production Stage test used three independently authenticated JavaFX sessions over TCP into isolated SQLite for chat, notifications, budget and receipt. WP-10 also submitted an Edit in the production Stage lifecycle and verified the committed result in a separate observer session. A separate production connection Stage displayed a nonce-matched loopback discovery candidate and copied it into the manual endpoint fields; selecting a candidate did not connect automatically. This loopback UI check does not prove private-LAN discovery. The final loopback `MESSAGE_CREATED` observation was 8 ms; the earlier M4 observation was 11 ms. Neither satisfies the normal-LAN timing criterion.

**G3 decision: PARTIAL / NOT PASSED.** The supported private-LAN AC-17 run and the AC-15 normal-LAN latency workload remain NOT RUN, so loopback evidence cannot close those criteria. WP-10 verified the expiry worker close during an active JDBC write with bounded close time and consistent committed state/history. AC-14 usability and hosted CI remain NOT RUN; WP-11 records local image packaging while the clean-device check remains NOT RUN. The authoritative docs do not define G4 criteria, so G4 is NOT ASSESSABLE.

## WP-11 local package verification (29 November 2026)

The Windows x64 client and server application images were built with scripts/package-windows.ps1 and the approved jpackage application-image approach. The final client launcher opened the production JavaFX connection Stage. The final server launcher initialized the isolated smoke SQLite database and reported its loopback listener. The Codex process sandbox denied/timed out the interactive loopback request, so packaged JavaFX→TCP→SQLite authentication and database mutation remain NOT VERIFIED. A second clean Windows device was unavailable. The packaging command built the reactor with tests skipped; no Maven regression was repeated because this package changed only documentation and packaging automation. Reuse the WP-10 test evidence above. Manual clean-device, AC-14, AC-15, and AC-17 procedures are in academic/MANUAL_RELEASE_CHECKS.md. G3 remains PARTIAL / NOT PASSED, hosted CI remains NOT RUN, and G4 remains NOT ASSESSABLE.
## Gates (evidence checkpoints, not manual approval for every task)
G0 passed on Windows 11 x64 on 27 November 2026. The Maven Wrapper built all modules and ran five smoke tests. Resolved dependencies confirmed module boundaries, and a real JavaFX window launched and closed normally. See [ROADMAP](ROADMAP.md#wp-00-verification-evidence) for commands and artifacts.

G1 passes only when the production JavaFX client completes connect, register, login, logout, profile read/update and reconnect reauthentication through the real TCP dispatcher into SQLite; server tests cover duplicate registration, invalid credentials, unauthorized and spoofed profile requests, concurrent races, lost registration responses, attempt/work limits, and disconnect cleanup; late client responses cannot restore stale state; and native UI verification confirms nonblocking requests, keyboard focus/traversal, loading and error states. **WP-04 passed G1 on 28 November 2026**; the 77-test offline regression, manual JavaFX/TCP/SQLite journey, screenshots and independent review are recorded in [ROADMAP](ROADMAP.md#wp-04--m2-verification-evidence). G2 covers the P0 lifecycle, concurrency, persistence and recovery. **WP-07 passed G2 on 28 November 2026** for the documented M3 P0 scope; server/SQLite restart and replay, expiry-worker cleanup, JavaFX delayed-response recovery, independent review and the final offline regression are recorded in [ROADMAP](ROADMAP.md#wp-07--g2-verification-evidence). The combined three-client production JavaFX → TCP → SQLite walkthrough and its distinction from the separate scripted-peer UI regression are recorded in the bounded M3 section of the roadmap. G3 M4 applies the feature criteria above and was assessed at M4/WP-10; it remains **PARTIAL / NOT PASSED** because AC-15 normal-LAN latency and AC-17 supported private-LAN discovery were not run. WP-10 records the local release-verification outcome and outstanding checks. AC-14 usability and hosted CI remain NOT RUN; G4 is NOT ASSESSABLE because the authoritative docs provide no acceptance criteria; packaging/clean-device checks remain in WP-11.

The opt-in `id.nitipyuk.client.ui.auth.ProductionStageLifecycleFxTest` launches the production FXML/App Shell and needs a separate synthetic server bound to `127.0.0.1` with an isolated SQLite path; set `nitipyuk.enableJavaFxRuntimeTests=true`, `nitipyuk.productionServer.port`, and `nitipyuk.productionScreenshots` when invoking `mvnw.cmd -o -B -ntp -pl client -am -Dtest=ProductionStageLifecycleFxTest test`. It exercises three distinct JavaFX stages and captures the actual production scene at wide and compact sizes. The requester submits an edit; an independent session verifies the changed details. A second opt-in method injects one nonce-matched loopback UDP responder, shows the production discovery candidate UI, and verifies that selection only fills the manual endpoint and focuses Connect. This is UI interaction evidence, not AC-17 LAN evidence. `M4ProductionP1StageFxTest` similarly needs an isolated synthetic TCP/SQLite server and `nitipyuk.m4Screenshots`; it completed the production M4 chat, notification, budget and receipt path with three independent JavaFX sessions. The test injects a local file chooser to exercise the real receipt controller/transfer/save flow without automating the native operating-system picker. `MarketplaceDelayedResponseFxTest` uses a scripted peer and remains client recovery evidence rather than backend integration. All four opt-in methods passed in supported runs. Run the display-dependent test classes separately: a single JVM running all classes hit `Toolkit already initialized` when the delayed-response class tried to start JavaFX after the Stage classes.

`MarketplaceDelayedResponseFxTest` is a separate scripted-peer JavaFX test and is not backend integration evidence. It verifies client responsiveness, pending operation recovery, unknown outcomes, exact retries after `INTERNAL_ERROR`/`SERVER_BUSY` and malformed binary responses, and that a delayed budget rejection does not replace a newer Notifications screen. This test passed separately on 29 November 2026. The three opt-in classes (four methods after WP-10) remain disabled in the default offline regression so builds do not require a display; hosted CI itself was not run.
