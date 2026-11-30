#!/usr/bin/env python3
"""Multi-SoC QAIRT 2.52.1+ diffusion converter for SM8550 (v73), SM8850 (v81), and SM8975 (v85).

Reuses helpers from convert_sdxs_to_qnn.py and compiles:
  - sd15:               runwayml/stable-diffusion-v1-5 (W8A16 context bins)
  - dreamshaper8_lcm:   Lykon/dreamshaper-8 + latent-consistency/lcm-lora-sdv1-5 (W8A16 context bins)
  - realvis51_inpaint:  Uminosachi/realisticVisionV51_v51VAE-inpainting (FP16 EPContext graphs)
"""

import argparse
import json
import os
import shutil
import subprocess
import sys
import time
from pathlib import Path

import numpy as np

SCRIPT_DIR = Path(__file__).resolve().parent
REPO_ROOT = SCRIPT_DIR.parent
sys.path.insert(0, str(SCRIPT_DIR))

from convert_sdxs_to_qnn import (  # noqa: E402
    CLIP_MASK_FLOOR,
    CLIP_TOKENS,
    clamp_clip_causal_mask,
    extract_encodings,
    run_cmd,
    write_epcontext_wrapper,
)

QAIRT_DEFAULT = Path(r"C:\qairt\2.52.1.261105")

SOC_CONFIGS = {
    "sm8550": {
        "soc_upper": "SM8550",
        "dsp_arch": "v73",
        "htp_version": 73,
        "soc_model": 43,
        "host": "windows",
        "marketing": "qualcomm-snapdragon-8-gen-2",
        "reference": "Snapdragon 8 Gen 2 HDK (SM8550)",
    },
    "sm8650": {
        "soc_upper": "SM8650",
        "dsp_arch": "v75",
        "htp_version": 75,
        "soc_model": 57,
        "host": "windows",
        "marketing": "qualcomm-snapdragon-8-gen-3",
        "reference": "Snapdragon 8 Gen 3 QRD (SM8650)",
    },
    "sm8850": {
        "soc_upper": "SM8850",
        "dsp_arch": "v81",
        "htp_version": 81,
        "soc_model": 87,
        "host": "windows",
        "marketing": "qualcomm-snapdragon-8-elite-gen-5",
        "reference": "Snapdragon 8 Elite Gen 5 QRD (SM8850)",
    },
    "sm8975": {
        "soc_upper": "SM8975",
        "dsp_arch": "v85",
        "htp_version": 85,
        "soc_model": 103,
        "host": "wsl",
        "marketing": "qualcomm-snapdragon-8-elite-extreme-gen-6",
        "reference": "Snapdragon 8 Elite Extreme Gen 6 QRD (SM8975)",
    },
}

CALIB_PROMPTS = [
    "a close-up picture of an old man standing in the rain",
    "a young woman in a summer dress walking in the rain",
    "a majestic eagle flying over mountains",
    "a neon cyberpunk city at night with flying cars",
    "photorealistic portrait of a happy smiling child in daylight",
    "a photo of a cute cat sitting on a wooden bench",
    "a scenic landscape of a misty forest at sunrise",
    "a vibrant bowl of ramen with pork and boiled egg",
]


def win_to_wsl(p: Path) -> str:
    s = str(p.resolve())
    drive = s[0].lower()
    rest = s[2:].replace("\\", "/")
    return f"/mnt/{drive}{rest}"


