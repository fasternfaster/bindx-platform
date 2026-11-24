# Specification: On-Device Image Generation & Diffusion (`IMG`)

## Architectural Mission & NPU Diffusion Topology

BindX provides fully offline, on-device image diffusion executing on mobile hardware acceleration (Qualcomm Snapdragon Hexagon NPU via QNN or OpenCL/GPU fallback), producing high-fidelity images without cloud connectivity or data egress[cite: [2](#cite-2), [3](#cite-3)].

Operating as an auxiliary generative modality within `:inference_worker` ([`RT-04.7`](SPEC_RUNTIME.md#req-rt-04-7)), image diffusion is isolated from the main daemon process, ensuring that driver panics, memory pressure, or shader compile faults never destabilize core platform services.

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
        Router["Image Engine Router (IRM-10 / IMG-01.4)"]
        QNN["Hexagon NPU QNN Pipeline (IMG-01)<br/>libbindx_qnn.so / FastRPC HTP v79<br/>• text_encoder.bin (CLIP)<br/>• unet.bin (DDIM Latent Denoising)<br/>• vae.bin (Latent Decoder)"]
        ORTQNN["ORT-QNN EP (IMG-01.4.1)<br/>Pruned Graphs (W8A16)"]
        
        Router -->|"Context Binaries"| QNN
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

## IMG-01 On-Device NPU Diffusion Engine Runtime
###### req-img-01
[![](https://img.shields.io/badge/-Shipped-2ea44f)](../TRACE.md#req-img-01) ![](https://img.shields.io/badge/-Manual%20Test-e3b341)
**Tests:** [`TC-ENG-005`](../TESTING.md#3-native-engine--hardware-alignment-test-cases-eng)
**Notes:** On-device multi-graph diffusion via Qualcomm QNN NPU (Hexagon v79). Text encoder, UNet, VAE pipeline. Peak RSS 1.22 GB < 2.5 GB. 4.4s latency.
**Cites:** [cite: [10](../TRACE.md#cite-10)]
Image diffusion runs on device on the Hexagon NPU via QNN: engine architecture, token delivery and storage invariants, conditioning and image-to-image, an image engine router, sequential stage unload, fixed ONNX graph profiles and a checkpoint roster.
**Summary:** On-Device Image Diffusion

### IMG-01.1 Engine Architecture & Physical Proof
###### req-img-01-1
[![](https://img.shields.io/badge/-Shipped-2ea44f)](../TRACE.md#req-img-01-1) ![](https://img.shields.io/badge/-Manual%20Test-e3b341)
**Tests:** [`TC-ENG-005`](../TESTING.md#3-native-engine--hardware-alignment-test-cases-eng)
**Notes:** SD 1.5 context binaries on Hexagon v79 (`text_encoder.bin`, `unet.bin`, `vae.bin`). Verified on Galaxy S25 Ultra.
**Summary:** First Proof: Stable Diffusion on Hexagon v79 NPU
*   **Multi-Graph Hardware Pipeline:** Multi-graph pipeline executing on Qualcomm Snapdragon 8 Elite Hexagon v79 NPU via QNN (`text_encoder.bin`, `unet.bin`, `vae.bin`). Verified on Samsung Galaxy S25 Ultra (SM-S938U) via `TC-ENG-005` with latency ~4.4s and peak RSS 1220 MB (< 2.5 GB ceiling).
*   **Hexagon FastRPC Skel Loading:** Qualcomm Stable Diffusion context binaries load on Hexagon v79 NPU via FastRPC (`libcdsprpc.so`, `libQnnHtpV79Skel.so`).
*   **Graph Identifier Aliasing:** To accommodate varying export tools and Qualcomm AI Hub naming schemes, native runtime accepts:
    *   **Text Encoder:** `stable_diffusion_v1_5_text_encoder`, `text_encoder`, `textEncoder`, or `model`.
    *   **UNet:** `stable_diffusion_v1_5_unet`, `unet`, or `model`.
    *   **VAE:** `stable_diffusion_v1_5_vae`, `vae`, `vae_decoder`, or `model`.

#### IMG-01.1.1 Metadata-Driven QNN Bundle Compatibility
###### req-img-01-1-1
[![](https://img.shields.io/badge/-Broken%2FRegressed-cf222e)](../TRACE.md#req-img-01-1-1) ![](https://img.shields.io/badge/-Unverified-cf222e)
**Tests:** [`TC-ENG-005`](../TESTING.md#tc-eng-005-stable-diffusion-on-npu-qnn-hexagon-v79)
**Notes:** SD 2.1 graph load and all inference stages complete, but prompt fidelity is unacceptable. Device trace uses the SD 1.5 DDIM path and clips timestep 999 to the quantized maximum 951; verify the Qualcomm model's required sampler/tokenizer profile.
**Summary:** Metadata-Driven Qualcomm QNN Diffusion Bundles
*   **Metadata-Driven QNN Bundle Compatibility ([`IMG-01.1.1`](#req-img-01-1-1)):** For each Qualcomm QNN context binary, the runtime reads graph names, tensor names, shapes, and quantization parameters from the embedded QNN system metadata. It tries known graph aliases first, then accepts the sole graph in a binary when its name is unfamiliar; ambiguous or incomplete graph metadata fails with a specific diagnostic. Token and text-conditioning buffers use graph-reported dimensions, and the text encoder output shape must exactly match the UNet `text_emb` input shape. This preserves SD 1.5 and supports the Qualcomm AI Hub Stable Diffusion 2.1 W8A16 bundle (text embedding `[1, 77, 1024]`) while retaining the current latent `[1, 64, 64, 4]` and 512×512 VAE profile. The adjacent `metadata.json` is descriptive; QNN binary metadata is the runtime source of truth.

### IMG-01.2 Token Delivery & Storage Invariants
###### req-img-01-2
[![](https://img.shields.io/badge/-Shipped-2ea44f)](../TRACE.md#req-img-01-2) ![](https://img.shields.io/badge/-Manual%20Test-e3b341)
**Tests:** [`TC-ENG-005`](../TESTING.md#3-native-engine--hardware-alignment-test-cases-eng)
**Notes:** Final image delivered as typed `GeneratedImage` (PNG file path + read-only fd) on `IInferenceCallback.onImageGenerated` before `onComplete`; Lane 2 stays empty (2026-10-05). Was a Markdown data URI over `onToken` (422 KB PNG baseline). Room audit row still stores a data URI for Inspector.
**Summary:** Progressive Generation Token Feedback & Base64 URIs
*   **Typed Final-Image Delivery:** The final image is a file, not Lane 2 bytes. The daemon calls `IInferenceCallback.onImageGenerated(GeneratedImage)` once, before `onComplete(stats)`. `GeneratedImage` carries `filePath` (Hub-side absolute path), `mimeType` (`image/png`), `width`, `height`, `byteSize`, `appliedParams` (`ImageGenerationParams` the engine actually ran with), and `imageFd` (read-only `ParcelFileDescriptor` of the same file so another app can copy it without storage access; the receiver closes it). SDK: `InferenceEvent.ImageReady`. Lane 2 is opened and closed (POSIX EOF) with zero bytes for image turns.
*   **Persistent Storage:** Lossless output PNG is written to Hub external app files under `generated_images/img_<timestamp>.png` (~420 KB per 512×512 image). A failed write fails the turn (`ERROR_INTERNAL`). Spoke Chat copies the PNG from `imageFd` into its own `filesDir/generated_images/` and stores `![prompt](file:///…)` plus `MessageNode.imageSettingsJson`; no data URI, no `<!--bindx:image-settings-->` marker.
*   **Modality Lifecycle Handoff:** Modality `TEXT_TO_IMAGE` is brokered by the daemon to `:inference_worker`, which instantiates `QnnEngine`. The call reports `onRoutingDecided`, invokes dynamic memory checks, runs the text encoder, UNet denoising loop, and VAE decoder, and completes with an authoritative Room audit log entry ([`RT-04.7`](SPEC_RUNTIME.md#req-rt-04-7)).

#### IMG-01.2.1 Progressive Step Previews & Denoising Progress
###### req-img-01-2-1
[![](https://img.shields.io/badge/-Shipped-2ea44f)](../TRACE.md#req-img-01-2-1) ![](https://img.shields.io/badge/-Manual%20Test-e3b341)
**Tests:** [`TC-ENG-005`](../TESTING.md#3-native-engine--hardware-alignment-test-cases-eng)
**Notes:** Sparse JPEG previews (~steps/5) + step progress as typed Lane 1 callbacks (`onDiffusionProgress` / `onDiffusionPreview`; no token-pipe wire tags); inspectAllSteps; Spoke live replace-preview from a `file://` cache JPEG, %/steps in bubble, latency when perf on. Phone OK (2026-09-29) on the pre-Phase 2 wire; phone re-check of typed path pending.
**Summary:** Progressive Denoising Step Previews
During multi-step QNN DDIM sampling, the Hub streams incremental **progress** and optional **preview frames** so Spoke displays resolving imagery and percentage completion instead of an idle spinner.

*   **Progress Cadence:** After each DDIM reverse step, the daemon calls `IInferenceCallback.onDiffusionProgress(DiffusionProgress)` with typed integers (`step` 1-based, `totalSteps`, `percent`, `elapsedMillis`). SDK: `InferenceEvent.DiffusionStep`.
*   **Sparse Preview Decoding:** Latents are decoded through the resident VAE on a **sparse** schedule by default (~every `max(1, steps/5)` milestones, including an early frame). Preview cadence is a product/perf tradeoff—extra VAE decode passes add latency. Each frame goes out as `IInferenceCallback.onDiffusionPreview(DiffusionPreview)`: raw JPEG bytes (q55, 512×512) with `step`, `totalSteps`, `width`, `height`, `mimeType`. No Base64. Frames above `DiffusionPreview.MAX_BYTES` (256 KB) are dropped, not split, to stay inside the Binder async budget. SDK: `InferenceEvent.PreviewFrame`.
*   **Inspect All Steps (Opt-In Debug Mode):** `ImageGenerationParams.inspectAllSteps` (default **false**) and/or Hub Model Tuning toggle **Inspect all steps**. When enabled, the engine decodes and emits a preview for **every** reverse denoise step for inspector/debugging analysis. Default remains false for performance. Enabled via either Hub setting OR app request (no Important! lock on this debug dial).
*   **In-Bubble Replacement:** On each preview event or final image delivery, Spoke Chat **replaces** the in-bubble image markdown rather than appending stacked images. Previews are written to `cacheDir/diffusion_previews/<requestId>_<step>.jpg` and shown as `file://` markdown; the final [`IMG-01.2`](#req-img-01-2) PNG replaces the last preview and the preview files are deleted (also on cancel/failure).
*   **Visual Continuity:** DDIM with $\eta=0$ is deterministic but **discrete**. Sparse decode intervals jump between frames (structure appears, then fine detail). Even every-step inspect mode is stepwise, not motion-interpolated.
*   **Typed Out-of-Band Channel (Shipped):** Progress, previews, and the final image travel only as typed Lane 1 AIDL callbacks (`onDiffusionProgress`, `onDiffusionPreview`, `onImageGenerated`), relayed 1:1 from `IInferenceWorkerCallback` by the daemon. Worker callbacks are serialized per binder, so `onImageGenerated` always reaches the client before `onComplete`. The former `<!--bindx:diff-progress-->` / `<!--bindx:diff-preview-->` / `<!--bindx:image-settings-->` wire tags and Base64 data URIs are gone from Lane 2, and audit rows store media in typed Room columns (`audioUri` / `audioBytes`, `imageUri`).

#### IMG-01.2.2 Diffusion Parameter Model Tuning UI
###### req-img-01-2-2
[![](https://img.shields.io/badge/-Shipped-2ea44f)](../TRACE.md#req-img-01-2-2) ![](https://img.shields.io/badge/-CI%20Suite-2ea44f)
**Tests:** [`TC-ENG-005`](../TESTING.md#3-native-engine--hardware-alignment-test-cases-eng)
**Notes:** BindX Manager ModelTuningSheet sliders for Steps, CFG Scale, Seed, Negative Prompt, dedicated NPU lock
*   **BindX Manager Tuning Sheet:** Per-model tuning for `TEXT_TO_IMAGE` models in BindX Manager (`ModelTuningSheet.kt`) exposes sliders and inputs:
    *   **Inference Steps:** Slider 1–100 (default 15).
    *   **Guidance / CFG Scale:** Slider 1.0–15.0 (default 7.5).
    *   **Negative Prompt:** Freeform text input field.
    *   **Seed:** Numeric configuration or randomized.
*   **Important! Hub Lock:** Each dial provides an **Important!** Hub-lock checkbox granting the user/Hub immutable final-say over calling applications ([`IMG-01.2.3`](#req-img-01-2-3)).
*   **Hardware Acceleration Gating:** Acceleration selector cards (AUTO / GPU / CPU) are suppressed for image models because mobile diffusion graph binaries run dedicated on the Qualcomm Hexagon NPU.

##### IMG-01.2.2.1 Image Model Capability Label Honesty
###### req-img-01-2-2-1
[![](https://img.shields.io/badge/-Shipped-2ea44f)](../TRACE.md#req-img-01-2-2-1) ![](https://img.shields.io/badge/-CI%20Suite-2ea44f)
**Tests:** [`TC-ENG-005`](../TESTING.md#3-native-engine--hardware-alignment-test-cases-eng)
**Notes:** `HardwareAssetMatrix.evaluate` routes `TEXT_TO_IMAGE` / `IMAGE_GENERATION` / `IMAGE_DIFFUSION` to `FULLY_ACCELERATED` with badge `🟢 NPU-only (HTP)` (never `CPU (KleidiAI)`), independent of cache state, SoC, or stale CPU/GPU hints; compact chip `🟢 NPU`. Unit: HardwareAssetMatrixTest, ModelItemFormatTest.
*   **Image Model Capability Label Honesty ([`IMG-01.2.2.1`](#req-img-01-2-2-1)):** Even when acceleration cards are suppressed, model-list / catalog target chips must not report a false `CPU` label for NPU-dedicated diffusion graphs (e.g. Stable Diffusion 1.5 after cache clear, before first run). Show `NPU` (or an explicit Not applicable / NPU-only state). CPU and GPU are not selectable execution paths for these graphs. `HardwareAssetMatrix` reports `🟢 NPU-only (HTP)` for image modalities and the compact target chip renders `🟢 NPU`.

#### IMG-01.2.3 SDK & AIDL Diffusion Parameter Exposure
###### req-img-01-2-3
[![](https://img.shields.io/badge/-Shipped-2ea44f)](../TRACE.md#req-img-01-2-3) ![](https://img.shields.io/badge/-Manual%20Test-e3b341)
**Tests:** [`TC-ENG-005`](../TESTING.md#3-native-engine--hardware-alignment-test-cases-eng)
**Notes:** Bags + unified precedence + ack. Phone E2E verified (2026-11-21). SPEC_IMAGE.md / SPEC_IPC IPC-01.1.1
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
    *   `initImage` (Content URI or Lane 3 byte buffer): source image for image-to-image editing ([`IMG-01.3`](#req-img-01-3)).
    *   `strength` (Float, 0.0–1.0): img2img denoise strength; ignored when no init image is provided.
    *   `width` / `height` (Int, default 512): requested output resolution. Current AI Hub SD1.5 QNN graphs are fixed at 512×512 (latent 64×64×4); non-512 requests acknowledge `CLAMPED` or `HUB_FINAL_SAY` until multi-profile models are deployed ([`IMG-01.6`](#req-img-01-6)).
*   **Unified Hierarchical Cascading Precedence:** Generation dials follow the cascading configuration model:
    $$\text{Resolved} = \text{Merge}(\text{Engine Default}, \text{Model Default}, \text{App Request}, \text{User Hub Override})$$
    A checked **Important!** Hub lock in Model Tuning enforces Hub authority over the application request.
*   **Asked ≠ Provided Shield Acknowledgement (`onParamsAcknowledged`):**  
    When Hub or the engine cannot honor the exact values requested by the client app, the daemon emits `IInferenceCallback.onParamsAcknowledged(InferenceAck)` (SDK: `InferenceEvent.ParamsAcknowledged`). This shields app developers from end-user blame by certifying why output deviated from requested parameters.
    *   **Reason Codes (`InferenceAckReason`):**
        *   `CLAMPED`: Parameter was accepted but bounded into valid range (e.g. steps $150 \rightarrow 100$).
        *   `IMPORTANT_OVERRIDE`: Dial was overridden by Hub Model Tuning's Important! lock.
        *   `MODEL_SUBSTITUTION`: Requested model ID or tier was unavailable; surrogate assigned.
        *   `HUB_FINAL_SAY`: Overridden by platform safety or resource governance policies.
        *   `RESOURCE_CONSTRAINT`: Context or generation parameters rewritten to prevent OOM ([`ENG-07.5.1`](SPEC_ENG.md#req-eng-07-5-1)).
*   **Verification Evidence:** JVM unit tests cover parameter bag serialization, dial resolution, and ack parsing. E2E NPU diffusion with Important! override was verified on physical SM-S938U on 2026-09-28 (`TC-ENG-005`).

#### IMG-01.2.4 Diffusion Quality & Step Schedule Investigation
###### req-img-01-2-4
[![](https://img.shields.io/badge/-Shipped-2ea44f)](../TRACE.md#req-img-01-2-4) ![](https://img.shields.io/badge/-Manual%20Test-e3b341)
**Tests:** [`TC-ENG-005`](../TESTING.md#3-native-engine--hardware-alignment-test-cases-eng)
**Notes:** VAE no double /0.18215; clip_sample=false; CLIP </w> order; HF trailing DDIM. Phone quality OK (2026-09-28). Steps max 50->100
Shipped and verified on physical hardware (SM-S938U, 2026-09-28). Root quality remediations:
1.  **VAE Scale Correction:** Ceased duplicate `/0.18215` scaling before AI Hub `VaeDecoderQuantizable` (scale is baked into graph weights; double scaling crushed contrast and produced dark purple casts).
2.  **Clip Sample Disabled:** Configured `clip_sample = false` per SD1.5 `scheduler_config.json` (enabling clip sampling caused high-CFG multi-step artifacts and subject collapse).
3.  **CLIP Vocabulary Order:** Aligned CLIP `</w>` token vocabulary indexing to match OpenAI / `stable-diffusion.cpp` order (unordered hash map serialization previously scrambled prompt conditioning).
4.  **DDIM Trailing Timesteps:** Preserved Hugging Face trailing DDIM schedule, `final_alpha = 1.0`, and metadata-driven quantization for Text Encoder, UNet, and VAE.

### IMG-01.3 Conditioning & Image-to-Image
###### req-img-01-3
[![](https://img.shields.io/badge/-Shipped-2ea44f)](../TRACE.md#req-img-01-3) ![](https://img.shields.io/badge/-Manual%20Test-e3b341)
**Tests:** [`TC-ENG-005`](../TESTING.md#3-native-engine--hardware-alignment-test-cases-eng)
**Notes:** IRM-07. Init image on `frameMemories` (exactly one image; more than one is refused with `ERROR_BAD_REQUEST`), `strength` start index + add_noise (DPM++ 2M Karras). Shipped on the RealVis 5.1 inpaint UNet with a full-repaint mask (Sprint 13, 2026-10-12); a base-UNet img2img path is not built.
**Summary:** Image-to-Image Edit from a Lane 3 Frame
*   **Conditioning & Image-to-Image ([`IMG-01.3`](#req-img-01-3), [`IMG-01.3.1`](#req-img-01-3-1)):**

#### IMG-01.3.1 Inpainting
###### req-img-01-3-1
[![](https://img.shields.io/badge/-Shipped-2ea44f)](../TRACE.md#req-img-01-3-1) ![](https://img.shields.io/badge/-Manual%20Test-e3b341)
**Tests:** [`TC-ENG-005`](../TESTING.md#3-native-engine--hardware-alignment-test-cases-eng)
**Notes:** IRM-08. Source image on `frameMemories` (exactly one), mask on maskMemory (white = repaint): Replace and Uncrop. Device run through the request path, screen off (Sprint 13, 2026-10-12).
**Summary:** Inpainting with a Lane 3 Mask
*   **Inpainting ([`IMG-01.3.1`](#req-img-01-3-1) / IRM-08):** Inpaint execution requiring mask contract over Lane 3.

### IMG-01.4 Image Engine Router & Multiphase Runtime Evolution
###### req-img-01-4
[![](https://img.shields.io/badge/-Future-6e7681)](../TRACE.md#req-img-01-4) ![](https://img.shields.io/badge/-Unverified-cf222e)
**Tests:** [`TC-ENG-005`](../TESTING.md#3-native-engine--hardware-alignment-test-cases-eng)
**Notes:** Standard SD to sd.cpp (IRM-10) — that engine is retired 2026-11-13, so the router has one image path: QNN context binaries. Pruned and QNN bins to ORT-QNN (IRM-19).
```mermaid
flowchart TD
    Incoming["Incoming Image Generation Request"] --> Inspect{"Model Artifact Format & Architecture"}
    Inspect -->|"Unpruned SD 1.x / 2.x / SDXL<br/>(.safetensors or .gguf)"| Reject["Rejected: needs a QNN context pack<br/>(stable-diffusion.cpp retired 2026-11-13)"]
    Inspect -->|"Pruned UNet / QNN Context Binaries<br/>(SDXS, SnapFusion, W8A16 .bin)"| QNNEngine["Phase 2: ORT-QNN / QnnEngine<br/>(Hexagon HTP v79 NPU)"]
    Inspect -->|"torch.export Checkpoint"| ExecuTorch["Phase 3: ExecuTorch Qualcomm<br/>(Future Spike)"]
```

#### IMG-01.4.1 Phase 2 Library: ORT-QNN EP on Hexagon HTP
###### req-img-01-4-1
[![](https://img.shields.io/badge/-In%20Progress-dbab09)](../TRACE.md#req-img-01-4-1) ![](https://img.shields.io/badge/-Manual%20Test-e3b341)
**Tests:** [`TC-ENG-005`](../TESTING.md#3-native-engine--hardware-alignment-test-cases-eng)
**Notes:** IRM-11. ORT-QNN 1.28.0 EP loads EPContext ONNX wrappers on HTP with CPU fallback off (`EpContextModel`, Sprint 13). Pruned W8A16 graphs are not run yet.
**Summary:** Phase 2: ORT-QNN (Hexagon, W8A16)
*   **ONNX Runtime QNN Execution Provider:** Runs pruned W8A16 models on Qualcomm Hexagon NPU (IRM-11).

#### IMG-01.4.2 Phase 1 Library: `stable-diffusion.cpp`
###### req-img-01-4-2
[![](https://img.shields.io/badge/-Shipped-2ea44f)](../TRACE.md#req-img-01-4-2) ![](https://img.shields.io/badge/-Manual%20Test-e3b341)
**Tests:** [`TC-ENG-005`](../TESTING.md#3-native-engine--hardware-alignment-test-cases-eng)
**Notes:** IRM-02. Cross-compiled with OpenCL & 16 KB alignment. Verified on device generating Stable Diffusion 1.5 image. Vulkan backend bypassed on Adreno 830 (driver compiler bugs), the engine paused behind a default-off flag, and the whole library **retired 2026-11-13** — submodule, JNI source, flag, and packaged `.so` are gone; the row stays as the record of what was verified and where the forks are. Its generated CLIP merges table is vendored at `bindx-service/src/main/cpp/qnn/clip_merges.hpp`, because the QNN tokenizer still reads it. Boundary now: [`INFRA-10`](SPEC_INFRA.md#req-infra-10).
**Summary:** Phase 1: stable-diffusion.cpp (Adreno OpenCL)
*   **Adreno OpenCL Hardware Acceleration:** Cross-compiled for `arm64-v8a` with Android NDK, OpenCL enabled (`SD_OPENCL=ON`), and strict 16 KB page alignment ([`ENG-08`](SPEC_ENG.md#req-eng-08)).

#### IMG-01.4.3 Phase 3 Library: ExecuTorch Qualcomm Backend
###### req-img-01-4-3
[![](https://img.shields.io/badge/-Future-6e7681)](../TRACE.md#req-img-01-4-3) ![](https://img.shields.io/badge/-Unverified-cf222e)
**Tests:** [`TC-ENG-005`](../TESTING.md#3-native-engine--hardware-alignment-test-cases-eng)
**Notes:** IRM-20. Do not start until a Phase 2 image is measured.
**Summary:** Phase 3: ExecuTorch Qualcomm Backend
Direct PyTorch execution via `torch.export` targeted to Qualcomm NPU backend, eliminating intermediate ONNX conversion steps. Scheduled after Phase 2 benchmarks are completed.

### IMG-01.5 Phase 2 Sequential Stage Unload
###### req-img-01-5
[![](https://img.shields.io/badge/-Future-6e7681)](../TRACE.md#req-img-01-5) ![](https://img.shields.io/badge/-Unverified-cf222e)
**Tests:** [`TC-ENG-005`](../TESTING.md#3-native-engine--hardware-alignment-test-cases-eng)
**Notes:** IRM-14. One ONNX stage at a time. 2.5 GB ceiling unchanged.
**Summary:** Phase 2 Stage Unload (encoder, UNet, VAE)
For constrained devices (IRM-14):
1.  **Stage 1:** Load Text Encoder, encode prompt embeddings, unload Text Encoder.
2.  **Stage 2:** Load UNet, execute DDIM reverse iterative denoising loop, unload UNet.
3.  **Stage 3:** Load VAE, decode latent tensor into raw RGB pixels, unload VAE.
Peak RSS remains strictly below 2.5 GB even on 8 GB devices. (SDXS utilizes TAESD decoding for even tighter memory envelopes).

### IMG-01.6 Fixed ONNX Graph Profiles
###### req-img-01-6
[![](https://img.shields.io/badge/-Shipped-2ea44f)](../TRACE.md#req-img-01-6) ![](https://img.shields.io/badge/-Manual%20Test-e3b341)
**Tests:** [`TC-ENG-005`](../TESTING.md#3-native-engine--hardware-alignment-test-cases-eng)
**Notes:** IRM-12 and IRM-13. Fixed 512x512, batch 1, sequence 77 v79 profile enforced at load; RealVis 5.1 graphs verified (Sprint 13). v73 and v75 bins do not cover v79.
**Summary:** Phase 2 Fixed ONNX Profiles and HTP v79 Compile
*   **Fixed ONNX Graph Profiles ([`IMG-01.6`](#req-img-01-6)):** Static profile calibrated for 512×512 resolution, batch size 1, sequence length 77. Compiled specifically for Hexagon v79 (`libQnnHtpV79Skel.so`). Compilations read local models without network permissions ([`SEC-01`](SPEC_SEC.md#req-sec-01)).

### IMG-01.7 Image Checkpoint Roster & Conditioning Roadmap
###### req-img-01-7
[![](https://img.shields.io/badge/-In%20Progress-dbab09)](../TRACE.md#req-img-01-7) ![](https://img.shields.io/badge/-Manual%20Test-e3b341)
**Tests:** [`TC-ENG-005`](../TESTING.md#3-native-engine--hardware-alignment-test-cases-eng)
**Notes:** SDXS and DreamShaper-8 LCM shipped (`IMG-01.7.5`), RealVis 5.1 Inpaint shipped (`IMG-01.7.9`); the rest of the roster is open.
Diffusion models exceed 1 GB and are excluded from the curated starter suite ([`AST-03`](SPEC_AST.md#req-ast-03)). Detailed roadmap:

#### IMG-01.7.1 Phase 1 Checkpoints
###### req-img-01-7-1
[![](https://img.shields.io/badge/-Future-6e7681)](../TRACE.md#req-img-01-7-1) ![](https://img.shields.io/badge/-Unverified-cf222e)
**Tests:** [`TC-ENG-005`](../TESTING.md#3-native-engine--hardware-alignment-test-cases-eng)
**Notes:** IRM-04, IRM-06, IRM-09. SDXL-Lightning blocked by the 2.5 GB ceiling.
**Summary:** Phase 1 Checkpoints (SD-Turbo, DreamShaper, Realistic Vision, SDXL-Lightning)
*   **Phase 1 Checkpoints ([`IMG-01.7.1`](#req-img-01-7-1)):**
    *   **SD-Turbo (`stabilityai/sd-turbo` - IRM-04):** 1 step, 512×512, planning RSS ~1.5 GB. MVP model.
    *   **DreamShaper 8 + LCM-LoRA (IRM-06):** 4–6 steps, planning RSS ~1.8 GB.
    *   **Realistic Vision v5.1 + LCM-LoRA (IRM-06):** 4–6 steps, photorealistic styling.
    *   **SDXL-Lightning (IRM-09):** 4 steps, 768/1024 resolution. Blocked on 2.5 GB ceiling (requires 3.8–4.2 GB flagship RAM exception).

#### IMG-01.7.2 Phase 2 Checkpoints
###### req-img-01-7-2
[![](https://img.shields.io/badge/-In%20Progress-dbab09)](../TRACE.md#req-img-01-7-2) ![](https://img.shields.io/badge/-Manual%20Test-e3b341)
**Tests:** [`TC-ENG-005`](../TESTING.md#3-native-engine--hardware-alignment-test-cases-eng)
**Notes:** SDXS-512-DreamShaper shipped (`IMG-01.7.5`). SnapFusion, BK-SDM, AI Hub SD 1.5 and W8A16 SD-Turbo are open. BK-SDM deferred 2026-11-13 with Sprint 31 task 4.
**Summary:** Phase 2 Checkpoints (SDXS, SnapFusion, BK-SDM, AI Hub SD 1.5)
*   **Phase 2 Checkpoints ([`IMG-01.7.2`](#req-img-01-7-2)):**
    *   **SDXS-512-DreamShaper (IRM-15):** Pruned graph, 1 step, ~1.1 GB RSS, TAESD decoder.
    *   **SnapFusion / BK-SDM-v1.5 (IRM-16):** 8–20 steps, ~0.9–1.2 GB RSS. `bk-sdm-tiny-lcm-qnn-sm8750` stays unbuilt, deferred with Sprint 31 task 4 on 2026-11-13. Two things make it more than a compile: **no BK-SDM-Tiny LCM checkpoint is published anywhere**, so the pack needs [nota-ai/bk-sdm-tiny](https://huggingface.co/nota-ai/bk-sdm-tiny) with an SD 1.5 LCM LoRA fused by us, or the row renamed to plain BK-SDM-Tiny at 8–20 steps; and that catalog row is the [`AST-03.5`](SPEC_AST.md#req-ast-03-5) failure-card fixture, so shipping weights there must move the fixture first.
    *   **Qualcomm AI Hub SD 1.5 (IRM-17):** HTP context binary, 20 steps (or 4 with LCM), ~1.6 GB RSS.
    *   **Qualcomm AI Hub SD 2.1 W8A16:** Device-specific HTP context binaries, metadata-driven graph and text-embedding compatibility ([`IMG-01.1.1`](#req-img-01-1-1)); validate on Snapdragon 8 Elite for Galaxy.
    *   **W8A16 SD-Turbo (IRM-18):** Pruned NPU context binary, ~1.3 GB RSS.

#### IMG-01.7.3 Phase 3 Checkpoints
###### req-img-01-7-3
[![](https://img.shields.io/badge/-Future-6e7681)](../TRACE.md#req-img-01-7-3) ![](https://img.shields.io/badge/-Unverified-cf222e)
**Tests:** [`TC-ENG-005`](../TESTING.md#3-native-engine--hardware-alignment-test-cases-eng)
**Notes:** IRM-21 and IRM-22. After ExecuTorch spike.
**Summary:** Phase 3 Checkpoints (torch.export SD, mobile DiT)
*   **Phase 3 Checkpoints ([`IMG-01.7.3`](#req-img-01-7-3)):** `torch.export` SD 1.5 / SD-Turbo (IRM-21) and mobile DiT architectures (IRM-22).

#### IMG-01.7.4 LoRA Loading
###### req-img-01-7-4
[![](https://img.shields.io/badge/-Future-6e7681)](../TRACE.md#req-img-01-7-4) ![](https://img.shields.io/badge/-Unverified-cf222e)
**Tests:** [`TC-ENG-005`](../TESTING.md#3-native-engine--hardware-alignment-test-cases-eng)
**Notes:** IRM-05. Image-to-image is `IMG-01.3`; inpainting is `IMG-01.3.1`.
**Summary:** Phase 1 LoRA Loading
*   **LoRA Loading ([`IMG-01.7.4`](#req-img-01-7-4) / IRM-05):** Dynamic LoRA adapter merging on loaded SD graphs.
*   **Image-to-Image ([`IMG-01.3`](#req-img-01-3) / IRM-07):** Ingests an input image from Lane 3 `frameMemories` (exactly one image) along with text prompt and denoise `strength` parameter, returning modified image.

#### IMG-01.7.5 SDXS-512-DreamShaper and DreamShaper-8 LCM on Hexagon
###### req-img-01-7-5
[![](https://img.shields.io/badge/-Shipped-2ea44f)](../TRACE.md#req-img-01-7-5) ![](https://img.shields.io/badge/-Manual%20Test-e3b341)
**Tests:** [`TC-ENG-005`](../TESTING.md#3-native-engine--hardware-alignment-test-cases-eng)
**Notes:** 1-step SDXS and 4-step LCM context binaries on Hexagon v79. Sprint 12, 2026-10-12.
*   **SDXS-512-DreamShaper and DreamShaper-8 LCM on Hexagon ([`IMG-01.7.5`](#req-img-01-7-5)):** 1-step SDXS and 4-step LCM context binaries on Hexagon v79. Sprint 12, 2026-10-12.

#### IMG-01.7.6 DreamShaper-8 CAST (IP-Adapter) on Hexagon
###### req-img-01-7-6
[![](https://img.shields.io/badge/-Future-6e7681)](../TRACE.md#req-img-01-7-6) ![](https://img.shields.io/badge/-Unverified-cf222e)
**Tests:** [`TC-ENG-005`](../TESTING.md#3-native-engine--hardware-alignment-test-cases-eng)
**Notes:** `dreamshaper8-cast-npu-8elite`: image-prompt conditioning. Not built.
*   **DreamShaper-8 CAST (IP-Adapter) on Hexagon ([`IMG-01.7.6`](#req-img-01-7-6)):** `dreamshaper8-cast-npu-8elite`: image-prompt conditioning. Not built.

#### IMG-01.7.7 RealVisXL V5 Lightning on Hexagon
###### req-img-01-7-7
[![](https://img.shields.io/badge/-Future-6e7681)](../TRACE.md#req-img-01-7-7) ![](https://img.shields.io/badge/-Unverified-cf222e)
**Tests:** [`TC-ENG-005`](../TESTING.md#3-native-engine--hardware-alignment-test-cases-eng)
**Notes:** SDXL, dual text encoders, 3.96 GB folder. Not built.
*   **RealVisXL V5 Lightning on Hexagon ([`IMG-01.7.7`](#req-img-01-7-7)):** SDXL, dual text encoders, 3.96 GB folder. Not built.

#### IMG-01.7.8 Animagine XL 3.1 Lightning on Hexagon
###### req-img-01-7-8
[![](https://img.shields.io/badge/-Future-6e7681)](../TRACE.md#req-img-01-7-8) ![](https://img.shields.io/badge/-Unverified-cf222e)
**Tests:** [`TC-ENG-005`](../TESTING.md#3-native-engine--hardware-alignment-test-cases-eng)
**Notes:** SDXL, dual text encoders, 3.96 GB folder. Not built.
*   **Animagine XL 3.1 Lightning on Hexagon ([`IMG-01.7.8`](#req-img-01-7-8)):** SDXL, dual text encoders, 3.96 GB folder. Not built.

#### IMG-01.7.9 RealVis 5.1 Inpaint on Hexagon
###### req-img-01-7-9
[![](https://img.shields.io/badge/-Shipped-2ea44f)](../TRACE.md#req-img-01-7-9) ![](https://img.shields.io/badge/-Manual%20Test-e3b341)
**Tests:** [`TC-ENG-005`](../TESTING.md#3-native-engine--hardware-alignment-test-cases-eng)
**Notes:** `realvis51-inpaint-npu-8elite`: 9-channel inpaint UNet, VAE encoder/decoder and NPU text encoder on Hexagon v79 via ORT-QNN EPContext. Sprint 13, 2026-10-12.
*   **RealVis 5.1 Inpaint on Hexagon ([`IMG-01.7.9`](#req-img-01-7-9)):** Inpaint UNet with a mask input (`realvis51-inpaint-npu-8elite`), Sprint 13. The catalog modality is image edit (Img Edit), not text-to-image, so a text-to-image compare does not offer it. A request that names this model still runs the inpaint pipeline.

---

## IMG-02 Spoke Image Generation UX
###### req-img-02
[![](https://img.shields.io/badge/-In%20Progress-dbab09)](../TRACE.md#req-img-02) ![](https://img.shields.io/badge/-Unverified-cf222e)
**Tests:** [`TC-SPK-007`](../TESTING.md#5-spoke-ux--observability-test-cases-spk)
**Notes:** Parent for the image-generation UX children moved from `SPOKE-07`. State derived from children.
Parent for the Spoke Chat image-generation requirements moved from [`SPOKE-07`](SPEC_SPOKE.md#req-spoke-07): generation controls and intent ([`IMG-02.3`](#req-img-02-3) with [`IMG-02.3.1`](#req-img-02-3-1)..[`IMG-02.3.3`](#req-img-02-3-3), [`IMG-02.4`](#req-img-02-4), §5), execution, timeout and context handling ([`IMG-02.5`](#req-img-02-5), [`IMG-02.6`](#req-img-02-6), [`IMG-02.11`](#req-img-02-11), §6), and the viewer, insets, clipboard and bubble gating ([`IMG-02.7`](#req-img-02-7)..[`IMG-02.10`](#req-img-02-10), [`IMG-02.12`](#req-img-02-12), §7).

### IMG-02.3 Spoke Chat Generation Controls & Intent Architecture
###### req-img-02-3
[![](https://img.shields.io/badge/-Shipped-2ea44f)](../TRACE.md#req-img-02-3) ![](https://img.shields.io/badge/-CI%20Suite-2ea44f)
**Tests:** [`TC-SPK-007`](../TESTING.md#5-spoke-ux--observability-test-cases-spk)
**Notes:** Shipped 2026-11-23 (Sprint 38 Task 6): `IMG-02.3.1` (inline `--flags`), `IMG-02.3.2` (autocomplete/help), and `IMG-02.3.3` (model-aware `image_prompt_guide` skill + `generate_image(prompt, negative_prompt)` tool).
**Summary:** Image Generation Intent & Slash Command Dispatch (`/image`, `/draw`)
*   **Generate image tool:** When Tools is on and Generate image is on, and an image model is installed, the model may call `generate_image(prompt, negative_prompt?)` with a prompt tailored to the active image model's token budget (e.g. 77 CLIP tokens for on-device QNN diffusion models vs. long-context natural language for Flux/cloud models). The image model receives the picture and optional `negative_prompt`. A leading `draw` or `create an image` is the request and stays out of that prompt. `/image` and `/draw` stay the manual path. The engine unloads the text model or keeps both under the existing memory policy. The picture is saved on that tool row. JVM only. The phone was not used.

#### IMG-02.3.1 Slash Commands & Inline Flags
###### req-img-02-3-1
[![](https://img.shields.io/badge/-Shipped-2ea44f)](../TRACE.md#req-img-02-3-1) ![](https://img.shields.io/badge/-CI%20Suite-2ea44f)
**Tests:** Manual
**Notes:** Shipped 2026-11-22 (Sprint 38 Task 6). `/image` and `/draw` routing with inline `--flags` grammar (`ImageGenTurnTest`).
*   **Slash Command Triggers:** Spoke Chat composer supports `/image <prompt>` and `/draw <prompt>`, routing execution directly to `Modality.TEXT_TO_IMAGE`.
*   **Inline Flag Grammar ([`IMG-02.3.1`](#req-img-02-3-1)):**
    ```text
    /image <prompt> [--steps <int>] [--cfg <float>] [--seed <long>] [--neg "<string>"] [--n <int>] [--init <uri>] [--strength <float>] [--width <int>] [--height <int>]
    ```
    Shorthand aliases supported: `-s` (steps), `-c` (cfg), `-n` (negative prompt). Unspecified flags fall back to active Hub Model Tuning preferences.

#### IMG-02.3.2 Autocomplete & Help/About Popup
###### req-img-02-3-2
[![](https://img.shields.io/badge/-Shipped-2ea44f)](../TRACE.md#req-img-02-3-2) ![](https://img.shields.io/badge/-CI%20Suite-2ea44f)
**Tests:** Manual
**Notes:** Shipped 2026-11-22 (Sprint 38 Task 6). Composer slash-command autocomplete and help catalog (`SlashCommandCatalogTest`).
*   **Trigger Popup:** When the user types `/` as the leading character in `ChatComposer.kt`, a contextual popup menu appears listing `/image`, `/draw`, `/options`, `/help`.
*   **Inline Help Sheet:** `/image --help` or tapping Help displays a dialog explaining supported flags, allowed ranges, and active defaults.

#### IMG-02.3.3 Model-Aware Image Prompt Skill & `generate_image` Tool
###### req-img-02-3-3
[![](https://img.shields.io/badge/-Shipped-2ea44f)](../TRACE.md#req-img-02-3-3) ![](https://img.shields.io/badge/-CI%20Suite-2ea44f)
**Tests:** [`TC-SPK-007`](../TESTING.md#5-spoke-ux--observability-test-cases-spk)
**Notes:** Shipped 2026-11-23 (Sprint 38 Task 6c). Built-in `image_prompt_guide` skill (`SkillKind.IMAGE_PROMPT`) and dynamic `generate_image(prompt, negative_prompt)` tool instructions (`ImagePromptSkillTest`).
For natural language image requests without explicit slash commands, the active chat model uses the built-in `image_prompt_guide` skill (`ImagePromptSkill`) and the dynamically adapted `generate_image` tool schema (`ImagePromptProfile`) tailored to the currently selected image-generation model:
*   **Model-aware token & length guidance:** On-device CLIP-77 diffusion models (e.g., QNN SD 1.5 / SD 2.1 / BK-SDM) instruct the model to front-load the main subject and stay within 77 CLIP tokens (~15–55 words) so prompts are not silently truncated; Flux / SD3 / cloud models allow richer natural-language descriptions (20–120 words).
*   **Expand or summarize:** Brief or vague user requests are expanded with subject, setting, lighting, composition, and style details; verbose prose is summarized into high-signal visual descriptors.
*   **Structured dispatch:** Exclusions (e.g., *"no people"*, *"without text"*) are passed in `negative_prompt` (`ImageGenerationParams.negativePrompt`) alongside `prompt` in `generate_image`.

### IMG-02.4 Composer Attachment Tuning Sheet
###### req-img-02-4
[![](https://img.shields.io/badge/-Shipped-2ea44f)](../TRACE.md#req-img-02-4) ![](https://img.shields.io/badge/-CI%20Suite-2ea44f)
**Tests:** [`TC-SPK-007`](../TESTING.md#5-spoke-ux--observability-test-cases-spk)
**Notes:** Shipped 2026-11-22 (Sprint 38 Task 7). Composer `ImageTuningSheet` controls for diffusion steps, CFG scale, seed, and negative prompt.
**Summary:** Image Generation Parameter Customization

#### Composer Attachment Tuning Sheet ([`IMG-02.4`](#req-img-02-4))

A visual bottom sheet accessible from the composer attachment menu allows users to adjust diffusion steps, CFG scale, seed, and negative prompt directly within chat before sending, without manually typing flags.

### IMG-02.5 Generation Execution, Timeout & Error Resilience
###### req-img-02-5
[![](https://img.shields.io/badge/-Shipped-2ea44f)](../TRACE.md#req-img-02-5) ![](https://img.shields.io/badge/-CI%20Suite-2ea44f)
**Tests:** [`TC-SPK-007`](../TESTING.md#5-spoke-ux--observability-test-cases-spk)
**Notes:** 60s timeout for TEXT_TO_IMAGE; never auto-retries diffusion. A live worker outruns the 60s ceiling (`SPOKE-01.8`).
**Summary:** Spoke Image Generation Timeout & Retry Policy

#### Timeout Ceiling & Zero Blind Retries ([`IMG-02.5`](#req-img-02-5))

*   **60-Second Client Timeout:** Spoke Chat enforces a 60-second timeout for `TEXT_TO_IMAGE` turns, accommodating multi-step NPU diffusion while preventing infinite hangs. Override (2026-10-08, [`SPOKE-01.8`](SPEC_SPOKE.md#req-spoke-01-8)): diffusion progress or a worker heartbeat means the worker is alive, and the turn outruns this 60s ceiling. The ceiling remains only as a hang check after that liveness goes stale.
*   **Strict Retry Suppression:** `LlmRetryPolicy.shouldRetry` strictly returns `false` for `TEXT_TO_IMAGE`. Diffusion failures never enter automatic 3x retry loops, preventing duplicate Inspector runs and UI flashing. Slash commands apply strictly to the composer turn that submitted them.

### IMG-02.6 Context Token Sanitization
###### req-img-02-6
[![](https://img.shields.io/badge/-Shipped-2ea44f)](../TRACE.md#req-img-02-6) ![](https://img.shields.io/badge/-Manual%20Test-e3b341)
**Tests:** [`TC-SPK-007`](../TESTING.md#5-spoke-ux--observability-test-cases-spk)
**Notes:** History serializes a generated image as `[Generated Image: "$alt"]`. The gauge uses the runtime context count without adding a flat constant or estimating characters; context catches up on the subsequent text LLM prefill.
**Summary:** Image Generation Context Sanitization & Dynamic Gauge Tokens

#### Context Token Sanitization ([`IMG-02.6`](#req-img-02-6))

*   **Gauge weight:** A generated image does not add a client-side constant. The context gauge shows the runtime context token count ([`ENG-01.4`](SPEC_ENG.md#req-eng-01-4), [`SPOKE-11.2`](SPEC_SPOKE.md#req-spoke-11-2)).
*   **Prompt History Serialization:** In historical conversation context, generated images serialize as `[Generated Image: "$alt"]` rather than Base64 payload blobs, preventing catastrophic context overflow.

### IMG-02.7 Interactive Image Viewer & Generation Metrics
###### req-img-02-7
[![](https://img.shields.io/badge/-Shipped-2ea44f)](../TRACE.md#req-img-02-7) ![](https://img.shields.io/badge/-Manual%20Test-e3b341)
**Tests:** [`TC-SPK-007`](../TESTING.md#5-spoke-ux--observability-test-cases-spk)
**Notes:** Preview cards with size and generation latency; shared fullscreen viewer with Save/Copy, pinch-to-zoom, pan when zoomed, and double-tap reset (Spoke + Inspector).

#### Interactive Viewer, Storage, Clipboard & Bubble Gating ([`IMG-02.7`](#req-img-02-7)..[`IMG-02.10`](#req-img-02-10))

*   **Preview Card Specs:** Chat bubbles display formatted specifications: dimensions, size (`%d×%d PNG • %d KB`), and generation duration (`⏱️ %.1fs`).
*   **Fullscreen Viewer:** Tapping the preview opens a dark-theme fullscreen dialog supporting pinch-to-zoom, pan, direct save to device gallery (`Pictures/BindX` via MediaStore), and clipboard copy.

##### Inspector Parameter Disclosure & Image Details Chevron ([`INSP-06`](SPEC_INSPECTOR.md#req-insp-06), [`INSP-06.1`](SPEC_INSPECTOR.md#req-insp-06-1))

*   **Applied Diffusion Settings Disclosure ([`INSP-06`](SPEC_INSPECTOR.md#req-insp-06)):** For `TEXT_TO_IMAGE` turns, the Conversation Inspector displays the applied (resolved) parameter bag: steps, CFG scale, seed, negative prompt, `inspectAllSteps`, and resolution (512×512), reflecting post-Hub governance values.
*   **Image Panel Details Chevron ([`INSP-06.1`](SPEC_INSPECTOR.md#req-insp-06-1)):** Generated image cards in Spoke Chat and Inspector expose a collapsible details chevron displaying applied diffusion parameters without cluttering primary chat bubbles.

### IMG-02.8 System Navigation Insets
###### req-img-02-8
[![](https://img.shields.io/badge/-Shipped-2ea44f)](../TRACE.md#req-img-02-8) ![](https://img.shields.io/badge/-Manual%20Test-e3b341)
**Tests:** [`TC-SPK-007`](../TESTING.md#5-spoke-ux--observability-test-cases-spk)
**Notes:** Applies navigationBarsPadding() so fullscreen dialog actions stay above navigation bars.
**Summary:** Image Preview Navigation Insets
Fullscreen preview dialog applies window insets (`navigationBarsPadding()`) ensuring that bottom Save and Copy action buttons remain fully visible and clickable above Android gesture bars and 3-button navigation bars.

### IMG-02.9 Clipboard Cross-App Sharing
###### req-img-02-9
[![](https://img.shields.io/badge/-Shipped-2ea44f)](../TRACE.md#req-img-02-9) ![](https://img.shields.io/badge/-Manual%20Test-e3b341)
**Tests:** [`TC-SPK-007`](../TESTING.md#5-spoke-ux--observability-test-cases-spk)
**Notes:** Clipboard image sharing supports cross-app paste using a FileProvider content URI, read grant, and image/png MIME type. 2026-10-21: a copied Spoke image pasted into another chat app. The Google search bar did not accept it. Pasting a clipboard image into the Spoke composer is [`IMG-02.12`](#req-img-02-12).
**Summary:** Clipboard Image Cross-App Paste Compatibility
*   **Sharing Contract:** Copying an image to the Android clipboard must supply a `FileProvider` content URI with `FLAG_GRANT_READ_URI_PERMISSION` and standard MIME type `image/png`.

### IMG-02.10 Image-Only Bubble Action Gating
###### req-img-02-10
[![](https://img.shields.io/badge/-Shipped-2ea44f)](../TRACE.md#req-img-02-10) ![](https://img.shields.io/badge/-Manual%20Test-e3b341)
**Tests:** [`TC-SPK-007`](../TESTING.md#5-spoke-ux--observability-test-cases-spk)
**Notes:** Hides Speak and Replay on image-only bubbles while preserving Copy and Retry.
**Summary:** Image-Only Bubble Speak/Replay Gating
Assistant turn action bars inspect message content: on image-only bubbles, **Speak** and **Replay** audio action buttons are hidden, while **Copy** and **Retry** buttons remain accessible.

### IMG-02.11 Follow-Up Turn CHUNK Accounting
###### req-img-02-11
[![](https://img.shields.io/badge/-Shipped-2ea44f)](../TRACE.md#req-img-02-11) ![](https://img.shields.io/badge/-Unverified-cf222e)
**Tests:** [`TC-SPK-007`](../TESTING.md#5-spoke-ux--observability-test-cases-spk)
**Notes:** Asserts completion tokens against written 0x01 CHUNK frames, preventing false 508 truncation.
**Summary:** One-shot follow-up after image gen (pipe CHUNK accounting)

#### Follow-Up Turn CHUNK Accounting ([`IMG-02.11`](#req-img-02-11))

Inbound token pipe drain asserts completion tokens against actual written `0x01` CHUNK frames (`PipedCallback.chunksWritten`). This eliminates false truncation error `508` on text turns following an image generation turn. RAM-aware residency unloads diffusion before `TEXT_LLM` only when free RAM cannot fit the subsequent load ([`ENG-07.2`](SPEC_ENG.md#req-eng-07-2)). Error `508` remains a genuine truncate indicator.

### IMG-02.12 Clipboard Image Paste Into Spoke
###### req-img-02-12
[![](https://img.shields.io/badge/-Future-6e7681)](../TRACE.md#req-img-02-12) ![](https://img.shields.io/badge/-Unverified-cf222e)
**Tests:** [`TC-SPK-007`](../TESTING.md#5-spoke-ux--observability-test-cases-spk)
**Notes:** 2026-10-21. Later. Outbound copy stays [`IMG-02.9`](#req-img-02-9). Not started.
**Summary:** Paste a clipboard image into the Spoke composer
*   **Clipboard image paste ([`IMG-02.12`](#req-img-02-12)):** When the clipboard's primary clip is an image, Paste in the Spoke composer adds that image as a composer attachment, the same way a gallery pick does, and the next send includes it. Text on the clipboard still inserts as text ([`SPOKE-01.9`](SPEC_SPOKE.md#req-spoke-01-9)). Copying an image out of Spoke stays [`IMG-02.9`](#req-img-02-9). A paste with no image leaves the attachments unchanged.

---

## Cross-Domain References

### Additive Memory Residency & Stage Unload Discipline ([`ENG-07.1`](SPEC_ENG.md#req-eng-07-1), [`ENG-07.2`](SPEC_ENG.md#req-eng-07-2))

*Moved to [`SPEC_ENG.md`](SPEC_ENG.md) §4: [`ENG-07.1`](SPEC_ENG.md#req-eng-07-1) (2.5 GB ceiling), [`ENG-07.2`](SPEC_ENG.md#req-eng-07-2) and [`TTS-03.2`](SPEC_TTS.md#req-tts-03-2) (headroom governor and pre-flight queries).*

---

## Document Citations & Cross-References

| Reference | Target Document | Description |
| :--- | :--- | :--- |
| <a id="cite-1" name="cite-1"></a>**`[1]`** | [`../../IN_PROGRESS.md`](../../IN_PROGRESS.md) | Active Sprint Status & Live Voice STT Architecture Pivot |
| <a id="cite-2" name="cite-2"></a>**`[2]`** | [`SPEC_MAIN.md`](SPEC_MAIN.md) | Master Architecture, System Topology & 4-Lane IPC Strategy |
| <a id="cite-3" name="cite-3"></a>**`[3]`** | [`SPEC_SEC.md`](SPEC_SEC.md) | Zero-Internet Daemon Boundary & Security Isolation |
| <a id="cite-4" name="cite-4"></a>**`[4]`** | [`../TESTING.md`](../TESTING.md) | Automated Test Matrix & Verification Strategy |
| <a id="cite-5" name="cite-5"></a>**`[5]`** | [`../SPRINTS.md`](../SPRINTS.md) | Master Sprint Index & Epic Backlogs |
| <a id="cite-6" name="cite-6"></a>**`[6]`** | [`../DEVICE_DEPLOY.md`](../DEVICE_DEPLOY.md) | Physical Hardware Deployment, 16KB ELF Alignment & Keystore Signing |
| <a id="cite-7" name="cite-7"></a>**`[7]`** | [`../MODEL_GUIDE.md`](../MODEL_GUIDE.md) | Mobile Model Starter Suite Acquisition & Sidecar Metadata |
| <a id="cite-8" name="cite-8"></a>**`[8]`** | [`SPEC_ENG.md#req-eng-07`](SPEC_ENG.md#req-eng-07) | Additive Memory Residency & Streaming TTS Budget |
| <a id="cite-9" name="cite-9"></a>**`[9]`** | [`../DEVICE_DEPLOY.md#5-github-releases--distribution-workflows`](../DEVICE_DEPLOY.md#5-github-releases--distribution-workflows) | GitHub Releases Workflows & Release Distribution |
| <a id="cite-10" name="cite-10"></a>**`[10]`** | [`../ROADMAP.md`](../ROADMAP.md) | Engineering Backlog & Phased Milestone History |
