#!/usr/bin/env python3
"""Convert SDXS-512 ONNX models to Qualcomm QNN context binaries for Hexagon HTP."""

import argparse
import os
import sys
import time
import shutil
import subprocess
import re
import json
from pathlib import Path
import numpy as np

# Map SoC to HTP architecture override index
SOC_MODEL_MAP = {
    "sm8975": 103,   # Snapdragon 8 Elite Extreme Gen 6 (HTP v85)
    "sm8850": 87,    # Snapdragon 8 Elite Gen 5 (HTP v81)
    "sm8750": 69,    # Snapdragon 8 Elite (HTP v79)
    "sm8650": 57,    # Snapdragon 8 Gen 3 (HTP v75)
    "sm8550": 43,    # Snapdragon 8 Gen 2 (HTP v73)
    "sm8450": 36,    # Snapdragon 8 Gen 1 (HTP v69)
    "sc8380xp": 60,  # Snapdragon X Elite (HTP v73)
}

def load_dotenv(env_file: Path) -> None:
    """Load key-value pairs from .env into os.environ if not already set."""
    if not env_file.is_file():
        return
    with open(env_file, "r", encoding="utf-8") as f:
        for line in f:
            line = line.strip()
            if not line or line.startswith("#") or "=" not in line:
                continue
            k, v = line.split("=", 1)
            k, v = k.strip(), v.strip().strip('"').strip("'")
            if k and k not in os.environ:
                os.environ[k] = v

def resolve_qairt_root(cli_path=None):
    if cli_path and Path(cli_path).exists():
        return Path(cli_path)
    env_path = os.environ.get("QAIRT_SDK_ROOT")
    if env_path and Path(env_path).exists():
        return Path(env_path)
    # Check default download location if on developer machine
    user_home = Path(os.environ.get("USERPROFILE", os.path.expanduser("~")))
    candidates = list((user_home / "Downloads").glob("**/qairt/*.*.*.*"))
    if candidates and candidates[0].is_dir():
        return candidates[0]
    print("ERROR: Qualcomm AI Runtime SDK not found.", file=sys.stderr)
    print("Please set the QAIRT_SDK_ROOT environment variable:", file=sys.stderr)
    print("  $env:QAIRT_SDK_ROOT = 'C:\\path\\to\\qualcomm\\qairt\\<version>'", file=sys.stderr)
    sys.exit(1)

def run_cmd(cmd, bin_dir, lib_dir, qairt_root, desc="Command"):
    print(f"\n>>> Running {desc}:")
    print(" ".join(cmd) if isinstance(cmd, list) else cmd)
    env = os.environ.copy()
    env["QAIRT_SDK_ROOT"] = str(qairt_root)
    env["QNN_SDK_ROOT"] = str(qairt_root)
    env["PYTHONIOENCODING"] = "utf-8"
    env["PYTHONUTF8"] = "1"
    env["PATH"] = f"{bin_dir};{lib_dir};" + env.get("PATH", "")
    env["PYTHONPATH"] = f"{qairt_root / 'lib' / 'python'};" + env.get("PYTHONPATH", "")

    t0 = time.time()
    res = subprocess.run(cmd, env=env, shell=False, capture_output=True, text=True)
    elapsed = time.time() - t0

    if res.returncode != 0:
        print(f"[ERROR] {desc} failed (code {res.returncode}) after {elapsed:.2f}s:")
        print("STDOUT:", res.stdout)
        print("STDERR:", res.stderr)
        raise RuntimeError(f"{desc} failed with exit code {res.returncode}")
    else:
        print(f"[OK] {desc} succeeded in {elapsed:.2f}s")
        if res.stdout:
            lines = res.stdout.strip().split("\n")
            summary = "\n".join(lines[-8:] if len(lines) > 8 else lines)
            print("Output summary:\n" + summary)
    return res

