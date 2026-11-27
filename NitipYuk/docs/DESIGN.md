# Design baseline v0.3 — Purple Soft Minimalist Marketplace

## Visual direction
Brio is the primary reference for desktop shell: white sidebar, soft lavender workspace, rounded white surfaces, restrained typography, minimal separators, outline icons, active navigation indicator. LONOS is secondary reference for marketplace grid, hierarchy of price/fees, product-detail composition, and restrained pill action with circular arrow. Adapt rather than copy logos or exact proprietary imagery. Read originals in `design/references/` (relative to this docs directory); see SOURCE_MANIFEST. The three Brio originals are byte-identical, not three distinct layouts. Palette sampled from user image; supersedes green v0.1–0.2.

Brand: NitipYuk; tagline “Titip mudah, bantu sesama.” Friendly, trustworthy, practical and youthful. Conceptual wordmark `nitipyuk.` dark first segment and Purple 60 second segment; app icon shopping bag with two opposing arrows. Logo not yet production asset; create original vectors during WP-03, verify 16/32/48 px readability. Plus Jakarta Sans static font resources (OFL license to be verified and included at acquisition), regular/medium/semibold/bold. Native Windows title bar; avoid custom chrome. Light only P0/P1, dark mode P2.

## Tokens
| Color scale | HEX |
|---|---|
| Purple 10 | #EFEFFF |
| Purple 20 | #D9D7FF |
| Purple 30 | #BDB8FF |
| Purple 40 | #A7A1FC |
| Purple 50 | #928BFB |
| Purple 60 | #665FE1 |
| Purple 70 | #4D46D4 |
| Purple 80 | #3C30BD |
| Purple 90 | #2620A4 |
| Purple 100 | #240A8E |

Primary #4D46D4; hover #3C30BD; pressed #2620A4; accent #665FE1; workspace/subtle #EFEFFF; white #FFFFFF; border #E2E4EC; text #172036; secondary #657087. Purple 20 selected/illustrations, not normal text. Accent use sparingly. Status palette:
| State | Label | Foreground | Background |
|---|---|---|---|
| OPEN | Tersedia | #4D46D4 | #EFEFFF |
| ACCEPTED | Diterima runner | #3157B7 | #E8EEFF |
| PURCHASING | Sedang dibeli | #92520F | #FFF3DB |
| DELIVERING | Sedang diantar | #4D46D4 | #EFEFFF |
| DELIVERED | Menunggu konfirmasi | #92520F | #FFF3DB |
| COMPLETED | Selesai | #157347 | #E4F5EB |
| CANCELLED | Dibatalkan | #B42332 | #FDEBEC |
| EXPIRED | Kedaluwarsa | #657087 | #F1F2F5 |

Normal text contrast >=4.5:1; verify all rendered foreground/background pairs and focus indicators; replace low-contrast pair only with documented token adjustment. Do not rely on color alone. Green reserved for success/connection, red errors, amber attention. Typography: display 32 bold, page title 28 bold, section 20 semibold, card 16 semibold, body/button 14, supporting 13, caption 12 (logical px, adapt to screen). Spacing 4/8/12/16/20/24/32/48; input 44, button 40; radius 6 small, 8 controls, 16–20 panels, pill only selected marketplace actions; sidebar 240 expanded/72 compact, header 64, status bar 28, page padding 28–32. Minimal shadow, border only where helpful. Subtle transitions 120–200 ms, not required to complete task. CSS JavaFX looked-up colors and style classes; not browser CSS.

## Layout & navigation
Single main window after login: white sidebar with logo and Beranda, Jelajahi, Pesanan Saya, Pesan (P1), Pengaturan, Keluar; compact sidebar accessible tooltips; workspace lavender; header search (P1) and contextual Buat Titipan; optional notifications P1; status bar connection. No dominant hero, excessive cards, admin KPIs or decorative stock images. Dashboard: three summaries (own active requests, helping, available), one white grouped marketplace panel with cards. Explore: grid as default (adaptive number of columns); optional list toggle later; items without photos remain complete (small neutral icon/placeholder, no fabricated product photo; if category unavailable use generic bag). Order detail: show title, items, purchase location, budget, fee, deadline, role-specific actions; full delivery address restricted. My Orders: tabs requester/runner and active/history, minimal row separators. Chat P1: split list/conversation with order context. Form one page, vertical scroll, explicit field labels, budget+fee estimate, acceptance deadline, error hints, unsent draft. Settings profile and network configuration; no dead placeholder controls for deferred features.

