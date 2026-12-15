#!/usr/bin/env python3
"""
Export Gradium Phonon checkpoints (safetensors + config.json) to BindX ONNX packs.

Supports:
- gradium/phonon-13.3m-en (drifting flow head, speaker_wavs, 12L compact Mimi)
- gradium/phonon-6.8m-en (drifting flow head, speaker_wavs, 12L compact Mimi)
- gradium/phonon-4.5m-en-9voices (lsd flow head, voice_name LUT, 12L compact Mimi)
- gradium/phonon-31m-en (lsd flow head, speaker_wavs, 2L Mimi)

Usage:
  uv run --with torch --with onnx --with onnxruntime --with safetensors \
    --with huggingface_hub --with numpy --with scipy --with soundfile \
    python scripts/export_phonon_onnx.py --repo gradium/phonon-13.3m-en --out models/phonon-13.3m-en
"""

import argparse
import json
import math
import os
import shutil
import time
import wave
from pathlib import Path
from typing import Dict, List, Optional, Tuple

import numpy as np
import onnx
import onnxruntime as ort
import torch
import torch.nn as nn
import torch.nn.functional as F
from huggingface_hub import hf_hub_download
from safetensors.torch import load_file


# ---------------------------------------------------------------------------
# Voice metadata for closed-voice checkpoints
# ---------------------------------------------------------------------------
VOICE_ID_DISPLAY_NAMES = {
    "4rdlkbxRv4m3UQTW.ba7a5a45@300": "Tilly (Female UK)",
    "CF0NgaMwHMMrHZn0.ba7a5a45@300": "Reuben (Male UK)",
    "6MFfc37kq0sBjBjy.ba7a5a45@300": "Sterling (Male US)",
    "_6Aslh2DxfmnRLmP.ba7a5a45@300": "Russell (Male US)",
    "dME3IWyZBvmh1n1q.ba7a5a45@300": "Toby (Male UK)",
    "4SZHfMpw-p46Ywgs.ba7a5a45@300": "Harper (Female US)",
    "Bla6SbVMczYnOhfK.ba7a5a45@300": "Marlowe (Female US)",
    "D6COLz20Hw7uh3UK.ba7a5a45@300": "Brooklyn (Female US)",
    "GgfEkEJtxZR7gnpy.ba7a5a45@300": "Freya (Female UK)",
}


# ---------------------------------------------------------------------------
# Math helpers matching gradium-ai/xn-ptts
# ---------------------------------------------------------------------------
def apply_rope_interleaved(
    q: torch.Tensor, k: torch.Tensor, offset: torch.Tensor, max_period: float
) -> Tuple[torch.Tensor, torch.Tensor]:
    """
    Interleaved RoPE matching xn::rope_i:
      inv_freq[i] = 1.0 / max_period^(i / half_dim)  for i in 0..half_dim
      pairs are (2*i, 2*i + 1).
    q, k: [B, H, T, D]
    offset: scalar tensor or [1] int64 tensor
    """
    t = q.shape[2]
    d = q.shape[3]
    half = d // 2
    idx = torch.arange(half, device=q.device, dtype=torch.float32)
    inv_freq = 1.0 / (max_period ** (idx / float(half)))  # [half]
    off_f = offset.to(torch.float32).reshape(()) if isinstance(offset, torch.Tensor) else float(offset)
    pos = torch.arange(t, device=q.device, dtype=torch.float32) + off_f
    angles = pos.unsqueeze(1) * inv_freq.unsqueeze(0)  # [T, half]
    cos = torch.cos(angles).view(1, 1, t, half)
    sin = torch.sin(angles).view(1, 1, t, half)

    def _rot(x: torch.Tensor) -> torch.Tensor:
        x_even = x[..., 0::2]
        x_odd = x[..., 1::2]
        out_even = x_even * cos - x_odd * sin
        out_odd = x_even * sin + x_odd * cos
        return torch.stack((out_even, out_odd), dim=-1).flatten(-2)

    return _rot(q), _rot(k)


def sin_embedding_1d(value: torch.Tensor, dim: int, max_period: float) -> torch.Tensor:
    """
    Continuous conditioner sinusoidal embedding (conditioners.rs::sin_embedding):
      phases[i] = position / max_period^(i / (half - 1))
      out = [cos(phases), sin(phases)] -> [B, 1, dim]
    """
    half = dim // 2
    idx = torch.arange(half, device=value.device, dtype=torch.float32)
    freqs = 1.0 / (max_period ** (idx / float(half - 1)))
    phases = value.to(torch.float32).view(-1, 1, 1) * freqs.view(1, 1, half)
    return torch.cat([torch.cos(phases), torch.sin(phases)], dim=-1)


# ---------------------------------------------------------------------------
# Flow-LM PyTorch Module
# ---------------------------------------------------------------------------
class FlowLMAttention(nn.Module):
    def __init__(self, d_model: int, num_heads: int, max_period: float):
        super().__init__()
        self.d_model = d_model
        self.num_heads = num_heads
        self.head_dim = d_model // num_heads
        self.max_period = max_period
        self.in_proj = nn.Linear(d_model, 3 * d_model, bias=False)
        self.out_proj = nn.Linear(d_model, d_model, bias=False)

    def forward(
        self, x: torch.Tensor, past_k: torch.Tensor, past_v: torch.Tensor
    ) -> Tuple[torch.Tensor, torch.Tensor, torch.Tensor]:
        b, t, _ = x.shape
        qkv = self.in_proj(x)
        q, k, v = qkv.split(self.d_model, dim=-1)
        q = q.view(b, t, self.num_heads, self.head_dim).transpose(1, 2)
        k = k.view(b, t, self.num_heads, self.head_dim).transpose(1, 2)
        v = v.view(b, t, self.num_heads, self.head_dim).transpose(1, 2)

        past_len = past_k.shape[2]
        q, k = apply_rope_interleaved(q, k, past_len, self.max_period)

        k_all = torch.cat([past_k, k], dim=2)
        v_all = torch.cat([past_v, v], dim=2)
        total_len = k_all.shape[2]

        # Causal mask for [t, total_len]: query i can attend to key j iff j <= past_len + i
        q_pos = torch.arange(t, device=x.device).unsqueeze(1) + past_len
        k_pos = torch.arange(total_len, device=x.device).unsqueeze(0)
        causal_mask = torch.where(k_pos <= q_pos, 0.0, -1e9).view(1, 1, t, total_len)

        scale = 1.0 / math.sqrt(self.head_dim)
        scores = torch.matmul(q, k_all.transpose(-2, -1)) * scale + causal_mask
        probs = F.softmax(scores, dim=-1)
        attn_out = torch.matmul(probs, v_all)
        attn_out = attn_out.transpose(1, 2).contiguous().view(b, t, self.d_model)
        return self.out_proj(attn_out), k_all, v_all


class FlowLMBlock(nn.Module):
    def __init__(self, d_model: int, num_heads: int, dim_feedforward: int, max_period: float):
        super().__init__()
        self.norm1 = nn.LayerNorm(d_model, eps=1e-5)
        self.self_attn = FlowLMAttention(d_model, num_heads, max_period)
        self.norm2 = nn.LayerNorm(d_model, eps=1e-5)
        self.linear1 = nn.Linear(d_model, dim_feedforward, bias=False)
        self.linear2 = nn.Linear(dim_feedforward, d_model, bias=False)

    def forward(
        self, x: torch.Tensor, past_k: torch.Tensor, past_v: torch.Tensor
    ) -> Tuple[torch.Tensor, torch.Tensor, torch.Tensor]:
        attn_out, nk, nv = self.self_attn(self.norm1(x), past_k, past_v)
        x = x + attn_out
        ff = self.linear2(F.gelu(self.linear1(self.norm2(x)), approximate="none"))
        x = x + ff
        return x, nk, nv


