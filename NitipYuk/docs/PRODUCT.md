# Product baseline
NitipYuk is a desktop client-server prototype for local peer-to-peer errands around campus and boarding houses. A requester publishes a shopping request; another user (runner) accepts, buys and delivers, and the requester confirms receipt. A single account can perform both roles on different orders; it cannot accept its own order. No merchant catalog or professional driver requirement. Problem hypotheses: time/transport limitations, chat requests getting buried, unclear fees and status, duplicate acceptance. These are plausible hypotheses, not validated user research. Desktop was selected to continue prior coursework; mobility limitations make this an academic prototype, not a production service.

## Scope
| Priority | Scope |
|---|---|
| P0 core | Registration/login/logout, profile, connect by IP/port, create/edit/browse/accept/cancel orders, price recording, fulfillment, confirmation, history, recovery, persistence, explicit Stream/TCP/multithreading |
| P1 academic release target | Chat and push notification, search/filter, receipt file transfer, budget-change approval, UDP LAN discovery (recommended after assessment update, not explicit lecturer requirement), password change |
| P2 optional | Rating, avatar, dark mode, stats, reference photo, unread indicator; only after core and academic coverage |
| P3 excluded | Trip-based offers, mobile app, GPS, payment gateway/wallet, merchant integration, public deployment, AI, microservices |

## Model and economics
Order fields: title, item details, purchase location, delivery address, approved spending cap, runner fee, acceptance deadline, optional notes. Public browse must not expose full delivery address. Proposed coarse area may be stored/displayed only if explicitly added to schema and requirements; do not derive it from private address. One runner maximum. Fee fixed after acceptance. Estimated total = approved budget + fee; final total = recorded actual cost + fee. Rupiah integers. Payment happens directly outside system; no payment verification, escrow or guarantees. Higher price requires approved budget increase before purchase; P0 rejects recording above cap. Runner is responsible for confirming no spending before cancellation. Disputes or abandoned orders after spending are unresolved out-of-system limitations, not automatically completed/cancelled.

## Roles
Guest configures connection and registers/logs in. Authenticated user acts as requester or runner per order. Server operator starts/stops server and reads technical logs; no admin UI. Server is not a human actor in use-case diagram. See REQUIREMENTS for behavior.
