# Specification: Model Catalog & Asset Management (`AST`)

BindX indexes, verifies, configures, and serves local neural model assets across internal application sandboxes and user-mounted external document trees without requiring broad storage permissions.

## AST-01 Storage Access Framework (SAF) Multi-Directory Indexing
###### req-ast-01
[![](https://img.shields.io/badge/-Shipped-2ea44f)](../TRACE.md#req-ast-01) ![](https://img.shields.io/badge/-Manual%20Test-e3b341)
**Tests:** [`TC-AST-001`](../TESTING.md#4-model-assets--storage-test-cases-ast)
**Notes:** External folder trees & rescan UX across internal app storage and SAF.[cite: [7](../TRACE.md#cite-7)]
**Cites:** [cite: [2](../TRACE.md#cite-2), [10](../TRACE.md#cite-10)]
BindX indexes model weights and runtimes across two storage tiers through SAF: discovery and rescanning, concurrent multi-tier scanning, acceleration caches, multi-file STT bundles and memory-mapping pre-flight probes.
**Summary:** SAF Multi-Folder Dynamic Rescan & Indexing

### AST-01.1 Dual-Source Storage Topology
###### req-ast-01-1
[![](https://img.shields.io/badge/-Shipped-2ea44f)](../TRACE.md#req-ast-01-1) ![](https://img.shields.io/badge/-CI%20Suite-2ea44f)
**Tests:** [`TC-AST-001`](../TESTING.md#4-model-assets--storage-test-cases-ast)
**Notes:** Direct fast native mapping + persisted document tree permissions.
**Summary:** Dual-Source Storage Topology (App `file://` + SAF)
BindX indexes weights and runtimes across two distinct storage tiers:

```mermaid
flowchart LR
    subgraph Tier1["Tier 1: Internal App Storage"]
        AppStorage["/sdcard/Android/data/org.bindx.runtime/files/models/"]
        AppStorage -->|"Direct file:// scheme<br/>(No runtime permission dialogues)"| NativeMmap["Native Memory Mapping (pfd.detachFd())"]
    end

    subgraph Tier2["Tier 2: External User Storage (SAF)"]
        UserTree["ACTION_OPEN_DOCUMENT_TREE<br/>(/Documents/Models/, /Download/AI-Models/)"]
        UserTree -->|"takePersistableUriPermission<br/>(FLAG_GRANT_READ_URI_PERMISSION)"| PersistedSAF["Persisted DocumentFile Resolver"]
    end
```

*   **Tier 1: Internal App Storage (`file://`):**
    *   **Path:** `/sdcard/Android/data/org.bindx.runtime/files/models/`
    *   **Characteristics:** Direct, high-speed `file://` access for native memory mapping (`pfd.detachFd()`) without requiring runtime SAF permission dialogues. Ideal for developer pushes via ADB (`install-and-run.bat`) and automated setup scripts.
*   **Tier 2: External User Storage (SAF Trees):**
    *   **Contract:** Arbitrary user-selected directories attached via `ACTION_OPEN_DOCUMENT_TREE` (e.g., `/Documents/Models/`, `/Download/AI-Models/`).
    *   **Persistence:** Read permissions (`FLAG_GRANT_READ_URI_PERMISSION`) persist permanently across device reboots via `ContentResolver.takePersistableUriPermission()`.
    *   **Sibling App Folder Sharing:** When either BindX or Model Manager detects a model folder configured in the other app via `ModelFolderProvider`, the user is prompted to use or add the same folder. To ensure full persistable access survives process boundaries into the `:inference_worker` daemon, accepting launches the system tree picker (`ACTION_OPEN_DOCUMENT_TREE`) pre-navigated to the target directory via `EXTRA_INITIAL_URI`. In DocumentsUI, `EXTRA_INITIAL_URI` requires a document URI format (`.../document/primary%3A...`) rather than a tree URI format (`.../tree/...`) so the document provider resolves the initial directory correctly, accompanied by a toast identifying the expected folder label. Dismissing records the remote folder URI to prevent repeated prompts on subsequent launches. Folder comparison normalizes both encoded and decoded document/tree IDs uniformly against file paths.

### AST-01.2 Discovery, Catalog Rescanning & Deletion
###### req-ast-01-2
[![](https://img.shields.io/badge/-Shipped-2ea44f)](../TRACE.md#req-ast-01-2) ![](https://img.shields.io/badge/-Manual%20Test-e3b341)
**Tests:** [`TC-AST-001`](../TESTING.md#4-model-assets--storage-test-cases-ast)
**Notes:** Surfaces active folder counts, paths, model counts, and disk metrics.
**Summary:** Unified Directory Scanner & Rescan UX

### AST-01.3 Concurrent Multi-Tier Scanning
###### req-ast-01-3
[![](https://img.shields.io/badge/-Shipped-2ea44f)](../TRACE.md#req-ast-01-3) ![](https://img.shields.io/badge/-Manual%20Test-e3b341)
**Tests:** [`TC-AST-001`](../TESTING.md#4-model-assets--storage-test-cases-ast)
**Notes:** Model deletion is owned by the BindX app (`bindx-service`). `bindx-ui` reads the model list from the daemon scanner and links to the BindX app instead of running its own installed-model scan and delete UI.
**Summary:** Storage Deletion Confirmation Dialogs
*   **Concurrent Multi-Tier Scanning ([`AST-01.2`](#req-ast-01-2)):** The catalog scanner traverses internal and external directories concurrently, aggregating disk metrics (e.g., `"1 active • 3 models (705 MB)"`) and surfacing 1-tap **Add Model Folder** and **Rescan** actions.
*   **Deletion Owned by the BindX App ([`AST-01.3`](#req-ast-01-3)):** Users view disk footprints and delete model assets with a confirmation modal in `bindx-service` (Runtime Settings).
    *   **Manager:** `bindx-ui` lists models from the daemon scanner (`getAvailableModels`), marks catalog cards as installed from that list, and links to the BindX app where the installed-model list, cache, and deletion live ([`AST-03.5`](#req-ast-03-5)).
    *   **Folder picker:** The Manager keeps a folder picker only to choose where downloads land.

#### AST-01.3.1 Whole Model Folder Removal
###### req-ast-01-3-1
[![](https://img.shields.io/badge/-Shipped-2ea44f)](../TRACE.md#req-ast-01-3-1) ![](https://img.shields.io/badge/-CI%20Suite-2ea44f)
**Tests:** [`TC-AST-001`](../TESTING.md#4-model-assets--storage-test-cases-ast)
**Notes:** Shipped 2026-11-03. Confirmed delete in the BindX app removes the model's dedicated folder (weights, shards, manifest, sidecars, companions) and drops the catalog row; loose files in scanned roots delete only the weight and same-stem companions while preserving scan roots and sibling models. ModelStorageDeleterTest passed.
**Summary:** Delete the model folder, not only the weight file
*   **Whole Model Folder Removal ([`AST-01.3.1`](#req-ast-01-3-1)):** A confirmed delete in the BindX app (`bindx-service`) removes that model's own directory from the SAF tree or the `file://` tree, then drops the catalog row.
    *   **Folder contents:** The directory includes the weight, shards, manifest, sidecars, and companion files.
    *   **Today:** The Hub calls `DocumentsContract.deleteDocument` on the weight URI only, and for `file://` also deletes the sibling stem `.json`.
    *   **Dedicated folder:** Delete the directory only when it is that model's folder and it does not contain another catalog model.
    *   **Loose weight:** When the weight sits loose in a scanned root beside other models, delete that weight and its same-stem companions. Do not delete the scanned root or a sibling model directory.
    *   **Duplicates:** When multiple discovered model folders or files share the same `modelId`, the Model Storage Directories card surfaces a duplicate warning and a **Delete Duplicates** action. The action flags every copy that shares that `modelId`, with folder paths and sizes, so the user can choose which copy to keep and delete the unselected duplicate folders.

#### AST-01.3.2 Cache Artifacts Cleared With the Model
###### req-ast-01-3-2
[![](https://img.shields.io/badge/-Broken%2FRegressed-cf222e)](../TRACE.md#req-ast-01-3-2) ![](https://img.shields.io/badge/-Unverified-cf222e)
**Tests:** [`TC-AST-001`](../TESTING.md#4-model-assets--storage-test-cases-ast)
**Notes:** Defect: `ModelStorageDeleter` removes the model folder and the catalog row only. A deleted model's artifacts under `cacheDir/litert_cache/` stay on disk, and `unusedCacheFilesInDirs` prunes only caches of models still present in the database, so nothing clears them once the row is gone. Fix at delete time in `ModelStorageDeleter`.
**Summary:** Model delete clears that model's cache artifacts
*   **Cache Artifacts Cleared With the Model ([`AST-01.3.2`](#req-ast-01-3-2)):** The confirmed delete that removes a model's folder and drops its catalog row also clears the cache artifacts belonging to that model under the runtime cache directory (`cacheDir/litert_cache/`).
    *   **Left in place:** Caches belonging to other models, shared runtime caches, and generated `tts_audio/`, `stt_audio/`, and `attachment_cache/` content stay.
    *   **Rescan:** With delete as the eviction point, a model that leaves the catalog through rescanning leaves no cache behind ([`AST-01.4`](#req-ast-01-4)).

### AST-01.4 Acceleration Cache Lifecycle Governance
###### req-ast-01-4
[![](https://img.shields.io/badge/-Future-6e7681)](../TRACE.md#req-ast-01-4) ![](https://img.shields.io/badge/-Unverified-cf222e)
**Tests:** [`TC-AST-001`](../TESTING.md#4-model-assets--storage-test-cases-ast)
**Notes:** [Task 3.9](../ROADMAP.md#phase-3-declarative-recipe-flow-dynamic-dispatcher--storage-ast-01ast-05): Automated dormant cache pruning and per-backend breakdown controls in tuning sheet.
**Summary:** Acceleration Mode Cache Lifecycle Governance
When models run across different hardware backends, runtime cache files accumulate under application storage:

```mermaid
flowchart TD
    ModeSwitch["Acceleration Mode Switch<br/>(e.g., AUTO / PREFER_GPU -> CPU_ONLY)"]
    ModeSwitch --> CompileCPU["Compile ARM NEON Micro-kernels<br/>(.xnnpack_cache ~788 MB)"]
    ModeSwitch --> CompileGPU["Compile OpenCL Shaders & Textures<br/>(_mldrift_*.bin ~800 MB)"]
    CompileCPU --> Accumulation["Total Cache Accumulation > 1.5 GB<br/>(exceeds raw model weight footprint)"]
    CompileGPU --> Accumulation

    Accumulation --> AutoPrune["Internal Automated Eviction<br/>(Prune dormant backend caches on storage pressure)"]
    Accumulation --> ManualControl["User Transparency & Controls<br/>(Per-backend breakdown & clear buttons in Tuning Sheet)"]
```

*   **Accumulated Cache Footprint:** Aggregated caches (`SafModelLoader.getModelCacheSizeBytes`) can exceed 1.5 GB when a model has executed on both CPU (XNNPACK `.xnnpack_cache`) and GPU (MLDrift/OpenCL `_mldrift_*.bin`).
*   **Automated Eviction:** Prune dormant backend caches automatically when switching acceleration modes or under OS storage pressure (`ComponentCallbacks2.TRIM_MEMORY_RUNNING_LOW`).
*   **Granular UI Controls:** The Model Tuning sheet surfaces discrete per-backend cache breakdowns (e.g., `GPU Cache: 776 MB`, `CPU Cache: 788 MB`) with individual manual purge buttons and warnings prior to mode switching alerting the user that a new large cache artifact will be generated while leaving the previous artifact on disk.

#### AST-01.4.1 Unused Acceleration Cache Clear
###### req-ast-01-4-1
[![](https://img.shields.io/badge/-Shipped-2ea44f)](../TRACE.md#req-ast-01-4-1) ![](https://img.shields.io/badge/-CI%20Suite-2ea44f)
**Tests:** [`TC-AST-001`](../TESTING.md#4-model-assets--storage-test-cases-ast)
**Notes:** Shipped 2026-11-03. Collapsible section under the Hardware Acceleration picker clears only caches the current profile is not using and leaves the active profile's cache and BindX app cache intact. UnusedAccelerationCacheClearTest passed.
**Summary:** Clear dormant acceleration caches from the tuning sheet
*   **Unused Acceleration Cache Clear ([`AST-01.4.1`](#req-ast-01-4-1)):** Under the Hardware Acceleration picker in the model tuning sheet (`ModelAccelerationCards` in `ModelTuningSheet`), a collapsible section lists this model's acceleration caches and clears only the artifacts the current acceleration profile is not using.
    *   **Kept:** The active profile's cache stays. The control does not wipe the BindX app cache.
    *   **Today:** The only clear available today is that app-wide wipe.
    *   **Still on [`AST-01.4`](#req-ast-01-4):** Automated eviction on a mode switch or `TRIM_MEMORY_RUNNING_LOW`.

### AST-01.5 Sherpa-ONNX STT Multi-File Bundle Indexing
###### req-ast-01-5
[![](https://img.shields.io/badge/-Shipped-2ea44f)](../TRACE.md#req-ast-01-5) ![](https://img.shields.io/badge/-Manual%20Test-e3b341)
**Tests:** [`TC-AST-001`](../TESTING.md#4-model-assets--storage-test-cases-ast)
**Notes:** One folder = one STT catalog row via canonical `bindx.json` v1; hides internal ONNX/tokens shards. Phone verified (2026-11-21).
**Summary:** Sherpa Multi-File STT Bundle Indexing
Multi-file model packs (such as Sherpa-ONNX Zipformer / NeMo transducer bundles) are indexed as **one catalog model per folder** via self-describing directory manifest envelopes, never fragmented rows per `.onnx` shard or fragile regex heuristics. Canonical STT runtime contracts and bundle layouts are defined in [`SPEC_STT.md#3-asset-packaging--directory-manifest-contracts-ast-015-ast-0223`](SPEC_STT.md#req-stt-03).

> **[Canonical Bundle Directory Layout Callout]**  
> `models/sherpa-zipformer-en-2023-06-26/`  
> `├── bindx.json                     (Canonical self-describing directory manifest)`  
> `├── encoder.onnx                   (Explicit relative entry point)`  
> `├── decoder.onnx                   (Explicit relative entry point)`  
> `├── joiner.onnx                    (Explicit relative entry point)`  
> `└── tokens.txt                     (Vocabulary tokens)`  

#### AST-01.5.1 Self-Describing Directory Manifest Envelope
###### req-ast-01-5-1
[![](https://img.shields.io/badge/-Shipped-2ea44f)](../TRACE.md#req-ast-01-5-1) ![](https://img.shields.io/badge/-Unverified-cf222e)
**Tests:** [`TC-AST-001`](../TESTING.md#4-model-assets--storage-test-cases-ast)
**Notes:** Structural co-presence detection gating STT classification.
**Summary:** Structural Pack Detection (encoder+decoder+joiner+tokens)
*   **Self-Describing Directory Manifest Envelope ([`AST-01.5.1`](#req-ast-01-5-1)):** The catalog scanner checks for a canonical `bindx.json` at the root of the directory.
    *   **Present:** The runtime directly loads all explicit relative paths mapped in `entry_points`, eliminating heuristic regex and filename stem-matching entirely.
    *   **Absent:** The scanner treats the folder as a raw directory containing standalone `.gguf` weights.
    *   **`LLAMA_CPP`:** A manifest whose `engine` is `LLAMA_CPP` does not replace the weights file with a directory row. `entry_points.weights` stays the catalog model, and the other entry points are companions in that same folder.

#### AST-01.5.2 Component Row Suppression & Atomic Ingestion
###### req-ast-01-5-2
[![](https://img.shields.io/badge/-Shipped-2ea44f)](../TRACE.md#req-ast-01-5-2) ![](https://img.shields.io/badge/-Unverified-cf222e)
**Tests:** [`TC-AST-001`](../TESTING.md#4-model-assets--storage-test-cases-ast)
**Notes:** Suppresses clutter of component shards; sums pack size.
**Summary:** Hide Component ONNX/Tokens Catalog Rows
*   **Component Row Suppression & Atomic Ingestion ([`AST-01.5.2`](#req-ast-01-5-2)):** The directory envelope represents a single atomic `LocalModelEntity` catalog row.
    *   **Hidden shards:** Component shards declared in `entry_points` (`encoder`, `decoder`, `joiner`, `tokens`, and for a `LLAMA_CPP` pack everything except `weights`) are never emitted as individual catalog rows.
    *   **Size:** Total disk size represents the aggregate byte sum of all declared entry points and envelope assets. For a llama pack that sum is stored on the weights row.

#### AST-01.5.3 Ready vs. Needs Setup Contract
###### req-ast-01-5-3
[![](https://img.shields.io/badge/-Shipped-2ea44f)](../TRACE.md#req-ast-01-5-3) ![](https://img.shields.io/badge/-Unverified-cf222e)
**Tests:** [`TC-AST-001`](../TESTING.md#4-model-assets--storage-test-cases-ast)
**Notes:** Single STT row; lists missing parts when pack is incomplete.
**Summary:** Ready vs Needs Setup by Component Completeness
*   **Ready vs. Needs Setup Contract ([`AST-01.5.3`](#req-ast-01-5-3)):**
    *   **Ready (`Modality.isUsable = true`):** All relative paths specified in `entry_points` exist and resolve for `SherpaSttEngine.loadExplicit`.
    *   **Needs Setup:** Incomplete packs render a single disabled **Needs Setup** STT row enumerating missing components, preventing clutter from broken shards.
*   **Dual Manifest Provisioning (Model Manager & Manual Slotting):**
    *   **Model Manager Auto-Generation:** In environments with BindX Manager (`bindx-ui`), the download and acquisition pipeline ([`AST-03.3`](#req-ast-03-3), [`AST-03.4`](#req-ast-03-4)) generates and writes `bindx.json` automatically upon downloading or extracting packs.
    *   **Standalone Manual Slotting:** For headless or bare runtime deployments (`bindx-service` without Model Manager), users manually place or slot a `bindx.json` directly into the bundle folder, or use an ADB slotting command (`install-and-run.bat [16]`) to generate/update the manifest without needing the manager UI.

### AST-01.6 Storage Access Framework (SAF) Direct Memory Mapping Pre-Flight Probing
###### req-ast-01-6
[![](https://img.shields.io/badge/-Shipped-2ea44f)](../TRACE.md#req-ast-01-6) ![](https://img.shields.io/badge/-CI%20Suite-2ea44f)
**Tests:** [TC-AST-001](../TESTING.md#4-model-assets--storage-test-cases-ast)
**Notes:** Shipped 2026-11-03. Pre-flight mmap probe on 4KB header during initial scan; catches ENODEV/EACCES/EINVAL on cloud/FUSE storage with user diagnostic warning. SafModelLoaderTest passed.
**Summary:** SAF Memory Mapping Pre-Flight Probing & Diagnostic Fallback
Native inference engines map `.gguf` model files into process virtual memory using POSIX `mmap(MAP_PRIVATE)` directly on detached file descriptors ([`ENG-01.1`](SPEC_ENG.md#req-eng-01-1)). To protect `:inference_worker` from native fatal crashes when users mount non-seekable or cloud-backed storage providers:
*   **4 KB Header Pre-Flight Probe:** Before registering a model file or initiating native runtime loading, `SafModelLoader` executes a non-destructive pre-flight probe testing `mmap` on the first 4 KB header page of the detached descriptor (`pfd.detachFd()`).
*   **Detection of Unsupported Storage:** File descriptors backed by cloud document providers (Google Drive, Microsoft OneDrive, Nextcloud), virtualized FUSE filesystems, or non-seekable encrypted storage throw `ENODEV` (POSIX 19: Operation not supported by device), `EACCES` (13), or `EINVAL` (22) during memory mapping attempts.
*   **Graceful User Guidance & Diagnostic Reporting:** If the probe fails, the runtime suppresses native initialization, prevents engine worker segfaults, marks the catalog entry with `isAvailable = false`, and surfaces an actionable user-facing diagnostic warning:
    > *"Storage location does not support direct memory mapping; please move model file to internal device storage."*

### AST-01.7 Scanned Storage Directory Total Footprint Reporting
###### req-ast-01-7
[![](https://img.shields.io/badge/-Shipped-2ea44f)](../TRACE.md#req-ast-01-7) ![](https://img.shields.io/badge/-CI%20Suite-2ea44f)
**Tests:** [`TC-AST-001`](../TESTING.md#4-model-assets--storage-test-cases-ast)
**Notes:** Shipped 2026-11-04. Calculates and surfaces total aggregate disk footprint of discovered weights, shards, manifests, companions, and sidecars in the Model Storage Directories section. SafModelLoaderTest and ModelStorageSummaryTest passed.
**Summary:** Scanned Storage Directory Total Footprint Reporting
*   **Total Scanned Folder Footprint ([`AST-01.7`](#req-ast-01-7)):** The SAF directory scanner traverses all registered tree URIs and internal model directories and sums the discovered files.
    *   **Counted:** Weight files, component shards (STT/TTS ONNX models), manifests, paired `mmproj`/`mtp` companions, and JSON sidecars.
    *   **Where it shows:** The total combined disk consumption (e.g., *"Total Model Storage: 4.8 GB across 5 models"*) and per-folder summaries are reported reactively in the Model Storage Directories section at the bottom of the Models tab, updating immediately on scan completion and model deletion.

---

## AST-02 JSON Metadata Sidecars & Capability Manifest
###### req-ast-02
[![](https://img.shields.io/badge/-Shipped-2ea44f)](../TRACE.md#req-ast-02) ![](https://img.shields.io/badge/-CI%20Suite-2ea44f)
**Tests:** [`TC-AST-002`](../TESTING.md#4-model-assets--storage-test-cases-ast)
**Notes:** Canonical `bindx.json` v1 directory manifests (zero legacy fallbacks), SQLite registry, and capability broadcast. Phone verified (2026-11-21).
**Cites:** [cite: [7](../TRACE.md#cite-7), [10](../TRACE.md#cite-10)]
Model attributes, runtime engine bindings and hardware requirements are defined in JSON metadata sidecars, deserialized into canonical envelopes and broadcast as a composite system capability manifest.

### AST-02.1 Sidecar Deserialization Schema & Canonical Envelopes
###### req-ast-02-1
[![](https://img.shields.io/badge/-Shipped-2ea44f)](../TRACE.md#req-ast-02-1) ![](https://img.shields.io/badge/-CI%20Suite-2ea44f)
**Tests:** [`TC-AST-002`](../TESTING.md#4-model-assets--storage-test-cases-ast)
**Notes:** Parses JSON attributes into LocalModelEntity.
**Summary:** Stem-Matched `.json` Sidecar Deserializer & SQLite
Rich model attributes, runtime engine bindings, and hardware requirements are defined via JSON metadata:

1. **Standalone Model Sidecars (`<stem>.json`):**
Matching the model file stem for standalone GGUF or LiteRT models:
```json
{
  "id": "qwen2.5-0.5b-instruct-q4_k_m",
  "display_name": "Qwen 2.5 0.5B Instruct",
  "modality": "TEXT_LLM",
  "modalities": ["TEXT_LLM"],
  "tier": "NANO",
  "context_window": 4096,
  "engine": "LLAMA_CPP",
  "ram_required_mb": 650,
  "hardware_target": "CPU_NEON"
}
```

2. **Canonical Directory Manifest Envelope (`bindx.json`):**
Placed at the root of multi-file bundle directories (e.g. Sherpa STT, multimodal companion bundles) to declare self-describing identity and relative entry points:
```json
{
  "manifest_version": 1,
  "id": "sherpa-zipformer-en-2023",
  "modality": "SPEECH_TO_TEXT",
  "engine": "SHERPA_ONNX",
  "entry_points": {
    "encoder": "encoder.onnx",
    "decoder": "decoder.onnx",
    "joiner": "joiner.onnx",
    "tokens": "tokens.txt"
  }
}
```

A llama.cpp folder uses this envelope only for fields BindX reads.

*   **Catalog row:** `entry_points.weights` is the GGUF that stays the catalog row, so the runtime can mmap it.
*   **Engine:** A `.gguf` weights entry is enough for the scanner to treat the pack as `LLAMA_CPP`. `engine` is omitted.
*   **mmproj:** The mmproj is not named here. BindX pairs the single file in that folder whose name contains `mmproj` and passes that path to llama.cpp. The weights GGUF does not point at it.
*   **Sidecar fields:** The scanner does not ingest `bindx.json` as a sidecar, so `id`, `display_name`, `modality`, `modalities`, and `tier` are not applied to this row.
*   **Modalities from the mmproj header:**
    *   STT is set when the header has `clip.has_audio_encoder`.
    *   TTS is set when it has `clip.has_gen_audio_encoder`.
    *   Vision is set when it has `clip.has_vision_encoder`.
    *   TEXT_LLM leads.

A QAIRT conversion is chipset-specific.

*   **Entry names:** The speech-out graph for a SoC is named for TTS and that chipset. `tts_sm8750` is the EPContext wrapper `tts-sm8750.onnx`, and `tts_sm8750_context` is `tts-sm8750.bin` beside it. The wrapper's `ep_cache_context` names that same binary.
*   **Which graph opens:** Speech-out opens the entry for this device's SoC and does not open another chipset's graph.
*   **Default:** When that entry exists and `tts_backend` is absent, the graph is the default.
*   **`tts_backend: gguf`:** This selects the speech graph inside the mmproj instead, and then the ONNX files are not required.
*   **Model Tuning:** "TTS Model" overrides that choice per model: NPU (preferred) or GGUF (CPU/GPU).
*   **NPU residency:** When NPU is selected, speech-out does not allocate the mmproj tensors that graph replaces. The codec and the feedback embedding still load from the mmproj. The check against the mmproj speech graph runs only for GGUF, because those weights are not resident on the NPU path.
*   **Turns:** Speech-out speaks the prompt one sentence at a time and joins the audio, because the model ends a turn at the end-of-audio frame.
*   **Manifest location:** Speech-out reads the manifest next to the loaded GGUF. It does not look in a fixed directory.
*   **LFM3-Omni:** LFM3-Omni uses the same TTS entry names in its own folder. Its vision tag still comes from the mmproj.
*   **`tts_rules`:** The same manifest may list `tts_rules`. `numbers` turns Numbers & raw digits on for that model when no speech preset is saved. Other speech-rule defaults stay as they are.

```json
{
  "manifest_version": 1,
  "tts_rules": ["numbers"],
  "entry_points": {
    "weights": "LFM3-Audio-2B-Q4_K_M.gguf",
    "tts_sm8750": "tts-sm8750.onnx",
    "tts_sm8750_context": "tts-sm8750.bin"
  }
}
```

### AST-02.2 Sidecar Requirement Matrix
###### req-ast-02-2
[![](https://img.shields.io/badge/-Shipped-2ea44f)](../TRACE.md#req-ast-02-2) ![](https://img.shields.io/badge/-CI%20Suite-2ea44f)
**Tests:** [`TC-AST-002`](../TESTING.md#4-model-assets--storage-test-cases-ast)
**Notes:** Distinguishes mandatory Piper JSON from optional GGUF/LiteRT sidecars.
**Summary:** Sidecar Requirement Matrix & Cache UI Indication
*   **Optional benchmark recommendation field (`AST-02.2`):** A TTS sidecar may carry `benchmark_recommendations`, keyed per model asset.
    *   **Contents:** The speech rule classes the [`TTS-07`](SPEC_TTS.md#req-tts-07) stress benchmark found necessary for that model.
    *   **Advisory:** The field sets the model default in the [`TTS-02.9`](SPEC_TTS.md#req-tts-02-9) resolution order and is auto-applied only when no user selection exists.
    *   **Absent:** Engines without the field keep the full rule set.

| Format / Target | Sidecar Requirement | Engine Parsing Behavior | Usability Gate |
| :--- | :--- | :--- | :--- |
| **Piper TTS (`.onnx`)** (`AST-02.2.1` [![](https://img.shields.io/badge/-Shipped-2ea44f)](../TRACE.md#req-ast-02-2-1)) | **Mandatory** (`.onnx.json`) | Engine reads `phoneme_id_map` and sample rate directly from JSON. | Deserialization failure results in invalid phonemes and empty audio. |
| **GGUF Models (`.gguf`)** (`AST-02.2.2` [![](https://img.shields.io/badge/-Shipped-2ea44f)](../TRACE.md#req-ast-02-2-2)) | **Optional** (`.json`) | Internal GGUF key-value metadata is read automatically by `llama.cpp`. | Optional overrides for display alias or context bounds. |
| **LiteRT (`.litertlm`)** (`AST-02.2.2`) | **Optional** (`.json`) | Model subgraphs and metadata are read from package boundaries. | Suppress false parse warnings on non-BindX JSON (`AST-02.2.4`). |
| **Sherpa STT Bundles** ([`AST-02.2.3`](#req-ast-02-2-3) [![](https://img.shields.io/badge/-Shipped-2ea44f)](../TRACE.md#req-ast-02-2-3)) | **Canonical Manifest (`bindx.json`)** | Scanner resolves explicit relative `entry_points` map (`encoder`, `decoder`, `joiner`, `tokens`). | Completeness gate (`AST-01.5.3`) on declared entry points. |
| **Whisper GGML (`.bin`)** (`AST-02.2.5` [![](https://img.shields.io/badge/-Shipped-2ea44f)](../TRACE.md#req-ast-02-2-5)) | **None** | Magic `0x67676d6c` plus Whisper hparams (`n_mels` 80 or 128, vocab, layers, known ftype). The filename is not a signal. | Ready as batch STT (`WHISPER_CPP`, format `GGML`). Tier follows `n_audio_layer` (tiny/base NANO, small SMALL, medium MEDIUM, large LARGE). Non-Whisper GGML and QNN/Genie `.bin` are not STT. |

#### AST-02.2.1 Sidecar Deserialization Requirement
###### req-ast-02-2-1
[![](https://img.shields.io/badge/-Shipped-2ea44f)](../TRACE.md#req-ast-02-2-1) ![](https://img.shields.io/badge/-CI%20Suite-2ea44f)
**Tests:** [`TC-AST-002`](../TESTING.md#4-model-assets--storage-test-cases-ast)
**Notes:** Phoneme mappings and sample rates required for synthesis.
**Summary:** Piper TTS `.onnx` Mandatory `.onnx.json` Sidecar
*   **Sidecar Deserialization Requirement ([`AST-02.2.1`](#req-ast-02-2-1)):** Piper requires both `.onnx` weights and the adjacent `.onnx.json` config containing `phoneme_id_map` and sample rate.
    *   **SAF:** Loading via Android Storage Access Framework (SAF) (`content://`) must parse the adjacent JSON descriptor. Failure to deserialize results in an empty phoneme dictionary and an unusable 0.5s audio chirp.
    *   **Storage:** Store Piper voices under app-specific storage (`file://`) to guarantee resolution.

#### AST-02.2.2 GGUF & LiteRT Optional Sidecars with Internal Cache
###### req-ast-02-2-2
[![](https://img.shields.io/badge/-Shipped-2ea44f)](../TRACE.md#req-ast-02-2-2) ![](https://img.shields.io/badge/-CI%20Suite-2ea44f)
**Tests:** [`TC-AST-002`](../TESTING.md#4-model-assets--storage-test-cases-ast)
**Notes:** Internal metadata extraction; sidecars optional for overrides.

#### AST-02.2.3 Sherpa STT Bundle Manifest
###### req-ast-02-2-3
[![](https://img.shields.io/badge/-Shipped-2ea44f)](../TRACE.md#req-ast-02-2-3) ![](https://img.shields.io/badge/-Unverified-cf222e)
**Tests:** [`TC-AST-002`](../TESTING.md#4-model-assets--storage-test-cases-ast)
**Notes:** No mandatory phoneme config; completeness dictates usability.
**Summary:** Sherpa STT Packs Optional Sidecar; Completeness Gate
*   **Sherpa STT Bundle Manifest ([`AST-02.2.3`](#req-ast-02-2-3)):** Sherpa STT bundles are indexed through a canonical `bindx.json` whose relative `entry_points` name the encoder, decoder, joiner and tokens files. The directory layout and manifest schema are specified in [`SPEC_STT.md`](SPEC_STT.md#req-stt-03) §3.

#### AST-02.2.4 LiteRT False Warning Suppression
###### req-ast-02-2-4
[![](https://img.shields.io/badge/-Shipped-2ea44f)](../TRACE.md#req-ast-02-2-4) ![](https://img.shields.io/badge/-Unverified-cf222e)
**Tests:** [`TC-AST-002`](../TESTING.md#4-model-assets--storage-test-cases-ast)
**Notes:** Suppresses spurious JSON parse warnings for LiteRT bundles.
**Summary:** Suppress False Sidecar JSON Warning on `.litertlm`
*   **LiteRT False Warning Suppression ([`AST-02.2.4`](#req-ast-02-2-4)):** Pass-1 catalog scanners must ignore or downgrade spurious `Error reading json` logs when arbitrary auxiliary JSON descriptors reside next to `.litertlm` bundles (sidecars are optional).
*   **UI & Cache Indication:** The UI clarifies that models generate internal cache files under application storage and do not strictly require adjacent JSON configs to function (except Piper TTS).
*   **Multi-Chip & Omnimodal Badging:** When a sidecar defines multiple modalities in `modalities[]` or comma-separated tags, the UI displays multiple compact chips. Omnimodal models render a distinct **Any↔Any** chip.

#### AST-02.2.5 Whisper GGML `.bin` Header Detection; Sidecar Optional
###### req-ast-02-2-5
[![](https://img.shields.io/badge/-Shipped-2ea44f)](../TRACE.md#req-ast-02-2-5) ![](https://img.shields.io/badge/-CI%20Suite-2ea44f)
**Tests:** [`TC-AST-002`](../TESTING.md#4-model-assets--storage-test-cases-ast)
**Notes:** whisper.cpp magic plus Whisper hparams indexes batch STT. Other GGML and QNN `.bin` stay off STT.

### AST-02.3 Composite System Capability Broadcast
###### req-ast-02-3
[![](https://img.shields.io/badge/-Shipped-2ea44f)](../TRACE.md#req-ast-02-3) ![](https://img.shields.io/badge/-CI%20Suite-2ea44f)
**Tests:** [`TC-AST-002`](../TESTING.md#4-model-assets--storage-test-cases-ast)
**Notes:** Exposes dynamic system capability manifest across AIDL.
**Summary:** Composite Capability Broadcast (`getSystemCapabilityManifest`)
The daemon indexes sidecars into an internal SQLite registry (`LocalModelEntity`), broadcasting composite capabilities across AIDL via `getSystemCapabilityManifest()`:

```kotlin
override fun getSystemCapabilityManifest(): CapabilityManifest {
    val activeModels = modelPool.getResidentModels()
    return CapabilityManifest(
        maxTextReasoningScore = activeModels.maxOfOrNull { it.capabilities.textReasoning } ?: 0,
        hasSpeechToText = activeModels.any { it.capabilities.stt > 60 },
        hasTextToSpeech = activeModels.any { it.capabilities.tts > 60 },
        hasVisionProcessing = activeModels.any { it.capabilities.vision > 50 },
        availableMemoryHeadroomMb = systemMemoryMonitor.getFreeRamMb(),
        supportedModalities = activeModels.flatMap { it.supportedModalities }.distinct()
    )
}
```

---

## AST-03 Curated Mobile Starter Pack & Acquisition (<500MB)
###### req-ast-03
[![](https://img.shields.io/badge/-Shipped-2ea44f)](../TRACE.md#req-ast-03) ![](https://img.shields.io/badge/-Manual%20Test-e3b341)
**Tests:** [`TC-AST-003`](../TESTING.md#4-model-assets--storage-test-cases-ast)
**Notes:** Lightweight suite and automated ADB/Manager installation workflows.[cite: [7](../TRACE.md#cite-7)]
**Cites:** [cite: [7](../TRACE.md#cite-7), [10](../TRACE.md#cite-10)]
A curated starter pack under 500 MB, verified for devices with 2.5 GB to 4 GB RAM, is acquired through acquisition pipelines, the in-app Manager, automated ADB ingestion and the Manager discovery marketplace.

### AST-03.1 Curated Lightweight Suite
###### req-ast-03-1
[![](https://img.shields.io/badge/-Shipped-2ea44f)](../TRACE.md#req-ast-03-1) ![](https://img.shields.io/badge/-Manual%20Test-e3b341)
**Tests:** [`TC-AST-003`](../TESTING.md#4-model-assets--storage-test-cases-ast)
**Notes:** Verified suite (<500MB per model, <1GB total footprint).
**Summary:** Curated Lightweight Mobile Model Definitions
Verified for devices with 2.5 GB to 4 GB RAM and $<1\text{ GB}$ total storage footprint:

| Modality | Model Name | Disk Size | Format | Runtime Engine |
| :--- | :--- | :--- | :--- | :--- |
| **Text LLM** | Qwen 2.5 0.5B Instruct | 398 MB | GGUF (`Q4_K_M`) | `llama.cpp` |
| **Text LLM (Ultra-light)** | SmolLM2 360M Instruct | 240 MB | GGUF (`Q4_K_M`) | `llama.cpp` |
| **Speech-to-Text (Streaming)** | Sherpa-ONNX Zipformer | ~65 MB | ONNX Bundle | Sherpa-ONNX |
| **Speech-to-Text (Batch)** | Whisper Tiny English | 75 MB | GGML / GGUF | `whisper.cpp` |
| **Speech-to-Text (Batch Q5)** | Whisper Tiny Q5_1 | 39 MB | GGML (`Q5_1`) | `whisper.cpp` |
| **Text-to-Speech (TTS)** | Piper en_US Lessac Medium | 35 MB | ONNX + JSON | `PiperTtsEngine` |

*   **Image Models Excluded:** Text-to-image checkpoints (e.g., Stable Diffusion checkpoints) exceed 1 GB and are governed separately under [`IMAGE_ROADMAP.md`](../IMAGE_ROADMAP.md) ([`IMG-01.7`](SPEC_IMAGE.md#req-img-01-7)); they are excluded from the starter suite. Leftover BK-SDM download entries in the install script and manager catalog are IRM-01.
*   **Manual Download Links:** Direct download URLs and manual setup instructions are maintained in [`MODEL_GUIDE.md`](../MODEL_GUIDE.md).

### AST-03.2 Acquisition Pipelines
###### req-ast-03-2
[![](https://img.shields.io/badge/-Shipped-2ea44f)](../TRACE.md#req-ast-03-2) ![](https://img.shields.io/badge/-Manual%20Test-e3b341)
**Tests:** [`TC-AST-003`](../TESTING.md#4-model-assets--storage-test-cases-ast)
**Notes:** CLI script downloads binaries, creates sidecars, pushes to device.
**Summary:** Automated ADB Starter Ingestion (`install-and-run.bat [15]`)

### AST-03.3 In-App Manager (`bindx-ui`)
###### req-ast-03-3
[![](https://img.shields.io/badge/-Shipped-2ea44f)](../TRACE.md#req-ast-03-3) ![](https://img.shields.io/badge/-Manual%20Test-e3b341)
**Tests:** [`TC-AST-003`](../TESTING.md#4-model-assets--storage-test-cases-ast)
**Notes:** In-app marketplace browser with background download service.
**Summary:** Manager In-App 1-Tap Downloader & Notifications

#### AST-03.3.1 Modality Compatibility Filter Table
###### req-ast-03-3-1
[![](https://img.shields.io/badge/-In%20Progress-dbab09)](../TRACE.md#req-ast-03-3-1) ![](https://img.shields.io/badge/-Manual%20Test-e3b341)
**Tests:** [`TC-AST-003`](../TESTING.md#4-model-assets--storage-test-cases-ast)
**Notes:** The compatible search applies a row only after that row's filters have been tried against the Hub and the hits are files BindX can load. Tried 2026-11-09. Text, vision, speech-to-text, and text-to-speech kept loadable files. Text-to-image and image edit stayed unset.
**Summary:** Modality Compatibility Filter Table
*   **Modality compatibility filter table ([`AST-03.3.1`](#req-ast-03-3-1)):** Model Manager keeps one table of Hugging Face query filters, one row per modality BindX can run.
    *   **What is sent:** The compatible search sends a row's filters and no others. A row whose filters are not set is not queried.
    *   **Chipset:** Chipset-specific files (a QNN context or a QNN speech graph) add the phone's SoC from [`AST-05.6`](#req-ast-05-6). A format that runs on any SoC does not add a chipset filter.
    *   **Where the query runs:** The query stays in `bindx-ui`. The daemon has no `INTERNET` permission.
    *   **Before a row can be checked:** Filling and testing the filter cells is required before the compatible search for that modality can be checked.

| Modality | Files BindX loads | Hugging Face filters | SoC qualifier |
| :--- | :--- | :--- | :--- |
| Text LLM | llama.cpp text GGUF with a standard quant; LiteRT-LM `.litertlm`; ONNX GenAI package (`model.onnx` + `genai_config.json`); flagship `.serialized.bin` named for this SoC | `pipeline_tag=text-generation&filter=gguf`; `filter=litertlm`; `pipeline_tag=text-generation&filter=onnx` | none for GGUF, LiteRT, and ONNX. A serialized bin is kept only when its name contains this phone's SoC (`SM8550`, `SM8650`, or `SM8750`) |
| Vision | that text GGUF plus an `mmproj` GGUF; a `.litertlm` whose Hub record is `image-text-to-text` | `pipeline_tag=image-text-to-text&filter=gguf`; `pipeline_tag=image-text-to-text&filter=litertlm` | none |
| Speech-to-text | whisper.cpp `ggml-*.bin`; a Sherpa directory with encoder, decoder, and joiner ONNX plus `tokens.txt` | `pipeline_tag=automatic-speech-recognition&filter=whisper.cpp`; `pipeline_tag=automatic-speech-recognition&filter=sherpa-onnx` | none |
| Text-to-speech | Piper `.onnx` beside `.onnx.json`; an `lfm3` GGUF with an mmproj in an LFM3-Omni or LFM3-Audio repo | `pipeline_tag=text-to-speech&filter=piper`; `search=LFM3&filter=gguf` | none. A `tts-<soc>` QNN graph is loadable and was not returned by these queries |
| Text-to-image | a directory with `bindx.json` plus text-encoder, UNet, and VAE context binaries | not set | the file's chipset, and the phone is a flagship SoC |
| Image edit | an EPContext folder whose `kind.txt` is `inpaint` and whose graphs are `text_encoder_npu`, `vae_encoder_npu`, `unet`, and `vae_decoder_npu` | not set | the file's chipset, and the phone is a flagship SoC |

A list query returns repositories and filenames. It does not return `gguf.architecture`.

*   **Live page:** The live page in [`AST-03.3.2`](#req-ast-03-3-2) keeps every repository and marks files from those names. `ModalityCompatibility` still holds the architecture check for a model record that includes it.
*   **Detail read (2026-11-09):** A detail read of the first page of each set query found files those runtimes open: Qwen2 GGUF (`qwen2`), Qwen3.5 / Gemma4 GGUF (`qwen35`, `qwen35moe`, `gemma4`), LiteRT-LM `.litertlm`, mmproj pairs, `ggml-*.bin`, Sherpa transducer directories, Piper `.onnx` + `.onnx.json`, and LFM3-Omni / LFM3-Audio.
*   **Rejected by that read:** A record with no architecture, an architecture of `clip` or an embedding encoder, or a quant name this runtime does not open. The list page does not perform that read.
*   **Phonon:** In this runtime Phonon is `flow_lm.onnx` plus `mimi_decoder.onnx`. The public Phonon repositories returned GGUF and safetensors instead, so that layout is not queried.
*   **Other speech names:** llama.cpp also names `qwen3tts` and `pockettts`. Speech-out in BindX opens an LFM3 mmproj decoder.
*   **Whisper:** Whisper weights that this tree opens are `ggml-*.bin` files. A GGUF tagged as whisper does not pass the speech-to-text check.
*   **Unset rows:** An SM8750 search (`search=sm8750`) returned no diffusion directory and no inpaint folder. `ZImageTurbo-QNN-SM8750` is a zip, which the QNN diffusion loader does not open. Those two rows stay unset and are not queried.

#### AST-03.3.2 Compatible Hub Search
###### req-ast-03-3-2
[![](https://img.shields.io/badge/-Shipped-2ea44f)](../TRACE.md#req-ast-03-3-2) ![](https://img.shields.io/badge/-Manual%20Test-e3b341)
**Tests:** [`TC-AST-003`](../TESTING.md#4-model-assets--storage-test-cases-ast)
**Notes:** The catalog stays a local list on the BindX tab. Each modality tab sends one Hub request. Compatible starts on. Turning it off keeps repositories this runtime cannot open, with the reason on the card.
**Summary:** Compatible Hugging Face Search
*   **Compatible Hub search ([`AST-03.3.2`](#req-ast-03-3-2)):** `model_catalog.json` stays its own list. The live list is separate.
    *   **Tabs:** The catalog viewport switches them with tabs along the bottom: BindX for the local list, then Text, Multi, STT, and TTS. A modality tab picks that modality.
    *   **Format and Compatible:** The format control picks one format from the tested rows of [`AST-03.3.1`](#req-ast-03-3-1). That same row has a Compatible toggle, and it starts on. That pair is one Hub request: one `pipeline_tag` and one `filter`, plus the text the user typed.
    *   **LFM3:** The Multi tab also offers LFM3. That chip asks for `pipeline_tag=any-to-any` with `filter=gguf` and `search=LFM3`, because the LFM3 Omni and Audio repositories use that tag. The TTS LFM3 chip keeps `text-to-speech`.
    *   **All formats:** Choosing all formats inside the selected modality omits the library `filter` and keeps the `pipeline_tag`. There is no all-modalities request, because repeated Hub filters are AND.
    *   **File names:** `full=true` returns the filenames on that response. File marks use those names: quant name, another chip in the name, and which files form a pack.
    *   **What stays on the page:** A repository stays on the page when its smallest actual model file fits in the phone's RAM, or when that size has not been read. Equal to that RAM stays.
    *   **Size:** The size is the smallest quant the runtime can load. That size is read from the GGUF header.
    *   **GGUF that counts:** A GGUF counts only when `general.type` is `model` and `general.architecture` is a text architecture this runtime opens.
    *   **GGUF that does not set the size:** A header that was read and does not match does not set it:
        *   a vision encoder (`deepseek4-vision`). `DeepSeek-V4-Flash-Vision-Encoder.gguf` is `deepseek4-vision` and does not set it
        *   a DSpark or DFlash drafter (`deepseek4-dspark`, `dflash`)
        *   an MTP file (`deepseek4_mtp_support`)
        *   an mmproj (`general.type` of `mmproj`)
        *   an imatrix
    *   **No tensors:** A file with no tensors does not set it.
    *   **Still a model file:** `DeepSeek-V4-Flash-Vision-Exp` stays a model file when its header says `deepseek4` and `model`.
    *   **Unread header:** A header that cannot be read leaves the repository on the page.
    *   **Other weights:** A LiteRT, GGML, or ONNX weight still counts, at that file's size.
    *   **Compatible on:** A repository is left off the page when its smallest actual model file is larger than the phone's RAM, when its file tree contains no recognized model files, or when every read header is not a model this runtime opens.
    *   **Compatible off:** Turning Compatible off keeps that repository on the page. Compatible off shows that page, including the repositories that cannot run.
    *   **Arrival order:** A row that fits is added as soon as its check finishes, and the rows stay in the Hub page order while the rest of that page is still being read.
    *   **Progress:** The progress line is at the bottom of the list, with `Scanning models...` under it, and it stays until that page, including an automatic next page, has been checked.
    *   **Empty page:** While Compatible is on and every model on a page is left off, the next page is loaded on its own, up to two further pages. The list then says nothing on that page can run on this phone.
    *   **Page length:** The page is not refilled to 25 after a row is left out.
    *   **Verified:** A live card whose repository id is in the catalog is marked verified.
    *   **Paging:** The list is paged and sorted by [`AST-03.3.3`](#req-ast-03-3-3).
    *   **Where the query runs:** The query stays in `bindx-ui`. The daemon has no `INTERNET` permission.

#### AST-03.3.3 Hub Pagination and Sort
###### req-ast-03-3-3
[![](https://img.shields.io/badge/-Shipped-2ea44f)](../TRACE.md#req-ast-03-3-3) ![](https://img.shields.io/badge/-Manual%20Test-e3b341)
**Tests:** [`TC-AST-003`](../TESTING.md#4-model-assets--storage-test-cases-ast)
**Notes:** The installed Models tab sort in [`AST-05.3.1`](#req-ast-05-3-1) is a different list and keeps its keys.
**Summary:** Hugging Face Pagination and Sort
*   **Hub pagination and sort ([`AST-03.3.3`](#req-ast-03-3-3)):** The live list requests one page of 25 models.
    *   **Load more:** A Load more button at the bottom of the list requests the next page, using the Hub's next-page cursor. While a page is still being checked, that spot shows the progress line instead of the button.
    *   **Automatic next page:** While Compatible is on and every model on that page is left off, the next page loads on its own, and that happens for at most two further pages. Compatible off shows the page that was loaded.
    *   **Sort:** Sort choices are downloads, likes, last modified, and trending. The request stays descending. There is no control for the least downloaded or least trending rows.
    *   **Installed list:** This sort does not change the installed-model sort bar ([`AST-05.3.1`](#req-ast-05-3-1)).

#### AST-03.3.4 Live Result Cards
###### req-ast-03-3-4
[![](https://img.shields.io/badge/-Shipped-2ea44f)](../TRACE.md#req-ast-03-3-4) ![](https://img.shields.io/badge/-Manual%20Test-e3b341)
**Tests:** [`TC-AST-003`](../TESTING.md#4-model-assets--storage-test-cases-ast)
**Notes:** List siblings have filenames and no byte size. A visible card reads that repository's file tree for the quant sizes. The RAM figure stays off until a size is known. The result card and Model Details read the weight GGUF header for text, the paired mmproj for vision, speech-in, and speech-out, and the `.litertlm` header for its sections. Video comes from a vision encoder plus the chat template. LFM3-Audio's shared template names video and does not add it. Model Details reuses the card's result for the same file and quant.
**Summary:** Live Hugging Face Cards from Model Info
*   **Live result cards ([`AST-03.3.4`](#req-ast-03-3-4)):** A live Hub result uses the catalog card (`ModelCatalogCard`): modality badge, format badge, and size.
    *   **Source of the badges:** Those fields come from the Hub model record (`pipeline_tag`, tags, library, `cardData`, and the listed files), not from the repository name. `image-text-to-text` includes text and vision until the file read returns. The result card and Model Details then read the same files.
    *   **GGUF read:** A GGUF range-reads the selected weight for `general.type` and `general.architecture`, and range-reads the mmproj paired with the selected quant.
    *   **Encoders:** Vision, speech-in, and speech-out come from `clip.has_vision_encoder`, `clip.has_audio_encoder`, and `clip.has_gen_audio_encoder`. A missing key means that encoder is absent.
    *   **Text:** Text is set when the weight header has `general.type` of `model` and `general.architecture` is one this runtime opens as a text model. When that header cannot be read, text is still set because the selected file is the weight.
    *   **Video:** Video is set when the paired mmproj has a vision encoder and `gguf.chat_template` names a video content type (`== "video"`, `<|video|>`, or `<|video_pad|>`). A projector with no vision encoder does not gain Video from a shared template (LFM3-Audio). When the mmproj cannot be read, a video template still adds Video to the tags already known.
    *   **Paired mmproj:** The paired mmproj is the quant match, else the one projector whose name has no quant token, else the only mmproj, else the shared full-precision projector in order F16, BF16, F32.
    *   **LiteRT-LM header:** A `.litertlm` range-reads its own header, which starts with `LITERTLM` and lists each section `model_type`.
        *   Text is `tf_lite_prefill_decode`, `tf_lite_prefill_decode_hw`, `tf_lite_prefill`, `tf_lite_decode`, `tf_lite_artisan_text_decoder`, `tf_lite_text_encoder`, or `tf_lite_embedder`.
        *   Vision is `tf_lite_vision_encoder`.
        *   Speech-in is `tf_lite_audio_encoder` or `tf_lite_audio_encoder_hw`.
        *   Video is `tf_lite_video_encoder`.
        *   An optional `litertlm_manifest.json` is not required.
        *   A failed read keeps the pipeline tags and is not reused.
    *   **Reuse:** Model Details reuses the result card's read for the same file and quant.
    *   **Sizes:** The list response names the files and omits their byte sizes. A visible card reads that repository's file tree and shows each quant's size in the quant list.
        *   A file marked other chip still shows that file's size, and the quant row puts a warning icon beside other chip.
        *   A file with no quant token in its name is labeled with the filename. That name ellipsizes so the size stays on the row.
        *   A GGUF quant's size is the sum of its weight shards. An mmproj included with that quant is not added to the size.
        *   A pack shows the sum of its files.
        *   When a repository has more than one file size, the card shows the low and the high.
        *   The RAM figure uses the lower size until the user picks a quant, then it uses that quant.
        *   When no size comes back, the card leaves the size blank and leaves the RAM figure off.
        *   It does not invent a weight from substrings such as `360m`, `0.5b`, `1b`, or `3b`, and it does not substitute a fixed weight.
    *   **Install-only fields:** Shader cache, the disable toggle, the local path, and tuning stay off this card because they exist only after install.
    *   **Other chipset:** A file whose name or tags name a different chipset uses the catalog card's existing incompatibility mark.
    *   **Recommended quant:** The recommended quant is the highest standard quant that fits in the phone's RAM. A file larger than that RAM is not recommended when another listed file fits.
    *   **Size used for the fit check:** The size used for that comparison, and for leaving a repository off the live list, is the smallest quant the runtime can load. That size is read from the GGUF header.
    *   **GGUF that counts:** A GGUF counts only when `general.type` is `model` and `general.architecture` is a text architecture this runtime opens.
    *   **GGUF that does not count:** A header that was read and does not match does not count:
        *   a vision encoder (`deepseek4-vision`). `DeepSeek-V4-Flash-Vision-Encoder.gguf` is `deepseek4-vision` and does not count
        *   a DSpark or DFlash drafter (`deepseek4-dspark`, `dflash`)
        *   an MTP file (`deepseek4_mtp_support`)
        *   an mmproj (`general.type` of `mmproj`)
        *   an imatrix
    *   **No tensors:** A file with no tensors does not count.
    *   **Still a model file:** `DeepSeek-V4-Flash-Vision-Exp` stays a model file when its header says `deepseek4` and `model`.
    *   **Unread header:** A header that cannot be read leaves the repository on the page.
    *   **Other weights:** A LiteRT, GGML, or ONNX weight still counts, at that file's size.
    *   **SoC preference:** When that pick is a LiteRT-LM file or a binary, a file whose name or folder contains this phone's SoC is recommended over one that does not.
    *   **Kept only because Compatible is off:** That repository puts an amber warning on the right of the author row, above the modality badge. The badge is one word, `Size`, `Architecture`, or `Files`. Tapping it opens a dialog titled `Not compatible:` plus that word.
        *   Size says the smallest model quantization offered is too large for this device's memory.
        *   Architecture names the architecture this runtime does not open.
        *   Files says none of the files are a model this runtime opens.

#### AST-03.3.5 Download Package Manifest
###### req-ast-03-3-5
[![](https://img.shields.io/badge/-Shipped-2ea44f)](../TRACE.md#req-ast-03-3-5) ![](https://img.shields.io/badge/-Manual%20Test-e3b341)
**Tests:** [`TC-AST-003`](../TESTING.md#4-model-assets--storage-test-cases-ast)
**Notes:** A model in model_catalog.json stays one tap unless it lists optional files ([`AST-03.3.6`](#req-ast-03-3-6)). A live model that is not in that catalog confirms the file list first. The companion mmproj is the quant match, else one unquantized projector, else the only projector, else F16, then BF16, then F32.
**Summary:** Editable Download Package Manifest
*   **Download package manifest ([`AST-03.3.5`](#req-ast-03-3-5)):** A model from `model_catalog.json`, including a starter model, downloads on one tap, unless that model lists optional files ([`AST-03.3.6`](#req-ast-03-3-6)). A live Hub model whose repository id is in that catalog does too. Any other live model opens the Download Package Manifest before the download starts.
    *   **Sheet:** The sheet fills the screen width so each file path can be read. A nested file shows its name, then its folder on the next line in smaller type. Model Details always lists the files for the selected quant, including when that list is one file, and each row shows that file's size. When no downloadable package is detected automatically for a repository, Model Details still shows the Download Package Manifest card with a `Select files manually` action and labels the top-bar action `Select Files` instead of `Download`; when a model has neither detected files nor a repository, Download is disabled.
    *   **Warnings:** The sheet says the model is unverified and may not work in BindX. When the checked files are larger than the phone's RAM, the sheet warns and still allows the download.
    *   **Selection:** The checked files are the package for the quant the user picked. The user can check or uncheck any file in the repository, then start the download. The proposal comes from the file tree.
    *   **GGUF package:** A GGUF quant is one package: a single file whose name contains the quant, or every shard of a split (`-00001-of-0000N.gguf`, `.gguf.part1of2`, or `.gguf-split-a`). A split that is missing a part is still listed, and the sheet says the list looks incomplete. Tokenizer and config files are not added to a GGUF package.
    *   **Companion mmproj:** The companion `mmproj` is the file whose quant token matches the selected weight. When none matches, the `mmproj` whose name has no quant token is used. When the folder has only one `mmproj`, that file is used. When several projectors remain, the shared full-precision file is used, in order F16, then BF16, then F32. A quant that matches none of those is left without a projector.
    *   **Safetensors or PyTorch:** A Safetensors or PyTorch model, including AWQ and GPTQ:
        *   When `weight_map` is read, the package is the files named by `model.safetensors.index.json` or `pytorch_model.bin.index.json`.
        *   Otherwise the package is the `model-*-of-*.safetensors` shards, or the single `model.safetensors` or `pytorch_model.bin`, plus the tokenizer and config files beside them (`config.json`, `generation_config.json`, `tokenizer.json`, `tokenizer_config.json`, `tokenizer.model`, `vocab.json`, `merges.txt`, `special_tokens_map.json`, `chat_template.jinja`, `preprocessor_config.json`, `quant_config.json`).
    *   **EXL2:** EXL2 is `measurement.json` plus the `.safetensors` beside it.
    *   **Subfolder:** A subfolder that has its own weights is its own package.
    *   **Resume:** Resume does not open the sheet again. Resume continues the file list that was confirmed. A file already in the folder is finished only when its size reaches the expected size. A shorter file is continued.

#### AST-03.3.6 Optional Package Files
###### req-ast-03-3-6
[![](https://img.shields.io/badge/-In%20Progress-dbab09)](../TRACE.md#req-ast-03-3-6) ![](https://img.shields.io/badge/-Manual%20Test-e3b341)
**Tests:** [`TC-AST-003`](../TESTING.md#4-model-assets--storage-test-cases-ast)
**Notes:** Phonon 31M lists the English Gradium voices. The local pack also has aria, herald, narrator, and default.bin. Those four are not in the public voice repository, so they are not listed. Resume keeps the selection. An installed model can add the voices that are still missing without a second copy of the weights. That add-on leaves bindx.json in place. A `.bin` voice already in the folder counts as the matching `.safetensors` file.
**Summary:** Optional Files On a Catalog Download
*   **Optional package files ([`AST-03.3.6`](#req-ast-03-3-6)):** A catalog package may list optional files beside its required files.
    *   **Each optional file:** A display name, a path inside the model folder, an https URL, and a size in bytes. The package also has one description of that optional set.
    *   **Required files:** The required files are always downloaded and are not checkboxes.
    *   **Picker:** When the user taps Download on a catalog model that lists optional files, Model Manager opens a picker before the download starts. The picker shows that description, then each item's name and size. The user can check one item, check several, choose Select all, or leave every item unchecked. Unchecked items are skipped. The download is the required files plus the checked items.
    *   **Resume:** Resume does not open the picker again and continues the file list that was confirmed.
    *   **No optional files:** A catalog model with no optional files stays one tap ([`AST-03.3.5`](#req-ast-03-3-5)).
    *   **Phonon 31M (`phonon-31m-en`):** Lists the 25 English catalogue voices and 12 English character voices from `gradium/phonon-voices`, saved under `voices/` by display name. Each file is 256,136 bytes. The required pack still includes `voices/default-voice.safetensors`.
    *   **Add voices:** When that model is already installed and some optional files are missing from its folder, Model Details shows Add voices while no download for that model is running or paused. The label is Add files when an optional path is outside `voices/`. The same picker opens.
    *   **Already present:** A file already in the folder at its catalog size is marked installed and cannot be checked. A `.bin` file counts for the matching `.safetensors` name, and a `.safetensors` file counts for the matching `.bin` name, when that file's size is greater than zero.
    *   **Select all:** Select all checks only the missing files. Leaving every missing file unchecked adds nothing.
    *   **Add-on download:** The download contains only the checked files and writes them into the existing model folder. That download leaves `bindx.json` in place. Resume of that download does not open the picker again.
    *   **After the files land:** A voice file added to that model's `voices/` folder is included the next time Model Manager asks the daemon for models. The Playground voice list and the Voice Sampler show that list, including voices that were not in the folder at the first scan. A voice name of several words keeps the spaces from its filename, and a later pass of that list keeps those spaces, so the sampler loads that file.

### AST-03.4 Automated ADB Starter Ingestion (`install-and-run.bat`)
###### req-ast-03-4
[![](https://img.shields.io/badge/-Shipped-2ea44f)](../TRACE.md#req-ast-03-4) ![](https://img.shields.io/badge/-Manual%20Test-e3b341)
**Tests:** [`TC-AST-003`](../TESTING.md#4-model-assets--storage-test-cases-ast)
**Notes:** Isolates models with companion artifacts (projectors, configs) into dedicated folders.
**Summary:** Folder-Organized Model Acquisition & Companion Isolation
*   **Automated ADB Starter Ingestion (`install-and-run.bat`) ([`AST-03.2`](#req-ast-03-2)):** The script is a developer convenience and does not write BindX metadata JSON. End users place files in a SAF folder themselves.
    *   **Option `[15]`:** Downloads verified starter weight files via `curl` and pushes those files to app storage.
    *   **Option `[14]`:** Scans PC LM Studio paths (`~/.lmstudio/models/` or `C:\Users\<user>\.lmstudio\models\`) and transfers discovered GGUFs directly.
*   **In-App Manager (`bindx-ui`) ([`AST-03.3`](#req-ast-03-3)):** 1-tap download cards for starter models, live Hugging Face marketplace browser, and background download progress notifications (`FOREGROUND_SERVICE_DATA_SYNC`).
    *   **Pause and Cancel:** A running download offers Pause and Cancel. Pause keeps the partial file and the next download continues it. Cancel deletes the partial. Stopping a download does not add a failure row.
    *   **Catalog card:** A paused download stays visible on the catalog model card as a pause icon with its percent. A download in progress on that card keeps the gauge and the percent.
    *   **Off the catalog:** That percent shows on the Catalog tab and the download row stays off the other tabs.
    *   **Status card:** The catalog status card is padded down from the top of the list. It uses plain text, not a badge: Starting until the downloaded byte count moves, then Downloading with the percent and the downloaded size over the total size. While bytes are moving, that line also shows the speed in MB/s and the remaining time as ETA. The shade and the status row refresh at most once a second.
    *   **Paused row:** A paused row uses that same plain text with Paused, and offers Resume and Cancel as buttons.
    *   **Progress:** The progress bar under the text is green. The notification shade shows the same text. The model page shows the same text and the green progress bar.
    *   **Open:** Opening that notification or the catalog status row opens the model. Resume continues from the bytes already stored.
*   **Folder-Organized Companion Isolation ([`AST-03.4`](#req-ast-03-4)):** When downloading models with companion artifacts, the acquisition engine must isolate the bundle into a dedicated model subdirectory (e.g., `models/<model-id>/` or `models/<family-scale>/`) to guarantee unambiguous auto-pairing and prevent filename collisions or combinatorial pollution.
    *   **Companions:** Multimodal projectors `mmproj*.gguf`, speculative draft models `mtp*.gguf`, Piper `.onnx.json` configs, and multi-shard STT/vision components.

### AST-03.5 Model Manager Discovery Marketplace
###### req-ast-03-5
[![](https://img.shields.io/badge/-Shipped-2ea44f)](../TRACE.md#req-ast-03-5) ![](https://img.shields.io/badge/-Manual%20Test-e3b341)
**Tests:** [`TC-AST-003`](../TESTING.md#4-model-assets--storage-test-cases-ast)
**Notes:** Dedicated discovery store tabs, installed status badges, store and APK links. Failure rows are Manager-owned (`DownloadFailureRecordTest`); Dismiss deletes one row.
**Summary:** Model Manager Discovery Marketplace (Models & Apps Tabs)
*   **Model Manager Discovery Marketplace ([`AST-03.5`](#req-ast-03-5)):** BindX Model Manager (`bindx-ui`) provides dedicated discovery surfaces structured around **Models** and **Apps** tabs to eliminate friction in discovering and provisioning on-device neural capabilities:
    *   *Models & Apps Discovery Tabs:* Distinct sections focused on exploring compatible neural weights and discovering ecosystem applications supporting BindX.
    *   *Installed State Awareness:* Model Manager inspects package manager UID bindings and local model directories, marking already installed apps and resident models with distinct badges and primary actions (*"Use"* / *"Open"* vs *"Download"* / *"Install"*). The installed-model list is the daemon scan, not a second scan in `bindx-ui`.
    *   *Store & Distribution Routing:* App install cards route to Google Play Store listing when published, or link to verified external APK hosting locations.
    *   *Atomic Bundle Provisioning:* Downloading any model bundles companion sidecar JSON, templates, and directory manifests into dedicated directories ([`AST-03.4`](#req-ast-03-4)) automatically.
    *   *Service Navigation Links:* Quick links ("My Models", "My Apps") take the user directly back to core BindX Service local management. Each app-to-app link shows the target app's launcher icon so the jump reads as an app, and both directions carry it: the BindX app links to BindX Manager and BindX Manager links to the BindX app.
    *   *Failures Are Manager Rows, Not WorkManager Rows:* A failed download is recorded in the Manager's own `download_failures` table when the worker fails (`DownloadFailure.record`, keyed by the work id), because WorkManager keeps finished work in its own database and exposes no per-row delete.
        *   The card lists those rows. Dismiss deletes exactly the dismissed row, so dismissing one never clears the others.
        *   The list is Dismiss-only (no retry row), because a failure is normally a bad catalog link or config.
    *   *Failure-Card Fixture:* Removed `bk-sdm-tiny-lcm-qnn-sm8750` from `model_catalog.json` (2026-11-25) since weights are not uploaded.
    *   *Row Sizes Come From The Row's URL:* A catalog file's `size_bytes`, and the `size_text` summed from them, are the bytes that URL serves, never the size of a copy on a PC.
        *   The progress total, the speed, the ETA, the card size, and the RAM figure all read those numbers. The downloader checks no hash, so a stale byte count is the only signal. `scripts/catalog_file_identity.py` records `sha256` the same way.
        *   A pinned URL is the subject of its own benchmark. Moving a pin to new bytes without a new measurement leaves the card quoting a result no file produced, so a pin sits on the bytes that were measured and moves only with a fresh figure.

---

## AST-04 Declarative Recipes & Seamless Onboarding
###### req-ast-04
[![](https://img.shields.io/badge/-Shipped-2ea44f)](../TRACE.md#req-ast-04) ![](https://img.shields.io/badge/-Manual%20Test-e3b341)
**Tests:** [`TC-AST-004`](../TESTING.md#4-model-assets--storage-test-cases-ast)
**Notes:** Shipped 2026-11-25. Batched `AiRecipe` SDK builder, BindX Service Wishlist, optional Model Manager fulfillment, and Play Install Referrer.[cite: [10](../TRACE.md#cite-10)]
**Cites:** [cite: [10](../TRACE.md#cite-10)]
Spoke apps declare capability prerequisites as a single batched declarative recipe sent to BindX Service (`org.bindx.runtime`), without hardcoding file paths, managing downloads, or assuming Model Manager (`org.bindx.manager`) is installed.

### AST-04.1 Declarative Prerequisite Builder
###### req-ast-04-1
[![](https://img.shields.io/badge/-Shipped-2ea44f)](../TRACE.md#req-ast-04-1) ![](https://img.shields.io/badge/-CI%20Suite-2ea44f)
**Tests:** [`TC-AST-004`](../TESTING.md#4-model-assets--storage-test-cases-ast)
**Notes:** Shipped 2026-11-25. Batched, grouped `AiRecipe` declaration and quiet-by-default `BindXClient.ensureReady(recipe)`.
**Summary:** `AiRecipe` Specification & `BindXClient.ensureReady()` Contract
Spoke applications send their full recipe once (never per-feature popups) as one or more **capability groups** (`AiRecipeGroup`), each carrying its own justification, constraints, and optional priority-ordered list of tested model IDs:

```kotlin
val notesRecipe = AiRecipe(
    callingAppName = "Offline Notes",
    groups = listOf(
        AiRecipeGroup(
            groupId = "summarizer",
            requiredModality = Modality.TEXT_LLM,
            minTier = Tier.MEDIUM,
            minContext = 4096,
            testedModelIds = listOf("gemma-4-E2B-it", "qwen3.5-2b-instruct-q4"),
            purpose = "Enables offline meeting summaries without sending data to the cloud."
        ),
        AiRecipeGroup(
            groupId = "voice-notes",
            requiredModality = Modality.STT,
            purpose = "Transcribes recorded meetings on-device."
        )
    )
)
```

*   **BindX Service as Single Entry Point:** All recipes go to **BindX Service** (`org.bindx.runtime`). Apps never assume Model Manager (`org.bindx.manager`) is installed.
*   **Quiet by Default & Degraded States:** `BindXClient.ensureReady(recipe)` returns a structured result (`Ready`, `Degraded` with unmet groups, or `ServiceMissing`) so the app handles missing models/modalities and degraded states quietly unless the developer explicitly chooses to surface onboarding UX (for example, when BindX Service is absent or an exact tested model is critical).
*   **First-Start Discovery Even When Met:** Even when a group is already satisfied by an installed model, BindX surfaces the recipe's recommended models on first registration so the user can add them to their wishlist for later research or dismiss the already-met list.

#### Canonical Onboarding Notification Copy & Multi-Step Flow

When the BindX runtime (`org.bindx.runtime`) is absent and an app chooses to surface onboarding:
> *"This app uses on-device intelligence and requires a one-time installation of a helper application. You will need to authorize this app and any others once and install the required intelligence package. Continue, or use the app without intelligence."*

*   **Standardized Naming & No Dark Patterns:** User-facing UI standardizes on **BindX** (or **BindX Service**) and **BindX Manager** (never `"Model Manager"`, `"Daemon"`, or `"Hub"`). All cancel, skip, and dismiss actions are rendered as explicit outlined/contained buttons (`OutlinedButton` / `Button`), never low-contrast text-only links.
*   **Consistent Multi-Step Progress Indicator:** A shared onboarding step indicator (`Install BindX → Select Folder → Approve App → Get Models`) is carried consistently from the Spoke app through BindX to BindX Manager so the user can step through with a simple Next / Yes interaction, an easy **Cancel / Close** button, and a **Learn More** (`https://www.bindx.dev`) link at every step.
*   **Continue (Play Store CTA):** Non-scary, Play Store-styled install button (never red) with both the Google Play and BindX icons, alongside a hero graphic linking the requesting app icon to the BindX logo, proceeding to `market://details?id=org.bindx.runtime&referrer=...`.
*   **Use Without Intelligence:** First-class spoke callback providing graceful degradation.
*   **Connected Degraded State:** When connected to BindX without required models, the spoke displays a compact informative card with **BindX** and optional **BindX Manager** icons placed directly on the action buttons (fitting cleanly without clipping), explaining both local model downloads and Web API connections via BindX Manager, with an explicit **Cancel** button (browse app/sessions), **Continue**, and `https://www.bindx.dev`. Non-functional chat/model input bars are hidden until at least one model is available.

### AST-04.2 Cross-App Recipe Fulfillment & BindX Wishlist
###### req-ast-04-2
[![](https://img.shields.io/badge/-Shipped-2ea44f)](../TRACE.md#req-ast-04-2) ![](https://img.shields.io/badge/-CI%20Suite-2ea44f)
**Tests:** [`TC-AST-004`](../TESTING.md#4-model-assets--storage-test-cases-ast)
**Notes:** Shipped 2026-11-25. BindX Service Recipe Wishlist (Models + Apps tabs) and ephemeral Model Manager `FULFILL_RECIPE` handoff.
**Summary:** BindX Wishlist & Ephemeral Manager Fulfillment (`ACTION_FULFILL_RECIPE`)
*   **BindX Service Owns the Wishlist:** Unmet (and first-start recommended) recipe groups are persisted in BindX Service's Room database as a **Recipe Wishlist**, keyed by calling app, group ID, priority-ordered `testedModelIds`, constraints, `purpose` (what capability is blocked), and state (`UNMET`, `MET`, `WISHLISTED`, `DISMISSED`).
*   **Hub UI Surfaces:**
    *   **Models Tab:** An overall **Wishlist** notification bar displaying requesting app icons (tapping an icon switches to the Apps tab and highlights that app's card) and opening the full-screen requirements view across all apps.
    *   **Apps Tab:** Displays an accurate count badge and, once an app is present/approved, a per-app row reading `"This app has missing requirements"` with an explicit `"View"` action button opening that app's requested model IDs, unmet filters, and capability explanations.
    *   **Full-Screen Requirements View:** Replaces any constrained modal sheet and never uses `"Recipe"` wording or screaming snake case (`TEXT_LLM`, `UNMET`) in user-facing UI (tier badges use compact uppercase `NANO`/`SMALL`/`MEDIUM`/`LARGE` matching modality badge height). Shows the requesting app icon/name once at the top, a met requirements summary at the top, compact filter badges, and grouped tables by modality/tier. Each suggested model row has 4 single-icon actions with a header info-tooltip legend: (1) save to independent wishlist, (2) ignore, (3) find in BindX Manager now, (4) `?` explain unlocked functionality (falling back to a generic modality/model explanation when `purpose` is omitted).
    *   **Consistent Tappable Badges:** Every displayed badge in the UI (modality, multimodal, tier, etc.) is tappable to show an explanatory info tooltip.
    *   **Manual Dismiss & Auto-Clear:** Every wishlist item is manually dismissable/acknowledgeable if the user prefers another model or wants to ignore it. Whenever a newly downloaded or SAF-added model is indexed by BindX Service, any wishlist filters/items satisfied by that model are removed automatically.
*   **Ephemeral BindX Manager Handoff (`org.bindx.manager.action.FULFILL_RECIPE`):** When BindX Manager is installed, BindX Service can deep-link selected wishlist filters or model IDs to BindX Manager:
    *   Uses an in-place **Required Models** checklist view reusing existing `ModelCatalogCard` and Hugging Face search components rather than a modal sheet, showing all requested modalities (each with its own Hugging Face search button carrying the Hugging Face logo) and checking off satisfied requirements automatically as models download, noting the user only needs **1 model per modality** (or **1 omni model**) and can also connect a **Web API in Settings**, while keeping the dismissable checklist bar visible while browsing/searching.
    *   When opened via deep link during onboarding, any SAF folder confirmation stays in-place within the onboarding card rather than popping a separate modal; when opened standalone with no deep link, BindX Manager checks BindX's SAF folder setting first and shows the existing shared-folder confirmation if present.
    *   Tapping download enqueues into `ModelDownloadWorker` (which owns progress cards and notifications) and **dismisses the sheet immediately** — it does not stay open waiting for the download or force the user back to the calling app.
    *   Model Manager does **not** persist these recipe filters: once Model Manager is closed and reopened, the ephemeral filters/model lists are gone and the user returns to BindX to trigger the flow again if needed.

### AST-04.3 BindX Service Missing (Play Store Install Referrer)
###### req-ast-04-3
[![](https://img.shields.io/badge/-Shipped-2ea44f)](../TRACE.md#req-ast-04-3) ![](https://img.shields.io/badge/-CI%20Suite-2ea44f)
**Tests:** [`TC-AST-004`](../TESTING.md#4-model-assets--storage-test-cases-ast)
**Notes:** Shipped 2026-11-25. Encodes recipe params into Play Store referrer for `org.bindx.runtime` and reads via local Binder IPC on first launch.
**Summary:** Google Play Install Referrer Loop for BindX Service
*   **Missing BindX Service:** When `org.bindx.runtime` is not installed, the SDK formats the batched app approval, requested modalities, and recipe into the Play Store URI referrer (`market://details?id=org.bindx.runtime&referrer=...`).
*   **Local Binder IPC Only (`SEC-01` Safe):** Upon first launch of `bindx-service`, `com.android.installreferrer:installreferrer` reads the referrer from Play Store over **local Binder IPC** (requiring zero `INTERNET` permission, preserving [`SEC-01`](SPEC_SEC.md#req-sec-01)).
*   **Strict Payload Validation & Guided First-Run Sequence:** `bindx-service` validates the decoded referrer against known `Modality` values and safe identifier rules (never arbitrary URLs), creates a **pending-approval entry right away** in the Apps tab, and guides the user through the shared step flow:
    1. Informative welcome explaining what was installed and what remains (with easy **Cancel / Close** and `https://www.bindx.dev`).
    2. **SAF folder selection** first (Step 1 of BindX setup).
    3. **App approval** prompt for the pending-approval entry.
    4. **Missing models notification** with a choice to provision manually or via **Model Manager** (Play Store deep link), where Model Manager checks BindX's selected SAF folder first on initial setup.

#### Comparison of Onboarding Approaches

| Approach | User Steps | Friction Points | Play Store Safety |
| :--- | :--- | :--- | :--- |
| **Manual Catalog** | 7-9 steps | High drop-off; user gets lost in technical jargon. | 100% compliant |
| **Recipe Deep Link / Referrer** | 2 taps | Minimal; user sees immediate context and explanation. | 100% compliant |
| **Bundled Silent APK Installer** | 1 tap | Requires rooting or device admin permissions. | Immediate Play Store ban |

### AST-04.4 Onboarding Simulation Harness & Mock Play Store Testing Flow
###### req-ast-04-4
[![](https://img.shields.io/badge/-Shipped-2ea44f)](../TRACE.md#req-ast-04-4) ![](https://img.shields.io/badge/-Manual%20Test-e3b341)
**Tests:** [`TC-AST-004`](../TESTING.md#4-model-assets--storage-test-cases-ast)
**Notes:** Shipped 2026-11-25. Separate Mock Play Store app, SDK debug redirect flag, enhanced `install-and-run.bat`, and `scripts/test_onboarding_harness.ps1` ADB funnel.
**Summary:** Onboarding Simulation Harness & Mock Store Flow
*   **Debug Redirect & Separate Mock Play Store App:** A debug flag in the SDK / Spoke routes `market://details?id=org.bindx.runtime&referrer=...` (and `org.bindx.manager`) to a separate **Mock Play Store** app instead of the real Play Store.
*   **Enhanced `install-and-run.bat` & Non-Destructive `.ignore` Staging:** `install-and-run.bat` is updated to load models dynamically from `model_catalog.json` / `bindx-platform/models`, hide/uninstall staged apps and existing on-device models non-destructively via `.ignore`, provide a **Restore All** option to put everything back in one action, and support fast `.ignore` restore so simulated model installs are recognized immediately by BindX without deleting or re-downloading large weights.
*   **ADB Harness & Install Signal (`scripts/test_onboarding_harness.ps1`):**
    *   *Pre-Installed Reset:* The harness resets Spoke / BindX Service state (non-destructively hiding staged models/apps) to simulate a missing runtime.
    *   *Mock Play Store View:* Tapping "Install" in the Spoke onboarding prompt opens the Mock Play Store page (marketing copy, screenshots, "Install" button) with the captured referrer.
    *   *Signal & Install:* Pressing "Install" in the Mock Play Store emits a structured logcat/broadcast signal containing the target package and captured referrer. `scripts/test_onboarding_harness.ps1` watches for that signal, runs `adb install -r` for `bindx-service`, injects the captured referrer via debug broadcast/intent to simulate `InstallReferrerClient`, and launches the blank service.
    *   *Blank Service & Wishlist Clear:* The user picks a SAF folder ([`AST-01`](#req-ast-01)), approves the pending app, sees the missing-models notification, and fast-restores/indexes matching models to clear the wishlist automatically.

---

## AST-05 Model Selection Governance & UI Filtering
###### req-ast-05
[![](https://img.shields.io/badge/-Future-6e7681)](../TRACE.md#req-ast-05) ![](https://img.shields.io/badge/-CI%20Suite-2ea44f)
**Tests:** [`TC-AST-005`](../TESTING.md#4-model-assets--storage-test-cases-ast)
**Notes:** Structured assignment, granular enable toggles, and modern card UI.[cite: [5](../TRACE.md#cite-5)]
**Cites:** [cite: [5](../TRACE.md#cite-5)]
Spoke apps select models through structured constraint filters with no silent fallbacks, and the Manager governs models with enable/disable controls, sorting and filtering, model cards, hardware-aware recommendations and aliases.

### AST-05.1 Structured Model Assignment
###### req-ast-05-1
[![](https://img.shields.io/badge/-Shipped-2ea44f)](../TRACE.md#req-ast-05-1) ![](https://img.shields.io/badge/-CI%20Suite-2ea44f)
**Tests:** [`TC-AST-005`](../TESTING.md#4-model-assets--storage-test-cases-ast)
**Notes:** Shipped 2026-11-25. Transparent `ModelAssigned` descriptors (`allowFallback = true` default; opt-in strict refusal).
**Summary:** Structured Model Assignment (`ModelAssigned`, Transparent Fallback)
*   **Constraint Filters & Transparent `ModelAssigned`:** Spoke apps specify constraint filters (`modality`, `family`, `minContext`, `maxSize`, `minTier`, optional priority-ordered `testedModelIds`) and receive structured descriptors (`match = EXACT | FILTER | FALLBACK`, `modelId`, `displayName`, `family`, `tier`, `context`).
*   **`allowFallback = true` by Default:** By default, BindX returns the best available user-permitted model and marks `match = FALLBACK` (with `InferenceAckReason.MODEL_SUBSTITUTION` on inference turns) so developers can see whether what is offered matches what they tested. Callers may set `allowFallback = false` only when they explicitly want a refusal if no installed model meets the constraints.
*   **Model Volatility & Rough-Proxy Note:** Models evolve rapidly; demanding a specific model risks pinning an outdated one, and a name or family mismatch does not imply the offered model is worse. `ModelTier` (`NANO` / `SMALL` / `MEDIUM` / `LARGE`) is only a rough file-size / parameter-scale proxy — newer smaller models frequently outperform older larger models.
*   **Non-Redundant Metadata:** `family` is parsed from weight headers (e.g., GGUF `general.architecture`) at scan/registration time into `LocalModelEntity` and is **not** duplicated in `bindx.json`.
*   **User-Controlled Routing & Web API Tiers:** Apps do not decide whether a user pipes Web API or LAN models to them; Hub per-app Web API filtering (`SEC-04.7`) and user favorites (`AST-05.11`) govern routing. Web API models are not assumed to be `LARGE` (a LAN server may host a nano model); Model Manager resolves their tier from metadata or Hugging Face name lookup on registration. Matching candidates follow [`AST-05.11`](#req-ast-05-11) favorite order first.

### AST-05.2 Granular Model Enable/Disable Controls
###### req-ast-05-2
[![](https://img.shields.io/badge/-Future-6e7681)](../TRACE.md#req-ast-05-2) ![](https://img.shields.io/badge/-Unverified-cf222e)
**Tests:** [`TC-AST-005`](../TESTING.md#4-model-assets--storage-test-cases-ast)
**Notes:** Persistent user controls to disable loaded models globally or per app.
**Summary:** Granular Model Enable/Disable Controls (Global & App)
Users can toggle loaded models globally or per calling application. Disabled models are excluded from `getAvailableModels` queries and never assigned to inference tasks.

### AST-05.3 Models Tab Redesign (Sort & Filter)
###### req-ast-05-3
[![](https://img.shields.io/badge/-Shipped-2ea44f)](../TRACE.md#req-ast-05-3) ![](https://img.shields.io/badge/-CI%20Suite-2ea44f)
**Tests:** [`TC-AST-005`](../TESTING.md#4-model-assets--storage-test-cases-ast)
**Notes:** Shipped 2026-11-04. Shared hierarchical filter and sort bar (`ModalityFilterBar`) across BindX Service, Model Manager, and Spoke Chat (`ModalityFilterTest`, `PickListFilterTest`).
**Summary:** Models Tab Sort & Filter Redesign

#### AST-05.3.1 Top-Level Sort Bar
###### req-ast-05-3-1
[![](https://img.shields.io/badge/-Shipped-2ea44f)](../TRACE.md#req-ast-05-3-1) ![](https://img.shields.io/badge/-CI%20Suite-2ea44f)
**Tests:** [`TC-AST-005`](../TESTING.md#4-model-assets--storage-test-cases-ast)
**Notes:** Shipped 2026-11-04. Right-aligned `Sort:` button with key selection (`A-Z`, `Modality`, `Size`, `Format`, `Tier`) and ascending/descending arrow toggle (`↑`/`↓`) (`ModalityFilterTest`).
**Summary:** Dynamic Sort Bar (Modality+Size, Name, Format)
*   **Top-Level Sort Bar ([`AST-05.3.1`](#req-ast-05-3-1)):** Right-aligned `"Sort: <Key> ↑/↓"` button that opens a sort popover to toggle ascending/descending order (`↑` / `↓`, e.g., `A-Z` / `Z-A`) or choose a sort key (`A-Z`, `Modality` $\rightarrow$ File Size descending, `Size`, `Format`, `Tier`).

#### AST-05.3.2 Filter Chips Bar
###### req-ast-05-3-2
[![](https://img.shields.io/badge/-Shipped-2ea44f)](../TRACE.md#req-ast-05-3-2) ![](https://img.shields.io/badge/-CI%20Suite-2ea44f)
**Tests:** [`TC-AST-005`](../TESTING.md#4-model-assets--storage-test-cases-ast)
**Notes:** Shipped 2026-11-04. Hierarchical `"Show: All"` / `"Showing: ..."` filter menu with categories (`Modality`, `Tier`, `Format`, `Accel Capability`, `Current Accel`) and `Reset` (`ModalityFilterTest`).
**Summary:** Filter Chips Bar (Modality & Backend Chips)
*   **Filter Chips Bar ([`AST-05.3.2`](#req-ast-05-3-2)):** Left-aligned `"Show: All"` button that opens a hierarchical category menu (`Modality`, `Tier`, `Format`, `Accel Capability`, `Current Accel`). Selecting a value adds it as a removable chip after `"Showing:"` (e.g., `"Showing: STT ×"`), and a top-level `Reset` action clears all active filters back to `"Show: All"`. Shared across BindX Service, Model Manager, and Spoke Chat.

#### AST-05.3.3 Name Search On Model Lists
###### req-ast-05-3-3
[![](https://img.shields.io/badge/-Shipped-2ea44f)](../TRACE.md#req-ast-05-3-3) ![](https://img.shields.io/badge/-CI%20Suite-2ea44f)
**Tests:** [`TC-AST-005`](../TESTING.md#4-model-assets--storage-test-cases-ast)
**Notes:** Shipped 2026-11-16. Name field on the shared list bar (`ModalityFilterTest`, `PickListFilterTest`). Screens were not opened.
**Summary:** Name Search On Hub, Model Manager, And Spoke Model Lists
*   **Name Search ([`AST-05.3.3`](#req-ast-05-3-3)):** Every model list in BindX Service, Model Manager, and Spoke Chat has a name field above its filters. The match is a case-insensitive substring of the row name. A blank field keeps every row. `Reset` clears filter chips and does not clear the name field. The field stays visible when the list is too short to show the filter and sort row. Spoke platform rows (system speech) are included in the name match and stay at the top when they match. The Model Manager catalog, installed Models tab, Playground picker, benchmark candidate picker, curated-set model list, API tab, and the Web API discovery checklist all use this field. The Hugging Face marketplace keeps its own search box.

#### AST-05.3.4 Model List Count
###### req-ast-05-3-4
[![](https://img.shields.io/badge/-Shipped-2ea44f)](../TRACE.md#req-ast-05-3-4) ![](https://img.shields.io/badge/-CI%20Suite-2ea44f)
**Tests:** [`TC-AST-005`](../TESTING.md#4-model-assets--storage-test-cases-ast)
**Notes:** Shipped 2026-11-19. Heading count and closed filter summary (`ModelListCountTest`, 7 passed; `ModalityFilterTest`, 10 passed). Screens were not opened.
**Summary:** Model-list headings show how many models are listed
*   **Filtered model count ([`AST-05.3.4`](#req-ast-05-3-4)):** Every model list in BindX Service, Model Manager, and Spoke Chat shows its count in the heading. Nothing narrowing the list writes the title plus `(M)`. A name query, a filter chip, or the origin cycle writes the title plus `(N of M)`. There is no space before the parenthesis. `N` is the rows still shown. `M` is the rows in that list before the name field, the chips, and the origin cycle. A Spoke modality list uses the modality name, so the text list reads `Text engine(M)` and, while filtered, `Text engine(N of M)`. The API tab heading reads `API Models(M)` and, while filtered, `API Models(N of M)`. The filter summary still shows `N of M` while the list is narrowed, and stays `Show: All` when it is not. `Reset` still clears only the chips. The Hugging Face marketplace is unchanged.

#### AST-05.3.5 Local And API Origin Cycle
###### req-ast-05-3-5
[![](https://img.shields.io/badge/-Shipped-2ea44f)](../TRACE.md#req-ast-05-3-5) ![](https://img.shields.io/badge/-CI%20Suite-2ea44f)
**Tests:** [`TC-AST-005`](../TESTING.md#4-model-assets--storage-test-cases-ast)
**Notes:** Shipped 2026-11-19. Origin cycle (`OriginCycleTest`, 5 passed; `ApiCatalogFilterTest`, 2 passed; `ModalityFilterTest`, 10 passed; `ModelListCountTest`, 7 passed). Screens were not opened.
**Summary:** Cycle All, Local, API, and API up
*   **Origin cycle ([`AST-05.3.5`](#req-ast-05-3-5)):** A model list that contains at least one Web API model shows one button beside the filter summary. Each tap cycles `All`, `Local`, `API`, and `API up`, then back to `All`. The button is absent when that list has no Web API model and the origin cycle is not narrowed; when the origin cycle is narrowed (e.g., persisted `Local`, `API`, or `API up`), the button remains visible so the user can cycle back to `All`. `All` shows local and Web API rows, including a disconnected Web API model. `Local` hides Web API rows. `API` shows only Web API rows, including disconnected ones. `API up` shows only Web API rows whose latest liveness check succeeded with no error, the connected rule in [`AST-05.10.7`](#req-ast-05-10-7). Disconnected rows keep the badge from [`AST-05.10.6`](#req-ast-05-10-6). `Reset` does not change the cycle. The selected cycle state persists across reopening model selectors/lists (stored separately for general lists and `apiOnly` lists). On the Model Manager API tab this button replaces the Live switch. The tab does not show both, and its `(i)` explains the cycle.

### AST-05.4 Modern Model Card Component
###### req-ast-05-4
[![](https://img.shields.io/badge/-Shipped-2ea44f)](../TRACE.md#req-ast-05-4) ![](https://img.shields.io/badge/-Manual%20Test-e3b341)
**Tests:** [`TC-AST-005`](../TESTING.md#4-model-assets--storage-test-cases-ast)
**Notes:** Scannable 2-line layout with chips, tier bars, and details sheet.
**Summary:** Modern Model Card UI Component (Multi-Line Layout)
*   **Responsive 2-Line Layout:**
    *   **Top Line:** Model display name (with subtle 18x18dp `⊘` icon-only pill and card dimming if disabled), IBM Carbon modality task icon, and format/library badge (`GGUF`, `LiteRT`, `GGML`, `ONNX`, `Safetensors`, `BIN`).
    *   **Bottom Line:**
        *   File size.
        *   Compiled shader cache size, scanned from `litert_cache/` or runtime storage.
        *   Context window.
        *   Tier badge with an upward-filling horizontal 4-bar indicator.
        *   Compact target chip (`🟢 NPU`, `🟢 GPU`, `🟢 CPU`, `🟡 CPU`, turning to muted `⚪ Disabled` when disabled), dynamically reflecting tuning acceleration preferences (`Prefer GPU` $\rightarrow$ `🟢 GPU`) per [`ENG-16.1`](SPEC_ENG.md#req-eng-16-1) / [`AST-05.4.2`](#req-ast-05-4-2) (chosen path, not a false Fallback label; immediate refresh on save).
    *   **Details Sheet:** Tapping opens storage paths, persistent disable toggles, rename/delete actions, and parameter tuning knobs.

#### AST-05.4.1 Reactive Model Card Cache Invalidation
###### req-ast-05-4-1
[![](https://img.shields.io/badge/-Shipped-2ea44f)](../TRACE.md#req-ast-05-4-1) ![](https://img.shields.io/badge/-CI%20Suite-2ea44f)
**Tests:** [`TC-AST-005`](../TESTING.md#4-model-assets--storage-test-cases-ast)
**Notes:** Shipped 2026-11-03. `ModelCacheRefreshTest` passed 5/0 on `b38a4bb4`. The card recomputes cache size on resume and when `litert_cache` or a file in the cache/files root changes. The Models screen was not opened.
*   **Reactive Model Card Cache Invalidation ([`AST-05.4.1`](#req-ast-05-4-1)):** Refresh model card cache sizes on `Lifecycle.Event.ON_RESUME` or directory modification observation so displayed shader/cache sizes update immediately following internal or external cache purges (resolving stale `cacheBytes` in Compose `remember`).

#### AST-05.4.2 Model Card Accelerator Chip Immediate Refresh
###### req-ast-05-4-2
[![](https://img.shields.io/badge/-Shipped-2ea44f)](../TRACE.md#req-ast-05-4-2) ![](https://img.shields.io/badge/-Manual%20Test-e3b341)
**Tests:** [`TC-AST-005`](../TESTING.md#4-model-assets--storage-test-cases-ast)
**Notes:** Fixed: `ModelItemRow` observes `accel_$modelId` via OnSharedPreferenceChangeListener so the compact NPU/GPU/CPU chip refreshes immediately on tuning-sheet save (no tab switch).
*   **Model Card Accelerator Chip Immediate Refresh ([`AST-05.4.2`](#req-ast-05-4-2)):** After the user changes acceleration (e.g. Gemma 4 NPU -> GPU) and taps Save, the compact target chip on the models list must update immediately to the chosen backend without requiring a tab leave/return to force recomposition.

#### AST-05.4.3 Tool Capability Icon
###### req-ast-05-4-3
[![](https://img.shields.io/badge/-Shipped-2ea44f)](../TRACE.md#req-ast-05-4-3) ![](https://img.shields.io/badge/-CI%20Suite-2ea44f)
**Tests:** [`TC-AST-005`](../TESTING.md#4-model-assets--storage-test-cases-ast)
**Notes:** Shipped 2026-11-19. `ToolCallCapabilityTest` passed 4/0 and `GgufChatTemplateTest` passed 2/0. Screens were not opened.
**Summary:** Tool icon on cards, and on the parking strip while tools run
*   **Tool capability icon ([`AST-05.4.3`](#req-ast-05-4-3)):** A model that can call tools shows a tool icon on the modality icon row of its card in BindX Service, Model Manager, and Spoke Chat. The icon is not a modality the pipeline can load. While a tool call is in flight, the Spoke parking strip shows and animates this same tools icon ([`SPOKE-07.1`](SPEC_SPOKE.md#req-spoke-07-1)). Loading, warming up, and ordinary text replies that are not calling tools do not show it. The modality filter gains a Tools value that keeps rows with the icon. A GGUF can call tools when its chat-template caps report `supports_tools`. A `.litertlm` can call tools. A Web API model can call tools when its protocol accepts tool schemas (OpenAI Chat Completions, OpenAI Responses, Anthropic Messages, Gemini). Any other on-device format cannot. The icon stays hidden until that fact is known. A readable GGUF reports the caps from the template without loading the weights. Spoke uses the same fact on the toolbox ([`SPOKE-15`](SPEC_SPOKE.md#req-spoke-15)). Hub `ModelTuningSheet` provides a per-model **Tool Calling** override switch (with an info tooltip clarifying that enabling it does not grant tool-calling ability to a model that cannot handle tools) which overrides `canCallTools` across cards and Spoke's toolbox.
*   **Thinking capability gating (`canThink`):** A readable local GGUF whose chat template does not support thinking or immediately closes thinking when `enable_thinking = true` (e.g. LFM3-Omni emitting `<think></think>`) reports `canThink = false` without loading weights, runs with thinking off (`maxThoughtTokens = 0`, zero thought context reserve), and hides thinking-budget controls in Hub Model Tuning and Spoke Chat. For Web API models, `canThink` is tri-state (`true` / `false` / `null`): derived strictly from explicit provider metadata (`supported_parameters`, Gemini `thinking`, `capabilities.thinking`/`reasoning`) or proved from `llama-server` `/props` `chat_template` via the same Jinja probe — never assumed from a model-name registry. When `canThink == false`, thinking is forced off and Thinking controls are hidden; when `null` (unknown), Thinking controls remain visible. If a model's template claims thinking support and thinking is enabled, yet 2 consecutive non-trivial turns on the current conversation branch (at least 5 words or 25 non-whitespace characters, or with turn attachments/audio or tool rounds; ignoring trivial prompts like "hi"/"hello") produce no reasoning, Spoke Chat surfaces a hint with a deep link (`TUNE_FOCUS_THINKING`) to Hub `ModelTuningSheet` so the user can disable thinking for that model. Once a model produces any reasoning on a turn, a persistent per-model flag (`model_ever_thought_<id>`) suppresses this warning permanently for that model.

### AST-05.5 Help Text Pruning via Inline Tooltips (`?`)
###### req-ast-05-5
[![](https://img.shields.io/badge/-Shipped-2ea44f)](../TRACE.md#req-ast-05-5) ![](https://img.shields.io/badge/-CI%20Suite-2ea44f)
**Tests:** [`TC-AST-005`](../TESTING.md#4-model-assets--storage-test-cases-ast)
**Notes:** Shipped 2026-11-04. Replaces verbose explanation paragraphs across catalog, tuning sheets, and settings with inline `InfoIconButton` (`?`) popovers, `InfoTextLink` dialogs, and sidecar/cache status indicators (`SidecarGeneratorTest`, `ModelItemRow`, `ModelTuningSheet`).
**Summary:** Help Text Pruning via Inline Tooltips (`?` Popovers) & Sidecar/Cache Requirement Badges
Replaces verbose block explanation paragraphs across catalog and settings screens with standard inline `IconButton` question marks (`?`) displaying concise `TooltipBox` popovers or lightweight info dialogs on tap. Surfaces explicit `Sidecar Required` (with 1-tap sidecar JSON generator) and clickable `⚡ Cache Required` badges on model cards.

### AST-05.6 Hardware-Asset UI Recommendations
###### req-ast-05-6
[![](https://img.shields.io/badge/-Shipped-2ea44f)](../TRACE.md#req-ast-05-6) ![](https://img.shields.io/badge/-CI%20Suite-2ea44f)
**Tests:** [`TC-AST-005`](../TESTING.md#4-model-assets--storage-test-cases-ast)
**Notes:** Shipped 2026-11-04. Recommends models and runtime targets based on detected chipset (`HardwareAssetMatrix.preDownloadRecommendation`, `ModalityFilterTest`).
**Summary:** Hardware-Asset Pre-Download SoC Recommendations
Pre-download chipset detection recommends `.serialized.bin` / LiteRT NPU for Qualcomm Hexagon targets, and GGUF/CPU for unaccelerated SoCs.

### AST-05.7 User Model Aliasing
###### req-ast-05-7
[![](https://img.shields.io/badge/-Shipped-2ea44f)](../TRACE.md#req-ast-05-7) ![](https://img.shields.io/badge/-Manual%20Test-e3b341)
**Tests:** [`TC-AST-005`](../TESTING.md#4-model-assets--storage-test-cases-ast)
**Notes:** Custom friendly model display names stored in local preferences.
**Summary:** User Model Friendly Display Aliasing
Users can assign friendly custom names (e.g., `"Qwen 2.5 Mini"`) stored in local preferences without mutating underlying `modelId` or architecture tags in audit records and tuning sheets.

### AST-05.8 Model Recency & Usage-Driven Storage Management
###### req-ast-05-8
[![](https://img.shields.io/badge/-Future-6e7681)](../TRACE.md#req-ast-05-8) ![](https://img.shields.io/badge/-Unverified-cf222e)
**Tests:** [`TC-AST-005`](../TESTING.md#4-model-assets--storage-test-cases-ast)
**Notes:** Tracks last accessed timestamp and inference frequency; flags dormant models for deletion or benchmarking.
**Summary:** Model Recency & Usage-Driven Storage Management
*   **Usage Telemetry Tracking ([`AST-05.8`](#req-ast-05-8)):** The local model metadata registry maintains lightweight usage counters: `last_used_timestamp`, `total_inferences_count`, and `cumulative_tokens_generated`.
*   **Dormant Model Clues & Cleanup Prompting:** When a model has not been invoked for an extended period (e.g. $>30$ days), the Model Manager UI surfaces a subtle status badge (*"Unused for 45 days"*) and provides contextual recommendations:
    *   *Reclaim Storage:* 1-tap option to delete the inactive model weights and sidecars to free up internal or SD card storage.
    *   *Comparative Benchmark:* Prompt to run the Multi-Model Benchmark Harness ([`ENG-13`](SPEC_ENG.md#req-eng-13)) comparing the dormant model against active models to verify whether newer models have surpassed it in tok/s or response quality.

### AST-05.9 Scroll-Aware Tab Chrome (Hub & Model Manager)
###### req-ast-05-9
[![](https://img.shields.io/badge/-Shipped-2ea44f)](../TRACE.md#req-ast-05-9) ![](https://img.shields.io/badge/-Manual%20Test-e3b341)
**Tests:** [`TC-AST-005`](../TESTING.md#4-model-assets--storage-test-cases-ast)
**Notes:** Decision logic is JVM-tested (`ScrollCollapseTest`); the chrome itself is phone-checked on both dashboards (2026-07-27).
**Summary:** Scroll-Aware Shared Tab Chrome (`:bindx-common`)
*   **One Chrome Primitive ([`AST-05.9`](#req-ast-05-9)):** The dashboard top bar is one shared component in `:bindx-common` (`ScrollAwareTopBar` + `ScrollCollapseState`), used by the BindX Hub (`HubDashboard`) and the Model Manager (`ManagerDashboard`), so both dashboards collapse identically. Both dashboards render the shared `DashboardBrandHeader` (app icon, app name, and green tagline) above the tab row (`BindX` with `ic_bindx_logo` in the Hub; `BindX Manager` with `ic_bindx_manager_logo` in the Manager).
    *   **Status inset:** The chrome always reserves the status bar inset, so the tab row stays below the notification bar whether or not a header is present.
*   **Proportional, Not Threshold:** Chrome state is a progress value from 0 (open) to 1 (collapsed), moved by gesture pixels across the chrome's own travel.
    *   **Travel:** `ScrollCollapse.TAB_TRAVEL_DP` (38 dp tab row) plus the natural header height the bar measures. As progress increases, the header slides upward out of its clip bounds at its natural height (never shrinking the icon or getting covered by the tabs).
    *   **Fraction:** The chrome renders at that fraction of its travel, so it starts moving on the first pixel of a scroll instead of all at once.
    *   **Gesture split:** The chrome claims its travel from a gesture *before* the list: chrome shrink pixels + list scroll pixels = finger pixels, so the row under the finger does not drift.
    *   **At an end:** Once the chrome is at either end of its travel every pixel belongs to the list.
    *   **Reselect:** A tap on the already-selected tab eases it back to 0.
*   **Direction:** Dragging content up (away from the top, negative `y` in `LazyListState` terms) raises progress. Dragging content down (back toward the top, positive `y`) lowers it at the same rate.
    *   A downward delta the list cannot take means the list is already at its top, so the chrome is fully open.
    *   Progress is clamped at 0 and 1.
    *   The keyboard (IME) forces full collapse.
*   **At Full Progress:**
    *   The `DashboardBrandHeader` (app icon, app name, and green tagline) has scrolled up and out of the top bar in both BindX and BindX Manager.
    *   The tab row is at `34 dp` instead of `72 dp`.
    *   The icon has faded out.
    *   Each tab shows its name alone (13 sp shrink-to-fit).
    *   The Models/Apps count badges are hidden (they clip at the collapsed height).
*   **Sources:** The chrome moves on `NestedScrollSource.UserInput` (drag) and `SideEffect` (fling), the same test as FollowStream.
    *   Pixels the list cannot take (a short list already at its top) still move the chrome.
    *   Compose 1.7 has no `ProgrammaticChange` source, so `SideEffect` also covers programmatic scroll — accepted: fling-driven collapse is worth more than excluding programmatic scroll (2026-07-27).
*   **Tab Content:** The icon block and the count badge are centered inside the tab, and the badge sits inside the icon block so the shrinking height cannot cut it off (badge hidden past half collapse, where it would clip).

### AST-05.10 Web API Model Provisioning, Hub Sync & Tuning
###### req-ast-05-10
[![](https://img.shields.io/badge/-Future-6e7681)](../TRACE.md#req-ast-05-10) ![](https://img.shields.io/badge/-Unverified-cf222e)
**Tests:** [`TC-AST-005`](../TESTING.md#4-model-assets--storage-test-cases-ast)
**Notes:** Model Manager UI provisioning form in Settings, dynamic 5th API tab navigation, Hub catalog sync, and API-specific tuning sheet.
**Summary:** Web API Model Management, Hub Catalog Sync & API Tuning
Comprehensive Web API model integration across Model Manager and BindX Hub:

#### AST-05.10.1 Web API Model Provisioning Form & Settings UI
###### req-ast-05-10-1
[![](https://img.shields.io/badge/-Shipped-2ea44f)](../TRACE.md#req-ast-05-10-1) ![](https://img.shields.io/badge/-CI%20Suite-2ea44f)
**Tests:** [`TC-AST-005`](../TESTING.md#4-model-assets--storage-test-cases-ast)
**Notes:** "Add Web API Model" in Model Manager Settings with protocol and auth inputs.
**Summary:** Web API Model Provisioning Form & Settings UI
*   **Web API Model Provisioning Form ([`AST-05.10.1`](#req-ast-05-10-1)):** Model Manager (`bindx-ui`) Settings tab provides a dedicated section titled **"Add Web API Model"**. Tapping it surfaces an input form to register external model endpoints:
    *   *Form Fields:* Friendly **Name**, **Base URL** (`https://` required for non-LAN hosts; `http://` permitted only for local LAN / loopback addresses per [`SEC-04.8`](SPEC_SEC.md#req-sec-04-8)), **API Protocol** dropdown (`OpenAI Chat Completions`, `OpenAI Responses`, `Anthropic Messages`), optional **Models Path** override (defaulting per protocol conventions, e.g. `/v1/models`), and **Auth** (API key / bearer token stored securely in the Keystore vault per [`SEC-04.6`](SPEC_SEC.md#req-sec-04-6)).
    *   *Selection Checklist & Add Confirmation:* Presents retrieved models in a checklist with all items selected by default. Tapping **"Add"** commits the selected models to the local database, syncs them to BindX Hub (`:bindx-service`), and immediately routes the user to the API tab.
    *   *Endpoint Lifecycle Management:* Users can edit an endpoint's Base URL or API key, re-fetch/sync its model list, or remove individual API models or an entire endpoint from the API tab or Settings.

#### AST-05.10.2 Tiered Metadata Parser & 4-Tier Modality Resolution
###### req-ast-05-10-2
[![](https://img.shields.io/badge/-Shipped-2ea44f)](../TRACE.md#req-ast-05-10-2) ![](https://img.shields.io/badge/-CI%20Suite-2ea44f)
**Tests:** [`TC-AST-005`](../TESTING.md#4-model-assets--storage-test-cases-ast)
**Notes:** Zero active probing invariant, prefix registry, honest default Text, fail-fast gating.
**Summary:** Tiered Metadata Parser & Modality Resolution
*   **Tiered Metadata Parser & Modality Resolution ([`AST-05.10.2`](#req-ast-05-10-2)):** Tapping **"Load models"** queries `{baseUrl}{modelsPath}` and normalizes the payload across disparate upstream schemas without performing active capability probing:
    *   **Zero Active Probing Invariant:** BindX strictly forbids sending test inference requests (e.g. 1x1 image test tokens) during model discovery to prevent token consumption, 429 rate-limiting, and severe local LAN side effects (such as forced sequential model swapping in Ollama / LM Studio).
    *   **Envelope Normalization:** Handles standard `data` array envelopes (OpenAI, Anthropic, OpenRouter) and `models` array envelopes (Gemini, stripping `models/` prefix from canonical IDs).
    *   **4-Tier Modality Resolution Pipeline:**
        *   *Tier 1 (Authoritative API Schema):* Ingests explicit schema fields when present (OpenRouter `architecture.input_modalities` / `output_modalities`, or local extended endpoints like LM Studio `/api/v0/models` `type == "vlm"`).
        *   *Tier 2 (High-Confidence Static Registry):* Matches canonical model family prefixes against a lightweight bundled registry (`gemini-2*`, `gemini-3*`, `gpt-4o*`, `gpt-4.1*`, `gpt-5*`, `o3*`, `o4*`, `claude-3*`, `claude-4*`, `pixtral*`, `qwen2.5-vl*`, `qwen3-vl*`, `gemma-3*`, `gemma-4*`, `llama-4*`, `llava*`, `internvl*`, `minicpm-v*` → `Text + Vision`). Filters or tags non-chat endpoints (`text-embedding*`, `whisper*`, `tts-*`, `dall-e*`, `gpt-image*`, `sora*`).
        *   *Tier 3 (Honest Default):* Unmatched or custom models (e.g. fine-tunes on private vLLM/llama-server) default strictly to `Text`. A model configured with default `Text` modality is **never** selectable or usable for integrated/coupled Vision or Speech-In in Spoke apps. Attaching Lane 3 vision frames or Lane 4 audio to a model that is not verified or explicitly configured for that modality is rejected fail-fast with `ERROR_BAD_REQUEST` (no silent pass-through).
        *   *Tier 4 (Manual Override / On-Demand Probe):* Users can manually toggle modality chips (`Vision / Image Input`, `Audio Input`, `Speech Output / TTS`) or trigger an explicit one-off test probe in `ModelTuningSheet` / Details Sheet. Only after a modality is explicitly detected or manually enabled by the user does BindX advertise that capability in `hasCapability()` and `getAvailableModelsJson()`, unlocking it for Spoke app selection and execution.
    *   **Modality Provenance Attribution:** Tracks `modalitySource` (`API_SCHEMA`, `KNOWN_REGISTRY`, `DEFAULT_TEXT`, `USER_OVERRIDE`) to display subtle source tooltips in the details sheet without cluttering model cards.
    *   **Context Window Resolution:** Resolves input context defensively: `meta.n_ctx` (loaded `llama-server` runtime context) → configured `--ctx-size` / `-c` in `status.args` or `ctx-size` in `status.preset` (`llama-server` router) → `context_length` → `inputTokenLimit` → `max_model_len` → `context_window` → prefix heuristic (`gpt-4o`/`o1`/`o3` → 128k–200k, `claude-3`/`claude-4` → 200k, `gemini-2`/`gemini-3` → 1M).
    *   **Max Output Limit:** Extracts `outputTokenLimit` (Gemini) or `top_provider.max_completion_tokens` (OpenRouter) to bound the Max Tokens knob in `ModelTuningSheet`.
    *   **Human-Readable Display Names:** Prefers `display_name` (Anthropic) / `displayName` (Gemini) / `name` (OpenRouter) over raw model slugs.
    *   **Dynamic Capabilities Detection:** Parses `supported_parameters` (OpenRouter), `thinking` (Gemini), `capabilities.thinking`/`reasoning`, and `llama-server` `/props` `chat_template` (via the native Jinja probe) to dynamically gate Top-K and Thinking Effort controls (`canThink`: `true` / `false` / `null`) without assuming from model IDs or a model-name registry. `llama-server` `/props` is never queried automatically during **"Load models"** (preventing forced router-mode model swaps); instead, `chat_template` is probed in three ways: lazily when a model is selected/loaded (or completes inference without a cached template), manually per-model from `ModelTuningSheet`, or manually in bulk via **"Probe props"** in Web API Settings. When `canThink == false`, Thinking controls are hidden; when `canThink == null` (unknown) or `true`, Thinking Effort controls (`Off`, `Low`, `Med`, `High`, `Custom`) are exposed without a redundant boolean Reasoning toggle.
    *   **Flexible Extra Metadata Map:** Ingests upstream provider metadata (`owned_by`, `pricing.prompt`/`pricing.completion`, `description`, `expiration_date`/`deprecated`) into a schemaless key-value map for card disclosure.

#### AST-05.10.3 Dynamic 5th "API" Top Navigation Tab & Model Cards
###### req-ast-05-10-3
[![](https://img.shields.io/badge/-Shipped-2ea44f)](../TRACE.md#req-ast-05-10-3) ![](https://img.shields.io/badge/-Manual%20Test-e3b341)
**Tests:** [`TC-AST-005`](../TESTING.md#4-model-assets--storage-test-cases-ast)
**Notes:** Placed right of Catalog; visible when >=1 API model configured; Catalog card parity; phone verified (2026-11-14).
**Summary:** Dynamic 5th "API" Top Navigation Tab & Model Cards
*   **Dynamic 5th "API" Top Navigation Tab ([`AST-05.10.3`](#req-ast-05-10-3)):**
    *   *Placement & Visibility:* Positioned directly to the right of the **"Catalog"** tab in `ManagerDashboard`. The tab becomes visible once at least one external Web API endpoint or model is configured (and hides when none exist).
    *   *API Model Cards:* Displays model cards matching the layout and visual structure of the local/market Catalog cards:
        *   **Author:** Displays the friendly configured API Name.
        *   **Model Name:** Displays the human-readable display title (with raw ID in detail/subtitle).
        *   **Capabilities & Context:** Modality chips (`Text`, `Vision`) and resolved context window size.
        *   **Card Metadata Badges & Details:** Displays pricing/tier clues (`$X / 1M tokens` or `Free Tier` chip where available), deprecation warnings (`expiration_date`), ownership (`owned_by`), and upstream description on the summary card and details sheet.

#### AST-05.10.4 Hub Catalog Scan-Safe Persistence & Client Visibility
###### req-ast-05-10-4
[![](https://img.shields.io/badge/-Shipped-2ea44f)](../TRACE.md#req-ast-05-10-4) ![](https://img.shields.io/badge/-Unverified-cf222e)
**Tests:** [`TC-AST-005`](../TESTING.md#4-model-assets--storage-test-cases-ast)
**Notes:** isCloud flag, SafModelLoader rescan immunity, ModelItemRow cloud badging, allowWebApi filtering.
**Summary:** Hub Catalog Scan-Safe Persistence & Visibility
*   **Hub Catalog Persistence & Client Visibility ([`AST-05.10.4`](#req-ast-05-10-4)):**
    *   *Scan-Safe Persistence:* Web API models synced to `:bindx-service` are stored with a distinct origin/flag (`isCloud = true` / `format = "API"`) so `SafModelLoader` local directory rescans never overwrite or delete them.
    *   *Hub Model Card (`ModelItemRow`):* Suppresses `"Sidecar Required"`, `"0 MB"`, and local shader cache badges; displays the **API Provider Name**, **Protocol**, **Context Window**, and a **`☁️ API`** target chip instead of `🟢 CPU/GPU/NPU`.
    *   *Spoke App Filtering (`allowWebApi`):* `getAvailableModelsJson` and `hasCapability` include enabled Web API models for calling apps that have **Web API Access** enabled (on by default per [`SEC-04.7`](SPEC_SEC.md#req-sec-04-7)), and omit them completely when **Web API Access** is turned off for that app.

#### AST-05.10.5 API-Specific Model Tuning Sheet & Knobs
###### req-ast-05-10-5
[![](https://img.shields.io/badge/-Shipped-2ea44f)](../TRACE.md#req-ast-05-10-5) ![](https://img.shields.io/badge/-CI%20Suite-2ea44f)
**Tests:** [`TC-AST-005`](../TESTING.md#4-model-assets--storage-test-cases-ast)
**Notes:** API-specific tuning sheet, true sync via unregisterCloudModel AIDL, collapsible capabilities & provenance, blue badges. Verified 2026-11-14.
**Summary:** API-Specific Model Tuning Sheet (`ModelTuningSheet`)
*   **API-Specific Model Tuning Sheet ([`AST-05.10.5`](#req-ast-05-10-5)):**
    *   *Header Actions:* Supports Enable/Disable toggle, friendly display alias rename ([`AST-05.7`](#req-ast-05-7)), subtitle showing provider and protocol without raw URIs/GUIDs, **Remove API Model** (invoking `unregisterCloudModel` over AIDL to synchronize removal across Hub Room DB and Model Manager `webApiRepo`), and **Model Details** deep-link to the API tab in Model Manager.
    *   *Hidden On-Device Controls:* Hides all local hardware and file-level sections (`Sidecar Required` notice, `CPU Threads`, `Hardware Acceleration` picker, `MTP Speculative Draft`, `Clear Unused Acceleration Cache`, and LMKD RAM budget warnings).
    *   *Collapsible Capabilities & Modality Provenance (Tier 4 Escape Hatch):* Collapsible section without inline explanatory clutter (using `(i)` dialogs), standard `CompactSwitch` toggles for Vision, Audio Input (STT), and Speech Output (TTS) capabilities, and a Modality dropdown displaying Model Manager's multi-tier detection provenance. There is no separate boolean Reasoning toggle; thinking effort is governed directly by the Core Generation `Thinking` tier selector (`Off`, `Low`, `Med`, `High`, `Custom`).
    *   *Protocol-Aware Generation & Sampling Knobs:*
        *   **Core Generation:** Keeps `Max Tokens` and (unless `canThink == false` is proved from endpoint metadata or `llama-server` `/props` `chat_template`) `Thinking / Reasoning Budget` (`Off`, `Low`, `Med`, `High`, `Custom`) for text and vision Web API models. `executeWebApi` clamps thinking off (`maxThoughtTokens = 0`) when `canThink == false`, and otherwise resolves `ModelTuningPrefs` (`maxTokens`, `temperature`, `topP`, `topK`, `thoughtTier`, `maxThoughtTokens`, and `Important!` locks) identically to native engines before forwarding across `CloudGatewayService`, mapping thinking budgets across OpenAI Chat (`reasoning_effort`, `thinking_budget_tokens`, `chat_template_kwargs.enable_thinking`), OpenAI Responses (`reasoning.effort`), Anthropic (`thinking.budget_tokens`), and Gemini (`generationConfig.thinkingConfig.thinkingBudget`), and wrapping streamed reasoning deltas (`reasoning_content`, `thinking_delta`, `thought: true`) in `<think>...</think>` blocks.
        *   **Sampling:** Keeps `Temperature` and `Top-P` across all protocols; hides `Top-K` for OpenAI Chat Completions and OpenAI Responses (which do not accept `top_k`) while keeping `Top-K` for Anthropic and Gemini.
        *   **Parameter Locks (`Important!`):** Hub `Important!` locks on `Max Tokens`, `Temperature`, `Thinking Budget`, and System Instructions ([`AST-06.1`](#req-ast-06-1)) govern Web API requests identically to on-device models.

#### AST-05.10.6 Web API Connection Lifecycle, Disconnect Badging & Endpoint Polling
###### req-ast-05-10-6
[![](https://img.shields.io/badge/-In%20Progress-dbab09)](../TRACE.md#req-ast-05-10-6) ![](https://img.shields.io/badge/-Unverified-cf222e)
**Tests:** [`TC-AST-005`](../TESTING.md#4-model-assets--storage-test-cases-ast)
**Notes:** Red X badge tooltips on Hub and Spoke cards, reactive timeout liveness verification, API tab connection tracking, and Settings endpoint polling with refresh.
**Summary:** Web API Connection Lifecycle, Disconnect Badging & Endpoint Polling
*   **Web API Connection Lifecycle & Badging ([`AST-05.10.6`](#req-ast-05-10-6)):**
    *   *Hub Badge Diagnostics Tooltip:* In `ModelItemRow`, tapping the `☁️❌ API` badge displays an info tooltip dialog explaining why the model is inaccessible (rendering `model.classificationError`, such as connection timeout, offline host, or HTTP failure). Tapping the blue `☁️ API` badge displays provider connection status.
    *   *Reactive Inference Timeout Liveness Check:* When a Web API inference request in `CloudStreamer` fails due to socket timeout (`SocketTimeoutException`, `InterruptedIOException`) or connection error, `CloudGatewayService` triggers a liveness check against the endpoint's discovery path (`/v1/models`). When unreachable, the endpoint and associated models are marked disconnected (`isAvailable = false`) with the diagnostic error, and the daemon model index is invalidated.
    *   *Spoke-Chat Model Disconnect Badging:* In Spoke Chat model selectors (`SpokeModelCard`), disconnected Web API models are retained in the list (not removed) and visually marked with a red `☁️❌ API` badge (`0xFFFF5252`). Tapping the badge surfaces a diagnostic tooltip explaining the disconnection.
    *   *Model Manager API Tab Live Connection State:* The API tab continues to display all registered Web API models, dynamically reflecting their live connection status (`☁️ API` in blue vs `☁️❌ API` in red) with interactive tooltips.
    *   *Settings Configured Endpoints Polling & Manual Refresh:* Each registered endpoint card in Model Manager Settings displays a connection status badge (`Connected` vs `Disconnected`), polls endpoint liveness in the background (every 20s while the Settings screen is active), and includes an explicit **Refresh** button to immediately re-verify endpoint connectivity.
    *   *Modality Pipeline Error Display & Zero Silent Fallback:* In Spoke Chat's modality pipeline panel (`PipelinePanel`), any slot whose assigned model is disconnected or has an error displays a warning outline (`0xFFFF5252`) and an interactive error prompt banner directing the user to select an alternate model. The inference router strictly forbids silent fallback to different models; requesting inference while an assigned model is disconnected aborts immediately with an actionable error.

#### AST-05.10.7 API Tab Heading, Filters, And Live Toggle
###### req-ast-05-10-7
[![](https://img.shields.io/badge/-Shipped-2ea44f)](../TRACE.md#req-ast-05-10-7) ![](https://img.shields.io/badge/-CI%20Suite-2ea44f)
**Tests:** [`TC-AST-005`](../TESTING.md#4-model-assets--storage-test-cases-ast)
**Notes:** Shipped 2026-11-16. Heading, shared filters, and the Live switch (`ApiCatalogFilterTest`). The API screen was not opened. Decision 2026-11-19: [`AST-05.3.5`](#req-ast-05-3-5) replaces the Live switch. The connected rule stays in this row. The origin cycle replaced the Live switch on 2026-11-19.
**Summary:** API Tab Heading, Filters, Sort, And Live Provider Toggle
*   **API Tab Heading, Filters, And Live Toggle ([`AST-05.10.7`](#req-ast-05-10-7)):** The API tab opens with the heading **API Models** and an `(i)` explanation of provider connection badges, name search, filters, and the Live switch. Filters and sort are the shared model-list bar ([`AST-05.3`](#req-ast-05-3)), including the name field ([`AST-05.3.3`](#req-ast-05-3-3)). The name field also matches the raw model id and the provider name. **Live** is a separate switch, off by default. While Live is on, models whose provider is not currently connected are omitted. A provider is connected only when its latest liveness check succeeded with no error. Models still being checked, and models from a disconnected provider, stay hidden until Live is turned off or the provider connects. Turning Live off restores the full registered list. The origin cycle ([`AST-05.3.5`](#req-ast-05-3-5)) replaces this switch. After that cycle is present, the tab has no separate Live control, and the `(i)` explains the cycle. `API up` uses the connected rule in this row. The heading count is [`AST-05.3.4`](#req-ast-05-3-4).

### AST-05.11 One Favorite Per Modality
###### req-ast-05-11
[![](https://img.shields.io/badge/-Shipped-2ea44f)](../TRACE.md#req-ast-05-11) ![](https://img.shields.io/badge/-CI%20Suite-2ea44f)
**Tests:** [`TC-AST-005`](../TESTING.md#4-model-assets--storage-test-cases-ast)
**Notes:** Shipped 2026-11-19. Favorite order and slot replacement (`ModalityFavoriteOrderTest`, 7 passed). Screens were not opened.
**Summary:** One favorite per modality for local models and for each connected provider
*   **One favorite per modality ([`AST-05.11`](#req-ast-05-11)):** Each modality has one favorite installed local model, and one favorite registered Web API model for each connected API provider. A marketplace row is not a favorite. Choosing a favorite replaces the previous favorite for that modality and that source. The local favorite does not replace a provider favorite, and one provider does not replace another. The service stores these choices and returns them with the model list clients already load. A Spoke app that starts and asks for the first model of a modality receives the first available row. The local favorite is first when that model is available. The favorite of each connected provider follows, in provider name order, when that model is available. The other available models follow in the active sort ([`AST-05.3.1`](#req-ast-05-3-1)). An unavailable favorite is skipped. A disconnected provider's favorite is not available.
    *   *Card mark:* On the model card, to the left of the name, a favorite for one modality shows a star with that modality's icon inside the star. When the model is the favorite for more than one modality, that mark is a yellow badge with a yellow border instead of a star. A model that is not a favorite keeps the modality icon it already has and shows no star there.
    *   *Action row:* The card action row that holds enable, Model Details, edit, and delete also holds a star. The star is an outline when this model is not a favorite, and filled when it is. On a model with one modality, a tap sets or clears that modality's favorite for the model's source. On a multimodal model, a tap asks the user to check a box for each modality the favorite should apply to.
    *   *Tuning:* The model tuning window has a Set favorite action. It uses the same star, outline when unset and filled when set, and the same modality checkboxes on a multimodal model.

---

## AST-06 System Prompt Override Governance
###### req-ast-06
[![](https://img.shields.io/badge/-Shipped-2ea44f)](../TRACE.md#req-ast-06) ![](https://img.shields.io/badge/-Manual%20Test-e3b341)
**Tests:** [`TC-AST-006`](../TESTING.md#4-model-assets--storage-test-cases-ast)
**Notes:** Layered prompt hierarchy and interactive voice system hints.[cite: [5](../TRACE.md#cite-5)]
**Cites:** [cite: [10](../TRACE.md#cite-10)]
System instructions and inference knobs resolve through a 4-tier cascading precedence hierarchy, including a voice-mode system hint.

### AST-06.1 Hierarchical Precedence Layering
###### req-ast-06-1
[![](https://img.shields.io/badge/-Shipped-2ea44f)](../TRACE.md#req-ast-06-1) ![](https://img.shields.io/badge/-Manual%20Test-e3b341)
**Tests:** [`TC-AST-006`](../TESTING.md#4-model-assets--storage-test-cases-ast)
**Notes:** Unified 4-tier `ConfigResolver` for dials and system prompts (`Prepend`/`Replace` + `Important!` lock, `InferenceAck`). Phone verified (2026-11-21).
**Summary:** 4-Tier Hierarchical Prompt Precedence Layering
System instructions and inference knobs resolve through a unified 4-tier cascading hierarchy:

$$\text{Resolved} = \text{Merge}(\text{Engine Default}, \text{Model Default}, \text{App Request}, \text{User Hub Override})$$

```mermaid
flowchart TD
    Tier1["1. Engine Default (Hardcoded Canonical Architecture)"]
    Tier2["2. Model Default (Sidecar JSON / Catalog Manifest)"]
    Tier3["3. App Request (Dynamic in InferenceRequest)"]
    Tier4["4. User Hub Override (Hub Settings / Important! Lock)"]

    Tier1 --> Tier2 --> Tier3 --> Tier4 --> ResolvedConfig["Resolved Configuration"]
```

*   **Unified Cascading Invariant:** Prompt templates and generation dials follow the identical resolution engine: Engine Default $\rightarrow$ Model Default $\rightarrow$ App Request $\rightarrow$ User Hub Override.
*   **Hub Override & Important! Final-Say:** The Hub-level override (with the **Important!** lock in BindX Manager Model Tuning) represents the user/device administrator's definitive authority:
    *   **Generation Dials ([`IMG-01.2.3`](SPEC_IMAGE.md#req-img-01-2-3), [`IPC-01.1.1`](SPEC_IPC.md#req-ipc-01-1-1)):** A checked Important! lock forces Hub's saved parameter (e.g. `temperature`, `steps`, `cfgScale`) over the Spoke's request.
    *   **System Instructions ([`AST-06.1`](#req-ast-06-1)):** If a global privacy/safety preamble or administrative policy is configured in Hub Settings, it takes precedence (either prepending or replacing as configured), matching parameter lock semantics.
*   **Developer Shielding Acknowledgment (`onParamsAcknowledged`):** Whenever Hub policy or an Important! lock modifies, bounds, or prepends to the app's requested system prompt or generation dials, the daemon emits `IInferenceCallback.onParamsAcknowledged(InferenceAck)` with reason codes (`IMPORTANT_OVERRIDE`, `HUB_FINAL_SAY`, or `CLAMPED`) so the calling app can observe the override.

### AST-06.2 Voice Mode System Hint
###### req-ast-06-2
[![](https://img.shields.io/badge/-Shipped-2ea44f)](../TRACE.md#req-ast-06-2) ![](https://img.shields.io/badge/-Manual%20Test-e3b341)
**Tests:** [`TC-AST-006`](../TESTING.md#4-model-assets--storage-test-cases-ast)
**Notes:** Appends concise spoken prose prompt hint during live voice sessions.
**Summary:** Interactive Voice Mode System Hint (`VOICE_MODE_SYSTEM_HINT`)
In interactive full-duplex voice sessions, `VOICE_MODE_SYSTEM_HINT` is appended automatically to enforce answer-first, concise spoken conversational prose without markdown formatting or think-tag coaching.

---

## AST-07 Central Metrics, Community Insights & Model Recommendation Service
###### req-ast-07
[![](https://img.shields.io/badge/-Future-6e7681)](../TRACE.md#req-ast-07) ![](https://img.shields.io/badge/-Unverified-cf222e)
**Tests:** Manual
**Notes:** Cloud telemetry aggregation, recommendation engine, and performance prediction.
Opt-in anonymized telemetry feeds a central community insights and model recommendation service, ingested and served through hardened, cached cloud endpoints.
**Summary:** Central Community Metrics & Recommendation Cloud Service

### AST-07.1 Central Community Insights & Predictive Performance Engine
###### req-ast-07-1
[![](https://img.shields.io/badge/-Future-6e7681)](../TRACE.md#req-ast-07-1) ![](https://img.shields.io/badge/-Unverified-cf222e)
**Tests:** Manual
**Notes:** Ecosystem intelligence, version alerts, and task performance estimates.
**Summary:** Central Insights, Model Recommendations & Hardware Estimation
Aggregates anonymized, opt-in telemetry ([`SEC-06`](SPEC_SEC.md#req-sec-06)) delivered via BindX Model Manager to drive high-utility intelligence back to the user:
*   **Ecosystem Intelligence:** Displays which applications utilize BindX, installation prevalence, popular integrations, and trending spoke applications.
*   **Model Relevance & Update Alerts:** Highlights popular, high-performing models tailored per app category; proactively notifies users when newer revisions or optimized quantization checkpoints for installed models become available.
*   **Predictive Task Performance Estimation:** Calculates expected performance metrics (e.g. estimated tokens/second, TTFT, memory pressure) for any candidate model based on real-world telemetry from matching hardware (`SoC`, `phone_model`) and modality, setting clear user expectations prior to download.

### AST-07.2 Hardened Metrics Cloud Ingestion & Cached API Endpoints
###### req-ast-07-2
[![](https://img.shields.io/badge/-Future-6e7681)](../TRACE.md#req-ast-07-2) ![](https://img.shields.io/badge/-Unverified-cf222e)
**Tests:** Manual
**Notes:** HMAC client attestation and edge-cached catalog endpoints.
**Summary:** Hardened Central Metrics Ingestion & Cached API Endpoints
*   **Hardened Gateway Security:** The central metrics ingestion endpoint enforces HMAC request signing and client attestation, ensuring submissions originate strictly from authentic BindX Model Manager instances and cannot be invoked by arbitrary actors.
*   **Exfiltration Protection:** Telemetry databases are locked behind strict role-based access control, preventing unauthorized data extraction.
*   **Cached Discovery Endpoints:** Serves edge-cached REST/JSON feeds containing curated model rosters, trending ranks, and app directory metadata to Model Manager to guarantee sub-second catalog render times without heavy upstream load.
