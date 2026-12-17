# HereBuy Chat Module Audit Report ? Phase 4A Update

**Updated:** 2026-12-17. **Current decision:** The two confirmed P0 defects are resolved in the working tree. Phase 4A is complete pending approval; Phase 4B has not started. Production readiness is not established.

## Phase 4A fixes

### Fulfilled reservations and conversation refresh

`ProductReservationPublic.status` already included `FULFILLED` when this phase started. Android already accepts the status as a string and renders it as **Reservation fulfilled**, without active-reservation controls or an expiry label. Those existing corrections were retained; no additional schema or Android change was necessary in this phase.

The new two-account API regression exercises enquiry, offer, acceptance/reservation, signed encrypted messaging, pickup proposal/confirmation, private location sharing, and mutual handover. After completion, both participants receive HTTP 200 from marketplace-events, reservations, the individual reservation, pickups, pickup-locations, transactions, and messages. Reservations and embedded event reservations serialize `FULFILLED`; purchase/sales history shows `COMPLETED`. This verifies the API sequence used by conversation refresh. It does not claim a handset UI walkthrough.

### Bilateral block enforcement

`backend/app/chat_authorization.py` centralizes conversation membership and bilateral block checks. Chat, marketplace, pickup, and transaction authorization use it. Contact checks execute before idempotency returns, expiry side effects, envelope processing, or inventory mutations on protected commerce routes.

| Operation after either participant blocks the other | Policy |
|---|---|
| New enquiry, ordinary message, attachment upload | HTTP 403 for either participant |
| Offer, counteroffer, acceptance/new reservation | HTTP 403, including direct API calls and protected retries |
| Pickup proposal/reschedule or confirmation | HTTP 403 |
| Private pickup location sharing | HTTP 403 |
| Reservation extension request or approval | HTTP 403 |
| Historical conversation, offer, reservation, pickup, location, transaction and receipt access | Existing participant authorization retained |
| Offer decline/withdrawal, pickup decline/withdrawal/cancellation, extension decline, seller location revocation | Existing ownership and state checks retained as safe cleanup |
| Existing reservation/transaction cancellation | Allowed only before handover starts; existing state checks apply |
| Transaction issue reporting | Participant-only; permitted while blocked |
| Existing transaction handover confirmation | Explicit closeout exception: buyer may confirm receipt, seller may confirm handover; existing role/state checks apply |
| Disputed transaction resolution | Configured resolver allowlist only; ordinary participants cannot resolve or cancel a dispute |

Blocking alone changes no reservation, transaction, pickup, or inventory state. Cancelling a pickup does not release reserved stock. Disputed inventory stays held until an authorized resolution; a completed handover cannot be reversed by cancellation. Blocking does not retract location information already received.

## Phase 4A verification

All API tests use disposable SQLite databases and authenticated test accounts. No production database was accessed.

| Check | Result |
|---|---|
| Complete backend suite | **PASS ? 97 tests**, including 9 new Phase 4A regressions |
| Two-account enquiry-to-handover API workflow | **PASS**; completed transactions return HTTP 200 for both previously failing GET endpoints and the remaining conversation refresh reads |
| Block bypass regressions | **PASS**; both blocking directions and both actors, direct offer/counter/accept/pickup/location/extension calls, message/attachment denial, protected retries, historical access, safe cancellation/revocation, closeout roles, and disputed inventory preservation |
| Android JVM tests | **PASS ? 39 tests in 6 suites**, freshly executed with `:app:testDebugUnitTest --rerun` |
| Android debug APK build | **PASS**, `:app:assembleDebug`; Gradle reused up-to-date Android outputs because this phase made no Android changes |
| Diff whitespace check | **PASS**, `git diff --check`; new source/report files separately checked for trailing whitespace |

Backend command from `backend`: `.venv\Scripts\python.exe -m unittest discover -s tests -v`. Final log: `build-isolated/phase4a-backend-tests-final.log`. Android used the existing Gradle cache, offline mode, one worker, and the existing isolated-output init script. APK: `build-isolated/docs/app/outputs/apk/debug/app-debug.apk`.

## Files changed in Phase 4A

- `backend/app/chat_authorization.py` ? new shared participant/block policy.
- `backend/app/routers/chat.py` ? delegates membership and bilateral contact enforcement to shared policy.
- `backend/app/routers/marketplace.py` ? shared membership checks and block enforcement for offers, counters, and acceptance.
- `backend/app/routers/pickups.py` ? shared membership checks and block enforcement for proposals, confirmations, private sharing, and extensions.
- `backend/app/routers/transactions.py` ? shared membership checks and documented safe closeout exceptions; existing transaction state/inventory safeguards retained.
- `backend/tests/test_phase4a.py` ? nine regression/workflow tests.
- `CHAT_AUDIT_REPORT.md` ? this update; original audit retained below as historical evidence.

