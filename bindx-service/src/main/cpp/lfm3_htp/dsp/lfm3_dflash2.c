#include "lfm3_forward.h"

#include <math.h>
#include <string.h>
#include <HAP_farf.h>
#include <HAP_perf.h>
#include <qurt_memory.h>

#include "htp-ops.h"
#include "work-queue.h"
#include "hex-utils.h"
#include "hvx-base.h"
#include "hvx-reduce.h"
#include "hvx-exp.h"
#include "lfm3_hmx_fa.h"

static struct lfm3_hmx_fa_ctx g_df2_hmx_fa;

// --- HVX Vector Helpers for Attention, Gate, Top-K & Selector ---
static inline float hvx_dot_f32_aligned(const float * restrict a, const float * restrict b, uint32_t dim) {
    const HVX_Vector * va = (const HVX_Vector *) a;
    const HVX_Vector * vb = (const HVX_Vector *) b;
    const uint32_t nvec = dim >> 5;
    HVX_Vector s0 = Q6_V_vzero();
    HVX_Vector s1 = Q6_V_vzero();
    uint32_t k = 0;
    for (; k + 1 < nvec; k += 2) {
        s0 = Q6_Vqf32_vadd_Vqf32Vqf32(s0, Q6_Vqf32_vmpy_VsfVsf(va[k],     vb[k]));
        s1 = Q6_Vqf32_vadd_Vqf32Vqf32(s1, Q6_Vqf32_vmpy_VsfVsf(va[k + 1], vb[k + 1]));
    }
    if (k < nvec) {
        s0 = Q6_Vqf32_vadd_Vqf32Vqf32(s0, Q6_Vqf32_vmpy_VsfVsf(va[k], vb[k]));
    }
    HVX_Vector sum = Q6_Vsf_equals_Vqf32(Q6_Vqf32_vadd_Vqf32Vqf32(s0, s1));
    return hvx_vec_get_f32(hvx_vec_reduce_sum_f32(sum));
}

// 4-way batched dot (1 query q[4] x 4 FP16 keys) -> only 8 HVX registers (ZERO spills!)
static inline void hvx_dot4_q4_f16_128(
        const HVX_Vector q[4],
        const __fp16 * restrict k0,
        const __fp16 * restrict k1,
        const __fp16 * restrict k2,
        const __fp16 * restrict k3,
        float q_scale,
        float out[4]) {
    const HVX_Vector * vk0 = (const HVX_Vector *) k0;
    const HVX_Vector * vk1 = (const HVX_Vector *) k1;
    const HVX_Vector * vk2 = (const HVX_Vector *) k2;
    const HVX_Vector * vk3 = (const HVX_Vector *) k3;

    HVX_VectorPair p0a = hvx_vec_f16_to_f32(vk0[0]), p0b = hvx_vec_f16_to_f32(vk0[1]);
    HVX_Vector d0 = Q6_Vsf_equals_Vqf32(Q6_Vqf32_vadd_Vqf32Vqf32(
            Q6_Vqf32_vadd_Vqf32Vqf32(Q6_Vqf32_vmpy_VsfVsf(q[0], Q6_V_lo_W(p0a)), Q6_Vqf32_vmpy_VsfVsf(q[1], Q6_V_hi_W(p0a))),
            Q6_Vqf32_vadd_Vqf32Vqf32(Q6_Vqf32_vmpy_VsfVsf(q[2], Q6_V_lo_W(p0b)), Q6_Vqf32_vmpy_VsfVsf(q[3], Q6_V_hi_W(p0b)))));

    HVX_VectorPair p1a = hvx_vec_f16_to_f32(vk1[0]), p1b = hvx_vec_f16_to_f32(vk1[1]);
    HVX_Vector d1 = Q6_Vsf_equals_Vqf32(Q6_Vqf32_vadd_Vqf32Vqf32(
            Q6_Vqf32_vadd_Vqf32Vqf32(Q6_Vqf32_vmpy_VsfVsf(q[0], Q6_V_lo_W(p1a)), Q6_Vqf32_vmpy_VsfVsf(q[1], Q6_V_hi_W(p1a))),
            Q6_Vqf32_vadd_Vqf32Vqf32(Q6_Vqf32_vmpy_VsfVsf(q[2], Q6_V_lo_W(p1b)), Q6_Vqf32_vmpy_VsfVsf(q[3], Q6_V_hi_W(p1b)))));

    HVX_VectorPair p2a = hvx_vec_f16_to_f32(vk2[0]), p2b = hvx_vec_f16_to_f32(vk2[1]);
    HVX_Vector d2 = Q6_Vsf_equals_Vqf32(Q6_Vqf32_vadd_Vqf32Vqf32(
            Q6_Vqf32_vadd_Vqf32Vqf32(Q6_Vqf32_vmpy_VsfVsf(q[0], Q6_V_lo_W(p2a)), Q6_Vqf32_vmpy_VsfVsf(q[1], Q6_V_hi_W(p2a))),
            Q6_Vqf32_vadd_Vqf32Vqf32(Q6_Vqf32_vmpy_VsfVsf(q[2], Q6_V_lo_W(p2b)), Q6_Vqf32_vmpy_VsfVsf(q[3], Q6_V_hi_W(p2b)))));

    HVX_VectorPair p3a = hvx_vec_f16_to_f32(vk3[0]), p3b = hvx_vec_f16_to_f32(vk3[1]);
    HVX_Vector d3 = Q6_Vsf_equals_Vqf32(Q6_Vqf32_vadd_Vqf32Vqf32(
            Q6_Vqf32_vadd_Vqf32Vqf32(Q6_Vqf32_vmpy_VsfVsf(q[0], Q6_V_lo_W(p3a)), Q6_Vqf32_vmpy_VsfVsf(q[1], Q6_V_hi_W(p3a))),
            Q6_Vqf32_vadd_Vqf32Vqf32(Q6_Vqf32_vmpy_VsfVsf(q[2], Q6_V_lo_W(p3b)), Q6_Vqf32_vmpy_VsfVsf(q[3], Q6_V_hi_W(p3b)))));

    HVX_Vector_x4 x4 = { d0, d1, d2, d3 };
    HVX_Vector red = Q6_Vsf_equals_Vqf32(Q6_Vqf32_vmpy_VsfVsf(hvx_vec_reduce_sum_f32x4(x4), hvx_vec_splat_f32(q_scale)));
    float tmp[32] __attribute__((aligned(128)));
    *(HVX_Vector *) tmp = red;
    out[0] = tmp[0]; out[1] = tmp[1]; out[2] = tmp[2]; out[3] = tmp[3];
}

static inline HVX_Vector hvx_df2_dot_vhf2_128(const HVX_Vector qh[2], const __fp16 * restrict k16) {
    const HVX_Vector * vk = (const HVX_Vector *) k16;
    HVX_VectorPair p0 = Q6_Wsf_vmpy_VhfVhf(qh[0], vk[0]);
    HVX_VectorPair p1 = Q6_Wsf_vmpy_VhfVhf(qh[1], vk[1]);
    return Q6_Vsf_equals_Vqf32(Q6_Vqf32_vadd_Vqf32Vqf32(
            Q6_Vqf32_vadd_VsfVsf(Q6_V_lo_W(p0), Q6_V_hi_W(p0)),
            Q6_Vqf32_vadd_VsfVsf(Q6_V_lo_W(p1), Q6_V_hi_W(p1))));
}

static inline void hvx_df2_dot4_qh2_f16_128(
        const HVX_Vector qh[2],
        const __fp16 * restrict k0,
        const __fp16 * restrict k1,
        const __fp16 * restrict k2,
        const __fp16 * restrict k3,
        HVX_Vector scale_v,
        float out[4]) {
    HVX_Vector_x4 x4 = {
        hvx_df2_dot_vhf2_128(qh, k0),
        hvx_df2_dot_vhf2_128(qh, k1),
        hvx_df2_dot_vhf2_128(qh, k2),
        hvx_df2_dot_vhf2_128(qh, k3),
    };
    HVX_Vector red = Q6_Vsf_equals_Vqf32(Q6_Vqf32_vmpy_VsfVsf(hvx_vec_reduce_sum_f32x4(x4), scale_v));
    float tmp[32] __attribute__((aligned(128)));
    *(HVX_Vector *) tmp = red;
    out[0] = tmp[0]; out[1] = tmp[1]; out[2] = tmp[2]; out[3] = tmp[3];
}

static inline float hvx_dot_q4_k16_128(const HVX_Vector q[4], const __fp16 * restrict k16) {
    const HVX_Vector * vk = (const HVX_Vector *) k16;
    HVX_VectorPair p0 = hvx_vec_f16_to_f32(vk[0]);
    HVX_VectorPair p1 = hvx_vec_f16_to_f32(vk[1]);
    HVX_Vector s0 = Q6_Vqf32_vmpy_VsfVsf(q[0], Q6_V_lo_W(p0));
    HVX_Vector s1 = Q6_Vqf32_vmpy_VsfVsf(q[1], Q6_V_hi_W(p0));
    HVX_Vector s2 = Q6_Vqf32_vmpy_VsfVsf(q[2], Q6_V_lo_W(p1));
    HVX_Vector s3 = Q6_Vqf32_vmpy_VsfVsf(q[3], Q6_V_hi_W(p1));
    HVX_Vector sum = Q6_Vsf_equals_Vqf32(Q6_Vqf32_vadd_Vqf32Vqf32(
            Q6_Vqf32_vadd_Vqf32Vqf32(s0, s1), Q6_Vqf32_vadd_Vqf32Vqf32(s2, s3)));
    return hvx_vec_get_f32(hvx_vec_reduce_sum_f32(sum));
}

static inline float hvx_dot_q4_f32_128(const HVX_Vector q[4], const float * restrict kf) {
    const HVX_Vector * vk = (const HVX_Vector *) kf;
    HVX_Vector s0 = Q6_Vqf32_vmpy_VsfVsf(q[0], vk[0]);
    HVX_Vector s1 = Q6_Vqf32_vmpy_VsfVsf(q[1], vk[1]);
    HVX_Vector s2 = Q6_Vqf32_vmpy_VsfVsf(q[2], vk[2]);
    HVX_Vector s3 = Q6_Vqf32_vmpy_VsfVsf(q[3], vk[3]);
    HVX_Vector sum = Q6_Vsf_equals_Vqf32(Q6_Vqf32_vadd_Vqf32Vqf32(
            Q6_Vqf32_vadd_Vqf32Vqf32(s0, s1), Q6_Vqf32_vadd_Vqf32Vqf32(s2, s3)));
    return hvx_vec_get_f32(hvx_vec_reduce_sum_f32(sum));
}

static inline void hvx_acc_f16_128(HVX_Vector acc[4], const __fp16 * restrict v16, HVX_Vector pv) {
    const HVX_Vector * vv = (const HVX_Vector *) v16;
    HVX_VectorPair p0 = hvx_vec_f16_to_f32(vv[0]);
    HVX_VectorPair p1 = hvx_vec_f16_to_f32(vv[1]);
    acc[0] = Q6_Vsf_equals_Vqf32(Q6_Vqf32_vadd_Vqf32Vsf(Q6_Vqf32_vmpy_VsfVsf(pv, Q6_V_lo_W(p0)), acc[0]));
    acc[1] = Q6_Vsf_equals_Vqf32(Q6_Vqf32_vadd_Vqf32Vsf(Q6_Vqf32_vmpy_VsfVsf(pv, Q6_V_hi_W(p0)), acc[1]));
    acc[2] = Q6_Vsf_equals_Vqf32(Q6_Vqf32_vadd_Vqf32Vsf(Q6_Vqf32_vmpy_VsfVsf(pv, Q6_V_lo_W(p1)), acc[2]));
    acc[3] = Q6_Vsf_equals_Vqf32(Q6_Vqf32_vadd_Vqf32Vsf(Q6_Vqf32_vmpy_VsfVsf(pv, Q6_V_hi_W(p1)), acc[3]));
}

static inline void hvx_acc_f32_128(HVX_Vector acc[4], const float * restrict vf, HVX_Vector pv) {
    const HVX_Vector * vv = (const HVX_Vector *) vf;
    acc[0] = Q6_Vsf_equals_Vqf32(Q6_Vqf32_vadd_Vqf32Vsf(Q6_Vqf32_vmpy_VsfVsf(pv, vv[0]), acc[0]));
    acc[1] = Q6_Vsf_equals_Vqf32(Q6_Vqf32_vadd_Vqf32Vsf(Q6_Vqf32_vmpy_VsfVsf(pv, vv[1]), acc[1]));
    acc[2] = Q6_Vsf_equals_Vqf32(Q6_Vqf32_vadd_Vqf32Vsf(Q6_Vqf32_vmpy_VsfVsf(pv, vv[2]), acc[2]));
    acc[3] = Q6_Vsf_equals_Vqf32(Q6_Vqf32_vadd_Vqf32Vsf(Q6_Vqf32_vmpy_VsfVsf(pv, vv[3]), acc[3]));
}

struct __attribute__((packed)) lfm3_block_q8_0 {
    uint16_t d;
    int8_t   qs[32];
};

static inline void dequant_q8_0_row(const struct lfm3_block_q8_0 * blocks, float * dst, uint32_t dim) {
    const uint32_t nb = dim / 32;
    for (uint32_t b = 0; b < nb; ++b) {
        const float d = (float) (*(const __fp16 *) &blocks[b].d);
        const int8_t * qs = blocks[b].qs;
        float * y = dst + b * 32;
        for (int j = 0; j < 32; ++j) {
            y[j] = d * (float) qs[j];
        }
    }
}

int lfm3_df2_load(struct lfm3_runtime * rt, const struct dflash2_model_desc * df2) {
    if (!rt || !df2) return -1;
    rt->df2 = *df2;
    const uint32_t half = df2->head_dim / 2;
    for (uint32_t i = 0; i < half && i < 64; ++i) {
        rt->df2_inv_freq[i] = powf(df2->rope_freq_base, -2.0f * (float) i / (float) df2->head_dim);
    }
    rt->df2_loaded = true;
    return 0;
}

