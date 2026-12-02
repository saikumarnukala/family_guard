# FamilyGuard — private Android family app

FamilyGuard is a native Android app with Parent and Child modes, plus a small pairing/signaling service. It is intended for private sideloading on your family's phones. It is an initial implementation, not a complete AirDroid replacement.

## Use different networks without keeping a computer on

For mobile-data and different-Wi-Fi use, deploy the service online and configure a TURN media relay. Your phones then connect to the cloud directly; the parent app handles the family controls and your local computer can be turned off. Hosting only on the parent phone cannot reliably provide access across mobile networks.

[Follow the cloud setup guide](docs/CLOUD_SETUP.md). The repository includes a Render deployment blueprint, optional Docker packaging, and Cloudflare managed TURN support. These are prepared configurations, **not an already deployed service**. Hosting accounts, relay credentials and deployment are still needed. The generated cloud configuration uses a paid always-on service and persistent disk; review provider charges before deploying.

Once you have the HTTPS address, build an APK with the address preconfigured:

```powershell
powershell.exe -NoProfile -ExecutionPolicy Bypass -File scripts/build-android.ps1 -ServerUrl https://YOUR-SERVICE.onrender.com
```

Install that APK on both phones, enter the family access code from cloud setup, choose Parent/Child, and pair. The cloud address is prefilled and normally hidden. No server URL needs to be typed on either phone. The access code is entered during registration and is not stored by the app. It differs from the child's short-lived 8-digit pairing code.

The local-computer instructions below remain useful for development and same-Wi-Fi testing. Existing registrations stay connected to their original server; follow the migration steps in the cloud guide when moving a previously paired phone.

## Included

**Phone updates:** Version 0.3.0 adds an in-app **App updates → Check → Download update → Install update** flow. Install this version manually once, then future compatible releases can be downloaded inside the app. Android asks for installation confirmation. See [the mobile update guide](docs/APP_UPDATES.md).

**Permission setup and reconnect (0.4.0):** On the child phone, open **Permission setup → Review**, select the features to enable, and tap **Grant selected permissions**. Android remembers valid camera/microphone/location grants; denied, expired or revoked grants may need approval again. Notifications must be enabled for live sharing. Screen capture and each live-sharing request still need approval. The connection card retries automatically while the app is open, with a visible countdown, **Retry now**, and **Pause connection**. It never restarts media capture after a disconnect.

| Feature | Behavior |
| --- | --- |
| Private pairing | One parent phone and one child phone per pair; single-use 8-digit code, valid for 5 minutes |
| Live camera | Child-approved video session, front/back camera switch on the child phone; no audio |
| Live microphone | Child-approved audio session; no video |
| Live screen | Android screen-capture consent for every session; no audio; protected content remains hidden |
| Visible sharing | Persistent Android notification with Stop; Stop in either app; 10-minute limit |
| Location check | Child approves one approximate location fix; no continuous/background tracking |
| Usage report | Child manually shares battery and optional app-usage totals after granting Android Usage access |
| Check-in | Parent asks, child confirms “I'm okay” |
| Focus reminder | Child accepts a 25-minute focus timer; does not enforce restrictions |
| SOS | Child sends an alert to the connected parent app; not an emergency service or background push notification |
| Remove access | Either phone can unpair; device removal revokes its server credential |

Both apps must be open and connected to receive new requests. A child's approved live session continues through its visible foreground service when switching to another app. Leaving the parent app ends viewing. Connection loss, timeout, unpairing, or either person's Stop action ends sharing. There is no hidden monitoring, automatic answering, recording, or boot-time capture.

Automatic reconnection uses 2, 4, 8, 16, then 30-second retry delays and pauses outside the visible app. Pausing the connection disables automatic reconnect until you turn it back on. Authentication rejection and a replaced connection stop automatic retries to prevent loops. A fresh sharing request and consent are required after reconnection.

**Not implemented:** hard app blocking, enforced daily screen-time limits, web filtering, geofences, multi-child dashboards, message/notification access, unattended remote control, background push alerts, or uninstall prevention. Android device-owner provisioning or a dedicated family-management product is needed for some enforced restrictions. The app explicitly labels its focus timer as a reminder.

## 1. Run your family server

Install Node.js 22 or later on a computer that will remain online. From this project in PowerShell:

```powershell
cd server
npm.cmd ci
$env:HOST = '0.0.0.0'
npm.cmd start
```

For local testing, put the computer and both phones on the same trusted Wi-Fi network. Find the computer's LAN IPv4 address with `ipconfig`, and use `http://YOUR-COMPUTER-IP:8787` in both apps. Android emulators use `http://10.0.2.2:8787` for their host computer. `localhost` on a real phone means that phone, not your computer. Allow TCP 8787 through Windows Firewall **on your private network only** if needed. Guest Wi-Fi/client isolation can prevent connections.

Only debug builds allow HTTP. HTTP is for local testing; it does not protect pairing credentials or location/usage messages from network observers. For ongoing family use, run the server behind HTTPS, for example with [the Caddy configuration](server/Caddyfile.example). Release builds require HTTPS with a trusted certificate. Avoid exposing the plain HTTP server directly to the internet.

The server binds to `127.0.0.1` by default, suitable for a local HTTPS proxy. There is no automatic `.env` loader; the names in [the environment example](server/.env.example) must be set in your shell or deployment service. `DATA_FILE` defaults to `server/data/devices.json` when started from the server folder. Keep that file private and persistent across restarts; deleting it invalidates all device registrations.

### Self-hosted TURN alternative

