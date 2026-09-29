# Specification: Model Catalog & Asset Management (`AST`)

## 1. Storage Access Framework (SAF) Multi-Directory Indexing (`AST-01`) [![](https://img.shields.io/badge/-Shipped-2ea44f)](../TRACE.md#req-ast-01)
BindX indexes models across internal application storage and external user-mounted document trees:
*   **Dual-Source Storage Topology (`AST-01.1`):** [![](https://img.shields.io/badge/-Shipped-2ea44f)](../TRACE.md#req-ast-01-1)
    *   *Default App Storage (Internal):* `/sdcard/Android/data/org.bindx.runtime/files/models/` provides direct, high-speed `file://` access for native memory mapping without requiring runtime SAF permission dialogues. Used for developer pushes via ADB and automated scripts.
    *   *External User Storage (SAF Trees):* Arbitrary user-selected folders (e.g. `/Documents/Models/`, `/Download/AI-Models/`) attached via `ACTION_OPEN_DOCUMENT_TREE`. Read permissions (`FLAG_GRANT_READ_URI_PERMISSION`) are permanently persisted across device reboots via `takePersistableUriPermission`.
*   **Unified Discovery & Metrics (`AST-01.2`):** [![](https://img.shields.io/badge/-Shipped-2ea44f)](../TRACE.md#req-ast-01-2)
    *   The model scanner parses both storage tiers concurrently, surfacing active directory counts, paths, model counts, and disk footprints (e.g. `"1 active • 3 models (705 MB)"`).
    *   Surfaces 1-tap folder addition (**Add Model Folder**) and immediate catalog rescan (**Rescan**).
*   **Storage Deletion in Both Apps (`AST-01.3`):** [![](https://img.shields.io/badge/-Shipped-2ea44f)](../TRACE.md#req-ast-01-3) Users can view disk sizes and delete models via a confirmation dialog in both `bindx-service` and `bindx-ui`.
*   **Acceleration Mode Cache Lifecycle Governance (`AST-01.4`):** [![](https://img.shields.io/badge/-Future-6e7681)](../TRACE.md#req-ast-01-4)
    *   *Accumulated Cache Reporting:* BindX currently aggregates all matching cache files across all historical backends (`SafModelLoader.getModelCacheSizeBytes`), which can report a cache size exceeding 1.5 GB when a model has run on both CPU and GPU.
    *   *User Transparency vs. Automated Pruning Tradeoff:*
        *   *Internal Automated Eviction:* Automatically prune dormant backend cache files (e.g. deleting `.xnnpack_cache` when switching to `PREFER_GPU`, or pruning when storage pressure thresholds are reached).
        *   *User-Facing Transparency & Controls:* Surface a granular per-backend cache breakdown in the Model Details / Tuning sheet (e.g., `GPU Cache: 776 MB`, `CPU Cache: 788 MB`) with individual clear controls, accompanied by an informative prompt when switching acceleration modes warning the user that a new large cache artifact will be generated while leaving the previous artifact on disk.

*   **Sherpa Multi-File STT Bundle Indexing (`AST-01.5`):** [![](https://img.shields.io/badge/-In%20Progress-dbab09)](../TRACE.md#req-ast-01-5) Sherpa-ONNX Zipformer / NeMo transducer packs are **one catalog model per folder**, not one row per `.onnx` file. Mirrors the existing Genie multi-file bundle pattern in `SafModelLoader`.
    *   **Structural Pack Detection (`AST-01.5.1`):** [![](https://img.shields.io/badge/-In%20Progress-dbab09)](../TRACE.md#req-ast-01-5-1) Detect a Sherpa transducer pack when a directory co-locates the required components: `encoder*.onnx`, `decoder*.onnx`, `joiner*.onnx`, and `tokens.txt` (or equivalent tokens file). Detection is **structural co-presence**, not modality classification from a lone filename. `ModelModalityClassifier` continues to ignore filenames for modality; the pack itself is emitted as modality `STT` (optional BindX sidecar may override display metadata only).
    *   **Hide Component Rows (`AST-01.5.2`):** [![](https://img.shields.io/badge/-In%20Progress-dbab09)](../TRACE.md#req-ast-01-5-2) Do **not** emit separate `LocalModelEntity` rows for encoder / decoder / joiner / tokens (or other auxiliary ONNX shards inside a detected pack). Size bytes for the catalog row equal the sum of pack components. Orphan single `.onnx` files outside a pack remain unchanged (Piper path or `UNCLASSIFIED`).
    *   **Ready vs Needs Setup (`AST-01.5.3`):** [![](https://img.shields.io/badge/-In%20Progress-dbab09)](../TRACE.md#req-ast-01-5-3) A Sherpa pack is **Ready** (`Modality.isUsable`) only when all required components are present and resolvable for `SherpaSttEngine.loadFromDir` / `loadExplicit`. Incomplete packs surface a single **Needs Setup** STT row naming the missing parts--never a clutter of disabled encoder/decoder/joiner clones.


---

## 2. Model Metadata Sidecar Deserialization & Capability Manifest (`AST-02`) [![](https://img.shields.io/badge/-Shipped-2ea44f)](../TRACE.md#req-ast-02)
Rich model attributes, runtime engine bindings, and hardware requirements are defined via JSON sidecar files matching the model file stem (`AST-02.1` [![](https://img.shields.io/badge/-Shipped-2ea44f)](../TRACE.md#req-ast-02-1)):

```json
{
  "id": "qwen2.5-0.5b-instruct-q4_k_m",
  "display_name": "Qwen 2.5 0.5B Instruct",
  "modality": "TEXT_LLM",
  "tier": "NANO",
  "context_window": 4096,
  "engine": "LLAMA_CPP",
  "ram_required_mb": 650,
  "hardware_target": "CPU_NEON"
}
```

*   **Sidecar Requirement Matrix (`AST-02.2`):** [![](https://img.shields.io/badge/-Shipped-2ea44f)](../TRACE.md#req-ast-02-2)
    *   **Piper TTS (`.onnx`) (`AST-02.2.1`):** [![](https://img.shields.io/badge/-Shipped-2ea44f)](../TRACE.md#req-ast-02-2-1) **Strictly required** (`.onnx.json` containing phoneme mappings and sample rates).
    *   **GGUF Models (`.gguf`) & LiteRT (`.litertlm`) (`AST-02.2.2`):** [![](https://img.shields.io/badge/-Shipped-2ea44f)](../TRACE.md#req-ast-02-2-2) **Optional**. The engine reads internal GGUF key-value metadata and LiteRT subgraphs automatically; an adjacent sidecar is only required for custom aliases or parameter overrides.
    *   **Sherpa STT Packs (`AST-02.2.3`):** [![](https://img.shields.io/badge/-In%20Progress-dbab09)](../TRACE.md#req-ast-02-2-3) **No Piper-style mandatory `.onnx.json`**. Usability is gated by **component completeness** (`AST-01.5.3` [![](https://img.shields.io/badge/-In%20Progress-dbab09)](../TRACE.md#req-ast-01-5-3)), not a phoneme-map sidecar. An optional BindX JSON sidecar adjacent to the pack folder (or named after the folder) may supply `display_name`, `tier`, and engine hints; absence must not force `UNCLASSIFIED` when the pack is structurally complete.
    *   *UI & Cache Indication:* Note in the UI that models generate internal cache files under application storage and do not strictly require adjacent JSON configs to function (except Piper TTS).
*   **Multi-Chip Convention:** When a sidecar defines multiple modalities in `modalities[]` or comma-separated tags, the UI displays multiple compact chips. Omnimodal models render a distinct **Any↔Any** chip.
*   **Composite Capability Broadcast (`AST-02.3`):** [![](https://img.shields.io/badge/-Shipped-2ea44f)](../TRACE.md#req-ast-02-3) The daemon indexes sidecars into an internal SQLite registry (`LocalModelEntity`), broadcasting system capabilities across AIDL via `getSystemCapabilityManifest()`:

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

## 3. Curated Mobile Starter Pack (<500MB Suite) (`AST-03`) [![](https://img.shields.io/badge/-Shipped-2ea44f)](../TRACE.md#req-ast-03)
Curated models verified for devices with 2.5 GB to 4 GB RAM and <1 GB total storage footprint (`AST-03.1` [![](https://img.shields.io/badge/-Shipped-2ea44f)](../TRACE.md#req-ast-03-1)):

| Modality | Model | File Size | Format | Runtime Engine |
| :--- | :--- | :--- | :--- | :--- |
| **Text LLM** | Qwen 2.5 0.5B Instruct | 398 MB | GGUF (`Q4_K_M`) | `llama.cpp` |
| **Text LLM (Ultra-light)** | SmolLM2 360M Instruct | 240 MB | GGUF (`Q4_K_M`) | `llama.cpp` |
| **Speech-to-Text (Streaming)**| Sherpa-ONNX Zipformer | ~65 MB | ONNX | Sherpa-ONNX |
| **Speech-to-Text (Batch)** | Whisper Tiny English | 75 MB | GGML / GGUF | `whisper.cpp` |
| **Speech-to-Text (Batch Q5)**| Whisper Tiny Q5_1 | 39 MB | GGML (`Q5_1`) | `whisper.cpp` |
| **Text-to-Speech (TTS)** | Piper en_US Lessac Medium | 35 MB | ONNX + JSON config | `PiperTtsEngine` |

### Automated Acquisition Workflows
*   **ADB Push Script (`install-and-run.bat`) (`AST-03.2`):** [![](https://img.shields.io/badge/-Shipped-2ea44f)](../TRACE.md#req-ast-03-2) Option `[15]` downloads verified starter binaries via `curl`, mints JSON sidecars, and pushes them to app storage. Option `[14]` scans PC LM Studio paths (`C:\Users\<user>\.lmstudio\models\`) and transfers discovered GGUFs directly.
*   **In-App Manager (`bindx-ui`) (`AST-03.3`):** [![](https://img.shields.io/badge/-In%20Progress-dbab09)](../TRACE.md#req-ast-03-3) 1-tap download cards for the starter pack, live Hugging Face marketplace browser, and background download progress notifications.
*   **Folder-Organized Model Acquisition (`AST-03.4`):** [![](https://img.shields.io/badge/-Future-6e7681)](../TRACE.md#req-ast-03-4) When BindX Model Manager or automated acquisition scripts download or import models that include companion artifacts (multimodal projectors `mmproj*.gguf`, speculative-decoding draft models `mtp*.gguf`, Piper `.onnx.json` phoneme configurations, or multi-shard STT/vision components), the acquisition engine must isolate the bundle into a dedicated, model-named subdirectory (e.g., `models/<model-id>/` or `models/<family-scale>/`). This ensures zero-friction auto-pairing within the isolated directory boundary and prevents cross-model artifact collision or combinatorial pollution.
*   *Direct Download URLs & Manual Setup:* See [`MODEL_GUIDE.md`](../MODEL_GUIDE.md).
*   **Image models are outside this pack.** Text-to-image checkpoints are planned in [`IMAGE_ROADMAP.md`](../IMAGE_ROADMAP.md) (`ENG-05.7`). They are not starter-pack members. Leftover BK-SDM download entries in the install script and manager catalog are IMG-01.

---

## 4. Declarative Recipes & Seamless Onboarding (`AST-04`) [![](https://img.shields.io/badge/-Future-6e7681)](../TRACE.md#req-ast-04)
Spoke applications declare model prerequisites without hardcoding filenames or forcing manual sideloading (`AST-04.1` [![](https://img.shields.io/badge/-Future-6e7681)](../TRACE.md#req-ast-04-1)):

```kotlin
val summarizerRecipe = AiRecipe(
    requiredModality = Modality.TEXT_LLM,
    minTier = Tier.MEDIUM,
    suggestedModelId = "gemma-2-2b-it-q4",
    callingAppName = "Offline Notes",
    purpose = "Enables offline meeting summaries without sending data to the cloud."
)
```

### Canonical Onboarding Notification Copy
When the BindX runtime or required model is absent, the SDK surfaces a standardized notification:
> *"This app uses on-device intelligence and requires a one-time installation of a helper application. You will need to authorize this app and any others once and install the required intelligence package. Continue, or use the app without intelligence."*

*   **Continue:** Proceeds to installation and model setup.
*   **Use Without Intelligence:** First-class spoke callback providing graceful degradation.

### Passing Recipes Across Apps
*   **Case A: BindX Manager Installed (Direct Intent) (`AST-04.2` [![](https://img.shields.io/badge/-Future-6e7681)](../TRACE.md#req-ast-04-2)):**
    ```kotlin
    val intent = Intent("org.bindx.manager.action.FULFILL_RECIPE").apply {
        setPackage("org.bindx.manager")
        putExtra("EXTRA_RECIPE_MODALITY", recipe.requiredModality.name)
        putExtra("EXTRA_SUGGESTED_MODEL", recipe.suggestedModelId)
        putExtra("EXTRA_CALLING_APP_NAME", recipe.callingAppName)
        putExtra("EXTRA_PURPOSE", recipe.purpose)
    }
    activityResultLauncher.launch(intent)
    ```
*   **Case B: BindX Manager Not Installed (Play Store Referrer) (`AST-04.3` [![](https://img.shields.io/badge/-Future-6e7681)](../TRACE.md#req-ast-04-3)):**
    The SDK encodes recipe parameters into the Play Store URI referrer (`market://details?id=org.bindx.manager&referrer=model%3D...`). Upon first launch, `InstallReferrerClient` triggers the setup modal automatically.

### Fulfill Recipe Modal Sheet UI
```
┌────────────────────────────────────────────────────────┐
│  Notes App Setup                                       │
│                                                        │
│  "Offline Notes" needs a language model for:           │
│  • Enables offline meeting summaries without sending   │
│    data to the cloud.                                  │
│                                                        │
│  Recommended Model:                                    │
│  📦 Gemma 2 2B (4-bit quantized)                       │
│  💾 Download Size: 1.4 GB                              │
│  ⚡ Hardware Fit: Excellent (Snapdragon 8 Gen 2)       │
│                                                        │
│  [ Download & Continue ]               [ Cancel ]      │
└────────────────────────────────────────────────────────┘
```

### Comparison of Onboarding Approaches

| Approach | User Steps | Friction Points | Play Store Safety |
| :--- | :--- | :--- | :--- |
| **Manual Catalog** | 7-9 steps | High drop-off; user gets lost in technical jargon. | 100% compliant |
| **Recipe Deep Link / Referrer** | 2 taps | Minimal; user sees immediate context and explanation. | 100% compliant |
| **Bundled Silent APK Installer** | 1 tap | Requires rooting or device admin permissions. | Immediate Play Store ban |

---

## 5. Model Selection Governance & UI Filtering (`AST-05`) [![](https://img.shields.io/badge/-Future-6e7681)](../TRACE.md#req-ast-05)
*   **Structured Assignment (`AST-05.1`):** [![](https://img.shields.io/badge/-Future-6e7681)](../TRACE.md#req-ast-05-1) Spoke apps specify optional filters (modality, family, min context, max size, min tier) and/or a preferred model ID. The daemon returns structured metadata (`modelId`, `displayName`, `family`, `tier`, `context`, `match=EXACT|FILTER|FALLBACK`). Silent model fallbacks are strictly prohibited.
*   **User Model Enable / Disable Controls (`AST-05.2`):** [![](https://img.shields.io/badge/-Future-6e7681)](../TRACE.md#req-ast-05-2) Users can mark loaded models enabled or disabled globally or per app. Disabled models never appear in `getAvailableModels` and are never assigned to inference tasks.
*   **Models Tab Redesign (Sort & Filter) (`AST-05.3`):** [![](https://img.shields.io/badge/-Future-6e7681)](../TRACE.md#req-ast-05-3)
    *   **Top-Level Sort Bar (`AST-05.3.1`):** [![](https://img.shields.io/badge/-Future-6e7681)](../TRACE.md#req-ast-05-3-1) Dynamic sort controls in BindX Manager with default Modality (`TEXT_LLM` -> `VISION` -> `AUDIO` -> `IMAGE`) -> File Size (Descending). Additional options: Name (A-Z), File Size, File Format (`.gguf`, `.litertlm`, `.onnx`, `.bin`).
    *   **Filter Chips Bar (`AST-05.3.2`):** [![](https://img.shields.io/badge/-Future-6e7681)](../TRACE.md#req-ast-05-3-2) Modality chips (`Text`, `Vision`, `TTS`, `STT`) and Hardware Backend chips (`NPU Ready`, `GPU`, `CPU`).
*   **Modern Model Card Component (`AST-05.4`):** [![](https://img.shields.io/badge/-Shipped-2ea44f)](../TRACE.md#req-ast-05-4)
    *   Responsive, scannable 2-line card without action button clutter:
    *   *Top line:* Model display name (with subtle 18x18dp `⊘` icon-only pill and card dimming if disabled), modality chip with IBM Carbon task icon, and format/library chip with vector icon (`GGUF`, `LiteRT`, `GGML`, `ONNX`, `Safetensors`, `BIN`).
    *   *Bottom line:* File size, compiled shader cache size (scanned from `litert_cache/` or runtime storage), context length, tier badge with upward-filling horizontal 4-bar indicator, and compact hardware target chip (`🟢 NPU`, `🟢 GPU`, `🟢 CPU`, `🟡 CPU`, turning to muted `⚪` when disabled), dynamically reflecting tuning acceleration preferences (`Prefer GPU` -> `🟢 GPU`).
    *   *Header helper:* Subtle `"Tap for more details"` prompt under the Installed Models header.
    *   *Tap to open details:* Tapping the card opens the details and tuning sheet, surfacing storage path, persistent enable/disable toggle, rename, and delete actions at the top alongside tuning sliders and knobs.
    *   *Cache Reactivity & Invalidation Gotcha (`AST-05.4.1`):* [![](https://img.shields.io/badge/-Future-6e7681)](../TRACE.md#req-ast-05-4-1) When the BindX service app cache is cleared (e.g. externally via Android Settings -> Apps -> BindX Runtime -> Storage -> Clear Cache, or internally), reopening or returning to the app does not update model cards to reflect the cleared 0 MB cache state. Because `cacheBytes` is evaluated inside Compose `remember(model.fileUriString, model.modelId)` without a filesystem watcher or lifecycle invalidation signal, the UI retains stale cache metrics until the process is terminated or models are rescanned. Model cards require reactive cache observation (e.g. refreshing on `Lifecycle.Event.ON_RESUME` or observing directory modification timestamps).
*   **Help Text Pruning via Inline Tooltips (`?`) (`AST-05.5`):** [![](https://img.shields.io/badge/-Future-6e7681)](../TRACE.md#req-ast-05-5)
    *   Replaces verbose block explanation paragraphs throughout catalog and settings screens with standard inline `IconButton` question marks (`?`) displaying concise `TooltipBox` popovers or lightweight info dialogs on tap.
*   **Hardware-Asset UI Filtering (`AST-05.6`):** [![](https://img.shields.io/badge/-Future-6e7681)](../TRACE.md#req-ast-05-6) BindX Manager surfaces pre-download SoC recommendations based on detected chipset capabilities.
*   **User Model Aliasing (`AST-05.7`):** [![](https://img.shields.io/badge/-Shipped-2ea44f)](../TRACE.md#req-ast-05-7) Users can assign friendly display names (e.g. `"Qwen 2.5 Mini"`) stored in local preferences. Technical identifiers (`modelId`) and architecture tags remain unaltered in audit records and tuning sheets.

---

## 6. System Prompt Override Governance (`AST-06`) [![](https://img.shields.io/badge/-Future-6e7681)](../TRACE.md#req-ast-06)
Hierarchical system prompt layering (`AST-06.1` [![](https://img.shields.io/badge/-Future-6e7681)](../TRACE.md#req-ast-06-1)):
1.  **Per-Model Default:** Defined in the JSON sidecar or Model Tuning sheet for that weights file.
2.  **Per-App Override:** Configured per spoke in BindX Settings.
3.  **Spoke Request:** Custom prompt passed dynamically in `InferenceRequest`.
*   **Precedence Hierarchy:** Spoke Request -> Per-App Override -> Per-Model Default -> Engine Default.
*   **Cross-reference (inference params vs system prompts):** Inference *sampling/diffusion* dials use a different governance model — **User → App → Hub** with per-dial **Important!** Hub final-say (`ENG-05.2.3` / `IPC-01.1.1`). That model does **not** silently rewrite this AST-06 prompt stack. Prompt-stack reconciliation with the inference-param precedence may be considered later; until then treat AST-06 (prompts) and ENG-05.2.3 (params) as parallel policies.
*   **Voice Mode System Hint (`AST-06.2`):** [![](https://img.shields.io/badge/-Shipped-2ea44f)](../TRACE.md#req-ast-06-2) In interactive voice mode, `VOICE_MODE_SYSTEM_HINT` asks the model for answer-first, concise spoken prose (avoiding think-tag coaching).