No dependencies, messaging features, or local storage architecture were added in Phase 4A. The workspace already contained the earlier local chat implementation and its dependency changes when this request arrived; these were preserved. Consequently, this verification describes the current combined workspace, not a standalone checkout of the original audited revision. The existing schema/Android fulfilled-state fixes predate this phase.

Pre-existing modified tracked files: `app/build.gradle.kts`; `ChatCryptoManager.kt`, `ChatModels.kt`, `ChatRepository.kt` under `app/src/main/kotlin/com/nearnest/data/remote`; `app/src/main/kotlin/com/nearnest/ui/home/ChatScreen.kt`; `app/src/main/res/xml/backup_rules.xml`, `data_extraction_rules.xml`; `backend/app/config.py`, `database.py`, `main.py`, `models.py`, `push_notifications.py`, `routers/chat.py`, `schemas.py`; `backend/tests/test_chat.py`; root `build.gradle.kts`. Pre-existing untracked artifacts: this audit, `CHAT_LOCAL_FIRST_REPORT.md`, `app/src/androidTest/`, `app/src/main/kotlin/com/nearnest/data/remote/ChatLocalDatabase.kt`, and `backend/app/chat_retention.py`.

## Remaining limitations and readiness

The two original P0s no longer block the tested API workflow. A controlled prototype still needs assigned report/dispute operators; production release requires the unresolved operational work. No new device UI/accessibility, real FCM, PostgreSQL migration, multi-worker, or production load verification was performed in this phase. Existing device key recovery, transport/presence, background sync, attachment capacity, and reviewer workflow limitations remain. The prior local chat report's statement that the commerce block bypass remains open is superseded by this Phase 4A update.

**Awaiting approval before Phase 4B.** The original read-only audit below records findings at the earlier revision; its BROKEN/P0/readiness statements and test counts are historical and superseded by this update.

---

## Original audit ? historical snapshot

﻿# HereBuy Chat Module Audit Report

**Audit date:** 2026-12-17
**Scope:** Read-only review of Android and backend chat, marketplace negotiation, reservation, pickup, transaction, safety, privacy, and related tests. No application code or database schema was changed.

## 1. Executive summary

The project has a substantial marketplace chat implementation: authenticated product enquiries, signed end-to-end encrypted messages, encrypted images, offer negotiation, quantity holds, pickup scheduling, private location cards, mutually confirmed physical handover, purchase/sales history, and restart-safe expiry work. Backend API tests exercise most business transitions and concurrency controls. Android JVM tests and the debug build also pass.

The module is **not ready to call complete**. Two reproducible defects affect safety and completed transactions:

1. A participant who blocks the other account can still create marketplace offers through the authenticated API. New enquiries are rejected, but offers succeed with HTTP 201.
2. After a reservation is fulfilled, both `GET /marketplace-events` and `GET /reservations` return HTTP 500. Business logic stores `FULFILLED`, but the public response schema omits that state. Android fetches marketplace events before transaction cards, so this error prevents the normal post-event conversation refresh.

An isolated two-account API workflow reached transaction history and sold-out listing state, then reproduced both HTTP 500s. Conversation reporting exists only as a backend category endpoint; the app has no in-chat action, specific message/listing evidence flow, or review queue. Transaction issue reporting exists, but resolution is an API-only allowlisted operation and can leave inventory held until an operator resolves it.

### Feature status totals

| Status | Count |
|---|---:|
| VERIFIED | 20 |
| IMPLEMENTED BUT UNVERIFIED | 9 |
| PARTIALLY IMPLEMENTED | 5 |
| BROKEN | 2 |
| NOT IMPLEMENTED | 1 |
| NOT REQUIRED | 1 |
| **Total audited rows** | **38** |

“Verified” means the relevant backend/API or JVM behavior was exercised successfully. The Android UI was not run on a handset or emulator, so features requiring actual Android interaction remain unverified even where implementation is present.

## 2. Existing architecture

