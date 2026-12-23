#ifndef LFM3_HTP_TYPES_H
#define LFM3_HTP_TYPES_H

#include <stdint.h>

#ifdef __cplusplus
extern "C" {
#endif

#define LFM3_MAX_LAYERS        32
#define LFM3_MAX_BATCH         32
#define LFM3_PREFILL_MAX_BATCH 256
#define DFLASH2_MAX_LAYERS     8
#define DFLASH2_MAX_TAPS    8
#define DFLASH2_BLOCK_SIZE  16
#define DFLASH2_TOP_K       16

// Per-layer DSP virtual addresses (all mapped via HAP_mmap2 before load_model)
struct lfm3_layer_desc {
    uint32_t is_attn;          // 0 = short-conv, 1 = GQA attention
    uint32_t is_swa;           // 1 = sliding window attention (n_swa=256, freq_base_swa)
    uint32_t attn_idx;         // 0..10 index into KV cache (valid if is_attn)
    uint32_t conv_idx;         // 0..12 index into conv state (valid if !is_attn)

    // Sandwich norms (F32, [n_embd])
    uint64_t va_attn_norm;
    uint64_t va_post_attn_norm;
    uint64_t va_ffn_norm;
    uint64_t va_post_ffn_norm;

    // FFN weights (tiled Q4_0)
    uint64_t va_ffn_gate;      // (n_embd, n_ff)
    uint64_t va_ffn_up;        // (n_embd, n_ff)
    uint64_t va_ffn_down;      // (n_ff, n_embd)

    // Short-conv weights (valid if !is_attn)
    uint64_t va_sc_in_proj;    // tiled Q4_0 (n_embd, 3*n_embd)
    uint64_t va_sc_out_proj;   // tiled Q4_0 (n_embd, n_embd)
    uint64_t va_sc_conv;       // F32 (l_cache, n_embd) -> [c * l_cache + k]

    // GQA attention weights (valid if is_attn)
    uint64_t va_qkv;           // fused tiled Q4_0 (n_embd, n_embd + 2*n_kv_embd)
    uint64_t va_attn_out;      // tiled Q4_0 (n_embd, n_embd)
    uint64_t va_attn_gate;     // F32 (n_head, n_embd) row-major [h * n_embd + d]
    uint64_t va_q_norm;        // F32 (head_dim)
    uint64_t va_k_norm;        // F32 (head_dim)

    // Per-layer KV cache (valid if is_attn; if va_k_cache == 0, falls back to va_kv_cache)
    uint64_t va_k_cache;       // FP16 [n_head_kv][kv_cap][head_dim]
    uint64_t va_v_cache;       // FP16 [n_head_kv][kv_cap][head_dim]
    uint32_t kv_cap;           // max_seq_len for full attn, or power-of-2 ring cap for SWA
    uint32_t kv_mask;          // 0 for linear (full attn), or (kv_cap - 1) for ring-buffered SWA
};

struct lfm3_model_desc {
    uint32_t n_layer;          // 24
    uint32_t n_attn_layers;    // 11
    uint32_t n_conv_layers;    // 13
    uint32_t n_embd;           // 2048
    uint32_t n_ff;             // 7680
    uint32_t n_vocab;          // 128000
    uint32_t n_head;           // 16
    uint32_t n_head_kv;        // 4
    uint32_t head_dim;         // 128
    uint32_t n_swa;            // 256
    uint32_t l_cache;          // 7
    uint32_t max_seq_len;      // e.g. 2048 or 4096

    float    rms_eps;          // 1e-5f
    float    rope_freq_base;   // 1000000.0f
    float    rope_freq_base_swa; // 10000.0f
    uint32_t lm_head_wtype;    // HTP_TYPE_Q6_K (14)

    // Global tensors
    uint64_t va_tok_embd_raw;  // raw Q6_K [n_vocab][n_embd] for fast row lookup
    uint64_t va_lm_head_tiled; // tiled Q6_K (n_embd, n_vocab) for HMX
    uint64_t va_output_norm;   // F32 (n_embd)
    uint64_t va_rope_freqs;    // F32 (head_dim / 2)

    // Mutable state & scratch ION buffers
    uint64_t va_kv_cache;      // FP16 [n_attn_layers][2 (K/V)][max_seq_len][n_head_kv * head_dim]
    uint64_t va_conv_state;    // F32  [n_conv_layers][n_embd][l_cache - 1]
    uint64_t va_scratch;       // F32  scratch arena (>= 48 MB for M=32 tree verify)

    struct lfm3_layer_desc layers[LFM3_MAX_LAYERS];
};

// DFlash2 5-layer drafter descriptor (Stage 2)
struct dflash2_layer_desc {
    uint64_t va_attn_norm;       // F32 (n_embd)
    uint64_t va_ffn_norm;        // F32 (n_embd)
    uint64_t va_q_norm;          // F32 (head_dim)
    uint64_t va_k_norm;          // F32 (head_dim)

    uint64_t va_qkv;             // fused tiled Q4_0 (n_embd, n_embd + 2*n_kv_embd)
    uint64_t va_kv_only;         // tiled Q4_0 (n_embd, 2*n_kv_embd) — alias into va_qkv + exact_q!
    uint64_t va_attn_out;        // tiled Q4_0 (n_embd, n_embd)

    uint64_t va_attn_conv_proj;  // tiled Q4_0 (n_embd, 512)
    uint64_t va_attn_conv_base;  // F32 (2 * 2 * n_embd)
    uint64_t va_ffn_conv_proj;   // tiled Q4_0 (n_embd, 512)
    uint64_t va_ffn_conv_base;   // F32 (2 * 2 * n_embd)

    uint64_t va_ffn_gate;        // tiled Q4_0 (n_embd, n_ff)
    uint64_t va_ffn_up;          // tiled Q4_0 (n_embd, n_ff)
    uint64_t va_ffn_down;        // tiled Q4_0 (n_ff, n_embd)
};

struct dflash2_model_desc {
    uint32_t n_layer;            // 5
    uint32_t n_embd;             // 2048
    uint32_t n_ff;               // 6144
    uint32_t n_head;             // 16
    uint32_t n_head_kv;          // 4
    uint32_t head_dim;           // 128
    uint32_t block_size;         // 16
    uint32_t conv_kernel_size;   // 2
    uint32_t conv_group_size;    // 16
    uint32_t selector_rank;      // 256
    uint32_t selector_top_k;     // 16
    uint32_t mask_token_id;      // 124893
    uint32_t n_target_layers;    // 5
    uint32_t target_layers[DFLASH2_MAX_TAPS]; // [3, 7, 11, 19, 23]

    float    rms_eps;            // 1e-5f
    float    rope_freq_base;     // 1000000.0f

    // Pruned draft lm_head (e.g. 48000) or full 128000 (if va_draft_d2t == 0)
    uint32_t draft_vocab;        // 48000 or 128000
    uint32_t draft_lm_wtype;     // HTP_TYPE_Q6_K (14) or HTP_TYPE_Q4_0 (2)
    uint64_t va_draft_lm_head;   // tiled (n_embd, draft_vocab)
    uint64_t va_draft_d2t;       // optional int32[draft_vocab] mapping draft id -> target id (0 = identity)

    // Global drafter weights
    uint64_t va_fc;              // tiled Q4_0 (n_target_layers * n_embd, n_embd)
    uint64_t va_enc_out_norm;    // F32 (n_embd)
    uint64_t va_out_norm;        // F32 (n_embd)
    uint64_t va_sel_hidden;      // tiled Q4_0 (n_embd, selector_rank)
    uint64_t va_sel_prev_q8;     // raw Q8_0 [n_vocab][selector_rank]
    uint64_t va_sel_next_q8;     // raw Q8_0 [n_vocab][selector_rank]

    // Mutable DFlash2 state & tree-verify staging buffers
    uint64_t va_draft_kv_cache;  // FP16 [n_layer][2 (K/V)][max_seq_len][n_head_kv * head_dim]
    uint64_t va_tree_kv;         // FP16 [target n_attn_layers][2][32][n_head_kv * head_dim]
    uint64_t va_tree_bx;         // F32  [target n_conv_layers][32][n_embd]
    uint64_t va_tap_tree;        // F32  [32][n_target_layers * n_embd]
    uint64_t va_draft_scratch;   // F32  scratch arena (>= 32 MB)

    struct dflash2_layer_desc layers[DFLASH2_MAX_LAYERS];
};

// Flags for forward_tokens / spec_step
#define LFM3_FWD_FLAG_USE_F16_HMX       (1u << 0) // use HMX F16 instead of W8A8
#define LFM3_FWD_FLAG_NO_LOGITS         (1u << 1) // skip lm_head (prefill intermediate chunks)
#define LFM3_FWD_FLAG_CAPTURE_TAPS      (1u << 2) // capture target taps & inject into DFlash2 KV
#define LFM3_FWD_FLAG_SAVE_CONV_CKPT    (1u << 3) // snapshot va_conv_state into rt->conv_ckpt after forward
#define LFM3_FWD_FLAG_RESTORE_CONV_CKPT (1u << 4) // restore va_conv_state from rt->conv_ckpt before forward

#ifdef __cplusplus
}
#endif

#endif // LFM3_HTP_TYPES_H
