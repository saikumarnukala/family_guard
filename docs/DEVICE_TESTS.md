# Two-phone acceptance checklist

Use test accounts/device names and non-sensitive content. Record each phone model, Android version, APK build, server URL, Wi-Fi/mobile network, and result. These checks require physical phones and have not been replaced by server unit tests.

## Setup and connection

- Register one parent and one child using the same HTTPS server; pair with the child code.
- Verify a wrong, expired, or previously consumed code fails.
- Verify the child sees the parent's device name and both sides report online only when connected.
- Leave either app before a session: verify the other phone reports it offline and new requests are unavailable.
- Return to the app and verify reconnection works. Reboot and force-stop must not start camera/microphone automatically.

## Camera and microphone

- On the child phone, review Permission setup. Grant selected camera/microphone/notification permissions and verify no capture begins during setup.
- Close and reopen the app; verify current Android grants are shown accurately. Start an approved camera/microphone session and verify already-granted runtime permissions are not requested again.
- Deny or revoke a permission in Android settings. Return to the app and verify its status updates and the affected feature cannot capture until permission is restored. Test notifications disabled globally and the sharing notification channel disabled separately.

- Request camera from the parent. Before child acceptance, verify the camera is not activated.
- Decline permission and decline the in-app request; verify capture never starts.
- Accept camera: verify moving video, front/back camera switch, privacy indicator and persistent Stop notification. Verify no microphone audio is sent in a camera-only session.
- Stop from the child, parent and notification separately; verify camera indicator turns off and parent video ends.
- Repeat for microphone: verify audio, Android microphone indicator and notification. Verify no camera capture.
- Deny notification permission on Android 13+: verify live sharing cannot start.
- Start a session and disconnect Wi-Fi or kill the parent app. Verify capture ends when the connection is detected lost (signaling heartbeat detection can take up to approximately 60 seconds). The local ten-minute ceiling must still stop capture if signaling remains unavailable.
- Verify natural timeout at ten minutes and no automatic restart.

## Screen

- Request screen, decline Android's capture consent, and verify no screen data arrives.
- Accept a fresh request and select one app where supported. Verify only the authorized content is shown and no audio is shared.
- Stop via Android's screen-sharing control and verify both sides end the session.
- Test rotation, Android's notification shade, app switching, screen lock, and secure-content blanking. Android/OEM versions can differ on screen-lock behavior; verify capture never resumes after a stopped projection without new consent.
- Repeat a new session; Android's capture consent must appear again.

## Family tools

- Share a battery-only report. Verify no app usage or location appears.
- Grant Usage access, opt into usage, share a report, and compare the approximate app totals with Android settings.
- Request location and decline. Verify no location is shared.
- Approve location with approximate permission; verify the map, denial path, disabled Location path and timeout.
- Check in and confirm; verify the parent receives the response once.
- Accept a focus reminder; verify the timer and that it is described as voluntary, with no false claim that apps are blocked.
- Send SOS with the parent connected; verify a prominent alert. Verify offline status makes delivery unavailable. Do not use this as a substitute for an emergency call.

## Access removal and different networks

- During a live session, unpair from either phone. Verify capture stops and old pairing codes cannot restore access.
- Remove a device in Settings; verify its previous bearer token is rejected by the server.
- Stop/restart the server; verify pair relationships persist, reports disappear and media sessions do not resume automatically.
- Test Wi-Fi-to-mobile and mobile-to-mobile after configuring TURN. Verify failed relay connectivity produces a useful error rather than an indefinite live status.
- For the cloud edition, turn off the original computer and repeat using different networks. Set `FORCE_RELAY=true` temporarily to verify a real TURN route, then restore the normal setting. A successful signaling health check alone does not validate media traversal.
- Verify registration fails with the wrong family access code and with more than two devices on the provided cloud configuration. Verify an APK with the cloud URL preconfigured opens setup without requiring users to enter an address.
- Test a release-signed APK against HTTPS; verify HTTP registration is rejected.

## App updates

- Install the update-enabled APK manually once over the existing installation and verify pairing remains.
- Check for a newer published release from both Parent and Child modes, including when the family server is offline.
- Download a compatible newer release; verify progress, cancellation, interrupted-download retry, and insufficient-storage handling.
- Attempt a checksum-mismatched, wrong-package and wrong-signing-key update in an isolated test release environment; verify none reaches installation.
- Tap Install, decline the Android unknown-app-source permission, and verify the app explains how to retry. Grant it and verify the system installer appears without downloading twice.
- Cancel the system installer, return to FamilyGuard, then tap Install again. Verify the update succeeds without clearing app storage, and the saved family registration is preserved.
- Attempt installation during live sharing; verify it is disabled until sharing ends.
- Reopen the updated version and verify it reports the installed version and does not offer the same version again.

## Visible automatic reconnect

- With both apps open, stop the server or disconnect a phone's network. Verify the retry countdown increases up to 30 seconds and status returns to Connected after recovery.
- Pause the connection during a retry. Verify no new connection is attempted until Connect now or automatic reconnect is enabled again.
- Background the app while a retry is pending. Verify retries pause; reopen with auto reconnect enabled and verify a fresh connection attempt.
- Disconnect during camera, microphone and screen sharing. Verify capture stops and does not resume after reconnection until a new request is approved.
- Remove a device registration on the server while its app is open. Verify rejected authentication stops repeated attempts and the UI explains the rejected registration.

Do not mark hardware scenarios as passed until observed on both actual devices.
