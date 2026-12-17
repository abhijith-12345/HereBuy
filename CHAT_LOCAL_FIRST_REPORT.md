# HereBuy Local First Chat: Implementation and Verification

## Outcome

The Android chat now stores its usable history on device in an account scoped SQLCipher Room database. The API retains encrypted message and attachment payloads for offline delivery, then erases each payload after the recipient acknowledges durable local storage. Marketplace offers, reservations, pickup data, inventory, and transaction records remain server authoritative.

This is a tested implementation, not a production readiness signoff. The device test APK was blocked by the phone's USB install restriction, and existing operational and synchronization gaps are listed below.

## Previous architecture

- Android already used Tink HPKE for message encryption and ECDSA signatures, plus authenticated REST calls. The redesign preserves those mechanisms.
- Encrypted drafts and a retry outbox existed, along with a small encrypted history cache. They did not provide a complete queryable message store.
- Backend `chat_messages` and `chat_attachments` rows held both participant ciphertexts indefinitely. Delivery and read cursors were separate rows.
- The app polls the REST API. It does not have a persistent WebSocket or a WorkManager based chat sync path.
- Marketplace structured records are separate from ordinary chat envelopes and remain authoritative on the backend.

## New local data model and encryption

Room stores `LocalChatConversation`, `LocalChatMessage`, `LocalChatAttachment`, `LocalPendingOutgoing`, `LocalChatDraft`, and `LocalChatSyncMetadata`. Composite account scoped keys, foreign keys, uniqueness constraints, and conversation/time indexes protect relationships and common reads. DAO flows drive the open conversation timeline, and local SQL search checks saved message payloads without sending text to the server.

Each account has a separate database file named with a SHA 256 account identifier. SQLCipher encrypts the database. The app generates a random 32 byte database key; an AES GCM key in Android Keystore wraps it before its encoded value is stored in the private chat preferences. Key and database errors propagate; there is no destructive database reset fallback. Database, chat files, and private chat preferences are excluded from Android cloud backup and device transfer.

Received and sent images are stored as AES GCM encrypted app private files under `noBackupFilesDir`; Room holds their file references and metadata. Attachment bytes are not stored in Room. The existing encrypted outbox remains for retry and draft recovery and is mirrored into Room.

## Message, attachment, and migration lifecycle

1. The sender creates a stable message ID and commits the outgoing message locally before the send request. The existing signed HPKE envelope is then sent to the authenticated relay; retries are idempotent.
2. The recipient verifies the sender identity and signature, decrypts the envelope, commits trusted messages to Room, and only then sends the durable storage acknowledgement.
3. The relay marks only the acknowledged IDs delivered and clears their ciphertext fields. Its public delivery cursor advances only across a contiguous acknowledged prefix, so a newly synced page does not imply older unsynced messages were delivered.
4. Images have separate acknowledgements. The recipient downloads, decrypts, encrypts under the local file key, commits the file and Room reference, then acknowledges the image.
5. A crash before the local message transaction leaves the relay payload available for redelivery. A 30 day configurable retention sweep erases undelivered message or attachment payloads on startup and every 30 seconds, preserving receipt and retry metadata. Expired messages are not marked delivered; a generic failure push is attempted for the sender.

New backend payloads use `CHAT_RELAY_RETENTION_DAYS` (default `30`). `CHAT_RELAY_PURGE_ENABLED=false` pauses post acknowledgement payload erasure as a deployment rollback control. It does not restore payloads already erased. Additive backend schema changes preserve existing rows. Legacy message rows have no expiry deadline until they are downloaded and acknowledged; they are not bulk expired or deleted. Historical pages migrate while a conversation is open, page by page, with each Room commit preceding its acknowledgements. An interrupted migration resumes on a later open.

## Security and product limits

- Tink HPKE and ECDSA are unchanged. Normal messages remain end to end encrypted because the backend has no recipient private key. This is not a ratcheting protocol: the existing long lived participant keys do not provide Signal style forward secrecy.
- A user explicitly long presses a received message and confirms before its text and selected attachment IDs are submitted as report evidence. The complete conversation and image bytes are not uploaded. Evidence is stored as readable text in the report row after submission. There is no moderator dashboard or assignment workflow yet, so report operations still need an assigned backend operator and retention policy.
- Chat history is device local. Reinstalling, clearing app data, losing the phone, or invalidating its Android Keystore key can make that history unrecoverable. There is no chat backup, device transfer, or multi device history sync. The app does not silently delete local chat databases on account switch or sign out.
- Chat sync and legacy history migration remain foreground driven; outgoing retries resume on app activity and polling. No WorkManager job was added. On a long offline interval, new server messages and authoritative marketplace updates require the app to reconnect.
- Message search uses local SQL text matching; no large history benchmark or full text index was added. Backend attachment ciphertext remains in SQL text columns, so storage growth still needs capacity measurement.
- The earlier audit report recorded a block enforcement bypass through marketplace mutations on an existing conversation. This redesign did not change offer or pickup authorization policy; that finding remains to be fixed and verified.
- No production database was accessed or modified. The schema migration is additive and old relay payloads are preserved until an explicit local acknowledgement.

## Files changed

- Android: `app/build.gradle.kts`, root `build.gradle.kts`; `ChatLocalDatabase.kt` (new), `ChatCryptoManager.kt`, `ChatModels.kt`, `ChatRepository.kt`, `ChatScreen.kt`; Android backup rule XML files; `ChatLocalDatabaseTest.kt` (new instrumented tests).
- Backend: `config.py`, `database.py`, `main.py`, `models.py`, `push_notifications.py`, `routers/chat.py`, `schemas.py`; `chat_retention.py` (new); `tests/test_chat.py`.
- This completion report is new. The earlier `CHAT_AUDIT_REPORT.md` was left intact.

## Verification

| Check | Result |
|---|---|
| Complete backend unittest suite | **PASS — 88 tests**. Includes chat lifecycle, crash redelivery, migration, explicit evidence, retention, receipt ordering, and marketplace/transaction regressions. |
| Android JVM unit tests | **PASS — 39 tests across 6 suites**. |
| Android instrumented test compilation | **PASS**. SQLCipher/account isolation and Keystore key tests compile into the test APK. |
| Android instrumented test execution | **SKIPPED at user direction** after the device rejected installation of `com.nearnest.test` with `INSTALL_FAILED_USER_RESTRICTED: Install canceled by user`; no on-device persistence result is claimed. |
| Debug APK | **PASS** — [app-debug.apk](build-isolated/docs/app/outputs/apk/debug/app-debug.apk), 70,827,424 bytes; SHA-256 `D42157D132CC4D1FF5CB2DBB65ECF7255DDCBEDACA638842CCF5737730691FF9`. |
| Device install and launch | **PASS** on attached Android 16 device. `am start -W` returned `Status: ok`, `LaunchState: COLD`, and `Complete`. This is a launch smoke check, not a full chat UI or offline workflow test. |
| Diff whitespace check | **PASS** — `git diff --check`. |

No visual accessibility review, network-offline UI walkthrough, live FCM test, production database migration rehearsal, or comparative performance benchmark was performed.

## Pending before release

Add a reviewer workflow and evidence retention policy, enforce block state across every existing conversation marketplace and pickup mutation, implement reliable background sync, exercise SQLCipher and chat UI flows after the phone permits the instrumentation package, and decide device recovery and multi device policy. Measure DB growth, attachment SQL capacity, and chat open/search costs at representative history sizes.
