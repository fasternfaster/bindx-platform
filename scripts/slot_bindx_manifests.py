#!/usr/bin/env python3
"""
Standalone CLI & ADB manifest slotting tool for canonical `bindx.json` v1 bundles (GAP-AST-02).

Inspects depth-1 and depth-2 model folders locally (`--dir`) or on a connected Android device
(`--adb`) and creates/upgrades canonical `bindx.json` (`manifest_version: 1`, `engine`,
`modality`, and explicit `entry_points`) for multi-file packs and companion-bearing GGUF folders
without modifying weight binaries or deleting any files.

Usage:
  python scripts/slot_bindx_manifests.py --adb --dry-run
  python scripts/slot_bindx_manifests.py --adb --apply
  python scripts/slot_bindx_manifests.py --adb --check
  python scripts/slot_bindx_manifests.py --dir ./models --apply
"""

from __future__ import annotations

import argparse
import json
import os
import posixpath
import re
import subprocess
import sys
import tempfile
from pathlib import Path
from typing import Any

DEFAULT_REMOTE_DIR = "/sdcard/Documents/LLM Models"
MTP_RE = re.compile(r"(^|[-_.])mtp([-_.]|$)", re.IGNORECASE)


def titleize(name: str) -> str:
    return name.replace("-", " ").replace("_", " ").strip() or name


def infer_stt_tier(total_bytes: int) -> str:
    if total_bytes < 100_000_000:
        return "NANO"
    if total_bytes < 350_000_000:
        return "SMALL"
    if total_bytes < 700_000_000:
        return "MEDIUM"
    return "LARGE"


class LocalBackend:
    def __init__(self, root: Path) -> None:
        self.root = root

    def list_tree(self) -> tuple[list[str], dict[str, int]]:
        dirs: set[str] = set()
        files: dict[str, int] = {}
        if not self.root.is_dir():
            return [], {}
        for dirpath, dirnames, filenames in os.walk(self.root):
            rel_dir = os.path.relpath(dirpath, self.root).replace("\\", "/")
            depth = 0 if rel_dir == "." else rel_dir.count("/") + 1
            if depth > 4:
                dirnames[:] = []
                continue
            if rel_dir != ".":
                dirs.add(rel_dir)
            for fn in filenames:
                rel_file = fn if rel_dir == "." else f"{rel_dir}/{fn}"
                try:
                    files[rel_file] = (Path(dirpath) / fn).stat().st_size
                except OSError:
                    files[rel_file] = 0
        return sorted(dirs), files

    def read_text(self, rel_path: str) -> str | None:
        p = self.root / rel_path
        if not p.is_file():
            return None
        try:
            return p.read_text(encoding="utf-8")
        except OSError:
            return None

    def write_text(self, rel_path: str, content: str) -> None:
        p = self.root / rel_path
        p.write_text(content, encoding="utf-8", newline="\n")


class AdbBackend:
    def __init__(self, remote_root: str) -> None:
        self.remote_root = remote_root.rstrip("/")

    def _run_adb(self, args: list[str]) -> str:
        proc = subprocess.run(
            ["adb", *args],
            capture_output=True,
            text=True,
            encoding="utf-8",
            errors="replace",
            check=True,
        )
        return proc.stdout

    def list_tree(self) -> tuple[list[str], dict[str, int]]:
        # Use find with maxdepth 4 to list dirs and files, then stat/wc-free size parse via ls -laR
        ls_out = self._run_adb(["shell", f'ls -laR "{self.remote_root}"'])
        dirs: set[str] = set()
        files: dict[str, int] = {}
        current_rel = ""
        header_prefix = self.remote_root
        for raw_line in ls_out.splitlines():
            line = raw_line.rstrip("\r\n")
            if not line:
                continue
            if line.endswith(":") and line.startswith(header_prefix):
                full_dir = line[:-1]
                if full_dir == header_prefix:
                    current_rel = ""
                else:
                    current_rel = full_dir[len(header_prefix) + 1 :]
                    dirs.add(current_rel)
                continue
            if line.startswith("total "):
                continue
            if line.startswith("d"):
                # Directory entry under current_rel
                parts = line.split(None, 7)
                if len(parts) >= 8:
                    name = parts[7]
                    if name not in (".", ".."):
                        sub = name if not current_rel else f"{current_rel}/{name}"
                        dirs.add(sub)
                continue
            if line.startswith("-"):
                # Example: -rw-rw---- 1 u0_a324 media_rw 63201294 2026-10-09 18:18 en_US-joe-medium.onnx
                m = re.match(r"^\S+\s+\d+\s+\S+\s+\S+\s+(\d+)\s+\d{4}-\d{2}-\d{2}\s+\d{2}:\d{2}\s+(.+)$", line)
                if m:
                    size = int(m.group(1))
                    name = m.group(2)
                    rel = name if not current_rel else f"{current_rel}/{name}"
                    files[rel] = size
        return sorted(dirs), files

    def read_text(self, rel_path: str) -> str | None:
        remote_path = f"{self.remote_root}/{rel_path}"
        proc = subprocess.run(
            ["adb", "shell", f'cat "{remote_path}"'],
            capture_output=True,
            text=True,
            encoding="utf-8",
            errors="replace",
        )
        if proc.returncode != 0:
            return None
        return proc.stdout

    def write_text(self, rel_path: str, content: str) -> None:
        remote_path = f"{self.remote_root}/{rel_path}"
        fd, tmp_path = tempfile.mkstemp(prefix="bindx_", suffix=".json")
        try:
            with os.fdopen(fd, "w", encoding="utf-8", newline="\n") as f:
                f.write(content)
            subprocess.run(["adb", "push", tmp_path, remote_path], check=True, capture_output=True, text=True)
        finally:
            try:
                os.remove(tmp_path)
            except OSError:
                pass