- **Android:** Kotlin, Ktor REST calls, Tink HPKE message encryption, Android Keystore local keys and token encryption, platform media/map/location/navigation intents, and Firebase Cloud Messaging integration. Chat UI and state use programmatically-created Android Views. There is no Jetpack Compose dependency or Chat ViewModel. `ChatScreen.kt` is a large stateful controller for polling, drafts, outbox, rendering, and marketplace actions.
- **Backend:** FastAPI routers and SQLAlchemy models with bearer JWT authentication. Chat messages and attachments are signed ciphertext envelopes. Offer, inventory, reservation, pickup, and transaction metadata is server-readable so the backend can validate state and stock.
- **Persistence/live updates:** SQL stores messages and lifecycle state. Android polls the inbox/conversation every 5 seconds while visible. Typing and online sessions are process-local; there is no WebSocket or shared presence store.
- **Notifications:** Data-only FCM payloads carry opaque IDs and generic text. Chat pushes target recipient devices. Actual Firebase delivery and Android notification taps were not exercised.
- **Migrations:** SQLAlchemy startup initialization applies custom additive chat, marketplace, pickup, and transaction migrations. Automated migration tests use isolated SQLite databases; PostgreSQL migration behavior was not exercised.

Key files: `app/src/main/kotlin/com/nearnest/ui/home/ChatScreen.kt`, `app/src/main/kotlin/com/nearnest/data/remote/ChatRepository.kt`, `app/src/main/kotlin/com/nearnest/data/remote/ChatCryptoManager.kt`, `backend/app/routers/chat.py`, `backend/app/routers/marketplace.py`, `backend/app/routers/pickups.py`, `backend/app/routers/transactions.py`, `backend/app/models.py`, `backend/app/schemas.py`, and `backend/app/database.py`.

## 3. Feature verification matrix