DLC_ENCODING_RE = re.compile(
    r"([^\s|][^|]*?) encoding : bitwidth (\d+), min ([-+\d.eE]+), max ([-+\d.eE]+), "
    r"scale ([-+\d.eE]+), offset ([-+\d.eE]+)"
)


def parse_dlc_encodings(dlc_info_text):
    """Tensor encodings from `qairt-dlc-info` text, keyed by tensor name.

    Each one sits in the table's last column as
    `<tensor> encoding : bitwidth 16, min -7.93, max 7.13, scale 0.000229883066, offset -34496.0`.
    QNN offset is -zero_point.
    """
    encs = {}
    for m in DLC_ENCODING_RE.finditer(dlc_info_text):
        name = m.group(1).strip()
        encs.setdefault(name, {
            "scale": float(m.group(5)),
            "zero_point": -int(round(float(m.group(6)))),
            "bitwidth": int(m.group(2)),
        })
    return encs


def extract_encodings(dlc_path, bin_dir, lib_dir, qairt_root, required):
    """Encodings for the `required` tensors of a quantized DLC; raises when any is missing."""
    env = os.environ.copy()
    env["PYTHONUTF8"] = "1"
    env["PATH"] = f"{bin_dir};{lib_dir};" + env.get("PATH", "")
    env["PYTHONPATH"] = f"{qairt_root / 'lib' / 'python'};" + env.get("PYTHONPATH", "")
    res = subprocess.run([sys.executable, str(bin_dir / "qairt-dlc-info"), "-i", str(dlc_path)],
                         env=env, capture_output=True, text=True)
    if res.returncode != 0:
        raise RuntimeError(f"qairt-dlc-info failed for {dlc_path}: {(res.stderr or res.stdout).strip()[-400:]}")
    encs = parse_dlc_encodings(res.stdout)
    missing = [t for t in required if t not in encs]
    if missing:
        raise RuntimeError(f"{dlc_path.name}: no encoding for {missing} in qairt-dlc-info output")
    return {t: {"scale": encs[t]["scale"], "zero_point": encs[t]["zero_point"]} for t in required}


CLIP_MASK_FLOOR = -1.0e4


def clamp_clip_causal_mask(src_onnx, dst_onnx):
    """Clamp CLIP's causal-mask fill (torch.finfo.min, ~-3.4e38) to CLIP_MASK_FLOOR.

    With 16-bit activations the huge mask constant wrecks the quantization range of the
    attention-mask add, so every token after <|startoftext|> attends to garbage on HTP
    (word-token cosine ~0.1 vs float). -1e4 still yields exp() == 0 in softmax.
    """
    import onnx
    from onnx import numpy_helper
    model = onnx.load(str(src_onnx))
    patched = 0
    for node in model.graph.node:
        if node.op_type not in ("Constant", "ConstantOfShape"):
            continue
        for attr in node.attribute:
            if attr.type != onnx.AttributeProto.TENSOR:
                continue
            arr = numpy_helper.to_array(attr.t)
            if arr.dtype.kind == "f" and arr.size and arr.min() < CLIP_MASK_FLOOR:
                arr = np.maximum(arr, CLIP_MASK_FLOOR).astype(arr.dtype)
                attr.t.CopyFrom(numpy_helper.from_array(arr, attr.t.name))
                patched += 1
    for init in model.graph.initializer:
        arr = numpy_helper.to_array(init)
        if arr.dtype.kind == "f" and arr.size and arr.min() < CLIP_MASK_FLOOR:
            init.CopyFrom(numpy_helper.from_array(np.maximum(arr, CLIP_MASK_FLOOR).astype(arr.dtype), init.name))
            patched += 1
    if patched == 0:
        raise RuntimeError(f"No causal-mask constant below {CLIP_MASK_FLOOR} found in {src_onnx}")
    onnx.save(model, str(dst_onnx))
    print(f"[mask] Clamped {patched} causal-mask constant(s) to {CLIP_MASK_FLOOR}: {dst_onnx.name}")
    return dst_onnx


