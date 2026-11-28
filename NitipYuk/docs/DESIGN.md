# Design baseline v0.4 — Purple Soft Minimalist Marketplace

## Visual direction
Brio is the primary reference for desktop shell: white sidebar, soft lavender workspace, rounded white surfaces, restrained typography, minimal separators, outline icons, active navigation indicator. LONOS is secondary reference for marketplace grid, hierarchy of price/fees, product-detail composition, and restrained pill action with circular arrow. Adapt rather than copy logos or exact proprietary imagery. Read originals in `design/references/` (relative to this docs directory); see SOURCE_MANIFEST. The three Brio originals are byte-identical, not three distinct layouts. Palette sampled from user image; supersedes green v0.1–0.2.

Brand Identity v0.4: NitipYuk; tagline “Titip mudah, bantu sesama.” Friendly, trustworthy, practical and youthful. The approved custom N-Bag wordmark replaces the generic shopping-bag logo. Use the supplied primary wordmark for the expanded sidebar, monochrome wordmark on the compact status strip, and app icon at compact sizes. Preserve the source SVG files byte-for-byte. Do not redraw the N-Bag mark or replace it with generic bag artwork. Native Windows title bar; avoid custom chrome. Light only P0/P1, dark mode P2.

The three user-supplied brand assets are stored at `client/src/main/resources/image/brand/` and SHA-256 verified:

| Asset | SHA-256 |
|---|---|
| `nitipyuk-primary.svg` | `6A2494F279252D37B1B1B190A67E917008C6C8409FD736DC7C43F5F906039B69` |
| `nitipyuk-monochrome.svg` | `74B94BFEEC2C8E83D77C8BD47159180EA7164B1E0F2B5859280A0EA499F1BE02` |
| `nitipyuk-app-icon.svg` | `4E7BD7C00539220D12758CFD62011C7138DF73152746A71CDD2AFAB1DA51522C` |

JavaFX `Image` does not decode SVG. `id.nitipyuk.client.ui.brand.BrandSvgView` renders these supplied files directly with JavaFX `SVGPath` and JavaFX gradients. Its narrow parser handles the SVG path, even-odd fill, rectangle, translation/scale, and user-space linear-gradient features used by the supplied assets; it adds no SVG dependency and retains each original source. Other, unrelated SVG syntax is intentionally unsupported.