// --- DFlash2 Inject: project target taps -> fc + enc_out_norm -> 5L K/V into df2 KV cache ---
int lfm3_df2_inject(
        struct htp_context * ctx,
        struct lfm3_runtime * rt,
        uint64_t taps_va,
        uint32_t n_tok,
        uint32_t start_pos,
        bool use_w8a8) {
    if (!rt || !rt->df2_loaded || n_tok == 0) return 0;
    const struct dflash2_model_desc * df = &rt->df2;
    const uint32_t H     = df->n_embd;
    const uint32_t D     = df->head_dim;
    const uint32_t half  = D / 2;
    const uint32_t Hkv   = df->n_head_kv;
    const uint32_t KV_D  = Hkv * D;
    const uint32_t tap_d = df->n_target_layers * H;
    const float    inv_d = 1.0f / (float) D;

    // Use top of va_draft_scratch for inject scratch
    uint64_t sc = df->va_draft_scratch;
    uint64_t va_inpg = sc; sc += hex_round_up((size_t) LFM3_PREFILL_MAX_BATCH * H * sizeof(float), 4096);
    uint64_t va_kv   = sc; sc += hex_round_up((size_t) LFM3_PREFILL_MAX_BATCH * 2 * KV_D * sizeof(float), 4096);

    float * inpg_ptr = (float *) (uintptr_t) va_inpg;
    float * kv_ptr   = (float *) (uintptr_t) va_kv;

    // 1. fc: [n_tok, 10240] -> [n_tok, 2048] (use HMX F16 for K=10240 > 4 W8A8 groups)
    if (lfm3_run_hmx_gemm_2d(ctx, df->va_fc, taps_va, va_inpg, tap_d, H, n_tok, HTP_TYPE_Q4_0, false) != 0) {
        FARF(ERROR, "df2_inject: fc failed");
        return -1;
    }
    lfm3_dcache_inv(inpg_ptr, (size_t) n_tok * H * sizeof(float));

    // 2. enc.output_norm (in-place)
    lfm3_run_rms_norm(ctx, inpg_ptr, (const float *) (uintptr_t) df->va_enc_out_norm, inpg_ptr, n_tok, H, df->rms_eps);
    lfm3_dcache_flush(inpg_ptr, (size_t) n_tok * H * sizeof(float));

    // 3. For each of 5 drafter layers: project KV, k_norm + RoPE, store FP16 into df2 KV cache
    const size_t kv_layer_elems = (size_t) 2 * rt->desc.max_seq_len * KV_D;
    for (uint32_t dl = 0; dl < df->n_layer; ++dl) {
        const struct dflash2_layer_desc * L = &df->layers[dl];
        if (lfm3_run_hmx_gemm_2d(ctx, L->va_kv_only, va_inpg, va_kv, H, 2 * KV_D, n_tok, HTP_TYPE_Q4_0, use_w8a8) != 0) {
            FARF(ERROR, "df2_inject: layer %u kv failed", dl);
            return -1;
        }
        lfm3_dcache_inv(kv_ptr, (size_t) n_tok * 2 * KV_D * sizeof(float));

        const float * k_norm_w = (const float *) (uintptr_t) L->va_k_norm;
        __fp16 * kv_base = (__fp16 *) (uintptr_t) df->va_draft_kv_cache + (size_t) dl * kv_layer_elems;
        __fp16 * k_cache = kv_base;
        __fp16 * v_cache = kv_base + (size_t) rt->desc.max_seq_len * KV_D;

        for (uint32_t t = 0; t < n_tok; ++t) {
            const uint32_t pos = start_pos + t;
            const float * k_in = kv_ptr + (size_t) t * (2 * KV_D);
            const float * v_in = k_in + KV_D;

            float cos_t[64], sin_t[64];
            for (uint32_t i = 0; i < half; ++i) {
                float theta = (float) pos * rt->df2_inv_freq[i];
                cos_t[i] = cosf(theta);
                sin_t[i] = sinf(theta);
            }

            for (uint32_t h = 0; h < Hkv; ++h) {
                const float * kh = k_in + h * D;
                const float * vh = v_in + h * D;
                float ss = 0.0f;
                for (uint32_t d = 0; d < D; ++d) ss += kh[d] * kh[d];
                float sc_k = 1.0f / sqrtf(ss * inv_d + df->rms_eps);
                float kn[128];
                for (uint32_t d = 0; d < D; ++d) kn[d] = kh[d] * sc_k * k_norm_w[d];
                __fp16 * kc_h = k_cache + ((size_t) h * rt->desc.max_seq_len + pos) * D;
                __fp16 * vc_h = v_cache + ((size_t) h * rt->desc.max_seq_len + pos) * D;
                for (uint32_t i = 0; i < half; ++i) {
                    float x0 = kn[i], x1 = kn[i + half];
                    kc_h[i]        = (__fp16) (x0 * cos_t[i] - x1 * sin_t[i]);
                    kc_h[i + half] = (__fp16) (x0 * sin_t[i] + x1 * cos_t[i]);
                }
                for (uint32_t d = 0; d < D; ++d) {
                    vc_h[d] = (__fp16) vh[d];
                }
            }
        }
    }
    return 0;
}

// --- DFlash2 Dynamic 2-Tap Grouped Conv (parallel over tokens) ---
struct df2_conv_args {
    const float * src;     // [B, H]
    const float * dyn;     // [B, 512] -> [t][side][tap][g]
    const float * base;    // [2][2][H]
    float *       dst;     // [B, H]
    uint32_t      B;
    uint32_t      H;
    uint32_t      n_groups;
    uint32_t      g_size;
    uint32_t      side;
};

static void df2_conv_worker(const htp_thread_t * th, unsigned int n, unsigned int i, void * data) {
    (void) th;
    const struct df2_conv_args * a = (const struct df2_conv_args *) data;
    const uint32_t H = a->H;
    const uint32_t ng = a->n_groups; // 128
    const uint32_t nvec = H >> 5;    // 64 (each vector = 2 groups of 16)
    const HVX_Vector * restrict vb0 = (const HVX_Vector *) (a->base + (size_t) (a->side * 2 + 0) * H);
    const HVX_Vector * restrict vb1 = (const HVX_Vector *) (a->base + (size_t) (a->side * 2 + 1) * H);
    const uint32_t dyn_side_off = a->side * 2 * ng;
    const HVX_VectorPred mask_lo16 = Q6_Q_vsetq_R(16 * sizeof(float));

    for (uint32_t t = i; t < a->B; t += n) {
        const HVX_Vector * restrict vx0 = (const HVX_Vector *) (a->src + (size_t) t * H);
        const HVX_Vector * restrict vx1 = (t > 0) ? (const HVX_Vector *) (a->src + (size_t) (t - 1) * H) : NULL;
        const float * d0 = a->dyn + (size_t) t * (4 * ng) + dyn_side_off;
        const float * d1 = d0 + ng;
        HVX_Vector * restrict vout = (HVX_Vector *) (a->dst + (size_t) t * H);

        if (vx1) {
            for (uint32_t v = 0; v < nvec; ++v) {
                const uint32_t g = v << 1;
                HVX_Vector vd0 = Q6_V_vmux_QVV(mask_lo16, hvx_vec_splat_f32(d0[g]), hvx_vec_splat_f32(d0[g + 1]));
                HVX_Vector vd1 = Q6_V_vmux_QVV(mask_lo16, hvx_vec_splat_f32(d1[g]), hvx_vec_splat_f32(d1[g + 1]));
                HVX_Vector w0  = Q6_Vsf_equals_Vqf32(Q6_Vqf32_vadd_VsfVsf(vb0[v], vd0));
                HVX_Vector w1  = Q6_Vsf_equals_Vqf32(Q6_Vqf32_vadd_VsfVsf(vb1[v], vd1));
                HVX_Vector acc = Q6_Vqf32_vadd_Vqf32Vqf32(
                        Q6_Vqf32_vmpy_VsfVsf(w0, vx0[v]),
                        Q6_Vqf32_vmpy_VsfVsf(w1, vx1[v]));
                vout[v] = Q6_Vsf_equals_Vqf32(acc);
            }
        } else {
            for (uint32_t v = 0; v < nvec; ++v) {
                const uint32_t g = v << 1;
                HVX_Vector vd0 = Q6_V_vmux_QVV(mask_lo16, hvx_vec_splat_f32(d0[g]), hvx_vec_splat_f32(d0[g + 1]));
                HVX_Vector w0  = Q6_Vsf_equals_Vqf32(Q6_Vqf32_vadd_VsfVsf(vb0[v], vd0));
                vout[v] = Q6_Vsf_equals_Vqf32(Q6_Vqf32_vmpy_VsfVsf(w0, vx0[v]));
            }
        }
    }
}

// --- DFlash2 Non-Causal Cross+Self GQA Attention (parallel over 16 heads) ---
struct df2_attn_args {
    float *        qkv;       // [B, H + 2*KV_D]
    const float *  q_norm_w;
    const float *  k_norm_w;
    const float *  cos_tab;   // [B][64] precomputed
    const float *  sin_tab;   // [B][64] precomputed
    const __fp16 * k_cache;   // [n_head_kv][max_seq_len][D]
    const __fp16 * v_cache;   // [n_head_kv][max_seq_len][D]
    __fp16 *       vtcm_k;    // optional VTCM mirror [n_head_kv][cur_pos][D]
    __fp16 *       vtcm_v;    // optional VTCM mirror [n_head_kv][cur_pos][D]
    float *        attn_out;  // [B, H]
    uint32_t       B;
    uint32_t       cur_pos;
    uint32_t       max_seq_len;
    uint32_t       H;
    uint32_t       n_head;
    uint32_t       n_head_kv;
    uint32_t       D;
    float          rms_eps;
};

static void df2_attn_prep_qk_worker(const htp_thread_t * th, unsigned int n, unsigned int idx, void * data) {
    (void) th;
    const struct df2_attn_args * a = (const struct df2_attn_args *) data;
    const uint32_t D = a->D;
    const uint32_t kv_dim = a->n_head_kv * D;
    const uint32_t stride = a->H + 2 * kv_dim;
    const float inv_d = 1.0f / (float) D;
    const HVX_Vector * vqw = (const HVX_Vector *) a->q_norm_w;
    const HVX_Vector * vkw = (const HVX_Vector *) a->k_norm_w;

    if (a->vtcm_k && idx < a->n_head_kv && a->cur_pos > 0) {
        const size_t copy_bytes = (size_t) a->cur_pos * D * sizeof(__fp16);
        memcpy(a->vtcm_k + (size_t) idx * a->cur_pos * D,
               a->k_cache + (size_t) idx * a->max_seq_len * D,
               copy_bytes);
        memcpy(a->vtcm_v + (size_t) idx * a->cur_pos * D,
               a->v_cache + (size_t) idx * a->max_seq_len * D,
               copy_bytes);
    }

    for (uint32_t t = idx; t < a->B; t += n) {
        float * q_base = a->qkv + (size_t) t * stride;
        float * k_base = q_base + a->H;
        const HVX_Vector * vc = (const HVX_Vector *) (a->cos_tab + (size_t) t * 64);
        const HVX_Vector * vs = (const HVX_Vector *) (a->sin_tab + (size_t) t * 64);

        for (uint32_t h = 0; h < a->n_head; ++h) {
            HVX_Vector * vq = (HVX_Vector *) (q_base + h * D);
            float ss = hvx_dot_f32_aligned((const float *) vq, (const float *) vq, D);
            HVX_Vector vsc = hvx_vec_splat_f32(1.0f / sqrtf(ss * inv_d + a->rms_eps));
            for (int k = 0; k < 2; ++k) {
                HVX_Vector x0 = Q6_Vsf_equals_Vqf32(Q6_Vqf32_vmpy_VsfVsf(Q6_Vsf_equals_Vqf32(Q6_Vqf32_vmpy_VsfVsf(vq[k],     vsc)), vqw[k]));
                HVX_Vector x1 = Q6_Vsf_equals_Vqf32(Q6_Vqf32_vmpy_VsfVsf(Q6_Vsf_equals_Vqf32(Q6_Vqf32_vmpy_VsfVsf(vq[k + 2], vsc)), vqw[k + 2]));
                vq[k]     = Q6_Vsf_equals_Vqf32(Q6_Vqf32_vsub_Vqf32Vqf32(Q6_Vqf32_vmpy_VsfVsf(x0, vc[k]), Q6_Vqf32_vmpy_VsfVsf(x1, vs[k])));
                vq[k + 2] = Q6_Vsf_equals_Vqf32(Q6_Vqf32_vadd_Vqf32Vqf32(Q6_Vqf32_vmpy_VsfVsf(x0, vs[k]), Q6_Vqf32_vmpy_VsfVsf(x1, vc[k])));
            }
        }
        for (uint32_t h = 0; h < a->n_head_kv; ++h) {
            HVX_Vector * vk = (HVX_Vector *) (k_base + h * D);
            float ss = hvx_dot_f32_aligned((const float *) vk, (const float *) vk, D);
            HVX_Vector vsc = hvx_vec_splat_f32(1.0f / sqrtf(ss * inv_d + a->rms_eps));
            for (int k = 0; k < 2; ++k) {
                HVX_Vector x0 = Q6_Vsf_equals_Vqf32(Q6_Vqf32_vmpy_VsfVsf(Q6_Vsf_equals_Vqf32(Q6_Vqf32_vmpy_VsfVsf(vk[k],     vsc)), vkw[k]));
                HVX_Vector x1 = Q6_Vsf_equals_Vqf32(Q6_Vqf32_vmpy_VsfVsf(Q6_Vsf_equals_Vqf32(Q6_Vqf32_vmpy_VsfVsf(vk[k + 2], vsc)), vkw[k + 2]));
                vk[k]     = Q6_Vsf_equals_Vqf32(Q6_Vqf32_vsub_Vqf32Vqf32(Q6_Vqf32_vmpy_VsfVsf(x0, vc[k]), Q6_Vqf32_vmpy_VsfVsf(x1, vs[k])));
                vk[k + 2] = Q6_Vsf_equals_Vqf32(Q6_Vqf32_vadd_Vqf32Vqf32(Q6_Vqf32_vmpy_VsfVsf(x0, vs[k]), Q6_Vqf32_vmpy_VsfVsf(x1, vc[k])));
            }
        }
    }
}