def convert_model(name, onnx_file, shape_args, calib_list, build_dir, bin_dir, lib_dir, qairt_root,
                  soc="sm8750", act_bw=16, weight_bw=8, force=False):
    print(f"\n=======================================================")
    print(f" Converting: {name} (ONNX -> DLC -> Quant -> Context Bin)")
    print(f"=======================================================")

    dlc_float = build_dir / f"{name}_float.dlc"
    dlc_quant = build_dir / f"{name}_quant.dlc"
    bin_file = build_dir / f"{name}.bin"

    # Check if target binary already generated
    candidate_bins = [
        build_dir / f"{name}.bin.{soc.upper()}.bin",
        build_dir / f"{name}.bin.{soc.upper()}",
        bin_file
    ]
    if not force:
        for cand in candidate_bins:
            if cand.is_file() and cand.stat().st_size > 0:
                print(f"[SKIP] Binary already exists: {cand.name} ({cand.stat().st_size / (1024*1024):.2f} MB)")
                return cand
    else:
        if dlc_quant.exists():
            dlc_quant.unlink()
        for cand in candidate_bins:
            if cand.exists():
                cand.unlink()

    # 1. qairt-converter (ONNX -> DLC)
    if not dlc_float.exists() or dlc_float.stat().st_size == 0:
        cmd_convert = [
            sys.executable,
            str(bin_dir / "qairt-converter"),
            "-i", str(onnx_file),
            "-o", str(dlc_float),
            "--target_backend", "HTP"
        ] + shape_args
        run_cmd(cmd_convert, bin_dir, lib_dir, qairt_root, desc=f"qairt-converter ({name})")
    else:
        print(f"[SKIP] Float DLC already exists: {dlc_float} ({dlc_float.stat().st_size / (1024*1024):.1f} MB)")

    # 2. qairt-quantizer (DLC -> Quantized DLC)
    if force or not dlc_quant.exists() or dlc_quant.stat().st_size == 0:
        cmd_quant = [
            sys.executable,
            str(bin_dir / "qairt-quantizer"),
            "--input_dlc", str(dlc_float),
            "--output_dlc", str(dlc_quant),
            "--input_list", str(calib_list),
            "--act_bitwidth", str(act_bw),
            "--weights_bitwidth", str(weight_bw),
            "--target_backend", "HTP",
            "--use_native_input_files"
        ]
        run_cmd(cmd_quant, bin_dir, lib_dir, qairt_root, desc=f"qairt-quantizer ({name} W{weight_bw}A{act_bw})")
    else:
        print(f"[SKIP] Quantized DLC already exists: {dlc_quant} ({dlc_quant.stat().st_size / (1024*1024):.1f} MB)")

    # 3. qnn-context-binary-generator.exe (Quantized DLC -> Hexagon HTP context binary)
    soc_model_val = SOC_MODEL_MAP.get(soc.lower(), 85)
    cmd_ctx = [
        str(bin_dir / "qnn-context-binary-generator.exe"),
        f"--backend={lib_dir / 'QnnHtp.dll'}",
        f"--backend_extensions_lib_path={lib_dir / 'QnnHtpNetRunExtensions.dll'}",
        f"--dlc_path={dlc_quant}",
        f"--output_dir={build_dir}",
        f"--binary_file={bin_file}",
        f"--htp_socs={soc}",
        f"--soc_model={soc_model_val}"
    ]
    run_cmd(cmd_ctx, bin_dir, lib_dir, qairt_root, desc=f"qnn-context-binary-generator ({name}.bin)")

    target_bin = None
    for cand in candidate_bins:
        if cand.is_file() and cand.stat().st_size > 0:
            target_bin = cand
            break

    if target_bin is None:
        raise FileNotFoundError(f"Generated binary not found for {name} among {candidate_bins}")

    print(f"[DONE] Generated {target_bin.name} ({target_bin.stat().st_size / (1024*1024):.2f} MB)")
    return target_bin


