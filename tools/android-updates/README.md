# Android and Android TV update channels

The existing Windows publisher gains two private stores, `android` and `android-tv`. Each has its own current manifest, archive, staged files, and Telegram confirmations. The mobile app uses standard Android installer consent. It accepts a universal APK with its own package, matching signing certificate and a higher Android package versionCode. The manifest uses the **APK** versionCode (including the distribution offset), not the internal backend protocol version. These channels are for the directly distributed com.skryon.shield APK.

## Staging

Apply `platforms.patch` at the root of the Windows source checkout against its staged publisher modules and ReleaseManifestTool. Review the diff against the deployed modules before any rollout. Keep the existing Windows directories and routes. The existing read-only update service needs GET/HEAD forwarding for /v1/android/ and /v1/android-tv/. Under its existing private store provision android/archive and android-tv/archive with the same publisher/read-only API permissions as the Windows archive. Register the updated release routes in the existing admin bot. Each Android channel defaults to staging only. Its own publication switch is SKRYON_ANDROID_PUBLISH_ENABLED or SKRYON_ANDROID_TV_PUBLISH_ENABLED. No second poller or public upload endpoint is needed.

## Preparing a future release

Use the existing application signing identity to build the universal release APK. On the Windows publisher PC run the following separately for each desired channel with Python 3.11+ and the local Android SDK build-tools. The existing non-exportable ECDSA publisher key signs the manifest and optionally authorizes critical mode.

```powershell
python prepare.py <signed-universal.apk> android --sdk-tools <build-tools-directory> --signer <ReleaseManifestTool-directory> --output <new-folder> --allow-critical
```

Replace android with android-tv for TV. Each output contains a signed JSON and 18 MiB parts for the same Telegram bot. The bot selects the channel from the filename and checks the signed channel and hash. Android and TV signatures cannot be replayed against each other or Windows. A normal release can be escalated for the same APK only if the offline publisher authorized it. Preparing files does not publish them.

## Rollback

Before deployment, revert the draft branch and companion patch. After distributing an APK, use a higher versionCode signed with the same application identity for a corrective release. A device that already accepted a signed critical requirement keeps its floor until installation of a satisfying build.
