# Canonical development tasklist
All tasks TODO at package creation. Each entry requires evidence of acceptance, not mere file existence. Main agent updates status and evidence during authorized work, reopens regression, records BLOCKED with cause and next step. Phases M0–M3 core; M4 academic enhancements; M5 release verification; M6 delivery. No deadline known. WP-00 passed G0; WP-01–03/M1 are authorized for this session. Later package scope remains separate.

| WP | Milestone | Priority | Scope / acceptance | Dependencies | Status / evidence |
|---|---|---|---|---|---|
| WP-00 | M0 | P0 | Audit workspace/previous assignment if available; review canonical docs; pin dependencies with verified compatibility/license/security; local Git/Maven wrapper, 3 modules, minimal compile/tests, JavaFX actual smoke; safe ignores and build/run guide | none | **PASS (G0)** / 27 November 2026. Five tests passed, module boundaries verified, live JavaFX captured and closed on Windows. See below. |
| WP-01 | M1 | P0 | TCP listener/client, versioned protocol schemas, framing, bounded sessions/readers/writers, deadlines, correlation; actual multi-client exchange and invalid frames tested | 00 | IN PROGRESS / V1 shared framing and message contracts PASS; socket lane underway |
| WP-02 | M1 | P0 | SQLite migrations, constraints, write coordinator, atomic transaction/history/idempotency infrastructure, auth hash/session support; rollback and persistence tests | 00; coordinate contracts with 01 | IN PROGRESS / data and authentication contract underway |
| WP-03 | M1 | P0 | Design v0.4 N-Bag assets, local licensed fonts, Purple tokens, FXML/CSS, reusable components and shell; actual JavaFX screenshots/resizing and visual review | 00 | IN PROGRESS / approved SVG assets present; inspected Brio, LONOS and palette sources |
| WP-04 | M2 | P0 | register/login/logout/profile through UI→TCP→DB; valid/invalid auth, ownership and no UI freeze | 01–03 | TODO / none |
| WP-05 | M3 | P0 | create/edit/browse/detail/claim/cancel/history, expiry and private DTO; actual concurrency, atomicity and idempotency tests | 04 | TODO / none |
| WP-06 | M3 | P0 | fulfillment, actual price, confirm; complete state machine and all unauthorized/invalid transitions tested | 05 | TODO / none |
| WP-07 | M3 | P0 | recovery/reconnect/re-auth, stale state, lost response, capacity, resource cleanup; regression suite. Introduce safeguards in earlier WP, not here for first time | 01–06 | TODO / none |
| WP-08 | M4 | P1 | chat/history, notifications, search/filter, UDP discovery, password change; online/offline tests, private authorization, UDP fallback; may split into bounded independent tasks | P0 stable | TODO / none |
| WP-09 | M4 | P1 | receipt binary upload/download and budget approval; hash, truncation, authorization, budget race tests; prioritize receipt for academic release | P0 stable | TODO / none |
| WP-10 | M5 | release | regression, security, NFR, screenshots, usability, LAN, academic traceability; report actual PASS/FAIL/NOT RUN | target features stable | TODO / none |
| WP-11 | M6 | release | application image, clean-device smoke, source/report/use case/walkthrough/demo and actual contribution evidence | 10 | TODO / none |

P2/P3 not authorized. P1 academic target does not supersede P0 stability. Gate G0 at WP-00; G1 at WP-04; G2 at WP-07; G3/G4/G5 evaluated against actual release at WP-10/11. WP-01/02/03 may proceed independently after WP-00 with explicit shared contract ownership; WP-08/09 may parallelize only without conflicting order service/protocol writers. Vertical slices after foundations. No fixed agent count: main agent owns integration, tests, independent review and repairs. Use available models, Medium for routine, High/Extra High as warranted; avoid redundant agent work. Monitor session HEALTHY/WATCH/RESET RECOMMENDED based on actual context reliability, not milestone count.

## Active task: WP-00 detailed checklist
- [x] **PASS** — Read the canonical package and inspect Git, the toolchain, and prior coursework. `git rev-parse --show-toplevel` found the parent Git root on unborn `main`. `java -version` found Oracle Java 8u461 on `PATH`. The original `JAVA_HOME` pointed to Temurin 21.0.12.1+1. Maven reports Windows 11 x64. Sibling `Tugas 3` contains the separate ByteBox JavaFX coursework.
- [x] **PASS** — All 11 inputs matched the [source manifest](SOURCE_MANIFEST.md) by byte count and SHA-256. Git ignored all 11 and listed none in the index. Reviewed assignment and assessment slides, representative pages of the three PDFs, and the Purple v0.3 references. The lecturer’s Module 1 was indexed. The live page returned no extractable text.
- [x] **PASS** — Resolved the pinned Maven dependencies from Central in a fresh workspace-local cache. Apache Wrapper 3.3.4 bootstrapped checksum-pinned Maven 3.9.16. Verified the Temurin 21.0.13.1+2 archive against the publisher’s SHA-256 and reran the build with it. OSV reported zero matches across the 26 project and build-tool coordinates checked. [Versions, licenses and scan scope](BASELINE_NOTES.md)
- [x] **PASS** — Built all three modules. The five smoke tests passed, including malformed Gson JSON and invalid SQLite SQL. Java 8 validation failed with the expected `Set JAVA_HOME to a JDK 21 installation.` message. The console entry point printed `NitipYuk - Uji fondasi konsol` and exited 0.
- [x] **PASS** — Verified the existing Git ignore rules on restricted inputs, data, output and evidence. `actionlint` 1.7.12 returned 0 on the Windows workflow at the Git root. Hosted CI is **NOT RUN**. No Git index, commit or remote changes were made.
- [x] **PASS** — Resolved dependency trees confirm `client → shared` and `server → shared`, with JavaFX only on the client, SQLite JDBC only on the server, and JUnit in test scope. The JavaFX client launched on Temurin 21.0.13.1+2, displayed the expected FXML and Purple v0.3 CSS, and closed normally. The cropped live capture is 568 × 272.
- [x] **PASS** — Independent configuration and source reviews found no required changes. Exercised the README build, install, client and console commands. Verified the packaged client class, FXML and CSS, console class and all three Surefire reports. Session health **HEALTHY**. Work stopped at WP-00.