CLIP_TOKENS = 77
# (dsp_arch, QNN soc_model) for fp16 context binaries; matches the HTP simulator config.
HTP_FP16_DEVICE = {
    "sm8750": ("v79", 69),
    "sm8850": ("v81", 87),
    "sm8975": ("v85", 103),
}


def write_epcontext_wrapper(onnx_path, bin_name, inputs, outputs):
    """Write a minimal EPContext ONNX wrapper (embed_mode 0) for a QNN context binary next to it.

    inputs / outputs: lists of (name, onnx TensorProto elem type, shape). Names must match the
    graph's tensor names inside the context binary; ORT's QNN EP binds them by name.
    """
    import onnx
    from onnx import helper
    node = helper.make_node("EPContext", [n for n, _, _ in inputs], [n for n, _, _ in outputs],
                            name="QNNContext", domain="com.microsoft",
                            embed_mode=0, ep_cache_context=f"./{bin_name}", source="QNN")
    vi = lambda specs: [helper.make_tensor_value_info(n, t, s) for n, t, s in specs]
    graph = helper.make_graph([node], "qnn-onnx-model", vi(inputs), vi(outputs))
    model = helper.make_model(graph, opset_imports=[helper.make_opsetid("", 13), helper.make_opsetid("com.microsoft", 1)],
                              producer_name="bindx convert_sdxs_to_qnn")
    model.ir_version = 9
    onnx.save(model, str(onnx_path))


def export_clip_text_encoder(hf_text_encoder_dir, onnx_out):
    """Export a diffusers CLIP-L text encoder to ONNX: tokens int32 [1,77] -> last_hidden_state fp32 [1,77,768]."""
    import torch
    from transformers import CLIPTextModel

    class Wrap(torch.nn.Module):
        def __init__(self, m):
            super().__init__()
            self.m = m

        def forward(self, tokens):
            return self.m(input_ids=tokens.long()).last_hidden_state

    model = CLIPTextModel.from_pretrained(str(hf_text_encoder_dir), torch_dtype=torch.float32).eval()
    dummy = torch.zeros((1, CLIP_TOKENS), dtype=torch.int32)
    with torch.no_grad():
        torch.onnx.export(Wrap(model), (dummy,), str(onnx_out), input_names=["tokens"],
                          output_names=["last_hidden_state"], opset_version=17, dynamo=False)
    return onnx_out


