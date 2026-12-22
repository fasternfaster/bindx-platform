#ifndef LFM3_HMX_FA_H
#define LFM3_HMX_FA_H

#include <stdint.h>
#include <stddef.h>
#include <stdbool.h>
#include <string.h>
#include <math.h>

#include "htp-ctx.h"
#include "hvx-base.h"
#include "hvx-reduce.h"
#include "hvx-exp.h"
#include "hmx-utils.h"
#include "hmx-queue.h"
#include "hmx-fa-fp16-kernels.h"
#include "work-queue.h"
#include "lfm3_htp_types.h"

// ============================================================================
// HMX FP16 FlashAttention Engine for LFM3 Prefill + Long-Context Tree/Draft
//
// Uses Hexagon v79 HMX tensor core (`hmx_fa_qk_dot_tile`) for Q @ K^T (~2000 GFLOPs)
// combined with 6-thread HVX FP32 online softmax + sparse V-accumulation from 1-cycle
// VTCM. Fits in < 900 KB of VTCM for ANY sequence length (BC = 256 keys per block).
// ============================================================================

#define LFM3_FA_BC          256u
#define LFM3_FA_BC_TILES    (LFM3_FA_BC / HMX_FP16_TILE_N_COLS)   // 8
#define LFM3_FA_D           128u
#define LFM3_FA_D_TILES     (LFM3_FA_D / HMX_FP16_TILE_N_COLS)    // 4

static inline void lfm3_fa_acc_f16_128(HVX_Vector acc[4], const __fp16 * restrict v16, HVX_Vector pv) {
    const HVX_Vector * vv = (const HVX_Vector *) v16;
    HVX_VectorPair p0 = hvx_vec_f16_to_f32(vv[0]);
    HVX_VectorPair p1 = hvx_vec_f16_to_f32(vv[1]);
    acc[0] = Q6_Vsf_equals_Vqf32(Q6_Vqf32_vadd_Vqf32Vsf(Q6_Vqf32_vmpy_VsfVsf(pv, Q6_V_lo_W(p0)), acc[0]));
    acc[1] = Q6_Vsf_equals_Vqf32(Q6_Vqf32_vadd_Vqf32Vsf(Q6_Vqf32_vmpy_VsfVsf(pv, Q6_V_hi_W(p0)), acc[1]));
    acc[2] = Q6_Vsf_equals_Vqf32(Q6_Vqf32_vadd_Vqf32Vsf(Q6_Vqf32_vmpy_VsfVsf(pv, Q6_V_lo_W(p1)), acc[2]));
    acc[3] = Q6_Vsf_equals_Vqf32(Q6_Vqf32_vadd_Vqf32Vsf(Q6_Vqf32_vmpy_VsfVsf(pv, Q6_V_hi_W(p1)), acc[3]));
}

