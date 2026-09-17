# Phone downloads: Alpha & Stable APKs

Sideload AI Hub builds from **GitHub Releases** (private repo — stay logged into GitHub on the phone browser).

Models (GGUF, etc.) are **not** attached to Releases. Push models separately; see [DEVICE_DEPLOY.md](DEVICE_DEPLOY.md).

## Alpha (rolling)

- **When:** Every push/merge to `master`/`main`, or **Actions → Release Alpha APKs → Run workflow**. Prefer feature branches for incremental work; merging to `master` cuts Alpha.
- **Where:** Releases → **Alpha (rolling)** (prerelease, tag `alpha`).
- **Assets** (same names each time — soft-replaced). Current iteration focus is **two APKs**:
  1. `ai-hub-daemon-alpha-debug.apk` — **AI Hub daemon** (`com.aihub.daemon`) ← start here
  2. `sample-spoke-chat-alpha-debug.apk` — **Sample Spoke Chat** (`io.aihub.sample.chat`) ← primary sample

AI Model Manager and Sample Smart Notes are temporarily **not** built or published in Alpha (or Build & Test). Longer-term: path filters / a setting for which apps build.

Use Alpha for day-to-day iteration on the daemon + Spoke Chat.

## Stable (versioned)

- **When:** Push a tag `v*` (e.g. `git tag v1.0.0 && git push origin v1.0.0`), or **Actions → Release Stable APKs → Run workflow** with version `v1.0.0`.
- **Where:** Releases → **Stable vX.Y.Z** (latest non-prerelease).
- **Assets** (version in the filename), e.g.:
  1. `ai-hub-daemon-v1.0.0-debug.apk`
  2. `sample-spoke-chat-v1.0.0-debug.apk`
  3. `ai-model-manager-v1.0.0-debug.apk`
  4. `sample-smart-notes-v1.0.0-debug.apk`

Maven Central SDK publish (`publish-sdk.yml`) is **manual only** (Actions → Publish Client SDK to Maven Central) and does **not** run when you cut Alpha or Stable APK Releases.


## Shared debug signing (Alpha / local)

Alpha and Stable APK workflows currently publish **debug** builds. Those APKs — and local
`./gradlew assembleDebug` — are signed with the **shared debug keystore** in `keystore/`
so GitHub Actions, Lev_minisforum, and assistant VMs produce the same signing certificate.

- Details: [`keystore/README.md`](../keystore/README.md) and [DEVICE_DEPLOY.md](DEVICE_DEPLOY.md#shared-debug-signing).
- **One-time**: if you previously installed APKs signed with a different debug key, uninstall
  those packages on the phone once, then install the new Alpha APKs; subsequent updates work.
- **DEBUG ONLY for Play** — this is not a Play Store / Maven Central upload key.
- Local `assembleRelease` for Hub + Spoke Chat is also signed with this same keystore
  so `adb install -r` works over Alpha/debug. Prefer that for physical-phone sideload
  when you want a non-debuggable APK. CI Alpha/Stable workflows still publish debug APKs.

## Phone install (quick)

1. On the phone, open the repo in a browser **while logged into GitHub**.
2. **Releases** → pick **Alpha (rolling)** or a **Stable v\*** release.
3. For **Alpha**, download the two APKs (daemon + Spoke Chat). Stable may still list all four.
4. Install (enable install from browser / unknown sources if prompted).
5. Launch **AI Hub** first, then **Spoke Chat**.

For USB/`adb` install paths, see [DEVICE_DEPLOY.md](DEVICE_DEPLOY.md).
