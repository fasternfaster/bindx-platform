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
**Notes:** Periodic upstream sync of `llama.cpp` & `stable-diffusion.cpp` gated on CI/CD tests
**Summary:** Submodule & Dependency Upgrade Governance
*   **Submodule Governance & CI/CD Regression Gate ([`INFRA-04`](#req-infra-04)):** Upstream native submodules (`llama.cpp`, `stable-diffusion.cpp`) are strictly pinned to commits verified on physical hardware. Periodic dependency upgrades are explicitly deferred until automated CI/CD build matrices and emulator/device regression suites are in place to validate native ABI, shader compilation, and memory alignment stability before bumping pointers.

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
