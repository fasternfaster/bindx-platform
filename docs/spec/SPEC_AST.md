# Specification: Model Catalog & Asset Management (`AST`)

## 1. Storage Access Framework (SAF) Multi-Directory Indexing (`AST-01`)
BindX indexes models across internal application storage and external user-mounted document trees:
*   **Dual-Source Storage Topology:**
    *   *Default App Storage (Internal):* `/sdcard/Android/data/org.bindx.runtime/files/models/` provides direct, high-speed `file://` access for native memory mapping without requiring runtime SAF permission dialogues. Used for developer pushes via ADB and automated scripts.
    *   *External User Storage (SAF Trees):* Arbitrary user-selected folders (e.g. `/Documents/Models/`, `/Download/AI-Models/`) attached via `ACTION_OPEN_DOCUMENT_TREE`. Read permissions (`FLAG_GRANT_READ_URI_PERMISSION`) are permanently persisted across device reboots via `takePersistableUriPermission`.
*   **Unified Discovery & Metrics:**
    *   The model scanner parses both storage tiers concurrently, surfacing active directory counts, paths, model counts, and disk footprints (e.g. `"1 active • 3 models (705 MB)"`).
    *   Surfaces 1-tap folder addition (**Add Model Folder**) and immediate catalog rescan (**Rescan**).
*   **Storage Deletion in Both Apps:** Users can view disk sizes and delete models via a confirmation dialog in both `bindx-service` and `bindx-ui`.

---

## 2. Model Metadata Sidecar Deserialization & Capability Manifest (`AST-02`)
Rich model attributes, runtime engine bindings, and hardware requirements are defined via JSON sidecar files matching the model file stem:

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

*   **Multi-Chip Convention:** When a sidecar defines multiple modalities in `modalities[]` or comma-separated tags, the UI displays multiple compact chips. Omnimodal models render a distinct **Any↔Any** chip.
*   **Composite Capability Broadcast (AIDL):** The daemon indexes sidecars into an internal SQLite registry (`LocalModelEntity`), broadcasting system capabilities across AIDL via `getSystemCapabilityManifest()`:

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

## 3. Curated Mobile Starter Pack (<500MB Suite) (`AST-03`)
Curated models verified for devices with 2.5 GB to 4 GB RAM and <1 GB total storage footprint:

| Modality | Model | File Size | Format | Runtime Engine |
| :--- | :--- | :--- | :--- | :--- |
| **Text LLM** | Qwen 2.5 0.5B Instruct | 398 MB | GGUF (`Q4_K_M`) | `llama.cpp` |
| **Text LLM (Ultra-light)** | SmolLM2 360M Instruct | 240 MB | GGUF (`Q4_K_M`) | `llama.cpp` |
| **Text-to-Image** | BK-SDM-Tiny LCM | 320 MB | Safetensors / GGUF | `stable_diffusion.cpp` |
| **Image VAE Decoder** | TAESD | 10.5 MB | Safetensors | Native VAE |
| **Speech-to-Text (Streaming)**| Sherpa-ONNX Zipformer | ~65 MB | ONNX | Sherpa-ONNX |
| **Speech-to-Text (Batch)** | Whisper Tiny English | 75 MB | GGML / GGUF | `whisper.cpp` |
| **Speech-to-Text (Batch Q5)**| Whisper Tiny Q5_1 | 39 MB | GGML (`Q5_1`) | `whisper.cpp` |
| **Text-to-Speech (TTS)** | Piper en_US Lessac Medium | 35 MB | ONNX + JSON config | `PiperTtsEngine` |

### Automated Acquisition Workflows
*   **ADB Push Script (`install-and-run.bat`):** Option `[15]` downloads verified starter binaries via `curl`, mints JSON sidecars, and pushes them to app storage. Option `[14]` scans PC LM Studio paths (`C:\Users\<user>\.lmstudio\models\`) and transfers discovered GGUFs directly.
*   **In-App Manager (`bindx-ui`):** 1-tap download cards for the starter pack, live Hugging Face marketplace browser, and background download progress notifications.
*   *Direct Download URLs & Manual Setup:* See [`MODEL_GUIDE.md`](../MODEL_GUIDE.md).

---

## 4. Declarative Recipes & Seamless Onboarding (`AST-04`)
Spoke applications declare model prerequisites without hardcoding filenames or forcing manual sideloading:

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
*   **Case A: BindX Manager Installed (Direct Intent):**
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
*   **Case B: BindX Manager Not Installed (Play Store Referrer):**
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
| **Manual Catalog** | 7–9 steps | High drop-off; user gets lost in technical jargon. | 100% compliant |
| **Recipe Deep Link / Referrer** | 2 taps | Minimal; user sees immediate context and explanation. | 100% compliant |
| **Bundled Silent APK Installer** | 1 tap | Requires rooting or device admin permissions. | Immediate Play Store ban |

---

## 5. Model Selection Governance & UI Filtering (`AST-05`)
*   **Structured Assignment (`ModelAssigned`):** Spoke apps specify optional filters (modality, family, min context, max size, min tier) and/or a preferred model ID. The daemon returns structured metadata (`modelId`, `displayName`, `family`, `tier`, `context`, `match=EXACT|FILTER|FALLBACK`). Silent model fallbacks are strictly prohibited.
*   **User Model Enable / Disable Controls:** Users can mark loaded models enabled or disabled globally or per app. Disabled models never appear in `getAvailableModels` and are never assigned to inference tasks.
*   **Hardware-Asset UI Filtering:** BindX Manager provides filter chips (`NPU Ready` vs `GGUF`) and surfaces pre-download SoC recommendations based on detected chipset capabilities.
*   **User Model Aliasing:** Users can assign friendly display names (e.g. `"Qwen 2.5 Mini"`) stored in local preferences. Technical identifiers (`modelId`) and architecture tags remain unaltered in audit records and tuning sheets.

---

## 6. System Prompt Override Governance (`AST-06`)
Hierarchical system prompt layering:
1.  **Per-Model Default:** Defined in the JSON sidecar or Model Tuning sheet for that weights file.
2.  **Per-App Override:** Configured per spoke in BindX Settings.
3.  **Spoke Request:** Custom prompt passed dynamically in `InferenceRequest`.
*   **Precedence Hierarchy:** Spoke Request → Per-App Override → Per-Model Default → Engine Default.
*   **Voice Mode System Hint:** In interactive voice mode, `VOICE_MODE_SYSTEM_HINT` asks the model for answer-first, concise spoken prose (avoiding think-tag coaching).