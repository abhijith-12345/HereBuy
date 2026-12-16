# HereBuy

See [workbook.md](workbook.md) for the complete project file map, key functions, and change locations.

HereBuy is a native Android neighbourhood marketplace. The Android app uses MapLibre for maps and the FastAPI service in `backend/` for authentication and listing data. Supabase is not used by the Android app.

The map fetches all available listings inside the current visible bounds. It waits briefly for panning or zooming to stop, cancels outdated requests, and loads the newly visible area; there is no fixed-distance map search radius. Location permission is only needed for the recenter button.

Map settings also let a signed-in user choose a 1–100 km radius for nearby item alerts. While the app is open, the app checks for alerts and shows them in the Notifications tab. Firebase Cloud Messaging sends a system notification for new listings when the app is open or in the background. Android 13+ asks for notification permission the first time the user opens the signed-in home screen.

To enable push delivery, create/register the Android app (`com.nearnest`) in Firebase and add `FIREBASE_API_KEY`, `FIREBASE_APP_ID`, `FIREBASE_PROJECT_ID`, and `FIREBASE_SENDER_ID` to ignored `local.properties`. Set `FIREBASE_CREDENTIALS_PATH` in `backend/.env` to a Firebase Admin service-account JSON file kept outside version control. Without these Firebase settings the app still builds, but push delivery stays disabled. Chat notifications are private by default; users can opt in to showing the sender and listing name.

## Run on a USB-connected Android device

On Windows, connect one authorized Android device and double-click `build-and-launch.bat` to build, install, and open the app. For multiple connected devices, run `.\build-and-launch.bat -DeviceSerial <serial>` in Command Prompt or PowerShell.

1. Start FastAPI from `backend/` with `.\.venv\Scripts\python.exe -m uvicorn app.main:app --host 127.0.0.1 --port 8001 --reload`.
2. In another PowerShell window, run `adb reverse tcp:8001 tcp:8001`.
3. Set `API_BASE_URL=http://127.0.0.1:8001/api/v1` in ignored `local.properties` and build the Android app.

For an Android emulator, use `http://10.0.2.2:8001/api/v1`. For a phone without USB port forwarding, run `ngrok http 8001` and use the HTTPS forwarding address followed by `/api/v1` as `API_BASE_URL`.

The Android sign-in screen accepts a phone number or email and password. Passwords are hashed by the API; authenticated app requests carry a signed bearer JWT.

Phase 3A adds listing-specific offers and short-lived quantity reservations to chat. The backend validates stock and offer state transactionally; canceling or expiring a reservation releases the hold. Marketplace metadata is server-readable for validation, while optional offer notes use the existing encrypted message path. See [backend/README.md](backend/README.md#phase-3a-offers-and-reservations) for the state, API, migration, and metadata details.

The Messages tab starts enquiries from a map listing's **Enquire** action. It has All, Buying, and Selling filters, conversation search, listing previews, unread counts, paginated history, encrypted image attachments, typing and presence indicators, delivery/read receipts, and an account-isolated offline outbox with retry. Android encrypts and signs messages and images before sending them to the API; the backend stores ciphertext and non-location conversation metadata. Firebase message alerts open the relevant chat when configured. See [backend/README.md](backend/README.md#end-to-end-encrypted-chat) for the protocol, storage details, tests, and current key-recovery and forward-secrecy limits.

Phase 3B adds server-authoritative pickup proposals and rescheduling, seller-approved reservation extensions, private encrypted pickup location cards, external navigation intents, and persistent one-hour/fifteen-minute reminders. Public listing map points remain approximate; exact pickup coordinates are encrypted on the device and shared only in the reservation conversation. See [backend/README.md](backend/README.md#phase-3b-pickup-scheduling-and-private-locations) for API routes, state transitions, migration, privacy, and test details.
