# HereBuy Project Workbook

This workbook is the file-by-file guide to the Android client, FastAPI service, database migration, and build setup. Kotlin and Python source files also carry a short file guide and function documentation; consult the sections below to find the right place to change behavior.

## Start Here

| Change | Start with |
| --- | --- |
| App launch, sign-in routing, or system Back | `app/src/main/kotlin/com/nearnest/MainActivity.kt` |
| Startup animation or launcher artwork | `artwork/HereBuyLoadingAnimation.blend`, `app/src/main/res/raw/startup_animation.gif`, and `app/src/main/res/drawable/herebuy_market_tote.png` |
| Screen transitions, tabs, posted-items overlay, or sell flow | `app/src/main/kotlin/com/nearnest/ui/home/HomeScreen.kt` |
| Sign-in, signup, or OTP layout and validation | `app/src/main/kotlin/com/nearnest/ui/auth/` |
| Create a new item | `ui/sell/SellItemScreen.kt`, `data/remote/CreateListingRepository.kt`, and `backend/app/routers/listings.py` |
| Show a seller's own posted items | `ui/home/MyListingsScreen.kt`, `data/remote/MyListingsRepository.kt`, and `backend/app/routers/listings.py` |
| Nearby map, location, or listing pins | `ui/map/MapScreen.kt` and `data/remote/NearbyListingsRepository.kt` |
| Direct messages or starting a chat from a listing | `ui/home/ChatScreen.kt`, `data/remote/ChatRepository.kt`, `data/remote/ChatCryptoManager.kt`, and `backend/app/routers/chat.py` |
| Nearby new-item notifications or radius preference | `ui/home/ListingNotificationsScreen.kt`, `data/remote/ListingAlertRepository.kt`, `ui/home/HomeScreen.kt`, and `backend/app/routers/listings.py` |
| Pick an item's pickup point | `ui/map/PickupLocationPicker.kt` and the listing fields in `backend/app/schemas.py` |
| Change API fields or JSON names | Android `data/remote/ApiModels.kt` and backend `app/schemas.py` |
| Change authentication, tokens, or password handling | Android `data/remote/AuthRepository.kt`; backend `app/routers/auth.py` and `app/security.py` |
| Change database tables or startup schema setup | `backend/app/models.py`, `backend/app/database.py`, or `supabase/migrations/202611220001_nearnest_listings.sql` |
| Change API URL for a local Android build | `local.properties` (local-only); injection is in `app/build.gradle.kts` |
| Change Android dependencies or SDK settings | `app/build.gradle.kts` |
| Change backend runtime settings | `backend/.env` (local-only); template is `backend/.env.example` and parsing is in `backend/app/config.py` |

## Android App Source

### Activity and screens