static void df2_attn_sdpa_worker(const htp_thread_t * th, unsigned int n, unsigned int i, void * data) {
    (void) th;
    const struct df2_attn_args * a = (const struct df2_attn_args *) data;
    const uint32_t D = a->D;
    const uint32_t kv_dim = a->n_head_kv * D;
    const uint32_t stride = a->H + 2 * kv_dim;
    const uint32_t gqa = a->n_head / a->n_head_kv;
    const float q_scale = 1.0f / sqrtf((float) D);
    const uint32_t kv_stride = a->vtcm_k ? a->cur_pos : a->max_seq_len;
    const __fp16 * k_base = a->vtcm_k ? a->vtcm_k : a->k_cache;
    const __fp16 * v_base = a->vtcm_v ? a->vtcm_v : a->v_cache;

    // 16 heads x B tokens = 256 balanced tasks across 6 HVX threads, only 8 HVX regs (ZERO spills)!
    const uint32_t total = a->n_head * a->B;
    for (uint32_t tid = i; tid < total; tid += n) {
        const uint32_t hq  = tid & 15u;
        const uint32_t t   = tid >> 4;
        const uint32_t hkv = hq / gqa;
        const __fp16 * kc_head = k_base + (size_t) hkv * kv_stride * D;
        const __fp16 * vc_head = v_base + (size_t) hkv * kv_stride * D;

        const HVX_Vector * qv_ptr = (const HVX_Vector *) (a->qkv + (size_t) t * stride + hq * D);
        HVX_Vector qv[4]  = { qv_ptr[0], qv_ptr[1], qv_ptr[2], qv_ptr[3] };
        HVX_Vector qh[2]  = { hvx_vec_f32_to_f16(qv[0], qv[1]), hvx_vec_f32_to_f16(qv[2], qv[3]) };
        const HVX_Vector scale_v = hvx_vec_splat_f32(q_scale);
        HVX_Vector acc[4] = { Q6_V_vzero(), Q6_V_vzero(), Q6_V_vzero(), Q6_V_vzero() };
        float m_max = -1e30f;
        float l_sum = 0.0f;

        float scores[32] __attribute__((aligned(128)));
        float probs[32]  __attribute__((aligned(128)));

        for (uint32_t kp0 = 0; kp0 < a->cur_pos; kp0 += 32) {
            const uint32_t cnt = (a->cur_pos - kp0 < 32) ? (a->cur_pos - kp0) : 32;
            if (kp0 + 32 < a->cur_pos) {
                const uint32_t ncnt = (a->cur_pos - (kp0 + 32) < 32) ? (a->cur_pos - (kp0 + 32)) : 32;
                hex_l2fetch_block(kc_head + (size_t) (kp0 + 32) * D, (size_t) ncnt * D * sizeof(__fp16));
            }
            uint32_t j = 0;
            for (; j + 3 < cnt; j += 4) {
                hvx_df2_dot4_qh2_f16_128(qh,
                        kc_head + (size_t) (kp0 + j + 0) * D,
                        kc_head + (size_t) (kp0 + j + 1) * D,
                        kc_head + (size_t) (kp0 + j + 2) * D,
                        kc_head + (size_t) (kp0 + j + 3) * D,
                        scale_v, &scores[j]);
            }
            for (; j < cnt; ++j) scores[j] = hvx_vec_get_f32(hvx_vec_reduce_sum_f32(hvx_df2_dot_vhf2_128(qh, kc_head + (size_t) (kp0 + j) * D))) * q_scale;
            for (uint32_t u = cnt; u < 32; ++u) scores[u] = -1e30f;

            HVX_Vector sv = *(const HVX_Vector *) scores;
            const float bmax = hvx_vec_get_f32(hvx_vec_reduce_max_f32(sv));
            const float new_max = (bmax > m_max) ? bmax : m_max;
            if (m_max > -1e29f && new_max > m_max) {
                const float rescale = expf(m_max - new_max);
                const HVX_Vector rv = hvx_vec_splat_f32(rescale);
                acc[0] = Q6_Vsf_equals_Vqf32(Q6_Vqf32_vmpy_VsfVsf(acc[0], rv));
                acc[1] = Q6_Vsf_equals_Vqf32(Q6_Vqf32_vmpy_VsfVsf(acc[1], rv));
                acc[2] = Q6_Vsf_equals_Vqf32(Q6_Vqf32_vmpy_VsfVsf(acc[2], rv));
                acc[3] = Q6_Vsf_equals_Vqf32(Q6_Vqf32_vmpy_VsfVsf(acc[3], rv));
                l_sum *= rescale;
            }
            m_max = new_max;
            if (bmax < m_max - 12.0f) continue;

            HVX_Vector pv = hvx_vec_exp_f32(Q6_Vsf_equals_Vqf32(Q6_Vqf32_vsub_VsfVsf(sv, hvx_vec_splat_f32(m_max))));
            *(HVX_Vector *) probs = pv;
            for (uint32_t u = 0; u < cnt; ++u) {
                const float p = probs[u];
                l_sum += p;
                if (p > 1e-6f) hvx_acc_f16_128(acc, vc_head + (size_t) (kp0 + u) * D, hvx_vec_splat_f32(p));
            }
        }

        for (uint32_t j = 0; j < a->B; ++j) {
            const float * kj = a->qkv + (size_t) j * stride + a->H + hkv * D;
            scores[j] = hvx_dot_q4_f32_128(qv, kj) * q_scale;
        }
        for (uint32_t u = a->B; u < 32; ++u) scores[u] = -1e30f;

        HVX_Vector sv = *(const HVX_Vector *) scores;
        const float bmax = hvx_vec_get_f32(hvx_vec_reduce_max_f32(sv));
        const float new_max = (bmax > m_max) ? bmax : m_max;
        if (m_max > -1e29f && new_max > m_max) {
            const float rescale = expf(m_max - new_max);
            const HVX_Vector rv = hvx_vec_splat_f32(rescale);
            acc[0] = Q6_Vsf_equals_Vqf32(Q6_Vqf32_vmpy_VsfVsf(acc[0], rv));
            acc[1] = Q6_Vsf_equals_Vqf32(Q6_Vqf32_vmpy_VsfVsf(acc[1], rv));
            acc[2] = Q6_Vsf_equals_Vqf32(Q6_Vqf32_vmpy_VsfVsf(acc[2], rv));
            acc[3] = Q6_Vsf_equals_Vqf32(Q6_Vqf32_vmpy_VsfVsf(acc[3], rv));
            l_sum *= rescale;
        }
        m_max = new_max;
        HVX_Vector pv = hvx_vec_exp_f32(Q6_Vsf_equals_Vqf32(Q6_Vqf32_vsub_VsfVsf(sv, hvx_vec_splat_f32(m_max))));
        *(HVX_Vector *) probs = pv;
        for (uint32_t u = 0; u < a->B; ++u) {
            const float p = probs[u];
            l_sum += p;
            if (p > 1e-6f) {
                const float * vj = a->qkv + (size_t) u * stride + a->H + kv_dim + hkv * D;
                hvx_acc_f32_128(acc, vj, hvx_vec_splat_f32(p));
            }
        }

        const HVX_Vector inv_lv = hvx_vec_splat_f32(1.0f / l_sum);
        HVX_Vector * dst = (HVX_Vector *) (a->attn_out + (size_t) t * a->H + hq * D);
        dst[0] = Q6_Vsf_equals_Vqf32(Q6_Vqf32_vmpy_VsfVsf(acc[0], inv_lv));
        dst[1] = Q6_Vsf_equals_Vqf32(Q6_Vqf32_vmpy_VsfVsf(acc[1], inv_lv));
        dst[2] = Q6_Vsf_equals_Vqf32(Q6_Vqf32_vmpy_VsfVsf(acc[2], inv_lv));
        dst[3] = Q6_Vsf_equals_Vqf32(Q6_Vqf32_vmpy_VsfVsf(acc[3], inv_lv));
    }
}

// --- Top-K (K = 16) + Top-16 Probability Mass cm[p] (Liquid AI lfm3-metal trick!) ---
struct df2_topk_args {
    const float *   logits;    // [n_pos, draft_vocab]
    const int32_t * d2t;       // optional [draft_vocab]
    uint32_t        n_pos;     // 15
    uint32_t        vocab;
    int32_t         cand_id[15][16];
    float           cand_val[15][16];
    float           cm[15];    // log(sum_top16 / sum_full_vocab)
};

static void df2_topk_worker(const htp_thread_t * th, unsigned int n, unsigned int i, void * data) {
    (void) th;
    struct df2_topk_args * a = (struct df2_topk_args *) data;
    for (uint32_t p = i; p < a->n_pos; p += n) {
        const float * row = a->logits + (size_t) p * a->vocab;
        int32_t ids[16];
        float   vals[16];
        for (int k = 0; k < 16; ++k) { ids[k] = 0; vals[k] = -1e30f; }
        float min_v = -1e30f;
        int   min_k = 0;

        uint32_t v = 0;
        const uint32_t v_vec_end = a->vocab & ~127u;
        for (; v < v_vec_end; v += 128) {
            const HVX_Vector * vp = (const HVX_Vector *) (row + v);
            HVX_Vector vm = Q6_Vsf_vmax_VsfVsf(
                    Q6_Vsf_vmax_VsfVsf(vp[0], vp[1]),
                    Q6_Vsf_vmax_VsfVsf(vp[2], vp[3]));
            if (hvx_vec_get_f32(hvx_vec_reduce_max_f32(vm)) <= min_v) continue;
            for (uint32_t u = 0; u < 128; ++u) {
                const float x = row[v + u];
                if (x > min_v) {
                    vals[min_k] = x; ids[min_k] = (int32_t) (v + u);
                    min_v = vals[0]; min_k = 0;
                    for (int k = 1; k < 16; ++k) if (vals[k] < min_v) { min_v = vals[k]; min_k = k; }
                }
            }
        }
        for (; v < a->vocab; ++v) {
            const float x = row[v];
            if (x > min_v) {
                vals[min_k] = x; ids[min_k] = (int32_t) v;
                min_v = vals[0]; min_k = 0;
                for (int k = 1; k < 16; ++k) if (vals[k] < min_v) { min_v = vals[k]; min_k = k; }
            }
        }
        for (int k = 1; k < 16; ++k) {
            float kv = vals[k]; int32_t ki = ids[k]; int j = k - 1;
            while (j >= 0 && vals[j] < kv) { vals[j + 1] = vals[j]; ids[j + 1] = ids[j]; --j; }
            vals[j + 1] = kv; ids[j + 1] = ki;
        }
        for (int k = 0; k < 16; ++k) {
            a->cand_id[p][k]  = a->d2t ? a->d2t[ids[k]] : ids[k];
            a->cand_val[p][k] = vals[k];
        }
        // Compute cm[p] = log(sum_{k<16} exp(u_k - max) / sum_{all} exp(row[v] - max))
        // Using cut_l = max_l - 6.0f skips >99% of 128-wide blocks in ~0.2 ms!
        const float max_l = vals[0];
        const float cut_l = max_l - 6.0f;
        const HVX_Vector vmax_v = hvx_vec_splat_f32(max_l);
        HVX_Vector vsum_all = Q6_V_vzero();
        for (v = 0; v < v_vec_end; v += 128) {
            const HVX_Vector * vp = (const HVX_Vector *) (row + v);
            HVX_Vector vm = Q6_Vsf_vmax_VsfVsf(Q6_Vsf_vmax_VsfVsf(vp[0], vp[1]), Q6_Vsf_vmax_VsfVsf(vp[2], vp[3]));
            if (hvx_vec_get_f32(hvx_vec_reduce_max_f32(vm)) < cut_l) continue;
            for (int b = 0; b < 4; ++b) {
                HVX_Vector e = hvx_vec_exp_f32(Q6_Vsf_equals_Vqf32(Q6_Vqf32_vsub_VsfVsf(vp[b], vmax_v)));
                vsum_all = Q6_Vqf32_vadd_Vqf32Vsf(vsum_all, e);
            }
        }
        float sum_all = hvx_vec_get_f32(hvx_vec_reduce_sum_f32(Q6_Vsf_equals_Vqf32(vsum_all)));
        float sum_top = 0.0f;
        for (int k = 0; k < 16; ++k) sum_top += expf(vals[k] - max_l);
        if (sum_all < sum_top) sum_all = sum_top;
        a->cm[p] = logf(sum_top / sum_all);
    }
}

// --- Tree-Aware Short-Conv Verify (HVX 32-wide, no mutation of committed conv_state!) ---
// conv_w_t: [7][H], state: [6][H]
struct sc_tree_args {
    const float *   bcx;        // [M, 3 * H]
    const float *   conv_w_t;   // [7, H]
    const float *   state;      // [6, H] committed state (read-only!)
    float *         tree_bx;    // [M, H] output saved bx for deferred conv_commit
    float *         out_y;      // [M, H]
    const int32_t * parent;     // [M]
    uint32_t        M;
    uint32_t        H;
};

