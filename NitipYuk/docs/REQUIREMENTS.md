# Requirements baseline
M = Must/P0, S = Should/P1, C = Could/P2. IDs retained from Phase 02. FR-N10 promoted from C to S as academic target, not official obligation. 44 FR: 29 M, 12 S, 3 C after promotion.

| ID | Priority | Requirement |
|---|---|---|
| FR-A01 | M | Register account |
| FR-A02 | M | Login with valid credentials |
| FR-A03 | M | Logout |
| FR-A04 | M | View/update own profile, including optional university, faculty, department, study program, entry year, and short bio; campus biodata is private by default |
| FR-A05 | S | Change password |
| FR-A06 | C | Upload avatar |
| FR-O01 | M | Create order |
| FR-O02 | M | List available orders |
| FR-O03 | M | View authorized order details |
| FR-O04 | M | Edit own unaccepted order |
| FR-O05 | M | Accept another user's available order |
| FR-O06 | M | Assigned runner updates fulfillment status |
| FR-O07 | M | Requester monitors status |
| FR-O08 | M | Cancel only under allowed conditions |
| FR-O09 | M | Requester confirms receipt |
| FR-O10 | M | Reject expired orders |
| FR-O11 | M | View own order history |
| FR-O12 | S | Search/filter orders |
| FR-O13 | C | Upload reference image |
| FR-T01 | M | Set purchase budget |
| FR-T02 | M | Set runner fee |
| FR-T03 | M | Calculate estimated total |
| FR-T04 | M | Record actual purchase cost |
| FR-T05 | M | Calculate final total |
| FR-T06 | S | Runner proposes budget increase |
| FR-T07 | S | Requester approves/rejects budget change |
| FR-T08 | S | Upload receipt photo |
| FR-C01 | S | Order participants exchange text messages |
| FR-C02 | S | Retrieve conversation history |
| FR-C03 | S | Receive messages in real time while online |
| FR-C04 | S | Receive order change notifications |
| FR-C05 | S | View notification list with per-account read state |
| FR-C06 | C | Unread indicator; implemented as contextual notification read/unread state |
| FR-N01 | M | Connect by IP and port |
| FR-N02 | M | Direct Java TCP Socket communication |
| FR-N03 | M | Java I/O streams |
| FR-N04 | M | Concurrent client handling |
| FR-N05 | M | Atomic concurrent order claim |
| FR-N06 | M | Show connection status |
| FR-N07 | M | Disconnect without losing committed orders |
| FR-N08 | M | Reconnect, reauthenticate and refresh |
| FR-N09 | M | Log network activity/errors safely |
| FR-N10 | S | UDP server discovery with manual fallback |
| FR-N11 | S | Transfer files via byte streams |

## State machine and rules
`OPEN → ACCEPTED → PURCHASING → DELIVERING → DELIVERED → COMPLETED`. `OPEN → EXPIRED` at deadline. Terminal: COMPLETED, CANCELLED, EXPIRED; no reopening. Only assigned runner advances ACCEPTED through DELIVERED; only requester confirms DELIVERED. Create and edit require valid fields and future deadline (edit only OPEN and unexpired). Claim validates non-owner, OPEN, unexpired, current version, no runner. Deadline is server UTC and applies to acceptance, not completion. Server must exclude expired offers even if expiry sweep has not run.

| From | To | Actor / condition |
|---|---|---|
| none | OPEN | authenticated requester, valid fields |
| OPEN | ACCEPTED | eligible runner; atomic |
| OPEN | CANCELLED | owner; still open/unexpired |
| OPEN | EXPIRED | server; deadline reached |
| ACCEPTED | PURCHASING | assigned runner |
| ACCEPTED | CANCELLED | assigned runner; no spending, reason required |
| PURCHASING | CANCELLED | assigned runner; purchase failed, no spending, reason required |
| PURCHASING | DELIVERING | assigned runner; actual cost recorded within approved cap |
| DELIVERING | DELIVERED | assigned runner; reports handoff |
| DELIVERED | COMPLETED | requester confirms receipt |

Requester may request cancellation after claim through coordination outside P0 (chat P1); runner records cancellation if no money spent. No ordinary cancellation after purchase. To prevent inconsistent recorded cost, record actual cost atomically with PURCHASING→DELIVERING (not an independent irreversible purchase event). External physical purchase cannot be validated by software. P1 budget proposal/decision may occur only before spending while ACCEPTED/PURCHASING, with version check; only one pending proposal per order, approval updates cap atomically; pending proposal cannot bypass cap or allow invalid transitions. Clear pending request on terminal/fulfillment transition. No automatic completion or payment confirmation. For prototype, abandoned/suspected disputed orders are resolved outside system and may remain active.