| File | Main types and functions | Purpose / change notes |
| --- | --- | --- |
| `app/src/main/kotlin/com/nearnest/ui/home/BottomNavBar.kt` | `BottomNavBar`: `select`, `selectDestination`, `setNotificationCount`; `BarSurface.onDraw` | Bottom navigation appearance and selection callbacks. The raised center `Selling` action opens the seller listings and sell-item flow. |
| `app/src/main/kotlin/com/nearnest/MainActivity.kt` | `MainActivity`: `onCreate`, `showStartupLoading`, `keepStartupVisible`, `hideStartupLoading`, `StartupAnimationView`, `showAuthScreen`, `showSignupScreen`, `showSignupOtpScreen`, `showHomeScreen`, `showMessage`, `onStart`, `onResume`, `onPause`, `onStop`, `onLowMemory`, `onDestroy`, `onSaveInstanceState`, `onBackPressed`, `handleAppBack`, `onRequestPermissionsResult` | App entry point. Owns authentication routing, the full-screen transparent startup animation, screen replacement, activity lifecycle forwarding, and platform Back handling. |
| `app/src/main/kotlin/com/nearnest/ui/auth/AuthScreen.kt` | `AuthScreen`: `createView`, `submit`, `inputField`, `fieldLayout`, `setLoading`, `showMessage`, `dp` | Sign-in form layout, validation, loading feedback, and submit callback. |
| `app/src/main/kotlin/com/nearnest/ui/auth/SignupScreen.kt` | `SignupScreen`: `createView`, `submit`, `inputField`, `passwordField`, `fieldLayout`, `setLoading`, `showMessage`, `scheduleConfirmPasswordScroll`, `cancelPendingConfirmScroll`, `scrollFocusedFieldIntoViewIfCovered`, `isFieldCoveredByKeyboard`, `SignupScrollView.requestChildRectangleOnScreen`, `SignupScrollView.onSizeChanged`, `SignupScrollView.shouldScrollForConfirmPassword`, `dp` | Signup form, client-side validation, password-strength feedback, and keyboard-aware scrolling for the confirm-password field. |
| `app/src/main/kotlin/com/nearnest/ui/auth/SignupOtpScreen.kt` | `SignupOtpScreen`: `createView`, `verify`, `resend`, `setLoading`, `showMessage`, `dp` | Email OTP entry, verify and resend actions, and status feedback. |
| `app/src/main/kotlin/com/nearnest/ui/home/HomeScreen.kt` | `HomeScreen`: `createView`, `openChatConversation`, `startAlertPolling`, `startChatUnreadPolling`, `restartAlertPolling`, `onStart`, `onResume`, `onPause`, `onStop`, `onDestroy` | Main authenticated screen and navigation owner. Routes listing enquiries and message-notification taps, and keeps the Chat navigation badge current. |
| `app/src/main/kotlin/com/nearnest/ui/home/ChatScreen.kt` | `ChatScreen`: `createView`, `setVisible`, `onResume`, `onPause`, `openConversationFromNotification`, `refreshInbox`, `refreshMessages`, `renderConversationList`, `renderConversation`, `renderMarketplaceEvent`, `showOfferSheet`, `openOfferDialog`, `queueEncryptedMarketplaceNote`, `sendCurrentMessage`, `retryMessage`, `showSafetyNumber` | Messages inbox, role-based enquiry chips, exact-price offer/counter sheet, structured offer and reservation cards, and optional notes sent through the encrypted outbox. |
| `app/src/main/kotlin/com/nearnest/ui/home/BottomNavBar.kt` | `BottomNavBar`: `select`, `selectDestination`, `setNotificationCount`, `setChatCount`, `dp`; `BarSurface.onDraw` | Bottom navigation appearance, selection callbacks, and independent unread badges. The raised center `Selling` action opens the seller listings and sell-item flow. |
| `app/src/main/kotlin/com/nearnest/ui/home/ListingNotificationsScreen.kt` | `ListingNotificationsScreen`: `createView`, `open`, `refresh`, `render`, `addAlertCard`, `dp` | In-app feed of new live listings within the configured radius. |
| `app/src/main/kotlin/com/nearnest/ui/home/MyListingsScreen.kt` | `MyListingsScreen`: `createView`, `onDestroy`, `refresh`, `load`, `render`, `dp` | Selling hub with the user's listings, sale status labels, empty/loading/error states, and a persistent `Sell an item` action. |
| `app/src/main/kotlin/com/nearnest/ui/sell/SellItemScreen.kt` | `SellItemScreen`: `createView`, `onDestroy`, `submit`, `setLoading`, `showError`, `updatePickupSummary`, `sectionTitle`, `input`, `fieldBackground`, `fieldLayout`, `dp` | Listing editor. Add or alter item fields here and update API models/schema/repository together. |
| `app/src/main/kotlin/com/nearnest/ui/profile/ProfileScreen.kt` | `ProfileScreen`: `createView`, `refresh`, `accountCard`, `sectionCard`, `cardContainer`, `actionButton`, `cardLayout`, `dp` | Account details, privacy copy, app information, location settings link, and sign-out action. |

### Maps

