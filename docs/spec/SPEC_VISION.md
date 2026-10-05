# Specification: On-Device Vision Understanding & Multimodal Projectors (`VIS`)

> [!NOTE]
> **Specification Status: Draft / Skeleton**  
> This specification is an active draft skeleton. Its canonical requirements will be populated by extracting and consolidating multimodal vision specifications from:
> *   [`SPEC_ENG.md#1-engine-decoupling--hardware-acceleration-backends-eng-01-eng-02`](SPEC_ENG.md#1-engine-decoupling--hardware-acceleration-backends-eng-01-eng-02) (Multimodal vision projectors `mmproj`, Gemma 4, LiteRT: legacy `ENG-12`).
> *   [`SPEC_IPC.md#4-lane-3-vision-frame-lane-ipc-03`](SPEC_IPC.md#4-lane-3-vision-frame-lane-ipc-03) (Lane 3 SharedMemory frame transport).
> *   [`SPEC_SPOKE.md#43-multimodal-voice-hud--image-actions-spoke-071spoke-0711`](SPEC_SPOKE.md#43-multimodal-voice-hud--image-actions-spoke-071spoke-0711) (Frame scaling ceiling, photo thumbnails, EXIF orientation: legacy `SPOKE-07.1`, `SPOKE-07.2`, `SPOKE-07.8`).
> *   [`SPEC_SPOKE.md#44-modality-pipeline-routing--decoupled-tool-delegation-spoke-0712spoke-0715`](SPEC_SPOKE.md#44-modality-pipeline-routing--decoupled-tool-delegation-spoke-0712spoke-0715) (Linked vs decoupled vision delegation, GPU affordance, remembered pictures in sessions: legacy `SPOKE-07.12`, `SPOKE-07.12.1`, `SPOKE-07.13`).

## 1. Architectural Mission & Vision Projector Topology

The BindX Vision pipeline ingests camera captures, gallery photos, and document images directly on-device, enabling multimodal reasoning across local language models without transmitting raw frames over external networks.

```mermaid
flowchart LR
    Frame["Input Camera / Gallery Image"] --> Scale["Client Pre-Scale (Max 1024px, ≤4.2 MB)"]
    Scale --> Lane3["Lane 3 SharedMemory (android.os.SharedMemory)"]
    Lane3 --> Worker["Worker libmtmd / mmproj"]
    Worker --> Embed["Multimodal Token Embeddings"]
    Embed --> LLM["Primary Text LLM / Gemma 4"]
    LLM --> Answer["Multimodal Reasoning Response"]
```

---

## 2. Specification Structure & Canonical Requirements

### 2.1 Multimodal Vision Projector Runtime (`VIS-01`)
*   **Projector Architecture:** Native multimodal vision projection runtime (`mmproj` Gemma 4 E2B, SmolVLM, Moondream) running via LiteRT OpenCL or `llama.cpp` mtmd JNI layer.
*   *(Detailed requirements and parameters to be populated).*

---

### 2.2 Lane 3 SharedMemory Frame Transport & Memory Ceilings (`VIS-02`)
*   **Zero-Copy Frame IPC:** Image transfer across Binder via read-only `android.os.SharedMemory` descriptors.
*   **Client Scaling Constraints:** Pre-scaling to patch ceiling (max 1024px long edge, $\le 4.2\text{ MB}$ per frame) with a 10-frame cap to conserve mobile RAM.
*   *(Detailed requirements and parameters to be populated).*

---

### 2.3 Linked vs. Decoupled Tool Delegation Routing (`VIS-03`)
*   **Linked Multimodal:** Models with native vision capabilities receive frames directly, describing visual evidence in `<think>` tags.
*   **Decoupled Tool Delegation:** Two-pass orchestration where a dedicated vision model describes attached photos and feeds structured text descriptions into a text-only LLM.
*   **GPU Affordance & Timeout Resilience:** Memory affordance checks prioritizing vision models on GPU without hitting 30s timeout cancellations.
*   *(Detailed requirements and parameters to be populated).*

---

### 2.4 Session Image Memory & KV-Cache Prefill (`VIS-04`)
*   **Session Picture Memory:** Prefilling attached visual frames into session KV-cache to avoid re-encoding on follow-up questions.
*   **Silent Read Turn Routing:** Ingesting images and documents without clearing active conversational context.
*   *(Detailed requirements and parameters to be populated).*

---

### 2.5 Attached Media Previews, EXIF Handling & Storage (`VIS-05`)
*   **Composer Draft Thumbnails:** Immediate visual feedback chip in composer input dock prior to sending.
*   **EXIF Orientation Correction:** Automatic rotation matrix correction from `ExifInterface.TAG_ORIENTATION`.
*   **Persistent Private Cache:** Storage in app-private attachments cache with persistent `file://` URIs.
*   *(Detailed requirements and parameters to be populated).*