| # | Feature | Status | Evidence and result |
|---:|---|---|---|
| 1 | Product enquiry entry, own-listing rejection, duplicate prevention | **VERIFIED** | `backend/app/routers/chat.py:286-364`; `backend/tests/test_chat.py:353-402` cover seller/listing association, self-enquiry rejection, and one chat per pair/listing context. |
| 2 | Buyer/seller/listing association, including multiple products in a direct thread | **VERIFIED** | `chat.py:70-146, 286-364`; `test_chat.py:360-428`. Product enquiry history is retained when current context changes. |
| 3 | Signed encrypted message API, persistence, retrieval, cursors, participant authorization | **VERIFIED** | `chat.py:370-558`; `test_chat.py:141-233, 462-561`. Android Tink protocol tests for context binding and tampering passed. |
| 4 | Conversation order, unread counts, recipient delivery and read cursors | **VERIFIED** | `chat.py:70-146, 262-284, 769-831`; monotonic receipt/unread tests passed in `test_chat.py:234-268`. |
| 5 | Buying/Selling filters, enquiry cards, pinned product refresh | **IMPLEMENTED BUT UNVERIFIED** | `ChatScreen.kt:1257-1290, 1584-1706`; no Android UI run. |
| 6 | Live messaging, typing, online presence | **PARTIALLY IMPLEMENTED** | Visible chats poll every 5 seconds (`ChatScreen.kt:991-1003, 4049-4050`). Typing/presence use process-local TTLs (`backend/app/chat_live.py:8-93`), so workers disagree and restarts clear them. No WebSocket exists. |
| 7 | FCM chat alerts and deep links | **IMPLEMENTED BUT UNVERIFIED** | Recipient-only data push in `backend/app/push_notifications.py:70-105`; Android route in `HereBuyMessagingService.kt:78-116`, `MainActivity.kt:72-74, 504-510`. Push code is mock-tested; real delivery/taps were not tested. |
| 8 | Attachment authorization, ciphertext storage, limits and quota | **VERIFIED** | `backend/app/routers/chat.py:588-708`, `backend/app/models.py:171-193`; attachment authorization/signature/rate/quota tests passed in `test_chat.py:269-332`. Ciphertext is stored in SQL `Text` columns. |
| 9 | Gallery/camera multi-image selection, compression, progress, cancel/retry, viewer | **IMPLEMENTED BUT UNVERIFIED** | Source: `ChatScreen.kt:461-597, 682-715, 3520-3655, 2838-2945`. Gallery supports multiple images; no Android interaction was available. |
| 10 | Presence privacy and last-seen visibility | **VERIFIED** | Authenticated routes in `backend/app/routers/chat.py:717-748`; privacy/session/expiry tests passed in `test_chat.py:299-342`. Multi-worker limitation remains as in row 6. |
| 11 | Existing conversation search | **PARTIALLY IMPLEMENTED** | `ChatScreen.kt:1279-1290` searches names/listings and only the latest decrypted message preview, not all encrypted history. |
| 12 | Offline outbox, retry, drafts, dedupe, account isolation | **IMPLEMENTED BUT UNVERIFIED** | Encrypted save/restore in `ChatScreen.kt:719-808`; retry and pending IDs in `ChatScreen.kt:663-676, 3473-3661`; server idempotency test passed (`test_chat.py:209-221`). Android queue/draft UI was not device-tested. |
| 13 | Quick enquiry messages/product replies | **IMPLEMENTED BUT UNVERIFIED** | `ChatScreen.kt:1584-1705, 1805-1810`; no app runtime test. |
| 14 | Offers, counters, acceptance, rejection and cancellation | **VERIFIED** | `marketplace.py:281-407, 453-496`; corresponding offer transition tests in `test_marketplace.py`. |
| 15 | Reservation creation, competing buyers and inventory hold | **VERIFIED** | `transactions.py:52-92`; transaction tests cover offer acceptance/atomic reservation and concurrent inventory protection. |
| 16 | Pickup proposals, confirmation, rescheduling and cancellation | **VERIFIED** | `pickups.py:155-373`; lifecycle and participant checks covered in `test_pickups.py`. |
| 17 | Private seller location sharing, encrypted transport and revocation | **VERIFIED** | `pickups.py:375-543`; `ChatScreen.kt:1984-2070`. Exact point is delivered only to transaction participants; API behavior covered by tests. |
| 18 | Android location permissions, map, navigation handoff | **IMPLEMENTED BUT UNVERIFIED** | UI and intents exist in `ChatScreen.kt:1984-2070`; no device/emulator was available to exercise permission denial, map launch or external navigation. |
| 19 | Offer/reservation expiry and reminders | **VERIFIED** | Expiry logic in `transactions.py`; persisted expiry sweep from `main.py:32-64`; temporary-database tests passed. |
| 20 | Transaction creation, participant access, history and cancellation | **VERIFIED** | `transactions.py` and `test_transactions.py`; backend history workflow completed for both accounts. |
| 21 | Two-party handover and inventory deduction | **VERIFIED** | Transaction tests and isolated workflow confirmed both parties can confirm handover, resulting in a sold listing and buyer/seller history entries. |
| 22 | Transaction cards and payment/handover explanations in Android | **IMPLEMENTED BUT UNVERIFIED** | `TransactionUi.kt:73-85, 158`; source says handover confirmation is not payment verification. Android visual and interaction behavior was not run. |
| 23 | Sold-out listing synchronization | **VERIFIED** | Full API workflow reached `sold`; listings/history returned expected transaction state. Map refresh behavior is not device-verified. |
| 24 | Serialization of fulfilled reservation and marketplace events | **BROKEN** | Fulfillment sets `FULFILLED` (`transactions.py:52-68`), but response schema permits only `ACTIVE`, `CANCELLED`, `EXPIRED` (`schemas.py:353-370`). After handover, both `GET /api/v1/chat/conversations/{conversation_id}/marketplace-events` and `GET /api/v1/chat/conversations/{conversation_id}/reservations` returned HTTP 500. |
| 25 | Message/attachment and marketplace mutation throttles | **VERIFIED** | Message/attachment limits and quotas are tested. Offer/pickup routes have server-side request validation and limits; see `chat.py`, `marketplace.py`, `pickups.py`. |
| 26 | Blocking prevents new contact and every protected transaction action | **BROKEN** | `chat.py:155, 306, 432, 600` blocks enquiry/message/attachment. An isolated API probe found a blocked buyer receives 403 for a new enquiry but can still create an offer (201) in an existing conversation. `marketplace.py:46-51` and `pickups.py:46-52` check membership, not block state; related mutation routes omit the block check. |
| 27 | In-chat reporting and operator review | **PARTIALLY IMPLEMENTED** | `chat.py:846-852` accepts a conversation-level report and reason. No Android call site or in-chat UI found; no review queue or operator workflow was found. |
| 28 | Reporting a selected message, user or listing | **NOT IMPLEMENTED** | No selected-message/listing report flow or associated target context was found. The conversation-level endpoint does not provide this capability. |
| 29 | Transaction problem/dispute resolution | **PARTIALLY IMPLEMENTED** | `TransactionUi.kt:85+` provides issue reporting. Resolver access is controlled by configured user IDs in `transactions.py:113`; no in-app resolution workflow was found. An unresolved issue can leave inventory held. |
| 30 | Participant-only access and cross-account isolation | **VERIFIED** | Chat, transaction, pickup and attachment routes enforce authenticated participant access. Backend authorization tests passed; isolated two-account workflow confirmed private transaction data separation. |
| 31 | End-to-end message encryption and authenticity | **VERIFIED** | Android Tink HPKE uses X25519/HKDF-SHA256/AES-256-GCM with signing and conversation context binding. Android JVM protocol tests passed; backend rejects invalid signatures/context. |
| 32 | Android private-key storage, encrypted outbox and account switching | **IMPLEMENTED BUT UNVERIFIED** | `ChatCryptoManager.kt:27-167` wraps device keys with Android Keystore; encrypted outbox is in `ChatScreen.kt:719-808`; backup exclusion is configured. JVM tests cannot validate real device Keystore behavior or key loss on account changes. |
| 33 | Multi-device key sync, reinstall recovery and forward secrecy | **PARTIALLY IMPLEMENTED** | Keys are device-local; no recovery/sync or ratcheting forward secrecy. Reinstall can make older encrypted history unreadable. This is a prototype limitation. |
| 34 | Public listing, push and log location/content privacy | **VERIFIED** | `inventory.py:82+` returns an approximate public point; exact coordinates are seller-only via `listings.py:200-215` and private pickup payload. Push tests assert no message body or location. Reviewed routes use parameterized SQLAlchemy operations and logs omit submitted message/location values. Static scope review, not a penetration test. |
| 35 | Authentication configuration and request validation | **VERIFIED** | `config.py:16-37` requires configured signing material rather than a hard-coded JWT fallback; route schemas and participant checks are present. Scope was source review and automated suite, not external security testing. Local secret files were not inspected. |
| 36 | Additive schema migration and restart recovery | **VERIFIED** | Migration/expiry behavior tested against temporary SQLite databases, including idempotence/foreign keys and persisted expiration. PostgreSQL deployment and multi-worker production recovery were not exercised. |
| 37 | Visual polish, accessibility, navigation and keyboard behavior | **IMPLEMENTED BUT UNVERIFIED** | Source contains content descriptions and inset/keyboard handling (`HomeScreen.kt:403-477`); no device available for TalkBack, contrast, scrolling, keyboard or screen-size checks. Disabled voice/video controls and stale “NearNest” copy are noted below. |
| 38 | Voice/video calls, group chat, payments or live location tracking | **NOT REQUIRED** | These are outside the reviewed chat and local marketplace handover scope; do not expand into them before fixing release blockers. |

