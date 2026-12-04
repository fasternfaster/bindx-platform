# BindX Releases

BindX distributes three primary Android applications:

1. **BindX (`org.bindx.runtime`)** — Local AI inference daemon (`bindx-service`).
2. **BindX Manager (`org.bindx.manager`)** — Model catalog, downloads, benchmarking, and Web API bridge (`bindx-ui`).
3. **Spoke Chat (`org.bindx.chat`)** — Reference local chat & voice client (`apps/spoke-chat`).

*(Also built in releases: Sample Smart Notes `org.bindx.notes`.)*

## Why Model Weights Are Not Bundled

Model weights (GGUF, LiteRT `.litertlm`, QNN diffusion context binaries, Whisper, Piper/Kokoro TTS) range from hundreds of megabytes to multiple gigabytes and carry their own upstream licenses. Install **BindX** and **BindX Manager** first, then download models inside BindX Manager or point BindX at a local model folder.

## Release Signing

Release builds (`assembleRelease` / `bundleRelease`) read signing credentials from:

- **GitHub Actions (`release-stable.yml`):** `BINDX_RELEASE_KEYSTORE_BASE64`, `BINDX_RELEASE_STORE_PASSWORD`, `BINDX_RELEASE_KEY_ALIAS`, and `BINDX_RELEASE_KEY_PASSWORD` repository secrets.
- **Local builds:** Untracked `keystore/release.properties` (with `storeFile`, `storePassword`, `keyAlias`, `keyPassword`) or the `BINDX_RELEASE_*` environment variables.

## Google Play Publishing

`:bindx-service` (`org.bindx.runtime`), `:bindx-ui` (`org.bindx.manager`), and `:apps:spoke-chat` (`org.bindx.chat`) apply `gradle/play-publishing.gradle` (`com.github.triplet.play` 3.13.0) to upload signed `.aab` bundles directly to Google Play:

- **Credentials:** Untracked `keystore/play-service-account.json` for local CLI uploads, or `ANDROID_PUBLISHER_CREDENTIALS` (raw JSON contents) in CI. When neither is present, the plugin is skipped so contributor builds stay green.
- **Defaults:** Uploads Android App Bundles (`defaultToAppBundles = true`) to the `internal` track.
- **Usage:** Bump `versionCode` in the target module(s) and run:
  - `./gradlew :apps:spoke-chat:publishReleaseBundle`
  - `./gradlew :bindx-ui:publishReleaseBundle`
  - `./gradlew :bindx-service:publishReleaseBundle`
  - Or `./gradlew publishReleaseBundle` to build and publish all three.
- **Overrides:** Pass `--track=<track>` (e.g., `alpha`, `beta`, `production`) or `--release-status=draft` (needed if an app is still in `(unreviewed)` draft state on Play Console).

## In-App Update Checks & About Card

- **Startup update prompt (`AppUpdateCheckPrompt` in `:bindx-common`):** On launch, `:bindx-service`, `:bindx-ui`, and `:apps:spoke-chat` query Google Play over local Binder IPC (zero `INTERNET` permission) via `play-app-update-ktx`. When a newer Play release is available, the app shows an update prompt using the Flexible In-App Update flow (falling back to the Play Store listing) with a **24-hour** dismissal snooze.
- **Background hub update check (`HubUpdateNotifier` in `:bindx-service`):** Because `BindX` (`org.bindx.runtime`) usually runs headless, `BindXService.onBind` triggers a rate-limited Play update check at most once every **6 hours** (respecting the 24-hour dismissal snooze). When an update is available, it posts a dismissible notification on the `App Updates` channel that opens `BindX` directly into the update prompt—requiring no AIDL or spoke-app changes.
- **About & legal docs (`BindXAboutCard` / `BindXLegalDocs` in `:bindx-common`):** Each app's settings card displays `"About <app name>"`, the installed `versionName (versionCode)`, and offline in-app dialogs for Privacy policy, Terms of use, Disclaimer, and Open Source Licenses.
