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
    struct lfm3_model_desc desc;
    bool loaded;
    float inv_freq_full[64];
    float inv_freq_swa[64];
};

// Shared HMX GEMM helpers implemented in lfm3_htp_main.c
int lfm3_run_hmx_gemm_2d(
        struct htp_context * ctx,
        uint64_t w_va,
        uint64_t a_va,
        uint64_t d_va,
        uint32_t k,
        uint32_t n,
        uint32_t m,
        int wtype,
        bool use_w8a8);

int lfm3_run_hmx_glu_2d(
        struct htp_context * ctx,
        uint64_t w_gate_va,
        uint64_t w_up_va,
        uint64_t a_va,
        uint64_t d_va,
        uint32_t k,
        uint32_t n,
        uint32_t m,
        int wtype,
        bool use_w8a8);

int lfm3_rt_load(struct lfm3_runtime * rt, const struct lfm3_model_desc * desc);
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

#ifdef __cplusplus
}
#endif

#endif // LFM3_FORWARD_H