## 4. Phase-by-phase outcome

- **Phase 1 — Core messaging: PARTIALLY VERIFIED.** Product enquiries, ownership checks, duplicate prevention, conversation roles, message persistence/authentication, ordering, unread state and backend delivery/read receipts pass backend tests. REST polling is present but does not provide server-pushed live messaging. Buying/Selling filters, pinned-card refresh, gallery UI, FCM delivery/deep links and device visual flows are source-present but not device-verified. Search only covers metadata and the latest message preview.
- **Phase 2 — Messaging enhancements: PARTIALLY VERIFIED.** Encrypted image upload/access limits, message paging, receipts, presence privacy and server retry idempotency have automated coverage. Android supports multiple images, compression, progress, cancellation/retry, viewer, local encrypted outbox and drafts by source review; their interaction, account switching and recovery after process/network interruption were not exercised on-device. Typing/presence are process-local. Search does not cover all history.
- **Phase 3A — Negotiation and reservations: VERIFIED WITH A POST-FULFILLMENT DEFECT.** Quick product enquiries, offers/counters/withdrawal, quantity/price validation, offer/reservation expiry, reservation cancellation, stock snapshots, retries, oversell/concurrency guards and exactly-once inventory updates are tested in `test_marketplace.py` and `test_transactions.py`. Acceptance creates a reservation and history preserves the offer/product snapshot. Two endpoints fail to serialize the resulting `FULFILLED` state; see P0-1.
- **Phase 3B — Pickup and location sharing: BACKEND VERIFIED; DEVICE PATH UNVERIFIED.** Proposal, accept/reject, reschedule/withdraw/cancel, expiry integration, seller-approved reservation extension, encrypted seller location versions/revocation, public coordinate privacy and durable reminder claims have tests in `test_pickups.py` and `test_transactions.py`. Permission handling, manual/current location selection, map preview and external navigation were not exercised on an Android device.
- **Phase 3C — Transaction completion: BACKEND VERIFIED WITH A CHAT READ DEFECT.** Mutual collection/handover confirmation, cancellation, dispute inventory holds, history, sold-out discovery, restocking, notification payload privacy, and concurrent/idempotent stock deduction have automated coverage in `test_transactions.py`. Completion is physical handover, not payment verification. The isolated flow reached purchase/sales history and sold listing status, then exposed the fulfilled-state 500s. Marketplace map UI synchronization and notification delivery were not device-verified.
- **Essential safety: PARTIALLY IMPLEMENTED.** Block/unblock, participant authorization, encryption, rate limits and private location controls exist, but block enforcement is bypassable through existing commerce routes. Conversation-level report submission and transaction issue reporting exist without an in-app moderator review workflow; message/listing-targeted reports are missing.

## 5. Missing and broken functionality