| File | Main types and functions | Purpose / change notes |
| --- | --- | --- |
| `app/src/main/kotlin/com/nearnest/ui/map/MapScreen.kt` | `MapScreen`: `createView`, `loadMap`, `requestLocationAccess`, `onRequestPermissionsResult`, `hasLocationPermission`, `onMyLocationButtonClicked`, `showUserLocation`, `loadListingsInViewport`, `currentMapCenter`, `refreshNearbyListings`, `showListingDetails`, `onStartChatWithSeller`, `setBottomObstructionPx`, `setLabelsVisible`, `resetMapOrientation`, `onStart`, `onResume`, `onPause`, `onStop`, `onLowMemory`, `onDestroy`, `onSaveInstanceState`, `dp` | Map lifecycle, optional location permission, viewport-based listing pins, and listing enquiries that open a direct chat with the seller. |
| `app/src/main/kotlin/com/nearnest/ui/map/PickupLocationPicker.kt` | `PickupPoint`; `PickupLocationPicker`: `createView`, local `updateSelectedPoint`, `onStart`, `onResume`, `onPause`, `onStop`, `onLowMemory`, `onSaveInstanceState`, `onDestroy`, `roundedCard`, `dp`; `CenterPin.onDraw`, `CenterPin.dp` | Seller-selected pickup point UI. Change marker or map selection behavior here. |
| `app/src/main/assets/map/nearnest-map-style.json` | No functions | MapLibre style document. JSON must remain valid JSON, so its purpose is documented here rather than with inline comments. |

### Android API client and data

| File | Main types and functions | Purpose / change notes |
| --- | --- | --- |
| `app/src/main/kotlin/com/nearnest/data/remote/ApiClientProvider.kt` | `ApiClientProvider`; `Throwable.hasIoCause` | Shared Ktor client, base URL, response serialization, timeouts, and bounded retry handling for safe GET requests. |
| `app/src/main/kotlin/com/nearnest/data/remote/ApiHttp.kt` | `ApiException`; `HttpResponse.requireSuccess` | Shared unsuccessful-response handling and API error model. |
| `app/src/main/kotlin/com/nearnest/data/remote/ApiModels.kt` | `ApiUser`, `AuthResponse`, `PasswordLoginRequest`, `SignupStartRequest`, `SignupOtpResponse`, `SignupVerifyRequest`, `SignupResendRequest`, `ListingItem` | Serialized request and response shapes. Match backend snake_case fields with `SerialName`. |
| `app/src/main/kotlin/com/nearnest/data/remote/AuthRepository.kt` | `AuthRepository`: `hasSession`, `getAccessToken`, `fetchCurrentUser`, `signIn`, `beginSignup`, `verifySignup`, `resendSignupCode`, `signOut`, `saveSession`, `encrypt`, `decrypt`, `getOrCreateKey` | Authentication API calls and Android Keystore-backed token persistence. |
| `app/src/main/kotlin/com/nearnest/data/remote/ChatModels.kt` | `ChatKeyRegistrationRequest`, `ChatPublicKey`, `ChatConversation`, `ChatMessage`, `ChatAttachment`, `MarketplaceOffer`, `ProductReservation`, `MarketplaceEvent`, `DecryptedChatMessage`, `PreparedChatMessage` | Chat and marketplace API models. Ciphertext records intentionally have no plaintext field; offer action requests carry stable idempotency keys. |
| `app/src/main/kotlin/com/nearnest/data/remote/ChatCryptoManager.kt` | `ChatCryptoManager`: `publicIdentity`, `encrypt`, `decrypt`, `sign`, `verify`, `protectLocalData`, `unprotectLocalData` | HPKE private keysets and account-scoped outbox/drafts are protected with Android Keystore; signing keys remain non-exportable there. Missing registered keys fail closed. |
| `app/src/main/kotlin/com/nearnest/data/remote/ChatProtocol.kt` | `ChatProtocol`: `encrypt`, `decrypt`, `context`, `safetyNumber`; `ChatMessageRequest.signatureInput` | Android-independent HPKE helpers and canonical protocol bytes used by production and JVM security tests. |
| `app/src/main/kotlin/com/nearnest/data/remote/ChatRepository.kt` | `ChatRepository`: chat key/message methods, `getMarketplaceEvents`, `createOffer`, `counterOffer`, `acceptOffer`, `declineOffer`, `withdrawOffer`, `cancelReservation`, presence/privacy/typing, `setBlocked`, `report` | Authenticated chat and marketplace requests, encrypted message/image exchange, receipts, and transient status signals. |
| `app/src/main/kotlin/com/nearnest/data/remote/MarketplaceMoney.kt` | `MarketplaceMoney`: quantity parsing, total calculation, minor-unit conversion, currency/quantity formatting | Decimal-safe marketplace money and quantity helpers. |
| `app/src/test/kotlin/com/nearnest/data/remote/MarketplaceMoneyTest.kt` | `MarketplaceMoneyTest` | Tests exact totals, unit precision, input validation, and currency-code formatting. |
| `app/src/main/kotlin/com/nearnest/data/remote/CreateListingRepository.kt` | `CreateListingRepository.createListing`; `NewListing` | Sends a new item to the authenticated API. `NewListing` is the JSON request body; update it when adding listing fields. |
| `app/src/main/kotlin/com/nearnest/data/remote/MyListingsRepository.kt` | `MyListingsRepository.getMine` | Fetches the current user's posted listings. |
| `app/src/main/kotlin/com/nearnest/data/remote/NearbyListing.kt` | `NearbyListing` | Model for map discovery results, including distance. |
| `app/src/main/kotlin/com/nearnest/data/remote/NearbyListingsRepository.kt` | `NearbyListingsRepository.getInViewport` | Validates map bounds and requests every available listing visible in the current viewport. |
| `app/src/main/kotlin/com/nearnest/data/remote/ListingAlertRepository.kt` | `ListingAlertRepository`: `getRadiusKm`, `setRadiusKm`, `getAlerts`, `getUnreadCount`, `markRead`, `checkForNewListings`, `cacheNewAlerts`, `readUnreadIds` | Persists radius and inbox locally, fetches incremental alerts, and tracks unread listing IDs. |

