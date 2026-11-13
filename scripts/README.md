# Repository scripts

These scripts are operational helpers for BindX development, testing, and documentation. Run PowerShell scripts from the repository root with `powershell -ExecutionPolicy Bypass -File .\scripts\<name>.ps1`; run Python scripts with `python .\scripts\<name>.py`.

- `benchmark_stt_models.ps1` - Benchmarks candidate Sherpa-ONNX streaming speech-to-text models on an Android device or emulator.
- `bundle_docs.py` - Bundles repository Markdown documentation and generates stable document identifiers/links.
- `check_ipc_pairing.py` - Fails when a `*.Stub` implementation does not override exactly what the AIDL declares, and prints the `bindx-platform` ↔ `bindx-open` pair. The composite build has no gitlink, so this is what catches a one-sided push (`INFRA-04`, `TC-INF-004`); run from a checkout with `../bindx-open` beside it.
- `check_native_pins.py` - `TC-INF-004` reachability: for every `.gitmodules` entry, `git ls-remote <url> refs/heads/<branch>` must return the commit `git ls-tree HEAD <path>` records, with no uninitialized or drifted submodule. `--allow-uninitialized` is for a checkout that cannot fetch the pin.
- `deploy_16kb_apk.ps1` - Builds, verifies, and optionally installs APKs with Android 16 KB page/alignment checks.
- `find_large_files.ps1` - Reports oversized first-party Kotlin, Java, and native source files for refactor hygiene; use `-Threshold` and optional `-OutFile`.
- `fetch_native_prerequisites.py` - Installs the class-2 native prebuilts listed in `bindx-service/src/main/cpp/native_prerequisites.json` from their pinned URLs (verifying archive, member, and final digests) and verifies the licensed class-1 files without ever downloading them. `--check` writes nothing and exits non-zero on drift.
- `migrate_manifest_to_bindx.ps1` - Inspects `/sdcard/Documents/LLM Models/` on connected ADB devices and renames existing `manifest.json` files to `bindx.json`. Default dry-run mode; requires `-Execute` or interactive prompt to rename.
- **Spotless + ktlint (INFRA-06):** not a `scripts/` helper — from repo root: `./gradlew spotlessCheck` / `./gradlew spotlessApply` (Windows: `gradlew.bat …`). First-party `*.kt` / `*.gradle.kts` only; same submodule/vendored excludes as CPD (see AGENTS.md Code hygiene).
- **CPD (Copy-Paste Detector, INFRA-11):** not a `scripts/` helper — run from repo root via Gradle:
  - `./gradlew cpdCheck` (Windows: `gradlew.bat cpdCheck`) — PMD CPD on first-party Kotlin plus `cpdJavaCheck` for Java; Spotless-aligned excludes (submodules, qnn, sherpa, whisper, llama.cpp, stable-diffusion.cpp, build, .cxx, generated, third_party).
  - Reports: `build/reports/cpd/` (text + XML). `ignoreFailures` is on for the baseline; tighten when wiring CI.
  - Baseline sample (2026-09-29): 28 Kotlin hits; largest were WAV-header clone (`PiperTtsEngine`/`AuditRetention`) and image-fullscreen UI clone (`ImageActionHelper`/`InspectorRichMediaFullscreen`).
  - SonarQube duplication is separate (needs SonarScanner + quality profile with duplication enabled and Kotlin coverage); CPD is the local/CI clone detector — see `docs/TESTING.md`.
- `pull_voice_capture.ps1` - Pulls Spoke Chat `voice_capture` dumps from an Android device for offline tuning.
- `sync_trace_badges.py` - Synchronizes status and verification badges across traceability/specification documentation.
- `test_audio_stream.ps1` - Runs the on-device streaming STT audio-chunk, partial-token, transcript, and audit-retention integration test.
- `test_auth.ps1` - Launches `test_suite.ps1` for the zero-trust app authorization scenario.
- `test_e2e.ps1` - Runs the ADB-driven end-to-end Android test flow and captures screenshots/report artifacts.
- `test_indicator.ps1` - Launches `test_suite.ps1` for the indicator/UI scenario.
- `test_llm.ps1` - Launches `test_suite.ps1` for the on-device LLM inference scenario.
- `test_privacy.ps1` - Launches `test_suite.ps1` for the audio privacy/degradation scenario.
- `test_sprint5_ipc.ps1` - Verifies Sprint 5 IPC token streaming, drain/error framing, death handling, and low-memory evidence.
- `test_sprint6_sd.ps1` - Verifies Sprint 6 on-device image inference on the QNN engine: PNG delivery, memory, and staging behavior.
- `test_stt.ps1` - Runs Hub or Spoke Chat Whisper speech-to-text integration checks on an Android device.
- `test_suite.ps1` - Runs the deterministic ADB integration scenarios and writes screenshots plus a Markdown report.
- `test_tts.ps1` - Launches `test_suite.ps1` for the text-to-speech scenario.
- `test_upgrade.ps1` - Launches `test_suite.ps1` for the upgrade scenario.
- `verify_tts_stt.py` - Performs an offline Piper/Vosk TTS-to-STT round-trip check and reports recognition quality.