static inline float lfm3_fa_dot_q4_f16_128(const HVX_Vector q[4], const __fp16 * restrict k16) {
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

static inline float lfm3_fa_dot_q4_f32_128(const HVX_Vector q[4], const float * restrict kf) {
    const HVX_Vector * vk = (const HVX_Vector *) kf;
    HVX_Vector s0 = Q6_Vqf32_vmpy_VsfVsf(q[0], vk[0]);
    HVX_Vector s1 = Q6_Vqf32_vmpy_VsfVsf(q[1], vk[1]);
    HVX_Vector s2 = Q6_Vqf32_vmpy_VsfVsf(q[2], vk[2]);
    HVX_Vector s3 = Q6_Vqf32_vmpy_VsfVsf(q[3], vk[3]);
    HVX_Vector sum = Q6_Vsf_equals_Vqf32(Q6_Vqf32_vadd_Vqf32Vqf32(
            Q6_Vqf32_vadd_Vqf32Vqf32(s0, s1), Q6_Vqf32_vadd_Vqf32Vqf32(s2, s3)));
    return hvx_vec_get_f32(hvx_vec_reduce_sum_f32(sum));
}

static inline void lfm3_fa_acc_f32_128(HVX_Vector acc[4], const float * restrict vf, HVX_Vector pv) {
    const HVX_Vector * vv = (const HVX_Vector *) vf;
    acc[0] = Q6_Vsf_equals_Vqf32(Q6_Vqf32_vadd_Vqf32Vsf(Q6_Vqf32_vmpy_VsfVsf(pv, vv[0]), acc[0]));
    acc[1] = Q6_Vsf_equals_Vqf32(Q6_Vqf32_vadd_Vqf32Vsf(Q6_Vqf32_vmpy_VsfVsf(pv, vv[1]), acc[1]));
    acc[2] = Q6_Vsf_equals_Vqf32(Q6_Vqf32_vadd_Vqf32Vsf(Q6_Vqf32_vmpy_VsfVsf(pv, vv[2]), acc[2]));
    acc[3] = Q6_Vsf_equals_Vqf32(Q6_Vqf32_vadd_Vqf32Vsf(Q6_Vqf32_vmpy_VsfVsf(pv, vv[3]), acc[3]));
}

enum lfm3_fa_tail_mode {
    LFM3_FA_TAIL_NONE   = 0,  // Prefill (all K/V already in k_cache/v_cache)
    LFM3_FA_TAIL_TREE   = 1,  // Tree verify (uncommitted tree_k/tree_v with anc_mask)
    LFM3_FA_TAIL_SELF   = 2,  // DFlash2 draft (uncommitted B self K/V inside qkv)
};

struct lfm3_hmx_fa_ctx {
    // Inputs
    const float *  qkv;           // [m, qkv_stride]
    const __fp16 * k_cache;       // [n_head_kv][max_seq_len][128]
    const __fp16 * v_cache;       // [n_head_kv][max_seq_len][128]
    float *        attn_out;      // [m, n_embd]
    uint32_t       m;
    uint32_t       n_embd;
    uint32_t       n_head;
    uint32_t       n_head_kv;
    uint32_t       gqa;           // n_head / n_head_kv (4)
    uint32_t       qkv_stride;
    uint32_t       max_seq_len;
    uint32_t       hkv;
    uint32_t       n_rows_g;      // m * gqa
    uint32_t       n_row_tiles;   // ceil(n_rows_g / 32)
    bool           has_gate;
    float          q_scale;

    // Per-query committed key window [q_ks[t], q_ke[t])
    uint32_t       q_ks[LFM3_PREFILL_MAX_BATCH];
    uint32_t       q_ke[LFM3_PREFILL_MAX_BATCH];
    uint32_t       rt_max_ke[LFM3_PREFILL_MAX_BATCH * 4 / 32 + 1];

    // Optional uncommitted tail (verify tree or draft block)
    enum lfm3_fa_tail_mode tail_mode;
    const __fp16 * tree_k;        // [n_head_kv][LFM3_MAX_BATCH][128]
    const __fp16 * tree_v;        // [n_head_kv][LFM3_MAX_BATCH][128]
    const uint32_t * anc_mask;    // [m]

    // Current KV block [kp0, kp0 + b_cnt)
    uint32_t       kp0;
    uint32_t       b_cnt;
    uint32_t       n_col_tiles;

    // VTCM scratch buffers (total ~840 KB)
    __fp16 *       vtcm_q_tiles;  // [n_row_tiles][4][1024]
    __fp16 *       vtcm_k_raw;    // [BC][128]
    __fp16 *       vtcm_k_tiles;  // [BC_TILES][4][1024]
    __fp16 *       vtcm_s_tiles;  // [n_row_tiles][BC_TILES][1024]
    __fp16 *       vtcm_v_raw;    // [BC][128]
    float *        vtcm_acc;      // [n_rows_g][128]
    float *        vtcm_m;        // [n_rows_g]
    float *        vtcm_l;        // [n_rows_g]
    uint8_t *      vtcm_scales;   // [256] HMX column scales (q_scale)
};

// Step 1: Pack Q into HMX row-tiles + zero running accumulators (parallel over row pairs)
static void lfm3_hmx_fa_q_prep_worker(const htp_thread_t * th, unsigned int n, unsigned int i, void * data) {
    (void) th;
    struct lfm3_hmx_fa_ctx * fa = (struct lfm3_hmx_fa_ctx *) data;
    const uint32_t n_rows_pad = fa->n_row_tiles * HMX_FP16_TILE_N_ROWS;
    const uint32_t hq_base    = fa->hkv * fa->gqa;
    const uint32_t gqa        = fa->gqa;

    for (uint32_t r = i * 2; r < n_rows_pad; r += n * 2) {
        const uint32_t r0 = r / HMX_FP16_TILE_N_ROWS;
        const uint32_t r1 = r % HMX_FP16_TILE_N_ROWS;
        __fp16 * out_base = fa->vtcm_q_tiles + (size_t) r0 * LFM3_FA_D_TILES * HMX_FP16_TILE_N_ELMS;

        if (r >= fa->n_rows_g) {
            for (uint32_t d = 0; d < 4; ++d) {
                ((HVX_Vector *) (out_base + d * HMX_FP16_TILE_N_ELMS))[r1 / 2] = Q6_V_vzero();
            }
            continue;
        }

        const uint32_t t0 = r / gqa, g0 = r % gqa;
        const HVX_Vector * qp0 = (const HVX_Vector *) (fa->qkv + (size_t) t0 * fa->qkv_stride + (hq_base + g0) * LFM3_FA_D);

        const HVX_Vector * qp1 = NULL;
        if (r + 1 < fa->n_rows_g) {
            const uint32_t t1 = (r + 1) / gqa, g1 = (r + 1) % gqa;
            qp1 = (const HVX_Vector *) (fa->qkv + (size_t) t1 * fa->qkv_stride + (hq_base + g1) * LFM3_FA_D);
        }

        for (uint32_t d = 0; d < 4; ++d) {
            HVX_Vector v0 = qp0[d];
            HVX_Vector v1 = qp1 ? qp1[d] : Q6_V_vzero();
            ((HVX_Vector *) (out_base + d * HMX_FP16_TILE_N_ELMS))[r1 / 2] = hvx_vec_f32_to_f16_shuff(v0, v1);
        }

        // Init FP32 accumulators & online softmax state in VTCM
        HVX_Vector * a0 = (HVX_Vector *) (fa->vtcm_acc + (size_t) r * LFM3_FA_D);
        a0[0] = Q6_V_vzero(); a0[1] = Q6_V_vzero(); a0[2] = Q6_V_vzero(); a0[3] = Q6_V_vzero();
        fa->vtcm_m[r] = -1e30f;
        fa->vtcm_l[r] = 0.0f;
        if (r + 1 < fa->n_rows_g) {
            HVX_Vector * a1 = (HVX_Vector *) (fa->vtcm_acc + (size_t) (r + 1) * LFM3_FA_D);
            a1[0] = Q6_V_vzero(); a1[1] = Q6_V_vzero(); a1[2] = Q6_V_vzero(); a1[3] = Q6_V_vzero();
            fa->vtcm_m[r + 1] = -1e30f;
            fa->vtcm_l[r + 1] = 0.0f;
        }
    }
}

// Step 2a: Copy K & V block into VTCM and interleave K into HMX col-tiles (parallel over 32-key tiles)
static void lfm3_hmx_fa_kv_prep_worker(const htp_thread_t * th, unsigned int n, unsigned int i, void * data) {
    (void) th;
    struct lfm3_hmx_fa_ctx * fa = (struct lfm3_hmx_fa_ctx *) data;
    const __fp16 * kc_head = fa->k_cache + (size_t) fa->hkv * fa->max_seq_len * LFM3_FA_D;
    const __fp16 * vc_head = fa->v_cache + (size_t) fa->hkv * fa->max_seq_len * LFM3_FA_D;

    for (uint32_t ct = i; ct < fa->n_col_tiles; ct += n) {
        const uint32_t r_start = ct * HMX_FP16_TILE_N_ROWS;
        const uint32_t valid   = (fa->b_cnt - r_start < 32u) ? (fa->b_cnt - r_start) : 32u;
        const size_t   bytes   = (size_t) valid * LFM3_FA_D * sizeof(__fp16);
        memcpy(fa->vtcm_k_raw + (size_t) r_start * LFM3_FA_D,
               kc_head + (size_t) (fa->kp0 + r_start) * LFM3_FA_D,
               bytes);
        memcpy(fa->vtcm_v_raw + (size_t) r_start * LFM3_FA_D,
               vc_head + (size_t) (fa->kp0 + r_start) * LFM3_FA_D,
               bytes);
        if (valid < 32u) {
            memset(fa->vtcm_k_raw + (size_t) (r_start + valid) * LFM3_FA_D, 0,
                   (size_t) (32u - valid) * LFM3_FA_D * sizeof(__fp16));
        }
        hmx_interleave_rows_to_tiles(fa->vtcm_k_tiles, fa->vtcm_k_raw,
                                     fa->b_cnt, LFM3_FA_D, LFM3_FA_D,
                                     r_start, r_start + 32u);
    }
}

// Step 2b: HMX Q @ K^T worker (runs on ctx->hmx_queue!)
static void lfm3_hmx_fa_qk_worker(const htp_thread_t * th, void * data) {
    (void) th;
    struct lfm3_hmx_fa_ctx * fa = (struct lfm3_hmx_fa_ctx *) data;
    const size_t dot_stride = LFM3_FA_D_TILES * HMX_FP16_TILE_N_ELMS;

    asm volatile(HMX_CLRACC_F16());
    asm volatile(HMX_SET_BIAS("%0") :: "r"((unsigned int) (uintptr_t) fa->vtcm_scales));

    for (uint32_t rt = 0; rt < fa->n_row_tiles; ++rt) {
        if (fa->kp0 >= fa->rt_max_ke[rt]) continue;
        const __fp16 * row_tiles = fa->vtcm_q_tiles + (size_t) rt * dot_stride;
        __fp16 *       s_row     = fa->vtcm_s_tiles + (size_t) rt * LFM3_FA_BC_TILES * HMX_FP16_TILE_N_ELMS;
        for (uint32_t ct = 0; ct < fa->n_col_tiles; ++ct) {
            if (fa->kp0 + ct * 32u >= fa->rt_max_ke[rt]) break;
            const __fp16 * col_tiles = fa->vtcm_k_tiles + (size_t) ct * dot_stride;
            hmx_fa_qk_dot_tile(row_tiles, col_tiles, s_row + (size_t) ct * HMX_FP16_TILE_N_ELMS, LFM3_FA_D_TILES);
        }
    }
}

// Helper: online softmax + sparse V-acc on one 32-key score vector `sv` for query row `r`
static inline void lfm3_hmx_fa_apply_32(
        struct lfm3_hmx_fa_ctx * fa,
        uint32_t r,
        uint32_t k_off,      // offset within current BC block (0, 32, 64, ...)
        uint32_t ks,
        uint32_t ke,
        HVX_Vector sv) {
    const uint32_t kp = fa->kp0 + k_off;
    const uint32_t cnt = (fa->b_cnt - k_off < 32u) ? (fa->b_cnt - k_off) : 32u;
    const uint32_t kp_hi = kp + cnt;
    if (kp >= ke || kp_hi <= ks) return;

    const uint32_t u0 = (ks > kp) ? (ks - kp) : 0;
    const uint32_t u1 = (ke < kp_hi) ? (ke - kp) : cnt;

    float scores[32] __attribute__((aligned(128)));
    if (u0 > 0 || u1 < 32u) {
        *(HVX_Vector *) scores = sv;
        for (uint32_t u = 0; u < u0; ++u) scores[u] = -1e30f;
        for (uint32_t u = u1; u < 32u; ++u) scores[u] = -1e30f;
        sv = *(const HVX_Vector *) scores;
    }

    const float bmax = hvx_vec_get_f32(hvx_vec_reduce_max_f32(sv));
    float m_old = fa->vtcm_m[r];
    float l_sum = fa->vtcm_l[r];
    const float new_max = (bmax > m_old) ? bmax : m_old;
    HVX_Vector * acc = (HVX_Vector *) (fa->vtcm_acc + (size_t) r * LFM3_FA_D);

    if (m_old > -1e29f && new_max > m_old) {
        const float rescale = expf(m_old - new_max);
        const HVX_Vector rv = hvx_vec_splat_f32(rescale);
        acc[0] = Q6_Vsf_equals_Vqf32(Q6_Vqf32_vmpy_VsfVsf(acc[0], rv));
        acc[1] = Q6_Vsf_equals_Vqf32(Q6_Vqf32_vmpy_VsfVsf(acc[1], rv));
        acc[2] = Q6_Vsf_equals_Vqf32(Q6_Vqf32_vmpy_VsfVsf(acc[2], rv));
        acc[3] = Q6_Vsf_equals_Vqf32(Q6_Vqf32_vmpy_VsfVsf(acc[3], rv));
        l_sum *= rescale;
    }
    fa->vtcm_m[r] = new_max;
    if (bmax < new_max - 12.0f) {
        fa->vtcm_l[r] = l_sum;
        return;
    }

    HVX_Vector pv = hvx_vec_exp_f32(Q6_Vsf_equals_Vqf32(Q6_Vqf32_vsub_VsfVsf(sv, hvx_vec_splat_f32(new_max))));
    float probs[32] __attribute__((aligned(128)));
    *(HVX_Vector *) probs = pv;
    const __fp16 * v_blk = fa->vtcm_v_raw + (size_t) k_off * LFM3_FA_D;
    for (uint32_t j = u0; j < u1; ++j) {
        const float p = probs[j];
        l_sum += p;
        if (p > 1e-6f) {
            lfm3_fa_acc_f16_128(acc, v_blk + (size_t) j * LFM3_FA_D, hvx_vec_splat_f32(p));
        }
    }
    fa->vtcm_l[r] = l_sum;
}

// Step 2c: Parallel HVX Online Softmax + Sparse V-Accumulate on HMX S-tiles
static void lfm3_hmx_fa_softmax_worker(const htp_thread_t * th, unsigned int n, unsigned int i, void * data) {
    (void) th;
    struct lfm3_hmx_fa_ctx * fa = (struct lfm3_hmx_fa_ctx *) data;
    const uint32_t gqa = fa->gqa;

    for (uint32_t r = i * 2; r < fa->n_rows_g; r += n * 2) {
        const uint32_t r0 = r / HMX_FP16_TILE_N_ROWS;
        const uint32_t r1 = r % HMX_FP16_TILE_N_ROWS;
        if (fa->kp0 >= fa->rt_max_ke[r0]) continue;

        const uint32_t t0  = r / gqa;
        const uint32_t ks0 = fa->q_ks[t0], ke0 = fa->q_ke[t0];
        const bool     has_r1 = (r + 1 < fa->n_rows_g);
        const uint32_t t1  = has_r1 ? ((r + 1) / gqa) : 0;
        const uint32_t ks1 = has_r1 ? fa->q_ks[t1] : 0;
        const uint32_t ke1 = has_r1 ? fa->q_ke[t1] : 0;

        const __fp16 * s_row = fa->vtcm_s_tiles + (size_t) r0 * LFM3_FA_BC_TILES * HMX_FP16_TILE_N_ELMS;

        for (uint32_t ct = 0; ct < fa->n_col_tiles; ct += 2) {
            const uint32_t k_off = ct * 32u;
            if (fa->kp0 + k_off >= fa->rt_max_ke[r0]) break;

            const HVX_Vector * pv_s0 = ((const HVX_Vector *) (s_row + (size_t) ct * HMX_FP16_TILE_N_ELMS)) + r1 / 2;
            const HVX_Vector   v_s0  = *pv_s0;
            const HVX_Vector   v_s1  = (ct + 1 < fa->n_col_tiles && fa->kp0 + k_off + 32u < fa->rt_max_ke[r0])
                                       ? *(pv_s0 + 16) : Q6_V_vzero();

            HVX_VectorPair vp = Q6_W_vdeal_VVR(v_s1, v_s0, -2);
            HVX_VectorPair p_r0 = hvx_vec_f16_to_f32(Q6_V_lo_W(vp));
            lfm3_hmx_fa_apply_32(fa, r, k_off, ks0, ke0, Q6_V_lo_W(p_r0));
            if (ct + 1 < fa->n_col_tiles) {
                lfm3_hmx_fa_apply_32(fa, r, k_off + 32u, ks0, ke0, Q6_V_hi_W(p_r0));
            }

            if (has_r1) {
                HVX_VectorPair p_r1 = hvx_vec_f16_to_f32(Q6_V_hi_W(vp));
                lfm3_hmx_fa_apply_32(fa, r + 1, k_off, ks1, ke1, Q6_V_lo_W(p_r1));
                if (ct + 1 < fa->n_col_tiles) {
                    lfm3_hmx_fa_apply_32(fa, r + 1, k_off + 32u, ks1, ke1, Q6_V_hi_W(p_r1));
                }
            }
        }
    }
}

// Step 3: Optional uncommitted tail (tree or draft block) + Finalize (gate / l_sum)
static void lfm3_hmx_fa_finalize_worker(const htp_thread_t * th, unsigned int n, unsigned int i, void * data) {
    (void) th;
    struct lfm3_hmx_fa_ctx * fa = (struct lfm3_hmx_fa_ctx *) data;
    const uint32_t gqa     = fa->gqa;
    const uint32_t hq_base = fa->hkv * gqa;
    const uint32_t kv_dim  = fa->n_head_kv * LFM3_FA_D;
    const __fp16 * tk_head = fa->tree_k ? (fa->tree_k + (size_t) fa->hkv * LFM3_MAX_BATCH * LFM3_FA_D) : NULL;
    const __fp16 * tv_head = fa->tree_v ? (fa->tree_v + (size_t) fa->hkv * LFM3_MAX_BATCH * LFM3_FA_D) : NULL;

    float scores[32] __attribute__((aligned(128)));
    float probs[32]  __attribute__((aligned(128)));

    for (uint32_t r = i; r < fa->n_rows_g; r += n) {
        const uint32_t t  = r / gqa;
        const uint32_t hq = hq_base + (r % gqa);
        HVX_Vector * acc = (HVX_Vector *) (fa->vtcm_acc + (size_t) r * LFM3_FA_D);
        float m_max = fa->vtcm_m[r];
        float l_sum = fa->vtcm_l[r];

        if (fa->tail_mode == LFM3_FA_TAIL_TREE) {
            const HVX_Vector * qp = (const HVX_Vector *) (fa->qkv + (size_t) t * fa->qkv_stride + hq * LFM3_FA_D);
            HVX_Vector qv[4] = { qp[0], qp[1], qp[2], qp[3] };
            const uint32_t mask = fa->anc_mask[t];
            uint32_t n_anc = 0;
            uint32_t anc_idx[32];
            for (uint32_t a_i = 0; a_i < fa->m; ++a_i) {
                if ((mask & (1u << a_i)) != 0u) {
                    anc_idx[n_anc] = a_i;
                    scores[n_anc] = lfm3_fa_dot_q4_f16_128(qv, tk_head + (size_t) a_i * LFM3_FA_D) * fa->q_scale;
                    n_anc++;
                }
            }
            for (uint32_t u = n_anc; u < 32u; ++u) scores[u] = -1e30f;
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
            for (uint32_t u = 0; u < n_anc; ++u) {
                const float p = probs[u];
                l_sum += p;
                if (p > 1e-6f) {
                    lfm3_fa_acc_f16_128(acc, tv_head + (size_t) anc_idx[u] * LFM3_FA_D, hvx_vec_splat_f32(p));
                }
            }
        } else if (fa->tail_mode == LFM3_FA_TAIL_SELF) {
            const HVX_Vector * qp = (const HVX_Vector *) (fa->qkv + (size_t) t * fa->qkv_stride + hq * LFM3_FA_D);
            HVX_Vector qv[4] = { qp[0], qp[1], qp[2], qp[3] };
            for (uint32_t j = 0; j < fa->m; ++j) {
                const float * kj = fa->qkv + (size_t) j * fa->qkv_stride + fa->n_embd + fa->hkv * LFM3_FA_D;
                scores[j] = lfm3_fa_dot_q4_f32_128(qv, kj) * fa->q_scale;
            }
            for (uint32_t u = fa->m; u < 32u; ++u) scores[u] = -1e30f;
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
            for (uint32_t u = 0; u < fa->m; ++u) {
                const float p = probs[u];
                l_sum += p;
                if (p > 1e-6f) {
                    const float * vj = fa->qkv + (size_t) u * fa->qkv_stride + fa->n_embd + kv_dim + fa->hkv * LFM3_FA_D;
                    lfm3_fa_acc_f32_128(acc, vj, hvx_vec_splat_f32(p));
                }
            }
        }

        float scale_out = 1.0f / l_sum;
        if (fa->has_gate) {
            const float g_dot = fa->qkv[(size_t) t * fa->qkv_stride + fa->n_embd + 2 * kv_dim + hq];
            scale_out *= 1.0f / (1.0f + expf(-g_dot));
        }
        const HVX_Vector inv_lg = hvx_vec_splat_f32(scale_out);
        HVX_Vector * dst = (HVX_Vector *) (fa->attn_out + (size_t) t * fa->n_embd + hq * LFM3_FA_D);
        dst[0] = Q6_Vsf_equals_Vqf32(Q6_Vqf32_vmpy_VsfVsf(acc[0], inv_lg));
        dst[1] = Q6_Vsf_equals_Vqf32(Q6_Vqf32_vmpy_VsfVsf(acc[1], inv_lg));
        dst[2] = Q6_Vsf_equals_Vqf32(Q6_Vqf32_vmpy_VsfVsf(acc[2], inv_lg));
        dst[3] = Q6_Vsf_equals_Vqf32(Q6_Vqf32_vmpy_VsfVsf(acc[3], inv_lg));
    }
}

// Execute HMX FP16 FlashAttention across all KV heads (`n_head_kv = 4`, `D = 128`).
static inline bool lfm3_hmx_fa_execute(struct htp_context * ctx, struct lfm3_hmx_fa_ctx * fa) {
    if (!ctx->hmx_queue || !ctx->vtcm_base) return false;
    fa->gqa         = fa->n_head / fa->n_head_kv;
    fa->n_rows_g    = fa->m * fa->gqa;
    fa->n_row_tiles = (fa->n_rows_g + HMX_FP16_TILE_N_ROWS - 1) / HMX_FP16_TILE_N_ROWS;
    fa->q_scale     = 1.0f / sqrtf((float) LFM3_FA_D);

    // Partition VTCM (~840 KB max, always << 8 MB VTCM!)
    uint8_t * vp = ctx->vtcm_base;
    size_t sz_q  = hex_round_up((size_t) fa->n_row_tiles * LFM3_FA_D_TILES * HMX_FP16_TILE_SIZE, 2048);
    size_t sz_kr = hex_round_up((size_t) LFM3_FA_BC * LFM3_FA_D * sizeof(__fp16), 2048);
    size_t sz_kt = hex_round_up((size_t) LFM3_FA_BC_TILES * LFM3_FA_D_TILES * HMX_FP16_TILE_SIZE, 2048);
    size_t sz_st = hex_round_up((size_t) fa->n_row_tiles * LFM3_FA_BC_TILES * HMX_FP16_TILE_SIZE, 2048);
    size_t sz_vr = hex_round_up((size_t) LFM3_FA_BC * LFM3_FA_D * sizeof(__fp16), 2048);
    size_t sz_ac = hex_round_up((size_t) fa->n_rows_g * LFM3_FA_D * sizeof(float), 2048);
    size_t sz_ml = hex_round_up((size_t) fa->n_rows_g * sizeof(float), 128);
    size_t sz_sc = 256;
    if (sz_q + sz_kr + sz_kt + sz_st + sz_vr + sz_ac + 2 * sz_ml + sz_sc > ctx->vtcm_size) {
        return false;
    }

    fa->vtcm_q_tiles = (__fp16 *) vp; vp += sz_q;
    fa->vtcm_k_raw   = (__fp16 *) vp; vp += sz_kr;
    fa->vtcm_k_tiles = (__fp16 *) vp; vp += sz_kt;
    fa->vtcm_s_tiles = (__fp16 *) vp; vp += sz_st;
    fa->vtcm_v_raw   = (__fp16 *) vp; vp += sz_vr;
    fa->vtcm_acc     = (float *)  vp; vp += sz_ac;
    fa->vtcm_m       = (float *)  vp; vp += sz_ml;
    fa->vtcm_l       = (float *)  vp; vp += sz_ml;
    fa->vtcm_scales  = vp;

    hmx_init_column_scales(fa->vtcm_scales, hvx_vec_splat_f16((__fp16) fa->q_scale));

    uint32_t global_ks = 0xFFFFFFFFu;
    uint32_t global_ke = 0;
    for (uint32_t rt = 0; rt < fa->n_row_tiles; ++rt) fa->rt_max_ke[rt] = 0;
    for (uint32_t t = 0; t < fa->m; ++t) {
        if (fa->q_ks[t] < global_ks) global_ks = fa->q_ks[t];
        if (fa->q_ke[t] > global_ke) global_ke = fa->q_ke[t];
        for (uint32_t g = 0; g < fa->gqa; ++g) {
            const uint32_t rt = (t * fa->gqa + g) / HMX_FP16_TILE_N_ROWS;
            if (fa->q_ke[t] > fa->rt_max_ke[rt]) fa->rt_max_ke[rt] = fa->q_ke[t];
        }
    }

    for (uint32_t hkv = 0; hkv < fa->n_head_kv; ++hkv) {
        fa->hkv = hkv;
        work_queue_run(ctx->hvx_queue, lfm3_hmx_fa_q_prep_worker, fa, (int) ctx->n_hvx);

        if (global_ks < global_ke) {
            for (uint32_t kp0 = global_ks; kp0 < global_ke; kp0 += LFM3_FA_BC) {
                fa->kp0         = kp0;
                fa->b_cnt       = (global_ke - kp0 < LFM3_FA_BC) ? (global_ke - kp0) : LFM3_FA_BC;
                fa->n_col_tiles = (fa->b_cnt + HMX_FP16_TILE_N_COLS - 1) / HMX_FP16_TILE_N_COLS;

                work_queue_run(ctx->hvx_queue, lfm3_hmx_fa_kv_prep_worker, fa, (int) ctx->n_hvx);
                hmx_queue_push(ctx->hmx_queue, hmx_queue_make_desc(lfm3_hmx_fa_qk_worker, fa));
                hmx_queue_flush(ctx->hmx_queue);
                work_queue_run(ctx->hvx_queue, lfm3_hmx_fa_softmax_worker, fa, (int) ctx->n_hvx);
            }
        }

        work_queue_run(ctx->hvx_queue, lfm3_hmx_fa_finalize_worker, fa, (int) ctx->n_hvx);
    }
    return true;
}

#endif // LFM3_HMX_FA_H
