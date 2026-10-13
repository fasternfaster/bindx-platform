# Specification: On-Device Image Generation & Diffusion (`IMG`)

## 1. Architectural Mission & NPU Diffusion Topology

BindX provides fully offline, on-device image diffusion executing on mobile hardware acceleration (Qualcomm Snapdragon Hexagon NPU via QNN or OpenCL/GPU fallback), producing high-fidelity images without cloud connectivity or data egress[cite: [2](#cite-2), [3](#cite-3)].

Operating as an auxiliary generative modality within `:inference_worker` (`ENG-15.7`), image diffusion is isolated from the main daemon process, ensuring that driver panics, memory pressure, or shader compile faults never destabilize core platform services.

```mermaid
flowchart TD
    subgraph Input["Prompt & Intent Ingestion (Spoke Chat)"]
        UserCmd["User Turn / Composer Slash Command<br/>/image &lt;prompt&gt; [--steps, --cfg, --seed, --neg]"]
        IntentDecomp["Conversational Intent Decomposition<br/>(Optional Text LLM Two-Stage Extraction)"]
        UserCmd --> IntentDecomp
    end

    subgraph Control["AIDL Control & Negotiation (Lane 1)"]
        InferenceReq["InferenceRequest<br/>modality = TEXT_TO_IMAGE<br/>ImageGenerationParams bag"]
        Precedence["Unified Precedence Resolver<br/>Resolved = Merge(Engine, Model, App, Hub)"]
        Ack["onParamsAcknowledged(InferenceAck)<br/>CLAMPED | IMPORTANT_OVERRIDE | HUB_FINAL_SAY"]
        InferenceReq --> Precedence --> Ack
    end

    subgraph MemoryGov["Memory Residency & Headroom Governor"]
        Governor["Dynamic Headroom Check<br/>PermissibleFootprint >= CandidateFootprint"]
        EvictLLM["Pre-Generation Unload<br/>unloadResident('TEXT') if headroom tight"]
        Governor --> EvictLLM
    end

    subgraph WorkerEngines["Inference Worker (:inference_worker)"]
        Router["Image Engine Router (IMG-10 / ENG-05.4)"]
        QNN["Hexagon NPU QNN Pipeline (ENG-05)<br/>libbindx_qnn.so / FastRPC HTP v79<br/>• text_encoder.bin (CLIP)<br/>• unet.bin (DDIM Latent Denoising)<br/>• vae.bin (Latent Decoder)"]
        SDCPP["stable-diffusion.cpp (ENG-05.4.2)<br/>Adreno OpenCL Fallback (libbindx_sd.so)"]
        ORTQNN["ORT-QNN EP (ENG-05.4.1)<br/>Pruned Graphs (W8A16)"]
        
        Router -->|"Context Binaries"| QNN
        Router -->|"Unpruned .safetensors/.gguf"| SDCPP
        Router -->|"Pruned W8A16 ONNX"| ORTQNN
    end

    subgraph Delivery["Outbound Delivery & UI Presentation"]
        Pipe["Lane 2 POSIX Pipe / Token Stream<br/>• Sparse DDIM Step Previews<br/>• Final Base64 Data URI"]
        FileStore["App Private Storage<br/>generated_images/img_&lt;timestamp&gt;.png"]
        SpokeUI["Spoke Interactive Viewer<br/>• In-bubble replace preview<br/>• Latency & dimensions metrics<br/>• Fullscreen dialog & MediaStore save"]
        
        QNN --> Pipe
        QNN --> FileStore
        Pipe --> SpokeUI
        FileStore --> SpokeUI
    end

    UserCmd --> InferenceReq
    InferenceReq --> Governor
    EvictLLM --> Router
```

---

## 2. On-Device NPU Diffusion Engine Runtime ([`ENG-05`](#req-eng-05)) [![](https://img.shields.io/badge/-Shipped-2ea44f)](../TRACE.md#req-eng-05)
###### req-eng-05

### 2.1 Engine Architecture & Physical Proof ([`ENG-05.1`](#req-eng-05-1)) [![](https://img.shields.io/badge/-Shipped-2ea44f)](../TRACE.md#req-eng-05-1)
###### req-eng-05-1
*   **Multi-Graph Hardware Pipeline:** Multi-graph pipeline executing on Qualcomm Snapdragon 8 Elite Hexagon v79 NPU via QNN (`text_encoder.bin`, `unet.bin`, `vae.bin`). Verified on Samsung Galaxy S25 Ultra (SM-S938U) via `TC-ENG-005` with latency ~4.4s and peak RSS 1220 MB (< 2.5 GB ceiling).
*   **Hexagon FastRPC Skel Loading:** Qualcomm Stable Diffusion context binaries load on Hexagon v79 NPU via FastRPC (`libcdsprpc.so`, `libQnnHtpV79Skel.so`).
*   **Graph Identifier Aliasing:** To accommodate varying export tools and Qualcomm AI Hub naming schemes, native runtime accepts:
    *   **Text Encoder:** `stable_diffusion_v1_5_text_encoder`, `text_encoder`, `textEncoder`, or `model`.
    *   **UNet:** `stable_diffusion_v1_5_unet`, `unet`, or `model`.
    *   **VAE:** `stable_diffusion_v1_5_vae`, `vae`, `vae_decoder`, or `model`.
###### req-eng-05-1-1
*   **Metadata-Driven QNN Bundle Compatibility ([`ENG-05.1.1`](#req-eng-05-1-1) [![](https://img.shields.io/badge/-Broken%2FRegressed-cf222e)](../TRACE.md#req-eng-05-1-1)):** For each Qualcomm QNN context binary, the runtime reads graph names, tensor names, shapes, and quantization parameters from the embedded QNN system metadata. It tries known graph aliases first, then accepts the sole graph in a binary when its name is unfamiliar; ambiguous or incomplete graph metadata fails with a specific diagnostic. Token and text-conditioning buffers use graph-reported dimensions, and the text encoder output shape must exactly match the UNet `text_emb` input shape. This preserves SD 1.5 and supports the Qualcomm AI Hub Stable Diffusion 2.1 W8A16 bundle (text embedding `[1, 77, 1024]`) while retaining the current latent `[1, 64, 64, 4]` and 512×512 VAE profile. The adjacent `metadata.json` is descriptive; QNN binary metadata is the runtime source of truth.

### 2.2 Token Delivery & Storage Invariants ([`ENG-05.2`](#req-eng-05-2)) [![](https://img.shields.io/badge/-Shipped-2ea44f)](../TRACE.md#req-eng-05-2)
###### req-eng-05-2
*   **Typed Final-Image Delivery:** The final image is a file, not Lane 2 bytes. The daemon calls `IInferenceCallback.onImageGenerated(GeneratedImage)` once, before `onComplete(stats)`. `GeneratedImage` carries `filePath` (Hub-side absolute path), `mimeType` (`image/png`), `width`, `height`, `byteSize`, `appliedParams` (`ImageGenerationParams` the engine actually ran with), and `imageFd` (read-only `ParcelFileDescriptor` of the same file so another app can copy it without storage access; the receiver closes it). SDK: `InferenceEvent.ImageReady`. Lane 2 is opened and closed (POSIX EOF) with zero bytes for image turns.
*   **Persistent Storage:** Lossless output PNG is written to Hub external app files under `generated_images/img_<timestamp>.png` (~420 KB per 512×512 image). A failed write fails the turn (`ERROR_INTERNAL`). Spoke Chat copies the PNG from `imageFd` into its own `filesDir/generated_images/` and stores `![prompt](file:///…)` plus `MessageNode.imageSettingsJson`; no data URI, no `<!--bindx:image-settings-->` marker.
*   **Modality Lifecycle Handoff:** Modality `TEXT_TO_IMAGE` is brokered by the daemon to `:inference_worker`, which instantiates `QnnEngine`. The call reports `onRoutingDecided`, invokes dynamic memory checks, runs the text encoder, UNet denoising loop, and VAE decoder, and completes with an authoritative Room audit log entry (`ENG-15.7`).

### 2.3 Progressive Step Previews & Denoising Progress ([`ENG-05.2.1`](#req-eng-05-2-1)) [![](https://img.shields.io/badge/-Shipped-2ea44f)](../TRACE.md#req-eng-05-2-1)
###### req-eng-05-2-1
During multi-step QNN DDIM sampling, the Hub streams incremental **progress** and optional **preview frames** so Spoke displays resolving imagery and percentage completion instead of an idle spinner.

*   **Progress Cadence:** After each DDIM reverse step, the daemon calls `IInferenceCallback.onDiffusionProgress(DiffusionProgress)` with typed integers (`step` 1-based, `totalSteps`, `percent`, `elapsedMillis`). SDK: `InferenceEvent.DiffusionStep`.
*   **Sparse Preview Decoding:** Latents are decoded through the resident VAE on a **sparse** schedule by default (~every `max(1, steps/5)` milestones, including an early frame). Preview cadence is a product/perf tradeoff—extra VAE decode passes add latency. Each frame goes out as `IInferenceCallback.onDiffusionPreview(DiffusionPreview)`: raw JPEG bytes (q55, 512×512) with `step`, `totalSteps`, `width`, `height`, `mimeType`. No Base64. Frames above `DiffusionPreview.MAX_BYTES` (256 KB) are dropped, not split, to stay inside the Binder async budget. SDK: `InferenceEvent.PreviewFrame`.
*   **Inspect All Steps (Opt-In Debug Mode):** `ImageGenerationParams.inspectAllSteps` (default **false**) and/or Hub Model Tuning toggle **Inspect all steps**. When enabled, the engine decodes and emits a preview for **every** reverse denoise step for inspector/debugging analysis. Default remains false for performance. Enabled via either Hub setting OR app request (no Important! lock on this debug dial).
*   **In-Bubble Replacement:** On each preview event or final image delivery, Spoke Chat **replaces** the in-bubble image markdown rather than appending stacked images. Previews are written to `cacheDir/diffusion_previews/<requestId>_<step>.jpg` and shown as `file://` markdown; the final `ENG-05.2` PNG replaces the last preview and the preview files are deleted (also on cancel/failure).
*   **Visual Continuity:** DDIM with $\eta=0$ is deterministic but **discrete**. Sparse decode intervals jump between frames (structure appears, then fine detail). Even every-step inspect mode is stepwise, not motion-interpolated.
*   **Typed Out-of-Band Channel (Shipped):** Progress, previews, and the final image travel only as typed Lane 1 AIDL callbacks (`onDiffusionProgress`, `onDiffusionPreview`, `onImageGenerated`), relayed 1:1 from `IInferenceWorkerCallback` by the daemon. Worker callbacks are serialized per binder, so `onImageGenerated` always reaches the client before `onComplete`. The former `<!--bindx:diff-progress-->` / `<!--bindx:diff-preview-->` / `<!--bindx:image-settings-->` wire tags and Base64 data URIs are gone from Lane 2. Remaining scope (typed Room audio columns, outside Lane 2) is tracked in [`SPEC_GAP.md`](SPEC_GAP.md#gap-eng-02).

### 2.4 Diffusion Parameter Model Tuning UI ([`ENG-05.2.2`](#req-eng-05-2-2)) [![](https://img.shields.io/badge/-Shipped-2ea44f)](../TRACE.md#req-eng-05-2-2)
###### req-eng-05-2-2
*   **BindX Manager Tuning Sheet:** Per-model tuning for `TEXT_TO_IMAGE` models in BindX Manager (`ModelTuningSheet.kt`) exposes sliders and inputs:
    *   **Inference Steps:** Slider 1–100 (default 15).
    *   **Guidance / CFG Scale:** Slider 1.0–15.0 (default 7.5).
    *   **Negative Prompt:** Freeform text input field.
    *   **Seed:** Numeric configuration or randomized.
*   **Important! Hub Lock:** Each dial provides an **Important!** Hub-lock checkbox granting the user/Hub immutable final-say over calling applications (`ENG-05.2.3`).
*   **Hardware Acceleration Gating:** Acceleration selector cards (AUTO / GPU / CPU) are suppressed for image models because mobile diffusion graph binaries run dedicated on the Qualcomm Hexagon NPU.
###### req-eng-05-2-2-1
*   **Image Model Capability Label Honesty ([`ENG-05.2.2.1`](#req-eng-05-2-2-1)):** [![](https://img.shields.io/badge/-Shipped-2ea44f)](../TRACE.md#req-eng-05-2-2-1) Even when acceleration cards are suppressed, model-list / catalog target chips must not report a false `CPU` label for NPU-dedicated diffusion graphs (e.g. Stable Diffusion 1.5 after cache clear, before first run). Show `NPU` (or an explicit Not applicable / NPU-only state). CPU and GPU are not selectable execution paths for these graphs. `HardwareAssetMatrix` reports `🟢 NPU-only (HTP)` for image modalities and the compact target chip renders `🟢 NPU`.

### 2.5 SDK & AIDL Diffusion Parameter Exposure ([`ENG-05.2.3`](#req-eng-05-2-3), `IPC-01.1.1`) [![](https://img.shields.io/badge/-Shipped-2ea44f)](../TRACE.md#req-eng-05-2-3)
###### req-eng-05-2-3
[![](https://img.shields.io/badge/-Shipped-2ea44f)](../TRACE.md#req-ipc-01-1-1)
*   **Envelope Decoupling:** Spoke apps pass generation knobs on a thin `InferenceRequest` envelope using nested parcelable bags: `ImageGenerationParams` and `TextGenerationParams`.
*   **ImageGenerationParams Fields:**
    *   `steps` (Int, default 0 = use Hub default).
    *   `cfgScale` (Float, default 0.0 = use Hub default).
    *   `seed` (Long, default 0L = randomized / Hub default).
    *   `negativePrompt` (String, blank = unset).
    *   `inspectAllSteps` (Boolean, default false — every-step previews).
*   **Steps Maximum Rationale (Decision 2026-09-28):** Hub coercion `DIFFUSION_STEPS_MIN..MAX` is **1–100** (previously 1–50).
    1. HuggingFace Diffusers SD1.5 default is `num_inference_steps=50`, but the hard scheduler ceiling is `num_train_timesteps` (1000)—DDIM rejects only `steps > 1000`.
    2. Qualcomm `ai-engine-direct-helper` SD1.5 sample loops `range(user_step)` with no hard engine cap of 50.
    3. BindX native `DdimScheduler` accepts any positive step count; the previous 50 was UI-only. AI Hub UNet uint16 timestep scale (~0.01477) saturates at $t \gtrsim 969$, which is a calibration trait rather than an engine limit.
*   **Future ImageGenerationParams Bag Fields:**
    *   `numOutputs` / `numSamples` (Int, default 1): batch generation of $N$ images with distinct seeds.
    *   `initImage` (Content URI or Lane 3 byte buffer): source image for image-to-image editing (`ENG-05.3`).
    *   `strength` (Float, 0.0–1.0): img2img denoise strength; ignored when no init image is provided.
    *   `width` / `height` (Int, default 512): requested output resolution. Current AI Hub SD1.5 QNN graphs are fixed at 512×512 (latent 64×64×4); non-512 requests acknowledge `CLAMPED` or `HUB_FINAL_SAY` until multi-profile models are deployed (`ENG-05.6`).
*   **Unified Hierarchical Cascading Precedence:** Generation dials follow the cascading configuration model:
    $$\text{Resolved} = \text{Merge}(\text{Engine Default}, \text{Model Default}, \text{App Request}, \text{User Hub Override})$$
    A checked **Important!** Hub lock in Model Tuning enforces Hub authority over the application request.
    *   *Architectural Divergence & Burn-Down:* [![](https://img.shields.io/badge/-Arch%20Divergence-blue)](SPEC_GAP.md#gap-ast-01) Active implementation divergence (legacy asymmetric prompt precedence vs. generation dials) is tracked in [`SPEC_GAP.md`](SPEC_GAP.md#gap-ast-01).
*   **Asked ≠ Provided Shield Acknowledgement (`onParamsAcknowledged`):**  
    When Hub or the engine cannot honor the exact values requested by the client app, the daemon emits `IInferenceCallback.onParamsAcknowledged(InferenceAck)` (SDK: `InferenceEvent.ParamsAcknowledged`). This shields app developers from end-user blame by certifying why output deviated from requested parameters.
    *   **Reason Codes (`InferenceAckReason`):**
        *   `CLAMPED`: Parameter was accepted but bounded into valid range (e.g. steps $150 \rightarrow 100$).
        *   `IMPORTANT_OVERRIDE`: Dial was overridden by Hub Model Tuning's Important! lock.
        *   `MODEL_SUBSTITUTION`: Requested model ID or tier was unavailable; surrogate assigned.
        *   `HUB_FINAL_SAY`: Overridden by platform safety or resource governance policies.
        *   `RESOURCE_CONSTRAINT`: Context or generation parameters rewritten to prevent OOM (`ENG-07.5.1`).
*   **Verification Evidence:** JVM unit tests cover parameter bag serialization, dial resolution, and ack parsing. E2E NPU diffusion with Important! override was verified on physical SM-S938U on 2026-09-28 (`TC-ENG-005`).

### 2.6 Diffusion Quality & Step Schedule Investigation ([`ENG-05.2.4`](#req-eng-05-2-4)) [![](https://img.shields.io/badge/-Shipped-2ea44f)](../TRACE.md#req-eng-05-2-4)
###### req-eng-05-2-4
Shipped and verified on physical hardware (SM-S938U, 2026-09-28). Root quality remediations:
1.  **VAE Scale Correction:** Ceased duplicate `/0.18215` scaling before AI Hub `VaeDecoderQuantizable` (scale is baked into graph weights; double scaling crushed contrast and produced dark purple casts).
2.  **Clip Sample Disabled:** Configured `clip_sample = false` per SD1.5 `scheduler_config.json` (enabling clip sampling caused high-CFG multi-step artifacts and subject collapse).
3.  **CLIP Vocabulary Order:** Aligned CLIP `</w>` token vocabulary indexing to match OpenAI / `stable-diffusion.cpp` order (unordered hash map serialization previously scrambled prompt conditioning).
4.  **DDIM Trailing Timesteps:** Preserved Hugging Face trailing DDIM schedule, `final_alpha = 1.0`, and metadata-driven quantization for Text Encoder, UNet, and VAE.

---

## 3. Additive Memory Residency & Stage Unload Discipline ([`ENG-07.1`](#req-eng-07-1), [`ENG-07.2`](#req-eng-07-2))
###### req-eng-07-1
###### req-eng-07-2
[![](https://img.shields.io/badge/-Shipped-2ea44f)](../TRACE.md#req-eng-07-1) [![](https://img.shields.io/badge/-Shipped-2ea44f)](../TRACE.md#req-eng-07-2)

### 3.1 2.5 GB Mobile RAM Ceiling (`ENG-07.1`) [![](https://img.shields.io/badge/-Shipped-2ea44f)](../TRACE.md#req-eng-07-1)
On baseline mobile profiles, peak daemon + worker RSS must never exceed **2.5 GB**, preventing Android Low Memory Killer (LMK) aborts.

### 3.2 Dynamic Headroom Governor & Pre-Flight Queries (`ENG-07.2`, [`ENG-07.2.1`](#req-eng-07-2-1)) [![](https://img.shields.io/badge/-Shipped-2ea44f)](../TRACE.md#req-eng-07-2)
###### req-eng-07-2-1
[![](https://img.shields.io/badge/-Shipped-2ea44f)](../TRACE.md#req-eng-07-2-1)
Prior to launching image diffusion, the daemon evaluates dynamic system headroom:
$$\text{TargetHeadroom} = \max(\text{TotalMem} \times 0.20, \; 600\text{ MB})$$
$$\text{PermissibleFootprint} = \text{AvailMem} - \text{TargetHeadroom}$$
*   **Pre-Flight Graph Queries:** The native engine queries mmap tensor byte sizes and context requirements:
    $$\text{CandidateFootprint} = \text{Weights}_{\text{TE}} + \text{Weights}_{\text{UNet}} + \text{Weights}_{\text{VAE}} + \text{ScratchBuffers}$$
*   **Deterministic Eviction:** If $\text{CandidateFootprint} > \text{PermissibleFootprint}$, the daemon invokes `unloadResident("TEXT")` to evict text LLM weights before Hexagon QNN graphs are loaded, guaranteeing that large language models and multi-graph diffusion pipelines never collide in RAM.
*   **Additive Multi-Turn Residency:** If available memory safely accommodates both models, co-residency is preserved to enable fast multimodal switching without reloading penalties.

### 3.3 Phase 2 Sequential Stage Unload ([`ENG-05.5`](#req-eng-05-5)) [![](https://img.shields.io/badge/-Future-6e7681)](../TRACE.md#req-eng-05-5)
###### req-eng-05-5
For constrained devices (IMG-14):
1.  **Stage 1:** Load Text Encoder, encode prompt embeddings, unload Text Encoder.
2.  **Stage 2:** Load UNet, execute DDIM reverse iterative denoising loop, unload UNet.
3.  **Stage 3:** Load VAE, decode latent tensor into raw RGB pixels, unload VAE.
Peak RSS remains strictly below 2.5 GB even on 8 GB devices. (SDXS utilizes TAESD decoding for even tighter memory envelopes).

---

## 4. Image Engine Router & Multiphase Runtime Evolution ([`ENG-05.4`](#req-eng-05-4))
###### req-eng-05-4
[![](https://img.shields.io/badge/-Future-6e7681)](../TRACE.md#req-eng-05-4)

```mermaid
flowchart TD
    Incoming["Incoming Image Generation Request"] --> Inspect{"Model Artifact Format & Architecture"}
    Inspect -->|"Unpruned SD 1.x / 2.x / SDXL<br/>(.safetensors or .gguf)"| SDCPP["Phase 1: stable-diffusion.cpp<br/>(Adreno OpenCL / GPU)"]
    Inspect -->|"Pruned UNet / QNN Context Binaries<br/>(SDXS, SnapFusion, W8A16 .bin)"| QNNEngine["Phase 2: ORT-QNN / QnnEngine<br/>(Hexagon HTP v79 NPU)"]
    Inspect -->|"torch.export Checkpoint"| ExecuTorch["Phase 3: ExecuTorch Qualcomm<br/>(Future Spike)"]
```

### 4.1 Phase 1 Library: `stable-diffusion.cpp` ([`ENG-05.4.2`](#req-eng-05-4-2)) [![](https://img.shields.io/badge/-Shipped-2ea44f)](../TRACE.md#req-eng-05-4-2)
###### req-eng-05-4-2
*   **Adreno OpenCL Hardware Acceleration:** Cross-compiled for `arm64-v8a` with Android NDK, OpenCL enabled (`SD_OPENCL=ON`), and strict 16 KB page alignment (`ENG-08`).
###### req-infra-10
*   **Vulkan Bypass on Adreno 830 ([`INFRA-10`](#req-infra-10) [![](https://img.shields.io/badge/-Shipped-2ea44f)](../TRACE.md#req-infra-10)):** Native Vulkan backend is explicitly bypassed on Qualcomm Snapdragon 8 Elite / Adreno 830 due to proprietary driver shader compiler bugs. Native `libbindx_sd.so` build remains opt-in via `-Pbindx.buildSd=false` per `INFRA-10`.
*   **Model Compatibility:** Executes standard unpruned Stable Diffusion 1.5, 2.1, and SDXL checkpoints. Rejects pruned graphs such as SDXS.

### 4.2 Phase 2 Library: ORT-QNN EP on Hexagon HTP ([`ENG-05.4.1`](#req-eng-05-4-1), [`ENG-05.6`](#req-eng-05-6)) [![](https://img.shields.io/badge/-In%20Progress-dbab09)](../TRACE.md#req-eng-05-4-1)
[![](https://img.shields.io/badge/-Shipped-2ea44f)](../TRACE.md#req-eng-05-6)
###### req-eng-05-4-1
*   **ONNX Runtime QNN Execution Provider:** Runs pruned W8A16 models on Qualcomm Hexagon NPU (IMG-11).
###### req-eng-05-6
*   **Fixed ONNX Graph Profiles (`ENG-05.6` [![](https://img.shields.io/badge/-Shipped-2ea44f)](../TRACE.md#req-eng-05-6)):** Static profile calibrated for 512×512 resolution, batch size 1, sequence length 77. Compiled specifically for Hexagon v79 (`libQnnHtpV79Skel.so`). Compilations read local models without network permissions (`SEC-01`).

### 4.3 Phase 3 Library: ExecuTorch Qualcomm Backend ([`ENG-05.4.3`](#req-eng-05-4-3)) [![](https://img.shields.io/badge/-Future-6e7681)](../TRACE.md#req-eng-05-4-3)
###### req-eng-05-4-3
Direct PyTorch execution via `torch.export` targeted to Qualcomm NPU backend, eliminating intermediate ONNX conversion steps. Scheduled after Phase 2 benchmarks are completed.

### 4.4 Image Checkpoint Roster & Conditioning Roadmap ([`ENG-05.7`](#req-eng-05-7)) [![](https://img.shields.io/badge/-In%20Progress-dbab09)](../TRACE.md#req-eng-05-7)
###### req-eng-05-7
Diffusion models exceed 1 GB and are excluded from the curated starter suite (`AST-03`). Detailed roadmap:
###### req-eng-05-7-1
*   **Phase 1 Checkpoints ([`ENG-05.7.1`](#req-eng-05-7-1) [![](https://img.shields.io/badge/-Future-6e7681)](../TRACE.md#req-eng-05-7-1)):**
    *   **SD-Turbo (`stabilityai/sd-turbo` - IMG-04):** 1 step, 512×512, planning RSS ~1.5 GB. MVP model.
    *   **DreamShaper 8 + LCM-LoRA (IMG-06):** 4–6 steps, planning RSS ~1.8 GB.
    *   **Realistic Vision v5.1 + LCM-LoRA (IMG-06):** 4–6 steps, photorealistic styling.
    *   **SDXL-Lightning (IMG-09):** 4 steps, 768/1024 resolution. Blocked on 2.5 GB ceiling (requires 3.8–4.2 GB flagship RAM exception).
###### req-eng-05-7-2
*   **Phase 2 Checkpoints ([`ENG-05.7.2`](#req-eng-05-7-2) [![](https://img.shields.io/badge/-In%20Progress-dbab09)](../TRACE.md#req-eng-05-7-2)):**
    *   **SDXS-512-DreamShaper (IMG-15):** Pruned graph, 1 step, ~1.1 GB RSS, TAESD decoder.
    *   **SnapFusion / BK-SDM-v1.5 (IMG-16):** 8–20 steps, ~0.9–1.2 GB RSS.
    *   **Qualcomm AI Hub SD 1.5 (IMG-17):** HTP context binary, 20 steps (or 4 with LCM), ~1.6 GB RSS.
    *   **Qualcomm AI Hub SD 2.1 W8A16:** Device-specific HTP context binaries, metadata-driven graph and text-embedding compatibility (`ENG-05.1.1`); validate on Snapdragon 8 Elite for Galaxy.
    *   **W8A16 SD-Turbo (IMG-18):** Pruned NPU context binary, ~1.3 GB RSS.
###### req-eng-05-7-5
*   **SDXS-512-DreamShaper and DreamShaper-8 LCM on Hexagon ([`ENG-05.7.5`](#req-eng-05-7-5) [![](https://img.shields.io/badge/-Shipped-2ea44f)](../TRACE.md#req-eng-05-7-5)):** 1-step SDXS and 4-step LCM context binaries on Hexagon v79. Sprint 12, 2026-10-12.
###### req-eng-05-7-6
*   **DreamShaper-8 CAST (IP-Adapter) on Hexagon ([`ENG-05.7.6`](#req-eng-05-7-6) [![](https://img.shields.io/badge/-Future-6e7681)](../TRACE.md#req-eng-05-7-6)):** `dreamshaper8-cast-npu-8elite`: image-prompt conditioning. Not built.
###### req-eng-05-7-7
*   **RealVisXL V5 Lightning on Hexagon ([`ENG-05.7.7`](#req-eng-05-7-7) [![](https://img.shields.io/badge/-Future-6e7681)](../TRACE.md#req-eng-05-7-7)):** SDXL, dual text encoders, 3.96 GB folder. Not built.
###### req-eng-05-7-8
*   **Animagine XL 3.1 Lightning on Hexagon ([`ENG-05.7.8`](#req-eng-05-7-8) [![](https://img.shields.io/badge/-Future-6e7681)](../TRACE.md#req-eng-05-7-8)):** SDXL, dual text encoders, 3.96 GB folder. Not built.
###### req-eng-05-7-9
*   **RealVis 5.1 Inpaint on Hexagon ([`ENG-05.7.9`](#req-eng-05-7-9) [![](https://img.shields.io/badge/-Shipped-2ea44f)](../TRACE.md#req-eng-05-7-9)):** Inpaint UNet with a mask input (`realvis51-inpaint-npu-8elite`), Sprint 13.
###### req-eng-05-7-3
*   **Phase 3 Checkpoints ([`ENG-05.7.3`](#req-eng-05-7-3) [![](https://img.shields.io/badge/-Future-6e7681)](../TRACE.md#req-eng-05-7-3)):** `torch.export` SD 1.5 / SD-Turbo (IMG-21) and mobile DiT architectures (IMG-22).
###### req-eng-05-3
*   **Conditioning & Image-to-Image ([`ENG-05.3`](#req-eng-05-3) [![](https://img.shields.io/badge/-Shipped-2ea44f)](../TRACE.md#req-eng-05-3), [`ENG-05.3.1`](#req-eng-05-3-1) [![](https://img.shields.io/badge/-Shipped-2ea44f)](../TRACE.md#req-eng-05-3-1)):**
###### req-eng-05-7-4
*   **LoRA Loading ([`ENG-05.7.4`](#req-eng-05-7-4) [![](https://img.shields.io/badge/-Future-6e7681)](../TRACE.md#req-eng-05-7-4) / IMG-05):** Dynamic LoRA adapter merging on loaded SD graphs.
*   **Image-to-Image (`ENG-05.3` [![](https://img.shields.io/badge/-Shipped-2ea44f)](../TRACE.md#req-eng-05-3) / IMG-07):** Ingests an input image from Lane 3 `frameMemory` along with text prompt and denoise `strength` parameter, returning modified image.
###### req-eng-05-3-1
*   **Inpainting ([`ENG-05.3.1`](#req-eng-05-3-1) [![](https://img.shields.io/badge/-Shipped-2ea44f)](../TRACE.md#req-eng-05-3-1) / IMG-08):** Inpaint execution requiring mask contract over Lane 3.

---

## 5. Spoke Chat Generation Controls & Intent Architecture ([`SPOKE-07.3`](#req-spoke-07-3), [`SPOKE-07.4`](#req-spoke-07-4))
###### req-spoke-07-3
###### req-spoke-07-4
[![](https://img.shields.io/badge/-Future-6e7681)](../TRACE.md#req-spoke-07-3) [![](https://img.shields.io/badge/-Future-6e7681)](../TRACE.md#req-spoke-07-4)

### 5.1 Slash Commands & Inline Flags (`SPOKE-07.3`, [`SPOKE-07.3.1`](#req-spoke-07-3-1)) [![](https://img.shields.io/badge/-Future-6e7681)](../TRACE.md#req-spoke-07-3)
###### req-spoke-07-3-1
*   **Slash Command Triggers:** Spoke Chat composer supports `/image <prompt>` and `/draw <prompt>`, routing execution directly to `Modality.TEXT_TO_IMAGE`.
*   **Inline Flag Grammar (`SPOKE-07.3.1`):**
    ```text
    /image <prompt> [--steps <int>] [--cfg <float>] [--seed <long>] [--neg "<string>"] [--n <int>] [--init <uri>] [--strength <float>] [--width <int>] [--height <int>]
    ```
    Shorthand aliases supported: `-s` (steps), `-c` (cfg), `-n` (negative prompt). Unspecified flags fall back to active Hub Model Tuning preferences.

### 5.2 Autocomplete & Help/About Popup ([`SPOKE-07.3.2`](#req-spoke-07-3-2))
###### req-spoke-07-3-2
*   **Trigger Popup:** When the user types `/` as the leading character in `ChatComposer.kt`, a contextual popup menu appears listing `/image`, `/draw`, `/options`, `/help`.
*   **Inline Help Sheet:** `/image --help` or tapping Help displays a dialog explaining supported flags, allowed ranges, and active defaults.

### 5.3 Composer Attachment Tuning Sheet (`SPOKE-07.4`) [![](https://img.shields.io/badge/-Future-6e7681)](../TRACE.md#req-spoke-07-4)
A visual bottom sheet accessible from the composer attachment menu allows users to adjust diffusion steps, CFG scale, seed, and negative prompt directly within chat before sending, without manually typing flags.

### 5.4 Conversational Intent Decomposition Agent ([`SPOKE-07.3.3`](#req-spoke-07-3-3))
###### req-spoke-07-3-3
For natural language prompts without explicit slash commands (e.g., *"draw a red sports car on a rainy mountain road with no people in the frame"*), a two-stage intent agent invokes the primary text LLM with a dedicated Diffusion Intent System Prompt. The model extracts structured JSON:
*   `prompt`: positive visual description.
*   `negative_prompt`: extracted constraints (*"people, pedestrians, human figures"*).
*   Inferred parameters (`steps`, `cfg_scale`, `seed`).
Spoke Chat dispatches the decomposed parameters directly to `InferenceRequest`.

---

## 6. Generation Execution, Timeout & Error Resilience ([`SPOKE-07.5`](#req-spoke-07-5), [`SPOKE-07.6`](#req-spoke-07-6), [`SPOKE-07.11`](#req-spoke-07-11))
###### req-spoke-07-5
###### req-spoke-07-6
###### req-spoke-07-11
[![](https://img.shields.io/badge/-Shipped-2ea44f)](../TRACE.md#req-spoke-07-5) [![](https://img.shields.io/badge/-Shipped-2ea44f)](../TRACE.md#req-spoke-07-6) [![](https://img.shields.io/badge/-Shipped-2ea44f)](../TRACE.md#req-spoke-07-11)

### 6.1 Timeout Ceiling & Zero Blind Retries (`SPOKE-07.5`) [![](https://img.shields.io/badge/-Shipped-2ea44f)](../TRACE.md#req-spoke-07-5)
*   **60-Second Client Timeout:** Spoke Chat enforces a 60-second timeout for `TEXT_TO_IMAGE` turns, accommodating multi-step NPU diffusion while preventing infinite hangs. Override (Lev 2026-10-08, `SPOKE-01.8`): diffusion progress or a worker heartbeat means the worker is alive, and the turn outruns this 60s ceiling. The ceiling remains only as a hang check after that liveness goes stale.
*   **Strict Retry Suppression:** `LlmRetryPolicy.shouldRetry` strictly returns `false` for `TEXT_TO_IMAGE`. Diffusion failures never enter automatic 3x retry loops, preventing duplicate Inspector runs and UI flashing. Slash commands apply strictly to the composer turn that submitted them.

### 6.2 Context Token Sanitization (`SPOKE-07.6`) [![](https://img.shields.io/badge/-Shipped-2ea44f)](../TRACE.md#req-spoke-07-6)
*   **Flat Gauge Weight:** Generated images contribute a flat **10 tokens** to `calculateActiveTokens()`.
*   **Prompt History Serialization:** In historical conversation context, generated images serialize as `[Generated Image: "$alt"]` rather than Base64 payload blobs, preventing catastrophic context overflow.

### 6.3 Follow-Up Turn CHUNK Accounting (`SPOKE-07.11`) [![](https://img.shields.io/badge/-Shipped-2ea44f)](../TRACE.md#req-spoke-07-11)
Inbound token pipe drain asserts completion tokens against actual written `0x01` CHUNK frames (`PipedCallback.chunksWritten`). This eliminates false truncation error `508` on text turns following an image generation turn. RAM-aware residency unloads diffusion before `TEXT_LLM` only when free RAM cannot fit the subsequent load (`ENG-07.2`). Error `508` remains a genuine truncate indicator.

---

## 7. Interactive Viewer, Storage, Clipboard & Bubble Gating (`SPOKE-07.7`..`SPOKE-07.10`)
[![](https://img.shields.io/badge/-Shipped-2ea44f)](../TRACE.md#req-spoke-07-7) [![](https://img.shields.io/badge/-Shipped-2ea44f)](../TRACE.md#req-spoke-07-10)

### 7.1 Interactive Image Viewer & Generation Metrics ([`SPOKE-07.7`](#req-spoke-07-7)) [![](https://img.shields.io/badge/-Shipped-2ea44f)](../TRACE.md#req-spoke-07-7)
###### req-spoke-07-7
*   **Preview Card Specs:** Chat bubbles display formatted specifications: dimensions, size (`%d×%d PNG • %d KB`), and generation duration (`⏱️ %.1fs`).
*   **Fullscreen Viewer:** Tapping the preview opens a dark-theme fullscreen dialog supporting pinch-to-zoom, pan, direct save to device gallery (`Pictures/BindX` via MediaStore), and clipboard copy.

### 7.2 System Navigation Insets ([`SPOKE-07.8`](#req-spoke-07-8)) [![](https://img.shields.io/badge/-Shipped-2ea44f)](../TRACE.md#req-spoke-07-8)
###### req-spoke-07-8
Fullscreen preview dialog applies window insets (`navigationBarsPadding()`) ensuring that bottom Save and Copy action buttons remain fully visible and clickable above Android gesture bars and 3-button navigation bars.

### 7.3 Clipboard Cross-App Sharing ([`SPOKE-07.9`](#req-spoke-07-9)) [![](https://img.shields.io/badge/-Shipped-2ea44f)](../TRACE.md#req-spoke-07-9)
###### req-spoke-07-9
*   **Sharing Contract:** Copying an image to the Android clipboard must supply a `FileProvider` content URI with `FLAG_GRANT_READ_URI_PERMISSION` and standard MIME type `image/png`.

### 7.4 Image-Only Bubble Action Gating ([`SPOKE-07.10`](#req-spoke-07-10)) [![](https://img.shields.io/badge/-Shipped-2ea44f)](../TRACE.md#req-spoke-07-10)
###### req-spoke-07-10
Assistant turn action bars inspect message content: on image-only bubbles, **Speak** and **Replay** audio action buttons are hidden, while **Copy** and **Retry** buttons remain accessible.

### 7.5 Inspector Parameter Disclosure & Image Details Chevron (`SPOKE-03.8`, `SPOKE-03.9`)
[![](https://img.shields.io/badge/-Shipped-2ea44f)](../TRACE.md#req-spoke-03-8) [![](https://img.shields.io/badge/-Shipped-2ea44f)](../TRACE.md#req-spoke-03-9)
*   **Applied Diffusion Settings Disclosure (`SPOKE-03.8` [![](https://img.shields.io/badge/-Shipped-2ea44f)](../TRACE.md#req-spoke-03-8)):** For `TEXT_TO_IMAGE` turns, the Conversation Inspector displays the applied (resolved) parameter bag: steps, CFG scale, seed, negative prompt, `inspectAllSteps`, and resolution (512×512), reflecting post-Hub governance values.
*   **Image Panel Details Chevron (`SPOKE-03.9` [![](https://img.shields.io/badge/-Shipped-2ea44f)](../TRACE.md#req-spoke-03-9)):** Generated image cards in Spoke Chat and Inspector expose a collapsible details chevron displaying applied diffusion parameters without cluttering primary chat bubbles.

---

## 8. Document Citations & Cross-References

| Reference | Target Document | Description |
| :--- | :--- | :--- |
| <a id="cite-1" name="cite-1"></a>**`[1]`** | [`../../IN_PROGRESS.md`](../../IN_PROGRESS.md) | Active Sprint Status & Live Voice STT Architecture Pivot |
| <a id="cite-2" name="cite-2"></a>**`[2]`** | [`SPEC_MAIN.md`](SPEC_MAIN.md) | Master Architecture, System Topology & 4-Lane IPC Strategy |
| <a id="cite-3" name="cite-3"></a>**`[3]`** | [`SPEC_SEC.md`](SPEC_SEC.md) | Zero-Internet Daemon Boundary & Security Isolation |
| <a id="cite-4" name="cite-4"></a>**`[4]`** | [`../TESTING.md`](../TESTING.md) | Automated Test Matrix & Verification Strategy |
| <a id="cite-5" name="cite-5"></a>**`[5]`** | [`../../TODO.md`](../../TODO.md) | Engineering Task Queue & Implementation Priorities |
| <a id="cite-6" name="cite-6"></a>**`[6]`** | [`../DEVICE_DEPLOY.md`](../DEVICE_DEPLOY.md) | Physical Hardware Deployment, 16KB ELF Alignment & Keystore Signing |
| <a id="cite-7" name="cite-7"></a>**`[7]`** | [`../MODEL_GUIDE.md`](../MODEL_GUIDE.md) | Mobile Model Starter Suite Acquisition & Sidecar Metadata |
| <a id="cite-8" name="cite-8"></a>**`[8]`** | [`SPEC_ENG.md#4-additive-memory-residency-streaming-tts-budget-eng-04-eng-07`](SPEC_ENG.md#4-additive-memory-residency-streaming-tts-budget-eng-04-eng-07) | Additive Memory Residency & Streaming TTS Budget |
| <a id="cite-9" name="cite-9"></a>**`[9]`** | [`../DEVICE_DEPLOY.md#5-github-releases-distribution-workflows`](../DEVICE_DEPLOY.md#5-github-releases-distribution-workflows) | GitHub Releases Workflows & Release Distribution |
| <a id="cite-10" name="cite-10"></a>**`[10]`** | [`../ROADMAP.md`](../ROADMAP.md) | Engineering Backlog & Phased Milestone History |