class TimestepEmbedder(nn.Module):
    def __init__(self, hidden_size: int, freq_size: int = 256):
        super().__init__()
        self.register_buffer("freqs", torch.zeros(freq_size // 2))
        self.mlp_0 = nn.Linear(freq_size, hidden_size, bias=True)
        self.mlp_2 = nn.Linear(hidden_size, hidden_size, bias=True)
        self.alpha = nn.Parameter(torch.ones(hidden_size))

    def forward(self, t: torch.Tensor) -> torch.Tensor:
        args = t * self.freqs
        emb = torch.cat([torch.cos(args), torch.sin(args)], dim=-1)
        x = F.silu(self.mlp_0(emb))
        x = self.mlp_2(x)
        # TimeRmsNorm::Rms (uncentered RMS)
        rms = torch.sqrt(torch.mean(x * x, dim=-1, keepdim=True) + 1e-5)
        return (x / rms) * self.alpha


class FlowResBlock(nn.Module):
    def __init__(self, channels: int):
        super().__init__()
        self.in_ln = nn.LayerNorm(channels, eps=1e-6)
        self.mlp_0 = nn.Linear(channels, channels, bias=True)
        self.mlp_2 = nn.Linear(channels, channels, bias=True)
        self.ada_linear = nn.Linear(channels, 3 * channels, bias=True)

    def forward(self, x: torch.Tensor, y_act: torch.Tensor) -> torch.Tensor:
        shift, scale, gate = self.ada_linear(y_act).chunk(3, dim=-1)
        h = self.in_ln(x) * (1.0 + scale) + shift
        h = self.mlp_2(F.silu(self.mlp_0(h)))
        return x + gate * h


class FlowFinalLayer(nn.Module):
    def __init__(self, model_channels: int, out_channels: int):
        super().__init__()
        self.norm_final = nn.LayerNorm(model_channels, eps=1e-6, elementwise_affine=False)
        self.linear = nn.Linear(model_channels, out_channels, bias=True)
        self.ada_linear = nn.Linear(model_channels, 2 * model_channels, bias=True)

    def forward(self, x: torch.Tensor, y_act: torch.Tensor) -> torch.Tensor:
        shift, scale = self.ada_linear(y_act).chunk(2, dim=-1)
        h = self.norm_final(x) * (1.0 + scale) + shift
        return self.linear(h)


class SimpleMLPAdaLN(nn.Module):
    def __init__(
        self,
        in_channels: int,
        model_channels: int,
        out_channels: int,
        cond_channels: int,
        num_res_blocks: int,
        num_time_conds: int,
    ):
        super().__init__()
        self.num_time_conds = num_time_conds
        self.time_embeds = nn.ModuleList(
            [TimestepEmbedder(model_channels, 256) for _ in range(num_time_conds)]
        )
        self.cond_embed = nn.Linear(cond_channels, model_channels, bias=True)
        self.input_proj = nn.Linear(in_channels, model_channels, bias=True)
        self.res_blocks = nn.ModuleList([FlowResBlock(model_channels) for _ in range(num_res_blocks)])
        self.final_layer = FlowFinalLayer(model_channels, out_channels)

    def forward(self, c: torch.Tensor, x: torch.Tensor, t_emb: Optional[torch.Tensor]) -> torch.Tensor:
        h = self.input_proj(x)
        cond = self.cond_embed(c)
        if t_emb is not None:
            cond = cond + t_emb
        y_act = F.silu(cond)
        for block in self.res_blocks:
            h = block(h, y_act)
        return self.final_layer(h, y_act)


class FlowLMExport(nn.Module):
    def __init__(self, cfg: dict, state_dict: Dict[str, torch.Tensor]):
        super().__init__()
        fl = cfg["flow_lm"]
        self.d_model = fl["d_model"]
        self.num_heads = fl["num_heads"]
        self.num_layers = fl["num_layers"]
        self.head_dim = self.d_model // self.num_heads
        self.dim_feedforward = fl["dim_feedforward"]
        self.max_period = float(fl.get("max_period", 10000.0))
        self.n_bins = fl["n_bins"]
        self.lut_dim = fl["lut_dim"]
        self.flow_dim = fl["flow_dim"]
        self.flow_depth = fl["flow_depth"]
        self.ldim = fl["ldim"]
        self.flow_type = fl.get("flow_type", "lsd")
        self.lsd_decode_steps = int(cfg.get("lsd_decode_steps", 1))

        # Check voice conditioning mode
        prepend = (cfg.get("fuser") or {}).get("prepend") or ["transcript_in_segment", "speaker_wavs"]
        self.takes_voice_prompt = "speaker_wavs" in prepend

        # Text LUT conditioner
        self.text_embed = nn.Embedding(self.n_bins + 1, self.lut_dim)
        self._text_prefix = (
            "flow_lm.condition_provider.conditioners.transcript_in_segment"
            if "flow_lm.condition_provider.conditioners.transcript_in_segment.embed.weight" in state_dict
            else "flow_lm.conditioner"
        )
        self.has_text_proj = f"{self._text_prefix}.output_proj.weight" in state_dict
        if self.has_text_proj:
            self.text_proj = nn.Linear(self.lut_dim, self.d_model, bias=False)

        # Speaker wavs projection (when takes_voice_prompt)
        if self.takes_voice_prompt:
            sp_in = state_dict["flow_lm.condition_provider.conditioners.speaker_wavs.output_proj.weight"].shape[1]
            self.speaker_proj = nn.Linear(sp_in, self.d_model, bias=False)

        # Summed conditioners: num_speakers, duration_delta, and optional voice_name
        conds = {c["name"]: c for c in cfg.get("conditioners", [])}
        ns_cfg = conds["num_speakers"]["lut"]
        self.ns_embed = nn.Embedding(ns_cfg["n_bins"] + 1, ns_cfg["dim"])
        self.ns_proj = nn.Linear(ns_cfg["dim"], self.d_model, bias=False)

        dd_cfg = conds["duration_delta"]["continuous"]
        self.dd_scale = float(dd_cfg["scale_factor"])
        self.dd_dim = int(dd_cfg["dim"])
        self.dd_max_period = float(dd_cfg.get("max_period", 10000.0))
        self.dd_proj = nn.Linear(self.dd_dim, self.d_model, bias=False)

        self.has_voice_name = "voice_name" in conds
        if self.has_voice_name:
            vn_cfg = conds["voice_name"]["lut"]
            self.vn_embed = nn.Embedding(vn_cfg["n_bins"] + 1, vn_cfg["dim"])
            self.vn_proj = nn.Linear(vn_cfg["dim"], self.d_model, bias=False)

        self.register_buffer("bos_emb", torch.zeros(self.ldim))
        self.input_linear = nn.Linear(self.ldim, self.d_model, bias=False)

        self.layers = nn.ModuleList(
            [
                FlowLMBlock(self.d_model, self.num_heads, self.dim_feedforward, self.max_period)
                for _ in range(self.num_layers)
            ]
        )
        self.out_norm = nn.LayerNorm(self.d_model, eps=1e-5)
        self.out_eos = nn.Linear(self.d_model, 1, bias=True)

        num_time_conds = 2 if self.flow_type == "lsd" else 0
        self.flow_net = SimpleMLPAdaLN(
            in_channels=self.ldim,
            model_channels=self.flow_dim,
            out_channels=self.ldim,
            cond_channels=self.d_model,
            num_res_blocks=self.flow_depth,
            num_time_conds=num_time_conds,
        )

        self._load_weights(state_dict)

        # Precompute LSD time embeddings if needed
        if self.flow_type == "lsd":
            with torch.no_grad():
                t_embs = []
                for i in range(self.lsd_decode_steps):
                    s = torch.full((1, 1), float(i) / self.lsd_decode_steps, dtype=torch.float32)
                    t = torch.full((1, 1), float(i + 1) / self.lsd_decode_steps, dtype=torch.float32)
                    e0 = self.flow_net.time_embeds[0](s)
                    e1 = self.flow_net.time_embeds[1](t)
                    t_embs.append(0.5 * (e0 + e1))
                self.register_buffer("lsd_t_embs", torch.stack(t_embs, dim=0))  # [steps, 1, flow_dim]

    def _load_weights(self, sd: Dict[str, torch.Tensor]):
        with torch.no_grad():
            self.text_embed.weight.copy_(sd[f"{self._text_prefix}.embed.weight"].float())
            if self.has_text_proj:
                self.text_proj.weight.copy_(sd[f"{self._text_prefix}.output_proj.weight"].float())
            if self.takes_voice_prompt:
                self.speaker_proj.weight.copy_(
                    sd["flow_lm.condition_provider.conditioners.speaker_wavs.output_proj.weight"].float()
                )
            self.ns_embed.weight.copy_(
                sd["flow_lm.condition_provider.conditioners.num_speakers.embed.weight"].float()
            )
            self.ns_proj.weight.copy_(
                sd["flow_lm.condition_provider.conditioners.num_speakers.output_proj.weight"].float()
            )
            self.dd_proj.weight.copy_(
                sd["flow_lm.condition_provider.conditioners.duration_delta.output_proj.weight"].float()
            )
            if self.has_voice_name:
                self.vn_embed.weight.copy_(
                    sd["flow_lm.condition_provider.conditioners.voice_name.embed.weight"].float()
                )
                self.vn_proj.weight.copy_(
                    sd["flow_lm.condition_provider.conditioners.voice_name.output_proj.weight"].float()
                )

            self.bos_emb.copy_(sd["flow_lm.bos_emb"].float())
            self.input_linear.weight.copy_(sd["flow_lm.input_linear.weight"].float())
            self.out_norm.weight.copy_(sd["flow_lm.out_norm.weight"].float())
            self.out_norm.bias.copy_(sd["flow_lm.out_norm.bias"].float())
            self.out_eos.weight.copy_(sd["flow_lm.out_eos.weight"].float())
            self.out_eos.bias.copy_(sd["flow_lm.out_eos.bias"].float())

            for i, blk in enumerate(self.layers):
                p = f"flow_lm.transformer.layers.{i}"
                blk.norm1.weight.copy_(sd[f"{p}.norm1.weight"].float())
                blk.norm1.bias.copy_(sd[f"{p}.norm1.bias"].float())
                blk.self_attn.in_proj.weight.copy_(sd[f"{p}.self_attn.in_proj.weight"].float())
                blk.self_attn.out_proj.weight.copy_(sd[f"{p}.self_attn.out_proj.weight"].float())
                blk.norm2.weight.copy_(sd[f"{p}.norm2.weight"].float())
                blk.norm2.bias.copy_(sd[f"{p}.norm2.bias"].float())
                blk.linear1.weight.copy_(sd[f"{p}.linear1.weight"].float())
                blk.linear2.weight.copy_(sd[f"{p}.linear2.weight"].float())

            fn = self.flow_net
            fn.cond_embed.weight.copy_(sd["flow_lm.flow_net.cond_embed.weight"].float())
            fn.cond_embed.bias.copy_(sd["flow_lm.flow_net.cond_embed.bias"].float())
            fn.input_proj.weight.copy_(sd["flow_lm.flow_net.input_proj.weight"].float())
            fn.input_proj.bias.copy_(sd["flow_lm.flow_net.input_proj.bias"].float())
            fn.final_layer.linear.weight.copy_(sd["flow_lm.flow_net.final_layer.linear.weight"].float())
            fn.final_layer.linear.bias.copy_(sd["flow_lm.flow_net.final_layer.linear.bias"].float())
            fn.final_layer.ada_linear.weight.copy_(
                sd["flow_lm.flow_net.final_layer.adaLN_modulation.1.weight"].float()
            )
            fn.final_layer.ada_linear.bias.copy_(
                sd["flow_lm.flow_net.final_layer.adaLN_modulation.1.bias"].float()
            )
            for i, te in enumerate(fn.time_embeds):
                tp = f"flow_lm.flow_net.time_embed.{i}"
                te.freqs.copy_(sd[f"{tp}.freqs"].float())
                te.mlp_0.weight.copy_(sd[f"{tp}.mlp.0.weight"].float())
                te.mlp_0.bias.copy_(sd[f"{tp}.mlp.0.bias"].float())
                te.mlp_2.weight.copy_(sd[f"{tp}.mlp.2.weight"].float())
                te.mlp_2.bias.copy_(sd[f"{tp}.mlp.2.bias"].float())
                te.alpha.copy_(sd[f"{tp}.mlp.3.alpha"].float())
            for i, rb in enumerate(fn.res_blocks):
                rp = f"flow_lm.flow_net.res_blocks.{i}"
                rb.in_ln.weight.copy_(sd[f"{rp}.in_ln.weight"].float())
                rb.in_ln.bias.copy_(sd[f"{rp}.in_ln.bias"].float())
                rb.mlp_0.weight.copy_(sd[f"{rp}.mlp.0.weight"].float())
                rb.mlp_0.bias.copy_(sd[f"{rp}.mlp.0.bias"].float())
                rb.mlp_2.weight.copy_(sd[f"{rp}.mlp.2.weight"].float())
                rb.mlp_2.bias.copy_(sd[f"{rp}.mlp.2.bias"].float())
                rb.ada_linear.weight.copy_(sd[f"{rp}.adaLN_modulation.1.weight"].float())
                rb.ada_linear.bias.copy_(sd[f"{rp}.adaLN_modulation.1.bias"].float())

    def forward_with_prompt(
        self,
        text_ids: torch.Tensor,
        voice_latents: torch.Tensor,
        latent: torch.Tensor,
        noise: torch.Tensor,
        num_speakers: torch.Tensor,
        duration_delta: torch.Tensor,
        *past_kv: torch.Tensor,
    ):
        return self._forward_impl(
            text_ids, voice_latents, None, latent, noise, num_speakers, duration_delta, *past_kv
        )

    def forward_with_voice_name(
        self,
        text_ids: torch.Tensor,
        voice_name: torch.Tensor,
        latent: torch.Tensor,
        noise: torch.Tensor,
        num_speakers: torch.Tensor,
        duration_delta: torch.Tensor,
        *past_kv: torch.Tensor,
    ):
        return self._forward_impl(
            text_ids, None, voice_name, latent, noise, num_speakers, duration_delta, *past_kv
        )

    def _forward_impl(
        self,
        text_ids: torch.Tensor,
        voice_latents: Optional[torch.Tensor],
        voice_name: Optional[torch.Tensor],
        latent: torch.Tensor,
        noise: torch.Tensor,
        num_speakers: torch.Tensor,
        duration_delta: torch.Tensor,
        *past_kv: torch.Tensor,
    ):
        # Text embeddings: [1, T_text, d_model]
        text_emb = self.text_embed(text_ids)
        if self.has_text_proj:
            text_emb = self.text_proj(text_emb)

        # Summed conditioners: [1, 1, d_model]
        cond_sum = self.ns_proj(self.ns_embed(num_speakers).unsqueeze(1))
        dd_emb = sin_embedding_1d(duration_delta * self.dd_scale, self.dd_dim, self.dd_max_period)
        cond_sum = cond_sum + self.dd_proj(dd_emb)
        if self.has_voice_name and voice_name is not None:
            cond_sum = cond_sum + self.vn_proj(self.vn_embed(voice_name).unsqueeze(1))

        # Latent input: NaN selects bos_emb; add cond_sum only to latent sequence (T_lat=0 -> [1, 0, d_model])
        is_bos = torch.isnan(latent)
        bos = self.bos_emb.view(1, 1, self.ldim).expand_as(latent)
        safe_lat = torch.where(is_bos, bos, latent)
        lat_emb = self.input_linear(safe_lat) + cond_sum

        parts = []
        if self.takes_voice_prompt and voice_latents is not None:
            # voice_latents: [1, 512, T_voice] -> [1, T_voice, 512]
            voice_emb = self.speaker_proj(voice_latents.transpose(1, 2))
            parts.append(voice_emb)
        parts.append(text_emb)
        parts.append(lat_emb)
        seq = torch.cat(parts, dim=1)

        presents = []
        x = seq
        for i, blk in enumerate(self.layers):
            pk = past_kv[2 * i]
            pv = past_kv[2 * i + 1]
            x, nk, nv = blk(x, pk, pv)
            presents.append(nk)
            presents.append(nv)

        last = self.out_norm(x[:, -1, :])  # [1, d_model]
        eos_logit = self.out_eos(last)  # [1, 1]

        if self.flow_type == "drifting":
            latent_out = self.flow_net(last, noise, None)
        else:
            cur = noise
            step_scale = 1.0 / float(self.lsd_decode_steps)
            for s_idx in range(self.lsd_decode_steps):
                flow_dir = self.flow_net(last, cur, self.lsd_t_embs[s_idx])
                cur = cur + flow_dir * step_scale
            latent_out = cur

        return (latent_out, eos_logit, *presents)


# ---------------------------------------------------------------------------
# Mimi Decoder PyTorch Module
# ---------------------------------------------------------------------------
class MimiAttention(nn.Module):
    def __init__(self, d_model: int, num_heads: int, max_period: float, context: int):
        super().__init__()
        self.d_model = d_model
        self.num_heads = num_heads
        self.head_dim = d_model // num_heads
        self.max_period = max_period
        self.context = context
        self.in_proj = nn.Linear(d_model, 3 * d_model, bias=False)
        self.out_proj = nn.Linear(d_model, d_model, bias=False)

    def forward(
        self, x: torch.Tensor, past_offset: torch.Tensor, past_k: torch.Tensor, past_v: torch.Tensor
    ) -> Tuple[torch.Tensor, torch.Tensor, torch.Tensor]:
        b, t, _ = x.shape
        q, k, v = self.in_proj(x).split(self.d_model, dim=-1)
        q = q.view(b, t, self.num_heads, self.head_dim).transpose(1, 2)
        k = k.view(b, t, self.num_heads, self.head_dim).transpose(1, 2)
        v = v.view(b, t, self.num_heads, self.head_dim).transpose(1, 2)

        q, k = apply_rope_interleaved(q, k, past_offset, self.max_period)

        k_all = torch.cat([past_k, k], dim=2)
        v_all = torch.cat([past_v, v], dim=2)

        past_len = past_k.shape[2]
        total_len = k_all.shape[2]
        q_pos = torch.arange(t, device=x.device).unsqueeze(1) + past_len
        k_pos = torch.arange(total_len, device=x.device).unsqueeze(0)
        # Causal + sliding window of `context`
        valid = (k_pos <= q_pos) & ((q_pos - k_pos) < self.context)
        mask = torch.where(valid, 0.0, -1e9).view(1, 1, t, total_len)

        scale = 1.0 / math.sqrt(self.head_dim)
        scores = torch.matmul(q, k_all.transpose(-2, -1)) * scale + mask
        probs = F.softmax(scores, dim=-1)
        attn_out = torch.matmul(probs, v_all)
        attn_out = attn_out.transpose(1, 2).contiguous().view(b, t, self.d_model)
        out = self.out_proj(attn_out)

        # Trim KV cache to context - 1
        keep = self.context - 1
        k_trim = k_all[:, :, -keep:, :]
        v_trim = v_all[:, :, -keep:, :]
        return out, k_trim, v_trim


class MimiTransformerBlock(nn.Module):
    def __init__(self, d_model: int, num_heads: int, dim_ff: int, max_period: float, context: int):
        super().__init__()
        self.norm1 = nn.LayerNorm(d_model, eps=1e-5)
        self.self_attn = MimiAttention(d_model, num_heads, max_period, context)
        self.layer_scale_1 = nn.Parameter(torch.ones(d_model))
        self.norm2 = nn.LayerNorm(d_model, eps=1e-5)
        self.linear1 = nn.Linear(d_model, dim_ff, bias=False)
        self.linear2 = nn.Linear(dim_ff, d_model, bias=False)
        self.layer_scale_2 = nn.Parameter(torch.ones(d_model))

    def forward(
        self, x: torch.Tensor, past_offset: torch.Tensor, past_k: torch.Tensor, past_v: torch.Tensor
    ) -> Tuple[torch.Tensor, torch.Tensor, torch.Tensor]:
        attn_out, nk, nv = self.self_attn(self.norm1(x), past_offset, past_k, past_v)
        x = x + attn_out * self.layer_scale_1
        ff = self.linear2(F.gelu(self.linear1(self.norm2(x)), approximate="none"))
        x = x + ff * self.layer_scale_2
        return x, nk, nv


class StreamingConv1d(nn.Module):
    def __init__(self, in_ch: int, out_ch: int, k: int, bias: bool = True):
        super().__init__()
        self.k = k
        self.prev_len = k - 1
        self.conv = nn.Conv1d(in_ch, out_ch, k, stride=1, padding=0, bias=bias)

    def forward(self, x: torch.Tensor, prev: torch.Tensor) -> Tuple[torch.Tensor, torch.Tensor]:
        if self.prev_len > 0:
            x_cat = torch.cat([prev, x], dim=2)
            y = self.conv(x_cat)
            new_prev = x_cat[:, :, -self.prev_len :]
            return y, new_prev
        return self.conv(x), prev


class StreamingConvTr1d(nn.Module):
    def __init__(self, in_ch: int, out_ch: int, k: int, stride: int, groups: int = 1, bias: bool = True):
        super().__init__()
        self.k = k
        self.stride = stride
        self.partial_len = k - stride
        self.convtr = nn.ConvTranspose1d(in_ch, out_ch, k, stride=stride, groups=groups, bias=False)
        if bias:
            self.bias = nn.Parameter(torch.zeros(out_ch))
        else:
            self.bias = None

    def forward(self, x: torch.Tensor, partial: torch.Tensor) -> Tuple[torch.Tensor, torch.Tensor]:
        y = self.convtr(x)  # [B, C, L]
        pt = self.partial_len
        out_len = y.shape[2] - pt
        out = y[:, :, :out_len]
        new_partial = y[:, :, out_len:]
        # Add previous partial to the first pt samples of out
        head = out[:, :, :pt] + partial
        out = torch.cat([head, out[:, :, pt:]], dim=2)
        if self.bias is not None:
            out = out + self.bias.view(1, -1, 1)
        return out, new_partial


class MimiDecoderExport(nn.Module):
    def __init__(self, cfg: dict, state_dict: Dict[str, torch.Tensor]):
        super().__init__()
        m = cfg["mimi"]
        fl = cfg["flow_lm"]
        ldim = fl["ldim"]
        dim = m["dimension"]
        dec_dim = m.get("decoder_dimension", dim)
        t_dim = m["transformer_d_model"]
        t_heads = m["transformer_num_heads"]
        t_layers = m["transformer_num_layers"]
        t_ff = m["transformer_dim_feedforward"]
        t_ctx = m["transformer_context"]
        t_period = float(m.get("transformer_max_period", 10000.0))
        ratios = m["ratios"]
        n_filters = m["n_filters"]
        k_init = m["kernel_size"]
        k_last = m["last_kernel_size"]
        k_res = m["residual_kernel_size"]
        compress = m.get("compress", 2)

        self.t_layers = t_layers
        self.register_buffer("emb_mean", torch.zeros(ldim))
        self.register_buffer("emb_std", torch.ones(ldim))
        self.quantizer_proj = nn.Conv1d(ldim, dim, 1, bias=False)

        hop = 1
        for r in ratios:
            hop *= r
        enc_rate = m["sample_rate"] / float(hop)
        up_stride = int(round(enc_rate / float(m["frame_rate"])))
        self.upsample = StreamingConvTr1d(dim, dim, k=2 * up_stride, stride=up_stride, groups=dim, bias=False)

        self.has_input_proj = t_dim != dim
        if self.has_input_proj:
            self.input_proj = nn.Linear(dim, t_dim, bias=False)
        self.has_output_proj = t_dim != dec_dim
        if self.has_output_proj:
            self.output_proj = nn.Linear(t_dim, dec_dim, bias=False)

        self.blocks = nn.ModuleList(
            [MimiTransformerBlock(t_dim, t_heads, t_ff, t_period, t_ctx) for _ in range(t_layers)]
        )

        # SEANet Decoder
        mult = 2 ** len(ratios)
        self.init_conv = StreamingConv1d(dec_dim, mult * n_filters, k_init, bias=True)
        self.up_layers = nn.ModuleList()
        self.res_conv1 = nn.ModuleList()
        self.res_conv2 = nn.ModuleList()
        for r in ratios:
            in_c = mult * n_filters
            out_c = in_c // 2
            self.up_layers.append(StreamingConvTr1d(in_c, out_c, k=2 * r, stride=r, groups=1, bias=True))
            hid = out_c // compress
            self.res_conv1.append(StreamingConv1d(out_c, hid, k_res, bias=True))
            self.res_conv2.append(nn.Conv1d(hid, out_c, 1, bias=True))
            mult //= 2
        self.final_conv = StreamingConv1d(n_filters, m["channels"], k_last, bias=True)

        self._load_weights(state_dict, ratios)

    def _load_weights(self, sd: Dict[str, torch.Tensor], ratios: List[int]):
        with torch.no_grad():
            self.emb_mean.copy_(sd["flow_lm.emb_mean"].float())
            self.emb_std.copy_(sd["flow_lm.emb_std"].float())
            self.quantizer_proj.weight.copy_(sd["mimi.quantizer.output_proj.weight"].float())
            self.upsample.convtr.weight.copy_(sd["mimi.upsample.convtr.convtr.weight"].float())
            if self.has_input_proj:
                self.input_proj.weight.copy_(sd["mimi.decoder_transformer.input_proj.weight"].float())
            if self.has_output_proj:
                self.output_proj.weight.copy_(sd["mimi.decoder_transformer.output_proj.0.weight"].float())

            for i, blk in enumerate(self.blocks):
                p = f"mimi.decoder_transformer.transformer.layers.{i}"
                blk.norm1.weight.copy_(sd[f"{p}.norm1.weight"].float())
                blk.norm1.bias.copy_(sd[f"{p}.norm1.bias"].float())
                blk.self_attn.in_proj.weight.copy_(sd[f"{p}.self_attn.in_proj.weight"].float())
                blk.self_attn.out_proj.weight.copy_(sd[f"{p}.self_attn.out_proj.weight"].float())
                blk.layer_scale_1.copy_(sd[f"{p}.layer_scale_1.scale"].float())
                blk.norm2.weight.copy_(sd[f"{p}.norm2.weight"].float())
                blk.norm2.bias.copy_(sd[f"{p}.norm2.bias"].float())
                blk.linear1.weight.copy_(sd[f"{p}.linear1.weight"].float())
                blk.linear2.weight.copy_(sd[f"{p}.linear2.weight"].float())
                blk.layer_scale_2.copy_(sd[f"{p}.layer_scale_2.scale"].float())

            self.init_conv.conv.weight.copy_(sd["mimi.decoder.model.0.conv.weight"].float())
            self.init_conv.conv.bias.copy_(sd["mimi.decoder.model.0.conv.bias"].float())
            idx = 1
            for i in range(len(ratios)):
                # ELU at idx, ConvTr at idx+1, ResBlock at idx+2
                self.up_layers[i].convtr.weight.copy_(sd[f"mimi.decoder.model.{idx+1}.convtr.weight"].float())
                self.up_layers[i].bias.copy_(sd[f"mimi.decoder.model.{idx+1}.convtr.bias"].float())
                self.res_conv1[i].conv.weight.copy_(sd[f"mimi.decoder.model.{idx+2}.block.1.conv.weight"].float())
                self.res_conv1[i].conv.bias.copy_(sd[f"mimi.decoder.model.{idx+2}.block.1.conv.bias"].float())
                self.res_conv2[i].weight.copy_(sd[f"mimi.decoder.model.{idx+2}.block.3.conv.weight"].float())
                self.res_conv2[i].bias.copy_(sd[f"mimi.decoder.model.{idx+2}.block.3.conv.bias"].float())
                idx += 3
            # ELU at idx, final_conv at idx+1
            self.final_conv.conv.weight.copy_(sd[f"mimi.decoder.model.{idx+1}.conv.weight"].float())
            self.final_conv.conv.bias.copy_(sd[f"mimi.decoder.model.{idx+1}.conv.bias"].float())

    def conv_state_specs(self) -> List[Tuple[str, Tuple[int, int, int]]]:
        specs = [
            ("upsample", (1, self.upsample.convtr.out_channels, self.upsample.partial_len)),
            ("init_conv", (1, self.init_conv.conv.in_channels, self.init_conv.prev_len)),
        ]
        for i in range(len(self.up_layers)):
            specs.append((f"up{i}", (1, self.up_layers[i].convtr.out_channels, self.up_layers[i].partial_len)))
            specs.append((f"up{i}.res0.conv1", (1, self.res_conv1[i].conv.in_channels, self.res_conv1[i].prev_len)))
        specs.append(("final_conv", (1, self.final_conv.conv.in_channels, self.final_conv.prev_len)))
        return specs

    def forward(self, latent: torch.Tensor, past_offset: torch.Tensor, *states: torch.Tensor):
        n_kv = 2 * self.t_layers
        kv_states = states[:n_kv]
        conv_states = states[n_kv:]

        # Denormalize latent & project
        denorm = latent * self.emb_std + self.emb_mean  # [1, T_lat, 32]
        x = self.quantizer_proj(denorm.transpose(1, 2))  # [1, 512, T_lat]
        x, new_upsample = self.upsample(x, conv_states[0])  # [1, 512, T_lat * 16]

        # Transformer
        h = x.transpose(1, 2)
        if self.has_input_proj:
            h = self.input_proj(h)
        new_kvs = []
        for i, blk in enumerate(self.blocks):
            h, nk, nv = blk(h, past_offset, kv_states[2 * i], kv_states[2 * i + 1])
            new_kvs.extend([nk, nv])
        if self.has_output_proj:
            h = self.output_proj(h)
        x = h.transpose(1, 2)

        # SEANet Decoder
        x, new_init = self.init_conv(x, conv_states[1])
        new_convs = [new_upsample, new_init]
        c_idx = 2
        for i in range(len(self.up_layers)):
            x = F.elu(x, alpha=1.0)
            x, new_up = self.up_layers[i](x, conv_states[c_idx])
            new_convs.append(new_up)
            r, new_r1 = self.res_conv1[i](F.elu(x, alpha=1.0), conv_states[c_idx + 1])
            new_convs.append(new_r1)
            r = self.res_conv2[i](F.elu(r, alpha=1.0))
            x = x + r
            c_idx += 2

        x = F.elu(x, alpha=1.0)
        audio, new_final = self.final_conv(x, conv_states[c_idx])
        new_convs.append(new_final)

        present_offset = past_offset + h.shape[1]
        return (audio, present_offset, *new_kvs, *new_convs)


# ---------------------------------------------------------------------------
# Export & Verification
# ---------------------------------------------------------------------------
def build_bindx_manifest(repo: str, cfg: dict, out_dir: Path) -> dict:
    model_id = repo.split("/")[-1]
    display_map = {
        "phonon-13.3m-en": "Phonon 13.3M (Drifting)",
        "phonon-6.8m-en": "Phonon 6.8M (Drifting)",
        "phonon-4.5m-en-9voices": "Phonon 4.5M (9 Voices)",
        "phonon-31m-en": "Phonon 31M (Flow-Matching)",
    }
    ram_map = {
        "phonon-13.3m-en": 80,
        "phonon-6.8m-en": 60,
        "phonon-4.5m-en-9voices": 50,
        "phonon-31m-en": 140,
    }
    ep = {
        "flow_lm": "flow_lm.onnx",
        "mimi_decoder": "mimi_decoder.onnx",
        "tokenizer": "tokenizer.json",
    }
    if (out_dir / "voices" / "default-voice.safetensors").exists():
        ep["default_voice"] = "voices/default-voice.safetensors"

    manifest = {
        "manifest_version": 1,
        "id": model_id,
        "display_name": display_map.get(model_id, model_id),
        "modality": "TEXT_TO_SPEECH",
        "modalities": ["TEXT_TO_SPEECH"],
        "tier": "NANO",
        "engine": "PHONON_ONNX",
        "sample_rate": int(cfg["mimi"]["sample_rate"]),
        "eos_threshold": float(cfg.get("eos_threshold", 4.0)),
        "entry_points": ep,
        "ram_required_mb": ram_map.get(model_id, 100),
        "hardware_acceleration": {"preferred": "CPU", "supported": ["CPU", "NNAPI"]},
    }
    if (out_dir / "voices").is_dir():
        manifest["voices_dir"] = "voices"

    # Embedded voices for voice_name LUT models
    for c in cfg.get("conditioners", []):
        if c.get("name") == "voice_name":
            lut = c["lut"]
            vals = lut.get("possible_values", [])
            def_val = lut.get("default_value")
            embedded = []
            for idx, v in enumerate(vals):
                embedded.append({
                    "id": v,
                    "name": VOICE_ID_DISPLAY_NAMES.get(v, v),
                    "index": idx,
                    "default": (v == def_val),
                })
            manifest["embedded_voices"] = embedded
    return manifest


def write_readme(repo: str, cfg: dict, out_dir: Path, flow_bytes: int, mimi_bytes: int):
    model_id = repo.split("/")[-1]
    fl = cfg["flow_lm"]
    m = cfg["mimi"]
    readme = f"""---
license: cc-by-nc-4.0
base_model: {repo}
language:
- en
pipeline_tag: text-to-speech
tags:
- phonon
- onnx
- text-to-speech
- on-device
---

# {model_id} (BindX ONNX Pack)

ONNX conversion of [{repo}](https://huggingface.co/{repo}) for the BindX on-device `PhononTtsEngine` runtime.

## Attribution & License

* **Original Model:** [{repo}](https://huggingface.co/{repo})
* **Author:** Gradium (`gradium.ai`)
* **License:** [CC BY-NC 4.0](https://creativecommons.org/licenses/by-nc/4.0/) (Non-Commercial use only)

## What Changed

* Exported PyTorch `model.safetensors` (BF16/FP32) into two self-contained FP32 ONNX graphs:
  * `flow_lm.onnx` ({flow_bytes / 1e6:.1f} MB) — {fl['num_layers']}-layer Flow-LM (`d_model={fl['d_model']}`, `flow_type={fl.get('flow_type', 'lsd')}`)
  * `mimi_decoder.onnx` ({mimi_bytes / 1e6:.1f} MB) — {m['transformer_num_layers']}-layer Mimi streaming decoder (`d={m['transformer_d_model']}`, `24 kHz`)
* Added `bindx.json` manifest for BindX runtime discovery.
* Preserved `tokenizer.json`, `config.json`, and default voice assets from the upstream repository.

Redistribution must retain this attribution, the CC BY-NC 4.0 license, and a description of modifications.
"""
    (out_dir / "README.md").write_text(readme, encoding="utf-8")


def encode_unigram_viterbi(text: str, tok_json: dict) -> List[int]:
    vocab = {}
    scores = {}
    for i, item in enumerate(tok_json["model"]["vocab"]):
        tok = item[0].lstrip("\x00")
        vocab[tok] = i
        scores[tok] = float(item[1])
    unk_id = vocab.get("<unk>", 0)
    s = text.strip()
    if s and s[-1].isalnum():
        s += "."
    target = "\u2581" + s.replace(" ", "\u2581")
    n = len(target)
    best_score = [-1e9] * (n + 1)
    best_prev = [-1] * (n + 1)
    best_tid = [-1] * (n + 1)
    best_score[0] = 0.0
    for i in range(n):
        if best_score[i] < -1e8:
            continue
        for length in range(1, min(32, n - i) + 1):
            sub = target[i : i + length]
            if sub in scores:
                cand = best_score[i] + scores[sub]
                if cand > best_score[i + length]:
                    best_score[i + length] = cand
                    best_prev[i + length] = i
                    best_tid[i + length] = vocab[sub]
        if best_prev[i + 1] == -1:
            for b in target[i].encode("utf-8"):
                hx = f"<0x{b:02X}>"
                cand = best_score[i] + scores.get(hx, -100.0)
                if cand > best_score[i + 1]:
                    best_score[i + 1] = cand
                    best_prev[i + 1] = i
                    best_tid[i + 1] = vocab.get(hx, unk_id)
    tokens = []
    cur = n
    while cur > 0:
        p, tid = best_prev[cur], best_tid[cur]
        if p == -1 or tid == -1:
            cur -= 1
        else:
            tokens.append(tid)
            cur = p
    tokens.reverse()
    return tokens


def smoke_test_onnx(out_dir: Path, cfg: dict, text: str, voice_idx: int = 0) -> Tuple[Path, float]:
    flow_sess = ort.InferenceSession(str(out_dir / "flow_lm.onnx"), providers=["CPUExecutionProvider"])
    mimi_sess = ort.InferenceSession(str(out_dir / "mimi_decoder.onnx"), providers=["CPUExecutionProvider"])
    tok_json = json.loads((out_dir / "tokenizer.json").read_text(encoding="utf-8"))
    token_ids = encode_unigram_viterbi(text, tok_json)

    flow_inputs_meta = {i.name: i.shape for i in flow_sess.get_inputs()}
    flow_out_names = [o.name for o in flow_sess.get_outputs()]
    kv_state = {}
    for name, shape in flow_inputs_meta.items():
        if name.startswith("past_key_values."):
            kv_state[name] = np.zeros((1, int(shape[1]), 0, int(shape[3])), dtype=np.float32)

    takes_voice = "voice_latents" in flow_inputs_meta
    if takes_voice:
        from safetensors import safe_open
        vpath = out_dir / "voices" / "default-voice.safetensors"
        with safe_open(str(vpath), framework="np") as f:
            vkey = next(iter(f.keys()))
            vtensor = f.get_tensor(vkey).astype(np.float32)
        if vtensor.ndim == 3:
            if vtensor.shape[1] != 512 and vtensor.shape[2] == 512:
                vtensor = vtensor.transpose(0, 2, 1)
        elif vtensor.ndim == 2:
            vtensor = vtensor.T[None, :, :] if vtensor.shape[1] == 512 else vtensor[None, :, :]
        v_in = {
            "text_ids": np.zeros((1, 0), dtype=np.int64),
            "voice_latents": vtensor,
            "latent": np.zeros((1, 0, 32), dtype=np.float32),
            "noise": np.zeros((1, 32), dtype=np.float32),
            "num_speakers": np.array([1], dtype=np.int64),
            "duration_delta": np.array([0.0], dtype=np.float32),
            **kv_state,
        }
        v_out = dict(zip(flow_out_names, flow_sess.run(None, v_in)))
        kv_state = {k.replace("present.", "past_key_values."): v for k, v in v_out.items() if k.startswith("present.")}

    t_in = {
        "text_ids": np.array([token_ids], dtype=np.int64),
        "latent": np.zeros((1, 0, 32), dtype=np.float32),
        "noise": np.zeros((1, 32), dtype=np.float32),
        "num_speakers": np.array([1], dtype=np.int64),
        "duration_delta": np.array([0.0], dtype=np.float32),
        **kv_state,
    }
    if takes_voice:
        t_in["voice_latents"] = np.zeros((1, 512, 0), dtype=np.float32)
    else:
        t_in["voice_name"] = np.array([voice_idx], dtype=np.int64)

    t_out = dict(zip(flow_out_names, flow_sess.run(None, t_in)))
    kv_state = {k.replace("present.", "past_key_values."): v for k, v in t_out.items() if k.startswith("present.")}

    mimi_meta = {i.name: i.shape for i in mimi_sess.get_inputs()}
    mimi_out_names = [o.name for o in mimi_sess.get_outputs()]
    mimi_state = {}
    for name, shape in mimi_meta.items():
        if name.startswith("past_key_values."):
            mimi_state[name] = np.zeros((1, int(shape[1]), 0, int(shape[3])), dtype=np.float32)
        elif name.startswith("past_conv."):
            mimi_state[name] = np.zeros([int(d) for d in shape], dtype=np.float32)
    mimi_offset = 0

    cur_lat = np.full((1, 1, 32), np.nan, dtype=np.float32)
    rng = np.random.RandomState(42)
    noise_scale = math.sqrt(0.3)
    eos_thresh = float(cfg.get("eos_threshold", 4.0))
    max_frames = max(30, int(((len(token_ids) / 2.5) + 3.0) * 12.5))
    pcm = bytearray()

    t0 = time.time()
    frames = 0
    for frame in range(max_frames):
        noise = (rng.randn(1, 32) * noise_scale).astype(np.float32)
        s_in = {
            "text_ids": np.zeros((1, 0), dtype=np.int64),
            "latent": cur_lat,
            "noise": noise,
            "num_speakers": np.array([1], dtype=np.int64),
            "duration_delta": np.array([0.0], dtype=np.float32),
            **kv_state,
        }
        if takes_voice:
            s_in["voice_latents"] = np.zeros((1, 512, 0), dtype=np.float32)
        else:
            s_in["voice_name"] = np.array([voice_idx], dtype=np.int64)
        s_out = dict(zip(flow_out_names, flow_sess.run(None, s_in)))
        cur_lat = s_out["latent_out"].reshape(1, 1, 32)
        eos_logit = float(s_out["eos_logit"].flatten()[0])
        kv_state = {k.replace("present.", "past_key_values."): v for k, v in s_out.items() if k.startswith("present.")}

        m_in = {"latent": cur_lat, "past_offset": np.array([mimi_offset], dtype=np.int64), **mimi_state}
        m_out = dict(zip(mimi_out_names, mimi_sess.run(None, m_in)))
        audio = m_out["audio"].flatten()
        mimi_offset = int(m_out["present_offset"].flatten()[0])
        for k, v in m_out.items():
            if k.startswith("present."):
                mimi_state[k.replace("present.", "past_key_values.")] = v
            elif k.startswith("present_conv."):
                mimi_state[k.replace("present_conv.", "past_conv.")] = v

        if frame > 0:
            clamped = np.clip(audio, -1.0, 1.0)
            pcm.extend((clamped * 32767.0).astype(np.int16).tobytes())
        frames += 1
        if frame >= 4 and eos_logit > eos_thresh:
            break

    elapsed = time.time() - t0
    wav_path = out_dir / f"smoke_v{voice_idx}.wav"
    with wave.open(str(wav_path), "wb") as wf:
        wf.setnchannels(1)
        wf.setsampwidth(2)
        wf.setframerate(24000)
        wf.writeframes(pcm)
    dur = len(pcm) / (2 * 24000.0)
    print(f"  Smoke WAV: {wav_path.name} | frames={frames} | audio={dur:.2f}s | infer={elapsed:.2f}s | RTF={elapsed/max(dur,1e-3):.3f}")
    return wav_path, dur


def export_model(repo: str, out_dir: Path, skip_smoke: bool = False):
    print(f"\n=== Exporting {repo} -> {out_dir} ===")
    out_dir.mkdir(parents=True, exist_ok=True)

    cfg_path = Path(hf_hub_download(repo, "config.json"))
    weights_path = Path(hf_hub_download(repo, "model.safetensors"))
    tok_path = Path(hf_hub_download(repo, "tokenizer.json"))

    cfg = json.loads(cfg_path.read_text(encoding="utf-8"))
    shutil.copy2(cfg_path, out_dir / "config.json")
    shutil.copy2(tok_path, out_dir / "tokenizer.json")

    prepend = (cfg.get("fuser") or {}).get("prepend") or ["transcript_in_segment", "speaker_wavs"]
    if "speaker_wavs" in prepend:
        vdir = out_dir / "voices"
        vdir.mkdir(exist_ok=True)
        v_path = Path(hf_hub_download(repo, "default-voice.safetensors"))
        shutil.copy2(v_path, vdir / "default-voice.safetensors")

    sd = load_file(str(weights_path), device="cpu")

    # 1. Export flow_lm.onnx
    flow_mod = FlowLMExport(cfg, sd).eval()
    n_layers = flow_mod.num_layers
    n_heads = flow_mod.num_heads
    h_dim = flow_mod.head_dim

    class _FlowWrapper(nn.Module):
        def __init__(self, m: FlowLMExport):
            super().__init__()
            self.m = m

        def forward(self, text_ids, voice_arg, latent, noise, num_speakers, duration_delta, *past_kv):
            if self.m.takes_voice_prompt:
                return self.m.forward_with_prompt(
                    text_ids, voice_arg, latent, noise, num_speakers, duration_delta, *past_kv
                )
            return self.m.forward_with_voice_name(
                text_ids, voice_arg, latent, noise, num_speakers, duration_delta, *past_kv
            )

    wrapper = _FlowWrapper(flow_mod).eval()
    dummy_text = torch.tensor([[10, 20, 30]], dtype=torch.int64)
    dummy_lat = torch.zeros((1, 1, flow_mod.ldim), dtype=torch.float32)
    dummy_noise = torch.zeros((1, flow_mod.ldim), dtype=torch.float32)
    dummy_ns = torch.tensor([1], dtype=torch.int64)
    dummy_dd = torch.tensor([0.0], dtype=torch.float32)
    dummy_past = []
    input_names = ["text_ids"]
    dynamic_axes = {"text_ids": {1: "text_len"}}
    if flow_mod.takes_voice_prompt:
        sp_dim = flow_mod.speaker_proj.in_features
        dummy_voice = torch.zeros((1, sp_dim, 5), dtype=torch.float32)
        input_names.append("voice_latents")
        dynamic_axes["voice_latents"] = {2: "voice_len"}
    else:
        dummy_voice = torch.tensor([0], dtype=torch.int64)
        input_names.append("voice_name")

    input_names.extend(["latent", "noise", "num_speakers", "duration_delta"])
    dynamic_axes["latent"] = {1: "lat_len"}
    output_names = ["latent_out", "eos_logit"]
    for i in range(n_layers):
        dummy_past.append(torch.zeros((1, n_heads, 2, h_dim), dtype=torch.float32))
        dummy_past.append(torch.zeros((1, n_heads, 2, h_dim), dtype=torch.float32))
        pk, pv = f"past_key_values.{i}.key", f"past_key_values.{i}.value"
        prk, prv = f"present.{i}.key", f"present.{i}.value"
        input_names.extend([pk, pv])
        output_names.extend([prk, prv])
        dynamic_axes[pk] = {2: "past_len"}
        dynamic_axes[pv] = {2: "past_len"}
        dynamic_axes[prk] = {2: "total_len"}
        dynamic_axes[prv] = {2: "total_len"}

    flow_onnx_path = out_dir / "flow_lm.onnx"
    with torch.no_grad():
        torch.onnx.export(
            wrapper,
            (dummy_text, dummy_voice, dummy_lat, dummy_noise, dummy_ns, dummy_dd, *dummy_past),
            str(flow_onnx_path),
            input_names=input_names,
            output_names=output_names,
            dynamic_axes=dynamic_axes,
            opset_version=17,
            do_constant_folding=True,
            dynamo=False,
        )
    onnx.checker.check_model(str(flow_onnx_path))
    print(f"  Exported {flow_onnx_path.name} ({flow_onnx_path.stat().st_size / 1e6:.2f} MB)")

    # 2. Export mimi_decoder.onnx
    mimi_mod = MimiDecoderExport(cfg, sd).eval()
    m_cfg = cfg["mimi"]
    mt_layers = m_cfg["transformer_num_layers"]
    mt_heads = m_cfg["transformer_num_heads"]
    mt_hdim = m_cfg["transformer_d_model"] // mt_heads

    m_lat = torch.zeros((1, 1, flow_mod.ldim), dtype=torch.float32)
    m_off = torch.tensor([0], dtype=torch.int64)
    m_inputs = [m_lat, m_off]
    m_in_names = ["latent", "past_offset"]
    m_out_names = ["audio", "present_offset"]
    m_dyn = {"latent": {1: "lat_len"}, "audio": {2: "audio_len"}}

    for i in range(mt_layers):
        m_inputs.append(torch.zeros((1, mt_heads, 2, mt_hdim), dtype=torch.float32))
        m_inputs.append(torch.zeros((1, mt_heads, 2, mt_hdim), dtype=torch.float32))
        pk, pv = f"past_key_values.{i}.key", f"past_key_values.{i}.value"
        prk, prv = f"present.{i}.key", f"present.{i}.value"
        m_in_names.extend([pk, pv])
        m_out_names.extend([prk, prv])
        m_dyn[pk] = {2: "past_len"}
        m_dyn[pv] = {2: "past_len"}
        m_dyn[prk] = {2: "total_len"}
        m_dyn[prv] = {2: "total_len"}

    for cname, cshape in mimi_mod.conv_state_specs():
        m_inputs.append(torch.zeros(cshape, dtype=torch.float32))
        m_in_names.append(f"past_conv.{cname}")
        m_out_names.append(f"present_conv.{cname}")

    mimi_onnx_path = out_dir / "mimi_decoder.onnx"
    with torch.no_grad():
        torch.onnx.export(
            mimi_mod,
            tuple(m_inputs),
            str(mimi_onnx_path),
            input_names=m_in_names,
            output_names=m_out_names,
            dynamic_axes=m_dyn,
            opset_version=17,
            do_constant_folding=True,
            dynamo=False,
        )
    onnx.checker.check_model(str(mimi_onnx_path))
    print(f"  Exported {mimi_onnx_path.name} ({mimi_onnx_path.stat().st_size / 1e6:.2f} MB)")

    # 3. Manifest & README
    manifest = build_bindx_manifest(repo, cfg, out_dir)
    (out_dir / "bindx.json").write_text(json.dumps(manifest, indent=2) + "\n", encoding="utf-8")
    write_readme(repo, cfg, out_dir, flow_onnx_path.stat().st_size, mimi_onnx_path.stat().st_size)

    if not skip_smoke:
        smoke_test_onnx(out_dir, cfg, "This is Phonon, Gradium's on-device text to speech model.", voice_idx=0)


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("--repo", required=True, help="HF repo id, e.g. gradium/phonon-13.3m-en")
    ap.add_argument("--out", required=True, help="Output directory")
    ap.add_argument("--skip-smoke", action="store_true")
    args = ap.parse_args()
    export_model(args.repo, Path(args.out), skip_smoke=args.skip_smoke)


if __name__ == "__main__":
    main()