### Original screen IDs (Phase 02)
| ID | Screen | Priority |
|---|---|---|
| UI-01 | Server Connection (manual IP/port, discovery P1) | P0 |
| UI-02 | Login | P0 |
| UI-03 | Register | P0 |
| UI-04 | Dashboard / app shell | P0 |
| UI-05 | Explore Orders | P0 |
| UI-06 | Create/Edit Order | P0 |
| UI-07 | Order Detail / progress | P0 |
| UI-08 | My Orders | P0 |
| UI-09 | Messages | P1 |
| UI-10 | Order History (tab in My Orders) | P0 |
| UI-11 | Profile & Settings | P0 |
Cross-screen deliverables (not new screen IDs): connection banners, confirmation dialogs, toast, loading, empty, error, conflict, receipt preview/upload P1, notifications P1, budget approval P1.

## Interaction and accessibility
Requester: create → publish (confirmed by server) → monitor → confirm delivered. Runner: browse → detail → claim → purchase → record cost/start delivery → mark handed over → wait confirmation. Actions depend on REQUIREMENTS state rules; UI disabling is not authorization. Own open order edit/cancel; other open order claim; runner in ACCEPTED starts purchase/cancels with reason; PURCHASING records actual+deliver/cancels if no spend; DELIVERING marks handed over; DELIVERED requester confirms; terminal read-only. P0 no chat/budget override; P1 conditionally adds these. Display expiry deadline, fee and cost separately. Connection unknown outcome copy: “Belum dapat memastikan hasil tindakan. Periksa kembali setelah terhubung.” Conflict: “Titipan ini sudah diambil pengguna lain.” Stale: “Informasi titipan telah berubah. Periksa kembali sebelum melanjutkan.” Login: “Username atau password tidak sesuai.” Connection: “Tidak dapat terhubung ke server. Periksa koneksi dan coba lagi.” Do not show exceptions to user. Preserve form draft in memory, disable network actions while offline; status distinguishes reconnecting, login required, syncing, connected; do not claim connected-ready before auth/refresh. Confirm destructive actions. Keyboard Tab/Enter, visible focus, accessible labels, no color-only status, responsive content, currency IDR and local date/time.

## JavaFX layout and resources
BorderPane app shell, VBox/HBox sidebar/header, ListView custom cells for orders/messages, GridPane/TilePane for browse, ScrollPane for form/detail, StackPane overlay toast, Dialog, ProgressIndicator, reusable status labels and buttons. Use FXML/controller/service separation. Suggested resources: `client/src/main/resources/{fxml,css,fonts,icons,images/brand}`. Tokens/base/components/screen CSS; local bundled resources with licenses; use consistent outline vector icons. No runtime remote asset requests. Avoid full custom UI framework or decorative animations. Default 1280x800 clamped to available bounds, adaptive at 1280/1000 logical px (compact sidebar then single column/detail page); proposed minimum 960x640 must not prevent use on smaller available logical bounds due to scaling; vertical scrolling and no inaccessible primary actions. Verify 1366x768, 1920x1080, 125/150% scaling where supported.

## Review evidence
Read actual reference screenshots. Launch real JavaFX app, capture login, dashboard, explore, form, order detail, table/history, connection/error states and P1 features at target sizes; review alignment, spacing, contrast, keyboard flow, no clipping, no stale/fake data. Review against Brio/LONOS principles, not pixel-for-pixel copying. Screenshots and usability evidence go under local ignored evidence output or explicitly authorized project docs. Mockups not actual app; no screenshots, final logo files or usability results yet.