- **P0 — Completed-state reads fail:** `ProductReservationPublic.status` omits `FULFILLED`. Both marketplace event and reservation list endpoints serialize a fulfilled reservation through this schema and return 500. Conversation refresh calls marketplace events before pickup and transaction refresh (`ChatScreen.kt:901-1018`). A completed exchange can therefore leave the chat view in an error state.
- **P0 — Block does not cover existing commerce:** the block check protects new enquiries and chat messages/attachments but not existing marketplace offer or pickup mutations. The two-party probe reproduced a successful offer after blocking. Decide how an already accepted transaction can be safely closed out, then apply one consistent server-side block policy to the remaining actions.
- **P1 — Reports are not actionable in product:** server supports a general conversation report, but no app UI/call site, evidence targeting a selected message/listing, or moderator queue was found.
- **P1 — Dispute resolution is not self-service:** issue reporting exists; resolution requires a separately configured resolver account and API call. A transaction and its inventory hold may remain unresolved without an operator process.
- **P2 — Search is shallow:** conversation search examines metadata and the latest message preview rather than the encrypted conversation history.
- **P2 — Presentation cleanup:** transaction copy includes “NearNest” branding in this HereBuy app. Chat shows unavailable voice/video actions as disabled buttons. These are polish issues, not required functionality.

## 6. Security and privacy review

- **Authentication and authorization:** routes use authenticated principals and participant checks. Automated access-control tests passed. Existing block state is not consistently enforced across the marketplace/pickup surface; see P0-2.
- **Message confidentiality and integrity:** client encrypts message envelopes with Tink HPKE (X25519, HKDF-SHA256, AES-256-GCM) and signs context-bound payloads. Android JVM and backend tests cover encryption/tampering/context behavior. This review did not attempt cryptographic protocol analysis.
- **Keys and recovery:** device private keys are wrapped by Android Keystore, and backup rules exclude the key store file. This behavior was source-reviewed but not exercised on a physical device. Keys are device-local; reinstall or device loss can strand old history. There is no multi-device sync or forward secrecy ratchet.
- **Location:** public listings return an approximate point; exact seller location is behind an authorized private endpoint and shared to transaction participants through encrypted pickup data. Revocation cannot retract a location already viewed or copied. Location permission and map behavior were not device-tested.
- **Push notifications:** payload tests cover recipient routing and avoid message body/location content. Actual FCM delivery, OS notification display, and notification-tap routing were not verified.
- **Uploads and storage:** attachments are ciphertext with authorization, item/message limits, rate limit and per-account quota. Encrypted blobs currently live in SQL `Text` columns; measure database growth before production scale.
- **Request handling/configuration:** reviewed routes use SQLAlchemy parameterized operations, request schemas and configured signing material. Source/log inspection found no message or location values logged in the reviewed paths. This was not an external penetration test, deployment-secret audit, or review of local secret files.

## 7. UI and interaction review

Static inspection found conventional Android Views and a large stateful chat screen (`ChatScreen.kt` is approximately 4,050 lines); no Compose dependency or ViewModel was found in the app module. Source builds the conversation header, pinned product preview, message bubbles, enquiry/offer/reservation/pickup/transaction cards, composer, attachment controls and loading/empty/error states. The host handles bottom navigation and window insets (`HomeScreen.kt:403-477`). The source uses HereBuy's white/green colors and provides content descriptions.

No handset/emulator was connected, so visual hierarchy, actual color contrast, TalkBack traversal, bottom-navigation placement, keyboard overlap, scrolling, permission prompts, attachment cancellation, map handoff and notification taps are **not runtime-verified**. Product details appear in both the pinned product context and timeline cards; check whether that repetition is useful in a live visual pass. Transaction copy includes stale “NearNest” branding, and unavailable voice/video actions appear as disabled controls. No visual redesign was made.

## 8. Verification performed

| Check | Result | Notes |
|---|---|---|
| Backend complete unittest suite | **PASS — 80 tests** | `backend\.venv\Scripts\python.exe -m unittest discover -s tests -v`; chat, marketplace, pickup and transaction tests use isolated/in-memory or temporary SQLite state. |
| Android JVM unit tests | **PASS — 39 tests, 6 suites** | Gradle `:app:testDebugUnitTest`; includes chat protocol tests. |
| Android debug build | **PASS** | Gradle `:app:assembleDebug`; produced `app/build/outputs/apk/debug/app-debug.apk` (62,136,051 bytes). Gradle emitted deprecation warnings. |
| Full workflow API probe | **PARTIAL — workflow reached handover/history, final reads failed** | Two-account workflow passed through handover/history; fulfilled-state marketplace-events and reservations reads returned HTTP 500. |
| Block bypass probe | **FAIL — defect reproduced** | After seller blocked buyer, a new enquiry returned 403, while an offer from that buyer in an existing conversation returned 201. Used disposable fixtures and a temporary database. |
| Android device/emulator, FCM, permission and accessibility run | **NOT RUN** | `adb devices -l` listed no devices; there is no `app/src/androidTest` directory. |
| Diff whitespace check | **PASS** | `git diff --check` reported no tracked-file whitespace errors; report lines were also checked for trailing whitespace. |

