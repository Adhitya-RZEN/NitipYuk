# Network protocol v1 — implementation contract
Persistent TCP, UTF-8, big-endian frame header. Default client target is loopback port 5050, connect timeout 5 s, request timeout 10 s, heartbeat 15 s, failure threshold 45 s, max sessions 16. Explicit private LAN binding is a server operator choice. Distinguish connection, request, total frame and blocked writer deadlines. No assumption that read() equals one frame. HELLO verifies protocol version before authentication. Reconnect reauthenticates and refreshes; no offline ordering.

## Framing
4-byte signed positive length counting type + payload (not the length header), 1-byte type (0x01 JSON, 0x02 binary), then payload. V1 Java contracts live in `shared/src/main/java/id/nitipyuk/shared/protocol`. Validate length before allocation, reject unknown type or invalid frame. JSON payload limit is 64 KiB, binary metadata limit is 16 KiB, binary content limit is 5 MiB, and the maximum length-prefix value is 1 + 4 + 16 KiB + 5 MiB. Binary payload is a 4-byte metadata length followed by one strict UTF-8 JSON object and remaining binary content. Reject invalid metadata lengths and malformed metadata JSON. The WP-01 socket reader also rejects malformed envelope JSON, trailing JSON and invalid UTF-8. Validate declared file size, SHA-256, MIME/signature, permissions, and publish no partial files when attachment transfer is implemented in WP-09. Use DataInputStream / DataOutputStream layered with buffered byte streams; character conversion only on an isolated bounded JSON payload via Reader/Writer, never wrap socket independently with character reader that can read ahead into binary. Flush full frame, one writer per connection. No Java object serialization. Action schemas are finalized before their implementing WP; binary P1 attachment schemas are finalized before WP-09.

### V1 JSON envelope contract

Every request, response and event is one UTF-8 JSON object in a JSON frame. Its `version` is `1` and its `type` is `REQUEST`, `RESPONSE` or `EVENT`. A request contains a canonical lowercase UUID `requestId`, a non-empty `action` of at most 64 characters, and an object-valued `payload`. `operationId` is an optional UUID for logical mutations. Passwords and other credentials never use an operation ID or appear in logs. Request IDs identify one attempt. Operation IDs identify one logical mutation across retries.

A response echoes the request ID and action. It has `success: true` with an object-valued payload, or `success: false` with an error object containing a typed `code` and user-safe, non-empty `message` of at most 512 characters. Responses do not carry an operation ID. Null fields are omitted. An event contains a non-empty `event` name of at most 64 characters and object payload, with no request ID. The shared `ProtocolEnvelope` contract enforces protocol version, message-specific fields, UUID format, UTF-8 validity, and the JSON payload limit.

The first message on each new socket is `HELLO`. Its payload carries the client protocol version. The server responds with its supported protocol version before accepting any authentication request. `PING` is session-scoped and has no persistent side effects. P1 actions do not form part of these initial socket smoke tests.

Frame bounds are independent of action payload validation. A partial header, invalid length, unknown type, incomplete frame, over-limit data or invalid UTF-8/JSON closes the connection without taking down the listener or another session. Each reader handles stream fragmentation and coalescing. Each session admits only one socket writer.

## Envelope examples
```json
{"version":1,"type":"REQUEST","requestId":"uuid-req","operationId":"uuid-op","action":"ORDER_ACCEPT","payload":{"orderId":"uuid-order","expectedVersion":3}}
```
```json
{"version":1,"type":"RESPONSE","requestId":"uuid-req","success":true,"payload":{"orderId":"uuid-order","status":"ACCEPTED","version":4}}
```
```json
{"version":1,"type":"RESPONSE","requestId":"uuid-req","success":false,"error":{"code":"ORDER_NOT_AVAILABLE","message":"Titipan sudah tidak tersedia."}}
```
```json
{"version":1,"type":"EVENT","event":"ORDER_CHANGED","payload":{"orderId":"uuid-order","version":4}}
```
Examples use placeholder IDs; actual UUIDs. RequestId correlates each request/response; operationId identifies same logical mutation across retries, bound to authenticated actor, action and canonical payload fingerprint (exclude requestId). Mutations require operationId unless explicitly session-scoped auth action; registration uses unique username and on uncertain response directs user to login or retry registration, never creates duplicate account. Store committed outcomes with data in same transaction; replays return prior result with current requestId, no repeat side effects. Return operation status only to authenticated owner. Do not echo secrets. On timeout present unknown outcome, retain ID. After reconnect/auth, retry same logical operation or status check then refresh; status NOT_FOUND may race original still processing. Bounded deadlines and pending map. Responses may interleave with events; stale responses never overwrite newer UI state. Events after commit are hints, not canonical data. Order change hints to authorized participants, public availability invalidation without private data to other authenticated sessions; fetch current authorized state. Push P1, P0 refresh after action and explicit refresh/polling as needed.

