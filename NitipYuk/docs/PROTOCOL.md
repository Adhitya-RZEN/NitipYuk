# Network protocol v1 — implementation contract
Persistent TCP, UTF-8, big-endian frame header. Proposed default port 5050, connect timeout 5 s, request timeout 10 s, heartbeat 15 s, failure threshold 45 s, max sessions 16. Distinguish connection, request, total frame and blocked writer deadlines. No assumption that read() equals one frame. HELLO verifies protocol version before authentication. Reconnect reauthenticates and refreshes; no offline ordering.

## Framing
4-byte signed positive length counting type + payload (not the length header), 1-byte type (0x01 JSON, 0x02 binary P1), then payload. Validate length before allocation, reject unknown type or invalid frame. Proposed cap JSON payload 64 KiB, metadata 16 KiB, binary data 5 MiB; max global length 1+4+16 KiB+5 MiB. Read type then enforce type-specific cap. Binary payload = 4-byte metadata length + UTF-8 JSON metadata + remaining file bytes. Validate lengths, declared size, SHA-256, MIME/signature, permissions; malformed or truncated frame closes connection, no partial publication. Use DataInputStream / DataOutputStream layered with buffered byte streams; character conversion only on isolated bounded JSON payload via Reader/Writer, never wrap socket independently with character reader that can read ahead into binary. Flush full frame, one writer per connection. Reject trailing invalid JSON and invalid UTF-8; validate shapes/types/ranges and bounded strings/lists. No Java object serialization. WP-01 fixes exact action schemas and error map before dependent implementation; binary P1 schemas finalized before WP-09.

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

All protected actions require authenticated session, role derived on server. Mutations pass expectedVersion for relevant order state; create has no prior version. ORDER_TRANSITION includes target status, actual cost only on purchase completion, optional reason per rules. List responses paginated with bounded page size; server filters expired and unauthorized records. Error families: INVALID_REQUEST, UNSUPPORTED_VERSION, AUTH_REQUIRED, INVALID_CREDENTIALS, FORBIDDEN, NOT_FOUND, ORDER_NOT_AVAILABLE, VERSION_CONFLICT, INVALID_TRANSITION, BUDGET_EXCEEDED, OPERATION_ID_CONFLICT, SERVER_BUSY, INTERNAL_ERROR. Avoid disclosure of private order existence. Never report successful save before commit.

## UDP discovery (P1 academic target)
Separate configurable UDP port (proposed 5051), only on allowed LAN interface. Small versioned discovery request/response with nonce, service name and TCP port; client uses source address and validates version/nonce, deduplicates and times out, manual IP fallback. No identity, session, password, order data, or authoritative trust from UDP. Rate-limit replies and avoid response amplification; do not auto-open firewall or broadcast outside private LAN. Broadcast can fail on Wi-Fi isolation; document and use manual fallback. TCP remains authoritative for all business operations. Details/test vectors to be finalized before WP-08.