## Backend Source

| File | Main types and functions | Purpose / change notes |
| --- | --- | --- |
| `backend/app/main.py` | `lifespan`, `_marketplace_expiry_loop`, `log_api_requests`, `health`, `app`; `api_logger` | FastAPI setup, startup schema preparation and expiry sweep, marketplace router mounting, health route, and structured API request logging. |
| `backend/app/config.py` | `validate_settings`; environment constants | Loads `.env`, selects database URL, and checks required settings. |
| `backend/app/database.py` | `Base`, `prepare_development_schema`, `migrate_chat_schema`, `migrate_marketplace_schema`, `get_db`; `engine`, `SessionLocal` | SQLAlchemy setup, safe legacy listing inventory/money backfill, chat migrations, and request-scoped sessions. |
| `backend/app/dependencies.py` | `get_current_user` | Validates the bearer token and resolves the authenticated user. |
| `backend/app/email_sender.py` | `send_signup_otp` | SMTP delivery for signup verification messages. |
| `backend/app/models.py` | `utc_now`; `User`, `Listing`, `ChatConversation`, `ChatMarketplaceOffer`, `ProductReservation`, `ChatMarketplaceEvent`, and chat models | SQLAlchemy marketplace snapshots, predecessor chain, active reservation holds, unique structured events, and existing encrypted chat data. |
| `backend/app/chat_keys.py` | `validate_encryption_public_key` | Validates the public-only Tink HPKE v1 bundle, supported cipher suite, canonical encoding, and X25519 points. |
| `backend/app/schemas.py` | Signup/auth and listing schemas; chat and marketplace offer/action/reservation schemas | Request validation and response serialization. Marketplace state is authenticated; chat message and attachment schemas contain ciphertext and signatures but no plaintext. |
| `backend/app/security.py` | `hash_password`, `verify_password`, `create_access_token`, `decode_access_token`, `generate_signup_otp`, `hash_signup_otp`, `verify_signup_otp` | Password hashing, signed session tokens, and OTP generation/verification. |
| `backend/app/routers/auth.py` | `make_auth_response`, `_now`, `_aware`, `_send_challenge`, `start_signup`, `resend_signup_code`, `verify_signup`, `log_in`, `read_me` | Auth endpoints and signup challenge lifecycle. Add or change auth routes here. |
| `backend/app/routers/listings.py` | `distance_meters`, listing CRUD and discovery routes | Listing API. Responses expose total, reserved, and derived available quantity; seller changes cannot reduce or delete actively reserved stock. |
| `backend/app/routers/chat.py` | `register_chat_key`, `get_conversations`, `create_conversation`, `get_messages`, `send_message`, attachment upload/download/cancel, presence/privacy/typing, `mark_delivered`, `mark_read`, `set_block`, `report_conversation` | Listing-enquiry API. Enforces participant access, signatures, current key versions, role-aware uniqueness, rate limits, idempotent IDs, transient status signals, and ciphertext-only persistence. |
| `backend/app/routers/marketplace.py` | Marketplace events, offer create/counter/accept/decline/withdraw, reservation read/cancel endpoints | Authenticated, idempotent offer state transitions and transaction-safe inventory holds. |
| `backend/app/inventory.py` | Quantity precision, minor-unit price conversion, total calculation, availability/status, listing response helpers | Shared exact-inventory and money rules for listing and marketplace APIs. |
| `backend/app/marketplace.py` | Expiry sweeps, reservation counter release, marketplace push notifications | Restart-safe offer/reservation lifecycle helpers. |
| `backend/app/chat_live.py` | `set_session`, `expire`, `set_typing`, `is_online`, `is_typing` | In-memory expiring presence and typing state with per-account session limits and typing rate limits. |
| `backend/tests/test_chat.py` | `ChatApiTests`, `ChatSchemaMigrationTests` | Two-account API/security, attachment, receipt, presence/typing, and migration tests with isolated in-memory databases. Run `python -m unittest discover -s tests -v` from `backend/`. |
| `backend/tests/test_marketplace.py` | `MarketplaceApiTests`, `MarketplaceMigrationTests` | Offer/reservation lifecycle, inventory race, restart sweep, schema migration, and stock-view API coverage on isolated SQLite files. |
| `app/src/test/kotlin/com/nearnest/data/remote/MarketplaceMoneyTest.kt` | `MarketplaceMoneyTest` | Decimal exactness, quantity validation, and currency rendering tests. |
| `app/src/test/kotlin/com/nearnest/data/remote/ChatProtocolTest.kt` | `ChatProtocolTest` | Real Tink text/image encryption, tampering, context replay, ordered attachment signature binding, safety-number, and serialization tests. Run `gradlew.bat :app:testDebugUnitTest`. |
| `backend/app/routers/__init__.py` | No functions | Python package marker for API routers. |
| `backend/app/__init__.py` | No functions | Python package marker for the backend application. |

