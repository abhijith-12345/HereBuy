# Phase 3C implementation report

Implemented on 17 December 2026. The local API has been restarted with the migration applied, and the debug APK has been installed on the connected Android phone. Changes have not been committed or pushed.

## Features and prerequisites

The existing signed, end-to-end encrypted chat, shared user conversations, accepted offers, exact decimal reservations, pickup proposals, encrypted locations, Firebase notification integration, and foreground refresh loops were present and reused. No prerequisite blocked implementation.

Accepting an offer now creates exactly one transaction for its reservation. Transaction amounts, quantity, unit, buyer, seller, and offer come from the reservation. Product title, description, photos, and original listing reference are retained as a snapshot. Ordinary messaging remains available after completion.

Chat has compact transaction cards with independent buyer/seller physical handover confirmations, cancellation, issue reporting, confirmation timestamps, completion reference, and transaction details. Confirmation dialogs show the product, quantity, amount, and physical handover explanation. Completion does not require a pickup appointment.

Profile includes Purchases and Sales, status filters, paginated history, transaction details, an audit timeline, authorized pickup schedule summaries, and Open Conversation. Seller listings show available, reserved, and sold stock and include Restock.

## State transitions

| Operation | Transaction | Reservation | Inventory |
| --- | --- | --- | --- |
| Accept offer | ACTIVE | ACTIVE | Increase reserved stock through the existing acceptance operation |
| First physical confirmation | AWAITING_CONFIRMATION | ACTIVE | Keep the hold |
| Second independent confirmation | COMPLETED | FULFILLED | Decrease unsold and reserved stock; increase sold stock |
| Eligible cancellation | CANCELLED | CANCELLED | Release reserved stock |
| Unconfirmed reservation expires | EXPIRED | EXPIRED | Release reserved stock |
| Participant reports an issue before completion | DISPUTED | ACTIVE | Protect reserved stock |
| One-sided handover exceeds review timeout | DISPUTED | ACTIVE | Protect reserved stock |
| Authorized resolver completes dispute | COMPLETED | FULFILLED | Deduct stock once |
| Authorized resolver cancels dispute | CANCELLED | CANCELLED | Release stock once |

Completed transactions can receive issue reports, but their completion status and sold inventory remain final. Authorized staff can close those reports without reversing stock. Offers remain accepted as historical negotiation records. A confirmed pickup or elapsed pickup time never completes a transaction.

## Inventory consistency

`inventory_quantity` means unsold inventory. `reserved_quantity` is the active hold counter; it includes disputed holds. Available stock is unsold minus reserved. `sold_quantity` records fulfilled quantities. For 10 kg unsold and a 2 kg reservation, completion produces 8 kg unsold, 0 kg reserved, 8 kg available, and 2 kg sold.

Transaction actions acquire a database write/row lock before reading mutable transaction state. Inventory changes use conditional SQL updates requiring sufficient unsold and reserved stock. Fulfillment, confirmations, inventory changes, pickup invalidation, and audit writes commit together. Repeated confirmations return authoritative state without another deduction.

Listing edits use an inventory version comparison to reject stale concurrent writes. Restock uses an atomic stock increment plus a unique, durable idempotency record. Units cannot change after recorded sales. Historical listings are retained when removed, and transactions retain their snapshots.

Public availability includes available, partially reserved, fully reserved, sold out, and inactive, alongside compatible existing `status` values. Zero-stock listings leave nearby and viewport discovery. Other products belonging to the same seller remain discoverable. Adding stock reactivates an existing listing.

## Database migration

New tables:

- `purchase_transactions`: unique reservation reference, product snapshot, state, confirmation timestamps, completion timestamp, cancellation reason.
- `transaction_audits`: authenticated action history and unique transaction/actor/idempotency keys.
- `transaction_issues`: category, reporter, timestamps, optional signed encrypted description; one unresolved issue per transaction.
- `inventory_restocks`: seller/listing/quantity audit with unique seller/idempotency keys.

