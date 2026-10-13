# Specification: On-Device Vision Understanding & Multimodal Projectors (`VIS`)

## Architectural Mission & Vision Projector Topology

The BindX Vision pipeline ingests camera captures, gallery photos, and document images directly on-device, enabling multimodal reasoning across local language models without transmitting raw frames over external networks[cite: [2](#cite-2), [3](#cite-3)].

Multimodal vision understanding operates within `:inference_worker` ([`ENG-15.7`](SPEC_ENG.md#req-eng-15-7)), isolating compute-heavy tensor operations, image decoding, and projection matrices from `:bindx-service` (the daemon process) and client sandboxes. High-resolution camera or gallery captures are scaled on the client to the active model visual budget (Gemma soft-token budgets or other tower patch ceilings), passed across Binder via read-only `android.os.SharedMemory` (Lane 3), and ingested directly into native vision towers (`libmtmd` or LiteRT-LM OpenCL) without intermediate Java heap allocations.

```mermaid
flowchart TD
    subgraph ClientCapture["Client Capture & Scaling (:apps:spoke-chat / SDK)"]
        direction TB
        Input["Camera Capture / Gallery Attachment (SAF)"]
        DraftChip["Composer Draft Thumbnail Preview Chip (VIS-05 / VIS-07.2)"]
        EXIF["EXIF Orientation Normalization (ExifInterface.TAG_ORIENTATION)"]
        Downscale["Dynamic Downsampler (model visual budget; Gemma soft tokens VIS-07.1.1)"]
        
        Input --> DraftChip
        Input --> EXIF --> Downscale
    end

    subgraph Transport["IPC Transport (Lane 3 - IPC-03 / VIS-02)"]
        Ashmem["android.os.SharedMemory (PROT_READ)<br/>• BXF1: Single Frame (20B header + packed RGBA)<br/>• BXF2: Multi-Frame Batch (<=10 frames, <=42 MB dynamic ashmem)<br/>• BXF3 / PFD: Compressed JPEG/WebP (~1.5-2 MB/frame)"]
    end

    subgraph Daemon["BindX Daemon (:bindx-service)"]
        Auth["UID / Calling App Auth (SEC-02)"]
        AuditCache["Attachment Retention Cache (attachment_cache/req_*.jpg)"]
        Forward["Forward SharedMemory Descriptor (ENG-15.2)"]
        
        Auth --> AuditCache
        Auth --> Forward
    end

    subgraph Worker["Inference Worker Process (:inference_worker)"]
        direction TB
        MemCheck["GPU Memory Affordance Calibration (ENG-02.1.4 / VIS-07.12.1)"]
        
        subgraph NativeEngines["Multimodal Vision Engines (VIS-01)"]
            LiteRT["LiteRT-LM Engine (ENG-02.1)<br/>• Adreno 830 OpenCL GPU Acceleration<br/>• JPEG Content.ImageBytes Ingestion"]
            Mtmd["libmtmd / llama.cpp Runtime (VIS-06.2, VIS-06.3)<br/>• Paired mmproj*.gguf Tower (mtmd_init_from_file)<br/>• Direct RGBA Tensor Ingestion (mtmd_tokenize)"]
        end
        
        PatchAccounting["Visual Patch Token Accounting (VIS-06.4)"]
        KVCache["Session Image Prefill & KV-Cache (VIS-04 / VIS-07.13)"]
    end

    subgraph SpokeRouting["Spoke Conversational Routing (VIS-03 / VIS-07.12)"]
        Linked["Linked Multimodal Path<br/>Frames direct to center model; visual reasoning in <think> tags"]
        Decoupled["Decoupled Tool Delegation (Two-Pass)<br/>Vision model describes scene -> Injects description to text LLM"]
    end

    Downscale -->|"Direct SharedMemory Allocation"| Ashmem
    Ashmem --> Forward
    Forward -->|"mapReadOnly() direct ByteBuffer"| Worker
    Worker --> NativeEngines
    NativeEngines --> PatchAccounting --> KVCache
    KVCache --> SpokeRouting
```

## VIS-01 Multimodal Vision Projector Runtimes
###### req-vis-01
[![](https://img.shields.io/badge/-Shipped-2ea44f)](../TRACE.md#req-vis-01) ![](https://img.shields.io/badge/-Manual%20Test-e3b341)
**Tests:** [`TC-ENG-012`](../TESTING.md#3-native-engine--hardware-alignment-test-cases-eng)
**Notes:** Status from evidence: projector runtimes shipped and verified on device via `VIS-06` (libmtmd) and `ENG-02.1` (LiteRT).
The BindX platform natively supports omnimodal vision-language models executing fully offline via either `llama.cpp`'s `libmtmd` runtime or Google's `LiteRT-LM` OpenCL GPU runtime:

### VIS-01.1 Google LiteRT-LM Multimodal Vision Execution
###### req-vis-01-1
[![](https://img.shields.io/badge/-Shipped-2ea44f)](../TRACE.md#req-vis-01-1) ![](https://img.shields.io/badge/-Manual%20Test-e3b341)
**Tests:** [`TC-ENG-012`](../TESTING.md#3-native-engine--hardware-alignment-test-cases-eng)
**Notes:** Status from evidence: LiteRT-LM vision runs on device in `:engine-litert` (`ENG-02.1`, 42.9 tok/s).
*   **LiteRT Engine Isolation:** Google LiteRT-LM runtime is isolated in `:engine-litert`, preventing experimental Kotlin metadata leakage into the host application.
*   **Direct OpenCL GPU Acceleration:** Directly links against device OpenCL (`libOpenCL.so`), achieving **42.9 tok/s** on Qualcomm Adreno 830 GPU with `gemma-4-E2B-it.litertlm`.
*   **Image Ingestion Pipeline:** An inference request carrying a Lane 3 SharedMemory frame JPEG-encodes the frame and delivers it as `Content.ImageBytes` alongside the text prompt.
*   **Paired Vision Backend:** The engine instance is initialized with `visionBackend` explicitly set to the identical hardware acceleration backend as the text model (`GPU` / OpenCL), ensuring the internal vision encoder inside the `.litertlm` artifact is fully initialized.
*   **Thinking Block Discipline:** Reasoning calls ask for thinking; the thought channel is rendered cleanly inside `<think>` tags, and an empty thought channel adds no tags. If thinking cannot be enabled, the conversation opens without it.
*   **Device Verification:** Verified on Snapdragon 8 Elite / Adreno 830 GPU with `gemma-4-E2B-it.litertlm` answering visual text prompts with attached Lane 3 frames (`TEST_LITERT_IMAGE_BYTES`).

---

## VIS-02 Lane 3: SharedMemory Frame Transport & Wire Layouts
###### req-vis-02
[![](https://img.shields.io/badge/-Shipped-2ea44f)](../TRACE.md#req-vis-02) ![](https://img.shields.io/badge/-Manual%20Test-e3b341)
**Tests:** [`TC-ENG-012`](../TESTING.md#3-native-engine--hardware-alignment-test-cases-eng)
**Notes:** Status from evidence: Lane 3 SharedMemory frames shipped (`IPC-03`, `VIS-06.3`).
Lane 3 bypasses Android's 1 MB Binder transaction ceiling by passing image descriptors via POSIX shared memory, enabling high-resolution bitmap streaming to `:inference_worker` with zero heap duplication:

### SharedMemory Zero-Copy Abstraction

*Specified in [`SPEC_IPC.md`](SPEC_IPC.md#req-ipc-03-1) §4.1 ([`IPC-03.1`](SPEC_IPC.md#req-ipc-03-1)).*

### Omnimodal Frame Ingestion in InferenceRequest

*Specified in [`SPEC_IPC.md`](SPEC_IPC.md#req-ipc-03-2) §4.2 ([`IPC-03.2`](SPEC_IPC.md#req-ipc-03-2)).*

### Frame Binary Wire Layout (`BXF1` / `BXF2` / `BXF3`)

*Requirements: [`IPC-03.1`](SPEC_IPC.md#req-ipc-03-1) and [`IPC-03.3`](SPEC_IPC.md#req-ipc-03-3) ([`SPEC_IPC.md`](SPEC_IPC.md#req-ipc-03-3) §4.3). The wire layout detail stays here.*

Frames are serialized into shared memory using a 20-byte binary header followed by tightly packed raw `RGBA_8888` pixel bytes:

#### Single Frame Header Layout (`BXF1`)

```
 0                   1                   2                   3
 0 1 2 3 4 5 6 7 8 9 0 1 2 3 4 5 6 7 8 9 0 1 2 3 4 5 6 7 8 9 0 1
+-+-+-+-+-+-+-+-+-+-+-+-+-+-+-+-+-+-+-+-+-+-+-+-+-+-+-+-+-+-+-+-+
|                      Magic: "BXF1" (0x42584631)               |
+-+-+-+-+-+-+-+-+-+-+-+-+-+-+-+-+-+-+-+-+-+-+-+-+-+-+-+-+-+-+-+-+
|                       Width in Pixels (4B BE)                 |
+-+-+-+-+-+-+-+-+-+-+-+-+-+-+-+-+-+-+-+-+-+-+-+-+-+-+-+-+-+-+-+-+
|                      Height in Pixels (4B BE)                 |
+-+-+-+-+-+-+-+-+-+-+-+-+-+-+-+-+-+-+-+-+-+-+-+-+-+-+-+-+-+-+-+-+
|                       Row Stride Bytes (4B BE)                |
+-+-+-+-+-+-+-+-+-+-+-+-+-+-+-+-+-+-+-+-+-+-+-+-+-+-+-+-+-+-+-+-+
|                     Pixel Format (4B BE: 1=RGBA)              |
+-+-+-+-+-+-+-+-+-+-+-+-+-+-+-+-+-+-+-+-+-+-+-+-+-+-+-+-+-+-+-+-+
|                      Raw RGBA Pixel Data ...                  |
+-+-+-+-+-+-+-+-+-+-+-+-+-+-+-+-+-+-+-+-+-+-+-+-+-+-+-+-+-+-+-+-+
```

#### Ordered Multi-Frame Batch Layout (`BXF2`)

*   **Magic Header:** `0x42584632` (`BXF2`, 4-byte big-endian), followed by `[4B Frame Count]`, followed by sequential, contiguous `BXF1` frame payloads.
*   **Dynamic Buffer Sizing & Model Visual Budget ([`VIS-07.1`](#req-vis-07-1), [`VIS-07.1.1`](#req-vis-07-1-1)):** To eliminate unified memory bus saturation and excessive mobile RAM consumption, the Spoke client downsamples image attachments to match the **active model's visual budget** prior to buffer allocation, preserving aspect ratio. **Override & Supersede (Lev 2026-10-06):** the previous universal fixed 1024px long-edge ceiling does **not** apply to Gemma 4; see soft-token budgets below. Other vision towers may retain their native patch ceilings. The `SharedMemory` region is allocated dynamically for the exact aggregate frame size (batch cap $\le 42\text{ MB}$ for 10 frames), replacing static 331.7 MB fixed allocations.

---

## VIS-03 Modality Pipeline Routing: Linked vs. Decoupled Tool Delegation
###### req-vis-03
[![](https://img.shields.io/badge/-In%20Progress-dbab09)](../TRACE.md#req-vis-03) ![](https://img.shields.io/badge/-Unverified-cf222e)
**Tests:** [`TC-SPK-007`](../TESTING.md#5-spoke-ux--observability-test-cases-spk)
**Notes:** Status from evidence: tracks `VIS-07.12` (In Progress).
BindX provides dual routing architectures for processing visual information:

```mermaid
flowchart TD
    subgraph VisionRouting["Vision Execution Routing"]
        VisionSlot["Vision Slot Selection"]
        Linked["Linked Multimodal Path (Center Model has native vision)<br/>• LocalModelEntity.pairedProjectorUriString != null<br/>• Frames delivered directly to center model<br/>• Model reasons and describes visual evidence in &lt;think&gt; tags"]
        Decoupled["Decoupled Tool Delegation Path (Center Model is text-only)<br/>• Two-Pass Request Orchestration<br/>• Pass 1: Vision model describes image<br/>• Pass 2: Vision description injected into text LLM prompt"]
        
        VisionSlot -->|Native mmproj / .litertlm| Linked
        VisionSlot -->|Standalone Vision Model| Decoupled
    end
```

---

## VIS-04 Session Image Memory & KV-Cache Prefill
###### req-vis-04
[![](https://img.shields.io/badge/-Future-6e7681)](../TRACE.md#req-vis-04) ![](https://img.shields.io/badge/-Unverified-cf222e)
**Tests:** [`TC-SPK-007`](../TESTING.md#5-spoke-ux--observability-test-cases-spk)
**Notes:** Status from evidence: tracks `VIS-07.13` (Future).
When an image is attached to a turn, its visual tokens are prefilled into the session's active KV cache so the image stays in session memory.

#### In-Memory KV-Cache Retention & Image Prefill

*   **Visual KV-Cache Prefill:** When an image is attached to a conversation turn, its visual tokens are prefilled into the session's active KV cache in `:inference_worker` ([`ENG-15.6`](SPEC_ENG.md#req-eng-15-6)).
*   **Subsequent Follow-Up Turns:** Subsequent user turns in the same conversation session transmit text prompts only, reusing the prefilled visual KV-cache tokens without re-encoding or re-transmitting the image across Lane 3 SharedMemory as long as the cache remains valid.

#### Silent Read Turn Routing

*   **Document and Image Ingestion:** A "silent read" turn (ingesting an image or document without generating an immediate prose reply) uses the active `sessionId`, prefilling the cache without clearing or resetting existing conversational context.
*   **Retention Lifecycle:** Session image artifacts follow platform retention governance ([`INSP-02.2`](SPEC_INSPECTOR.md#req-insp-02-2), 14-day retention).

---

## VIS-05 Client Media Ingestion, Previews & Storage Invariants
###### req-vis-05
[![](https://img.shields.io/badge/-Shipped-2ea44f)](../TRACE.md#req-vis-05) ![](https://img.shields.io/badge/-Manual%20Test-e3b341)
**Tests:** [`TC-SPK-007`](../TESTING.md#5-spoke-ux--observability-test-cases-spk)
**Notes:** Status from evidence: client capture, previews and storage shipped (`VIS-07.1`, `VIS-07.2`).
Clients capture and attach images from the camera and document pickers, show previews and thumbnails, and send them within model-specific visual budgets ([`VIS-07.1`](#req-vis-07-1), [`VIS-07.2`](#req-vis-07-2)).

---

## VIS-06 Multimodal Vision Projector Runtimes
###### req-vis-06
[![](https://img.shields.io/badge/-Shipped-2ea44f)](../TRACE.md#req-vis-06) ![](https://img.shields.io/badge/-Manual%20Test-e3b341)
**Tests:** [`TC-ENG-012`](../TESTING.md#3-native-engine--hardware-alignment-test-cases-eng)
**Notes:** Paired `mmproj` load and image QA verified on device with Gemma 4 E2B + Q8_0 mmproj (105s CPU vision tower) and LiteRT GPU (fast).[cite: [10](../TRACE.md#cite-10)]
**Cites:** [cite: [10](../TRACE.md#cite-10)]
Vision-language models run through paired projector (`mmproj`) loading, the native `libmtmd` engine, projector frame integration and visual patch token accounting.
**Summary:** Multimodal Vision Projectors & Omnimodal

### VIS-06.1 Native Omnimodal Execution & `libmtmd` Engine
###### req-vis-06-1
[![](https://img.shields.io/badge/-Shipped-2ea44f)](../TRACE.md#req-vis-06-1) ![](https://img.shields.io/badge/-Manual%20Test-e3b341)
**Tests:** [`TC-ENG-012`](../TESTING.md#3-native-engine--hardware-alignment-test-cases-eng)
**Notes:** Sibling `mmproj` paired and evaluated. Verified on device with Gemma 4 E2B.
**Summary:** Multimodal Vision Projector Integration (`mmproj`)

### VIS-06.2 Paired Projector Model Loading Contract
###### req-vis-06-2
[![](https://img.shields.io/badge/-Shipped-2ea44f)](../TRACE.md#req-vis-06-2) ![](https://img.shields.io/badge/-Manual%20Test-e3b341)
**Tests:** [`TC-ENG-012`](../TESTING.md#3-native-engine--hardware-alignment-test-cases-eng)
**Notes:** `mtmd_init_from_file` loads projector after text GGUF. Verified on device (`MMPROJ_LOADED vision=1 audio=1`).
**Summary:** libmtmd Load of the Paired mmproj GGUF

### VIS-06.3 Multimodal Projector Integration
###### req-vis-06-3
[![](https://img.shields.io/badge/-Shipped-2ea44f)](../TRACE.md#req-vis-06-3) ![](https://img.shields.io/badge/-Manual%20Test-e3b341)
**Tests:** [`TC-ENG-012`](../TESTING.md#3-native-engine--hardware-alignment-test-cases-eng)
**Notes:** Direct RGBA buffer packed and evaluated by `libmtmd`. Verified on device for one frame. A list of frames is `IPC-03.3`.
**Summary:** SharedMemory Direct Image Tensor Frame Ingestion
*   **Multimodal Projector Integration ([`VIS-06.1`](#req-vis-06-1)):** Ingests camera captures and document images using sibling multimodal projection models (`mmproj-gemma-4-E2B-it-BF16.gguf`, SmolVLM, Moondream) to evaluate visual tokens alongside prompt text.
*   **Paired Projector Model Loading Contract ([`VIS-06.2`](#req-vis-06-2)):**
    *   The model catalog entry (`LocalModelEntity`) retains the primary text GGUF as the main model row.
    *   The companion vision tower is resolved via `LocalModelEntity.pairedProjectorUriString` (pointing to the sibling `mmproj*.gguf`).
    *   After the primary text model is memory-resident, `libbindx_llama` invokes `mtmd_init_from_file` targeting the projector file.
    *   **Fail-Fast Load Guard:** A text GGUF without a paired projector does not initialize `libmtmd`. If a paired projector fails initialization, the load sequence immediately fails and unloads the text model, preventing invalid partially initialized states. Verified on physical hardware (`MMPROJ_LOADED vision=1 audio=1`).
*   **SharedMemory Direct Tensor Ingestion ([`VIS-06.3`](#req-vis-06-3)):**
    *   When an `InferenceRequest` arrives carrying a Lane 3 SharedMemory frame descriptor (`frameMemory`), the worker maps the memory read-only (`mapReadOnly()`), returning a direct native `ByteBuffer`.
    *   The direct buffer's raw RGBA bytes are converted/packed into RGB and evaluated directly using `mtmd_tokenize` and `mtmd_helper_eval_chunks`.
    *   **Strict Image Enforcement:** An inference request with an image frame dispatched to a model without an initialized resident projector fails fast with an explicit error instead of silently dropping the visual input.
    *   **Verified Performance:** On-device physical proof verified on Samsung Galaxy S25 Ultra (Snapdragon 8 Elite) with Gemma 4 E2B + Q8_0 mmproj (105s CPU vision tower execution).

### VIS-06.4 Multimodal Visual Patch Token Accounting
###### req-vis-06-4
[![](https://img.shields.io/badge/-Future-6e7681)](../TRACE.md#req-vis-06-4) ![](https://img.shields.io/badge/-Unverified-cf222e)
**Tests:** [`TC-ENG-012`](../TESTING.md#3-native-engine--hardware-alignment-test-cases-eng)
**Notes:** Calculates and records visual patch tokens in promptTokens and Room audit logs.
**Summary:** Multimodal Visual Patch Token Accounting in `promptTokens`
*   **Patch Grid Token Calculation:** When an inference request carries Lane 3 image frames processed through `libmtmd` or a native LiteRT vision encoder, the native worker and pipeline must dynamically calculate and include visual patch tokens (e.g. 256, 576, or model-specific patch grid count) in `WorkerTurnEnd.promptTokens` and the Room audit record `InferenceAuditLog.promptTokens`.
*   **Metering Integrity:** Fixes the audit metering defect where image tokens are omitted from prompt token counts, ensuring accurate latency-per-token and context window headroom metrics.

---

## VIS-07 Spoke Vision UX
###### req-vis-07
[![](https://img.shields.io/badge/-In%20Progress-dbab09)](../TRACE.md#req-vis-07) ![](https://img.shields.io/badge/-Unverified-cf222e)
**Tests:** [`TC-SPK-007`](../TESTING.md#5-spoke-ux--observability-test-cases-spk)
**Notes:** Parent for the vision UX children moved from `SPOKE-07`. State derived from children (Shipped, In Progress and Future; mixed verification).
Parent for the Spoke vision UX requirements moved from [`SPOKE-07`](SPEC_SPOKE.md#req-spoke-07): camera and document pickers and visual budgets ([`VIS-07.1`](#req-vis-07-1), [`VIS-07.1.1`](#req-vis-07-1-1), [`VIS-07.1.2`](#req-vis-07-1-2), §6.1), attached photo thumbnails ([`VIS-07.2`](#req-vis-07-2), §6.2), vision tool delegation ([`VIS-07.12`](#req-vis-07-12), §4) with GPU affordance ([`VIS-07.12.1`](#req-vis-07-12-1), §2.3), and remembered pictures ([`VIS-07.13`](#req-vis-07-13), §5).

### VIS-07.1 Client Media Ingestion, Previews & Storage Invariants
###### req-vis-07-1
[![](https://img.shields.io/badge/-Shipped-2ea44f)](../TRACE.md#req-vis-07-1) ![](https://img.shields.io/badge/-Manual%20Test-e3b341)
**Tests:** [`TC-SPK-007`](../TESTING.md#5-spoke-ux--observability-test-cases-spk)
**Notes:** HUD capture/SAF hooks shipped. Override 2026-10-06: universal 1024px long-edge superseded by model-specific visual budgets (`VIS-07.1.1` Gemma soft tokens).
**Summary:** Camera & Document Pickers from Live Voice HUD

#### VIS-07.1.1 Gemma Soft-Token Visual Budgets
###### req-vis-07-1-1
[![](https://img.shields.io/badge/-Future-6e7681)](../TRACE.md#req-vis-07-1-1) ![](https://img.shields.io/badge/-Unverified-cf222e)
**Tests:** [`TC-SPK-007`](../TESTING.md#5-spoke-ux--observability-test-cases-spk)
**Notes:** Override & Supersede (Lev 2026-10-06): Gemma 4 uses soft-token budgets (70/140/280 default/560/1120), not fixed 1024px square. Patches 16x16 + 3x3 pool = 48x48 per soft token; H/W divisible by 48; aspect preserved. Max ~2.6M px. Larger images auto-downscale into chosen budget.
**Summary:** Gemma Soft-Token Visual Budgets (Configurable)
*   **Gemma Soft-Token Visual Budgets ([`VIS-07.1.1`](#req-vis-07-1-1)):** Gemma 4 uses configurable **soft visual tokens**, not a fixed square. Patch geometry: $16 \times 16$ patches with $3 \times 3$ pooling yields $48 \times 48$ pixels per soft token. Height and width of the ingested frame must be divisible by 48; aspect ratio is preserved. Soft-token budgets and approximate square-equivalent sizes:
    *   **70** soft tokens (~$400 \times 400$)
    *   **140** soft tokens (~$570 \times 570$)
    *   **280** soft tokens (default, ~$800 \times 800$)
    *   **560** soft tokens (~$1140 \times 1140$)
    *   **1120** soft tokens (max, ~$1600 \times 1600$ or ~$1920 \times 1344$, about 2.6M pixels)
    Absolute single-frame ceiling at the max budget is approximately **2.6M pixels**, not 1024px. Larger source images auto-downscale into the chosen budget; fine text (e.g. small OCR) can be lost at aggressive budgets.

#### VIS-07.1.2 Hierarchical Tiling / Crop-Zoom for High-Res OCR
###### req-vis-07-1-2
[![](https://img.shields.io/badge/-Future-6e7681)](../TRACE.md#req-vis-07-1-2) ![](https://img.shields.io/badge/-Unverified-cf222e)
**Tests:** [`TC-SPK-007`](../TESTING.md#5-spoke-ux--observability-test-cases-spk)
**Notes:** Future (Lev Gemini notes 2026-10-06): hierarchical tiling, crop-zoom, or OCR/vision-model handoff so 24MP fine text is not lost. Prefer decision engine and/or tool-call (tile, smart zoom, single-pass, or alternate OCR model); avoid heuristics unless content is very structured.
*   **Hierarchical Tiling / Crop-Zoom for High-Res OCR ([`VIS-07.1.2`](#req-vis-07-1-2)):** Future follow-on (Lev Gemini notes): hierarchical tiling, crop-zoom, or routing to a specialized OCR / vision model so 24MP captures retain fine detail that would otherwise be destroyed when downscaled into a soft-token budget. Prefer a later decision engine and/or tool-call capability to choose among tile, smart zoom, single-pass budget, or alternate vision/OCR model. Avoid heuristics in general unless the content is very structured.
*   **Compressed Byte Stream Transport (`BXF3` / Direct Descriptors):** For high-resolution or multi-frame inputs, Lane 3 supports passing compressed image bytes (JPEG/WebP) via a read-only POSIX pipe, compressed ashmem (`BXF3`), or `ParcelFileDescriptor`. Compressed transport reduces payload sizes to ~1.5–2 MB per frame (slashing memory bandwidth by $>90\%$), allowing the native worker vision pipeline (`libmtmd`, `stb_image`) to decode directly into model tensor dimensions ($224 \times 224$ / $384 \times 384$) without intermediate high-resolution heap bitmap allocations.
*   **Multi-Turn Overflow ([`ENG-15.6`](SPEC_ENG.md#req-eng-15-6)):** Frames exceeding the 10-frame batch capacity are queued and dispatched in order across subsequent multi-turn requests of the same conversation.

#### Multimodal Voice HUD & Attachment Hooks ([`VIS-07.1`](#req-vis-07-1))

*   **Live Voice HUD Ingestion:** Camera capture or Storage Access Framework (SAF) attachments (`ACTION_OPEN_DOCUMENT`) initiated during a live voice overlay preserve conversational state.
*   **Client Downsampling to Model Visual Budget:** Attached images are scaled client-side to the active vision model's visual budget ([`VIS-07.1.1`](#req-vis-07-1-1) soft tokens for Gemma 4; native patch ceilings for other towers) before serialization into dynamically sized Lane 3 `SharedMemory` ($\le 42\text{ MB}$ for 10 frames) or passed as compressed JPEG/WebP streams via `ParcelFileDescriptor` (~1.5–2 MB per frame).
*   **Attachment Cap:** In-tree turns cap at 10 attachments, avoiding static 331 MB buffer allocations. Verified on device with Gemma 4 GGUF/mmproj and LiteRT.

### VIS-07.2 Attached Photo Thumbnails & Composer Draft Chip
###### req-vis-07-2
[![](https://img.shields.io/badge/-Shipped-2ea44f)](../TRACE.md#req-vis-07-2) ![](https://img.shields.io/badge/-Manual%20Test-e3b341)
**Tests:** [`TC-SPK-007`](../TESTING.md#5-spoke-ux--observability-test-cases-spk)
**Notes:** Inline thumbnail previews in message bubbles persisted in attachments storage. Phone verified persistence & branching (Lev 2026-10-04); defects remediated (Sprint 8 Task 17): EXIF orientation rotation, display name fallback/cleanup, and pre-send draft thumbnail chip; awaiting phone re-verification.
**Summary:** Attached Photo Thumbnails in Spoke Chat

#### Attached Photo Thumbnails & Composer Draft Chip ([`VIS-07.2`](#req-vis-07-2))

*   **Pre-Send Draft Attachment Preview:** When selecting an image from the camera or gallery, a draft thumbnail preview chip renders immediately in the composer input dock before pressing Send, confirming selection visually without toasts.
*   **Message Bubble Inline Thumbnails:** Inline thumbnail previews render in chat message bubbles while cached in app-private storage (`attachments/`). If pruned or evicted, falls back to a compact chip displaying filename and MIME type.
*   **EXIF Orientation Correction:** Bitmap decoders inspect `ExifInterface.TAG_ORIENTATION` and apply corrective rotation matrices, ensuring vertical camera photos do not render sideways.
*   **Original Filename Display:** Media cards extract and surface the original display name (`OpenableColumns.DISPLAY_NAME`) instead of leaking internal UUID-prepended cache filenames (`<uuid>_name.jpg`).

#### App-Private Persistent Storage & Daemon Cache ([`VIS-07.2`](#req-vis-07-2), [`INSP-02.2`](SPEC_INSPECTOR.md#req-insp-02-2))

*   **App-Private Storage Sandbox:** Picked image streams are copied immediately from transient `content://` URIs upon selection into Spoke Chat's app-private storage (`attachments/`) with persistent `file://` URIs, ensuring reliable rendering across session reloads and process recreation.
*   **Daemon Request Attachment Cache ([`INSP-02.2`](SPEC_INSPECTOR.md#req-insp-02-2)):** When an inference turn conveys attached media via Lane 3 SharedMemory (`request.frameMemory`), BindX Runtime (`:bindx-service`) persists an independent copy of the frame to its local cache (`attachment_cache/req_<requestId>.jpg`) under its own 14-day retention governance (`audit_retention_days`). Decouples Inspector media rendering from Spoke Chat's app-private storage sandbox. Pruning affects only attachments, leaving `litert_cache/`, `tts_audio/`, and `stt_audio/` intact. The Inspector provides preview links and inline thumbnails ([`INSP-02.2.1`](SPEC_INSPECTOR.md#req-insp-02-2-1)).

### VIS-07.12 Modality Pipeline Routing: Linked vs. Decoupled Tool Delegation
###### req-vis-07-12
[![](https://img.shields.io/badge/-In%20Progress-dbab09)](../TRACE.md#req-vis-07-12) ![](https://img.shields.io/badge/-Unverified-cf222e)
**Tests:** [`TC-SPK-007`](../TESTING.md#5-spoke-ux--observability-test-cases-spk)
**Notes:** Pipeline panel: linked multimodal evaluation vs. decoupled two-pass vision tool delegation.
**Summary:** Text Engine Pipeline & Vision Tool Delegation

#### VIS-07.12.1 GPU Memory Affordance Calibration & Timeout Resilience
###### req-vis-07-12-1
[![](https://img.shields.io/badge/-Shipped-2ea44f)](../TRACE.md#req-vis-07-12-1) ![](https://img.shields.io/badge/-CI%20Suite-2ea44f)
**Tests:** [`TC-SPK-007`](../TESTING.md#5-spoke-ux--observability-test-cases-spk)
**Notes:** 120s ceiling and 35s token inactivity watchdog in InferenceCoordinator.runDescribe. A live worker outruns the 120s ceiling (`SPOKE-01.8`).
**Summary:** Vision GPU Affordance & Timeout Resilience
*   **Two-Pass Execution Timeout Resilience ([`VIS-07.12.1`](#req-vis-07-12-1)):** In two-pass decoupled tool delegation (where an attached photo is first described by a vision model and then answered by a text model), execution timeouts are scaled to 120s with a 35s token inactivity watchdog (`timeoutAfterIdle`) in `InferenceCoordinator.runDescribe`, preventing false 30s timeout cancellations during heavy multimodal turns. Override (Lev 2026-10-08, [`SPOKE-01.8`](SPEC_SPOKE.md#req-spoke-01-8)): a live worker that is loading, thinking, or replying outruns the 120s ceiling. The 35s window remains the hang check, and a fresh heartbeat, token, partial, or thinking update resets it.
*GPU memory margin calibration ([`ENG-02.1.4`](SPEC_ENG.md#req-eng-02-1-4)) is specified in [`SPEC_ENG.md`](SPEC_ENG.md#req-eng-02-1-4).*

#### Linked Multimodal Reasoning ([`VIS-07.12`](#req-vis-07-12))

*   **Native Vision Capability:** Used when the primary center model possesses native visual comprehension (e.g. Gemma 4 E2B `.litertlm` with OpenCL vision backend, or GGUF with `LocalModelEntity.pairedProjectorUriString`).
*   **Direct Frame Evaluation:** Image frames are passed directly to the center model. System instructions direct the model to describe visual evidence within `<think>` tags and answer in output prose.
*   **Integrated UI Presentation:** When linked, the satellite vision card in the Pipeline Panel is hidden, and the center model card displays an integrated line (`"Included modality"` or `"Included modality • NK ctx"`).

#### Decoupled Two-Pass Tool Delegation ([`VIS-07.12`](#req-vis-07-12))

*   **Two-Pass Architecture:** When the active center model is text-only (e.g., Llama 3 8B, Qwen 2.5), an attached image is orchestrated as a two-pass tool delegation:
    1.  **Pass 1 (Vision Extraction):** The attached frame routes first to a standalone vision model (e.g., SmolVLM, Moondream) with instructions to generate a concise, structured textual description of the scene.
    2.  **Pass 2 (Text Reasoning):** The resulting visual description is injected as contextual grounding into the text model's prompt without transferring raw image bytes to the text model.
*   **Conversational UI Presentation:** The assistant message bubble heading renders `Name · Vision` to indicate multi-model collaboration. Spoke displays a single notification naming both models (noting if the vision model file is larger than the text model file).
*   **Top Bar & Parking Strip Integration ([`ENG-02.8`](SPEC_ENG.md#req-eng-02-8)):** During decoupled tool execution, the Spoke top bar label stays locked to the primary text engine name. The fixed-size status parking strip icon dynamically reflects `VISION` while the describe pass is in flight.

#### Multimodal Link UI Prompts in Pipeline Panel ([`VIS-07.12`](#req-vis-07-12))

*   **Link Suggestion Prompt:** In the Spoke Pipeline Panel, an unlinked vision slot card displays an italic amber prompt: *"Use multimodal link?"*.
*   **Picker Interaction:** Tapping that card or selecting "Decouple" opens the slot picker. Selecting the center model links it; choosing another model unlinks it.

#### Pipeline Panel Layout ([`VIS-07.12`](#req-vis-07-12))

```mermaid
flowchart TD
    subgraph PipelinePanel["Full-Screen Pipeline Panel"]
        SpeechIn["Speech-In Slot (Streaming STT / Batch STT / Platform)"]
        VisionSlot["Vision Slot (Integrated Multimodal vs. Decoupled Tool)"]
        TextCenter["Center Slot: Primary Text Engine"]
        SpeechOut["Speech-Out Slot (Piper TTS / Platform TTS)"]
        ImageGen["Image Gen Slot (Dedicated QNN / SD Engine)"]

        SpeechIn --> TextCenter
        VisionSlot --> TextCenter
        TextCenter --> SpeechOut
        TextCenter --> ImageGen
    end

    subgraph VisionExecution["Vision Execution Routing"]
        Linked["Linked Multimodal (e.g., Gemma 4 + mmproj)<br/>Frames sent directly; describe in think tags"]
        Decoupled["Decoupled Tool Delegation<br/>Vision model describes photo -> Text model answers from text"]
    end

    VisionSlot --> Linked
    VisionSlot --> Decoupled
```

*   **Pipeline Panel Layout ([`VIS-07.12`](#req-vis-07-12)):**
    *   **Top Section:** Speech-In and Vision slots.
    *   **Center Section:** Selected primary Text LLM engine.
    *   **Bottom Section:** Speech-Out and Image Generation slots.
    *   **Card Styling:** Shared model cards with gray `#242424` fill and 1 dp outline; only the active slot retains a modality-colored outline (`#333333` for others). Native row detail is `"Included modality"` or `"Included modality • NK ctx"` in slot color.
    *   **Multimodal Link Prompts:** Unlinked vision or speech-in card shows italic amber *"Use multimodal link?"* before tier. Tapping that card or Decouple opens that slot's picker. Picking center model links it; picking another model unlinks. Linked satellite is hidden, and center card shows integrated line with no image count or audio duration.
    *   **Thinking Block Styling:** Markdown renders inside think blocks; blank lines stay inside open blocks. Image attachment does not toast; composer chip serves as confirmation. Document attachment toasts file size.

### VIS-07.13 Session Image Memory & KV-Cache Prefill
###### req-vis-07-13
[![](https://img.shields.io/badge/-Future-6e7681)](../TRACE.md#req-vis-07-13) ![](https://img.shields.io/badge/-Unverified-cf222e)
**Tests:** [`TC-SPK-007`](../TESTING.md#5-spoke-ux--observability-test-cases-spk)
**Notes:** Prefills images into session KV cache; follow-ups send text only while cache is valid.
**Summary:** Remembered Pictures in Conversation Sessions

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
