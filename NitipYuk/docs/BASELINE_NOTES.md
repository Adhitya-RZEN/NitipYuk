# Reconciliation and open decisions
This package consolidates discussion into implementation-ready planning documents, not a lecturer-issued specification. Phases 01–04 approved by user, latest Purple palette and subsequent continuation approved; Phase 05/assessment changes are working proposals for initialization. WP-00 passed G0. WP-01–03/M1 are now authorized. Later packages remain outside the current scope.

| Area | Resolution / disclosure |
|---|---|
| Requirement count | 44 originally: 29 Must, 11 Should, 4 Could; UDP promotion makes 29/12/3. Earlier chart counts superseded. |
| UDP | P1 recommended academic target after slide “implementasi semua materi”; not explicit separate mandatory criterion. AC-17 added. |
| Screen IDs | Phase 02 IDs remain canonical; Phase 04 implementation tracker IDs not used as screen replacements. |
| Color | Exact swatch modal RGB sampling confirms all ten proposed HEX codes. Purple v0.3 replaces all green brand decisions; green only semantic success. Three Brio attachments byte-identical, retained for provenance. |
| Earlier visual assets | Original references included; generated conceptual chat previews are not final logo/UI files. No claim of visual test. |
| Cancellation and actual cost | Record actual cost atomically on purchase→delivery, cancellation only if no spending; physical facts cannot be enforced, disputes external. Pending budget request behavior clarified. |
| Recovery | Re-login after connection loss; retain pending op ID in running client, inspect history after client restart if ID lost; no persistent client operation ledger added. NOT_FOUND not definitive for in-flight operation. |
| P0 vs P1 | P0 manual refresh/explicit connection recovery, P1 push/chat/discovery/search/file/budget/password change; no exposed dead UI controls. P0 above-cap rejected. |
| Network resource details | Initial frame caps (64 KiB JSON, 16 KiB metadata, 5 MiB binary), discovery port 5051, per-session separate reader/writer capacity and byte bounds added for safe implementation. Validate and adjust based on actual evidence; not benchmark values. |
| Performance | Prior targets retained; ordinary core p95 excludes file transfer, login measured separately. This is a proposed workload clarification, not relaxation of lecturer requirements. |
| Window sizing | Clamp to available logical bounds, verify Windows scaling; prior 960x640 minimum is not unconditional on small displays. |
| Privacy | Raw TCP only synthetic private testing; include original lecturer/design assets in private ZIP but exclude Git by default until permissions verified. |
| Use case | Conceptual sketch included; formal UML diagram required in report and to be made from actual implementation. |
| Extra docs | Added manifest and reconciliation record; concise prompt points to docs rather than duplicating decisions. |

## Unresolved / blockers
- The package is in the `NitipYuk` subdirectory of the existing Git workspace. The sibling `Tugas 3` is ByteBox, a separate Java 21 and JavaFX/FXML HTTP download manager. The assignment slides give no reuse instruction. No ByteBox application code was imported.
- Deadline, presentation duration, exact submission format, assessment weights, other groups' topics: unknown.
- Full online practical module remains unverified. Module 1 was visible in the public index. The live page returned no extractable content. The supplied PDFs were verified locally.
- Fine-grained DTO field caps, normalized username policy, frame deadline/queue budgets, exact event/attachment schema, SQL migrations and test fixture details to finalize in relevant WPs. Material changes require explicit approval; routine compatible details may be documented by Codex.
- Product acceptance, LAN, Windows application packaging, usability, and academic contribution evidence remain for later work packages. WP-00 verification is recorded in [ROADMAP](ROADMAP.md).

## WP-00 dependency baseline (27 November 2026)