## Database

| File | Purpose |
| --- | --- |
| `supabase/migrations/202611220001_nearnest_listings.sql` | Creates the PostGIS listings table and indexes, enables row-level security, defines seller policies, and adds `public.get_nearby_listings`. Run through the Supabase SQL editor when applying the hosted database migration. |

## Build, Runtime, and Documentation Files

| File | Purpose / change notes |
| --- | --- |
| `README.md` | Root project setup and overview; links back to this workbook. |
| `backend/README.md` | Backend setup and operation guide. |
| `app/build.gradle.kts` | Android SDK, app ID, API URL BuildConfig injection, Java/Kotlin compatibility, and Android dependencies. `asBuildConfigString` escapes a value for generated Kotlin source. |
| `build.gradle.kts` | Root plugin versions shared by Gradle modules. |
| `settings.gradle.kts` | Plugin/dependency repositories and included modules. |
| `gradle.properties` | Shared Gradle JVM and AndroidX/Kotlin settings. |
| `gradle/gradle-daemon-jvm.properties` | Gradle daemon JVM selection. |
| `gradle/wrapper/gradle-wrapper.properties` | Gradle distribution version used by the wrapper. |
| `gradlew`, `gradlew.bat`, `gradle/wrapper/gradle-wrapper.jar` | Generated Gradle wrapper launchers and bootstrap binary; use these to run builds, and do not hand-edit the wrapper implementation. |
| `app/lint.xml` | Android lint exceptions. |
| `app/src/main/AndroidManifest.xml` | App permissions, launcher activity, label, icon, and theme. |
| `app/src/debug/AndroidManifest.xml` | Debug-only network behavior. Keep debug relaxations out of release configuration. |
| `backend/.env.example` | Safe local backend settings template; copy it to ignored `backend/.env` and supply a real secret locally. |
| `backend/requirements.txt` | Python dependency ranges for the FastAPI backend. |
| `backend/start-local.ps1` | Creates/uses `.venv`, prepares local `.env`, installs requirements, and starts Uvicorn with reload. |
| `backend/start-background.ps1` | Runs backend Uvicorn in a restart loop and stores logs under ignored `backend/logs/`. |
| `backend/install-startup-task.ps1` | Registers the background backend runner as a Windows startup task. |
| `.gitignore`, `.idea/.gitignore` | Ignore generated builds, local secrets/data, logs, installers, and IDE-generated files. |