## Actions
| Group | Actions |
|---|---|
| Connection | HELLO, PING |
| Auth | REGISTER, LOGIN, LOGOUT, PASSWORD_CHANGE (P1) |
| Profile | PROFILE_GET, PROFILE_UPDATE |
| Browse | ORDER_LIST, ORDER_GET, MY_ORDERS, ORDER_HISTORY |
| Mutations | ORDER_CREATE, ORDER_UPDATE, ORDER_ACCEPT, ORDER_CANCEL, ORDER_TRANSITION, ORDER_CONFIRM |
| Recovery | OPERATION_STATUS |
| P1 messaging | MESSAGE_SEND, MESSAGE_LIST, NOTIFICATION_LIST |
| P1 files | ATTACHMENT_UPLOAD, ATTACHMENT_DOWNLOAD (binary metadata carries requestId, operationId for mutations, version, action, order/attachment ID, size, mime, hash; same framing rules) |
| P1 budgets | BUDGET_PROPOSE, BUDGET_DECIDE |

### Authentication action schemas (WP-04)

Action names and payload keys are case-sensitive. Reject missing, wrong-type, oversized, or unexpected fields. Passwords are accepted only in the REGISTER/LOGIN request payload; never include request payloads, passwords, hashes, salts, or session internals in logs or responses. Authentication actions are session-scoped and do not use `operationId`.

| Action | Request payload | Success payload |
|---|---|---|
| REGISTER | `{ "username": string, "displayName": string, "password": string }` | `{ "profile": { "id": UUID, "username": string, "displayName": string } }` |
| LOGIN | `{ "username": string, "password": string }` | `{ "profile": { "id": UUID, "username": string, "displayName": string } }` |
| LOGOUT | `{}` | `{ "loggedOut": true }` |
| PROFILE_GET | `{}` | `{ "profile": { "id": UUID, "username": string, "displayName": string } }` |
| PROFILE_UPDATE | `{ "displayName": string }` | `{ "profile": { "id": UUID, "username": string, "displayName": string } }` |

REGISTER creates the account but does not implicitly authenticate. Passwords are 1–1,024 Java `char` values and are not trimmed. Username normalization and uniqueness follow `UserAccountRepository`; duplicate concurrent registrations produce exactly one account and `USERNAME_TAKEN` for the losing request. A lost REGISTER response has unknown outcome; retrying may return `USERNAME_TAKEN`, so the UI must direct the user to attempt LOGIN. LOGIN returns no bearer token: the server binds identity to the current TCP connection. Repeated LOGIN or REGISTER on an already-authenticated connection is rejected with `FORBIDDEN`. PROFILE actions take no actor ID; the server resolves the actor only from its connection-bound session. LOGOUT revokes only that connection's session. Disconnect also revokes that connection's session; reconnect requires HELLO and LOGIN again. Payload-supplied identity fields are invalid and cannot switch or impersonate an account.

Failed and in-flight LOGIN attempts are limited to five per normalized username in a 60-second rolling window, with at most 1,024 tracked usernames. If the tracker is full and no entries can expire, new usernames are temporarily rejected with `AUTH_RATE_LIMITED` until an entry can be reclaimed; this is the deliberate memory bound and can temporarily reduce login availability after many distinct failed usernames. At most four password hash/verification operations (including registration) may run concurrently; excess work fails with `SERVER_BUSY`. The username-attempt limit returns `AUTH_RATE_LIMITED`. Unknown usernames use a startup-generated dummy verifier with the same PBKDF2 parameters and the same user-safe failure as wrong passwords. Password hashing/verification occurs outside SQLite write transactions and uses the existing versioned PBKDF2-HMAC-SHA256 policy. Profile responses contain only the public profile fields above; password verifiers never leave server persistence.

