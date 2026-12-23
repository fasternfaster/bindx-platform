#ifndef LFM3_FORWARD_H
#define LFM3_FORWARD_H

#include <stdint.h>
#include <stdbool.h>
#include "htp-ctx.h"
#include "lfm3_htp_types.h"

#ifdef __cplusplus
extern "C" {
#endif

struct lfm3_runtime {
    struct lfm3_model_desc    desc;
    bool                      loaded;
    float                     inv_freq_full[64];
    float                     inv_freq_swa[64];
    float *                   conv_w_t;   // [n_conv_layers][l_cache][n_embd] transposed for 32-wide HVX
    float *                   conv_ckpt;  // [n_conv_layers][l_cache-1][n_embd] snapshot for multi-turn prefix reuse
    size_t                    conv_ckpt_bytes;

    struct dflash2_model_desc df2;
    bool                      df2_loaded;
    float                     df2_inv_freq[64];
};

// Shared HMX GEMM helpers implemented in lfm3_htp_main.c (with optional fused RMSNorm!)
int lfm3_run_hmx_gemm_2d_norm(
        struct htp_context * ctx,
        uint64_t w_va,
        uint64_t a_va,
        uint64_t d_va,
        uint32_t k,
        uint32_t n,
        uint32_t m,
        int wtype,
        bool use_w8a8,
        uint64_t norm_w_va,
        float norm_eps);

int lfm3_run_hmx_glu_2d_norm(
        struct htp_context * ctx,
        uint64_t w_gate_va,
        uint64_t w_up_va,
        uint64_t a_va,
        uint64_t d_va,
        uint32_t k,
        uint32_t n,
        uint32_t m,
        int wtype,
        bool use_w8a8,
        uint64_t norm_w_va,
        float norm_eps);

static inline int lfm3_run_hmx_gemm_2d(
        struct htp_context * ctx,
        uint64_t w_va,
        uint64_t a_va,
        uint64_t d_va,
        uint32_t k,
        uint32_t n,
        uint32_t m,
        int wtype,
        bool use_w8a8) {
    return lfm3_run_hmx_gemm_2d_norm(ctx, w_va, a_va, d_va, k, n, m, wtype, use_w8a8, 0, 0.0f);
}

static inline int lfm3_run_hmx_glu_2d(
        struct htp_context * ctx,
        uint64_t w_gate_va,
        uint64_t w_up_va,
        uint64_t a_va,
        uint64_t d_va,
        uint32_t k,
        uint32_t n,
        uint32_t m,
        int wtype,
        bool use_w8a8) {
    return lfm3_run_hmx_glu_2d_norm(ctx, w_gate_va, w_up_va, a_va, d_va, k, n, m, wtype, use_w8a8, 0, 0.0f);
}

// Shared utility kernels from lfm3_forward.c
void lfm3_dcache_flush(void * ptr, size_t bytes);
void lfm3_dcache_inv(void * ptr, size_t bytes);
void lfm3_dequant_q6_k_row(const void * blocks, float * dst, uint32_t n_embd);
void lfm3_run_rms_norm(struct htp_context * ctx, const float * src, const float * w, float * dst, uint32_t m, uint32_t dim, float eps);
void lfm3_run_post_norm_add(struct htp_context * ctx, float * h, const float * op_out, const float * post_w, uint32_t m, uint32_t dim, float eps);
int32_t lfm3_run_argmax(struct htp_context * ctx, const float * logits, uint32_t n_vocab, float * out_max_val);

int  lfm3_rt_load(struct lfm3_runtime * rt, const struct lfm3_model_desc * desc);
void lfm3_rt_reset(struct lfm3_runtime * rt);

int lfm3_rt_forward(
        struct htp_context * ctx,
        struct lfm3_runtime * rt,
        const int32_t * tokens,
        int32_t n_tokens,
        int32_t start_pos,
        uint32_t flags,
        int32_t * out_token,
        float * out_max_logit);

// Stage 2 DFlash2 + Speculative Tree Verify (lfm3_dflash2.c)
int lfm3_df2_load(struct lfm3_runtime * rt, const struct dflash2_model_desc * df2);
int lfm3_df2_inject(
        struct htp_context * ctx,
        struct lfm3_runtime * rt,
        uint64_t taps_va,
        uint32_t n_tok,
        uint32_t start_pos,
        bool use_w8a8);

int lfm3_df2_spec_step(
        struct htp_context * ctx,
        struct lfm3_runtime * rt,
        int32_t anchor_tok,
        int32_t cur_pos,
        uint32_t tree_size,
        float temp,
        int32_t top_k,
        uint64_t rng_seed,
        uint32_t flags,
        int32_t * out_tokens,
        int32_t max_out_tokens,
        int32_t * out_n_accepted,
        uint64_t * out_draft_us,
        uint64_t * out_verify_us,
        uint64_t * out_commit_us);

#ifdef __cplusplus
}
#endif

#endif // LFM3_FORWARD_H