## Android Resources and Brand Assets

These files are referenced by name from Android screens, manifests, or styles. They do not contain functions; use this table to locate visual changes.

| File(s) | Purpose |
| --- | --- |
| `app/src/main/res/values/colors.xml` | Shared Android color values. |
| `app/src/main/res/values/styles.xml` | App theme and shared Android styling. |
| `app/src/main/res/drawable/ic_launcher_foreground.xml`, `ic_launcher_monochrome.xml` | Launcher icon layers. |
| `app/src/main/res/drawable/ic_map_compass.xml`, `ic_map_settings.xml`, `ic_my_location.xml` | Map controls. |
| `app/src/main/res/drawable/ic_nav_cart.xml`, `ic_nav_chat.xml`, `ic_nav_explore.xml`, `ic_nav_home.xml`, `ic_nav_notifications.xml`, `ic_nav_profile.xml`, `ic_nav_saved.xml`, `ic_nav_settings.xml` | Navigation icons. |
| `app/src/main/res/drawable/ic_search.xml` | Search icon. |
| `app/src/main/res/mipmap-anydpi/ic_launcher.xml`, `app/src/main/res/mipmap-anydpi-v26/ic_launcher.xml` | Adaptive and legacy launcher icon definitions. |
| `nearnest-blue.png`, `nearnest-rpg-blue.png`, `nearnest-rpg.png` | Raster brand assets used for project branding or future app artwork. |

XML resource files have a short inline purpose comment. PNG, JAR, wrapper, and strict JSON assets cannot carry useful source comments; their roles are documented here instead. Local-only files such as `local.properties`, `backend/.env`, the SQLite database, logs, and downloaded installers are deliberately excluded from the project source map because they are machine-specific or generated.

## Push notifications