def convert_clip_text_encoder_fp16(hf_text_encoder_dir, out_dir, build_dir, qairt_root, soc="sm8750"):
    """CLIP-L text encoder -> fp16 HTP context binary + EPContext wrapper in out_dir (model.onnx + model.bin).

    fp32 IO is preserved; the graph runs in fp16. The causal mask is clamped first (see
    clamp_clip_causal_mask), which also keeps it finite in fp16.
    """
    import onnx
    bin_dir = qairt_root / "bin" / "x86_64-windows-msvc"
    lib_dir = qairt_root / "lib" / "x86_64-windows-msvc"
    build_dir.mkdir(parents=True, exist_ok=True)
    out_dir.mkdir(parents=True, exist_ok=True)
    raw = export_clip_text_encoder(hf_text_encoder_dir, build_dir / "clip_te.onnx")
    masked = clamp_clip_causal_mask(raw, build_dir / "clip_te_masked.onnx")
    dlc = build_dir / "clip_te_fp16.dlc"
    run_cmd([sys.executable, str(bin_dir / "qairt-converter"), "-i", str(masked), "-o", str(dlc),
             "--target_backend", "HTP", "-s", "tokens", f"1,{CLIP_TOKENS}",
             "--float_bitwidth", "16", "--preserve_io_datatype"],
            bin_dir, lib_dir, qairt_root, desc="qairt-converter (text encoder fp16)")
    # fp16 needs the v79 device in the backend config; --htp_socs/--soc_model alone fail op validation
    # with "The SocModel doesn't support FP16".
    dsp_arch, soc_model = HTP_FP16_DEVICE.get(soc.lower(), ("v79", 69))
    htp_cfg = build_dir / "htp_fp16.json"
    htp_cfg.write_text(json.dumps({"graphs": [{"graph_names": ["clip_te_fp16"], "fp16_relaxed_precision": 1, "O": 3}],
                                   "devices": [{"soc_model": soc_model, "dsp_arch": dsp_arch}]}))
    ctx_cfg = build_dir / "ctx_fp16.json"
    ctx_cfg.write_text(json.dumps({"backend_extensions": {
        "shared_library_path": str(lib_dir / "QnnHtpNetRunExtensions.dll"), "config_file_path": str(htp_cfg)}}))
    run_cmd([str(bin_dir / "qnn-context-binary-generator.exe"),
             f"--backend={lib_dir / 'QnnHtp.dll'}",
             f"--dlc_path={dlc}", f"--output_dir={build_dir}", "--binary_file=clip_te_fp16",
             f"--config_file={ctx_cfg}"],
            bin_dir, lib_dir, qairt_root, desc="qnn-context-binary-generator (text encoder fp16)")
    produced = [p for p in build_dir.glob("clip_te_fp16*.bin") if p.stat().st_size > 0]
    if not produced:
        raise FileNotFoundError(f"no clip_te_fp16 context binary in {build_dir}")
    target = out_dir / "model.bin"
    shutil.move(str(produced[0]), str(target))
    write_epcontext_wrapper(out_dir / "model.onnx", "model.bin",
                            [("tokens", onnx.TensorProto.INT32, [1, CLIP_TOKENS])],
                            [("last_hidden_state", onnx.TensorProto.FLOAT, [1, CLIP_TOKENS, 768])])
    print(f"[DONE] fp16 text encoder EPContext: {out_dir} ({target.stat().st_size / (1024 * 1024):.1f} MB)")
    return out_dir


