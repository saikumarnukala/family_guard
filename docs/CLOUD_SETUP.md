# FamilyGuard across different networks

This setup removes the local computer from everyday use. It does not eliminate the need for an online backend and media relay. After setup, the parent and child use their apps from different Wi-Fi or mobile networks, subject to internet connectivity and network restrictions. No product can guarantee connectivity through every firewall or carrier outage.

```text
Parent app <-- HTTPS/WSS --> Family cloud service <-- HTTPS/WSS --> Child app
     |                                                               |
     +-------------- encrypted WebRTC / TURN relay ------------------+
```

The cloud service handles device pairing and signaling. The TURN relay carries encrypted media when a direct connection is unavailable. WebRTC's [official TURN guide](https://webrtc.org/getting-started/turn-server) explains why direct connections often need a relay.

## Prepared deployment

- [Render blueprint](../render.yaml): one always-on Node service, managed HTTPS/WSS endpoint, and a 1 GB persistent disk for the device registry. A custom domain is optional because the provider supplies a service address. The selected service and disk are paid resources; check the dashboard's charges before creating them.
- [Cloudflare TURN integration](../server/src/ice.mjs): the backend requests one-hour credentials and provides only those temporary credentials to phones during an approved live session. The provider's permanent API secret never goes into the APK.
- [Dockerfile](../server/Dockerfile): an alternative for an existing container host. That host must supply HTTPS/WSS, a writable persistent volume at `/app/data`, and the same environment variables. Docker deployment has not been exercised in this workspace.

The code is prepared; **no online deployment, cloud account or provider credentials have been created by this project**. Do not interpret a successful Android build or mocked integration test as proof of a working internet media connection.

## One-time setup

1. Create or use a Cloudflare account. In Realtime TURN, create a TURN key and obtain its key ID and API token. Follow [Cloudflare's credential-generation guide](https://developers.cloudflare.com/realtime/turn/generate-credentials/). Check current relay usage/billing terms in the provider dashboard. Keep the permanent token private.
2. Put this repository in your own private Git repository. Do not commit device data, `.env` files, APK signing keys or provider tokens; the supplied ignore rules cover these common paths.
3. In Render, create a **Blueprint** from that repository, selecting the root `render.yaml`. Review the proposed always-on service and disk charges. Supply `CLOUDFLARE_TURN_KEY_ID` and `CLOUDFLARE_TURN_API_TOKEN` in the dashboard when prompted.
4. Deploy one instance. The blueprint sets `HOST=0.0.0.0`, uses the provider's assigned `PORT`, and stores the device registry at `/var/data/familyguard/devices.json`. Keep the disk across deployments. Do not scale to multiple instances: active pairing codes, sessions and socket routing are in memory.
5. Copy the resulting HTTPS service address. Opening `https://YOUR-SERVICE.onrender.com/health` should return `{"status":"ok"}`. This checks the signaling process only; it does not validate the external TURN credentials or phone connectivity.
6. In the service's environment settings, reveal and copy `ENROLLMENT_CODE` to the family members setting up the two phones. Render generates this random registration secret. `MAX_DEVICES=2` limits this deployment to one parent and one child phone. The code is needed only during registration; save it securely for replacement devices.
7. Build the APK using the cloud address:

   ```powershell
   powershell.exe -NoProfile -ExecutionPolicy Bypass -File scripts/build-android.ps1 -ServerUrl https://YOUR-SERVICE.onrender.com
   ```

   The address must be an HTTPS origin without a path. This embeds the public address only, **not** the enrollment code or a provider secret. Install the resulting APK on both phones. The default connection is now supplied by the APK, so users only choose a role, enter their phone name and family access code, and pair with the child's generated 8-digit code.
8. For long-term use, create a release-signed APK using the same public `familyServerUrl` Gradle property or `FAMILY_SERVER_URL` environment variable. Preserve your release signing key for future updates. The automated script currently produces a debug APK for testing.

[Render Blueprints](https://render.com/docs/blueprint-spec) describe the configuration format. [Persistent disks](https://render.com/docs/disks) are required because the default deployment filesystem is ephemeral. [WebSocket support](https://render.com/docs/websocket) covers TLS and connection interruptions.

## Moving phones that were paired to your computer

Installing an APK update does not replace a saved device registration or silently move a family to another server.

1. While the old server is reachable, open Settings on each phone and select **Remove this device and reset setup**. This revokes the old credential.
2. Install the APK configured with the cloud URL, then register and pair both phones again. If the old server is no longer available, Android's **App info → Storage → Clear storage** resets the local registration. In that case, the old server's registration remains until it is removed there; clearing storage alone is not server-side revocation.
3. After both phones are paired to the cloud, the computer's old server can be stopped.

If a phone is lost and the two-device limit prevents replacement, remove/revoke its registration on the backend first. Clearing the entire cloud registry invalidates both devices and requires fresh setup. Do not delete the persistent disk as routine maintenance.

## Prove that the setup works without your computer

1. Turn off your computer and put the parent on one network and the child on another (for example, two different mobile carriers or home Wi-Fi versus mobile data).
2. Keep both apps open. Verify pairing/status, check-in, and child-approved location sharing.
3. Test approved camera, microphone and screen sessions. Check that Stop on either phone ends capture and that disconnecting ends sharing.
4. Temporarily set `FORCE_RELAY=true` in the cloud service environment and redeploy. This makes both clients require a TURN connection, avoiding a misleading test that succeeds only through a direct route. A provider outage or invalid key must report a relay error rather than silently falling back to STUN.
5. After successfully testing all media modes through the relay, remove `FORCE_RELAY` or set it to `false` to allow efficient direct connections when possible.

Force-relay mode exercises real provider bandwidth and can incur usage charges. Automated tests use mocks and cannot replace these phone tests.

## Operational boundaries

- Both apps still need to be open and connected to receive new requests. Cloud hosting does not add push notifications or unattended camera/screen capture. The child's approval and visible sharing notification remain required.
- Active live sessions end on disconnect and do not silently resume after redeployments or network switches. Reopen/reconnect and send a fresh sharing request.
- `REQUIRE_TURN=true` makes missing relay configuration fail at startup. Invalid credentials detected during a session return a clear error. `/health` is not a TURN connectivity test.
- Do not configure both Cloudflare TURN and `TURN_URL`/`TURN_SECRET`; use one provider. Existing coturn setups remain supported.
- Registration and pairing attempts are rate limited. Behind the managed proxy, requests can share an IP rate bucket. This is deliberately sized for one family, not a multi-tenant service.
- Revoke/rotate the provider API token if it is exposed. Changing `ENROLLMENT_CODE` prevents new registrations with the old code; it does not revoke already registered phones.
- Child-approved report data remains in memory only. The cloud disk holds device names, token hashes and pairing relationships. The app and server do not record media.