### Order and recovery action schemas (WP-05–07)

All order actions require a valid authenticated connection. Actor identity is resolved from that connection's server session; payloads reject `actorId`, `requesterId`, `runnerId`, and other unexpected fields. A client cannot choose its requester or runner identity. Status values are `OPEN`, `ACCEPTED`, `PURCHASING`, `DELIVERING`, `DELIVERED`, `COMPLETED`, `CANCELLED`, and `EXPIRED`; only the transition edges in `REQUIREMENTS.md` are legal. Terminal states do not reopen.

Every page request supplies integer `page` (0–20,000) and `pageSize` (1–50). Responses return `page`, `pageSize`, `totalItems`, `hasMore`, and the named array. Pages are stable: orders sort by `createdAtMs` descending then ID descending; history sorts by occurrence time ascending then history ID ascending. `MY_ORDERS.scope` is `ALL`, `REQUESTED`, or `HELPED`; these are relationship filters, not account roles. Lists never return `privateDeliveryAddress`.

| Action | Request payload | Success payload |
|---|---|---|
| ORDER_LIST | `{ "page": integer, "pageSize": integer }` | `{ "orders": [OrderSummary], "page": integer, "pageSize": integer, "totalItems": integer, "hasMore": boolean }` — authenticated, open, unexpired marketplace offers only |
| MY_ORDERS | `{ "page": integer, "pageSize": integer, "scope": "ALL" | "REQUESTED" | "HELPED" }` | Same page fields with `orders`; only the session user's own requester/runner records |
| ORDER_GET | `{ "orderId": UUID }` | `{ "order": OrderSummary }` — an unclaimed unexpired offer is public to authenticated users; accepted/closed records are visible only to requester/runner. The requester may see their address before claim; only requester and assigned runner may see it after claim |
| ORDER_HISTORY | `{ "orderId": UUID, "page": integer, "pageSize": integer }` | `{ "entries": [OrderHistoryEntry], "page": integer, "pageSize": integer, "totalItems": integer, "hasMore": boolean }` — requester and assigned runner only; expiry actor is `null` with display label `Sistem` |
| ORDER_CREATE | `{ "title": string, "details": string, "purchaseLocation": string, "privateDeliveryAddress": string, "notes": string, "budgetMinor": integer, "feeMinor": integer, "deadlineMs": integer }` | `{ "orderId": UUID, "publicCode": string, "status": "OPEN", "version": 1 }` |
| ORDER_UPDATE | `{ "orderId": UUID, "expectedVersion": integer, "title": string, "details": string, "purchaseLocation": string, "privateDeliveryAddress": string, "notes": string, "budgetMinor": integer, "feeMinor": integer, "deadlineMs": integer }` | `{ "orderId": UUID, "status": "OPEN", "version": integer }` — requester only, still OPEN and before its deadline |
| ORDER_ACCEPT | `{ "orderId": UUID, "expectedVersion": integer }` | `{ "orderId": UUID, "status": "ACCEPTED", "version": integer }` — a non-requester atomically claims an unexpired OPEN order |
| ORDER_CANCEL | `{ "orderId": UUID, "expectedVersion": integer, "reason"?: string }` | `{ "orderId": UUID, "status": "CANCELLED", "version": integer }` — requester may cancel their OPEN/unexpired order; assigned runner may cancel ACCEPTED or PURCHASING only if no spending occurred and a nonblank reason is supplied |
| ORDER_TRANSITION | `{ "orderId": UUID, "expectedVersion": integer, "targetStatus": "PURCHASING" | "DELIVERING" | "DELIVERED", "actualCostMinor"?: integer }` | `{ "orderId": UUID, "status": string, "version": integer }` — assigned runner only; `actualCostMinor` is required exactly for PURCHASING→DELIVERING and must not exceed the approved budget |
| ORDER_CONFIRM | `{ "orderId": UUID, "expectedVersion": integer }` | `{ "orderId": UUID, "status": "COMPLETED", "version": integer }` — requester confirms DELIVERED; no payment/receipt inference |
| OPERATION_STATUS | `{ "operationId": UUID }` | `{ "state": "COMMITTED", "result": object }`, `{ "state": "REJECTED", "errorCode": string }`, or `{ "state": "NOT_FOUND", "conclusive": false }` — lookup is scoped to the authenticated actor |

