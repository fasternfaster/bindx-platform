# Specification: On-Device Vision Understanding & Multimodal Projectors (`VIS`)

## Architectural Mission & Vision Projector Topology

The BindX Vision pipeline ingests camera captures, gallery photos, and document images directly on-device, enabling multimodal reasoning across local language models without transmitting raw frames over external networks[cite: [2](#cite-2), [3](#cite-3)].

Multimodal vision understanding operates within `:inference_worker` ([`RT-04.7`](SPEC_RUNTIME.md#req-rt-04-7)), isolating compute-heavy tensor operations, image decoding, and projection matrices from `:bindx-service` (the daemon process) and client sandboxes. High-resolution camera or gallery captures are scaled on the client to the active model visual budget (Gemma soft-token budgets or other tower patch ceilings), passed across Binder via read-only `android.os.SharedMemory` (Lane 3), and ingested directly into native vision towers (`libmtmd` or LiteRT-LM OpenCL) without intermediate Java heap allocations.

```mermaid
flowchart TD
    subgraph ClientCapture["Client Capture & Scaling (:apps:spoke-chat / SDK)"]
        direction TB
        Input["Camera Capture / Gallery Attachment (SAF)"]
        DraftChip["Composer Draft Thumbnail Preview Chip (VIS-05 / VIS-05.3)"]
        EXIF["EXIF Orientation Normalization (ExifInterface.TAG_ORIENTATION)"]
        Downscale["Dynamic Downsampler (model visual budget; Gemma soft tokens VIS-05.1)"]
        
        Input --> DraftChip
        Input --> EXIF --> Downscale
    end

    subgraph Transport["IPC Transport (Lane 3 - IPC-03)"]
        Ashmem["android.os.SharedMemory (PROT_READ), one BXF1 region per image<br/>- Request carries List&lt;SharedMemory&gt; (&lt;=10 images, &lt;=42 MiB total)<br/>- BXF1: 20B header + packed RGBA, or one JPEG/PNG file (format field 2/3)"]
    end

    subgraph Daemon["BindX Daemon (:bindx-service)"]
        Auth["UID / Calling App Auth (SEC-02)"]
        AuditCache["Attachment Retention Cache (attachment_cache/req_*.jpg)"]
        Forward["Forward SharedMemory Descriptor (RT-04.2)"]
        
        Auth --> AuditCache
        Auth --> Forward
    end

    subgraph Worker["Inference Worker Process (:inference_worker)"]
        direction TB
        MemCheck["GPU Memory Affordance Calibration (ENG-01.3.4 / VIS-03.1)"]
        
        subgraph NativeEngines["Multimodal Vision Engines (VIS-01)"]
            LiteRT["LiteRT-LM Engine (ENG-01.3)<br/>• Adreno 830 OpenCL GPU Acceleration<br/>• JPEG Content.ImageBytes Ingestion"]
            Mtmd["libmtmd / llama.cpp Runtime (VIS-01.3, VIS-01.4)<br/>• Paired mmproj*.gguf Tower (mtmd_init_from_file)<br/>• Direct RGBA Tensor Ingestion (mtmd_tokenize)"]
        end
        
        PatchAccounting["Visual Patch Token Accounting (VIS-01.5)"]
        KVCache["Session Image Prefill & KV-Cache (VIS-04)"]
    end

    subgraph SpokeRouting["Spoke Conversational Routing (VIS-03)"]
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
**Notes:** Status from evidence: projector runtimes shipped and verified on device via libmtmd and `ENG-01.3` (LiteRT). / Paired `mmproj` load and image QA verified on device with Gemma 4 E2B + Q8_0 mmproj (105s CPU vision tower) and LiteRT GPU (fast).[cite: [10](../TRACE.md#cite-10)]
**Cites:** [cite: [10](../TRACE.md#cite-10)]
The BindX platform natively supports omnimodal vision-language models executing fully offline via either `llama.cpp`'s `libmtmd` runtime or Google's `LiteRT-LM` OpenCL GPU runtime:

Vision-language models run through paired projector (`mmproj`) loading, the native `libmtmd` engine, projector frame integration and visual patch token accounting.
**Summary:** Multimodal Vision Projectors & Omnimodal

### VIS-01.1 Google LiteRT-LM Multimodal Vision Execution
###### req-vis-01-1
[![](https://img.shields.io/badge/-Shipped-2ea44f)](../TRACE.md#req-vis-01-1) ![](https://img.shields.io/badge/-Manual%20Test-e3b341)
**Tests:** [`TC-ENG-012`](../TESTING.md#3-native-engine--hardware-alignment-test-cases-eng)
**Notes:** Status from evidence: LiteRT-LM vision runs on device in `:engine-litert` (`ENG-01.3`, 42.9 tok/s).
*   **LiteRT Engine Isolation:** Google LiteRT-LM runtime is isolated in `:engine-litert`, preventing experimental Kotlin metadata leakage into the host application.
*   **Direct OpenCL GPU Acceleration:** Directly links against device OpenCL (`libOpenCL.so`), achieving **42.9 tok/s** on Qualcomm Adreno 830 GPU with `gemma-4-E2B-it.litertlm`.
*   **Image Ingestion Pipeline:** An inference request carrying a Lane 3 SharedMemory frame JPEG-encodes the frame and delivers it as `Content.ImageBytes` alongside the text prompt.
*   **Paired Vision Backend:** The engine instance is initialized with `visionBackend` explicitly set to the identical hardware acceleration backend as the text model (`GPU` / OpenCL), ensuring the internal vision encoder inside the `.litertlm` artifact is fully initialized.
*   **Thinking Block Discipline:** Reasoning calls ask for thinking; the thought channel is rendered cleanly inside `<think>` tags, and an empty thought channel adds no tags. If thinking cannot be enabled, the conversation opens without it.
*   **Device Verification:** Verified on Snapdragon 8 Elite / Adreno 830 GPU with `gemma-4-E2B-it.litertlm` answering visual text prompts with attached Lane 3 frames (`TEST_LITERT_IMAGE_BYTES`).

### VIS-01.2 Native Omnimodal Execution & `libmtmd` Engine
###### req-vis-01-2
[![](https://img.shields.io/badge/-Shipped-2ea44f)](../TRACE.md#req-vis-01-2) ![](https://img.shields.io/badge/-Manual%20Test-e3b341)
**Tests:** [`TC-ENG-012`](../TESTING.md#3-native-engine--hardware-alignment-test-cases-eng)
**Notes:** Sibling `mmproj` paired and evaluated. Verified on device with Gemma 4 E2B.
**Summary:** Multimodal Vision Projector Integration (`mmproj`)

### VIS-01.3 Paired Projector Model Loading Contract
###### req-vis-01-3
[![](https://img.shields.io/badge/-Shipped-2ea44f)](../TRACE.md#req-vis-01-3) ![](https://img.shields.io/badge/-Manual%20Test-e3b341)
**Tests:** [`TC-ENG-012`](../TESTING.md#3-native-engine--hardware-alignment-test-cases-eng)
**Notes:** `mtmd_init_from_file` loads projector after text GGUF. Verified on device (`MMPROJ_LOADED vision=1 audio=1`).
**Summary:** libmtmd Load of the Paired mmproj GGUF

### VIS-01.4 Multimodal Projector Integration
###### req-vis-01-4
[![](https://img.shields.io/badge/-Shipped-2ea44f)](../TRACE.md#req-vis-01-4) ![](https://img.shields.io/badge/-Manual%20Test-e3b341)
**Tests:** [`TC-ENG-012`](../TESTING.md#3-native-engine--hardware-alignment-test-cases-eng)
**Notes:** Direct RGBA buffer packed and evaluated by `libmtmd`. Verified on device for one frame. A list of frames (`InferenceRequest.frameMemories`, `IPC-03.3`) is built and JVM-tested; multi-image device verification is open (Sprint 22 Task 7).
**Summary:** SharedMemory Direct Image Tensor Frame Ingestion
*   **Multimodal Projector Integration ([`VIS-01.2`](#req-vis-01-2)):** Ingests camera captures and document images using sibling multimodal projection models (`mmproj-gemma-4-E2B-it-BF16.gguf`, SmolVLM, Moondream) to evaluate visual tokens alongside prompt text.
*   **Paired Projector Model Loading Contract ([`VIS-01.3`](#req-vis-01-3)):**
    *   The model catalog entry (`LocalModelEntity`) retains the primary text GGUF as the main model row.
    *   The companion vision tower is resolved via `LocalModelEntity.pairedProjectorUriString` (pointing to the sibling `mmproj*.gguf`).
    *   After the primary text model is memory-resident, `libbindx_llama` invokes `mtmd_init_from_file` targeting the projector file.
    *   **Fail-Fast Load Guard:** A text GGUF without a paired projector does not initialize `libmtmd`. If a paired projector fails initialization, the load sequence immediately fails and unloads the text model, preventing invalid partially initialized states. Verified on physical hardware (`MMPROJ_LOADED vision=1 audio=1`).
*   **SharedMemory Direct Tensor Ingestion ([`VIS-01.4`](#req-vis-01-4)):**
    *   When an `InferenceRequest` arrives carrying Lane 3 SharedMemory frame descriptors (`frameMemories`, an ordered list with one `BXF1` region per image), the worker maps each region read-only (`mapReadOnly()`), returning one direct native `ByteBuffer` per image.
    *   Each direct buffer's raw RGBA bytes are converted/packed into RGB. The prompt carries one media marker per image (the n-th marker pairs with the n-th image), and all images are evaluated in one pass: `mtmd_tokenize` takes N bitmaps and `mtmd_helper_eval_chunks` runs the chunks. LiteRT builds one `Content.ImageBytes` per image in the same turn. The worker refuses a marker/image count mismatch, more than 10 images, or more than 42 MiB in total.
    *   **Strict Image Enforcement:** An inference request with an image frame dispatched to a model without an initialized resident projector fails fast with an explicit error instead of silently dropping the visual input.
    *   **Verified Performance:** On-device physical proof verified on Samsung Galaxy S25 Ultra (Snapdragon 8 Elite) with Gemma 4 E2B + Q8_0 mmproj (105s CPU vision tower execution).

### VIS-01.5 Multimodal Visual Patch Token Accounting
###### req-vis-01-5
[![](https://img.shields.io/badge/-In%20Progress-dbab09)](../TRACE.md#req-vis-01-5) ![](https://img.shields.io/badge/-CI%20Suite-2ea44f)
**Tests:** [`TC-ENG-012`](../TESTING.md#3-native-engine--hardware-alignment-test-cases-eng)
**Notes:** `llama.cpp` (`llama_media.inc` `mtmd_helper_get_n_tokens` + `imageTokens`) and LiteRT (`LiteRtLlmEngine` + `LiteRtVisionAccountingTest`) patch token accounting implemented and JVM-verified (2026-11-22); on-device `promptTokens` verification remains open.
**Summary:** Multimodal Visual Patch Token Accounting in `promptTokens`
*   **Patch Grid Token Calculation:** When an inference request carries Lane 3 image frames processed through `libmtmd` or a native LiteRT vision encoder, the native worker and pipeline must dynamically calculate and include visual patch tokens (e.g. 256, 576, or model-specific patch grid count) in `WorkerTurnEnd.promptTokens` and the Room audit record `InferenceAuditLog.promptTokens`.
*   **Metering Integrity:** Fixes the audit metering defect where image tokens are omitted from prompt token counts, ensuring accurate latency-per-token and context window headroom metrics.

---

## VIS-03 Modality Pipeline Routing: Linked vs. Decoupled Tool Delegation
###### req-vis-03
[![](https://img.shields.io/badge/-Shipped-2ea44f)](../TRACE.md#req-vis-03) ![](https://img.shields.io/badge/-Manual%20Test-e3b341)
**Tests:** [`TC-SPK-007`](../TESTING.md#5-spoke-ux--observability-test-cases-spk)
**Notes:** Manual test 2026-11-11. Linked multimodal evaluation versus decoupled two-pass vision tool delegation.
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

**Summary:** Text Engine Pipeline & Vision Tool Delegation

### VIS-03.1 GPU Memory Affordance Calibration & Timeout Resilience
###### req-vis-03-1
[![](https://img.shields.io/badge/-Shipped-2ea44f)](../TRACE.md#req-vis-03-1) ![](https://img.shields.io/badge/-CI%20Suite-2ea44f)
**Tests:** [`TC-SPK-007`](../TESTING.md#5-spoke-ux--observability-test-cases-spk)
**Notes:** 120s ceiling and 35s token inactivity watchdog in InferenceCoordinator.runDescribe. A live worker outruns the 120s ceiling (`SPOKE-01.8`).
**Summary:** Vision GPU Affordance & Timeout Resilience
*   **Two-Pass Execution Timeout Resilience ([`VIS-03.1`](#req-vis-03-1)):** In two-pass decoupled tool delegation (where an attached photo is first described by a vision model and then answered by a text model), execution timeouts are scaled to 120s with a 35s token inactivity watchdog (`timeoutAfterIdle`) in `InferenceCoordinator.runDescribe`, preventing false 30s timeout cancellations during heavy multimodal turns. Override (2026-10-08, [`SPOKE-01.8`](SPEC_SPOKE.md#req-spoke-01-8)): a live worker that is loading, thinking, or replying outruns the 120s ceiling. The 35s window remains the hang check, and a fresh heartbeat, token, partial, or thinking update resets it.
*GPU memory margin calibration ([`ENG-01.3.4`](SPEC_ENG.md#req-eng-01-3-4)) is specified in [`SPEC_ENG.md`](SPEC_ENG.md#req-eng-01-3-4).*

#### Linked Multimodal Reasoning ([`VIS-03`](#req-vis-03))

*   **Native Vision Capability:** Used when the primary center model possesses native visual comprehension (e.g. Gemma 4 E2B `.litertlm` with OpenCL vision backend, or GGUF with `LocalModelEntity.pairedProjectorUriString`).
*   **Direct Frame Evaluation:** Image frames are passed directly to the center model. System instructions direct the model to describe visual evidence within `<think>` tags and answer in output prose.
*   **Photo path `NATIVE`, all pictures in one pass:** When the chat model sees images and the vision slot is linked to it, Spoke sends every picture of the turn (up to 10) in ONE request (`frameMemories`), in the order attached, and the model answers once with all of them in view. That is what lets it compare pictures (for example, whether the same face is in each). The earlier single-picture special case and the per-picture describe loop for all-in-one models are gone. With more than one picture the system text asks for one short description per picture, in order, before the answer.
*   **Integrated UI Presentation:** When linked, the satellite vision card in the Pipeline Panel is hidden, and the center model card displays an integrated line (`"Included modality"` or `"Included modality • NK ctx"`).

#### Decoupled Two-Pass Tool Delegation ([`VIS-03`](#req-vis-03))

*   **Photo path `DESCRIBE_THEN_ANSWER`:** Used only when the chat model is text-only (or the user unlinked vision and chose a separate vision model). The chat model itself is never used as the describer. With several pictures, pass 1 runs once per picture on the vision model; the token counts of those passes are added to the answer turn's totals, while the tok/s shown stays the answer pass alone.
*   **Ask about a picture:** When Tools is on and Ask about a picture is on, the chat model cannot see pictures, and a vision model is selected, the model may call `ask_about_picture`. The question goes to that vision model about the latest picture already in the chat. A chat model that already sees pictures does not get this tool. JVM only. The phone was not used.
*   **Two-Pass Architecture:** When the active center model is text-only (e.g., Llama 3 8B, Qwen 2.5), an attached image is orchestrated as a two-pass tool delegation:
    1.  **Pass 1 (Vision Extraction):** The attached frame routes first to a standalone vision model (e.g., SmolVLM, Moondream) with instructions to generate a concise, structured textual description of the scene.
    2.  **Pass 2 (Text Reasoning):** The resulting visual description is injected as contextual grounding into the text model's prompt without transferring raw image bytes to the text model.
*   **Conversational UI Presentation:** The assistant message bubble heading renders `Name · Vision` to indicate multi-model collaboration. Spoke displays a single notification naming both models (noting if the vision model file is larger than the text model file).
*   **Top Bar & Parking Strip Integration ([`SPOKE-07.1`](SPEC_SPOKE.md#req-spoke-07-1)):** During decoupled tool execution, the Spoke top bar label stays locked to the primary text engine name. The fixed-size status parking strip icon dynamically reflects `VISION` while the describe pass is in flight.

#### Multimodal Link UI Prompts in Pipeline Panel ([`VIS-03`](#req-vis-03))

*   **Link Suggestion Prompt:** In the Spoke Pipeline Panel, an unlinked vision slot card displays an italic amber prompt: *"Use multimodal link?"*.
*   **Picker Interaction:** Tapping that card or selecting "Decouple" opens the slot picker. Selecting the center model links it; choosing another model unlinks it.

#### Pipeline Panel Layout ([`VIS-03`](#req-vis-03))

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

*   **Pipeline Panel Layout ([`VIS-03`](#req-vis-03)):**
    *   **Top Section:** Speech-In and Vision slots.
    *   **Center Section:** Selected primary Text LLM engine.
    *   **Bottom Section:** Speech-Out and Image Generation slots.
    *   **Card Styling:** Shared model cards with gray `#242424` fill and 1 dp outline; only the active slot retains a modality-colored outline (`#333333` for others). Native row detail is `"Included modality"` or `"Included modality • NK ctx"` in slot color.
    *   **Multimodal Link Prompts:** Unlinked vision, speech-in, or speech-out card shows italic amber *"Use multimodal link?"* before tier when the text model can take that modality. Tapping that card or Decouple opens that slot's picker. Picking the center model links it; picking another model unlinks. A linked satellite is hidden, and the center card shows an integrated line. Speech-out lists a text model that carries TTS (LFM3-Audio, LFM3-Omni) as an included row, and also lists it when another text model is selected.
    *   **Thinking Block Styling:** Markdown renders inside think blocks; blank lines stay inside open blocks. Image attachment does not toast; composer chip serves as confirmation. Document attachment toasts file size.

---

## VIS-04 Session Image Memory & KV-Cache Prefill
###### req-vis-04
[![](https://img.shields.io/badge/-Future-6e7681)](../TRACE.md#req-vis-04) ![](https://img.shields.io/badge/-Unverified-cf222e)
**Tests:** [`TC-SPK-007`](../TESTING.md#5-spoke-ux--observability-test-cases-spk)
**Notes:** Status from evidence: session image memory is not implemented yet. / Prefills images into session KV cache; follow-ups send text only while cache is valid.
**Not built. Current behavior (corrected 2026-10-26):** an image turn does not extend the session KV cache. It wipes it. `llama_engine.cpp` clears the KV before an image prompt, `LiteRtLlmEngine` drops its sessions, and `WorkerTextTurn` skips the session cache on image turns. A follow-up text turn therefore cannot see an earlier image; only the text history Spoke re-sends reaches the model. An earlier version of this section said follow-ups reuse the prefilled visual KV-cache tokens. That was never true and is tracked as an open bug in Sprint 22 Task 8. The text below is the target design, not the shipped behavior.

Target: when an image is attached to a turn, its visual tokens are prefilled into the session's active KV cache so the image stays in session memory.

#### In-Memory KV-Cache Retention & Image Prefill

*   **Visual KV-Cache Prefill (target):** When an image is attached to a conversation turn, its visual tokens are prefilled into the session's active KV cache in `:inference_worker` ([`RT-04.6`](SPEC_RUNTIME.md#req-rt-04-6)).
*   **Subsequent Follow-Up Turns (target, not built):** Subsequent user turns in the same conversation session transmit text prompts only, reusing the prefilled visual KV-cache tokens without re-encoding or re-transmitting the image across Lane 3 SharedMemory as long as the cache remains valid.

#### Silent Read Turn Routing

*   **Document and Image Ingestion:** A "silent read" turn (ingesting an image or document without generating an immediate prose reply) is meant to use the active `sessionId`, prefilling the cache without clearing or resetting existing conversational context (target; today an image turn clears it, see the note above).
*   **Retention Lifecycle:** Session image artifacts follow platform retention governance ([`INSP-02.2`](SPEC_INSPECTOR.md#req-insp-02-2), 14-day retention).

**Summary:** Remembered Pictures in Conversation Sessions

---

## VIS-05 Client Media Ingestion, Previews & Storage Invariants
###### req-vis-05
[![](https://img.shields.io/badge/-Shipped-2ea44f)](../TRACE.md#req-vis-05) ![](https://img.shields.io/badge/-Manual%20Test-e3b341)
**Tests:** [`TC-SPK-007`](../TESTING.md#5-spoke-ux--observability-test-cases-spk)
**Notes:** Status from evidence: client capture, previews and storage shipped (`VIS-05.1`, `VIS-05.3`). / HUD capture/SAF hooks shipped. Override 2026-10-06: universal 1024px long-edge superseded by model-specific visual budgets (`VIS-05.1` Gemma soft tokens). / Parent for the vision UX children moved from `SPOKE-07`. State derived from children (Shipped, In Progress and Future; mixed verification).
Clients capture and attach images from the camera and document pickers, show previews and thumbnails ([`VIS-05.3`](#req-vis-05-3)), and send them within model-specific visual budgets ([`VIS-05.1`](#req-vis-05-1)).

**Summary:** Camera & Document Pickers from Live Voice HUD

Parent for the Spoke vision UX requirements moved from [`SPOKE-07`](SPEC_SPOKE.md#req-spoke-07): camera and document pickers and visual budgets ([`VIS-05`](#req-vis-05), [`VIS-05.1`](#req-vis-05-1), [`VIS-05.2`](#req-vis-05-2), §6.1), attached photo thumbnails ([`VIS-05.3`](#req-vis-05-3), §6.2), vision tool delegation ([`VIS-03`](#req-vis-03), §4) with GPU affordance ([`VIS-03.1`](#req-vis-03-1), §2.3), and remembered pictures ([`VIS-04`](#req-vis-04), §5).

#### Multimodal Voice HUD & Attachment Hooks ([`VIS-05`](#req-vis-05))

*   **Live Voice HUD Ingestion:** Camera capture or Storage Access Framework (SAF) attachments (`ACTION_OPEN_DOCUMENT`) initiated during a live voice overlay preserve conversational state.
*   **Client Downsampling to Model Visual Budget:** Attached images are scaled client-side to the active vision model's visual budget ([`VIS-05.1`](#req-vis-05-1) soft tokens for Gemma 4; native patch ceilings for other towers) before serialization into dynamically sized Lane 3 `SharedMemory` ($\le 42\text{ MB}$ for 10 frames) or passed as compressed JPEG/WebP streams via `ParcelFileDescriptor` (~1.5–2 MB per frame).
*   **Attachment Cap:** In-tree turns cap at 10 attachments, avoiding static 331 MB buffer allocations. Verified on device with Gemma 4 GGUF/mmproj and LiteRT.

### VIS-05.1 Gemma Soft-Token Visual Budgets
###### req-vis-05-1
[![](https://img.shields.io/badge/-Shipped-2ea44f)](../TRACE.md#req-vis-05-1) ![](https://img.shields.io/badge/-CI%20Suite-2ea44f)
**Tests:** [`TC-SPK-007`](../TESTING.md#5-spoke-ux--observability-test-cases-spk)
**Notes:** Shipped 2026-11-22 (Sprint 38 Task 9). Client downscale to configurable Gemma soft-token budgets (70/140/280 default/560/1120 at 48x48 px per soft token; max ~2.6M px; `GemmaSoftTokenBudgetTest`).
**Summary:** Gemma Soft-Token Visual Budgets (Configurable)
*   **Gemma Soft-Token Visual Budgets ([`VIS-05.1`](#req-vis-05-1)):** Gemma 4 uses configurable **soft visual tokens**, not a fixed square. Patch geometry: $16 \times 16$ patches with $3 \times 3$ pooling yields $48 \times 48$ pixels per soft token. Height and width of the ingested frame must be divisible by 48; aspect ratio is preserved. Soft-token budgets and approximate square-equivalent sizes:
    *   **70** soft tokens (~$400 \times 400$)
    *   **140** soft tokens (~$570 \times 570$)
    *   **280** soft tokens (default, ~$800 \times 800$)
    *   **560** soft tokens (~$1140 \times 1140$)
    *   **1120** soft tokens (max, ~$1600 \times 1600$ or ~$1920 \times 1344$, about 2.6M pixels)
    Absolute single-frame ceiling at the max budget is approximately **2.6M pixels**, not 1024px. Larger source images auto-downscale into the chosen budget; fine text (e.g. small OCR) can be lost at aggressive budgets.

### VIS-05.2 Hierarchical Tiling / Crop-Zoom for High-Res OCR
###### req-vis-05-2
[![](https://img.shields.io/badge/-Future-6e7681)](../TRACE.md#req-vis-05-2) ![](https://img.shields.io/badge/-Unverified-cf222e)
**Tests:** [`TC-SPK-007`](../TESTING.md#5-spoke-ux--observability-test-cases-spk)
**Notes:** Future (Gemini notes 2026-10-06): hierarchical tiling, crop-zoom, or OCR/vision-model handoff so 24MP fine text is not lost. Prefer decision engine and/or tool-call (tile, smart zoom, single-pass, or alternate OCR model); avoid heuristics unless content is very structured.
*   **Model-Driven Crop-Zoom, Point-Zoom, Tile-Zoom & Pan ([`VIS-05.2`](#req-vis-05-2)):** When a native vision turn attaches downscaled images (`< 95%` of native resolution) and Tools are enabled, Spoke appends a concise scale hint to the user message (reporting actual `W×H` resolution and `%` scale, e.g., `[image_1: 4000x3000 shown at 20% scale. If any requested text or small detail is hard to read, DO NOT guess or say it is illegible — call zoom_image with 0..1000 {left, top, right, bottom} coordinates to zoom in first.]`) and offers the enabled inspection tool(s) from the Vision tools section:
    *   **`zoom_image(source, regions)`:** Accepts `image_1` (or a previously cropped `view_1`, … for recursive zoom) and 1–4 normalized `0..1000` bounding boxes (`left`, `top`, `right`, `bottom`). Each box is auto-padded by ~10% (minimum `20` in `0..1000` space, clamped to `0..1000`) so edge text is not clipped, composed into EXIF-oriented native pixel coordinates, and decoded directly from the original file via `BitmapRegionDecoder` without allocating a full-resolution bitmap. Returned crops are sent in a single Lane 3 `frameMemories` pass with their new scale percentage; once a view reaches `>= 95%` (100% native resolution), zoom-further hints stop so the model does not waste rounds zooming into 1:1 pixels.
    *   **`zoom_point(source, points, zoom)`:** Accepts 1–4 normalized `0..1000` `(x, y)` center points (and optional `zoom > 1.0`; omitting `zoom` crops a 100% native-resolution viewport centered on `(x, y)` clamped to image bounds).
    *   **`zoom_tile(source, grid, cells)`:** Accepts a named grid (`3x3`, `2x2`, `3x1`, `1x3`) and 1–4 cell names (e.g., `center`, `bottom_right`, `bottom`) with 10% overlap padding, avoiding coordinate estimation.
    *   **`pan_image(source, direction)`:** Dynamically offered only once at least one zoomed `view_*` exists. Shifts the active crop window by 75% (25% overlap) across 8 directions (`up`, `down`, `left`, `right`, `up_left`, `up_right`, `down_left`, `down_right`) at the same zoom level, clamped to image bounds.
    *   **Vision Tools Section & Structured Engine Support:** Spoke Tools settings groups `zoom_image`, `zoom_point`, `zoom_tile` (each unlocking `pan_image` as its bundled follower), `ask_about_picture`, and `generate_image` under a dedicated **Vision** section. Both `LiteRtLlmEngine` (`streamStructured` with `Content.ImageBytes`) and `llama.cpp` (`WorkerSessionRouting` + `format_with_template` media-marker injection) support structured tool calls on turns carrying image frames.
*   **Compressed Byte Stream Transport (`BXF3` / Direct Descriptors):** For high-resolution inputs, Lane 3 supports passing compressed image bytes (JPEG/WebP) via a read-only POSIX pipe, compressed ashmem (`BXF3`), or `ParcelFileDescriptor`. Compressed transport reduces payload sizes to ~1.5–2 MB per frame (slashing memory bandwidth by $>90\%$), allowing the native worker vision pipeline (`libmtmd`, `stb_image`) to decode directly into model tensor dimensions ($224 \times 224$ / $384 \times 384$) without intermediate high-resolution heap bitmap allocations.
*   **Multi-Turn Overflow ([`RT-04.6`](SPEC_RUNTIME.md#req-rt-04-6)):** Not built. A request over the 10-image or 42 MiB limit is refused with `ERROR_BAD_REQUEST`; Spoke and the Playground check the limit before sending and tell the user to remove pictures.

### VIS-05.3 Attached Photo Thumbnails & Composer Draft Chip
###### req-vis-05-3
[![](https://img.shields.io/badge/-Shipped-2ea44f)](../TRACE.md#req-vis-05-3) ![](https://img.shields.io/badge/-Manual%20Test-e3b341)
**Tests:** [`TC-SPK-007`](../TESTING.md#5-spoke-ux--observability-test-cases-spk)
**Notes:** Inline thumbnail previews in message bubbles persisted in attachments storage. Phone verified persistence & branching (2026-10-04); defects remediated (Sprint 8 Task 17): EXIF orientation rotation, display name fallback/cleanup, and pre-send draft thumbnail chip; awaiting phone re-verification.
**Summary:** Attached Photo Thumbnails in Spoke Chat

#### Attached Photo Thumbnails & Composer Draft Chip ([`VIS-05.3`](#req-vis-05-3))

*   **Pre-Send Draft Attachment Preview:** When selecting an image from the camera or gallery, a draft thumbnail preview chip renders immediately in the composer input dock before pressing Send, confirming selection visually without toasts.
*   **Message Bubble Inline Thumbnails:** Inline thumbnail previews render in chat message bubbles while cached in app-private storage (`attachments/`). If pruned or evicted, falls back to a compact chip displaying filename and MIME type.
*   **EXIF Orientation Correction:** Bitmap decoders inspect `ExifInterface.TAG_ORIENTATION` and apply corrective rotation matrices, ensuring vertical camera photos do not render sideways.
*   **Original Filename Display:** Media cards extract and surface the original display name (`OpenableColumns.DISPLAY_NAME`) instead of leaking internal UUID-prepended cache filenames (`<uuid>_name.jpg`).

#### App-Private Persistent Storage & Daemon Cache ([`VIS-05.3`](#req-vis-05-3), [`INSP-02.2`](SPEC_INSPECTOR.md#req-insp-02-2))

*   **App-Private Storage Sandbox:** Picked image streams are copied immediately from transient `content://` URIs upon selection into Spoke Chat's app-private storage (`attachments/`) with persistent `file://` URIs, ensuring reliable rendering across session reloads and process recreation.
*   **Daemon Request Attachment Cache ([`INSP-02.2`](SPEC_INSPECTOR.md#req-insp-02-2)):** When an inference turn conveys attached media via Lane 3 SharedMemory (`request.frameMemories`), BindX Runtime (`:bindx-service`) persists an independent copy of each image to its local cache (`attachment_cache/req_<requestId>.jpg` for the first image, `req_<requestId>_<n>.jpg` for image n of a multi-image turn) under the 14-day audit window (`audit_retention_days`). Decouples Inspector media rendering from Spoke Chat's app-private storage sandbox. `litert_cache/` stays. Audio and generated images follow that same window. The Inspector provides preview links and inline thumbnails ([`INSP-02.2.1`](SPEC_INSPECTOR.md#req-insp-02-2-1)).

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
