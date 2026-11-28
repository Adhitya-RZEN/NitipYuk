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

Additional verification: verify password hash format and no plaintext/logging; PBKDF2 performance measured independently; SQL parameterization/constraints; normal server shutdown; order totals overflow and deadline boundary; budget P1 approval/reject/duplicate/authorization; binary frame max limits and invalid image; runtime screenshots at available screen bounds/scaling; keyboard focus and contrast; jpackage application image on clean Windows; LAN multi-machine with private network only. AC-07 p95<=1 s for ordinary core requests, measured with documented workload; separate login/hash/file timing. NFR-03 target only if P1 implemented. Mark manual tests NOT RUN if infrastructure/participants unavailable; do not claim PASS.

## Gates (evidence checkpoints, not manual approval for every task)
G0 passed on Windows 11 x64 on 27 November 2026. The Maven Wrapper built all modules and ran five smoke tests. Resolved dependencies confirmed module boundaries, and a real JavaFX window launched and closed normally. See [ROADMAP](ROADMAP.md#wp-00-verification-evidence) for commands and artifacts.

G1 passes only when the production JavaFX client completes connect, register, login, logout, profile read/update and reconnect reauthentication through the real TCP dispatcher into SQLite; server tests cover duplicate registration, invalid credentials, unauthorized and spoofed profile requests, concurrent races, lost registration responses, attempt/work limits, and disconnect cleanup; late client responses cannot restore stale state; and native UI verification confirms nonblocking requests, keyboard focus/traversal, loading and error states. **WP-04 passed G1 on 28 November 2026**; the 77-test offline regression, manual JavaFX/TCP/SQLite journey, screenshots and independent review are recorded in [ROADMAP](ROADMAP.md#wp-04--m2-verification-evidence). G2 covers the P0 lifecycle, concurrency, persistence and recovery. **WP-07 passed G2 on 28 November 2026** for the documented M3 P0 scope; server/SQLite restart and replay, expiry-worker cleanup, JavaFX delayed-response recovery, independent review and the final offline regression are recorded in [ROADMAP](ROADMAP.md#wp-07--g2-verification-evidence). The combined three-client production JavaFX → TCP → SQLite walkthrough and its distinction from the separate scripted-peer UI regression are recorded in the bounded M3 section of the roadmap. Hosted CI, multi-machine LAN, the usability study (AC-14), P1 targets (AC-15–17), and gates G3–G5 remain pending or out of scope.

The opt-in `id.nitipyuk.client.ui.auth.ProductionStageLifecycleFxTest` launches the production FXML/App Shell and needs a separate synthetic server bound to `127.0.0.1` with an isolated SQLite path; set `nitipyuk.enableJavaFxRuntimeTests=true`, `nitipyuk.productionServer.port`, and `nitipyuk.productionScreenshots` when invoking `mvnw.cmd -o -B -ntp -pl client -am -Dtest=ProductionStageLifecycleFxTest test`. It exercises three distinct JavaFX stages and captures the actual production scene at wide and compact sizes. It asserts dialog copy uses the wrap and width constraints and that primary action buttons reserve enough space for their labels; inspect the captured Stage images to verify visual fit. The requester opens and inspects the prefilled Edit form, but this test does not submit an edit. `MarketplaceDelayedResponseFxTest` is a different test using a scripted peer; it verifies client recovery behavior but does not establish server/SQLite integration. It verifies that conflict feedback survives a failed canonical refresh and that direct and retried refreshes direct users to review the current data; permanent loss of access removes stale reload guidance. It also verifies that a successful mutation remains confirmed when its follow-up detail read returns a temporary error and a later read retry restores canonical detail without replaying the mutation. Keep both tests opt-in so headless Maven regression does not require a display.
