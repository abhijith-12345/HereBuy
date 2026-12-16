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
- `POST /api/v1/chat/users/lookup` (exact HereBuy username lookup)
- `GET /api/v1/chat/conversations` and `POST /api/v1/chat/conversations`
- `GET /api/v1/chat/conversations/{id}/messages` (optional `after` message-ID cursor)
- `POST /api/v1/chat/conversations/{id}/messages` (signed ciphertext envelopes only)

Signup collects a username, email, and password. The API stores passwords using Argon2id and stores only a keyed HMAC hash of each six-digit email code. Codes expire after five minutes, allow five guesses, and can only be used once; resends are cooldown-limited and capped at three. Repeated signup requests reuse the active challenge. The API sends codes through the configured SMTP account and fails closed if SMTP is unavailable. The account and bearer JWT are created only after successful code verification. Login accepts either the email or an existing E.164 phone number with the password. Authenticated routes require a signed bearer JWT.

The Android map uses the viewport endpoint: it returns all available listings inside the visible bounds, without a fixed search radius or result-count cap. The client waits for the camera to settle, cancels superseded requests, and requests new bounds as the user pans or zooms. The `nearby` endpoint remains available for radius-based clients. The local database is SQLite; the viewport query filters coordinates in SQL and is intended for prototype data volumes. Use PostgreSQL with PostGIS before scaling geospatial search.

Chat uses authenticated REST requests and polls every five seconds while a conversation is open. WebSockets and chat push notifications are not enabled yet.

## End-to-end encrypted chat

The Android client encrypts each text message with Tink HPKE using X25519, HKDF-SHA-256, and AES-256-GCM. It creates a separate envelope for each participant so both devices can read the history. The sender signs the envelopes with an ECDSA P-256/SHA-256 key. The API verifies that signature and stores the ciphertext, signature, key versions, participant IDs, timestamps, and optional listing context; it has no plaintext message field and never receives private keys. The client verifies signatures before showing message text. Users can compare a shared safety number through another trusted channel; the client pins the first number locally, blocks sending after a key change, and hides new incoming messages until the changed number is accepted.

HPKE uses a static account key rather than a ratcheting messaging protocol, so this initial implementation does not provide forward secrecy: later compromise of a recipient's private key could expose older ciphertexts addressed to it. Private keys are stored on one Android device, wrapped with an Android Keystore key, and excluded from Android backup. Reinstalling or clearing app storage can make earlier messages undecryptable on that device; multi-device sync, encrypted key recovery, attachments, and a Signal-protocol ratchet are not implemented. Compare safety numbers on first contact to detect a server-side key substitution.


`GET /api/v1/listings/alerts` returns newly created, available listings from other sellers inside the supplied radius. It accepts `latitude`, `longitude`, `radius_meters`, and an optional `since` cursor; the first request without a cursor establishes the baseline and returns no old listings. `PUT /api/v1/notifications/device` stores a signed-in device's FCM token, location, and alert radius. Listing creation sends data-only high-priority FCM pushes to registered devices that match the radius. Configure `FIREBASE_CREDENTIALS_PATH` in ignored `.env` with a Firebase Admin service-account JSON path; without it, the API skips push sends while normal listing creation and in-app polling continue.