def parse_json_safe(raw: str | None) -> dict[str, Any]:
    if not raw or not raw.strip():
        return {}
    try:
        val = json.loads(raw)
        return val if isinstance(val, dict) else {}
    except json.JSONDecodeError:
        return {}


def prefer_int8(candidates: list[str]) -> str:
    sorted_cands = sorted(candidates)
    for c in sorted_cands:
        if ".int8.onnx" in c.lower():
            return c
    return sorted_cands[0]


def candidate_pack_dirs(all_dirs: list[str]) -> list[str]:
    """Select depth-1 and depth-2 pack folders, skipping container-only parents."""
    out: list[str] = []
    for d in all_dirs:
        depth = d.count("/") + 1
        if depth <= 2:
            out.append(d)
    return sorted(out)


def classify_and_build_manifest(
    pack_dir: str,
    direct_files: dict[str, int],
    sub_files: dict[str, int],
    backend: Any,
) -> tuple[dict[str, Any] | None, str | None, str | None]:
    """
    Returns (desired_manifest_or_None, warning_or_None, category_or_None).
    """
    direct_names = sorted(direct_files.keys())
    lower_direct = {n.lower(): n for n in direct_names}
    folder_name = posixpath.basename(pack_dir)
    parent_prefix = pack_dir.split("/")[0] if "/" in pack_dir else ""
    existing = parse_json_safe(backend.read_text(f"{pack_dir}/bindx.json"))
    metadata = parse_json_safe(backend.read_text(f"{pack_dir}/metadata.json"))

    # Ignore non-model utility folders (e.g., stt_bench) unless they have weights or bindx.json
    has_weights_or_manifest = bool(existing) or any(
        n.lower().endswith((".onnx", ".onnx.json", ".bin", ".gguf", ".litertlm", ".tflite"))
        or n.lower() in ("tokens.txt", "kind.txt", "genie_config.json", "metadata.json")
        for n in list(direct_names) + list(sub_files.keys())
    )
    if not has_weights_or_manifest:
        # Check if container directory (only subdirectories with files)
        return None, None, None

    # 1. Sherpa-ONNX transducer pack
    enc = [n for n in direct_names if n.lower().endswith(".onnx") and "encoder" in n.lower()]
    dec = [n for n in direct_names if n.lower().endswith(".onnx") and "decoder" in n.lower()]
    joi = [n for n in direct_names if n.lower().endswith(".onnx") and "joiner" in n.lower()]
    tok = lower_direct.get("tokens.txt")
    if tok or (len([x for x in (enc, dec, joi) if x]) >= 2):
        missing = []
        if not enc:
            missing.append("encoder*.onnx")
        if not dec:
            missing.append("decoder*.onnx")
        if not joi:
            missing.append("joiner*.onnx")
        if not tok:
            missing.append("tokens.txt")
        if missing:
            return None, f"incomplete Sherpa pack '{pack_dir}' (missing {', '.join(missing)})", "SHERPA_ONNX"
        total_bytes = sum(direct_files.values())
        doc: dict[str, Any] = dict(existing)
        doc["manifest_version"] = 1
        doc.setdefault("id", folder_name)
        doc.setdefault("display_name", titleize(folder_name))
        doc["modality"] = "STT"
        doc.setdefault("tier", infer_stt_tier(total_bytes))
        doc["engine"] = "SHERPA_ONNX"
        doc["entry_points"] = {
            "encoder": prefer_int8(enc),
            "decoder": prefer_int8(dec),
            "joiner": prefer_int8(joi),
            "tokens": tok,
        }
        return doc, None, "SHERPA_ONNX"

    # 2. EPContext Inpaint pack
    inpaint_paths = {
        "text_encoder": "text_encoder_npu/model.onnx",
        "vae_encoder": "vae_encoder_npu/model.onnx",
        "unet": "unet/model.onnx",
        "vae_decoder": "vae_decoder_npu/model.onnx",
    }
    has_inpaint_hint = (
        lower_direct.get("kind.txt") is not None
        or existing.get("engine", "").upper() == "EPCONTEXT_INPAINT"
        or any(k in sub_files for k in inpaint_paths.values())
    )
    if has_inpaint_hint and (
        lower_direct.get("kind.txt") is not None
        or existing.get("engine", "").upper() == "EPCONTEXT_INPAINT"
        or all(v in sub_files for v in inpaint_paths.values())
    ):
        missing_graphs = [v for v in inpaint_paths.values() if v not in sub_files]
        if missing_graphs:
            return None, f"incomplete EPContext inpaint pack '{pack_dir}' (missing {', '.join(missing_graphs)})", "EPCONTEXT_INPAINT"
        doc = dict(existing)
        doc["manifest_version"] = 1
        doc.setdefault("id", metadata.get("model_id") or folder_name)
        doc.setdefault("display_name", metadata.get("model_name") or titleize(folder_name))
        doc["modality"] = "IMAGE_EDIT"
        doc.setdefault("tier", "MEDIUM")
        doc["engine"] = "EPCONTEXT_INPAINT"
        doc["entry_points"] = inpaint_paths
        return doc, None, "EPCONTEXT_INPAINT"

    # 3. QNN Diffusion pack
    qnn_te = [n for n in direct_names if n.lower().endswith(".bin") and "text_encoder" in n.lower()]
    qnn_unet = [n for n in direct_names if n.lower().endswith(".bin") and "unet" in n.lower()]
    qnn_vae = [
        n
        for n in direct_names
        if n.lower().endswith(".bin") and "vae" in n.lower() and "encoder" not in n.lower()
    ]
    if qnn_te and qnn_unet and qnn_vae:
        doc = dict(existing)
        doc["manifest_version"] = 1
        doc.setdefault("id", metadata.get("model_id") or folder_name)
        doc.setdefault("display_name", metadata.get("model_name") or titleize(folder_name))
        doc["modality"] = "TEXT_TO_IMAGE"
        doc.setdefault("tier", "MEDIUM")
        doc["engine"] = "QNN"
        if metadata.get("architecture") and not doc.get("architecture"):
            doc["architecture"] = metadata["architecture"]
        doc["entry_points"] = {
            "text_encoder": sorted(qnn_te)[0],
            "unet": sorted(qnn_unet)[0],
            "vae": sorted(qnn_vae)[0],
        }
        return doc, None, "QNN"

    # 4. Phonon TTS pack
    if "flow_lm.onnx" in lower_direct and "mimi_decoder.onnx" in lower_direct:
        doc = dict(existing)
        doc["manifest_version"] = 1
        doc.setdefault("id", folder_name)
        doc.setdefault("display_name", titleize(folder_name))
        doc.setdefault("modality", "TTS")
        doc.setdefault("tier", "NANO")
        doc["engine"] = "PHONON_ONNX"
        ep = dict(doc.get("entry_points") or {})
        ep["flow_lm"] = lower_direct["flow_lm.onnx"]
        ep["mimi_decoder"] = lower_direct["mimi_decoder.onnx"]
        if "tokenizer.json" in lower_direct:
            ep["tokenizer"] = lower_direct["tokenizer.json"]
        if "default_voice" not in ep:
            for rel in sorted(sub_files.keys()):
                if rel.lower().startswith("voices/") and rel.lower().endswith((".safetensors", ".bin")):
                    ep["default_voice"] = rel
                    break
        doc["entry_points"] = ep
        return doc, None, "PHONON_ONNX"

    # 5. GenieX pack (genie_config.json + .bin shards)
    if "genie_config.json" in lower_direct:
        genie_cfg = parse_json_safe(backend.read_text(f"{pack_dir}/genie_config.json"))
        ctx_bins = (
            genie_cfg.get("engine", {})
            .get("model", {})
            .get("binary", {})
            .get("ctx-bins", [])
        )
        bins = ctx_bins if isinstance(ctx_bins, list) and ctx_bins else [
            n for n in direct_names if n.lower().endswith(".bin")
        ]
        missing_bins = [b for b in bins if b not in direct_files]
        if not bins or missing_bins:
            return None, f"incomplete GenieX pack '{pack_dir}' (missing {', '.join(missing_bins or ['ctx-bins'])})", "GENIE_QAIRT"
        doc = dict(existing)
        doc["manifest_version"] = 1
        doc.setdefault("id", metadata.get("model_id") or folder_name)
        doc.setdefault("display_name", metadata.get("model_name") or titleize(folder_name))
        doc["modality"] = "TEXT_LLM"
        doc.setdefault("tier", "MEDIUM")
        doc["engine"] = "GENIE_QAIRT"
        ctx_size = genie_cfg.get("dialog", {}).get("context", {}).get("size")
        if isinstance(ctx_size, int) and ctx_size > 0 and not doc.get("context_window"):
            doc["context_window"] = ctx_size
        ep: dict[str, str] = {"config": lower_direct["genie_config.json"]}
        for i, b in enumerate(bins, 1):
            ep[f"part_{i}"] = b
        doc["entry_points"] = ep
        return doc, None, "GENIE_QAIRT"

    # 6. Piper TTS pack (.onnx + .onnx.json)
    onnx_files = [n for n in direct_names if n.lower().endswith(".onnx")]
    onnx_json_files = [n for n in direct_names if n.lower().endswith(".onnx.json")]
    is_piper_candidate = (
        existing.get("engine", "").upper() == "PIPER"
        or bool(onnx_json_files)
        or (parent_prefix.lower() == "piper" and (bool(onnx_files) or bool(onnx_json_files)))
        or (len(onnx_files) == 1 and folder_name.lower().startswith("piper"))
    )
    if is_piper_candidate:
        if not onnx_files:
            return None, f"incomplete Piper folder '{pack_dir}': missing .onnx weight (only {', '.join(direct_names)})", "PIPER"
        model_onnx = sorted(onnx_files)[0]
        stem = model_onnx[: -len(".onnx")]
        matching_cfg = (
            lower_direct.get(f"{model_onnx}.json".lower())
            or lower_direct.get(f"{stem}.json".lower())
            or (sorted(onnx_json_files)[0] if len(onnx_json_files) == 1 else None)
        )
        if not matching_cfg:
            return None, f"incomplete Piper folder '{pack_dir}': has '{model_onnx}' but missing '{model_onnx}.json' config", "PIPER"
        doc = dict(existing)
        doc["manifest_version"] = 1
        default_id = f"piper-{folder_name}" if parent_prefix.lower() == "piper" else folder_name
        doc.setdefault("id", default_id)
        doc.setdefault("display_name", titleize(default_id))
        doc["modality"] = "TTS"
        doc.setdefault("tier", "NANO")
        doc["engine"] = "PIPER"
        doc["entry_points"] = {
            "model": model_onnx,
            "config": matching_cfg,
        }
        return doc, None, "PIPER"

    # 7. LLAMA_CPP folders (companion-bearing OR already carrying a bindx.json needing v1 / entry_points)
    ggufs = [n for n in direct_names if n.lower().endswith(".gguf")]
    mmprojs = [n for n in ggufs if "mmproj" in n.lower()]
    mtps = [n for n in ggufs if "mmproj" not in n.lower() and MTP_RE.search(n)]
    base_ggufs = [n for n in ggufs if n not in mmprojs and n not in mtps]
    if base_ggufs and (mmprojs or mtps or existing):
        if len(base_ggufs) > 1 or len(mmprojs) > 1 or len(mtps) > 1:
            return (
                None,
                f"ambiguous GGUF folder '{pack_dir}': base={base_ggufs} mmproj={mmprojs} mtp={mtps}",
                "LLAMA_CPP",
            )
        doc = dict(existing)
        doc["manifest_version"] = 1
        doc.setdefault("engine", "LLAMA_CPP")
        ep = dict(doc.get("entry_points") or {})
        ep.pop("model", None)
        ep["weights"] = base_ggufs[0]
        if mmprojs:
            ep["mmproj"] = mmprojs[0]
        if mtps:
            ep["draft"] = mtps[0]
        doc["entry_points"] = ep
        return doc, None, "LLAMA_CPP"

    return None, None, None