def compile_context_bin(
    dlc_path: Path,
    out_dir: Path,
    binary_name: str,
    soc_key: str,
    scratch_dir: Path,
    qairt_root: Path,
    fp16_graph_name: str | None = None,
) -> Path:
    cfg = SOC_CONFIGS[soc_key]
    out_dir.mkdir(parents=True, exist_ok=True)
    target = out_dir / f"{binary_name}.bin"
    if target.is_file() and target.stat().st_size > 0:
        print(f"[SKIP] {target} already exists ({target.stat().st_size / (1024*1024):.1f} MB)")
        return target

    htp_cfg_obj: dict = {"devices": [{"soc_model": cfg["soc_model"], "dsp_arch": cfg["dsp_arch"]}]}
    if fp16_graph_name:
        htp_cfg_obj["graphs"] = [{"graph_names": [fp16_graph_name], "fp16_relaxed_precision": 1, "O": 3}]

    if cfg["host"] == "windows":
        bin_dir = qairt_root / "bin" / "x86_64-windows-msvc"
        lib_dir = qairt_root / "lib" / "x86_64-windows-msvc"
        htp_cfg = scratch_dir / f"htp_{soc_key}_{binary_name}.json"
        ctx_cfg = scratch_dir / f"ctx_{soc_key}_{binary_name}.json"
        htp_cfg.write_text(json.dumps(htp_cfg_obj), encoding="ascii")
        ctx_cfg.write_text(
            json.dumps(
                {
                    "backend_extensions": {
                        "shared_library_path": str(lib_dir / "QnnHtpNetRunExtensions.dll"),
                        "config_file_path": str(htp_cfg),
                    }
                }
            ),
            encoding="ascii",
        )
        run_cmd(
            [
                str(bin_dir / "qnn-context-binary-generator.exe"),
                f"--backend={lib_dir / 'QnnHtp.dll'}",
                f"--dlc_path={dlc_path}",
                f"--output_dir={out_dir}",
                f"--binary_file={binary_name}",
                f"--config_file={ctx_cfg}",
            ],
            bin_dir,
            lib_dir,
            qairt_root,
            desc=f"qnn-context-binary-generator ({soc_key}/{binary_name})",
        )
    else:
        htp_cfg = scratch_dir / f"htp_{soc_key}_{binary_name}_lin.json"
        ctx_cfg = scratch_dir / f"ctx_{soc_key}_{binary_name}_lin.json"
        htp_cfg.write_text(json.dumps(htp_cfg_obj), encoding="ascii")
        ctx_cfg.write_text(
            json.dumps(
                {
                    "backend_extensions": {
                        "shared_library_path": f"{win_to_wsl(qairt_root)}/lib/x86_64-linux-clang/libQnnHtpNetRunExtensions.so",
                        "config_file_path": win_to_wsl(htp_cfg),
                    }
                }
            ),
            encoding="ascii",
        )
        q_wsl = win_to_wsl(qairt_root)
        cmd = [
            "wsl",
            "-d",
            "Ubuntu",
            "--",
            "env",
            f"LD_LIBRARY_PATH={q_wsl}/lib/x86_64-linux-clang",
            f"{q_wsl}/bin/x86_64-linux-clang/qnn-context-binary-generator",
            "--backend",
            f"{q_wsl}/lib/x86_64-linux-clang/libQnnHtp.so",
            "--dlc_path",
            win_to_wsl(dlc_path),
            "--output_dir",
            win_to_wsl(out_dir),
            "--binary_file",
            binary_name,
            "--config_file",
            win_to_wsl(ctx_cfg),
        ]
        t0 = time.time()
        print(f"\n>>> Running WSL2 context-binary-generator ({soc_key}/{binary_name})")
        res = subprocess.run(cmd, capture_output=True, text=True)
        if res.returncode != 0:
            print("STDOUT:", res.stdout)
            print("STDERR:", res.stderr)
            raise RuntimeError(f"WSL2 compile failed ({soc_key}/{binary_name}) code={res.returncode}")
        print(f"[OK] WSL2 compile ({soc_key}/{binary_name}) in {time.time() - t0:.2f}s")

    if not target.is_file() or target.stat().st_size == 0:
        raise FileNotFoundError(f"Expected binary missing: {target}")
    return target


