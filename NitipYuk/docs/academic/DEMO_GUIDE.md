# Demonstration guide (group demonstration not yet executed)

The group demonstration has not been run. Use the local application images built by `scripts/package-windows.ps1` or follow the source run instructions in `README.md`. The local M6 smoke opened the packaged client connection Stage and started the packaged server against an isolated SQLite file. The desktop sandbox blocked the interactive TCP journey, so this is not evidence for the full JavaFX→TCP→SQLite lifecycle. G3 remains PARTIAL; G4 remains NOT ASSESSABLE. Use synthetic accounts, request/delivery addresses, and non-sensitive receipt samples only. For cross-device demonstration, bind explicitly to a private IPv4 address and restrict firewall access to the private profile. Keep manual IP/port entry available. If device isolation prevents communication, switch to the approved private hotspot or localhost setup and state the limitation; do not claim cross-device PASS. Do not use public exposure or real payments.

| Step | Action | Evidence |
|---|---|---|
| 1 | Start server; discover via UDP if P1 ready, otherwise manual IP | server bind/discovery result |
| 2 | Three clients connect and login | actual socket sessions and logs |
| 3 | Requester publishes titipan | persists and visible to runners, private address hidden |
| 4 | Both runners attempt same order; supplement manual demo with barrier-based automated race test | one succeeds, one conflict, single assigned runner/history |
| 5 | Assigned runner starts purchase | legal state transition |
| 6 | P1 participants exchange chat | online event, history, unrelated user denied |
| 7 | P1 upload receipt, compare downloaded SHA-256 | byte/buffered streams, integrity |
| 8 | Record actual price/start delivery, then mark handed over | cap, fee and authorized status |
| 9 | Disconnect a client then reconnect and login, refresh | same canonical status; others remain active |
| 10 | Requester confirms receipt; history shown | COMPLETED persisted |

Optional: show P1 budget proposal/reject/approval before actual purchase, or automated lost-response/retry test. Avoid intentionally exposing secrets. Demonstrate key source paths and tests with each member; use recorded evidence as backup not substitute for running program. If P1 feature not completed, explicitly report NOT IMPLEMENTED/NOT RUN; do not fake results. Report actual duration once lecturer gives limit.

Before the group run, complete the applicable steps in [`MANUAL_RELEASE_CHECKS.md`](MANUAL_RELEASE_CHECKS.md). In the report, distinguish locally verified app-image startup from clean-device, LAN latency/discovery, and usability results. Each member should record only their own actual contributions and explain an implementation path independently; this guide assigns no contribution by name.
