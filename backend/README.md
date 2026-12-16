# HereBuy API

See the repository [workbook](../workbook.md) for a file-by-file guide to the app and backend.

FastAPI backend for the Android marketplace prototype. It provides email-verified signup, phone-or-email/password login for supported accounts, profile lookup, listing CRUD, and viewport-based map discovery. Listing coordinates are seller-selected pickup pins, not live user locations.

## Run locally on Windows

From this directory, run `.\start-local.ps1`. The script creates a virtual environment, creates a local-only JWT secret in `.env`, installs dependencies, and starts the API on `http://127.0.0.1:8001`.

- Interactive API docs: `http://127.0.0.1:8001/docs`
- Health check: `http://127.0.0.1:8001/api/v1/health`
- SQLite database: `backend/data/herebuy.db`

This workstation's `FestieNgrok` Windows service forwards the reserved HTTPS domain to `127.0.0.1:8001` and starts automatically. The Android build uses that HTTPS domain in `local.properties`; don't launch a second agent for the same ngrok domain.

## Keep the backend running on Windows

The `HereBuy FastAPI Backend` Task Scheduler task starts the backend at Windows boot under the built-in `SYSTEM` account. A supervisor restarts Uvicorn if it exits. To register or refresh the task from an elevated PowerShell window, run `.\install-startup-task.ps1`. API requests and backend process output are appended to the single file `backend\logs\api.log`; the supervisor clears that same file if it grows beyond 10 MB rather than creating rotated logs. The API listens on `127.0.0.1:8001` for local development and ngrok forwarding. The existing `FestieNgrok` Windows service is also configured to start at boot and forwards the app's public HTTPS URL to this port.

Check the task with `Get-ScheduledTask -TaskName 'HereBuy FastAPI Backend'`. Use `Start-ScheduledTask` or `Stop-ScheduledTask` with that task name to control it.

## API routes

- `POST /api/v1/auth/signup` (starts email verification; does not issue a token)
- `POST /api/v1/auth/signup/verify` (creates the account and issues a token after a valid code)
- `POST /api/v1/auth/signup/resend`
- `POST /api/v1/auth/login`
- `GET /api/v1/auth/me` (bearer token)
- `GET /api/v1/listings/nearby?latitude=...&longitude=...&radius_meters=...`
- `GET /api/v1/listings/viewport?west=...&south=...&east=...&north=...&center_latitude=...&center_longitude=...`
- `GET /api/v1/listings/{id}`
- `POST /api/v1/listings` (bearer token)
- `PATCH /api/v1/listings/{id}` (seller only)
- `DELETE /api/v1/listings/{id}` (seller only)
- `POST /api/v1/chat/keys/me` (register a client-generated public-key version)
- `GET /api/v1/chat/keys/me` and `GET /api/v1/chat/keys/{user_id}` (public keys only)
- `GET /api/v1/chat/conversations` and `POST /api/v1/chat/conversations`
- `GET /api/v1/chat/conversations/{id}` (participants only)
- `GET /api/v1/chat/conversations/{id}/messages` (optional `after` or `before` message-ID cursor, up to 100 messages)
- `POST /api/v1/chat/conversations/{id}/messages` (signed ciphertext envelopes only)
- `POST /api/v1/chat/conversations/{id}/attachments` (signed encrypted image envelopes)
- `GET /api/v1/chat/conversations/{id}/attachments/{attachment_id}` and `DELETE` at the same path (participants only; sender may cancel an unsent upload)
- `PUT /api/v1/chat/presence/session` and `PUT /api/v1/chat/presence/privacy`
- `PUT /api/v1/chat/conversations/{id}/typing` (short-lived typing signal)
- `POST /api/v1/chat/conversations/{id}/messages/{message_id}/delivered` (recipient acknowledgement)
- `POST /api/v1/chat/conversations/{id}/read` (monotonic read cursor)
- `POST /api/v1/chat/conversations/{id}/block` (block or unblock the other account)
- `POST /api/v1/chat/conversations/{id}/report` (report category only; no decrypted message content)
- `GET /api/v1/chat/conversations/{id}/marketplace-events` (authoritative offer and reservation timeline)
- `GET /api/v1/chat/conversations/{id}/offers/{offer_id}` and `POST .../offers`
- `POST .../offers/{offer_id}/counter`, `/accept`, `/decline`, and `/withdraw`
- `GET .../reservations`, `GET .../reservations/{reservation_id}`, and `POST .../reservations/{reservation_id}/cancel`