def ensure_dlc_w8a16(
    name: str,
    onnx_path: Path,
    shape_args: list[str],
    calib_list: Path,
    scratch_dir: Path,
    qairt_root: Path,
) -> Path:
    bin_dir = qairt_root / "bin" / "x86_64-windows-msvc"
    lib_dir = qairt_root / "lib" / "x86_64-windows-msvc"
    dlc_float = scratch_dir / f"{name}_float.dlc"
    dlc_quant = scratch_dir / f"{name}_quant.dlc"

    if not dlc_float.is_file() or dlc_float.stat().st_size == 0:
        run_cmd(
            [
                sys.executable,
                str(bin_dir / "qairt-converter"),
                "-i",
                str(onnx_path),
                "-o",
                str(dlc_float),
                "--target_backend",
                "HTP",
            ]
            + shape_args,
            bin_dir,
            lib_dir,
            qairt_root,
            desc=f"qairt-converter ({name})",
        )
    else:
        print(f"[SKIP] {dlc_float.name} exists")

    if not dlc_quant.is_file() or dlc_quant.stat().st_size == 0:
        run_cmd(
            [
                sys.executable,
                str(bin_dir / "qairt-quantizer"),
                "--input_dlc",
                str(dlc_float),
                "--output_dlc",
                str(dlc_quant),
                "--input_list",
                str(calib_list),
                "--act_bitwidth",
                "16",
                "--weights_bitwidth",
                "8",
                "--target_backend",
                "HTP",
                "--use_native_input_files",
            ],
            bin_dir,
            lib_dir,
            qairt_root,
            desc=f"qairt-quantizer ({name} W8A16)",
        )
    else:
        print(f"[SKIP] {dlc_quant.name} exists")
    return dlc_quant