Typography is Plus Jakarta Sans static TrueType, weights 400/500/600/700. Files are pinned to the official Tokotype `2.7.1` release and bundled under `client/src/main/resources/fonts/plus-jakarta-sans/` with `OFL.txt`. Source: [Plus Jakarta Sans 2.7.1 static fonts](https://github.com/tokotype/PlusJakartaSans/tree/2.7.1/fonts/ttf) · [OFL 1.1](https://github.com/tokotype/PlusJakartaSans/blob/2.7.1/OFL.txt). SHA-256:

| File | SHA-256 |
|---|---|
| `PlusJakartaSans-Regular.ttf` | `6BCFBB10639B8A206B4F8A0A1A29459E7255B1481C95E20D587DD1F1A4B24646` |
| `PlusJakartaSans-Medium.ttf` | `8E60A920AF7FCC9D9E2768AAA51C8595A1C72A9FF3DA87C216A319023158EBF2` |
| `PlusJakartaSans-SemiBold.ttf` | `DE75DDB3917C5A3F2B7D0CD65FCF63795710F2E1FD944199A73A01731E66FD43` |
| `PlusJakartaSans-Bold.ttf` | `14972F80FB151F32FB7129C6AD1893F6DD2A9D8BAC30C40508C99E7F289B6682` |
| `OFL.txt` | `995C7199CAB65954F545996326755DAEE7B63CC6B42B06C13DA1F9502AB08A99` |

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

Contrast adjustment for the JavaFX foundation: the approved secondary text token `#657087` is used on white surfaces (4.99:1) but measures 4.37:1 against Purple 10 `#EFEFFF`. The UI therefore uses `#586379` for secondary copy on the lavender workspace (5.31:1); the base palette and primary Purple tokens remain unchanged.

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
Requester: create → publish (confirmed by server) → monitor → confirm delivered. Runner: browse → detail → claim → purchase → record cost/start delivery → mark handed over → wait confirmation. Actions depend on REQUIREMENTS state rules; UI disabling is not authorization. Own open order edit/cancel; other open order claim; runner in ACCEPTED starts purchase/cancels with reason; PURCHASING records actual+deliver or cancels only after confirming failed purchase/no spend with a reason; DELIVERING marks handed over; DELIVERED requester confirms; terminal read-only. P0 no chat/budget override; P1 conditionally adds these. Display expiry deadline, fee and cost separately. The dashboard uses server totals filtered by active status; My Orders filters by requested/helped relationship and active/history status without inferring a permanent user role. Browse/list cards use the bounded address-free projection, and selecting a card fetches its detail. Connection unknown outcome copy: “Belum dapat memastikan hasil tindakan. Periksa kembali setelah terhubung.” Conflict: “Titipan ini sudah diambil pengguna lain.” Stale: “Informasi titipan telah berubah. Periksa kembali sebelum melanjutkan.” Login: “Username atau password tidak sesuai.” Connection: “Tidak dapat terhubung ke server. Periksa koneksi dan coba lagi.” Do not show exceptions to user. Keep any pending mutation in memory and bind it to the originating account and server endpoint; never offer its private draft to another signed-in account. A timeout, malformed reply or generic server error leaves the outcome unknown; resolve only after reconnecting to the same endpoint as the same account. Preserve form draft in memory, disable network actions while offline; status distinguishes reconnecting, login required, syncing, connected; do not claim connected-ready before auth/refresh. Confirm destructive actions. Keyboard Tab/Enter, visible focus, accessible labels, no color-only status, responsive content, currency IDR and local date/time.

## JavaFX layout and resources
BorderPane app shell, VBox/HBox sidebar/header, ListView custom cells for orders/messages, GridPane/TilePane for browse, ScrollPane for form/detail, StackPane overlay toast, Dialog, ProgressIndicator, reusable status labels and buttons. Use FXML/controller/service separation. Resources are grouped under `client/src/main/resources/id/nitipyuk/client/ui/` and `/fonts/plus-jakarta-sans/`, `/image/brand/`. Load the local fonts before applying JavaFX CSS. Use consistent outline icons. No runtime remote asset requests. Avoid a full custom UI framework or decorative animations. Default 1280×800 clamped to available logical bounds; collapse the sidebar below 1120 logical px, keep Explore search visible at compact widths, and keep content scrollable. Verify 1366×768, 1920×1080 and 125/150% scaling where supported.

## Review evidence
The original Brio, LONOS and Purple palette images were inspected directly. The preview-only entry point `id.nitipyuk.client.ui.DesignPreviewApplication` loads synthetic fixtures from the isolated `id.nitipyuk.client.ui.preview` package. It is visibly titled “Pratinjau desain”; the preview footer states that sample data is not saved. The smoke/production entry point does not import preview fixtures or show sample records. Launch the preview with the pinned Maven JavaFX plugin's `javafx:run` goal targeting `id.nitipyuk.client.ui.DesignPreviewApplication`.

The original WP-03 baseline preview was reviewed from JavaFX scene snapshots on Windows with a 1344 × 792 logical work area and `Stage.getOutputScaleX/Y() = 1.25` (125%). The preview clamps the outer JavaFX Stage to the available visual bounds before showing it, then centers the initial stage. The captured wide Stage was at (32, 0), 1280 × 792, with `withinAvailable=true`; its client scene was 1266 × 754, rasterized to 1582 × 944. The capture harness then resized the Stage at the same left edge (x=32): at 1024 × 700, the 1010 × 662 scene keeps the compact sidebar and search field; at the pre-refinement 960 × 700 baseline, the 946 × 662 scene hid search and stacked cards. This is left-anchored programmatic resizing in the capture harness; it is not a product auto-centering rule. All six baseline Stage bounds reported `withinAvailable=true`. Captures use the actual running FXML scene, CSS, loaded Plus Jakarta Sans fonts, supplied SVG assets and synthetic preview fixtures; native window chrome is outside the scene snapshots. The focus screenshot shows the primary action's visible focus treatment with the JavaFX scene reporting that button as its focus owner. Native UI automation did not expose the JavaFX stage, so actual Tab-key traversal was not driven; traversal order remains a verification limitation. No 150% display was available in this session.

Actual JavaFX screenshots and the Maven launch/capture log for the original WP-03 foundation are in Git-ignored `evidence/wp-03/runtime-screenshots-final/` and `evidence/wp-03/runtime-capture-final.log`. The six files cover the available-bounds dashboard, wide explore/search, focused action, and the original compact layouts. They are retained as before-refinement evidence. The preview keeps synthetic records in `ui.preview` and identifies that data is not saved. These are rendered app scenes, not mockups; no usability results are claimed.

### M1 bounded visual refinement — 28 November 2026

This pass refines only the isolated JavaFX design preview. It preserves the three approved Brand v0.4 SVG bytes, the Purple tokens, Plus Jakarta Sans, FXML/CSS/controller boundaries, and the `ui.preview`-only synthetic fixtures. No dependency or production order-schema changes were introduced.

- Dashboard summaries use three equal fluid cards and stay on one row at the tested 960-logical-pixel width (257 px per card in the final capture).
- Marketplace cards derive their column count and width from the available content width, targeting about 300 px minimum readable width (with a 1 px JavaFX snap gutter) and a 520 px maximum. Runtime layout reports show three 308 px cards at the 1280 stage, two 427 px cards at 1024, and two 395 px cards at 960. Remaining items begin a second row. A reserved 38 px location row keeps all card price/detail footers aligned when locations wrap.
- Explore search stays visible at both compact widths. A single page title replaces the previous eyebrow/duplicate body title; the promotional sidebar panel, duplicate footer wordmark and permanent “Pemesan” label are removed. Compact navigation keeps the supplied app icon and accessible tooltips.
- Marketplace cards use grouped metadata, outlined “Detail” actions with a right-arrow glyph and a location pin. Dashboard Detail actions open the matching preview item; Explore counts match visible search results. Preview copy uses campus-area sample requests. “Titipan yang saya minta” and “Titipan yang saya bantu” describe account activity without assigning a permanent profile role.
- Navigation selection and keyboard focus use distinct treatments. The content scrollbar thumb and its hover/pressed states use approved Purple 60/70/80 tokens, with a wider track for visibility.

The refreshed six actual JavaFX captures are in Git-ignored `evidence/wp-03/runtime-screenshots-refined/`; the launch and measured layout log is `evidence/wp-03/runtime-capture-refined.log`. Captures cover the 1280×792 dashboard, Explore and focused action; the 1024×700 compact Explore/search layout; and 960×700 compact Explore and dashboard. All six Stage bounds report `withinAvailable=true` on the 1344×792 logical work area at 125% output scale. The logged widths and row placements confirm three cards at 1280, two at 1024/960, and one-row summaries at 960. A visual review confirmed aligned card footers, readable content, visible compact search, and a distinct selected-navigation/focused-action state. The final compact dashboard shows a clear scrollbar thumb. These captures use the live FXML/CSS, local fonts and supplied wordmark; they omit native window chrome. Actual Tab-key traversal and 150% scaling remain unverified, and no usability study is claimed.

### WP-04 authentication screens — 28 November 2026

The production authentication entry point uses the same approved Brand v0.4 N-Bag SVGs, Purple tokens and bundled Plus Jakarta Sans as the preview. Guest screens provide a clear server connection card followed by sign-in and registration; connected accounts share the established shell with a responsive sidebar, Beranda and Profil navigation, profile editing and sign-out. The compact sidebar keeps accessible icon labels/tooltips, and the active navigation state remains visually distinct from keyboard focus. Guest messages wrap inside the card so validation, registration recovery and connection failures remain readable.

Network work stays in the client authentication service's bounded worker. The JavaFX controller exposes a progress indicator, contextual activity text, disabled conflicting controls, focused field feedback and generic sign-in errors. Server-authoritative profile values populate the account screens; no preview order fixtures enter this path. Registration deliberately returns to sign-in rather than treating an unconfirmed connection as an authenticated session.

The actual production JavaFX → TCP → SQLite flow was run against a server bound to `127.0.0.1` and the isolated synthetic database at `evidence/wp-04/manual.sqlite`. The walkthrough covered connect, register, sign in, home, profile read/update, sign out, reconnect and fresh sign-in. Native Tab traversal was exercised on connection, sign-in and registration fields/buttons. Live accessibility state showed both connection and sign-in loading text, a progress indicator and disabled form controls; invalid credentials produced the generic error and returned focus to the username field. An unavailable loopback port showed the readable connection-failure state. The captured screens contain no password characters or password hashes.

Thirteen actual JavaFX scene screenshots are in ignored `evidence/wp-04/runtime-screenshots/`. They cover the connection screen, sign-in, registration, account-created confirmation, authenticated home, profile, sign-out and refused connection; representative examples are `01-connect.png`, `03-register.png`, `04-login.png`, `05-home.png`, `06-profile.png` and `13-connect.png`. The scene raster is 1582 × 943 px at the available Windows 125% output scale. Keyboard focus is visible in the connection, registration and profile captures. Actual UI use confirmed control visibility and readable wrapping; the screenshots exclude native window chrome. Only the available 125% scale was tested. A usability study and 150% display check are not claimed.

### M3 production order screens — 28 November 2026

The production order screens retain the accepted authentication App Shell, supplied Brand v0.4 SVG bytes, Purple tokens and bundled Plus Jakarta Sans. No production fields, external dependencies, architecture boundaries or preview-fixture imports were added.

- Order detail groups the order information and transaction parties in one panel and puts budget, fee, actual cost and final total in a separate cost panel. It uses two columns when content is at least 860 logical pixels wide and stacks the panels below that width. Fact rows reflow from two columns to one when the information panel is below 470 pixels.
- Fulfillment uses a connected five-step timeline. It switches from horizontal to vertical below 760 logical pixels. The steps distinguish runner acceptance, purchase start, delivery start, “Menunggu konfirmasi” (`DELIVERED`) and confirmed receipt (`COMPLETED`). Canceled and expired orders keep a separate terminal message. The state label and accessible text remain available without relying on color alone.
- Role- and state-specific actions remain grouped in a detail panel and keep their server checks. Buttons include order context in accessible names. Private delivery addresses still render only when the server’s participant detail contains them; public and observer captures contain no private address.
- Create/Edit Order uses grouped sections and a wider fluid form; My Orders filters wrap and a single or two-result page gets readable card widths capped at 720 logical pixels on wide screens. History keeps the order title, status, actor, local time and localized reason together. Native fulfillment dialogs share the app colors and focus treatment; explanatory text wraps within the dialog and action buttons reserve enough width to show complete labels.
- Recovery and conflict notices appear before the main screen content. Technical copy is shortened; the exact pending operation ID, payload, account/endpoint binding and replay actions are unchanged. Loading, empty, error, stale and read-retry paths continue to use server responses; preview fixtures remain isolated from the production flow.

The refinement was reviewed from three distinct production `AuthenticationApplication` Stages against a loopback server and isolated SQLite file. The Stage capture used the actual FXML and App Shell, not the controller harness or design preview. Before captures are in ignored `evidence/wp-05-07/runtime-screenshots-wp06/`; for example `09-requester-completed-detail.png` shows the earlier single-column detail. After captures are in ignored `evidence/wp-05-07/m3-refinement-production-verified-20261128-224906/screenshots/`: `requester/completed-detail-wide.png`, `requester/completed-detail-compact.png`, `requester/completed-progress-wide.png`, `requester/completed-progress-compact.png`, `requester/my-orders-wide.png`, `requester/create-order-wide.png`, `requester/edit-order-wide.png`, `requester/order-history-wide.png`, `requester/confirm-received-dialog.png`, `runner/accept-order-dialog.png`, and `runner/record-purchase-dialog.png`. The production test opened and inspected the prefilled Edit form but did not submit an edit. Screens show 1795 × 1116 px wide, 1532 × 1078 px medium, and 995 × 1078 px compact scenes at the available 125% output scale; native window chrome is omitted. The test also checks that a single My Orders record uses a fluid 650–740 logical pixel card, wide and compact stages choose horizontal and vertical timelines respectively, dialog copy has a wrap-enabled bounded width, and action buttons reserve enough width. Runtime captures were visually inspected to confirm the receipt-confirmation message and action label remain fully visible. Public detail/offer views hide the private address. Both scopes use synthetic data and local loopback only.

The original M3 acceptance only exposed a 125% display scale in this environment. Native keyboard traversal for the order controls, 150% scaling, usability study, hosted CI and multi-machine LAN remain unverified. Keyboard support continues to use JavaFX focus traversal, visible focus pseudo-classes and accessible control names.