No application code, schema, dependency, or persistent application data was modified. The API probes used temporary test state; disposable probe scripts will be removed after final verification.
## 9. End-to-end workflow detail

The isolated API flow used two authenticated test accounts and a disposable SQLite database. Seller listing creation and buyer discovery through `GET /api/v1/listings/nearby` worked; the Android marketplace map was not exercised. The buyer opened an enquiry and exchanged a signed encrypted message. Buyer offer, seller acceptance and reservation were accepted. Buyer/seller pickup proposal and confirmation succeeded; seller shared the private encrypted location. Both parties confirmed handover. Buyer purchase history and seller sales history showed the completed transaction and the listing was `sold`. The subsequent `GET /api/v1/chat/conversations/{conversation_id}/marketplace-events` and `GET /api/v1/chat/conversations/{conversation_id}/reservations` calls each failed with HTTP 500 on the fulfilled state. External navigation and map preview were not exercised. The workflow therefore passed through handover/history and then failed on post-handover conversation reads.

Separate automated backend tests cover offer withdrawal, cancellation/expiration, insufficient stock, authorization, concurrent reservation and transaction updates, idempotent retries, reservation extensions and restart recovery. Android network interruption and offline UI behavior were not verified on a handset/emulator. The full API workflow and block probe used only disposable test accounts and a temporary database; no production service or persistent user database was used.

Block test used a separate disposable fixture: seller block call returned 200, buyer's new enquiry returned 403, but the buyer's `POST /api/v1/chat/conversations/{conversation_id}/offers` on an existing conversation returned 201.
## 10. Known limitations and scope boundaries

- This audit verifies backend behavior and Android JVM/build artifacts. It cannot assert real-device layout, Android Keystore, permissions, FCM, external maps or accessibility behavior.
- Live chat is REST polling; presence and typing are process-local and will not coordinate across workers or survive restarts. No WebSocket transport exists.
- Device-local encryption keys lack multi-device/reinstall recovery and forward secrecy. Preserve this as an explicit prototype limitation or design recovery/ratchet support before presenting chat as production-grade.
- Ciphertext attachments are held in SQL text fields with current size/quota limits. Validate database capacity, backups and retention under expected volume.
- SQLite migrations and expiry were exercised; PostgreSQL, production deployment configuration, multiple workers and operational monitoring were not.
- In-chat content/user/listing reports and moderator handling are incomplete. Transaction issues need a staffed, documented resolver path.
- Payment processing, voice/video calls, group chats and live location tracking were not found and are out of scope for the audited flow.

## 11. Prioritized findings and actions

### P0-1 — Fulfilled reservations make chat refresh endpoints return HTTP 500

- **Status/evidence:** Reproduced in the full workflow. `transactions.py:52-68` writes `FULFILLED`; `schemas.py:353-370` omits it from `ProductReservationPublic.status`. Both marketplace-events and reservations GET returned 500 after fulfillment. `ChatScreen.kt:901-1018` fetches events before other transaction state.
- **Impact:** A completed transaction breaks conversation refresh and hides normal post-handover state.
- **Recommended fix:** Include `FULFILLED` in the public status model (and client mapping if applicable). Add regression coverage for both endpoints after handover and ensure the Android refresh continues through the fulfilled event.
- **Effort/dependencies:** **S — a few hours.** No product decision needed.

### P0-2 — Block state is bypassed by existing marketplace/pickup operations

- **Status/evidence:** Reproduced: blocked buyer's new enquiry is 403, existing conversation offer is 201. `marketplace.py:46-51` and `pickups.py:46-52` validate membership without block state; mutation routes do not consistently call chat block checks.
- **Impact:** An authenticated participant can call `POST /api/v1/chat/conversations/{conversation_id}/offers` and related pickup mutation routes after the other party blocks them, defeating a core safety control.
- **Recommended fix:** Centralize a server-side participant/block policy and apply it to every offer, counter, acceptance/rejection, reservation and pickup mutation, including alternate route paths. Explicitly define safe handling for a transaction already accepted when one party blocks the other (for example, permit only cancellation or carefully chosen closeout actions). Add API tests for both block directions and each mutation class.
- **Effort/dependencies:** **M — about one day.** Requires a clear product decision for in-flight reservations and pickup closeout.

### P1-1 — No user-facing report submission and review workflow