def main():
    repo_root = Path(__file__).resolve().parent.parent if Path(__file__).resolve().parent.name == "scripts" else Path(__file__).resolve().parent
    load_dotenv(repo_root / ".env")

    parser = argparse.ArgumentParser(description="Convert SDXS-512 ONNX to Qualcomm QNN context binaries.")
    parser.add_argument("--soc", type=str, default=os.environ.get("TARGET_SOC", "sm8750"),
                        help="Target Qualcomm SoC identifier (e.g., sm8750, sm8650, sm8550). Default: sm8750.")
    parser.add_argument("--keep-build", action="store_true", default=False,
                        help="Keep intermediate qnn-build directory after successful deployment. (Default: False, cleans up).")
    parser.add_argument("--force", action="store_true", default=False,
                        help="Force re-quantization and context binary generation even if outputs already exist.")
    parser.add_argument("--metadata-only", action="store_true", default=False,
                        help="Only rewrite metadata.json from the quantized DLCs already in qnn-build.")
    parser.add_argument("--qairt-sdk", type=Path, default=None,
                        help="Path to Qualcomm QAIRT SDK root directory (defaults to $QAIRT_SDK_ROOT).")
    parser.add_argument("--clip-fp16", type=Path, default=None,
                        help="Only convert this diffusers CLIP-L text_encoder folder to an fp16 EPContext graph (model.onnx + model.bin).")
    parser.add_argument("--out-dir", type=Path, default=None,
                        help="Output folder for --clip-fp16, e.g. models/<model>/text_encoder_npu.")
    parser.add_argument("--build-dir", type=Path, default=None,
                        help="Scratch folder for --clip-fp16 (default: a temp folder, removed afterwards).")
    args = parser.parse_args()

    if args.clip_fp16:
        if args.out_dir is None:
            parser.error("--clip-fp16 needs --out-dir")
        import tempfile
        qairt_root = resolve_qairt_root(args.qairt_sdk)
        scratch = args.build_dir or Path(tempfile.mkdtemp(prefix="clip_fp16_"))
        try:
            convert_clip_text_encoder_fp16(args.clip_fp16, args.out_dir, scratch, qairt_root, soc=args.soc)
        finally:
            if args.build_dir is None and not args.keep_build:
                shutil.rmtree(scratch, ignore_errors=True)
        return

    repo_root = Path(__file__).resolve().parent.parent if Path(__file__).resolve().parent.name == "scripts" else Path(__file__).resolve().parent
    onnx_dir = repo_root / "onnx-export" / "sdxs-512-dreamshaper"
    build_dir = repo_root / "qnn-build"
    soc_folder_name = "snapdragon_8_elite" if args.soc in ("sm8750", "snapdragon_8_elite") else args.soc
    final_model_dir = repo_root / "models" / f"sdxs_512-qnn_context_binary-w8a16-qualcomm_{soc_folder_name}"

    if args.metadata_only:
        qairt_root = resolve_qairt_root(args.qairt_sdk)
        write_metadata(final_model_dir, build_dir, qairt_root / "bin" / "x86_64-windows-msvc",
                       qairt_root / "lib" / "x86_64-windows-msvc", qairt_root)
        return

    if not onnx_dir.exists():
        print(f"ERROR: ONNX export directory not found: {onnx_dir}", file=sys.stderr)
        print("Please export the ONNX models first before running conversion.", file=sys.stderr)
        sys.exit(1)

    qairt_root = resolve_qairt_root(args.qairt_sdk)
    bin_dir = qairt_root / "bin" / "x86_64-windows-msvc"
    lib_dir = qairt_root / "lib" / "x86_64-windows-msvc"

    build_dir.mkdir(parents=True, exist_ok=True)
    final_model_dir.mkdir(parents=True, exist_ok=True)

    # -------------------------------------------------------------
    # Step A: Generate Calibration Data
    # -------------------------------------------------------------
    print("Generating calibration datasets for VAE, Text Encoder, and UNet...")
    calib_root = build_dir / "calibration"
    calib_root.mkdir(parents=True, exist_ok=True)

    from transformers import CLIPTokenizer
    import onnxruntime as ort
    import math

    # 1. Text Encoder Calibration
    calib_te_dir = calib_root / "text_encoder"
    calib_te_dir.mkdir(parents=True, exist_ok=True)
    tokenizer_dir = repo_root / "models" / "sdxs-512-dreamshaper" / "tokenizer"
    tokenizer = CLIPTokenizer.from_pretrained(str(tokenizer_dir), local_files_only=True)
    sample_prompts = [
        "a close-up picture of an old man standing in the rain",
        "a young woman in a summer dress walking in the rain",
        "a majestic eagle flying over mountains",
        "a neon cyberpunk city at night with flying cars",
        "photorealistic portrait of a happy smiling child in daylight",
        "a photo of a cute cat sitting on a wooden bench",
        "a scenic landscape of a misty forest at sunrise",
        "a vibrant bowl of ramen with pork and boiled egg"
    ]
    te_lines = []
    tokens_list = []
    for i, pr in enumerate(sample_prompts):
        tok_ids = tokenizer(pr, padding="max_length", max_length=77, truncation=True, return_tensors="np").input_ids.astype(np.int32)
        tokens_list.append(tok_ids)
        p = calib_te_dir / f"tokens_{i}.raw"
        tok_ids.tofile(p)
        te_lines.append(f"tokens:={p}")
    te_list = calib_te_dir / "input_list.txt"
    te_list.write_text("\n".join(te_lines))

    # 2. UNet Calibration (4-byte int32 timestep, real text embeddings, random Gaussian noise latents)
    calib_unet_dir = calib_root / "unet"
    calib_unet_dir.mkdir(parents=True, exist_ok=True)
    print("  -> Generating real text embeddings via text_encoder.onnx...")
    te_onnx = clamp_clip_causal_mask(onnx_dir / "text_encoder.onnx", build_dir / "text_encoder_masked.onnx")
    te_sess = ort.InferenceSession(str(te_onnx))
    unet_lines = []
    unet_embs = []
    unet_lats = []
    np.random.seed(42)
    for i, tok_ids in enumerate(tokens_list):
        p_ts = calib_unet_dir / f"timestep_{i}.raw"
        np.array([999], dtype=np.int32).tofile(p_ts)

        p_lat = calib_unet_dir / f"latent_{i}.raw"
        lat = np.random.randn(1, 4, 64, 64).astype(np.float32)
        lat.tofile(p_lat)
        unet_lats.append(lat)

        p_emb = calib_unet_dir / f"text_emb_{i}.raw"
        emb = te_sess.run(None, {"tokens": tok_ids})[0].astype(np.float32)
        emb.tofile(p_emb)
        unet_embs.append(emb)

        unet_lines.append(f"timestep:={p_ts} latent:={p_lat} text_emb:={p_emb}")
    unet_list = calib_unet_dir / "input_list.txt"
    unet_list.write_text("\n".join(unet_lines))

    # 3. VAE Calibration (realistic denoised pred_x0 latents from UNet simulation)
    calib_vae_dir = calib_root / "vae"
    calib_vae_dir.mkdir(parents=True, exist_ok=True)
    print("  -> Generating realistic denoised latents via unet.onnx...")
    unet_sess = ort.InferenceSession(str(onnx_dir / "unet.onnx"))
    a_t = 0.0046600946
    sqrt_a = math.sqrt(a_t)
    sqrt_1m_a = math.sqrt(1.0 - a_t)
    vae_lines = []
    for i in range(len(sample_prompts)):
        u_out = unet_sess.run(None, {"timestep": np.array([999], dtype=np.int64), "latent": unet_lats[i], "text_emb": unet_embs[i]})[0]
        pred_x0 = ((unet_lats[i] - sqrt_1m_a * u_out) / sqrt_a).astype(np.float32)
        p = calib_vae_dir / f"latent_{i}.raw"
        pred_x0.tofile(p)
        vae_lines.append(f"latent:={p}")
    vae_list = calib_vae_dir / "input_list.txt"
    vae_list.write_text("\n".join(vae_lines))
    print("[Calibration datasets ready with realistic activation distributions]")

    # -------------------------------------------------------------
    # Step B: Convert and Quantize Components
    # -------------------------------------------------------------
    vae_bin = convert_model(
        "vae", onnx_dir / "vae.onnx",
        ["-s", "latent", "1,4,64,64"],
        vae_list, build_dir, bin_dir, lib_dir, qairt_root, soc=args.soc, force=args.force
    )

    te_bin = convert_model(
        "text_encoder", te_onnx,
        ["-s", "tokens", "1,77"],
        te_list, build_dir, bin_dir, lib_dir, qairt_root, soc=args.soc, force=args.force
    )

    unet_bin = convert_model(
        "unet", onnx_dir / "unet.onnx",
        ["-s", "timestep", "1", "-s", "latent", "1,4,64,64", "-s", "text_emb", "1,77,768"],
        unet_list, build_dir, bin_dir, lib_dir, qairt_root, soc=args.soc, force=args.force
    )

    # -------------------------------------------------------------
    # Step C: Deploy to Final Models Directory & Write metadata.json
    # -------------------------------------------------------------
    print(f"\nDeploying binaries to {final_model_dir}...")
    shutil.copy(vae_bin, final_model_dir / "vae.bin")
    shutil.copy(te_bin, final_model_dir / "text_encoder.bin")
    shutil.copy(unet_bin, final_model_dir / "unet.bin")

    write_metadata(final_model_dir, build_dir, bin_dir, lib_dir, qairt_root)

    # Clean up intermediate build folder unless explicitly requested to keep
    if not args.keep_build:
        print(f"\nCleaning up intermediate build directory: {build_dir}...")
        shutil.rmtree(build_dir, ignore_errors=True)
        print("[OK] Intermediate build directory cleaned up successfully.")

    print("\n[ALL STEPS COMPLETED SUCCESSFULLY!]")


