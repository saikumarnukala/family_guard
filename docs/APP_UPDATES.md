# Updating FamilyGuard from either phone

Starting with version 0.3.0, both Parent and Child modes include **App updates** above setup/the dashboard. This works independently of the family server.

1. Open FamilyGuard and tap **Check** in App updates. The app also checks when opened, at most once every six hours per app process.
2. If a newer published release is available, review the notes and tap **Download update**. Progress and Cancel are shown. Keep the app open until downloading finishes; a process restart may require downloading again.
3. Tap **Install update**. If Android opens **Install unknown apps**, enable **Allow from this source** for FamilyGuard and return to the app. Android then shows its installation confirmation.
4. Confirm the update. Android closes the old version during installation; reopen FamilyGuard afterward. Existing registration/pairing remains in app storage when updating with the same signing key. Do not uninstall or clear storage to perform an update.

An APK with this update feature must be installed once using the current manual method. Older APKs cannot acquire an update button until they are updated. Neither silent installation nor remote installation on the other phone is included. Stop live sharing before installing. APK installation must be confirmed separately on each phone.

## Trust and installation checks

- Only published, non-prerelease GitHub releases from `saikumarnukala/family_guard` are considered. No GitHub token is stored in the APK. The repository and assets must be publicly readable for the current updater.
- A release must contain `familyguard.apk` and `update.json`. Tag names use `vMAJOR.MINOR.PATCH`.
- Download size is capped, metadata and APK sizes must agree, and the app checks SHA-256 against the manifest (and GitHub's asset digest when present).
- The APK must use application ID `family.guard`, have the declared newer version, support the current phone, and use exactly the same signing certificates as the installed app. Android also verifies signing compatibility before installation.
- The verified APK is stored only in the app's update cache and exposed to the Android installer through a read-only content URI grant. An interrupted/invalid download is discarded. A cached APK is checked again before every installation attempt.
- Updates do not change the camera, microphone or screen-sharing consent requirements.

## Publishing the next update

Use the same signing key for every build in an update channel. The current sideload evaluation APKs use this computer's Android debug key. A debug build produced on another computer usually uses a different key and **will be rejected**. A release-signed channel needs its own stable private key. Switching from debug to release signing requires separate migration; do not instruct users to uninstall as an ordinary update step.

1. Increase `versionCode` and `versionName` in [the Android build configuration](../app/build.gradle.kts). The code must increase; the name and release tag must match.
2. Build with the existing family cloud URL and the original signing key:

   ```powershell
   powershell.exe -NoProfile -ExecutionPolicy Bypass -File scripts/build-android.ps1 -ServerUrl https://YOUR-SERVICE.onrender.com
   ```

   For the original local-server test setup, omit `-ServerUrl`. Installing an update keeps the registered server address already saved on a phone.
3. Commit and push the source to your GitHub repository.
4. Write short release notes to a UTF-8 text file, then publish:

   ```powershell
   powershell.exe -NoProfile -ExecutionPolicy Bypass -File scripts/publish-update.ps1 -NotesFile docs/releases/0.3.0.txt
   ```

   The publisher uses your Git credential helper or `GH_TOKEN`/`GITHUB_TOKEN` from the current shell, verifies the APK's Android signature, derives version/size/checksum from the actual APK, creates a draft release, uploads both assets, and publishes it. It never places authentication secrets in the release or APK. If upload fails, inspect/delete the incomplete draft in GitHub before retrying. Do not reuse a version tag or overwrite an existing public update.

The current debug output is the publisher's default APK input. For a release-signed APK, pass `-ApkPath` pointing to that signed file. Test both an upgrade and a cancelled installation on physical phones before relying on the channel.