`listings.sold_quantity` is added with a zero default. The reservation CHECK constraint gains `FULFILLED`; purchase/sales history lookup indexes are added. Existing reservations are backfilled into transactions without changing their inventory counters.

SQLite requires a transactional reservation table copy to extend its CHECK constraint. Existing rows, foreign keys, and explicit indexes are preserved and checked. PostgreSQL uses ALTER TABLE. The migration is repeatable and never deletes or recreates the database.

Before deployment, a SQLite backup was made at `backend/data/before-phase3c-20261217-010040.db`. Applying the migration twice to a separate backup copy preserved row counts in all 21 pre-existing tables and passed `PRAGMA foreign_key_check`. The running database also passed its foreign-key check after migration.

## API changes

All paths below are relative to `/api/v1`; authenticated sessions are required.

| Method | Path | Purpose |
| --- | --- | --- |
| GET | `/transactions?role=purchases\|sales&status=...&offset=0&limit=30` | Paginated participant history |
| GET | `/transactions/{id}` | Participant transaction details and audit history |
| GET | `/chat/conversations/{id}/transactions` | Transactions across the shared conversation family |
| POST | `/transactions/{id}/confirm-received` | Buyer physical collection confirmation |
| POST | `/transactions/{id}/confirm-handover` | Seller physical handover confirmation |
| POST | `/transactions/{id}/cancel` | Eligible cancellation with optional reason |
| POST | `/transactions/{id}/issues` | Category and optional signed E2EE description |
| POST | `/transactions/{id}/resolve` | Explicitly authorized COMPLETE or CANCEL resolution |
| POST | `/listings/{id}/restock` | Idempotent seller-only quantity increment |

Actions require a UUID `idempotency_key`. Clients cannot set transaction state, participants, price, or purchase quantity. Existing reservation cancellation delegates to transaction validation, so it cannot bypass handover protections. Action endpoints are rate limited.

Resolver requests use `resolution: "COMPLETE"` or `"CANCEL"`. Configure a comma-separated allowlist of authenticated account IDs in `TRANSACTION_RESOLVER_USER_IDS`. An empty allowlist authorizes nobody. `TRANSACTION_REVIEW_TIMEOUT_HOURS` defaults to 48. Both settings are documented in `backend/.env.example`.

## Security, synchronization, and notifications

Only participants can read their transaction history/details. Resolver access is explicit and audited. Optional issue descriptions reuse chat encryption and signature verification; the API stores ciphertext envelopes. The signed private content binds the description to its transaction and issue category. Descriptions can only be decrypted by the participants; moderators can review category and audit metadata.

No payment processing, payment verification, refunds, wallets, or checkout was added. The UI explains that completion confirms physical handover and does not verify financial settlement. Transaction history never returns private pickup coordinates or addresses.

Existing generic marketplace pushes carry opaque identifiers and open the conversation. Successful idempotent retries do not dispatch another notification. Cancellation invalidates appointments, pending extensions, shared locations, and outstanding reminders. Fulfillment preserves confirmed pickup schedule history while preventing further reminders.

Chat refresh fetches authoritative transactions alongside its existing marketplace/pickup state. Stable transaction IDs prevent duplicate timeline cards. Inventory revisions are returned in an `X-Marketplace-Revision` header on existing inbox requests; the foreground loop uses changes to refresh map listings, seller listings, and open Profile transaction views. Map product availability and pinned conversation inventory also refresh. App resume reloads authoritative state. No new polling loop, WebSocket service, Redis, or paid service was introduced.

## Validation