def write_metadata(final_model_dir, build_dir, bin_dir, lib_dir, qairt_root):
    """Writes metadata.json with the I/O encodings read from the quantized DLCs."""
    te_encs = extract_encodings(build_dir / "text_encoder_quant.dlc", bin_dir, lib_dir, qairt_root, ["text_embedding"])
    unet_encs = extract_encodings(build_dir / "unet_quant.dlc", bin_dir, lib_dir, qairt_root,
                                  ["latent", "text_emb", "output_latent"])
    vae_encs = extract_encodings(build_dir / "vae_quant.dlc", bin_dir, lib_dir, qairt_root, ["latent", "image"])

    te_out_quant = te_encs["text_embedding"]
    unet_lat_quant = unet_encs["latent"]
    unet_emb_quant = unet_encs["text_emb"]
    unet_out_quant = unet_encs["output_latent"]
    vae_lat_quant = vae_encs["latent"]
    vae_img_quant = vae_encs["image"]

    metadata = {
        "model_id": "sdxs_512_dreamshaper",
        "model_name": "SDXS-512-DreamShaper",
        "runtime": "qnn_context_binary",
        "precision": "w8a16",
        "architecture": "sdxs_1step",
        "tool_versions": {
            "qairt": "2.50.0.260828221209"
        },
        "model_files": {
            "text_encoder.bin": {
                "inputs": {
                    "tokens": { "shape": [1, 77], "dtype": "int32" }
                },
                "outputs": {
                    "text_embedding": {
                        "shape": [1, 77, 768], "dtype": "uint16",
                        "quantization_parameters": { "scale": te_out_quant["scale"], "zero_point": te_out_quant["zero_point"] }
                    }
                }
            },
            "unet.bin": {
                "inputs": {
                    "timestep": { "shape": [1], "dtype": "int32" },
                    "latent": {
                        "shape": [1, 4, 64, 64], "dtype": "uint16",
                        "quantization_parameters": { "scale": unet_lat_quant["scale"], "zero_point": unet_lat_quant["zero_point"] }
                    },
                    "text_emb": {
                        "shape": [1, 77, 768], "dtype": "uint16",
                        "quantization_parameters": { "scale": unet_emb_quant["scale"], "zero_point": unet_emb_quant["zero_point"] }
                    }
                },
                "outputs": {
                    "output_latent": {
                        "shape": [1, 4, 64, 64], "dtype": "uint16",
                        "quantization_parameters": { "scale": unet_out_quant["scale"], "zero_point": unet_out_quant["zero_point"] }
                    }
                }
            },
            "vae.bin": {
                "inputs": {
                    "latent": {
                        "shape": [1, 4, 64, 64], "dtype": "uint16",
                        "quantization_parameters": { "scale": vae_lat_quant["scale"], "zero_point": vae_lat_quant["zero_point"] }
                    }
                },
                "outputs": {
                    "image": {
                        "shape": [1, 3, 512, 512], "dtype": "uint16",
                        "quantization_parameters": { "scale": vae_img_quant["scale"], "zero_point": vae_img_quant["zero_point"] }
                    }
                }
            }
        },
        "chipset_attributes": {
            "aliases": [
                "qualcomm-snapdragon-8-elite-for-galaxy",
                "sm8750-ac",
                "sm8750"
            ],
            "marketing_name": "qualcomm-snapdragon-8-elite-for-galaxy",
            "world": "Mobile",
            "supports_fp16": True,
            "htp_version": 79,
            "soc_model": 69,
            "reference_device": "Samsung Galaxy S25 (Family)",
            "supports_weight_sharing": True,
            "name": "qualcomm-snapdragon-8-elite-for-galaxy"
        },
        "use_case": "Image Generation"
    }
    (final_model_dir / "metadata.json").write_text(json.dumps(metadata, indent=4))
    print(f"Generated metadata.json in {final_model_dir}")

if __name__ == "__main__":
    main()