## Active task: WP-01–03 detailed checklist
- [x] **PASS** — Created the requested local WP-00 checkpoint commit `2271a138fb3af732b3c4ed45ff4d8a2de02758af` with 34 files. Restricted lecturer/design inputs, generated evidence and runtime data were excluded. The three newly supplied Brand v0.4 SVG assets are preserved as untracked user files.
- [x] **PASS** — Re-read applicable instructions and M1 requirements and directly inspected the original Brio, LONOS and Purple palette images.
- [x] **PASS** — Defined and implemented the shared V1 frame and JSON message contract before delegation. `mvnw.cmd -o -B -ntp -Dmaven.repo.local=<workspace-cache> -pl shared clean test` passed 15 tests (0 failures/errors/skips), including byte-fragmented and coalesced streams, truncation/length/type/metadata errors, strict envelope/UUID validation, and payload immutability. Full clean-run log: `evidence/wp-01/contract-hardening-green.log`.
- [ ] **IN PROGRESS** — Implement bounded actual TCP client/server communication, request correlation, session cleanup and adversarial stream/concurrency tests (WP-01).
- [ ] **IN PROGRESS** — Implement SQLite migrations, schema constraints, transactional coordinator, rollback and restart tests, password hashing and session/idempotency foundations (WP-02).
- [ ] **IN PROGRESS** — Preserve Brand Identity v0.4 SVGs, update the design specification, package Plus Jakarta Sans with its license, implement the JavaFX shell/design-preview lane and visually review actual runtime at available screen sizes (WP-03).
- [ ] **TODO** — Integrate, run complete Maven regression, review concurrency/security/module isolation, repair issues, and record G1 readiness and precise remaining limitations. Stop before WP-04.

### WP-00 verification evidence

Local evidence and verification caches are Git-ignored in `evidence/wp-00/`. The first wrapper run retrieved Maven and dependencies from Central. The final Windows run used the checksum-verified Temurin 21.0.13.1+2 and the warmed workspace cache. Its `$repoArg` was `-Dmaven.repo.local=<project>/evidence/wp-00/maven-home/repository`.

| Command or check | Result | Local evidence |
|---|---|---|
| `Get-FileHash -Algorithm SHA256` and `git check-ignore` for source inputs | 11/11 size and hash matches, all ignored and absent from the Git index | `source-check.log` |
| `mvnw.cmd --version` | Maven 3.9.16, Eclipse Adoptium Java 21.0.13.1, Windows 11 amd64 | `maven-version.log` |
| `mvnw.cmd -o -B -ntp $repoArg clean verify` | Exit 0. Shared 2, server 2, client 1. Zero failures, errors or skips. The shared JAR contains build metadata at this stage. | `verify.log`, each module’s `target/surefire-reports/` |
| `mvnw.cmd -o -N -B -ntp $repoArg validate` with Oracle Java 8u461 | Expected rejection. Enforcer exited 1 with the JDK 21 message. | `java8-rejected.log` |
| `mvnw.cmd -B -ntp $repoArg org.apache.maven.plugins:maven-dependency-plugin:3.11.0:tree -DoutputType=json -DoutputFile=target/wp-00-dependency-tree.json` | Exit 0. Checked direct and transitive module directions and the Windows JavaFX native classifier. | `*-dependency-tree.json`, `dependency-tree.log` |
| `mvnw.cmd -o -B -ntp $repoArg install` | Exit 0. Installed reactor artifacts in the workspace-local Maven cache. | `install.log` |
| `java -cp server/target/classes id.nitipyuk.server.ServerSmoke` using the verified JDK executable | Exit 0 with expected console output. | `server-smoke.log` |
| `mvnw.cmd -o -B -ntp $repoArg -pl client javafx:run` | Exit 0 after normal close. A per-process `javafx.cachedir` pointed to ignored `evidence/wp-00/javafx-cache/` to keep native extraction local. | `javafx-run-desktop.log`, `javafx-capture-desktop.log`, `javafx-smoke.png` |
| `actionlint ../.github/workflows/wp-00.yml` | Exit 0 with actionlint 1.7.12. Hosted execution **NOT RUN**. | `actionlint.log` |

Remaining limits are hosted CI execution, the online lecturer modules beyond the indexed Module 1, and checks outside WP-00 such as LAN and product UI validation. The Git branch remains unborn with the project files in the working tree.