def run_slot(backend: Any, mode: str) -> int:
    dirs, files = backend.list_tree()
    candidates = candidate_pack_dirs(dirs)

    # Index direct files and nested files for every candidate directory
    created = 0
    updated = 0
    already_ok = 0
    warnings: list[str] = []
    check_failures: list[str] = []

    for d in candidates:
        prefix = f"{d}/"
        direct_files: dict[str, int] = {}
        sub_files: dict[str, int] = {}
        for rel_path, size in files.items():
            if not rel_path.startswith(prefix):
                continue
            rest = rel_path[len(prefix) :]
            if "/" in rest:
                sub_files[rest] = size
            else:
                direct_files[rest] = size

        # Skip container folders (e.g. piper/, LiquidAI/) if they have no direct files and aren't inpaint packs
        if not direct_files and not sub_files:
            continue
        if not direct_files and not any(
            k in sub_files for k in ("text_encoder_npu/model.onnx", "unet/model.onnx")
        ):
            continue

        desired, warn, category = classify_and_build_manifest(d, direct_files, sub_files, backend)
        if warn:
            warnings.append(warn)
        if desired is None:
            continue

        existing_raw = backend.read_text(f"{d}/bindx.json")
        existing = parse_json_safe(existing_raw)
        if existing == desired and existing.get("manifest_version", 0) >= 1:
            already_ok += 1
            continue

        action = "UPDATE" if existing_raw is not None else "CREATE"
        rendered = json.dumps(desired, indent=2, ensure_ascii=False) + "\n"
        if mode == "check":
            check_failures.append(f"{d} ({category}): missing or outdated bindx.json ({action})")
        elif mode == "dry-run":
            ep_keys = list((desired.get("entry_points") or {}).keys())
            print(f"[{action}] {d}/bindx.json ({category}) entry_points={ep_keys}")
            if action == "CREATE":
                created += 1
            else:
                updated += 1
        else:
            backend.write_text(f"{d}/bindx.json", rendered)
            print(f"[WROTE:{action}] {d}/bindx.json ({category})")
            if action == "CREATE":
                created += 1
            else:
                updated += 1

    for w in warnings:
        print(f"[WARN] {w}")

    if mode == "check":
        if check_failures:
            for f in check_failures:
                print(f"[FAIL] {f}")
            print(f"Check failed: {len(check_failures)} pack(s) need slotting, {already_ok} OK.")
            return 1
        print(f"Check passed: {already_ok} pack(s) have canonical bindx.json ({len(warnings)} incomplete pack warning(s)).")
        return 0

    verb = "Would create" if mode == "dry-run" else "Created"
    verb2 = "would update" if mode == "dry-run" else "updated"
    print(f"Summary ({mode}): {verb} {created}, {verb2} {updated}, unchanged {already_ok}, warnings {len(warnings)}.")
    return 0


def main() -> int:
    parser = argparse.ArgumentParser(description="Slot canonical bindx.json manifests across model folders.")
    target = parser.add_mutually_exclusive_group(required=True)
    target.add_argument("--dir", type=Path, help="Local model library root directory.")
    target.add_argument("--adb", action="store_true", help="Target connected ADB device storage.")
    parser.add_argument(
        "--remote-dir",
        default=DEFAULT_REMOTE_DIR,
        help=f"Device directory when using --adb (default: {DEFAULT_REMOTE_DIR}).",
    )
    action = parser.add_mutually_exclusive_group()
    action.add_argument("--dry-run", action="store_true", help="Print planned changes without writing (default).")
    action.add_argument("--apply", action="store_true", help="Write bindx.json files.")
    action.add_argument("--check", action="store_true", help="Exit 1 if any complete pack lacks canonical bindx.json.")
    args = parser.parse_args()

    mode = "apply" if args.apply else ("check" if args.check else "dry-run")
    backend = AdbBackend(args.remote_dir) if args.adb else LocalBackend(args.dir)
    return run_slot(backend, mode)


if __name__ == "__main__":
    sys.exit(main())
