# Specification: Infrastructure & Hygiene (`INFRA`)

Build, CI and sideload workflows, dependency governance, toolchain decoupling, and recurring codebase hygiene sweeps (formatting, KDoc, dead code, duplication, coverage).

## INFRA-01 Build, CI & Sideload Workflows
###### req-infra-01
[![](https://img.shields.io/badge/-Shipped-2ea44f)](../TRACE.md#req-infra-01) ![](https://img.shields.io/badge/-CI%20Suite-2ea44f)
**Tests:** [`TC-INF-001`](../TESTING.md#7-infrastructure--hygiene-test-cases-inf)
**Notes:** Alpha/Stable APK workflows, shared debug[cite: [6](../TRACE.md#cite-6)]
**Cites:** [cite: [5](../TRACE.md#cite-5), [6](../TRACE.md#cite-6), [9](../TRACE.md#cite-9)]
Build, CI & Sideload Workflows (Rolling Alpha APKs for daemon + Spoke Chat, versioned Stable APKs for all 4 apps, shared debug signing for sideload builds, re-enabling Manager and Smart Notes in CI)[cite: [5](../TRACE.md#cite-5), [6](../TRACE.md#cite-6), [9](../TRACE.md#cite-9)].
**Summary:** Build, CI & Sideload Distribution

---

## INFRA-02 Codebase Hygiene & Canonical Identifier Standardization
###### req-infra-02
[![](https://img.shields.io/badge/-Shipped-2ea44f)](../TRACE.md#req-infra-02) ![](https://img.shields.io/badge/-CI%20Suite-2ea44f)
**Tests:** [`TC-INF-002`](../TESTING.md#7-infrastructure--hygiene-test-cases-inf)
**Notes:** Purged legacy `ai_hub` references; standardized directly to canonical `bindx_*`[cite: [5](../TRACE.md#cite-5)]
**Cites:** [cite: [5](../TRACE.md#cite-5), [6](../TRACE.md#cite-6)]
Codebase Hygiene & Canonical Identifier Standardization (all legacy `ai_hub` identifiers, databases `bindx.db`, SharedPreferences keys `bindx_prefs`, `bindx_model_display_names`, `bindx_model_classifications`, notification channels `bindx_*`, and encrypted vaults `bindx_vault` fully standardized to canonical `bindx` naming)[cite: [5](../TRACE.md#cite-5), [6](../TRACE.md#cite-6)].
**Summary:** Codebase Hygiene & Identifier Scrub

---

## INFRA-03 Large Source File Audit & Focused Split Refactor
###### req-infra-03
[![](https://img.shields.io/badge/-In%20Progress-dbab09)](../TRACE.md#req-infra-03) ![](https://img.shields.io/badge/-Unverified-cf222e)
**Tests:** [`TC-INF-003`](../TESTING.md#7-infrastructure--hygiene-test-cases-inf)
**Notes:** Sprint 26 closed the approved over-2000 splits. ChatViewModel remains 1051 lines. LiteRtLlmEngine is 1026 and was left off that split list. AudioAssistant stays paused. Manager stays parked.
Large Source File Audit & Focused Split Refactor (inventory Kotlin/Java/C++ by line count; prioritize oversized modules for decomposition into smaller single-responsibility files).

### INFRA-03.1 Repo Line-Count Inventory
###### req-infra-03-1
[![](https://img.shields.io/badge/-Future-6e7681)](../TRACE.md#req-infra-03-1) ![](https://img.shields.io/badge/-Unverified-cf222e)
**Tests:** [`TC-INF-003`](../TESTING.md#7-infrastructure--hygiene-test-cases-inf)
**Notes:** Rank source files by LOC; exclude build/
Repo Line-Count Inventory (Kotlin/Java/C++/Gradle).

### INFRA-03.2 Refactor Priority Queue for Oversized Modules
###### req-infra-03-2
[![](https://img.shields.io/badge/-In%20Progress-dbab09)](../TRACE.md#req-infra-03-2) ![](https://img.shields.io/badge/-Unverified-cf222e)
**Tests:** [`TC-INF-003`](../TESTING.md#7-infrastructure--hygiene-test-cases-inf)
**Notes:** SafModelLoader + ModelTuningSheet splits landed. AudioAssistant paused after VoiceTestHarness. Manager parked. Sprint 26 extracted ChatViewModel's shared reply and residency read; the file remains 1051 lines.
Refactor Priority Queue for Oversized Modules.

---

## INFRA-04 Submodule Governance & CI/CD Regression Gate
###### req-infra-04
[![](https://img.shields.io/badge/-Shipped-2ea44f)](../TRACE.md#req-infra-04) ![](https://img.shields.io/badge/-Manual%20Test-e3b341)
**Tests:** [`TC-INF-004`](../TESTING.md#7-infrastructure--hygiene-test-cases-inf)
**Notes:** `bindx-open.rev` pins and enforces the sibling commit (`scripts/check_ipc_pairing.py`, `settings.gradle.kts`, `build-test.yml`, `CONTRIBUTING.md`), and `scripts/check_native_pins.py` verifies `llama.cpp` = `fasternfaster/llama.cpp` `bindx/qwen4-v1.1.1`. Clean GitHub clone verified (2026-11-21): platform `b5286440` ↔ `bindx-open` `86e60ee` + `llama.cpp` `d3b6c494d` built end-to-end (`./gradlew assembleDebug` + `checkNativeLibrarySet`) using only `CONTRIBUTING.md` + `qnn/README.md`.
**Summary:** Submodule & Dependency Upgrade Governance
*   **Submodule Governance & CI/CD Regression Gate ([`INFRA-04`](#req-infra-04)):** Upstream native submodules (`llama.cpp`) are strictly pinned to commits verified on physical hardware. Periodic dependency upgrades are explicitly deferred until automated CI/CD build matrices and emulator/device regression suites are in place to validate native ABI, shader compilation, and memory alignment stability before bumping pointers.
*   **A Pin Must Be Fetchable ([`INFRA-04`](#req-infra-04)):** A gitlink is only a pin when the URL `.gitmodules` names for that path **holds a ref on it**. Mere fetchability proves nothing: GitHub answers a fetch for any object in the fork network, so a pin can be pulled from an upstream URL that has no ref pointing at it, and the build looks healthy while depending on somebody's personal fork. For every native submodule the recorded commit is the tip or an ancestor of a named branch or tag on the declared remote, no tree the product needs rests on a detached HEAD, and `git submodule update --init --recursive` completes against declared URLs alone. Where BindX carries first-party native patches, `.gitmodules` names the **BindX fork** as the checkout source and lists upstream as a fetch-only second remote for rebasing. The authoritative branch, not a personal working copy, is what the gitlink points at. A **licensed third-party SDK is not a pin and its absence is not a divergence**: the Qualcomm QAIRT headers and libraries under `bindx-service/src/main/cpp/qnn/` are gitignored and must never be vendored or published, so a clean clone is expected to stop at the prerequisite check in `cpp/cmake/BindxNativePrerequisites.cmake` until a developer supplies that SDK per `qnn/README.md`. Two gitignored trees carry them, and a clean clone needs both before any native target builds: `bindx-service/src/main/cpp/qnn/include/` (the QAIRT headers) and `bindx-service/src/main/jniLibs/` (the QAIRT runtime libraries for arm64 and the Sherpa C-API prebuilt; `libonnxruntime.so` is not here, Gradle extracts it from the AAR, and `libbindx_whisper.so` is build output). The prerequisite check fails on the first naming class 1, the path, the version, and `qnn/README.md`, and on the second naming the file, its class, and `python scripts/fetch_native_prerequisites.py`. Both are setup prerequisites on the same footing as the NDK or Android SDK, recorded here precisely so neither is ever re-opened as a reproducibility gap, and so the next person reads a named setup step instead of a build defect. Verifying a pin means `git submodule status` shows no uninitialized or drifted entry and `git ls-remote <url> <branch>` from `.gitmodules` returns exactly the commit in `git ls-tree HEAD <path>`, before and after [`TC-INF-004`](../TESTING.md#7-infrastructure--hygiene-test-cases-inf).
*   **Composite-Build Siblings Are Pinned Too ([`INFRA-04`](#req-infra-04)):** `:bindx-service` compiles against `bindx-open` through `includeBuild("../bindx-open")` (`settings.gradle.kts`). `bindx-open.rev` pins the exact `bindx-open` commit `bindx-platform` builds against, enforced by `scripts/check_ipc_pairing.py`, warned in `settings.gradle.kts`, and checked out in `.github/workflows/build-test.yml` and `CONTRIBUTING.md`. `bindx-open` `master` is pushed **before** any platform commit starts depending on a new IPC or SDK symbol. **Verified clean clone (2026-11-21):** platform `b5286440` ↔ `bindx-open` `86e60ee` + `llama.cpp` `d3b6c494d`.
*   **Native Pin Record ([`INFRA-04`](#req-infra-04)):** The gitlink in the parent tree is the single source of truth for the exact commit; this record states where each pin comes from and what it takes to rebuild it. Checked 2026-12-08.
    *   **`bindx-service/src/main/cpp/llama.cpp`:** the authoritative source is `https://github.com/fasternfaster/llama.cpp`, branch **`bindx/qwen4-v1.1.1`**, based on upstream **`v1.1.1`** (`1579b0254`). The recorded patch list below is still the delta from `171527522` (2026-11-26). Upstream `ggerganov/llama.cpp` stays a fetch-only second remote for rebasing and is never the checkout source. The base is a floor and not a preference: the LFM3-Audio / LFM3-Omni speech and vision path needs **`b11960` (`v0.8.0`) or newer**, so this tree never downgrades below it ([`ENG-01.2`](SPEC_ENG.md#req-eng-01-2)). Native `spark2_5` support (`Spark-X2.5` and `Spark-X2.6-4B`) is included from upstream (`b10828`+). First-party and forked patch differences over mainline `llama.cpp` (`origin/master` at `171527522`):
        1. `50bc89939` — Gemma 4 turn-delimiter chat template support (`src/llama-chat.h`, `src/llama-chat.cpp`).
        2. `e824537c1` — `PTQ1_0` ternary quantization (GGML type 143, group 128) across `ggml` core/CPU/Metal/SYCL, `llama-model-loader.cpp`, `llama-quant.cpp`, `gguf-py`, `quantize.cpp`, and quant tests.
        3. `cf50d87c3` — ARM NEON + `i8mm` (`vmmlaq_s32`) vectorized `vec_dot` kernel for `PTQ1_0` (`ggml/src/ggml-cpu/arch/arm/quants.c`, `ggml-cpu.c`, `arch-fallback.h`).
        4. `55efe67d8` — OpenCL Flash-Attention program cache and work-group rejection tracking (`ggml-opencl.cpp`) plus `mtmd` skip-audio lazy audio encoder (`tools/mtmd`).
        5. `b9aba1446` — LFM3 speech-out Hexagon depthformer hook, Q8 CPU feedback path (`tools/mtmd`), and Adreno 830 `Q6_K` tiled GEMM / Flash-Attention fixes (`ggml-opencl.cpp`, `gemm_noshuffle_q6_k_f32_tiled.cl`).
        6. `c924e0f16` — `architecture.audio_stream` capability metadata and LFM3-Omni ASR prompt fallback (`tools/mtmd`, `tools/server`).
        7. `9b0211ead` — Adreno OpenCL heavy-graph pacing (80 ms) and low-priority queue request (`ggml-opencl.cpp`).
        8. `c40e70f06` — `mtmd` zero-copy `fd:<n>` projector loading (`tools/mtmd/mtmd-impl.h`, `mtmd-model.cpp`, `mtmd.cpp`).
        9. `5a7bd16d9` — OpenCL lazy-init `backend_ctx` in buffer-type queries (`ggml-opencl.cpp`).
        10. `54614bf16` and `65b732198` on `bindx/qwen4-v1.1.1` — Microsoft Aion (`aion` / `AionInstructForCausalLM`, `LLM_ARCH_AION`) architecture support (`src/llama-arch.h`, `src/llama-arch.cpp`, `src/llama-model.cpp`, `src/models/models.h`, `src/models/aion.cpp`, `tests/test-llama-archs.cpp`): pre-norm RMSNorm, GQA with per-head Q/K RMSNorm, SwiGLU, tied embeddings, irregular per-layer SWA/full-attention (`build_attn_inp_kv_iswa()`), and per-layer-type RoPE (`LLAMA_ROPE_TYPE_NEOX`: YaRN on full-attention layers, plain RoPE on SWA layers).
    *   **Retired 2026-11-13 — `stable-diffusion.cpp` and its nested `ggml`:** both left the build with the Vulkan image engine ([`INFRA-10`](#req-infra-10)): the gitlinks, the `.gitmodules` entries, `sd_jni.cpp`, `cpp/sd_jni/`, the `bindx.buildSd` flag, and the packaging rule around it are gone. The published forks stay where they are — `fasternfaster/stable-diffusion.cpp` branch `bindx/sd-core-logging` at `306300edfaf3` and `fasternfaster/ggml` branch `bindx/vulkan-qualcomm-android` at `3fb5f416`, whose only BindX work was the Vulkan Qualcomm qualification tip — so the engine can be reinstated from those branches with nothing to rescue. One thing did survive the split: the QNN CLIP tokenizer needs the generated CLIP merges table, so `src/tokenizers/vocab/clip_merges.hpp` is **vendored** at `bindx-service/src/main/cpp/qnn/clip_merges.hpp` (2.6 MB, MIT, leejet) and `qnn/clip_tokenizer_fast.hpp` includes it locally. Vendoring is the whole rule — nothing in the build reads the submodule any more, which is what `buildCMakeDebug` proved on 2026-11-13 after the gitlink was removed.

    The `.gitmodules` entry names that fork, so `git submodule update --init --recursive` resolves every pin from a declared URL with no manual remote to add. Inside a working clone the convention is that remote `fork` is BindX and remote `origin` is upstream, kept fetch-only for rebasing.
    The llama.cpp deltas are mirrored as `.patch` files in `bindx-service/src/main/cpp/patches/` for re-application onto a future base; the patch files are a convenience, the fork branch is the record. Being many commits behind upstream `master` is intentional under the deferral rule above, not drift.

---

## INFRA-05 Environment Variable & Toolchain Decoupling
###### req-infra-05
[![](https://img.shields.io/badge/-Future-6e7681)](../TRACE.md#req-infra-05) ![](https://img.shields.io/badge/-Unverified-cf222e)
**Tests:** Manual
**Notes:** Migrate host compiler / NDK shader-tools paths out of CMake into untracked `.env` + committed `sample.env`. Needed when SD/Vulkan native build returns.
Environment Variable & Toolchain Decoupling (`.env`).

---

## INFRA-06 Spotless + ktlint
###### req-infra-06
[![](https://img.shields.io/badge/-Shipped-2ea44f)](../TRACE.md#req-infra-06) ![](https://img.shields.io/badge/-CI%20Suite-2ea44f)
**Tests:** `./gradlew spotlessCheck`
**Notes:** Merged to master from `chore/infra-06-spotless-ktlint`. **Loose end:** does **not** yet format `bindx-open` (composite `includeBuild`) — decide separately; tracked in TODO.
Spotless + ktlint (first-party Kotlin / Gradle KTS).

---

## INFRA-07 Public / non-trivial KDoc sweep
###### req-infra-07
[![](https://img.shields.io/badge/-Future-6e7681)](../TRACE.md#req-infra-07) ![](https://img.shields.io/badge/-Unverified-cf222e)
**Tests:** Manual
**Notes:** Recurring: function-head KDoc on public/non-trivial APIs (what, not how).
Public / non-trivial KDoc sweep.

---

## INFRA-08 Dead / unused code sweep
###### req-infra-08
[![](https://img.shields.io/badge/-Future-6e7681)](../TRACE.md#req-infra-08) ![](https://img.shields.io/badge/-Unverified-cf222e)
**Tests:** Manual
**Notes:** Recurring: unused imports, dead branches, abandoned helpers after each slice.
Dead / unused code sweep.

---

## INFRA-09 Start tracking code coverage
###### req-infra-09
[![](https://img.shields.io/badge/-Future-6e7681)](../TRACE.md#req-infra-09) ![](https://img.shields.io/badge/-Unverified-cf222e)
**Tests:** Manual
**Notes:** Wire JVM unit-test coverage on `:bindx-service` / `:bindx-open:spec`; document logcat asserts where hardware cannot be unit-tested.
Start tracking code coverage (JaCoCo / AGP).

---

## INFRA-10 One Image Engine In The Build
###### req-infra-10
[![](https://img.shields.io/badge/-Shipped-2ea44f)](../TRACE.md#req-infra-10) ![](https://img.shields.io/badge/-Manual%20Test-e3b341)
**Tests:** Manual
**Notes:** Retired 2026-11-13. The Vulkan `stable-diffusion.cpp` engine (`libbindx_sd.so`, `cpp/sd_jni.cpp`, `cpp/sd_jni/`, the `bindx.buildSd` flag, the packaging rule around it, and both submodule pins) is out of the build. It was bypassed on Adreno 830 for proprietary driver shader-compiler bugs, then paused behind a default-off flag, then dropped; the fork branches stay published. The one artifact the QNN image path still needs is vendored: `qnn/clip_merges.hpp`, the generated CLIP merges table, MIT.
**Summary:** Image generation runs on the QNN context-binary engine and nothing falls back
*   **One Image Engine ([`INFRA-10`](#req-infra-10)):** The only image runtime in the APK is the QNN context-binary engine ([`IMG-01.7`](SPEC_IMAGE.md#req-img-01-7)) plus the EPContext inpaint and image-to-image pipeline ([`IMG-01.3.1`](SPEC_IMAGE.md#req-img-01-3-1)). There is no second engine and no fallback: `cpp/qnn/` links nothing from the retired tree except that vendored header. There is no silent fallback: an image turn whose artifact is not a QNN context pack fails with `ERROR_INTERNAL` naming the QNN requirement, so a wrong-format pack cannot half-work.
*   **Model Compatibility:** Loads metadata-driven three-graph packs (text encoder, UNet, VAE) compiled ahead-of-time per SoC ([`IMG-01.1.1`](SPEC_IMAGE.md#req-img-01-1-1)). Raw `.safetensors` / `.gguf` checkpoints and unpruned upstream graphs — what the retired library accepted — are rejected.

---

## INFRA-11 PMD CPD
###### req-infra-11
[![](https://img.shields.io/badge/-Shipped-2ea44f)](../TRACE.md#req-infra-11) ![](https://img.shields.io/badge/-Manual%20Test-e3b341)
**Tests:** `./gradlew cpdCheck`
**Notes:** Wired `de.aaschmid.cpd` 3.5 at platform root (also `cpdJavaCheck`); Spotless-aligned excludes. **Loose ends:** baseline `ignoreFailures=true`; first baseline **28** Kotlin duplications (`build/reports/cpd/cpdCheck.text`) — top: WAV header `PiperTtsEngine`↔`AuditRetention` (~614 tok), image fullscreen `ImageActionHelper`↔`InspectorRichMediaFullscreen` (~401), apps list `ManageConnectedAppsScreen`↔`AppsTabContent` (~358). Sprint 26 re-run left `ignoreFailures=true`: platform 35 clusters / 782 lines; with bindx-open, 38 clusters / 848 lines. Burn-down + flip `ignoreFailures` stays open. Sonar duplication = separate SonarScanner/quality-profile concern.
PMD CPD (Copy-Paste Detector).

---

## INFRA-12 Native Binary Provenance & Prerequisite Acquisition
###### req-infra-12
[![](https://img.shields.io/badge/-Shipped-2ea44f)](../TRACE.md#req-infra-12) ![](https://img.shields.io/badge/-CI%20Suite-2ea44f)
**Tests:** [`TC-INF-005`](../TESTING.md#7-infrastructure--hygiene-test-cases-inf)
**Notes:** `cpp/native_prerequisites.json` declares every non-git native input (including Sherpa `c-api.h` `v1.13.8`), `cpp/cmake/BindxNativePrerequisites.cmake` verifies before `add_subdirectory(llama.cpp)`, `scripts/fetch_native_prerequisites.py` installs/checks class 2 and lints the manifest, class 3 builds into `build/bindx-jniLibs/<abi>/`, and `checkNativeLibrarySet` enforces the whole-variant `.so` set. `native-prerequisites.yml` runs [`TC-INF-005`](../TESTING.md#7-infrastructure--hygiene-test-cases-inf) end-to-end: `prerequisites` (`ubuntu-latest`) asserts (a), (b), (b2), (d), (e), and `apk-gate` (self-hosted `qairt` runner) asserts (c), (f), (g) unattended (CI green 2026-11-21, run `44955859246`).
**Summary:** Declare every non-source native binary, and fail as a prerequisite when one is absent
*   **Three Provenance Classes ([`INFRA-12`](#req-infra-12)):** Every `.so` and header the native build consumes is classified, and each class is handled by its own rule. **(1) Licensed, never redistributed:** Qualcomm QAIRT 2.50.0.260828, `bindx-service/src/main/cpp/qnn/include/` and `jniLibs/<abi>/libQnn*.so`. The license permits copying the SDK onto a build machine and shipping its object code inside the BindX APK, and forbids publishing the SDK or its headers, so these stay off git permanently and are placed by hand per `bindx-service/src/main/cpp/qnn/README.md`. Nothing in this requirement asks for a script that downloads them. **(2) Redistributable third-party prebuilt:** `jniLibs/<abi>/libsherpa-onnx-c-api.so`, Apache-2.0 (k2-fsa / Xiaomi), of which only `cpp/sherpa-onnx/include/c-api.h` is in the tree today. It is pinned by upstream release URL, version, and SHA-256, fetched into place by a setup script, and recorded in the third-party inventory the pre-publish attribution audit reads. Measured 2026-11-13, and the reason the class needs a digest and not a filename: the shipped file is upstream v1.13.8 with **two bytes changed** — `.dynstr` `VERS_1.28.2` to `VERS_1.28.0` and the matching `Vernaux.vna_hash` byte — because BindX links and ships ONNX Runtime 1.28.0 from the AAR while upstream built against 1.28.2. `native_prerequisites.json` records the upstream archive and member digests, the patch offsets and the patched digest, and `scripts/fetch_native_prerequisites.py` reproduces both ABIs byte-for-byte from the release tarball. The vendored `c-api.h` matches no published sherpa-onnx release (v1.13.8 is the newest tag and its header differs), so it is pinned by digest with its version stated as unrecorded. **(3) BindX build output:** `libbindx_whisper.so`, compiled by CMake into `bindx-service/build/bindx-jniLibs/<abi>/` and packaged from there through a Gradle `jniLibs.srcDir`. It is never written into `src/main/jniLibs/`, because that directory is a link-time input: `bindx_stt` links `libsherpa-onnx-c-api.so` out of it by path. `libbindx_sd.so` was the same class and is retired ([`INFRA-10`](#req-infra-10)).
*   **A Staged Output Is Not an Input ([`INFRA-12`](#req-infra-12)):** A build output may not live where a later configure or link step reads it as a prerequisite, and a staged file that is absent is an error rather than a thinner APK. Class 3 therefore builds into `bindx-service/build/bindx-jniLibs/<abi>/` and is packaged from there, while `src/main/jniLibs/` stays input-only. Two mechanisms make that real: `bindx_whisper_so` declares every source the nested whisper.cpp build compiles, because a custom command naming only its own shim rebuilds nothing when the library it builds changes (measured 2026-11-13 before the change: an added exported symbol in `whisper.cpp/src/whisper.cpp` never reached the packaged library; after it, the symbol is in the staged `.so` and the digest returns to its original value when the source is reverted), and `checkNativeLibrarySet` fails an assembled APK that lacks a declared native library. Why this class earned the rule: `libbindx_sd.so` existed only as 265 MB in `src/main/jniLibs/`, in no git revision, with one `packaging` exclude line between it and every APK — measured 2026-11-13 while retiring it, when dropping that line one build early put 111 MB of stale library into the debug APK.
*   **Prerequisite Manifest ([`INFRA-12`](#req-infra-12)):** One machine-readable manifest — today `bindx-service/src/main/cpp/native_prerequisites.json`, read by `cpp/cmake/BindxNativePrerequisites.cmake`, with `scripts/fetch_native_prerequisites.py` as the installer and `--check` verifier — lists every path outside git that the native build needs: path, provenance class, version, upstream or SDK source, SHA-256 where the file is reproducible, and required or optional. CMake reads it **before** `add_subdirectory(llama.cpp)`, so a missing prerequisite fails with the class it belongs to and the command that supplies it — not with `ninja: error: '...libsherpa-onnx-c-api.so', missing and no known rule to make it`, and not with a `FATAL_ERROR` about headers that points at a README three directories away. A `scripts/` helper installs class 2 from pinned URLs and verifies class 1 against the manifest without ever uploading or vendoring it.
*   **Clean-Clone Gate ([`INFRA-12`](#req-infra-12)):** A fresh clone plus the helper plus documented manual QAIRT placement produces a build whose native library set matches the manifest for its variant, checked by [`TC-INF-005`](../TESTING.md#7-infrastructure--hygiene-test-cases-inf). The gate is split by licence: `native-prerequisites.yml` runs the prerequisite half on hosted runners, and the half that builds an APK runs on a **self-hosted runner that holds the licensed SDK** (decided 2026-11-13) — the alternative, a CI-only flag that skips `bindx_qnn`, was rejected because a variant with no image generation must never be one build flag away from a release. GitHub Actions is in scope: the workflows exist and have **never run**, so nothing here is asserted about CI health, and the first run is expected to stop exactly where a clean clone stops until the prerequisite story is real.
*   **Hygiene ([`INFRA-12`](#req-infra-12)):** Nothing enters `jniLibs/` except from the manifest or the build. No timestamped side files and no backup trees (today: `libsherpa-onnx-c-api.so.pre_vers1280` and a 101 MB `_ort_backup_20260920_225401`), because a directory the build reads cannot hold undeclared duplicates of what it reads.

---

## INFRA-13 Google Play Publishing, In-App Update Checks & Embedded Legal Docs
###### req-infra-13
[![](https://img.shields.io/badge/-Shipped-2ea44f)](../TRACE.md#req-infra-13) ![](https://img.shields.io/badge/-CI%20Suite-2ea44f)
**Tests:** `./gradlew :bindx-common:testDebugUnitTest :apps:spoke-chat:testDebugUnitTest :bindx-ui:testDebugUnitTest :bindx-service:testDebugUnitTest`
**Notes:** Shipped 2026-12-04. `gradle/play-publishing.gradle`, `AppUpdateCheckPrompt.kt`, `HubUpdateNotifier.kt`, `BindXAboutCard.kt`, `BindXLegalDocs.kt`. Unit tests (`AppUpdateReminderPolicyTest`, `BindXAboutCardTest`, `SettingsSearchTest`) and `:bindx-service` merged manifest `INTERNET` absence verified.
**Summary:** Automate Play Store `.aab` publishing, prompt users on startup or background bind when updates are available, and serve legal documents offline inside each app's About card.
*   **Automated Play Publishing ([`INFRA-13`](#req-infra-13)):** `:bindx-service`, `:bindx-ui`, and `:apps:spoke-chat` apply `gradle/play-publishing.gradle` (`com.github.triplet.play` 3.13.0) to upload signed `.aab` bundles (`defaultToAppBundles = true`) to the `internal` track using untracked `keystore/play-service-account.json` locally or `ANDROID_PUBLISHER_CREDENTIALS` in CI. When neither credential source is present, plugin application is skipped so contributor builds remain green.
*   **Startup In-App Update Prompt ([`INFRA-13`](#req-infra-13)):** `AppUpdateCheckPrompt` (`:bindx-common`) queries Google Play on launch via `com.google.android.play:app-update-ktx` over local Binder IPC (zero `INTERNET` permission per [`SEC-01`](SPEC_SEC.md#req-sec-01)) in all three apps. When an update is available, it offers the Flexible In-App Update flow (falling back to the Play Store listing) and enforces a **24-hour** dismissal snooze (`AppUpdateReminderPolicy.SNOOZE_DURATION_MS`).
*   **Background Hub Update Check ([`INFRA-13`](#req-infra-13)):** Because `org.bindx.runtime` normally runs headless, `BindXService.onBind` invokes `HubUpdateNotifier.checkIfDue` to query Play at most once every **6 hours** (`BACKGROUND_CHECK_INTERVAL_MS`), respecting the 24-hour dismissal snooze. When an update is available or downloaded, it posts a dismissible notification on `BindXApplication.UPDATE_CHANNEL_ID` (`"App Updates"`) that opens `MainActivity` with `EXTRA_TRIGGER_UPDATE` (`ignoreSnooze = true`), while swiping it away records dismissal via `UpdateNotificationDismissReceiver`—requiring no AIDL or spoke-app changes.
*   **About Card & Offline Legal Docs ([`INFRA-13`](#req-infra-13)):** `BindXAboutCard` (`:bindx-common`) displays `"About <app name>"`, the installed `Version <versionName> (<versionCode>)`, `www.bindx.dev`, and clickable **Privacy policy**, **Terms of use**, **Disclaimer**, and **Open Source Licenses & Attributions** actions that render full embedded text offline in scrollable dialogs (`BindXLegalDocs` / `LegalDocumentDialog`).