WebRTC uses encrypted media transport. Direct connections may work on the same Wi-Fi, but reliable streaming across mobile networks requires a TURN relay you operate or rent. A STUN server alone is insufficient on many networks. Set `TURN_URL` and `TURN_SECRET` on the server:

```powershell
$env:TURN_URL = 'turns:turn.your-domain.example:5349?transport=tcp'
$env:TURN_SECRET = 'a-long-random-secret-matching-your-coturn-server'
npm.cmd start
```

For coturn, configure `use-auth-secret`, the matching `static-auth-secret`, a realm, TLS certificates, and the required listening/relay ports. The server issues one-hour HMAC credentials to authenticated phones. Never embed the static TURN secret in an APK. Relay hosting and TLS certificates are not bundled or deployed by this project. Google's public STUN service is the initial STUN default and can see connection IP addresses.

## 2. Build and install the Android app

Android 10 or later is required (API 29+); the project targets API 35. The same APK runs on both phones.

### Android Studio

Open this folder in Android Studio, use JDK 17, and install Android SDK Platform 35 and Build Tools 35.0.0. The project uses Gradle 8.11.1, Android Gradle Plugin 8.9.2, and Kotlin 2.1.20. Build the `app` debug variant, or use the scripts below. If a wrapper is present, use `gradlew.bat :app:assembleDebug :app:lintDebug`.

### Project-local Windows toolchain

The setup script downloads checksum-verified official toolchain archives into ignored `.tools`, accepts SDK licenses, and installs the required SDK packages. It does not change system-wide environment variables. Allow several GB of free disk space.

```powershell
powershell.exe -NoProfile -ExecutionPolicy Bypass -File scripts/setup-android.ps1 -Build
```

Subsequent builds use:

```powershell
powershell.exe -NoProfile -ExecutionPolicy Bypass -File scripts/build-android.ps1
```

The APK is generated at `app/build/outputs/apk/debug/app-debug.apk`. Copy it to each phone, allow installation from your chosen file-transfer app, then install. Alternatively enable USB debugging temporarily and run:

```powershell
.\.tools\android-sdk\platform-tools\adb.exe install -r app\build\outputs\apk\debug\app-debug.apk
```

A debug APK is for evaluation. For ongoing use, generate a **signed release APK** in Android Studio, keep the signing key private and backed up, and use an HTTPS server. Future updates must use the same signing key. Release signing secrets are intentionally not committed.

## 3. Pair your phones

1. Open FamilyGuard on the child phone, choose **Child phone**, enter its name and the family server URL, and acknowledge the sharing explanation.
2. Tap **Create pairing code**.
3. Open FamilyGuard on the parent phone, choose **Parent phone**, enter the same server URL, and enter the child's 8-digit code.
4. Keep both apps open. The parent can request a camera, microphone, screen, location or check-in session.
5. Approve the request on the child phone and grant the relevant Android permission. Screen capture needs Android's system consent each time. On Android 13+, notifications must be allowed before live sharing.
6. Stop using either app's **Stop sharing now** button or the child's ongoing notification.

Screen sharing may show a blank FamilyGuard window because the app protects its own pairing and family information with Android's secure-window flag. Switch to the app you intend to share. Banking apps and other protected content may also appear blank. This protection is not bypassed.

## Privacy and storage

- Device tokens are random 256-bit bearer credentials, encrypted at rest using Android Keystore. Backups of the app are disabled.
- The server persists device IDs, names, roles, pairing relationships and **token hashes**, not raw tokens.
- Latest shared reports live in server memory and are cleared when the child disconnects, unpairs, or the server restarts. A new report replaces the previous one. There is no location history database.
- WebRTC media is encrypted using its DTLS-SRTP transport. The signaling server coordinates connections and must be trusted; this is not independently identity-verified end-to-end security.
- TURN relays carry encrypted packets. Neither the app nor this server records media. A recipient could still use another device to record what they see or hear.
- Approximate location uses Android's coarse-location permission. On Android 10, a recent cached fix is used; if none exists, the app reports that instead of inventing a location.
- Android usage reports can be approximate or cover a wider system aggregation interval. Names may appear as package identifiers due to package visibility rules.
- Focus timers are voluntary and are not durable enforcement across process termination. SOS requires the parent app to be connected and does not contact emergency services.
- No analytics, ads, contact collection, background location, accessibility service, notification listener, or device-admin privileges are included.

## Tests and physical-device acceptance

Run server integration tests:

```powershell
cd server
npm.cmd test
```

Tests cover role validation, authentication, expiring/single-use codes, rate limits, consent-before-signaling, unrelated-device access, session stop/expiry/disconnect, telemetry retention, command replay, SOS, credential revocation, cloud enrollment, managed TURN credential caching/expiry, provider failure handling, and stopping a session during a credential request. Managed-provider responses are mocked in automated tests; no cloud account is contacted or billed. Android compilation/lint and server tests cannot verify camera, microphone, projection, network traversal, audio routing, or manufacturer-specific behavior on real phones.

Before relying on the app, complete [the two-phone acceptance checklist](docs/DEVICE_TESTS.md). This project has not been certified as an emergency or child-safety system.

## Source map

- [Android app](app/src/main/java/family/guard): Compose UI, permissions, device insights, WebRTC and visible foreground sharing.
- [Pairing server](server/src/server.mjs): authenticated REST/WebSocket API and short-lived sharing sessions.
- [Server tests](server/test/server.test.mjs): authorization and lifecycle integration tests.
- [Build scripts](scripts): local Windows Android toolchain setup and builds.
- [VS Code tasks](.vscode/tasks.json): server, server tests and Android build.
