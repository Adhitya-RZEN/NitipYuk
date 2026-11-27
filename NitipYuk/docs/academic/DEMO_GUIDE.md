# Demonstration plan (not yet executed)
Target: one server, three desktop clients; four members can operate devices. Use synthetic accounts/request/delivery address and sample non-sensitive receipt. Prepare LAN test with explicit private bind and restricted firewall; manual IP/port fallback. If Wi-Fi client isolation prevents connections, use approved private hotspot or localhost multiple clients and disclose limitation; do not claim cross-device PASS. Run preflight build and clean test DB; retain actual data/evidence safely. No public exposure or real payments.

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