- **Status/evidence:** Conversation-level API only (`chat.py:846-852`); no Android call site or moderation/review queue found. No selected message/listing evidence flow.
- **Impact:** Users cannot readily report an abusive message/listing from the chat; submitted conversation reports lack a visible operational destination.
- **Recommended fix:** Add a report action from conversation and message/listing context, preserve only necessary evidence and context, and provide an authenticated reviewer queue with status/audit trail and retention rules.
- **Effort/dependencies:** **M — 2–4 days for a first usable flow.** Decide report categories, evidence retention and who operates review.

### P1-2 — Transaction issue resolution depends on an API-only resolver

- **Status/evidence:** Issue report is visible in `TransactionUi.kt`; resolver authorization depends on configured IDs (`transactions.py:113`). No in-app resolver workflow was found.
- **Impact:** Reported disputes can remain pending and stock reserved indefinitely without an operator response.
- **Recommended fix:** Define issue states, owner/SLA and allowed resolution outcomes; expose a restricted operator queue/action and release or continue inventory holds according to an explicit policy. Emit audit events for resolution.
- **Effort/dependencies:** **S–M — 1–2 days for a basic operational path.** Requires assigned resolver and inventory-hold policy.

### P2-1 — Search does not cover conversation history

- **Status/evidence:** `ChatScreen.kt:1279-1290` searches participant/listing metadata and the latest decrypted preview only.
- **Impact:** Users cannot find older message details from the conversation list.
- **Recommended fix:** Add an explicitly scoped in-thread search over messages available on-device, or clearly label the current list search as people/listings search. Avoid uploading plaintext search terms or content.
- **Effort/dependencies:** **M — 1–3 days**, depending on paging and local-cache strategy.

### P2-2 — Brand/control polish and device verification

- **Status/evidence:** “NearNest” appears in transaction copy; voice/video actions are visible but disabled as unavailable. Runtime Android verification was not possible.
- **Impact:** Stale branding and inert controls can reduce trust and imply capabilities that do not exist.
- **Recommended fix:** Replace stale copy with HereBuy, remove or clearly explain unavailable controls, and do a screen-by-screen device pass for layout, keyboard, accessibility, location permission, attachment and notification paths.
- **Effort/dependencies:** **S–M — half to two days**, plus an Android device/emulator.

### P3-1 — Device loss and multi-device encrypted history

- **Status/evidence:** Private keys are local to one device; no sync/recovery or forward secrecy ratchet was found.
- **Impact:** Reinstall/device loss can make existing encrypted history unreadable; a long-lived key has a larger compromise window.
- **Recommended fix:** Decide whether history recovery and multi-device use are product requirements, then design an end-to-end encrypted key recovery and ratcheting protocol with threat-model review before implementation.
- **Effort/dependencies:** **L — protocol/product design first.** Requires security review and recovery policy.

## 12. Recommended next sequence

1. Fix fulfilled-state serialization and add regression coverage for both affected GET endpoints; verify the chat refresh path after handover.
2. Define and enforce block behavior on every existing-conversation marketplace and pickup mutation, including a safe policy for transactions already in flight.
3. Provide a minimal working report review path and an assigned resolver workflow for transaction issues.
4. Clean up stale branding and disabled call controls; run the listed Android UI/accessibility checks on a device or emulator.
5. Reassess operational deployment concerns (multi-worker presence, database-backed attachment capacity, production database migrations/expiry, monitoring) against expected usage.
6. Expand encrypted-history recovery or transport only after product requirements justify the protocol work.

Keep chat scope focused on messaging and safe local exchange through nearby listings. Once the two P0s and minimum safety operations are resolved, prioritize the marketplace map/discovery, listing quality and seller management, and defer voice/video, group chat and payment expansion.

## 13. Final readiness decision

**NOT READY — CRITICAL ISSUES FOUND.** The primary enquiry-to-handover transitions work through both histories in the API workflow, but the two post-fulfillment conversation reads fail. The backend suite, Android JVM tests and debug build pass. Release readiness is blocked by (1) completed reservations causing two conversation-related GET endpoints to return 500, and (2) block enforcement being bypassable through existing marketplace operations. Report and dispute workflows also need an operational owner before broad marketplace use.

**Prototype readiness:** Not ready as currently audited. After both P0 defects are fixed and basic report/dispute ownership is in place, the existing feature set is sufficient to stop expanding chat and refocus on the marketplace map/discovery, listings and seller management. **Production readiness:** Not established; device behavior, real FCM, PostgreSQL/multi-worker deployment, operational monitoring and encrypted-history recovery need decisions or verification before a production claim.

This report is an audit artifact only. The recommended application fixes are not applied here.