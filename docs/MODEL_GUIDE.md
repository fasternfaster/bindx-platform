# AI Hub Mobile Model Acquisition & Direct Download Guide

This guide provides **direct, 1-click download links** for verified, mobile-optimized models designed to run locally on Android devices without internet access.

Every model in this suite is curated to run smoothly on devices with **2.5 GB to 4 GB RAM** and collectively consumes under **1 GB total storage**.

---

## 1. Curated Mobile Starter Suite (<500 MB Each)

| Modality | Recommended Model | File Size | Direct Download URL | Format |
| :--- | :--- | :--- | :--- | :--- |
| **Text LLM** | **Qwen 2.5 0.5B Instruct** | 398 MB | [Download Qwen 2.5 0.5B GGUF](https://huggingface.co/Qwen/Qwen2.5-0.5B-Instruct-GGUF/resolve/main/qwen2.5-0.5b-instruct-q4_k_m.gguf) | GGUF (`Q4_K_M`) |
| **Text LLM (Ultra-light)** | **SmolLM2 360M Instruct** | 240 MB | [Download SmolLM2 360M GGUF](https://huggingface.co/HuggingFaceTB/SmolLM2-360M-Instruct-GGUF/resolve/main/smollm2-360m-instruct-q4_k_m.gguf) | GGUF (`Q4_K_M`) |
| **Text-to-Image** | **BK-SDM-Tiny LCM** | 320 MB (Total) | [Download BK-SDM-Tiny UNet](https://huggingface.co/nota-ai/bk-sdm-tiny-lcm/resolve/main/unet/diffusion_pytorch_model.safetensors) | GGUF / Safetensors |
| **Image VAE Decoder** | **TAESD (Tiny AutoEncoder)** | 10.5 MB | [Download TAESD VAE](https://huggingface.co/madebyollin/taesd/resolve/main/diffusion_pytorch_model.safetensors) | Safetensors |
| **Speech-to-Text (STT)** | **Whisper Tiny English** | 75 MB | [Download Whisper Tiny](https://huggingface.co/ggerganov/whisper.cpp/resolve/main/ggml-tiny.en.bin) | GGML / GGUF |
| **Speech-to-Text (STT Q5)** | **Whisper Tiny Q5_1** | 39 MB | [Download Whisper Tiny Q5](https://huggingface.co/ggerganov/whisper.cpp/resolve/main/ggml-tiny.en-q5_1.bin) | GGML (`Q5_1`) |
| **Text-to-Speech (TTS)** | **Piper en_US Lessac Medium** | 35 MB | [Download Piper Lessac Model](https://huggingface.co/rhasspy/piper-voices/resolve/main/en/en_US/lessac/medium/en_US-lessac-medium.onnx) | ONNX + JSON |
| **TTS Voice Config** | **Piper en_US Config** | 5 KB | [Download Piper Lessac JSON](https://huggingface.co/rhasspy/piper-voices/resolve/main/en/en_US/lessac/medium/en_US-lessac-medium.onnx.json) | JSON |

---

## 2. How to Install Models into AI Hub

### Method A: Automated 1-Click via `install-and-run.bat` (Easiest for PC/Emulator)
1. Open a terminal and run `install-and-run.bat` from the repository root.
2. Choose option `[15] Download & Push Curated Mobile Starter Pack`.
3. The script automatically downloads the verified files via `curl`, creates their JSON metadata sidecars, and pushes them directly to `/sdcard/Android/data/com.aihub.daemon/files/models/` via ADB.

---

### Method B: 1-Tap In-App Download via AI Model Manager
1. Launch **AI Model Manager** on your Android device.
2. In the **Curated Starter Pack** section, tap `Download` next to any model (e.g., Qwen 2.5 0.5B or Whisper Tiny).
3. The model downloads in the background with notification progress and is instantly indexed by AI Hub.

---

### Method C: Drag & Drop via Storage Access Framework (SAF)
1. Download any `.gguf` file using Chrome or another browser directly on your Android device.
2. Open **AI Hub**.
3. In the **Model Storage Directories** card, tap **[ + Add Folder ]**.
4. Select your `Downloads` directory (or your custom models folder) and tap **Allow Access**.
5. Tap **[ ↻ Rescan ]** — your model will appear immediately in the models list!

---

### Method D: Sync from LM Studio on PC
If you already use LM Studio on your computer:
1. Your downloaded LM Studio models are stored at:
   `C:\Users\<username>\.lmstudio\models\`
2. In `install-and-run.bat`, select option `[14] Push Local GGUF Model to Emulator`.
3. Select any discovered GGUF file to push it directly to your connected device.

---

## 3. Creating Metadata Sidecar Files (`.json`)

AI Hub automatically detects `.gguf` files even without sidecars. However, you can attach a JSON sidecar file alongside any model for rich capabilities and tier categorization.

Example: `qwen2.5-0.5b-instruct-q4_k_m.json`:
```json
{
  "id": "qwen2.5-0.5b-instruct-q4_k_m",
  "display_name": "Qwen 2.5 0.5B Instruct",
  "modality": "TEXT_LLM",
  "tier": "NANO",
  "context_window": 4096,
  "engine": "LLAMA_CPP"
}
```

Example: `bk-sdm-tiny-lcm.json`:
```json
{
  "id": "bk-sdm-tiny-lcm",
  "display_name": "BK-SDM-Tiny LCM (Image Gen)",
  "modality": "TEXT_TO_IMAGE",
  "tier": "SMALL",
  "context_window": 77,
  "engine": "STABLE_DIFFUSION_CPP"
}
```
