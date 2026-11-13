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
[![](https://img.shields.io/badge/-Future-6e7681)](../TRACE.md#req-infra-04) ![](https://img.shields.io/badge/-Unverified-cf222e)
**Tests:** [`TC-INF-004`](../TESTING.md#7-infrastructure--hygiene-test-cases-inf)
**Notes:** [![](https://img.shields.io/badge/-Arch%20Divergence-blue)](SPEC_GAP.md#gap-infra-01) [`GAP-INFRA-01`](SPEC_GAP.md#gap-infra-01) \|Periodic upstream sync of `llama.cpp` & `stable-diffusion.cpp` gated on CI/CD tests. Every native pin is a BindX fork branch that `.gitmodules` names, and a clean clone of both published repositories resolves all six submodule entries and compiles: `llama.cpp` = `fasternfaster/llama.cpp` `bindx/lfm3` (base upstream `b11962`; LFM3-Audio / LFM3-Omni need `b11960` / `v0.8.0`+), `stable-diffusion.cpp` = `fasternfaster/stable-diffusion.cpp` `bindx/sd-core-logging`, nested `ggml` = `fasternfaster/ggml` `bindx/vulkan-qualcomm-android`. Published pair: platform `3f0c8134` ↔ `bindx-open` `c4d384b`. Open: the composite pairing has no automated check, and nothing runs the reachability step yet. The native `assembleDebug` path is not counted as open — it needs the licensed QAIRT SDK, which is by design never vendored. `git fetch` by SHA across a fork network is not a substitute for a declared ref.
**Summary:** Submodule & Dependency Upgrade Governance
*   **Submodule Governance & CI/CD Regression Gate ([`INFRA-04`](#req-infra-04)):** Upstream native submodules (`llama.cpp`, `stable-diffusion.cpp`) are strictly pinned to commits verified on physical hardware. Periodic dependency upgrades are explicitly deferred until automated CI/CD build matrices and emulator/device regression suites are in place to validate native ABI, shader compilation, and memory alignment stability before bumping pointers.
*   **A Pin Must Be Fetchable ([`INFRA-04`](#req-infra-04)):** A gitlink is only a pin when the URL `.gitmodules` names for that path **holds a ref on it**. Mere fetchability proves nothing: GitHub answers a fetch for any object in the fork network, so a pin can be pulled from an upstream URL that has no ref pointing at it, and the build looks healthy while depending on somebody's personal fork. For every native submodule the recorded commit is the tip or an ancestor of a named branch or tag on the declared remote, no tree the product needs rests on a detached HEAD, and `git submodule update --init --recursive` completes against declared URLs alone. Where BindX carries first-party native patches, `.gitmodules` names the **BindX fork** as the checkout source and lists upstream as a fetch-only second remote for rebasing. The authoritative branch, not a personal working copy, is what the gitlink points at. A **licensed third-party SDK is not a pin and its absence is not a divergence**: the Qualcomm QAIRT headers and libraries under `bindx-service/src/main/cpp/qnn/` are gitignored and must never be vendored or published, so a clean clone is expected to stop at `CMakeLists.txt:124` until a developer supplies that SDK per `qnn/README.md`. Two gitignored trees carry those prerequisites, and a clean clone needs both before any native target builds: `bindx-service/src/main/cpp/qnn/include/` (the QAIRT headers) and `bindx-service/src/main/jniLibs/` (roughly 500 MB of prebuilt runtime libraries, `libQnnHtp*.so`, `libsherpa-onnx-c-api.so`, `libonnxruntime.so`). Without the first, CMake stops at `CMakeLists.txt:124`; without the second, CMake configures and ninja then dies with `error: '...jniLibs/arm64-v8a/libsherpa-onnx-c-api.so', missing and no known rule to make it`, which reads like a broken build file and is not. Both are setup prerequisites on the same footing as the NDK or Android SDK, recorded here precisely so neither is ever re-opened as a reproducibility gap, and so the next person recognises the ninja message in a minute instead of a morning. Verifying a pin means `git submodule status` shows no uninitialized or drifted entry and `git ls-remote <url> <branch>` from `.gitmodules` returns exactly the commit in `git ls-tree HEAD <path>`, before and after [`TC-INF-004`](../TESTING.md#7-infrastructure--hygiene-test-cases-inf).
*   **Composite-Build Siblings Are Pinned Too ([`INFRA-04`](#req-infra-04)):** `:bindx-service` compiles against `bindx-open` through `includeBuild("../bindx-open")` (`settings.gradle.kts:25`) — a directory path with no gitlink, no recorded commit and no branch, so nothing in the platform tree says which `:spec` / `:sdk` sources it was built against. The rule is the same as for a submodule: `bindx-open` `master` is pushed **before** any platform commit starts depending on a new IPC or SDK symbol, and the paired commits are recorded here. A clean build that fails on a missing `IInferenceCallback` or params symbol is a pin defect, not a user error, and note the direction the failure runs: a **new abstract AIDL method breaks every older implementer of that Stub**, so pushing the SDK ahead of the platform is as much a break as pushing it behind. **Paired state (2026-11-12):** platform `3f0c8134` ↔ `bindx-open` `c4d384b`, both published, clean clone compiles. **Debt:** the pairing is a convention with no check behind it — [`GAP-INFRA-01`](SPEC_GAP.md#gap-infra-01).
*   **Native Pin Record ([`INFRA-04`](#req-infra-04)):** The gitlink in the parent tree is the single source of truth for the exact commit; this record states where each pin comes from and what it takes to rebuild it. Checked 2026-11-12.
    *   **`bindx-service/src/main/cpp/llama.cpp`:** the authoritative source is `https://github.com/fasternfaster/llama.cpp`, branch **`bindx/lfm3`**, based on upstream `b11962`. Upstream `ggerganov/llama.cpp` stays a fetch-only second remote for rebasing and is never the checkout source. The base is a floor and not a preference: the LFM3-Audio / LFM3-Omni speech and vision path needs **`b11960` (`v0.8.0`) or newer**, so this tree never downgrades below it ([`ENG-01.2`](SPEC_ENG.md#req-eng-01-2)). First-party deltas over upstream: PTQ1_0 ternary quant + ARM NEON/i8mm `vec_dot`, Gemma 4 turn-delimiter chat template, OpenCL flash-attention program cache, `mtmd` skip-audio lazy audio encoder, and the Hexagon LFM3 speech-out depthformer with a Q8 feedback table left on CPU.
    *   **`bindx-service/src/main/cpp/stable-diffusion.cpp`:** the authoritative source is `https://github.com/fasternfaster/stable-diffusion.cpp`, branch **`bindx/sd-core-logging`**, based on upstream `3f8527a`. First-party delta: segment-execution logging, the `ggml` bump that carries it, and the `.gitmodules` entry that points the nested `ggml` at the BindX fork instead of `leejet/ggml`.
    *   **`…/stable-diffusion.cpp/ggml` (nested):** the authoritative source is `https://github.com/fasternfaster/ggml`, branch **`bindx/vulkan-qualcomm-android`**, tip `3fb5f416`. Of the 11 commits on that branch only the tip is BindX work: `fix(vulkan): Android qualification for Qualcomm single-queue and shader compilation`. The 10 under it are `leejet`'s own INT8 convrot, FP8 and CUDA/HIP attention commits, which upstream keeps rebased on `leejet/ggml:int8_convrot` under **different SHAs**, so our lineage is a distinct chain that simply reproduces their work. Before 2026-11-12 that chain existed only as a detached HEAD in this working tree, which is why it is on a named pushed branch now.

    Both `.gitmodules` files name these forks, so `git submodule update --init --recursive` resolves every pin from a declared URL with no manual remote to add. Inside a working clone the convention is that remote `fork` is BindX and remote `origin` is upstream, kept fetch-only for rebasing.
    The llama.cpp deltas are mirrored as `.patch` files in `bindx-service/src/main/cpp/patches/` for re-application onto a future base; the patch files are a convenience, the fork branch is the record. Being many commits behind upstream `master` is intentional under the deferral rule above, not drift.
    **Debt:** [![](https://img.shields.io/badge/-Arch%20Divergence-blue)](SPEC_GAP.md#gap-infra-01) the remaining delta — no clean-clone run against declared URLs, and `--recursive` also pulls `stable-diffusion.cpp`'s optional server frontend and `libwebp` / `libwebm` submodules, which the phone build never opens — is tracked in [`SPEC_GAP.md`](SPEC_GAP.md#gap-infra-01).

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

## INFRA-10 Vulkan Bypass on Adreno 830
###### req-infra-10
[![](https://img.shields.io/badge/-Shipped-2ea44f)](../TRACE.md#req-infra-10) ![](https://img.shields.io/badge/-Manual%20Test-e3b341)
**Tests:** Manual
**Notes:** Default `bindx.buildSd=false` skips sd-jni Vulkan + nested KleidiAI (Windows MAX_PATH). Re-enable later via `bindx.buildSd=true`. **Also:** Vulkan path bypassed on Adreno 830 for proprietary driver compiler bugs (prefer OpenCL/QNN). Related: INFRA-05 when SD returns.
**Summary:** Pause Vulkan stable-diffusion.cpp / libbindx_sd native build
*   **Vulkan Bypass on Adreno 830 ([`INFRA-10`](#req-infra-10)):** Native Vulkan backend is explicitly bypassed on Qualcomm Snapdragon 8 Elite / Adreno 830 due to proprietary driver shader compiler bugs. Native `libbindx_sd.so` build remains opt-in via `-Pbindx.buildSd=false` per [`INFRA-10`](#req-infra-10).
*   **Model Compatibility:** Executes standard unpruned Stable Diffusion 1.5, 2.1, and SDXL checkpoints. Rejects pruned graphs such as SDXS.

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
[![](https://img.shields.io/badge/-Future-6e7681)](../TRACE.md#req-infra-12) ![](https://img.shields.io/badge/-Unverified-cf222e)
**Tests:** [`TC-INF-005`](../TESTING.md#7-infrastructure--hygiene-test-cases-inf)
**Notes:** [![](https://img.shields.io/badge/-Arch%20Divergence-blue)](SPEC_GAP.md#gap-infra-02) [`GAP-INFRA-02`](SPEC_GAP.md#gap-infra-02) \| `src/main/jniLibs/` is gitignored and is both an input and an output of the native build; `libbindx_sd.so` (148 MB arm64, 115 MB x86_64) ships from whatever a past build left there and has never been in any git revision; GitHub Actions has 3 workflows and 0 runs ever. Debt: [`GAP-INFRA-02`](SPEC_GAP.md#gap-infra-02).
**Summary:** Declare every non-source native binary, and fail as a prerequisite when one is absent
*   **Three Provenance Classes ([`INFRA-12`](#req-infra-12)):** Every `.so` and header the native build consumes is classified, and each class is handled by its own rule. **(1) Licensed, never redistributed:** Qualcomm QAIRT 2.50.0.260828, `bindx-service/src/main/cpp/qnn/include/` and `jniLibs/<abi>/libQnn*.so`. The license permits copying the SDK onto a build machine and shipping its object code inside the BindX APK, and forbids publishing the SDK or its headers, so these stay off git permanently and are placed by hand per `bindx-service/src/main/cpp/qnn/README.md`. Nothing in this requirement asks for a script that downloads them. **(2) Redistributable third-party prebuilt:** `jniLibs/<abi>/libsherpa-onnx-c-api.so`, Apache-2.0 (k2-fsa / Xiaomi), of which only `cpp/sherpa-onnx/include/c-api.h` is in the tree today. It is pinned by upstream release URL, version, and SHA-256, fetched into place by a setup script, and recorded in the third-party inventory the pre-publish attribution audit reads. **(3) BindX build output:** `libbindx_whisper.so` and `libbindx_sd.so`, which CMake compiles and then copies back into `jniLibs/<abi>/` (`CMakeLists.txt:197-200` and `:233-236`) so that AGP packages them.
*   **A Staged Output Is Not an Input ([`INFRA-12`](#req-infra-12)):** A build output may not live where a later configure or link step reads it as a prerequisite. Staging into `jniLibs/` is how a library that AGP does not know about still reaches the APK, and that stays; what changes is that a staged file is **transient and declared**, not persistent and load-bearing. The build states which native libraries the variant must contain, a staged file that is absent is an error rather than a thinner APK, and a file left over from an older build cannot silently decide what a release ships. `libbindx_sd.so` is the case that matters: `bindx.buildSd` defaults to false ([`INFRA-10`](#req-infra-10)), so the 148 MB `arm64-v8a` library in `jniLibs/` is what one build on one machine left there, no other build can reproduce it, and it is not in git in any revision.
*   **Prerequisite Manifest ([`INFRA-12`](#req-infra-12)):** One machine-readable manifest lists every path outside git that the native build needs: path, provenance class, version, upstream or SDK source, SHA-256 where the file is reproducible, and required or optional. CMake reads it **before** `add_subdirectory(llama.cpp)`, so a missing prerequisite fails with the class it belongs to and the command that supplies it — not with `ninja: error: '...libsherpa-onnx-c-api.so', missing and no known rule to make it`, and not with a `FATAL_ERROR` about headers that points at a README three directories away. A `scripts/` helper installs class 2 from pinned URLs and verifies class 1 against the manifest without ever uploading or vendoring it.
*   **Clean-Clone Gate ([`INFRA-12`](#req-infra-12)):** A fresh clone plus the helper plus documented manual QAIRT placement produces a build whose native library set matches the manifest for its variant, checked by [`TC-INF-005`](../TESTING.md#7-infrastructure--hygiene-test-cases-inf). GitHub Actions is in scope: the workflows exist and have **never run**, so nothing here is asserted about CI health, and the first run is expected to stop exactly where a clean clone stops until the prerequisite story is real.
*   **Hygiene ([`INFRA-12`](#req-infra-12)):** Nothing enters `jniLibs/` except from the manifest or the build. No timestamped side files and no backup trees (today: `libsherpa-onnx-c-api.so.pre_vers1280` and a 101 MB `_ort_backup_20260920_225401`), because a directory the build reads cannot hold undeclared duplicates of what it reads.