Signup collects a username, email, and password. The API stores passwords using Argon2id and stores only a keyed HMAC hash of each six-digit email code. Codes expire after five minutes, allow five guesses, and can only be used once; resends are cooldown-limited and capped at three. Repeated signup requests reuse the active challenge. The API sends codes through the configured SMTP account and fails closed if SMTP is unavailable. The account and bearer JWT are created only after successful code verification. Login accepts either the email or an existing E.164 phone number with the password. Authenticated routes require a signed bearer JWT.

The Android map uses the viewport endpoint: it returns all available listings inside the visible bounds, without a fixed search radius or result-count cap. The client waits for the camera to settle, cancels superseded requests, and requests new bounds as the user pans or zooms. The `nearby` endpoint remains available for radius-based clients. The local database is SQLite; the viewport query uses an expanded SQL bounding box for approximate marker bounds and is intended for prototype data volumes. Use PostgreSQL with PostGIS before scaling geospatial search.

Chat uses authenticated REST requests and polls every five seconds while the inbox or a conversation is open. Typing and presence are transient process-memory state: typing expires after seven seconds, presence sessions after 75 seconds, and up to eight sessions are tracked per account. Android heartbeats presence while foregrounded and updates delivery/read cursors only after the recipient fetches or views messages. These cursors are stored in the database and returned to all sessions. The current in-memory presence implementation requires one backend process; a multi-worker deployment needs shared ephemeral state before it can provide consistent cross-worker presence. WebSockets are not enabled. Firebase Cloud Messaging sends data-only message alerts when configured; opening a notification navigates to its conversation. The app suppresses the local alert while that same conversation is visible. Notification text is private by default, with an opt-in per-device setting for the sender and listing name.

Start a chat by opening a listing on the map and tapping **Enquire**. Conversation creation requires `recipient_id` and `listing_id`; the authenticated requester is stored as buyer and the listing owner as seller. The requester cannot enquire about their own listing. Repeated creation returns the same enquiry for that buyer, seller, and listing. Deleting a listing clears its optional reference but preserves the buyer/seller roles and encrypted history. Conversation metadata never contains listing coordinates. Blocking either participant prevents messages in both directions until the blocking user unblocks them. The API limits each account to 30 new messages per minute; exact retries of an already stored message remain idempotent.

## Phase 3A offers and reservations

Listing inventory is stored as total quantity, active reserved quantity, and a unit. Public availability is derived once as `max(total - reserved, 0)`; accepting an offer uses a conditional SQL update to reserve stock inside the same transaction that accepts the offer and creates its reservation. Partial unique indexes enforce one pending offer and one active reservation per conversation. A reservation is a temporary hold, not a sale: cancellation or expiry releases the held quantity, and the accepted offer remains accepted as historical negotiation state.

Offer and reservation metadata is structured, authenticated, and accessible to the backend so it can validate participants, quantity, price, state, inventory, rate limits, and idempotency. It includes listing and user IDs, quantity and unit, integer minor-unit prices and currency, status, and timestamps. It contains no seller coordinates. Offer prices and reservation agreements are immutable snapshots when the listing price changes. Optional offer notes are submitted separately as regular signed end-to-end encrypted chat messages; the API stores only their ciphertext. Marketplace changes create one stable conversation timeline entry per offer or reservation, and clients poll authoritative state after reconnecting. Data-only pushes contain opaque conversation/entity IDs and no note, price, location, or message content.

Pending offers expire after 24 hours. Active reservations use `RESERVATION_DURATION_HOURS` (default 24, accepted range 1–168). Startup runs a persisted expiry sweep and a background sweep repeats every 30 seconds; marketplace reads and actions also expire due state before proceeding. This recovers holds after a backend restart without an in-memory timer. Business actions require a network connection and use stable UUID idempotency keys. Pickup scheduling, payments, sale completion, and permanent stock deduction are outside Phase 3A.

The startup migration adds integer minor-unit price and quantity fields to existing listings, backfills legacy prices, initializes old stock to one piece, and adds the conversation serialization version. It does not recreate the database or remove existing listing/chat rows. SQLAlchemy startup initialization creates the offer, event, and reservation tables and their authorization, state, and uniqueness constraints.

## End-to-end encrypted chat