static void shortconv_tree_worker(const htp_thread_t * th, unsigned int n, unsigned int i, void * data) {
    (void) th;
    const struct sc_tree_args * a = (const struct sc_tree_args *) data;
    const uint32_t H    = a->H;
    const uint32_t nvec = H >> 5;
    const uint32_t M    = a->M;
    const HVX_Vector * restrict wt = (const HVX_Vector *) a->conv_w_t;
    const HVX_Vector * restrict st = (const HVX_Vector *) a->state;

    // Precompute 6-step ancestor table for each tree node (32 x 6)
    int32_t anc[LFM3_MAX_BATCH][6];
    for (uint32_t t = 0; t < M; ++t) {
        int32_t p = a->parent[t];
        int32_t past_root = 0;
        for (int k = 5; k >= 0; --k) {
            if (p >= 0) {
                anc[t][k] = p;
                p = a->parent[p];
            } else {
                anc[t][k] = -((5 - past_root) + 1);
                past_root++;
            }
        }
    }

    for (uint32_t v = i; v < nvec; v += n) {
        const HVX_Vector w0 = wt[0 * nvec + v];
        const HVX_Vector w1 = wt[1 * nvec + v];
        const HVX_Vector w2 = wt[2 * nvec + v];
        const HVX_Vector w3 = wt[3 * nvec + v];
        const HVX_Vector w4 = wt[4 * nvec + v];
        const HVX_Vector w5 = wt[5 * nvec + v];
        const HVX_Vector w6 = wt[6 * nvec + v];

        const HVX_Vector stv[6] = {
            st[0 * nvec + v], st[1 * nvec + v], st[2 * nvec + v],
            st[3 * nvec + v], st[4 * nvec + v], st[5 * nvec + v],
        };

        HVX_Vector bx_local[LFM3_MAX_BATCH];
        for (uint32_t t = 0; t < M; ++t) {
            const HVX_Vector * row = (const HVX_Vector *) (a->bcx + (size_t) t * (3 * H));
            const HVX_Vector vb = row[0 * nvec + v];
            const HVX_Vector vc = row[1 * nvec + v];
            const HVX_Vector vx = row[2 * nvec + v];
            const HVX_Vector bx = Q6_Vsf_equals_Vqf32(Q6_Vqf32_vmpy_VsfVsf(vb, vx));
            bx_local[t] = bx;
            ((HVX_Vector *) (a->tree_bx + (size_t) t * H))[v] = bx;

            HVX_Vector v0 = (anc[t][0] >= 0) ? bx_local[anc[t][0]] : stv[-anc[t][0] - 1];
            HVX_Vector v1 = (anc[t][1] >= 0) ? bx_local[anc[t][1]] : stv[-anc[t][1] - 1];
            HVX_Vector v2 = (anc[t][2] >= 0) ? bx_local[anc[t][2]] : stv[-anc[t][2] - 1];
            HVX_Vector v3 = (anc[t][3] >= 0) ? bx_local[anc[t][3]] : stv[-anc[t][3] - 1];
            HVX_Vector v4 = (anc[t][4] >= 0) ? bx_local[anc[t][4]] : stv[-anc[t][4] - 1];
            HVX_Vector v5 = (anc[t][5] >= 0) ? bx_local[anc[t][5]] : stv[-anc[t][5] - 1];

            HVX_Vector acc = Q6_Vqf32_vmpy_VsfVsf(w0, v0);
            acc = Q6_Vqf32_vadd_Vqf32Vqf32(acc, Q6_Vqf32_vmpy_VsfVsf(w1, v1));
            acc = Q6_Vqf32_vadd_Vqf32Vqf32(acc, Q6_Vqf32_vmpy_VsfVsf(w2, v2));
            acc = Q6_Vqf32_vadd_Vqf32Vqf32(acc, Q6_Vqf32_vmpy_VsfVsf(w3, v3));
            acc = Q6_Vqf32_vadd_Vqf32Vqf32(acc, Q6_Vqf32_vmpy_VsfVsf(w4, v4));
            acc = Q6_Vqf32_vadd_Vqf32Vqf32(acc, Q6_Vqf32_vmpy_VsfVsf(w5, v5));
            acc = Q6_Vqf32_vadd_Vqf32Vqf32(acc, Q6_Vqf32_vmpy_VsfVsf(w6, bx));

            ((HVX_Vector *) (a->out_y + (size_t) t * H))[v] =
                    Q6_Vsf_equals_Vqf32(Q6_Vqf32_vmpy_VsfVsf(vc, Q6_Vsf_equals_Vqf32(acc)));
        }
    }
}

// --- Tree-Aware GQA Attention Verify (Head-Major KV + VTCM Mirror + Fused QKV+Gate!) ---
struct attn_tree_args {
    float *          qkv;        // [M, H + 2*KV_D + 32] (last 16 = fused attn_gate!)
    const float *    q_norm_w;
    const float *    k_norm_w;
    const float *    cos_tab;    // [16][64] precomputed per depth!
    const float *    sin_tab;    // [16][64]
    const __fp16 *   k_cache;    // committed [n_head_kv][max_seq_len][D]
    const __fp16 *   v_cache;    // committed [n_head_kv][max_seq_len][D]
    __fp16 *         vtcm_k;     // optional VTCM mirror [n_head_kv][win_len][D]
    __fp16 *         vtcm_v;     // optional VTCM mirror [n_head_kv][win_len][D]
    uint32_t         win_start;
    uint32_t         win_len;
    __fp16 *         tree_k;     // [n_head_kv][LFM3_MAX_BATCH][D]
    __fp16 *         tree_v;     // [n_head_kv][LFM3_MAX_BATCH][D]
    float *          attn_out;   // [M, H]
    const int32_t *  depth;      // [M]
    const uint32_t * anc_mask;   // [M] bit j set iff j is ancestor of t (including t)
    uint32_t         M;
    uint32_t         cur_pos;
    uint32_t         max_seq_len;
    uint32_t         kv_mask;
    uint32_t         H;
    uint32_t         n_head;
    uint32_t         n_head_kv;
    uint32_t         D;
    uint32_t         n_swa;
    uint32_t         is_swa;
    float            rms_eps;
};

static void attn_tree_prep_worker(const htp_thread_t * th, unsigned int n, unsigned int idx, void * data) {
    (void) th;
    const struct attn_tree_args * a = (const struct attn_tree_args *) data;
    const uint32_t D = a->D;
    const uint32_t kv_dim = a->n_head_kv * D;
    const uint32_t stride = a->H + 2 * kv_dim + 32;
    const float inv_d = 1.0f / (float) D;
    const HVX_Vector * vqw = (const HVX_Vector *) a->q_norm_w;
    const HVX_Vector * vkw = (const HVX_Vector *) a->k_norm_w;

    if (a->vtcm_k && idx < a->n_head_kv && a->win_len > 0) {
        __fp16 * dst_k = a->vtcm_k + (size_t) idx * a->win_len * D;
        __fp16 * dst_v = a->vtcm_v + (size_t) idx * a->win_len * D;
        const __fp16 * src_k = a->k_cache + (size_t) idx * a->max_seq_len * D;
        const __fp16 * src_v = a->v_cache + (size_t) idx * a->max_seq_len * D;
        if (!a->kv_mask) {
            const size_t copy_bytes = (size_t) a->win_len * D * sizeof(__fp16);
            memcpy(dst_k, src_k + (size_t) a->win_start * D, copy_bytes);
            memcpy(dst_v, src_v + (size_t) a->win_start * D, copy_bytes);
        } else {
            const uint32_t s0    = a->win_start & a->kv_mask;
            const uint32_t first = (s0 + a->win_len > a->max_seq_len) ? (a->max_seq_len - s0) : a->win_len;
            const size_t   b1    = (size_t) first * D * sizeof(__fp16);
            memcpy(dst_k, src_k + (size_t) s0 * D, b1);
            memcpy(dst_v, src_v + (size_t) s0 * D, b1);
            if (first < a->win_len) {
                const size_t b2 = (size_t) (a->win_len - first) * D * sizeof(__fp16);
                memcpy(dst_k + (size_t) first * D, src_k, b2);
                memcpy(dst_v + (size_t) first * D, src_v, b2);
            }
        }
    }

    for (uint32_t t = idx; t < a->M; t += n) {
        const uint32_t dep = (uint32_t) a->depth[t];
        const HVX_Vector * vc = (const HVX_Vector *) (a->cos_tab + (size_t) dep * 64);
        const HVX_Vector * vs = (const HVX_Vector *) (a->sin_tab + (size_t) dep * 64);
        float * q_base = a->qkv + (size_t) t * stride;
        float * k_base = q_base + a->H;
        float * v_base = k_base + kv_dim;

        for (uint32_t h = 0; h < a->n_head; ++h) {
            HVX_Vector * vq = (HVX_Vector *) (q_base + h * D);
            float ss = hvx_dot_f32_aligned((const float *) vq, (const float *) vq, D);
            HVX_Vector vsc = hvx_vec_splat_f32(1.0f / sqrtf(ss * inv_d + a->rms_eps));
            for (int k = 0; k < 2; ++k) {
                HVX_Vector x0 = Q6_Vsf_equals_Vqf32(Q6_Vqf32_vmpy_VsfVsf(Q6_Vsf_equals_Vqf32(Q6_Vqf32_vmpy_VsfVsf(vq[k],     vsc)), vqw[k]));
                HVX_Vector x1 = Q6_Vsf_equals_Vqf32(Q6_Vqf32_vmpy_VsfVsf(Q6_Vsf_equals_Vqf32(Q6_Vqf32_vmpy_VsfVsf(vq[k + 2], vsc)), vqw[k + 2]));
                vq[k]     = Q6_Vsf_equals_Vqf32(Q6_Vqf32_vsub_Vqf32Vqf32(Q6_Vqf32_vmpy_VsfVsf(x0, vc[k]), Q6_Vqf32_vmpy_VsfVsf(x1, vs[k])));
                vq[k + 2] = Q6_Vsf_equals_Vqf32(Q6_Vqf32_vadd_Vqf32Vqf32(Q6_Vqf32_vmpy_VsfVsf(x0, vs[k]), Q6_Vqf32_vmpy_VsfVsf(x1, vc[k])));
            }
        }
        for (uint32_t h = 0; h < a->n_head_kv; ++h) {
            HVX_Vector * vk = (HVX_Vector *) (k_base + h * D);
            const HVX_Vector * vv = (const HVX_Vector *) (v_base + h * D);
            float ss = hvx_dot_f32_aligned((const float *) vk, (const float *) vk, D);
            HVX_Vector vsc = hvx_vec_splat_f32(1.0f / sqrtf(ss * inv_d + a->rms_eps));
            HVX_Vector rk[4];
            for (int k = 0; k < 2; ++k) {
                HVX_Vector x0 = Q6_Vsf_equals_Vqf32(Q6_Vqf32_vmpy_VsfVsf(Q6_Vsf_equals_Vqf32(Q6_Vqf32_vmpy_VsfVsf(vk[k],     vsc)), vkw[k]));
                HVX_Vector x1 = Q6_Vsf_equals_Vqf32(Q6_Vqf32_vmpy_VsfVsf(Q6_Vsf_equals_Vqf32(Q6_Vqf32_vmpy_VsfVsf(vk[k + 2], vsc)), vkw[k + 2]));
                rk[k]     = Q6_Vsf_equals_Vqf32(Q6_Vqf32_vsub_Vqf32Vqf32(Q6_Vqf32_vmpy_VsfVsf(x0, vc[k]), Q6_Vqf32_vmpy_VsfVsf(x1, vs[k])));
                rk[k + 2] = Q6_Vsf_equals_Vqf32(Q6_Vqf32_vadd_Vqf32Vqf32(Q6_Vqf32_vmpy_VsfVsf(x0, vs[k]), Q6_Vqf32_vmpy_VsfVsf(x1, vc[k])));
            }
            HVX_Vector * dtk = (HVX_Vector *) (a->tree_k + ((size_t) h * LFM3_MAX_BATCH + t) * D);
            HVX_Vector * dtv = (HVX_Vector *) (a->tree_v + ((size_t) h * LFM3_MAX_BATCH + t) * D);
            dtk[0] = hvx_vec_f32_to_f16(rk[0], rk[1]);
            dtk[1] = hvx_vec_f32_to_f16(rk[2], rk[3]);
            dtv[0] = hvx_vec_f32_to_f16(vv[0], vv[1]);
            dtv[1] = hvx_vec_f32_to_f16(vv[2], vv[3]);
        }
    }
}

