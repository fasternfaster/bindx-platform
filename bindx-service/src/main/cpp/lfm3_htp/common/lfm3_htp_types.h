#ifndef LFM3_HTP_TYPES_H
#define LFM3_HTP_TYPES_H

#include <stdint.h>

#ifdef __cplusplus
extern "C" {
#endif

#define LFM3_MAX_LAYERS   32
#define LFM3_MAX_BATCH    32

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
    uint32_t max_seq_len;      // e.g. 4096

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
    uint64_t va_scratch;       // F32  scratch arena (>= 32 MB)

    struct lfm3_layer_desc layers[LFM3_MAX_LAYERS];
};

// Flags for forward_tokens
#define LFM3_FWD_FLAG_USE_F16_HMX  (1u << 0) // use HMX F16 instead of W8A8 (for parity check)
#define LFM3_FWD_FLAG_NO_LOGITS    (1u << 1) // skip lm_head (prefill intermediate chunks)

#ifdef __cplusplus
}
#endif

#endif // LFM3_HTP_TYPES_H
