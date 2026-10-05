# Specification: On-Device Image Generation & Diffusion (`IMG`)

> [!NOTE]
> **Specification Status: Draft / Skeleton**  
> This specification is an active draft skeleton. Its canonical requirements will be populated by extracting and consolidating on-device image diffusion specifications from:
> *   [`SPEC_ENG.md#7-auxiliary-runtimes--execution-protection-eng-05-eng-09eng-14`](SPEC_ENG.md#7-auxiliary-runtimes--execution-protection-eng-05-eng-09eng-14) (Hexagon NPU QNN diffusion engine: legacy `ENG-05`).
> *   [`SPEC_ENG.md#4-additive-memory-residency-streaming-tts-budget-eng-04-eng-07`](SPEC_ENG.md#4-additive-memory-residency-streaming-tts-budget-eng-04-eng-07) (RAM-aware residency, stage unload discipline: legacy `ENG-07.2`).
> *   [`SPEC_SPOKE.md#43-multimodal-voice-hud--image-actions-spoke-071spoke-0711`](SPEC_SPOKE.md#43-multimodal-voice-hud--image-actions-spoke-071spoke-0711) (Slash commands `/image`, parameter customization, timeout, follow-up CHUNK accounting, preview cards, clipboard sharing: legacy `SPOKE-07.3`..`SPOKE-07.11`).
> *   [`docs/IMAGE_ROADMAP.md`](../IMAGE_ROADMAP.md) (Engine runtime roadmap and model roster).

## 1. Architectural Mission & NPU Diffusion Topology

BindX provides fully offline, on-device image diffusion executing on mobile hardware acceleration (Qualcomm Snapdragon Hexagon NPU via QNN or OpenCL/GPU fallback), producing high-fidelity images without cloud connectivity or data egress.

```mermaid
flowchart LR
    Prompt["Text Prompt / Slash Command (/image)"] --> TextEnc["Text Encoder (CLIP)"]
    TextEnc --> UNet["NPU UNet Latent Denoising (Hexagon v79 QNN)"]
    UNet --> VAE["VAE Latent Decoder"]
    VAE --> PNG["Lossless Output PNG (Data URI / File URI)"]
```

---

## 2. Specification Structure & Canonical Requirements

### 2.1 On-Device NPU Diffusion Engine Runtime (`IMG-01`)
*   **Hardware NPU Acceleration:** Multi-graph pipeline executing on Qualcomm Snapdragon Hexagon NPU via QNN (`text_encoder.bin`, `unet.bin`, `vae.bin`) or `stable-diffusion.cpp` GPU fallback.
*   **Token Callback Delivery:** Encodes generated image into a valid PNG data URI delivered over AIDL token callback.
*   *(Detailed requirements and parameters to be populated).*

---

### 2.2 Memory Staging, Residency & Unload Discipline (`IMG-02`)
*   **Additive RAM Ceiling:** Memory allocation ceiling ($\le 2.5\text{ GB}$ peak RSS) preventing Android Low Memory Killer (LMK) aborts.
*   **Stage Unload Discipline:** Pre-generation memory checks and deterministic unloads before switching between text LLMs and diffusion runtimes.
*   *(Detailed requirements and parameters to be populated).*

---

### 2.3 Generation Control, Slash Commands & Parameters (`IMG-03`)
*   **Slash Command Dispatch:** Spoke composer support for `/image <prompt>` and `/draw <prompt>` with flags (`--steps`, `--cfg`, `--seed`, `--neg`).
*   **Parameter Dialogs & Applied Disclosure:** Pre-send parameter customization and post-generation applied parameter bag disclosure in transcript inspector panels.
*   *(Detailed requirements and parameters to be populated).*

---

### 2.4 Generation Execution, Timeout & Error Resilience (`IMG-04`)
*   **Timeout Ceiling:** Fixed execution timeout (e.g. 60 seconds) with no automated blind retry on diffusion failures.
*   **CHUNK Frame Accounting:** Piped callback frame accounting ensuring clean token pipe drain without false truncation errors on subsequent text turns.
*   *(Detailed requirements and parameters to be populated).*

---

### 2.5 Image Preview, Storage & Cross-App Sharing (`IMG-05`)
*   **Preview & Inspection:** Interactive viewer displaying dimensions, file size, generation latency, and full-screen dark mode presentation.
*   **System Media Integration:** Export to `Pictures/BindX` via MediaStore.
*   **Clipboard Cross-App Sharing:** Standard `FileProvider` URI grants with `image/png` MIME types for external pasting.
*   *(Detailed requirements and parameters to be populated).*