Every mutation carries a UUID `operationId` in the request envelope. It is bound to the server-derived actor, action, and canonical payload. The business row (when any), status-history entry, and bounded stored outcome commit in one SQLite transaction through the write coordinator. A mutation response is sent only after commit. Deterministic domain rejections are also stored as `REJECTED` outcomes, so retrying the same logical operation cannot change its answer; SQL/transaction failures roll back and are not recorded as success. Reusing an actor/operation ID for a different action or payload returns `OPERATION_ID_CONFLICT`. Operation results contain only bounded, safe metadata, not the delivery address or credentials. Retain these rows for the prototype lifetime; no time-based cleanup may invalidate supported retries.

On timeout, disconnect, or lost reply, keep the original operation ID and payload. The client may query `OPERATION_STATUS`, but `NOT_FOUND` with `conclusive:false` can race an in-flight commit; it does not prove failure. Retry the exact same mutation with the same ID. After a client restart where that ID was lost, inspect current orders/history before creating a new operation. On reconnect, authenticate again and refresh server state; reject late UI callbacks from an older session generation.

Order text fields are case-sensitive JSON strings with exact field allowlists: title 1–120 characters, details 0–2,000, purchase location 1–160, private delivery address 1–500, notes 0–1,000, and cancellation reason 1–512. Required text is trimmed at its boundaries and cannot be blank. Integer amounts and timestamps are exact signed 64-bit integers (no decimal or exponent notation): `budgetMinor` is positive, `feeMinor` is nonnegative, and an actual purchase cost is nonnegative and at most budget. Amounts represent whole Indonesian Rupiah; estimated `budgetMinor + feeMinor` is calculated with checked arithmetic and overflow is rejected. No smaller product ceiling is specified in the approved baseline. A deadline is an absolute Unix epoch millisecond UTC timestamp, must be in the future on create/edit, and acceptance is legal only while server time is strictly earlier. Due offers are hidden immediately and are transitioned to EXPIRED with history by the server expiry sweep, even if no client is online.

Order error codes use the existing V1 families: `INVALID_REQUEST`, `AUTH_REQUIRED`, `FORBIDDEN`, `NOT_FOUND`, `ORDER_NOT_AVAILABLE`, `VERSION_CONFLICT`, `INVALID_TRANSITION`, `BUDGET_EXCEEDED`, `OPERATION_ID_CONFLICT`, `SERVER_BUSY`, and `INTERNAL_ERROR`. Private order reads use a uniform not-found response when the actor is not a participant. No successful mutation is acknowledged before commit.

All protected actions require an authenticated session; contextual order permissions are derived from the server-owned requester/runner assignment. Order mutation version, actual-cost and cancellation-reason rules are defined by the WP-05–07 schemas above. Error families include INVALID_REQUEST, UNSUPPORTED_VERSION, AUTH_REQUIRED, INVALID_CREDENTIALS, USERNAME_TAKEN, AUTH_RATE_LIMITED, FORBIDDEN, NOT_FOUND, ORDER_NOT_AVAILABLE, VERSION_CONFLICT, INVALID_TRANSITION, BUDGET_EXCEEDED, OPERATION_ID_CONFLICT, SERVER_BUSY, INTERNAL_ERROR. Avoid disclosure of private order data. Never report successful save before commit.

## UDP discovery (P1 academic target)
Separate configurable UDP port (proposed 5051), only on allowed LAN interface. Small versioned discovery request/response with nonce, service name and TCP port; client uses source address and validates version/nonce, deduplicates and times out, manual IP fallback. No identity, session, password, order data, or authoritative trust from UDP. Rate-limit replies and avoid response amplification; do not auto-open firewall or broadcast outside private LAN. Broadcast can fail on Wi-Fi isolation; document and use manual fallback. TCP remains authoritative for all business operations. Details/test vectors to be finalized before WP-08.