| File | Main functions and purpose |
| --- | --- |
| `app/src/main/kotlin/com/nearnest/notifications/HereBuyMessagingService.kt` | `HereBuyPush.initialize` reads optional Firebase config; `setActiveConversation` suppresses a visible chat alert; `show` opens chat or listing from a system notification. `onNewToken` saves refreshed FCM tokens; `onMessageReceived` handles chat and listing pushes. |
| `app/src/main/kotlin/com/nearnest/MainActivity.kt` | `prepareProductNotifications` requests Android 13+ notification permission and starts FCM; `fetchPushToken` supplies the installation token to the signed-in home screen. |
| `app/src/main/kotlin/com/nearnest/ui/home/HomeScreen.kt` | `setPushToken` receives the FCM token; `startAlertPolling` continues in-app alerts and registers the token with the current coordinates and radius. |
| `app/src/main/kotlin/com/nearnest/data/remote/PushDeviceRepository.kt` | `register` sends the token, alert settings, and chat preview preference to the API. |
| `app/src/main/kotlin/com/nearnest/data/remote/ApiModels.kt` | `PushDeviceRequest` defines the device registration request fields. |
| `backend/app/models.py` | `PushDevice` persists token ownership, last alert coordinates, and radius. |
| `backend/app/schemas.py` | `PushDeviceRegistration` validates device registration data. |
| `backend/app/routers/notifications.py` | `register_device` saves a user's device settings; `unregister_device` removes that user's token. |
| `backend/app/push_notifications.py` | `notify_nearby_users` filters registered devices by distance; `notify_chat_message` alerts recipient devices with private-by-default content; `_messaging_module` initializes Firebase Admin when server credentials are configured. |
| `backend/app/routers/listings.py` | `create_listing` persists a product, then triggers matching nearby push notifications. |
| `backend/app/main.py` | Mounts the authenticated notifications API. |
| `app/build.gradle.kts` | Declares Firebase Messaging and reads optional Firebase settings from ignored `local.properties`. |
| `app/src/main/AndroidManifest.xml` | Declares notification permission and the Firebase message service. |

## Firebase setup

Add these values to ignored Android `local.properties`: `FIREBASE_API_KEY`, `FIREBASE_APP_ID`, `FIREBASE_PROJECT_ID`, and `FIREBASE_SENDER_ID`. Store a Firebase Admin service-account JSON file outside Git and set its absolute path as `FIREBASE_CREDENTIALS_PATH` in ignored `backend/.env`. The package registered in Firebase must be `com.nearnest`.

## Phase 3B pickup scheduling and location sharing

| File | Phase 3B responsibility |
| --- | --- |
| `backend/app/routers/pickups.py` | Authenticated pickup proposal/confirmation/cancellation APIs, reservation extensions, signed ciphertext validation, versioned location sharing, revocation, and durable reminder claims. |
| `backend/app/models.py` | `PickupAppointment`, `ReservationExtensionRequest`, `SharedPickupLocation`, and `PickupReminder` persistence. |
| `backend/app/pickup_lifecycle.py` | Invalidates appointment, extension, and location state when a reservation expires or is cancelled. |
| `backend/app/database.py`, `backend/app/main.py` | Additive pickup-table migration, API mount, startup recovery, and periodic reminder worker. |
| `backend/app/inventory.py`, `backend/app/routers/listings.py` | Approximate public listing coordinates and seller-only exact saved-point access. |
| `app/src/main/kotlin/com/nearnest/data/remote/ChatModels.kt` | Serialized pickup, extension, location, and encrypted-envelope API models. |
| `app/src/main/kotlin/com/nearnest/data/remote/ChatRepository.kt` | Pickup APIs and verification/decryption via the existing chat E2EE protocol. |
| `app/src/main/kotlin/com/nearnest/data/remote/PickupSchedulingPolicy.kt` | Past-time, expiry, extension-hour, and reminder-offset client policies. |
| `app/src/main/kotlin/com/nearnest/ui/home/ChatScreen.kt` | Reservation actions, native pickup scheduling, encrypted instructions/location cards, seller controls, and explicit external directions. |
| `app/src/main/kotlin/com/nearnest/ui/map/PickupLocationPicker.kt` | Draggable private map selection plus foreground-only one-shot current-location selection. |
| `app/src/main/kotlin/com/nearnest/ui/map/PickupLocationViewer.kt` | Lazy full-screen MapLibre viewer for an opened location card. |
| `backend/tests/test_pickups.py`, `app/src/test/kotlin/com/nearnest/data/remote/PickupSchedulingPolicyTest.kt` | Backend lifecycle/privacy/concurrency/reminder tests and pure Android scheduling-policy tests. |