def export_sd15_or_lcm(preset: str, socs: list[str], qairt_root: Path) -> None:
    import onnxruntime as ort
    import torch
    from diffusers import StableDiffusionPipeline
    from transformers import CLIPTextModel

    scratch = REPO_ROOT / "scratch" / "qnn_batch" / preset
    scratch.mkdir(parents=True, exist_ok=True)
    calib_root = scratch / "calibration"
    (calib_root / "text_encoder").mkdir(parents=True, exist_ok=True)
    (calib_root / "unet").mkdir(parents=True, exist_ok=True)
    (calib_root / "vae").mkdir(parents=True, exist_ok=True)

    te_onnx = scratch / "text_encoder_masked.onnx"
    unet_onnx = scratch / "unet.onnx"
    vae_onnx = scratch / "vae.onnx"

    te_dim = 768
    if preset == "sd15":
        repo_id = "runwayml/stable-diffusion-v1-5"
        model_id = "stable_diffusion_v1_5"
        display_name = "Stable Diffusion v1.5"
        arch = "sd15"
        folder_prefix = "sd15-qnn"
        lcm_lora = None
    elif preset == "dreamshaper8_lcm":
        repo_id = "Lykon/dreamshaper-8"
        model_id = "dreamshaper8_lcm"
        display_name = "DreamShaper 8 LCM"
        arch = "sd15_lcm_4step"
        folder_prefix = "dreamshaper8-lcm-qnn"
        lcm_lora = "latent-consistency/lcm-lora-sdv1-5"
    elif preset == "sd21":
        repo_id = "sd2-community/stable-diffusion-2-1-base"
        model_id = "stable_diffusion_v2_1"
        display_name = "Stable Diffusion v2.1"
        arch = "sd21"
        folder_prefix = "sd21-qnn"
        lcm_lora = None
        te_dim = 1024
    else:
        raise ValueError(preset)

    pipe = None
    if not (te_onnx.is_file() and unet_onnx.is_file() and vae_onnx.is_file()):
        print(f"[EXPORT] Loading {repo_id} (lora={lcm_lora})...")
        pipe = StableDiffusionPipeline.from_pretrained(
            repo_id,
            torch_dtype=torch.float32,
            safety_checker=None,
            requires_safety_checker=False,
        )
        if lcm_lora:
            pipe.load_lora_weights(lcm_lora)
            pipe.fuse_lora()
        pipe.unet.eval()
        pipe.vae.eval()
        pipe.text_encoder.eval()

        if not te_onnx.is_file():
            # Reload CLIPTextModel with eager attention to avoid SDPA IsNaN ops on HTP.
            te_raw = scratch / "text_encoder_raw.onnx"
            te_eager = CLIPTextModel.from_pretrained(
                repo_id, subfolder="text_encoder", _attn_implementation="eager", torch_dtype=torch.float32
            ).eval()

            class TEWrap(torch.nn.Module):
                def __init__(self, m):
                    super().__init__()
                    self.m = m

                def forward(self, tokens):
                    return self.m(tokens.long())[0]

            with torch.no_grad():
                torch.onnx.export(
                    TEWrap(te_eager),
                    (torch.ones((1, CLIP_TOKENS), dtype=torch.int32),),
                    str(te_raw),
                    input_names=["tokens"],
                    output_names=["text_embedding"],
                    opset_version=17,
                    do_constant_folding=True,
                    dynamo=False,
                )
            clamp_clip_causal_mask(te_raw, te_onnx)

        if not unet_onnx.is_file():
            class UNetWrap(torch.nn.Module):
                def __init__(self, u):
                    super().__init__()
                    self.u = u

                def forward(self, timestep, latent, text_emb):
                    return self.u(latent, timestep, encoder_hidden_states=text_emb).sample

            with torch.no_grad():
                torch.onnx.export(
                    UNetWrap(pipe.unet),
                    (
                        torch.tensor([999], dtype=torch.int32),
                        torch.randn(1, 4, 64, 64, dtype=torch.float32),
                        torch.randn(1, CLIP_TOKENS, te_dim, dtype=torch.float32),
                    ),
                    str(unet_onnx),
                    input_names=["timestep", "latent", "text_emb"],
                    output_names=["output_latent"],
                    opset_version=17,
                    do_constant_folding=True,
                    dynamo=False,
                )

        if not vae_onnx.is_file():
            scaling = float(getattr(pipe.vae.config, "scaling_factor", 0.18215))

            class VaeWrap(torch.nn.Module):
                def __init__(self, v, s):
                    super().__init__()
                    self.v = v
                    self.s = s

                def forward(self, latent):
                    return self.v.decode(latent / self.s).sample

            with torch.no_grad():
                torch.onnx.export(
                    VaeWrap(pipe.vae, scaling),
                    (torch.randn(1, 4, 64, 64, dtype=torch.float32),),
                    str(vae_onnx),
                    input_names=["latent"],
                    output_names=["image"],
                    opset_version=17,
                    do_constant_folding=True,
                    dynamo=False,
                )
        del pipe
        if torch.cuda.is_available():
            torch.cuda.empty_cache()

    # Calibration data (8 realistic samples)
    te_list = calib_root / "text_encoder" / "input_list.txt"
    unet_list = calib_root / "unet" / "input_list.txt"
    vae_list = calib_root / "vae" / "input_list.txt"
    if not (te_list.is_file() and unet_list.is_file() and vae_list.is_file()):
        from transformers import CLIPTokenizer

        tok = CLIPTokenizer.from_pretrained(repo_id, subfolder="tokenizer")
        te_sess = ort.InferenceSession(str(te_onnx), providers=["CPUExecutionProvider"])
        rng = np.random.default_rng(42)
        te_lines, unet_lines, vae_lines = [], [], []
        timesteps = [999, 799, 599, 499, 399, 299, 199, 99]
        for i, prompt in enumerate(CALIB_PROMPTS):
            ids = tok(prompt, padding="max_length", max_length=CLIP_TOKENS, truncation=True, return_tensors="np").input_ids.astype(np.int32)
            p_tok = calib_root / "text_encoder" / f"tokens_{i}.raw"
            ids.tofile(p_tok)
            te_lines.append(f"tokens:={p_tok.resolve()}")

            emb = te_sess.run(None, {"tokens": ids})[0].astype(np.float32)
            lat = rng.normal(0.0, 1.0, (1, 4, 64, 64)).astype(np.float32)
            ts = np.array([timesteps[i % len(timesteps)]], dtype=np.int32)

            p_ts = calib_root / "unet" / f"timestep_{i}.raw"
            p_lat = calib_root / "unet" / f"latent_{i}.raw"
            p_emb = calib_root / "unet" / f"text_emb_{i}.raw"
            ts.tofile(p_ts)
            lat.tofile(p_lat)
            emb.tofile(p_emb)
            unet_lines.append(f"timestep:={p_ts.resolve()} latent:={p_lat.resolve()} text_emb:={p_emb.resolve()}")

            p_vlat = calib_root / "vae" / f"latent_{i}.raw"
            (lat * 0.8).astype(np.float32).tofile(p_vlat)
            vae_lines.append(f"latent:={p_vlat.resolve()}")

        te_list.write_text("\n".join(te_lines) + "\n", encoding="utf-8")
        unet_list.write_text("\n".join(unet_lines) + "\n", encoding="utf-8")
        vae_list.write_text("\n".join(vae_lines) + "\n", encoding="utf-8")

    # Convert + W8A16 Quantize once
    te_dlc = ensure_dlc_w8a16("text_encoder", te_onnx, ["-s", "tokens", f"1,{CLIP_TOKENS}"], te_list, scratch, qairt_root)
    unet_dlc = ensure_dlc_w8a16(
        "unet",
        unet_onnx,
        ["-s", "timestep", "1", "-s", "latent", "1,4,64,64", "-s", "text_emb", f"1,{CLIP_TOKENS},{te_dim}"],
        unet_list,
        scratch,
        qairt_root,
    )
    vae_dlc = ensure_dlc_w8a16("vae", vae_onnx, ["-s", "latent", "1,4,64,64"], vae_list, scratch, qairt_root)

    bin_dir = qairt_root / "bin" / "x86_64-windows-msvc"
    lib_dir = qairt_root / "lib" / "x86_64-windows-msvc"
    te_encs = extract_encodings(te_dlc, bin_dir, lib_dir, qairt_root, ["text_embedding"])
    unet_encs = extract_encodings(unet_dlc, bin_dir, lib_dir, qairt_root, ["latent", "text_emb", "output_latent"])
    vae_encs = extract_encodings(vae_dlc, bin_dir, lib_dir, qairt_root, ["latent", "image"])

    for soc_key in socs:
        cfg = SOC_CONFIGS[soc_key]
        out_dir = REPO_ROOT / "models" / f"{folder_prefix}-{soc_key}"
        compile_context_bin(te_dlc, out_dir, "text_encoder", soc_key, scratch, qairt_root)
        compile_context_bin(unet_dlc, out_dir, "unet", soc_key, scratch, qairt_root)
        compile_context_bin(vae_dlc, out_dir, "vae", soc_key, scratch, qairt_root)

        metadata = {
            "model_id": model_id,
            "model_name": display_name,
            "runtime": "qnn_context_binary",
            "precision": "w8a16",
            "architecture": arch,
            "tool_versions": {"qairt": "2.52.1.261105"},
            "model_files": {
                "text_encoder.bin": {
                    "inputs": {"tokens": {"shape": [1, CLIP_TOKENS], "dtype": "int32"}},
                    "outputs": {
                        "text_embedding": {
                            "shape": [1, CLIP_TOKENS, te_dim],
                            "dtype": "uint16",
                            "quantization_parameters": te_encs["text_embedding"],
                        }
                    },
                },
                "unet.bin": {
                    "inputs": {
                        "timestep": {"shape": [1], "dtype": "int32"},
                        "latent": {"shape": [1, 4, 64, 64], "dtype": "uint16", "quantization_parameters": unet_encs["latent"]},
                        "text_emb": {"shape": [1, CLIP_TOKENS, te_dim], "dtype": "uint16", "quantization_parameters": unet_encs["text_emb"]},
                    },
                    "outputs": {
                        "output_latent": {
                            "shape": [1, 4, 64, 64],
                            "dtype": "uint16",
                            "quantization_parameters": unet_encs["output_latent"],
                        }
                    },
                },
                "vae.bin": {
                    "inputs": {"latent": {"shape": [1, 4, 64, 64], "dtype": "uint16", "quantization_parameters": vae_encs["latent"]}},
                    "outputs": {"image": {"shape": [1, 3, 512, 512], "dtype": "uint16", "quantization_parameters": vae_encs["image"]}},
                },
            },
            "chipset_attributes": {
                "aliases": [cfg["marketing"], soc_key],
                "marketing_name": cfg["marketing"],
                "world": "Mobile",
                "supports_fp16": True,
                "htp_version": cfg["htp_version"],
                "soc_model": cfg["soc_model"],
                "reference_device": cfg["reference"],
                "supports_weight_sharing": True,
                "name": cfg["marketing"],
            },
            "use_case": "Image Generation",
        }
        (out_dir / "metadata.json").write_text(json.dumps(metadata, indent=4), encoding="utf-8")
        bindx_manifest = {
            "manifest_version": 1,
            "id": model_id,
            "display_name": display_name,
            "modality": "TEXT_TO_IMAGE",
            "tier": "MEDIUM",
            "engine": "QNN",
            "architecture": arch,
            "soc": cfg["soc_upper"],
            "entry_points": {
                "text_encoder": "text_encoder.bin",
                "unet": "unet.bin",
                "vae": "vae.bin",
            },
            "hardware_target": "NPU_HTP",
        }
        (out_dir / "bindx.json").write_text(json.dumps(bindx_manifest, indent=2) + "\n", encoding="utf-8")
        print(f"[DONE] {preset} -> {out_dir}")