static void attn_tree_sdpa_worker(const htp_thread_t * th, unsigned int n, unsigned int i, void * data) {
    (void) th;
    const struct attn_tree_args * a = (const struct attn_tree_args *) data;
    const uint32_t D = a->D;
    const uint32_t kv_dim = a->n_head_kv * D;
    const uint32_t stride = a->H + 2 * kv_dim + 32;
    const uint32_t gqa = a->n_head / a->n_head_kv;
    const float q_scale = 1.0f / sqrtf((float) D);
    const bool use_vtcm = (a->vtcm_k != NULL);
    const uint32_t kv_stride = use_vtcm ? a->win_len : a->max_seq_len;
    const uint32_t kv_base_pos = use_vtcm ? a->win_start : 0;
    const __fp16 * k_src = use_vtcm ? a->vtcm_k : a->k_cache;
    const __fp16 * v_src = use_vtcm ? a->vtcm_v : a->v_cache;

    // 16 heads x M nodes = 16*M balanced tasks across 6 HVX threads, only 8 HVX regs (ZERO spills)!
    const uint32_t total = a->n_head * a->M;
    for (uint32_t tid = i; tid < total; tid += n) {
        const uint32_t hq  = tid & 15u;
        const uint32_t t   = tid >> 4;
        const uint32_t hkv = hq / gqa;
        const __fp16 * kc_head = k_src + (size_t) hkv * kv_stride * D;
        const __fp16 * vc_head = v_src + (size_t) hkv * kv_stride * D;
        const __fp16 * tk_head = a->tree_k + (size_t) hkv * LFM3_MAX_BATCH * D;
        const __fp16 * tv_head = a->tree_v + (size_t) hkv * LFM3_MAX_BATCH * D;

        const uint32_t pos = a->cur_pos + (uint32_t) a->depth[t];
        const uint32_t k_start = (a->is_swa && pos >= a->n_swa) ? (pos - a->n_swa + 1) : 0;
        const uint32_t k_commit_end = (k_start < a->cur_pos) ? a->cur_pos : k_start;

        const HVX_Vector * qv_ptr = (const HVX_Vector *) (a->qkv + (size_t) t * stride + hq * D);
        HVX_Vector qv[4]  = { qv_ptr[0], qv_ptr[1], qv_ptr[2], qv_ptr[3] };
        HVX_Vector qh[2]  = { hvx_vec_f32_to_f16(qv[0], qv[1]), hvx_vec_f32_to_f16(qv[2], qv[3]) };
        const HVX_Vector scale_v = hvx_vec_splat_f32(q_scale);
        HVX_Vector acc[4] = { Q6_V_vzero(), Q6_V_vzero(), Q6_V_vzero(), Q6_V_vzero() };
        float m_max = -1e30f;
        float l_sum = 0.0f;

        float scores[32] __attribute__((aligned(128)));
        float probs[32]  __attribute__((aligned(128)));

        for (uint32_t kp0 = k_start; kp0 < k_commit_end; kp0 += 32) {
            const uint32_t cnt = (k_commit_end - kp0 < 32) ? (k_commit_end - kp0) : 32;
            const uint32_t lk0 = kp0 - kv_base_pos;
            if (kp0 + 32 < k_commit_end) {
                const uint32_t ncnt = (k_commit_end - (kp0 + 32) < 32) ? (k_commit_end - (kp0 + 32)) : 32;
                hex_l2fetch_block(kc_head + (size_t) (lk0 + 32) * D, (size_t) ncnt * D * sizeof(__fp16));
            }
            uint32_t j = 0;
            for (; j + 3 < cnt; j += 4) {
                hvx_df2_dot4_qh2_f16_128(qh,
                        kc_head + (size_t) (lk0 + j + 0) * D,
                        kc_head + (size_t) (lk0 + j + 1) * D,
                        kc_head + (size_t) (lk0 + j + 2) * D,
                        kc_head + (size_t) (lk0 + j + 3) * D,
                        scale_v, &scores[j]);
            }
            for (; j < cnt; ++j) scores[j] = hvx_vec_get_f32(hvx_vec_reduce_sum_f32(hvx_df2_dot_vhf2_128(qh, kc_head + (size_t) (lk0 + j) * D))) * q_scale;
            for (uint32_t u = cnt; u < 32; ++u) scores[u] = -1e30f;

            HVX_Vector sv = *(const HVX_Vector *) scores;
            const float bmax = hvx_vec_get_f32(hvx_vec_reduce_max_f32(sv));
            const float new_max = (bmax > m_max) ? bmax : m_max;
            if (m_max > -1e29f && new_max > m_max) {
                const float rescale = expf(m_max - new_max);
                const HVX_Vector rv = hvx_vec_splat_f32(rescale);
                acc[0] = Q6_Vsf_equals_Vqf32(Q6_Vqf32_vmpy_VsfVsf(acc[0], rv));
                acc[1] = Q6_Vsf_equals_Vqf32(Q6_Vqf32_vmpy_VsfVsf(acc[1], rv));
                acc[2] = Q6_Vsf_equals_Vqf32(Q6_Vqf32_vmpy_VsfVsf(acc[2], rv));
                acc[3] = Q6_Vsf_equals_Vqf32(Q6_Vqf32_vmpy_VsfVsf(acc[3], rv));
                l_sum *= rescale;
            }
            m_max = new_max;
            if (bmax < m_max - 12.0f) continue;

            HVX_Vector pv = hvx_vec_exp_f32(Q6_Vsf_equals_Vqf32(Q6_Vqf32_vsub_VsfVsf(sv, hvx_vec_splat_f32(m_max))));
            *(HVX_Vector *) probs = pv;
            for (uint32_t u = 0; u < cnt; ++u) {
                const float p = probs[u];
                l_sum += p;
                if (p > 1e-6f) hvx_acc_f16_128(acc, vc_head + (size_t) (lk0 + u) * D, hvx_vec_splat_f32(p));
            }
        }

        uint32_t anc_idx[32];
        uint32_t cnt = 0;
        uint32_t mask = a->anc_mask[t];
        while (mask) {
            const uint32_t j = (uint32_t) __builtin_ctz(mask);
            mask &= (mask - 1u);
            anc_idx[cnt++] = j;
        }
        uint32_t j = 0;
        for (; j + 3 < cnt; j += 4) {
            hvx_dot4_q4_f16_128(qv,
                    tk_head + (size_t) anc_idx[j + 0] * D,
                    tk_head + (size_t) anc_idx[j + 1] * D,
                    tk_head + (size_t) anc_idx[j + 2] * D,
                    tk_head + (size_t) anc_idx[j + 3] * D,
                    q_scale, &scores[j]);
        }
        for (; j < cnt; ++j) scores[j] = hvx_dot_q4_k16_128(qv, tk_head + (size_t) anc_idx[j] * D) * q_scale;
        for (uint32_t u = cnt; u < 32; ++u) scores[u] = -1e30f;

        HVX_Vector sv = *(const HVX_Vector *) scores;
        const float bmax = hvx_vec_get_f32(hvx_vec_reduce_max_f32(sv));
        const float new_max = (bmax > m_max) ? bmax : m_max;
        if (m_max > -1e29f && new_max > m_max) {
            const float rescale = expf(m_max - new_max);
            const HVX_Vector rv = hvx_vec_splat_f32(rescale);
            acc[0] = Q6_Vsf_equals_Vqf32(Q6_Vqf32_vmpy_VsfVsf(acc[0], rv));
            acc[1] = Q6_Vsf_equals_Vqf32(Q6_Vqf32_vmpy_VsfVsf(acc[1], rv));
            acc[2] = Q6_Vsf_equals_Vqf32(Q6_Vqf32_vmpy_VsfVsf(acc[2], rv));
            acc[3] = Q6_Vsf_equals_Vqf32(Q6_Vqf32_vmpy_VsfVsf(acc[3], rv));
            l_sum *= rescale;
        }
        m_max = new_max;
        HVX_Vector pv = hvx_vec_exp_f32(Q6_Vsf_equals_Vqf32(Q6_Vqf32_vsub_VsfVsf(sv, hvx_vec_splat_f32(m_max))));
        *(HVX_Vector *) probs = pv;
        for (uint32_t u = 0; u < cnt; ++u) {
            const float p = probs[u];
            l_sum += p;
            hvx_acc_f16_128(acc, tv_head + (size_t) anc_idx[u] * D, hvx_vec_splat_f32(p));
        }

        const float g_dot = a->qkv[(size_t) t * stride + a->H + 2 * kv_dim + hq];
        const float gate = 1.0f / (1.0f + expf(-g_dot));
        const HVX_Vector inv_lg = hvx_vec_splat_f32(gate / l_sum);

        HVX_Vector * dst = (HVX_Vector *) (a->attn_out + (size_t) t * a->H + hq * D);
        dst[0] = Q6_Vsf_equals_Vqf32(Q6_Vqf32_vmpy_VsfVsf(acc[0], inv_lg));
        dst[1] = Q6_Vsf_equals_Vqf32(Q6_Vqf32_vmpy_VsfVsf(acc[1], inv_lg));
        dst[2] = Q6_Vsf_equals_Vqf32(Q6_Vqf32_vmpy_VsfVsf(acc[2], inv_lg));
        dst[3] = Q6_Vsf_equals_Vqf32(Q6_Vqf32_vmpy_VsfVsf(acc[3], inv_lg));
    }
}

static inline float xorshift64_uniform(uint64_t * state) {
    uint64_t x = *state;
    if (x == 0) x = 0x9E3779B97F4A7C15ULL;
    x ^= x >> 12;
    x ^= x << 25;
    x ^= x >> 27;
    *state = x;
    return (float) ((x * 0x2545F4914F6CDD1DULL) >> 40) * (1.0f / 16777216.0f);
}

// Shared tree state between the 3 noinline phases (kept in BSS to stay well under Hexagon's 16KB FastRPC stack!)
struct df2_tree_state {
    uint32_t n_nodes;
    int32_t  tree_tok[LFM3_MAX_BATCH];
    int32_t  tree_parent[LFM3_MAX_BATCH];
    int32_t  tree_depth[LFM3_MAX_BATCH];
    int32_t  tree_cidx[LFM3_MAX_BATCH];
    float    tree_edge_prob[LFM3_MAX_BATCH];
    uint32_t anc_mask[LFM3_MAX_BATCH];
    uint64_t va_logits;
    uint64_t va_h_final_norm; // [M, H] output-normed hidden states for exact Q6_K rescore!
};
static struct df2_tree_state g_tree;
static struct df2_topk_args  g_tk;
static float g_logp_lat[15][16][16];
static float g_df2_cos[16][64]      __attribute__((aligned(128)));
static float g_df2_sin[16][64]      __attribute__((aligned(128)));
static float g_tgt_cos_full[16][64] __attribute__((aligned(128)));
static float g_tgt_sin_full[16][64] __attribute__((aligned(128)));
static float g_tgt_cos_swa[16][64]  __attribute__((aligned(128)));
static float g_tgt_sin_swa[16][64]  __attribute__((aligned(128)));

struct df2_sel_args {
    const struct lfm3_block_q8_0 * sel_prev;
    const struct lfm3_block_q8_0 * sel_next;
    const float *                  dgate_ptr;
    int32_t                        anchor_tok;
    uint32_t                       n_pos;
    uint32_t                       rank;
    float                          temp;
};

static float g_sel_succ[8][16][256] __attribute__((aligned(128)));
static float g_sel_pred[8][256]     __attribute__((aligned(128)));
static float g_sel_cond[8][256]     __attribute__((aligned(128)));

static void df2_selector_worker(const htp_thread_t * th, unsigned int n, unsigned int idx, void * data) {
    (void) th;
    const struct df2_sel_args * a = (const struct df2_sel_args *) data;
    const uint32_t rank = a->rank;
    const size_t q8_row_blocks = rank / 32;
    float (*succ_vecs)[256] = g_sel_succ[idx & 7];
    float * pred_vec        = g_sel_pred[idx & 7];
    float * cond            = g_sel_cond[idx & 7];

    for (uint32_t p = idx; p < a->n_pos; p += n) {
        const float * gate_p = a->dgate_ptr + (size_t) p * rank;
        for (int j = 0; j < 16; ++j) {
            dequant_q8_0_row(a->sel_next + (size_t) g_tk.cand_id[p][j] * q8_row_blocks, succ_vecs[j], rank);
        }
        const int n_pred = (p == 0) ? 1 : 16;
        for (int pi = 0; pi < n_pred; ++pi) {
            const int32_t pid = (p == 0) ? a->anchor_tok : g_tk.cand_id[p - 1][pi];
            dequant_q8_0_row(a->sel_prev + (size_t) pid * q8_row_blocks, pred_vec, rank);
            for (uint32_t r = 0; r < rank; ++r) cond[r] = pred_vec[r] * gate_p[r];

            float max_s = -1e30f;
            float scores[16];
            for (int j = 0; j < 16; ++j) {
                float dot = hvx_dot_f32_aligned(succ_vecs[j], cond, rank);
                scores[j] = g_tk.cand_val[p][j] + dot;
                if (scores[j] > max_s) max_s = scores[j];
            }
            float sum_e = 0.0f;
            for (int j = 0; j < 16; ++j) sum_e += expf(scores[j] - max_s);
            const float lse = max_s + logf(sum_e) - g_tk.cm[p];
            for (int j = 0; j < 16; ++j) g_logp_lat[p][pi][j] = scores[j] - lse;
        }
    }
}

// Per-phase profiling counters (us) from last spec_step
static uint32_t g_prof_v_gemm_us = 0;
static uint32_t g_prof_v_sc_us   = 0;
static uint32_t g_prof_v_attn_us = 0;
static uint32_t g_prof_v_norm_us = 0;
static uint32_t g_prof_v_lm_us   = 0;

struct df2_frontier_item {
    int32_t parent;
    int32_t depth;
    int32_t cidx;
    int32_t tok;
    float   cum_logp;
    float   edge_prob;
};
static struct df2_frontier_item g_frontier[512];