| Component | Version and use | Compatibility, license and source |
|---|---|---|
| Eclipse Temurin JDK | 21.0.13.1+2 Windows x64 reference patch. Maven Enforcer accepts the Java 21 family and compilation uses `--release 21`. | GPLv2 with the Classpath Exception. The local installation originally resolved as Temurin 21.0.12.1+1 via `JAVA_HOME`; plain `java` resolved as Oracle 8u461. [Temurin release](https://github.com/adoptium/temurin21-binaries/releases/tag/jdk-21.0.13.1%2B2) · [OpenJDK license](https://openjdk.org/legal/gplv2+ce.html) |
| Apache Maven and Wrapper | Maven 3.9.16, Wrapper 3.3.4 `only-script`, distribution ZIP pinned by SHA-256. | Apache-2.0. The project uses a maintained Maven 3.x series. The two wrapper scripts were checked against Apache's release-tag templates. [Release history](https://maven.apache.org/docs/history.html) · [Wrapper documentation](https://maven.apache.org/tools/wrapper/) · [Apache checksum reference](https://lists.apache.org/thread/jbk94ksqm6nyn6pnzj3so6h51tsld91k) |
| OpenJFX | 21.0.13.1 Controls and FXML, client only. Maven resolves Windows desktop natives. | JDK 17 minimum. GPLv2 with the Classpath Exception for OpenJFX. The 21.0.13 series contains FXML, Controls and Graphics security fixes. [Gluon distribution](https://gluonhq.com/products/javafx/) · [21 release notes](https://gluonhq.com/products/javafx/openjfx-21-release-notes/) |
| Xerial SQLite JDBC | 3.54.1.0, server runtime only via standard JDBC. Bundles SQLite 3.54.1. | Java 8 baseline and bundled Windows natives. Apache-2.0 with the bundled BSD-2-Clause Zentus notice. SQLite is public domain. [Central POM](https://central.sonatype.com/artifact/org.xerial/sqlite-jdbc/3.54.1.0) · [Zentus license](https://github.com/xerial/sqlite-jdbc/blob/3.54.1.0/LICENSE.zentus) · [SQLite copyright](https://sqlite.org/copyright.html) |
| Gson | 2.15.0, declared by `shared`. | Java 8 minimum, Apache-2.0. [Gson release](https://github.com/google/gson/releases/tag/gson-parent-2.15.0) · [Java requirements](https://github.com/google/gson#requirements) · [License](https://github.com/google/gson/blob/gson-parent-2.15.0/LICENSE) |
| JUnit Jupiter | 5.14.4, test scope in each module. | Java 8 minimum, EPL-2.0. [JUnit guide](https://docs.junit.org/5.14.4/overview.html) · [License](https://github.com/junit-team/junit-framework/blob/r5.14.4/LICENSE.md) |
| Build and run plugins | Maven Compiler 3.15.0, Surefire 3.5.4, Enforcer 3.6.3, JavaFX Maven Plugin 0.0.8. Maven 3.9.16 supplies the lifecycle defaults for Clean 3.2.0, Resources 3.4.0, JAR 3.5.0 and Install 3.1.4. | Apache plugins are Apache-2.0. The OpenJFX Maven plugin is Apache-2.0 and runs the classpath-based JavaFX entry point with platform runtime modules. [Maven lifecycle bindings](https://maven.apache.org/ref/3.9.16/maven-core/default-bindings.html) · [Maven lifecycle defaults](https://maven.apache.org/ref/3.9.16/maven-core/lifecycles.html) · [Enforcer](https://maven.apache.org/enforcer/enforcer-rules/requireJavaVersion.html) · [OpenJFX Maven setup](https://openjfx.io/openjfx-docs/maven) · [Plugin source and license](https://github.com/openjfx/javafx-maven-plugin) |

The upstream advisories reviewed include the Xerial fix released in 3.41.2.2, SQLite native-engine CVEs, and the Gson fix released in 2.8.9. [Xerial advisory](https://github.com/xerial/sqlite-jdbc/security/advisories/GHSA-6phf-6h5g-97j2) · [SQLite CVEs](https://sqlite.org/cves.html) · [Gson advisory](https://github.com/advisories/GHSA-4jrv-ppp4-jm57) · [Apache Maven security reports](https://maven.apache.org/security.html)

OSV returned zero matches on 27 November 2026 for 26 exact Maven coordinates and versions. The query covered 15 resolved compile, runtime and test dependencies, including transitives, and 11 build-tool and plugin coordinates. Plugin transitives and bundled native components were outside the coordinate scan. The native SQLite and OpenJFX release advisories were reviewed separately. The query and response are in local `evidence/wp-00/`. [OSV batch API](https://google.github.io/osv.dev/api/post-v1-querybatch/)