def export_realvis51_inpaint(socs: list[str], qairt_root: Path) -> None:
    import onnx
    import torch
    from diffusers import StableDiffusionInpaintPipeline
    from transformers import CLIPTextModel

    repo_id = "Uminosachi/realisticVisionV51_v51VAE-inpainting"
    scratch = REPO_ROOT / "scratch" / "qnn_batch" / "realvis51_inpaint"
    scratch.mkdir(parents=True, exist_ok=True)
    bin_dir = qairt_root / "bin" / "x86_64-windows-msvc"
    lib_dir = qairt_root / "lib" / "x86_64-windows-msvc"

    te_onnx = scratch / "text_encoder_masked.onnx"
    unet_onnx = scratch / "unet.onnx"
    vae_enc_onnx = scratch / "vae_encoder.onnx"
    vae_dec_onnx = scratch / "vae_decoder.onnx"

    if not (te_onnx.is_file() and unet_onnx.is_file() and vae_enc_onnx.is_file() and vae_dec_onnx.is_file()):
        print(f"[EXPORT] Loading {repo_id}...")
        pipe = StableDiffusionInpaintPipeline.from_pretrained(
            repo_id,
            torch_dtype=torch.float32,
            safety_checker=None,
            requires_safety_checker=False,
        )
        pipe.unet.eval()
        pipe.vae.eval()

        if not te_onnx.is_file():
            te_raw = scratch / "text_encoder_raw.onnx"
            te_eager = CLIPTextModel.from_pretrained(
                repo_id, subfolder="text_encoder", _attn_implementation="eager", torch_dtype=torch.float32
            ).eval()

            class TEWrap(torch.nn.Module):
                def __init__(self, m):
                    super().__init__()
                    self.m = m

                def forward(self, tokens):
                    return self.m(tokens.long()).last_hidden_state

            with torch.no_grad():
                torch.onnx.export(
                    TEWrap(te_eager),
                    (torch.ones((1, CLIP_TOKENS), dtype=torch.int32),),
                    str(te_raw),
                    input_names=["tokens"],
                    output_names=["last_hidden_state"],
                    opset_version=17,
                    do_constant_folding=True,
                    dynamo=False,
                )
            clamp_clip_causal_mask(te_raw, te_onnx)

        if not unet_onnx.is_file():
            class InpaintUNetWrap(torch.nn.Module):
                def __init__(self, u):
                    super().__init__()
                    self.u = u

                def forward(self, sample, timestep, encoder_hidden_states):
                    return self.u(sample, timestep, encoder_hidden_states=encoder_hidden_states).sample

            with torch.no_grad():
                torch.onnx.export(
                    InpaintUNetWrap(pipe.unet),
                    (
                        torch.randn(1, 9, 64, 64, dtype=torch.float32),
                        torch.tensor([999.0], dtype=torch.float32),
                        torch.randn(1, CLIP_TOKENS, 768, dtype=torch.float32),
                    ),
                    str(unet_onnx),
                    input_names=["sample", "timestep", "encoder_hidden_states"],
                    output_names=["out_sample"],
                    opset_version=17,
                    do_constant_folding=True,
                    dynamo=False,
                )

        if not vae_enc_onnx.is_file():
            class VaeEncWrap(torch.nn.Module):
                def __init__(self, v):
                    super().__init__()
                    self.v = v

                def forward(self, sample):
                    return self.v.encode(sample).latent_dist.mean

            with torch.no_grad():
                torch.onnx.export(
                    VaeEncWrap(pipe.vae),
                    (torch.randn(1, 3, 512, 512, dtype=torch.float32),),
                    str(vae_enc_onnx),
                    input_names=["sample"],
                    output_names=["latent_dist"],
                    opset_version=17,
                    do_constant_folding=True,
                    dynamo=False,
                )

        if not vae_dec_onnx.is_file():
            class VaeDecWrap(torch.nn.Module):
                def __init__(self, v):
                    super().__init__()
                    self.v = v

                def forward(self, latent_sample):
                    return self.v.decode(latent_sample).sample

            with torch.no_grad():
                torch.onnx.export(
                    VaeDecWrap(pipe.vae),
                    (torch.randn(1, 4, 64, 64, dtype=torch.float32),),
                    str(vae_dec_onnx),
                    input_names=["latent_sample"],
                    output_names=["sample"],
                    opset_version=17,
                    do_constant_folding=True,
                    dynamo=False,
                )
        del pipe
        if torch.cuda.is_available():
            torch.cuda.empty_cache()

    graphs = [
        (
            "text_encoder_npu",
            "te_fp16",
            te_onnx,
            ["-s", "tokens", f"1,{CLIP_TOKENS}"],
            [("tokens", onnx.TensorProto.INT32, [1, CLIP_TOKENS])],
            [("last_hidden_state", onnx.TensorProto.FLOAT, [1, CLIP_TOKENS, 768])],
        ),
        (
            "unet",
            "unet_fp16",
            unet_onnx,
            ["-s", "sample", "1,9,64,64", "-s", "timestep", "1", "-s", "encoder_hidden_states", f"1,{CLIP_TOKENS},768"],
            [
                ("sample", onnx.TensorProto.FLOAT, [1, 9, 64, 64]),
                ("timestep", onnx.TensorProto.FLOAT, [1]),
                ("encoder_hidden_states", onnx.TensorProto.FLOAT, [1, CLIP_TOKENS, 768]),
            ],
            [("out_sample", onnx.TensorProto.FLOAT, [1, 4, 64, 64])],
        ),
        (
            "vae_encoder_npu",
            "vae_enc_fp16",
            vae_enc_onnx,
            ["-s", "sample", "1,3,512,512"],
            [("sample", onnx.TensorProto.FLOAT, [1, 3, 512, 512])],
            [("latent_dist", onnx.TensorProto.FLOAT, [1, 4, 64, 64])],
        ),
        (
            "vae_decoder_npu",
            "vae_dec_fp16",
            vae_dec_onnx,
            ["-s", "latent_sample", "1,4,64,64"],
            [("latent_sample", onnx.TensorProto.FLOAT, [1, 4, 64, 64])],
            [("sample", onnx.TensorProto.FLOAT, [1, 3, 512, 512])],
        ),
    ]

    dlcs = {}
    for _, g_name, src_onnx, s_args, _, _ in graphs:
        dlc = scratch / f"{g_name}.dlc"
        if not dlc.is_file() or dlc.stat().st_size == 0:
            run_cmd(
                [
                    sys.executable,
                    str(bin_dir / "qairt-converter"),
                    "-i",
                    str(src_onnx),
                    "-o",
                    str(dlc),
                    "--target_backend",
                    "HTP",
                    "--float_bitwidth",
                    "16",
                    "--preserve_io_datatype",
                ]
                + s_args,
                bin_dir,
                lib_dir,
                qairt_root,
                desc=f"qairt-converter ({g_name} fp16)",
            )
        dlcs[g_name] = dlc

    base_ref = REPO_ROOT / "models" / "realvis51-inpaint-npu-8elite"
    for soc_key in socs:
        cfg = SOC_CONFIGS[soc_key]
        out_root = REPO_ROOT / "models" / f"realvis51-inpaint-npu-{soc_key}"
        out_root.mkdir(parents=True, exist_ok=True)
        for sub, g_name, _, _, ins, outs in graphs:
            sub_dir = out_root / sub
            compile_context_bin(
                dlcs[g_name], sub_dir, "model", soc_key, scratch, qairt_root, fp16_graph_name=g_name
            )
            write_epcontext_wrapper(sub_dir / "model.onnx", "model.bin", ins, outs)

        if (base_ref / "tokenizer").is_dir() and not (out_root / "tokenizer").exists():
            shutil.copytree(base_ref / "tokenizer", out_root / "tokenizer")
        if (base_ref / "kind.txt").is_file():
            shutil.copy2(base_ref / "kind.txt", out_root / "kind.txt")
        bindx_manifest = {
            "manifest_version": 1,
            "id": f"realvis51-inpaint-npu-{soc_key}",
            "display_name": "RealVis 5.1 Inpaint NPU",
            "modality": "IMAGE_INPAINT",
            "tier": "LARGE",
            "engine": "ORT_QNN_EPCONTEXT",
            "architecture": "sd15_inpaint",
            "soc": cfg["soc_upper"],
            "entry_points": {
                "text_encoder": "text_encoder_npu/model.onnx",
                "unet": "unet/model.onnx",
                "vae_encoder": "vae_encoder_npu/model.onnx",
                "vae_decoder": "vae_decoder_npu/model.onnx",
            },
            "hardware_target": "NPU_HTP",
        }
        (out_root / "bindx.json").write_text(json.dumps(bindx_manifest, indent=2) + "\n", encoding="utf-8")
        print(f"[DONE] realvis51_inpaint -> {out_root}")


def main() -> None:
    parser = argparse.ArgumentParser(description="Batch-convert BindX diffusion packs for multiple Snapdragon SoCs.")
    parser.add_argument("--preset", required=True, choices=["sd15", "dreamshaper8_lcm", "sd21", "realvis51_inpaint"])
    parser.add_argument("--socs", nargs="+", default=["sm8550", "sm8850", "sm8975"], choices=list(SOC_CONFIGS.keys()))
    parser.add_argument("--qairt-sdk", type=Path, default=QAIRT_DEFAULT)
    args = parser.parse_args()

    if args.preset in ("sd15", "dreamshaper8_lcm", "sd21"):
        export_sd15_or_lcm(args.preset, args.socs, args.qairt_sdk)
    else:
        export_realvis51_inpaint(args.socs, args.qairt_sdk)


if __name__ == "__main__":
    main()