__attribute__((noinline))
static int df2_phase1_draft(
        struct htp_context * ctx,
        struct lfm3_runtime * rt,
        int32_t anchor_tok,
        int32_t cur_pos,
        uint32_t tree_size,
        float temp,
        bool use_w8a8) {
    const struct lfm3_model_desc *    d  = &rt->desc;
    const struct dflash2_model_desc * df = &rt->df2;
    const uint32_t H     = d->n_embd;
    const uint32_t KV_D  = d->n_head_kv * d->head_dim;
    const uint32_t QKV_D = H + 2 * KV_D;
    const uint32_t B     = df->block_size;

    uint64_t dsc = df->va_draft_scratch;
    const size_t sz_dh   = hex_round_up((size_t) B * H * sizeof(float), 4096);
    const size_t sz_ddyn = hex_round_up((size_t) B * 512 * sizeof(float), 4096);
    const size_t sz_dqkv = hex_round_up((size_t) B * QKV_D * sizeof(float), 4096);
    const size_t sz_dffn = hex_round_up((size_t) B * df->n_ff * sizeof(float), 4096);
    const size_t sz_dgate= hex_round_up((size_t) B * df->selector_rank * sizeof(float), 4096);
    const size_t sz_dlm  = hex_round_up((size_t) (B - 1) * df->draft_vocab * sizeof(float), 4096);

    uint64_t va_dh     = dsc; dsc += sz_dh;
    uint64_t va_dx     = dsc; dsc += sz_dh;
    uint64_t va_dxconv = dsc; dsc += sz_dh;
    uint64_t va_dop    = dsc; dsc += sz_dh;
    uint64_t va_dtmp   = dsc; dsc += sz_dh;
    uint64_t va_ddyn   = dsc; dsc += sz_ddyn;
    uint64_t va_dqkv   = dsc; dsc += sz_dqkv;
    uint64_t va_dffn   = dsc; dsc += sz_dffn;
    uint64_t va_dgate  = dsc; dsc += sz_dgate;
    uint64_t va_dlm    = dsc; dsc += sz_dlm;

    float * dh_ptr     = (float *) (uintptr_t) va_dh;
    float * dx_ptr     = (float *) (uintptr_t) va_dx;
    float * dxconv_ptr = (float *) (uintptr_t) va_dxconv;
    float * dop_ptr    = (float *) (uintptr_t) va_dop;
    float * dtmp_ptr   = (float *) (uintptr_t) va_dtmp;
    float * ddyn_ptr   = (float *) (uintptr_t) va_ddyn;
    float * dqkv_ptr   = (float *) (uintptr_t) va_dqkv;
    float * dgate_ptr  = (float *) (uintptr_t) va_dgate;
    float * dlm_ptr    = (float *) (uintptr_t) va_dlm;

    if (anchor_tok < 0 || (uint32_t) anchor_tok >= d->n_vocab) anchor_tok = 0;
    const size_t q6_row_bytes = (size_t) (H / 256) * 210;
    const uint8_t * embd_raw = (const uint8_t *) (uintptr_t) d->va_tok_embd_raw;
    lfm3_dequant_q6_k_row(embd_raw + (size_t) anchor_tok * q6_row_bytes, dh_ptr, H);
    lfm3_dequant_q6_k_row(embd_raw + (size_t) df->mask_token_id * q6_row_bytes, dh_ptr + H, H);
    for (uint32_t t = 2; t < B; ++t) {
        memcpy(dh_ptr + (size_t) t * H, dh_ptr + H, (size_t) H * sizeof(float));
    }

    // Precompute DFlash2 RoPE cos/sin once for all B=16 positions
    for (uint32_t t = 0; t < B; ++t) {
        const float pos = (float) (cur_pos + (int32_t) t);
        for (uint32_t i = 0; i < 64; ++i) {
            float th = pos * rt->df2_inv_freq[i];
            g_df2_cos[t][i] = cosf(th);
            g_df2_sin[t][i] = sinf(th);
        }
    }

    const size_t df_kv_layer_elems = (size_t) 2 * d->max_seq_len * KV_D;
    const uint32_t n_groups = H / df->conv_group_size;

    for (uint32_t dl = 0; dl < df->n_layer; ++dl) {
        const struct dflash2_layer_desc * L = &df->layers[dl];

        lfm3_run_rms_norm(ctx, dh_ptr, (const float *) (uintptr_t) L->va_attn_norm, dx_ptr, B, H, df->rms_eps);
        lfm3_dcache_flush(dx_ptr, (size_t) B * H * sizeof(float));

        if (lfm3_run_hmx_gemm_2d(ctx, L->va_attn_conv_proj, va_dx, va_ddyn, H, 512, B, HTP_TYPE_Q4_0, use_w8a8) != 0) return -1;
        lfm3_dcache_inv(ddyn_ptr, (size_t) B * 512 * sizeof(float));

        struct df2_conv_args ca0 = { dx_ptr, ddyn_ptr, (const float *) (uintptr_t) L->va_attn_conv_base, dxconv_ptr, B, H, n_groups, df->conv_group_size, 0 };
        work_queue_run(ctx->hvx_queue, df2_conv_worker, &ca0, (int) ctx->n_hvx);
        lfm3_dcache_flush(dxconv_ptr, (size_t) B * H * sizeof(float));

        if (lfm3_run_hmx_gemm_2d(ctx, L->va_qkv, va_dxconv, va_dqkv, H, QKV_D, B, HTP_TYPE_Q4_0, use_w8a8) != 0) return -1;
        lfm3_dcache_inv(dqkv_ptr, (size_t) B * QKV_D * sizeof(float));

        const __fp16 * kv_base = (const __fp16 *) (uintptr_t) df->va_draft_kv_cache + (size_t) dl * df_kv_layer_elems;
        const bool use_df_hmx_fa = ((uint32_t) cur_pos >= 256u && ctx->hmx_queue != NULL);
        __fp16 * df_vtcm_k = NULL, * df_vtcm_v = NULL;
        const size_t df_kv_half_bytes = (size_t) df->n_head_kv * (uint32_t) cur_pos * df->head_dim * sizeof(__fp16);
        if (!use_df_hmx_fa && cur_pos > 0 && df_kv_half_bytes * 2 <= ctx->vtcm_size) {
            df_vtcm_k = (__fp16 *) ctx->vtcm_base;
            df_vtcm_v = (__fp16 *) (ctx->vtcm_base + hex_round_up(df_kv_half_bytes, 128));
        }
        struct df2_attn_args da = {
            .qkv         = dqkv_ptr,
            .q_norm_w    = (const float *) (uintptr_t) L->va_q_norm,
            .k_norm_w    = (const float *) (uintptr_t) L->va_k_norm,
            .cos_tab     = &g_df2_cos[0][0],
            .sin_tab     = &g_df2_sin[0][0],
            .k_cache     = kv_base,
            .v_cache     = kv_base + (size_t) d->max_seq_len * KV_D,
            .vtcm_k      = df_vtcm_k,
            .vtcm_v      = df_vtcm_v,
            .attn_out    = dtmp_ptr,
            .B           = B,
            .cur_pos     = (uint32_t) cur_pos,
            .max_seq_len = d->max_seq_len,
            .H           = H,
            .n_head      = df->n_head,
            .n_head_kv   = df->n_head_kv,
            .D           = df->head_dim,
            .rms_eps     = df->rms_eps,
        };
        work_queue_run(ctx->hvx_queue, df2_attn_prep_qk_worker, &da, (int) ctx->n_hvx);
        bool did_df_hmx = false;
        if (use_df_hmx_fa) {
            struct lfm3_hmx_fa_ctx * fa = &g_df2_hmx_fa;
            fa->qkv         = dqkv_ptr;
            fa->k_cache     = kv_base;
            fa->v_cache     = kv_base + (size_t) d->max_seq_len * KV_D;
            fa->attn_out    = dtmp_ptr;
            fa->m           = B;
            fa->n_embd      = H;
            fa->n_head      = df->n_head;
            fa->n_head_kv   = df->n_head_kv;
            fa->qkv_stride  = QKV_D;
            fa->max_seq_len = d->max_seq_len;
            fa->kv_mask     = 0u;
            fa->has_gate    = false;
            fa->tail_mode   = LFM3_FA_TAIL_SELF;
            fa->tree_k      = NULL;
            fa->tree_v      = NULL;
            fa->anc_mask    = NULL;
            for (uint32_t t = 0; t < B; ++t) {
                fa->q_ks[t] = 0;
                fa->q_ke[t] = (uint32_t) cur_pos;
            }
            did_df_hmx = lfm3_hmx_fa_execute(ctx, fa);
        }
        if (!did_df_hmx) {
            work_queue_run(ctx->hvx_queue, df2_attn_sdpa_worker, &da, (int) ctx->n_hvx);
        }
        lfm3_dcache_inv(dqkv_ptr, (size_t) B * QKV_D * sizeof(float));
        lfm3_dcache_flush(dtmp_ptr, (size_t) B * H * sizeof(float));

        if (lfm3_run_hmx_gemm_2d(ctx, L->va_attn_out, va_dtmp, va_dop, H, H, B, HTP_TYPE_Q4_0, use_w8a8) != 0) return -1;
        lfm3_dcache_inv(dop_ptr, (size_t) B * H * sizeof(float));

        struct df2_conv_args ca1 = { dop_ptr, ddyn_ptr, (const float *) (uintptr_t) L->va_attn_conv_base, dtmp_ptr, B, H, n_groups, df->conv_group_size, 1 };
        work_queue_run(ctx->hvx_queue, df2_conv_worker, &ca1, (int) ctx->n_hvx);
        lfm3_run_post_norm_add(ctx, dh_ptr, dtmp_ptr, NULL, B, H, df->rms_eps);

        lfm3_run_rms_norm(ctx, dh_ptr, (const float *) (uintptr_t) L->va_ffn_norm, dx_ptr, B, H, df->rms_eps);
        lfm3_dcache_flush(dx_ptr, (size_t) B * H * sizeof(float));

        if (lfm3_run_hmx_gemm_2d(ctx, L->va_ffn_conv_proj, va_dx, va_ddyn, H, 512, B, HTP_TYPE_Q4_0, use_w8a8) != 0) return -1;
        lfm3_dcache_inv(ddyn_ptr, (size_t) B * 512 * sizeof(float));

        struct df2_conv_args cf0 = { dx_ptr, ddyn_ptr, (const float *) (uintptr_t) L->va_ffn_conv_base, dxconv_ptr, B, H, n_groups, df->conv_group_size, 0 };
        work_queue_run(ctx->hvx_queue, df2_conv_worker, &cf0, (int) ctx->n_hvx);
        lfm3_dcache_flush(dxconv_ptr, (size_t) B * H * sizeof(float));

        if (lfm3_run_hmx_glu_2d(ctx, L->va_ffn_gate, L->va_ffn_up, va_dxconv, va_dffn, H, df->n_ff, B, HTP_TYPE_Q4_0, use_w8a8) != 0) return -1;
        if (lfm3_run_hmx_gemm_2d(ctx, L->va_ffn_down, va_dffn, va_dop, df->n_ff, H, B, HTP_TYPE_Q4_0, use_w8a8) != 0) return -1;
        lfm3_dcache_inv(dop_ptr, (size_t) B * H * sizeof(float));

        struct df2_conv_args cf1 = { dop_ptr, ddyn_ptr, (const float *) (uintptr_t) L->va_ffn_conv_base, dtmp_ptr, B, H, n_groups, df->conv_group_size, 1 };
        work_queue_run(ctx->hvx_queue, df2_conv_worker, &cf1, (int) ctx->n_hvx);
        lfm3_run_post_norm_add(ctx, dh_ptr, dtmp_ptr, NULL, B, H, df->rms_eps);
    }

    lfm3_run_rms_norm(ctx, dh_ptr + H, (const float *) (uintptr_t) df->va_out_norm, dx_ptr, B - 1, H, df->rms_eps);
    lfm3_dcache_flush(dx_ptr, (size_t) (B - 1) * H * sizeof(float));

    if (lfm3_run_hmx_gemm_2d(ctx, df->va_draft_lm_head, va_dx, va_dlm, H, df->draft_vocab, B - 1, (int) df->draft_lm_wtype, use_w8a8) != 0) return -1;
    if (lfm3_run_hmx_gemm_2d(ctx, df->va_sel_hidden,    va_dx, va_dgate, H, df->selector_rank, B - 1, HTP_TYPE_Q4_0, use_w8a8) != 0) return -1;
    lfm3_dcache_inv(dlm_ptr,   (size_t) (B - 1) * df->draft_vocab * sizeof(float));
    lfm3_dcache_inv(dgate_ptr, (size_t) (B - 1) * df->selector_rank * sizeof(float));

    g_tk.logits = dlm_ptr;
    g_tk.d2t    = df->va_draft_d2t ? (const int32_t *) (uintptr_t) df->va_draft_d2t : NULL;
    g_tk.n_pos  = B - 1;
    g_tk.vocab  = df->draft_vocab;
    work_queue_run(ctx->hvx_queue, df2_topk_worker, &g_tk, (int) ctx->n_hvx);

    struct df2_sel_args sel_a = {
        .sel_prev   = (const struct lfm3_block_q8_0 *) (uintptr_t) df->va_sel_prev_q8,
        .sel_next   = (const struct lfm3_block_q8_0 *) (uintptr_t) df->va_sel_next_q8,
        .dgate_ptr  = dgate_ptr,
        .anchor_tok = anchor_tok,
        .n_pos      = B - 1,
        .rank       = df->selector_rank,
        .temp       = temp,
    };
    work_queue_run(ctx->hvx_queue, df2_selector_worker, &sel_a, (int) ctx->n_hvx);

    g_tree.tree_tok[0]       = anchor_tok;
    g_tree.tree_parent[0]    = -1;
    g_tree.tree_depth[0]     = 0;
    g_tree.tree_cidx[0]      = 0;
    g_tree.tree_edge_prob[0] = 1.0f;
    uint32_t n_nodes = 1;
    uint32_t f_len = 0;

    for (int j = 0; j < 16; ++j) {
        g_frontier[f_len++] = (struct df2_frontier_item) {
            0, 1, j, g_tk.cand_id[0][j], g_logp_lat[0][0][j], expf(g_logp_lat[0][0][j])
        };
    }
    while (n_nodes < tree_size && f_len > 0) {
        uint32_t best_f = 0;
        for (uint32_t fi = 1; fi < f_len; ++fi) {
            if (g_frontier[fi].cum_logp > g_frontier[best_f].cum_logp) best_f = fi;
        }
        struct df2_frontier_item it = g_frontier[best_f];
        g_frontier[best_f] = g_frontier[--f_len];

        uint32_t nid = n_nodes++;
        g_tree.tree_tok[nid]       = it.tok;
        g_tree.tree_parent[nid]    = it.parent;
        g_tree.tree_depth[nid]     = it.depth;
        g_tree.tree_cidx[nid]      = it.cidx;
        g_tree.tree_edge_prob[nid] = it.edge_prob;

        if ((uint32_t) it.depth < B - 1 && f_len + 16 <= 512) {
            const uint32_t p_next = (uint32_t) it.depth;
            for (int j = 0; j < 16; ++j) {
                float lp = g_logp_lat[p_next][it.cidx][j];
                g_frontier[f_len++] = (struct df2_frontier_item) {
                    (int32_t) nid, it.depth + 1, j, g_tk.cand_id[p_next][j], it.cum_logp + lp, expf(lp)
                };
            }
        }
    }
    g_tree.n_nodes = n_nodes;

    for (uint32_t t = 0; t < n_nodes; ++t) {
        uint32_t m = 0;
        int32_t p = (int32_t) t;
        while (p >= 0) { m |= (1u << p); p = g_tree.tree_parent[p]; }
        g_tree.anc_mask[t] = m;
    }
    return 0;
}