## Invariants (always true)
- INV-01: exactly one requester per order.
- INV-02: at most one runner per order; acceptance atomic.
- INV-03: requester != runner.
- INV-04: expired OPEN order cannot be accepted.
- INV-05: only allowed transitions; terminal immutable.
- INV-06: enforce actor rights on server; never trust actor IDs from client.
- INV-07: no unilateral order details or fee changes after acceptance.
- INV-08: budget > 0; fee >= 0; actual cost >= 0; bounded integers, overflow-safe totals.
- INV-09: actual cost <= last approved cap.
- INV-10: only requester confirms completed.
- INV-11: chat/receipt access limited to order participants.
- INV-12: disconnect does not cancel orders.
- INV-13: server-confirmed committed mutations survive normal restart.
- INV-14: retry of same logical mutation does not duplicate orders.
- INV-15: server owns canonical data/time.

## NFR (targets, not test results)
| ID | Target |
|---|---|
| NFR-01 | >=10 concurrent active clients in test |
| NFR-02 | p95 <=1 s for ordinary core requests on test LAN; document workload, exclude file transfer and separately measure hashing/login |
| NFR-03 | online push/message delivery <=2 s on normal LAN; P1; measure separately from attachment transfer |
| NFR-04 | disconnected client does not stop other sessions/server |
| NFR-05 | no duplicate claims, illegal transitions or lost acknowledged data |
| NFR-06 | salted password hashing, no plaintext password storage |
| NFR-07 | server-side authorization on every protected operation |
| NFR-08 | >=4 of 5 usability participants create order unaided |
| NFR-09 | no network blocking on UI thread |
| NFR-10 | separate UI, network, business and persistence |
| NFR-11 | persistent data survives normal restart |
| NFR-12 | safe traceable connection/error/status logs |
| NFR-13 | Windows 11 client/server |
| NFR-14 | usable at 1366x768 and 1920x1080; check scaling/available bounds |
| NFR-15 | close sockets, streams, threads, DB connections on all paths |

## Use cases
| ID | Actor | Precondition | Success / alternate |
|---|---|---|---|
| UC-01 | Guest | registered | login session / invalid credentials rejected |
| UC-02 | Requester | authenticated, valid data | OPEN persisted / validation or unknown outcome recovery |
| UC-03 | Requester | owner, OPEN unexpired | edited/version++ / conflict |
| UC-04 | Runner | eligible | assigned / stale, self, expired or already claimed rejected |
| UC-05 | Runner | assigned, ACCEPTED | PURCHASING / illegal transition rejected |
| UC-06 | Runner | assigned, valid purchase | DELIVERING then DELIVERED / above-budget rejected |
| UC-07 | Requester | owner, DELIVERED | COMPLETED / unauthorized or stale rejected |
| UC-08 | Participants | allowed cancellation condition | CANCELLED, reason / rejected |
| UC-09 | Participants | assigned order | message persisted and delivered when online / access rejected (P1) |
| UC-10 | User | authenticated | own history only |
| UC-11 | User | server reachable | login again, refresh, resolve pending mutations |

```mermaid
flowchart LR
 G[Guest] --> U1((Register / login))
 U[Authenticated user] --> H((View own history and profile))
 Q[Requester] --> C((Create / edit / cancel open))
 Q --> T((Track and confirm))
 R[Runner] --> B((Browse / accept))
 R --> P((Fulfill / allowed cancellation))
 Q --> M((Order chat - P1))
 R --> M
 U -. can act per order .-> Q
 U -. can act per order .-> R
```
This is a conceptual use-case relationship sketch, not formal UML; final report requires actual UML Use Case diagram reflecting implemented features.

## Failure and privacy
Default manual IP/port; no false success on timeout; pending operation ID retained for retry while client is running; if client restarts and loses pending ID, inspect own current orders/history before new submission (durable local pending ledger not in approved scope). Refresh canonical state on reconnect. Preserve unsent draft in memory. Invalid requests rejected; malformed framing closes connection. File partials never published. Offline chat retrieved from persisted history. Full delivery address and private attachments visible only to authorized participants (requester before claim, requester/assigned runner after claim). Public list uses allowlisted DTO, not DB entity serialization. No real user data over unencrypted TCP.