- Complete backend suite: **75 tests passed**. Includes existing chat, offers, inventory, pickup, encryption and privacy regression tests.
- New transaction coverage: creation, snapshots, history isolation, buyer/seller roles, both confirmation orders, duplicate requests, cancellation restrictions, expiry, protected disputes, authorized resolution, restock races, sold-out discovery, preservation of another product's seller marker, private notification payloads, encrypted issue envelopes, pickup/reminder invalidation, rollback after a simulated interrupted operation, and legacy schema migration.
- Concurrency coverage: simultaneous completion retries; simultaneous confirmation/cancellation/expiry; restock concurrent with completion. All 24 sequential orderings of buyer confirmation, seller confirmation, cancellation, and expiry also preserve the inventory and state invariants.
- Android unit tests: **27 passed**, including 6 transaction role/state/serialization tests and all existing protocol, money, and pickup tests.
- Debug APK: **build successful**, installed on the connected device. Only existing API deprecation warnings were emitted.
- `git diff --check`: passed.
- Local API after restart: health reports `ok`, database connected, and the new transaction routes are loaded.

Backend tests run against isolated databases and authenticated test accounts. No purchase was confirmed, cancelled, disputed, or restocked in a real user's data for testing.

## Manual checks to perform

1. Use two accounts. Enquire about a product, propose an offer, and have the recipient accept it. Verify that one transaction appears in the shared conversation.
2. Confirm receipt as the buyer. Check that the seller sees a pending confirmation and that stock remains reserved. Confirm handover as the seller. Verify the completion card and stock totals on both accounts.
3. Reopen the conversation, inspect Profile > Purchases and Sales, filter completed transactions, open details, and return to the conversation. Send an ordinary message afterward.
4. Before either physical confirmation, cancel another accepted offer. Verify stock release and pickup/reminder invalidation. After one physical confirmation, verify that ordinary cancellation is unavailable and issue reporting works.
5. Report an issue, optionally with an encrypted description. Verify that stock stays protected. With an explicitly allowlisted backend resolver account, resolve it and inspect the audit trail.
6. Sell the final quantity of one listing while leaving another product available. Verify that only the sold-out listing disappears from discovery. Restock it through Your listings and verify its return.
7. Interrupt a confirmation/restock request, reconnect, and retry. Verify one stock change. Test notification permission denial and notification navigation on both devices.

## Limits and tests not performed

- Only one physical Android device was connected. Two-account API flows were tested on isolated databases; a two-device physical handover was not performed.
- The phone rejected ADB touch injection with `INJECT_EVENTS` permission denied. APK installation and launch succeeded, but tapping through the new history/confirmation screens could not be automated on that phone.
- Real Firebase delivery, notification permission behavior, physical network switching, and Android process-death recovery were not manually exercised. Notification dispatch/privacy and backend rollback/restart behavior have automated coverage. Firebase delivery remains best effort through the existing service; there is no new durable push outbox.
- PostgreSQL DDL/locking paths were not run against a PostgreSQL server. Runtime migration and concurrency tests used SQLite.
- This native map has no radar animation implementation; there was no radar animation to remove or exercise. Sold-out map discovery removal and preservation of other products were tested through its actual API.
- For reservations created before this release, original title/amount/quantity come from the existing reservation. Description/photos can only be snapshotted as they exist at migration time; older edits cannot be reconstructed.

## Modified files

Backend: `app/models.py`, `app/database.py`, `app/inventory.py`, `app/marketplace.py`, new `app/transactions.py`, `app/pickup_lifecycle.py`, `app/push_notifications.py`, `app/main.py`, `app/schemas.py`, `app/routers/chat.py`, `app/routers/listings.py`, `app/routers/marketplace.py`, new `app/routers/transactions.py`, new `tests/test_transactions.py`, and `.env.example`.

Android: `data/remote/ApiModels.kt`, `ChatRepository.kt`, `MyListingsRepository.kt`, new `TransactionRepository.kt`; `ui/home/ChatScreen.kt`, `HomeScreen.kt`, `MyListingsScreen.kt`; `ui/map/MapScreen.kt`; `ui/profile/ProfileScreen.kt`, new `TransactionUi.kt`; and new `data/remote/TransactionPolicyTest.kt` in the unit test source set.