__attribute__((noinline))
static int df2_phase2_verify(
        struct htp_context * ctx,
        struct lfm3_runtime * rt,
        int32_t cur_pos,
        bool use_w8a8) {
    const struct lfm3_model_desc *    d  = &rt->desc;
    const struct dflash2_model_desc * df = &rt->df2;
    const uint32_t M     = g_tree.n_nodes;
    const uint32_t H     = d->n_embd;
    const uint32_t FFN   = d->n_ff;
    const uint32_t KV_D  = d->n_head_kv * d->head_dim;
    const uint32_t QKV_D = H + 2 * KV_D + 32; // fused Q(2048)+K(512)+V(512)+Gate(16+16pad)

    uint64_t sc = d->va_scratch;
    const size_t sz_h   = hex_round_up((size_t) LFM3_MAX_BATCH * H * sizeof(float), 4096);
    const size_t sz_bcx = hex_round_up((size_t) LFM3_MAX_BATCH * 3 * H * sizeof(float), 4096);
    const size_t sz_ffn = hex_round_up((size_t) LFM3_MAX_BATCH * FFN * sizeof(float), 4096);

    uint64_t va_h      = sc; sc += sz_h;
    uint64_t va_h_norm = sc; sc += sz_h;
    uint64_t va_op_out = sc; sc += sz_h;
    uint64_t va_tmp    = sc; sc += sz_h;
    uint64_t va_bcx    = sc; sc += sz_bcx;
    uint64_t va_ffn    = sc; sc += sz_ffn;
    uint64_t va_logits = sc;
    g_tree.va_logits       = va_logits;
    g_tree.va_h_final_norm = va_h_norm;

    float * h_ptr      = (float *) (uintptr_t) va_h;
    float * h_norm_ptr = (float *) (uintptr_t) va_h_norm;
    float * op_out_ptr = (float *) (uintptr_t) va_op_out;
    float * tmp_ptr    = (float *) (uintptr_t) va_tmp;
    float * bcx_ptr    = (float *) (uintptr_t) va_bcx;
    float * logits_ptr = (float *) (uintptr_t) va_logits;

    const size_t q6_row_bytes = (size_t) (H / 256) * 210;
    const uint8_t * embd_raw = (const uint8_t *) (uintptr_t) d->va_tok_embd_raw;
    for (uint32_t t = 0; t < M; ++t) {
        int32_t tok = g_tree.tree_tok[t];
        if (tok < 0 || (uint32_t) tok >= d->n_vocab) tok = 0;
        lfm3_dequant_q6_k_row(embd_raw + (size_t) tok * q6_row_bytes, h_ptr + (size_t) t * H, H);
    }
    lfm3_dcache_flush(h_ptr, (size_t) M * H * sizeof(float));

    const size_t kv_layer_elems      = (size_t) 2 * d->max_seq_len * KV_D;
    const size_t tree_kv_layer_elems = (size_t) 2 * LFM3_MAX_BATCH * KV_D;
    const size_t conv_layer_elems    = (size_t) H * (d->l_cache - 1);
    const size_t tree_bx_layer_elems = (size_t) LFM3_MAX_BATCH * H;
    float * tap_tree_base            = (float *) (uintptr_t) df->va_tap_tree;
    const uint32_t n_taps            = df->n_target_layers;

    // Precompute target RoPE cos/sin ONCE per depth (0..15) for Full & SWA!
    for (uint32_t dep = 0; dep < 16; ++dep) {
        const float pos = (float) (cur_pos + (int32_t) dep);
        for (uint32_t i = 0; i < 64; ++i) {
            float tf = pos * rt->inv_freq_full[i];
            float ts = pos * rt->inv_freq_swa[i];
            g_tgt_cos_full[dep][i] = cosf(tf);
            g_tgt_sin_full[dep][i] = sinf(tf);
            g_tgt_cos_swa[dep][i]  = cosf(ts);
            g_tgt_sin_swa[dep][i]  = sinf(ts);
        }
    }

    uint64_t p_gemm = 0, p_sc = 0, p_attn = 0, p_norm = 0, p_lm = 0;

    for (uint32_t il = 0; il < d->n_layer; ++il) {
        const struct lfm3_layer_desc * L = &d->layers[il];

        for (uint32_t ti = 0; ti < n_taps; ++ti) {
            if (df->target_layers[ti] == il) {
                for (uint32_t t = 0; t < M; ++t) {
                    memcpy(tap_tree_base + (size_t) t * (n_taps * H) + (size_t) ti * H,
                           h_ptr + (size_t) t * H,
                           (size_t) H * sizeof(float));
                }
                break;
            }
        }

        // Fused pre-operator RMSNorm directly inside HMX GEMM (zero standalone RMSNorm pass!)
        if (!L->is_attn) {
            uint64_t tg0 = HAP_perf_get_time_us();
            if (lfm3_run_hmx_gemm_2d_norm(ctx, L->va_sc_in_proj, va_h, va_bcx, H, 3 * H, M, HTP_TYPE_Q4_0, use_w8a8, L->va_attn_norm, d->rms_eps) != 0) return -1;
            lfm3_dcache_inv(bcx_ptr, (size_t) M * 3 * H * sizeof(float));
            p_gemm += HAP_perf_get_time_us() - tg0;

            uint64_t ts0 = HAP_perf_get_time_us();
            const float * st = (const float *) (uintptr_t) d->va_conv_state + (size_t) L->conv_idx * conv_layer_elems;
            const float * wt = rt->conv_w_t + (size_t) L->conv_idx * d->l_cache * H;
            float * tbx      = (float *) (uintptr_t) df->va_tree_bx + (size_t) L->conv_idx * tree_bx_layer_elems;
            struct sc_tree_args sa = {
                .bcx = bcx_ptr, .conv_w_t = wt,
                .state = st, .tree_bx = tbx, .out_y = tmp_ptr,
                .parent = g_tree.tree_parent, .M = M, .H = H,
            };
            work_queue_run(ctx->hvx_queue, shortconv_tree_worker, &sa, (int) ctx->n_hvx);
            lfm3_dcache_flush(tmp_ptr, (size_t) M * H * sizeof(float));
            p_sc += HAP_perf_get_time_us() - ts0;

            tg0 = HAP_perf_get_time_us();
            if (lfm3_run_hmx_gemm_2d(ctx, L->va_sc_out_proj, va_tmp, va_op_out, H, H, M, HTP_TYPE_Q4_0, use_w8a8) != 0) return -1;
            lfm3_dcache_inv(op_out_ptr, (size_t) M * H * sizeof(float));
            p_gemm += HAP_perf_get_time_us() - tg0;
        } else {
            uint64_t tg0 = HAP_perf_get_time_us();
            if (lfm3_run_hmx_gemm_2d_norm(ctx, L->va_qkv, va_h, va_bcx, H, QKV_D, M, HTP_TYPE_Q4_0, use_w8a8, L->va_attn_norm, d->rms_eps) != 0) return -1;
            lfm3_dcache_inv(bcx_ptr, (size_t) M * QKV_D * sizeof(float));
            p_gemm += HAP_perf_get_time_us() - tg0;

            uint64_t ta0 = HAP_perf_get_time_us();
            const uint32_t kv_cap  = (L->va_k_cache != 0 && L->kv_cap > 0) ? L->kv_cap : d->max_seq_len;
            const uint32_t kv_mask = (L->va_k_cache != 0) ? L->kv_mask : 0u;
            const __fp16 * kv_base = (const __fp16 *) (uintptr_t) d->va_kv_cache + (size_t) L->attn_idx * kv_layer_elems;
            const __fp16 * k_cache = (L->va_k_cache != 0) ? (const __fp16 *) (uintptr_t) L->va_k_cache : kv_base;
            const __fp16 * v_cache = (L->va_v_cache != 0) ? (const __fp16 *) (uintptr_t) L->va_v_cache : (kv_base + (size_t) d->max_seq_len * KV_D);
            __fp16 * tkv_base      = (__fp16 *) (uintptr_t) df->va_tree_kv + (size_t) L->attn_idx * tree_kv_layer_elems;

            const uint32_t win_start = (L->is_swa && (uint32_t) cur_pos > d->n_swa) ? ((uint32_t) cur_pos - d->n_swa) : 0;
            const uint32_t win_len   = ((uint32_t) cur_pos > win_start) ? ((uint32_t) cur_pos - win_start) : 0;
            const bool use_ver_hmx_fa = (win_len >= 256u && ctx->hmx_queue != NULL);
            __fp16 * vtcm_k = NULL, * vtcm_v = NULL;
            const size_t kv_half_bytes = (size_t) d->n_head_kv * win_len * d->head_dim * sizeof(__fp16);
            if (!use_ver_hmx_fa && win_len > 0 && kv_half_bytes * 2 <= ctx->vtcm_size) {
                vtcm_k = (__fp16 *) ctx->vtcm_base;
                vtcm_v = (__fp16 *) (ctx->vtcm_base + hex_round_up(kv_half_bytes, 128));
            }

            struct attn_tree_args aa = {
                .qkv         = bcx_ptr,
                .q_norm_w    = (const float *) (uintptr_t) L->va_q_norm,
                .k_norm_w    = (const float *) (uintptr_t) L->va_k_norm,
                .cos_tab     = L->is_swa ? &g_tgt_cos_swa[0][0] : &g_tgt_cos_full[0][0],
                .sin_tab     = L->is_swa ? &g_tgt_sin_swa[0][0] : &g_tgt_sin_full[0][0],
                .k_cache     = k_cache,
                .v_cache     = v_cache,
                .vtcm_k      = vtcm_k,
                .vtcm_v      = vtcm_v,
                .win_start   = win_start,
                .win_len     = win_len,
                .tree_k      = tkv_base,
                .tree_v      = tkv_base + (size_t) LFM3_MAX_BATCH * KV_D,
                .attn_out    = tmp_ptr,
                .depth       = g_tree.tree_depth,
                .anc_mask    = g_tree.anc_mask,
                .M           = M,
                .cur_pos     = (uint32_t) cur_pos,
                .max_seq_len = kv_cap,
                .kv_mask     = kv_mask,
                .H           = H,
                .n_head      = d->n_head,
                .n_head_kv   = d->n_head_kv,
                .D           = d->head_dim,
                .n_swa       = d->n_swa,
                .is_swa      = L->is_swa,
                .rms_eps     = d->rms_eps,
            };
            work_queue_run(ctx->hvx_queue, attn_tree_prep_worker, &aa, (int) ctx->n_hvx);
            bool did_ver_hmx = false;
            if (use_ver_hmx_fa) {
                struct lfm3_hmx_fa_ctx * fa = &g_df2_hmx_fa;
                fa->qkv         = bcx_ptr;
                fa->k_cache     = k_cache;
                fa->v_cache     = v_cache;
                fa->attn_out    = tmp_ptr;
                fa->m           = M;
                fa->n_embd      = H;
                fa->n_head      = d->n_head;
                fa->n_head_kv   = d->n_head_kv;
                fa->qkv_stride  = QKV_D;
                fa->max_seq_len = kv_cap;
                fa->kv_mask     = kv_mask;
                fa->has_gate    = true;
                fa->tail_mode   = LFM3_FA_TAIL_TREE;
                fa->tree_k      = tkv_base;
                fa->tree_v      = tkv_base + (size_t) LFM3_MAX_BATCH * KV_D;
                fa->anc_mask    = g_tree.anc_mask;
                for (uint32_t t = 0; t < M; ++t) {
                    const uint32_t pos = (uint32_t) cur_pos + (uint32_t) g_tree.tree_depth[t];
                    const uint32_t ks = (L->is_swa && pos >= d->n_swa) ? (pos - d->n_swa + 1) : 0;
                    fa->q_ks[t] = ks;
                    fa->q_ke[t] = (ks < (uint32_t) cur_pos) ? (uint32_t) cur_pos : ks;
                }
                did_ver_hmx = lfm3_hmx_fa_execute(ctx, fa);
            }
            if (!did_ver_hmx) {
                work_queue_run(ctx->hvx_queue, attn_tree_sdpa_worker, &aa, (int) ctx->n_hvx);
            }
            lfm3_dcache_inv(bcx_ptr, (size_t) M * QKV_D * sizeof(float));
            lfm3_dcache_flush(tmp_ptr, (size_t) M * H * sizeof(float));
            p_attn += HAP_perf_get_time_us() - ta0;

            tg0 = HAP_perf_get_time_us();
            if (lfm3_run_hmx_gemm_2d(ctx, L->va_attn_out, va_tmp, va_op_out, H, H, M, HTP_TYPE_Q4_0, use_w8a8) != 0) return -1;
            lfm3_dcache_inv(op_out_ptr, (size_t) M * H * sizeof(float));
            p_gemm += HAP_perf_get_time_us() - tg0;
        }

        uint64_t tn0 = HAP_perf_get_time_us();
        lfm3_run_post_norm_add(ctx, h_ptr, op_out_ptr, (const float *) (uintptr_t) L->va_post_attn_norm, M, H, d->rms_eps);
        lfm3_dcache_flush(h_ptr, (size_t) M * H * sizeof(float));
        p_norm += HAP_perf_get_time_us() - tn0;

        // Fused pre-FFN RMSNorm directly inside SwiGLU HMX GEMM!
        uint64_t tg0 = HAP_perf_get_time_us();
        if (lfm3_run_hmx_glu_2d_norm(ctx, L->va_ffn_gate, L->va_ffn_up, va_h, va_ffn, H, FFN, M, HTP_TYPE_Q4_0, use_w8a8, L->va_ffn_norm, d->rms_eps) != 0) return -1;
        if (lfm3_run_hmx_gemm_2d(ctx, L->va_ffn_down, va_ffn, va_op_out, FFN, H, M, HTP_TYPE_Q4_0, use_w8a8) != 0) return -1;
        lfm3_dcache_inv(op_out_ptr, (size_t) M * H * sizeof(float));
        p_gemm += HAP_perf_get_time_us() - tg0;

        tn0 = HAP_perf_get_time_us();
        lfm3_run_post_norm_add(ctx, h_ptr, op_out_ptr, (const float *) (uintptr_t) L->va_post_ffn_norm, M, H, d->rms_eps);
        if (il + 1 < d->n_layer) {
            lfm3_dcache_flush(h_ptr, (size_t) M * H * sizeof(float));
        }
        p_norm += HAP_perf_get_time_us() - tn0;
    }

    uint64_t tl0 = HAP_perf_get_time_us();
    lfm3_run_rms_norm(ctx, h_ptr, (const float *) (uintptr_t) d->va_output_norm, h_norm_ptr, M, H, d->rms_eps);
    lfm3_dcache_flush(h_norm_ptr, (size_t) M * H * sizeof(float));

    if (lfm3_run_hmx_gemm_2d(ctx, d->va_lm_head_tiled, va_h_norm, va_logits, H, d->n_vocab, M, (int) d->lm_head_wtype, use_w8a8) != 0) return -1;
    qurt_mem_cache_clean((qurt_addr_t) 0, 0, QURT_MEM_CACHE_FLUSH_INVALIDATE_ALL, QURT_MEM_DCACHE);
    p_lm = HAP_perf_get_time_us() - tl0;

    g_prof_v_gemm_us = (uint32_t) p_gemm;
    g_prof_v_sc_us   = (uint32_t) p_sc;
    g_prof_v_attn_us = (uint32_t) p_attn;
    g_prof_v_norm_us = (uint32_t) p_norm;
    g_prof_v_lm_us   = (uint32_t) p_lm;
    (void) logits_ptr;
    return 0;
}

struct q6k_rescore_args {
    const uint8_t * embd_raw;
    const float *   h_node;
    const int32_t * ids;
    float *         out_vals;
    uint32_t        count;
    uint32_t        H;
    size_t          q6_row_bytes;
};

static float g_rescore_buf[8][2048] __attribute__((aligned(128)));

static void q6k_rescore_worker(const htp_thread_t * th, unsigned int n, unsigned int idx, void * data) {
    (void) th;
    const struct q6k_rescore_args * a = (const struct q6k_rescore_args *) data;
    float * row = g_rescore_buf[idx & 7];
    for (uint32_t k = idx; k < a->count; k += n) {
        lfm3_dequant_q6_k_row(a->embd_raw + (size_t) a->ids[k] * a->q6_row_bytes, row, a->H);
        a->out_vals[k] = hvx_dot_f32_aligned(row, a->h_node, a->H);
    }
}

