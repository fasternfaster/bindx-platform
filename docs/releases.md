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
