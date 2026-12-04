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