__attribute__((noinline))
static int df2_phase3_commit(
        struct htp_context * ctx,
        struct lfm3_runtime * rt,
        int32_t cur_pos,
        float temp,
        int32_t top_k,
        uint64_t rng_seed,
        bool use_w8a8,
        int32_t * out_tokens,
        int32_t max_out_tokens,
        int32_t * out_n_accepted) {
    const struct lfm3_model_desc *    d  = &rt->desc;
    const struct dflash2_model_desc * df = &rt->df2;
    const uint32_t M    = g_tree.n_nodes;
    const uint32_t H    = d->n_embd;
    const uint32_t KV_D = d->n_head_kv * d->head_dim;
    const float * logits_ptr = (const float *) (uintptr_t) g_tree.va_logits;
    const float * h_final_norm = (const float *) (uintptr_t) g_tree.va_h_final_norm;
    const uint8_t * embd_raw = (const uint8_t *) (uintptr_t) d->va_tok_embd_raw;
    const size_t q6_row_bytes = (size_t) (H / 256) * 210;
    const bool two_stage_rescore = (d->lm_head_wtype == HTP_TYPE_Q4_0);

    int32_t  path[LFM3_MAX_BATCH];
    uint32_t n_path = 0;
    int32_t  n_emit = 0;
    int32_t  cur_node = 0;
    uint64_t rng = rng_seed;

    while (n_emit < max_out_tokens && n_path < LFM3_MAX_BATCH) {
        path[n_path++] = cur_node;
        const float * row_logits = logits_ptr + (size_t) cur_node * d->n_vocab;
        const float * h_node = h_final_norm + (size_t) cur_node * H;

        if (temp <= 0.0f) {
            int32_t target_tok = 0;
            if (two_stage_rescore) {
                // Two-stage lm_head: top-4 Q4_0 screen -> parallel exact Q6_K rescore on HVX threads!
                const int S = 4;
                int32_t s_ids[4];
                float   s_vals[4];
                for (int k = 0; k < S; ++k) { s_ids[k] = 0; s_vals[k] = -1e30f; }
                float min_v = -1e30f; int min_k = 0;
                uint32_t v = 0;
                const uint32_t v_vec_end = d->n_vocab & ~127u;
                for (; v < v_vec_end; v += 128) {
                    const HVX_Vector * vp = (const HVX_Vector *) (row_logits + v);
                    HVX_Vector vm = Q6_Vsf_vmax_VsfVsf(
                            Q6_Vsf_vmax_VsfVsf(vp[0], vp[1]),
                            Q6_Vsf_vmax_VsfVsf(vp[2], vp[3]));
                    if (hvx_vec_get_f32(hvx_vec_reduce_max_f32(vm)) <= min_v) continue;
                    for (uint32_t u = 0; u < 128; ++u) {
                        float x = row_logits[v + u];
                        if (x > min_v) {
                            s_vals[min_k] = x; s_ids[min_k] = (int32_t) (v + u);
                            min_v = s_vals[0]; min_k = 0;
                            for (int k = 1; k < S; ++k) if (s_vals[k] < min_v) { min_v = s_vals[k]; min_k = k; }
                        }
                    }
                }
                for (; v < d->n_vocab; ++v) {
                    float x = row_logits[v];
                    if (x > min_v) {
                        s_vals[min_k] = x; s_ids[min_k] = (int32_t) v;
                        min_v = s_vals[0]; min_k = 0;
                        for (int k = 1; k < S; ++k) if (s_vals[k] < min_v) { min_v = s_vals[k]; min_k = k; }
                    }
                }
                struct q6k_rescore_args ra = { embd_raw, h_node, s_ids, s_vals, (uint32_t) S, H, q6_row_bytes };
                work_queue_run(ctx->hvx_queue, q6k_rescore_worker, &ra, (int) ctx->n_hvx);
                float best_exact = -1e30f;
                for (int k = 0; k < S; ++k) {
                    if (s_vals[k] > best_exact) { best_exact = s_vals[k]; target_tok = s_ids[k]; }
                }
            } else {
                target_tok = lfm3_run_argmax(ctx, row_logits, d->n_vocab, NULL);
            }
            out_tokens[n_emit++] = target_tok;
            int32_t next_node = -1;
            for (uint32_t j = (uint32_t) cur_node + 1; j < M; ++j) {
                if (g_tree.tree_parent[j] == cur_node && g_tree.tree_tok[j] == target_tok) {
                    next_node = (int32_t) j;
                    break;
                }
            }
            if (next_node >= 0) cur_node = next_node;
            else break;
        } else {
            const int K = (top_k > 0 && top_k <= 64) ? top_k : 50;
            int32_t tk_ids[64];
            float   tk_vals[64];
            for (int k = 0; k < K; ++k) { tk_ids[k] = 0; tk_vals[k] = -1e30f; }
            float min_v = -1e30f; int min_k = 0;
            uint32_t v = 0;
            const uint32_t v_vec_end = d->n_vocab & ~127u;
            for (; v < v_vec_end; v += 128) {
                const HVX_Vector * vp = (const HVX_Vector *) (row_logits + v);
                HVX_Vector vm = Q6_Vsf_vmax_VsfVsf(
                        Q6_Vsf_vmax_VsfVsf(vp[0], vp[1]),
                        Q6_Vsf_vmax_VsfVsf(vp[2], vp[3]));
                if (hvx_vec_get_f32(hvx_vec_reduce_max_f32(vm)) <= min_v) continue;
                for (uint32_t u = 0; u < 128; ++u) {
                    float x = row_logits[v + u];
                    if (x > min_v) {
                        tk_vals[min_k] = x; tk_ids[min_k] = (int32_t) (v + u);
                        min_v = tk_vals[0]; min_k = 0;
                        for (int k = 1; k < K; ++k) if (tk_vals[k] < min_v) { min_v = tk_vals[k]; min_k = k; }
                    }
                }
            }
            for (; v < d->n_vocab; ++v) {
                float x = row_logits[v];
                if (x > min_v) {
                    tk_vals[min_k] = x; tk_ids[min_k] = (int32_t) v;
                    min_v = tk_vals[0]; min_k = 0;
                    for (int k = 1; k < K; ++k) if (tk_vals[k] < min_v) { min_v = tk_vals[k]; min_k = k; }
                }
            }
            if (two_stage_rescore) {
                // Partition candidates within (max_q4 - margin) to the front so low-temp
                // sampling only rescores tokens that carry non-negligible probability mass.
                float max_q4 = tk_vals[0];
                for (int k = 1; k < K; ++k) if (tk_vals[k] > max_q4) max_q4 = tk_vals[k];
                const float margin = (temp <= 0.25f) ? 3.5f : 8.0f;
                const float cutoff = max_q4 - margin;
                int n_rescore = 0;
                for (int k = 0; k < K; ++k) {
                    if (tk_vals[k] >= cutoff) {
                        if (k != n_rescore) {
                            float tv = tk_vals[n_rescore]; tk_vals[n_rescore] = tk_vals[k]; tk_vals[k] = tv;
                            int32_t ti = tk_ids[n_rescore]; tk_ids[n_rescore] = tk_ids[k]; tk_ids[k] = ti;
                        }
                        n_rescore++;
                    }
                }
                if (n_rescore < 8 && K >= 8) n_rescore = 8;
                if (n_rescore > K) n_rescore = K;
                struct q6k_rescore_args ra = { embd_raw, h_node, tk_ids, tk_vals, (uint32_t) n_rescore, H, q6_row_bytes };
                work_queue_run(ctx->hvx_queue, q6k_rescore_worker, &ra, (int) ctx->n_hvx);
                for (int k = n_rescore; k < K; ++k) tk_vals[k] = -1e30f;
            }
            float max_l = tk_vals[0];
            for (int k = 1; k < K; ++k) if (tk_vals[k] > max_l) max_l = tk_vals[k];
            const float inv_t = 1.0f / temp;
            float probs[64], sum_p = 0.0f;
            for (int k = 0; k < K; ++k) { probs[k] = expf((tk_vals[k] - max_l) * inv_t); sum_p += probs[k]; }
            const float inv_sum = 1.0f / sum_p;
            for (int k = 0; k < K; ++k) probs[k] *= inv_sum;

            int32_t accepted_child = -1;
            for (uint32_t j = (uint32_t) cur_node + 1; j < M; ++j) {
                if (g_tree.tree_parent[j] != cur_node) continue;
                float p_tok = 0.0f; int match_k = -1;
                for (int k = 0; k < K; ++k) if (tk_ids[k] == g_tree.tree_tok[j]) { p_tok = probs[k]; match_k = k; break; }
                float q_tok = g_tree.tree_edge_prob[j];
                if (q_tok < 1e-6f) q_tok = 1e-6f;
                float r = xorshift64_uniform(&rng);
                if (p_tok > 0.0f && r < (p_tok / q_tok)) { accepted_child = (int32_t) j; break; }
                if (match_k >= 0) probs[match_k] = (probs[match_k] > q_tok) ? (probs[match_k] - q_tok) : 0.0f;
            }
            if (accepted_child >= 0) {
                out_tokens[n_emit++] = g_tree.tree_tok[accepted_child];
                cur_node = accepted_child;
            } else {
                float rsum = 0.0f;
                for (int k = 0; k < K; ++k) rsum += probs[k];
                int32_t bonus = tk_ids[0];
                if (rsum > 0.0f) {
                    float u = xorshift64_uniform(&rng) * rsum, cdf = 0.0f;
                    for (int k = 0; k < K; ++k) { cdf += probs[k]; if (u <= cdf) { bonus = tk_ids[k]; break; } }
                }
                out_tokens[n_emit++] = bonus;
                break;
            }
        }
    }

    // conv_commit: state layout is [6][H], so shifting & appending is pure memcpy!
    const size_t conv_layer_elems    = (size_t) H * (d->l_cache - 1);
    const size_t tree_bx_layer_elems = (size_t) LFM3_MAX_BATCH * H;
    const size_t row_bytes = (size_t) H * sizeof(float);
    for (uint32_t ci = 0; ci < d->n_conv_layers; ++ci) {
        float * st = (float *) (uintptr_t) d->va_conv_state + (size_t) ci * conv_layer_elems;
        const float * tbx = (const float *) (uintptr_t) df->va_tree_bx + (size_t) ci * tree_bx_layer_elems;
        if (n_path >= 6) {
            const uint32_t base_k = n_path - 6;
            for (uint32_t k = 0; k < 6; ++k) {
                memcpy(st + (size_t) k * H, tbx + (size_t) path[base_k + k] * H, row_bytes);
            }
        } else {
            const uint32_t keep = 6 - n_path;
            memmove(st, st + (size_t) n_path * H, (size_t) keep * row_bytes);
            for (uint32_t k = 0; k < n_path; ++k) {
                memcpy(st + (size_t) (keep + k) * H, tbx + (size_t) path[k] * H, row_bytes);
            }
        }
    }

    // Head-major kv_commit: [n_head_kv][kv_cap][D] (supports SWA ring-buffer)
    const size_t kv_layer_elems      = (size_t) 2 * d->max_seq_len * KV_D;
    const size_t tree_kv_layer_elems = (size_t) 2 * LFM3_MAX_BATCH * KV_D;
    const uint32_t D = d->head_dim;
    for (uint32_t il = 0; il < d->n_layer; ++il) {
        const struct lfm3_layer_desc * L = &d->layers[il];
        if (!L->is_attn) continue;
        const uint32_t ai      = L->attn_idx;
        const uint32_t kv_cap  = (L->va_k_cache != 0 && L->kv_cap > 0) ? L->kv_cap : d->max_seq_len;
        const uint32_t kv_mask = (L->va_k_cache != 0) ? L->kv_mask : 0u;
        __fp16 * kv_base       = (__fp16 *) (uintptr_t) d->va_kv_cache + (size_t) ai * kv_layer_elems;
        __fp16 * k_cache       = (L->va_k_cache != 0) ? (__fp16 *) (uintptr_t) L->va_k_cache : kv_base;
        __fp16 * v_cache       = (L->va_v_cache != 0) ? (__fp16 *) (uintptr_t) L->va_v_cache : (kv_base + (size_t) d->max_seq_len * KV_D);
        const __fp16 * tk_base = (const __fp16 *) (uintptr_t) df->va_tree_kv + (size_t) ai * tree_kv_layer_elems;
        const __fp16 * tv_base = tk_base + (size_t) LFM3_MAX_BATCH * KV_D;
        for (uint32_t hkv = 0; hkv < d->n_head_kv; ++hkv) {
            __fp16 * kh = k_cache + (size_t) hkv * kv_cap * D;
            __fp16 * vh = v_cache + (size_t) hkv * kv_cap * D;
            const __fp16 * tkh = tk_base + (size_t) hkv * LFM3_MAX_BATCH * D;
            const __fp16 * tvh = tv_base + (size_t) hkv * LFM3_MAX_BATCH * D;
            for (uint32_t k = 0; k < n_path; ++k) {
                const uint32_t nid = (uint32_t) path[k];
                const uint32_t dst_pos = (uint32_t) cur_pos + k;
                const uint32_t slot = kv_mask ? (dst_pos & kv_mask) : dst_pos;
                memcpy(kh + (size_t) slot * D, tkh + (size_t) nid * D, (size_t) D * sizeof(__fp16));
                memcpy(vh + (size_t) slot * D, tvh + (size_t) nid * D, (size_t) D * sizeof(__fp16));
            }
        }
    }

    float * tap_tree_base = (float *) (uintptr_t) df->va_tap_tree;
    const uint32_t n_taps = df->n_target_layers;
    const size_t tap_row_bytes = (size_t) n_taps * H * sizeof(float);
    for (uint32_t k = 0; k < n_path; ++k) {
        if ((uint32_t) path[k] != k) {
            memcpy(tap_tree_base + (size_t) k * (n_taps * H),
                   tap_tree_base + (size_t) path[k] * (n_taps * H),
                   tap_row_bytes);
        }
    }
    lfm3_dcache_flush(tap_tree_base, (size_t) n_path * tap_row_bytes);
    if (lfm3_df2_inject(ctx, rt, df->va_tap_tree, n_path, (uint32_t) cur_pos, use_w8a8) != 0) {
        return -1;
    }

    *out_n_accepted = n_emit;
    return 0;
}

// --- Full Single-RPC DFlash2 Speculative Cycle: Draft -> Tree-Verify -> Accept -> Commit ---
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
        uint64_t * out_commit_us) {
    if (!rt || !rt->loaded || !rt->df2_loaded || tree_size < 2 || tree_size > LFM3_MAX_BATCH) {
        return -1;
    }
    const bool use_w8a8 = (flags & LFM3_FWD_FLAG_USE_F16_HMX) == 0;

    uint64_t t0 = HAP_perf_get_time_us();
    if (df2_phase1_draft(ctx, rt, anchor_tok, cur_pos, tree_size, temp, use_w8a8) != 0) return -1;
    uint64_t t1 = HAP_perf_get_time_us();
    if (df2_phase2_verify(ctx, rt, cur_pos, use_w8a8) != 0) return -1;
    uint64_t t2 = HAP_perf_get_time_us();
    if (df2_phase3_commit(ctx, rt, cur_pos, temp, top_k, rng_seed, use_w8a8, out_tokens, max_out_tokens, out_n_accepted) != 0) return -1;
    uint64_t t3 = HAP_perf_get_time_us();

    *out_draft_us  = t1 - t0;
    *out_verify_us = t2 - t1;
    *out_commit_us = t3 - t2;
    if (max_out_tokens >= 32 && *out_n_accepted <= 24) {
        out_tokens[27] = (int32_t) g_prof_v_gemm_us;
        out_tokens[28] = (int32_t) g_prof_v_sc_us;
        out_tokens[29] = (int32_t) g_prof_v_attn_us;
        out_tokens[30] = (int32_t) g_prof_v_norm_us;
        out_tokens[31] = (int32_t) g_prof_v_lm_us;
    }
    return 0;
}