The Android client encrypts each text message with Tink HPKE using X25519, HKDF-SHA-256, and AES-256-GCM. It creates a separate envelope for each participant so the sender and recipient can read the history. Images are resized and recompressed to JPEG on-device, encrypted into participant-specific envelopes, and signed with their conversation, message, key-version, MIME, size, and ciphertext hashes. The API verifies signatures and stores ciphertext, signatures, key versions, participant IDs, timestamps, and optional listing context; it has no plaintext message or image field and never receives private keys. The client verifies signatures before showing message text or images. Users can compare a shared safety number through another trusted channel; the client pins the first number locally, blocks sending after a key change, and hides new incoming messages until the changed number is accepted.

Encrypted image ciphertext is stored in the existing SQL database in `chat_attachments`; no separate object-storage service exists in this project. The API restricts declared image types to JPEG, PNG, and WebP, validates signed plaintext-size metadata up to 2 MiB per image, caps each message at six images, limits uploads to 12 per account per minute, and enforces a 100 MiB per-account quota. Because the server only sees ciphertext, it cannot inspect the actual decoded image format; the app decodes and normalizes selected images before encryption. Attachment download returns only the requesting participant's envelope and requires conversation membership.

The API validates the single-key, public-only Tink HPKE bundle emitted by the app, rejects malformed keys and low-order X25519 points, and rejects extra request fields such as plaintext or private keys. Public-key versions are immutable and sequential. New messages must address the current sender and recipient key versions; identical retries of an already stored message remain idempotent. Android pins the exact accepted public-key bundle per account, peer, and key version, verifies conversation/participant IDs and ECDSA signatures, and binds the HPKE context to the conversation and message IDs. Unrecognized historical signing keys stay hidden. HPKE provides confidentiality; the separate signature authenticates the sender ([Tink documentation](https://developers.google.com/tink/exchange-data)).

HPKE uses static device-local keys rather than a ratcheting messaging protocol, so this implementation does not provide forward secrecy: later compromise of a recipient's private key could expose older ciphertexts addressed to it. Private keys and the encrypted outbox are stored on-device, wrapped with Android Keystore protection, and excluded from Android backup. Reinstalling or clearing app storage can make earlier messages undecryptable on that device. Presence and receipt state can span multiple active account sessions, but synchronized chat keys/history recovery for a second device and a Signal-protocol ratchet are not implemented. Compare safety numbers on first contact to detect a server-side key substitution.

Only the latest registered device identity can send new messages. Activating chat on a fresh installation publishes a new key version and requires the peer to accept the changed safety number. The server still sees conversation membership, listing context, message sizes, timestamps, read state, blocks, and report categories. Use HTTPS outside local development.

Chat tables are created with the existing SQLAlchemy startup initialization, including `chat_attachments` and `chat_delivery_states`. An idempotent startup migration adds buyer/seller role columns, user presence privacy/last-seen fields, message attachment and receipt fields, and the per-device notification preview preference to existing databases; it backfills roles when the listing is still present and creates lookup indexes. SQLite foreign keys are enabled so deleting listings sets their references to null while preserving chat history. No separate chat database server is required.

Marketplace tests also cover offer state transitions, immutable price snapshots, reservation cancellation and expiry, startup-sweep recovery, idempotent legacy migration, listing/chat stock synchronization, and a two-buyer oversell race. They use isolated test databases.

`RESERVATION_DURATION_HOURS` is optional in `backend/.env`; it defaults to 24 and is clamped to a range of 1–168 hours.

## Chat verification

From `backend/`, run `.\.venv\Scripts\python.exe -m unittest discover -s tests -v`. Tests create an isolated in-memory database and cover authentication, participant access, public-key validation, signature tampering, immutable key versions, stale-key rejection, idempotency, listing deletion, monotonic delivery/read cursors, attachment authorization/signature binding/rate limits, presence privacy and expiry, transient typing, blocking, reporting, and timestamp-tied pagination. They never use the local marketplace database.

From the repository root, run `.\gradlew.bat :app:testDebugUnitTest :app:assembleDebug`. The JVM tests exercise the production HPKE helpers with real Tink keys, test ciphertext tampering and context replay, confirm both participants can decrypt while outsiders cannot, verify every signed routing field, compare safety numbers, and check the actual Tink public serialization against the backend's v1 format.


`GET /api/v1/listings/alerts` returns newly created, available listings from other sellers inside the supplied radius. It accepts `latitude`, `longitude`, `radius_meters`, and an optional `since` cursor; the first request without a cursor establishes the baseline and returns no old listings. `PUT /api/v1/notifications/device` stores a signed-in device's FCM token, location, alert radius, and private-by-default chat-preview preference. Listing creation and new chat messages send data-only high-priority FCM pushes. Chat pushes go only to the recipient's devices and never include message content. Configure `FIREBASE_CREDENTIALS_PATH` in ignored `.env` with a Firebase Admin service-account JSON path; without it, the API skips push sends while polling continues.

## Phase 3B pickup scheduling and private locations

Phase 3B adds four additive tables through `migrate_pickup_schema()` and `Base.metadata.create_all`: `pickup_appointments`, `reservation_extension_requests`, `shared_pickup_locations`, and `pickup_reminders`. Existing reservation rows and inventory are preserved. Startup and the existing 30-second marketplace worker recover expired reservations and due reminders after restart.

Authenticated conversation APIs are mounted under `/api/v1/chat/conversations/{conversation_id}`:

- `GET /pickups`; `POST /reservations/{reservation_id}/pickups`.
- `POST /pickups/{pickup_id}/confirm`, `/decline`, `/withdraw`, and `/cancel`.
- `GET /reservations/{reservation_id}/extensions`; `POST /reservations/{reservation_id}/extensions`; `POST /extensions/{extension_id}/approve` or `/decline`.
- `GET /pickup-locations`; `POST /reservations/{reservation_id}/pickup-locations`; `POST /pickup-locations/{location_id}/revoke`.
- Sellers alone may call `GET /api/v1/listings/{listing_id}/private-pickup-point` for their saved point.

Pickup rows use `PENDING`, `CONFIRMED`, `DECLINED`, `SUPERSEDED`, `WITHDRAWN`, `CANCELLED`, and `EXPIRED`. The database enforces one pending proposal per reservation. The proposal recipient alone can confirm or decline; creators may withdraw pending proposals; either participant may cancel a confirmed appointment. A reschedule is a separate pending row linked to the appointment it replaces. That confirmed appointment remains valid until the new proposal is confirmed, when one transaction marks it `SUPERSEDED`. Reservation cancellation or expiration invalidates appointment, extension, and active location state. A passed appointment time never completes a transaction.

Pickup instructions and location objects use the existing chat client's signed, two-recipient E2EE envelope and message context. Location coordinates, title, address, and instructions are serialized and encrypted on Android before the request. The API verifies the current sender/recipient key versions and signature, then stores only ciphertext, signature, key versions, IDs, timestamps, source, and lifecycle status. The backend never writes a plaintext pickup address or coordinate. New location shares increment a conversation version and hide the superseded ciphertext from subsequent API reads. Seller revocation marks the current location revoked and clears server-held ciphertext; it cannot erase a location that the buyer has already viewed, saved, or copied.

Public listing/map responses now omit `pickup_area` and return a repeatable displaced map point (up to about 400 metres per axis); returned distances are rounded to 500-metre increments. Viewport inclusion uses those approximate points. The saved exact point and pickup area are returned only to the listing owner. Search still uses server-side listing coordinates for coarse radius eligibility. Pickup coordinates are absent from push data and logs; push bodies are generic and only identify the conversation and event.

Pickup timestamps are stored as UTC. An appointment is accepted only when its time is in the future and no later than its active reservation expiry. Buyers can request a reservation extension; only the seller can approve it. `MAX_RESERVATION_EXTENSION_HOURS` defaults to `72` and caps the total extension after the original reservation duration. Extensions do not chain beyond that cap. The existing worker persists one-hour and fifteen-minute reminder markers for confirmed appointments, skips offsets already in the past at confirmation, and claims each marker before generic FCM delivery to prevent duplicate sends after restart. Push payloads contain no date, address, or coordinates.

Android uses native date/time dialogs, a bottom-anchored scheduling sheet, the existing draggable MapLibre picker, a foreground-only one-shot current-location action, a private confirmation step, lazy local map previews, and a full-screen local map for tapped location cards. Directions use an external Android intent only after **Get directions** is tapped, with a generic geo intent and copy-coordinates fallback. No paid static maps, routing APIs, background permission, or live tracking are used.

Backend coverage includes authenticated E2EE envelopes, past/expired times, recipient-only transitions, concurrent confirmations, rescheduling, extension approval, location privacy/version/revocation, reservation invalidation, additive migration, and restart-safe reminder claims. Run `..\\backend\\.venv\\Scripts\\python.exe -m unittest discover -s tests` from `backend/` for the complete backend suite.
