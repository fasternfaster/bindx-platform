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
// Full HMX FP16 FlashAttention Engine for LFM3 Prefill + Long-Context Decode
//
// Runs BOTH Q @ K^T AND P @ V on Hexagon v79's 2000-GFLOP HMX tensor core
// (`hmx_fa_qk_dot_tile`), with 2-pass HVX FP32 online softmax (zero large stack
// buffers!) and dynamic BC (1024 for decode M<=32, 512 for prefill M>32) to
// minimize HMX/HVX sync barriers across 3k-4k+ contexts.
// ============================================================================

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
    LFM3_FA_TAIL_NONE   = 0,
    LFM3_FA_TAIL_TREE   = 1,
    LFM3_FA_TAIL_SELF   = 2,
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
    uint32_t       gqa;
    uint32_t       qkv_stride;
    uint32_t       max_seq_len;   // KV stride per head (full max_seq_len or SWA ring kv_cap)
    uint32_t       kv_mask;       // 0 for linear KV, or (kv_cap - 1) for power-of-2 ring KV
    uint32_t       hkv;
    uint32_t       n_rows_g;
    uint32_t       n_row_tiles;
    uint32_t       bc;            // Dynamic KV block size (1024 for decode, 512 for prefill)
    uint32_t       bc_tiles;      // bc / 32
    bool           has_gate;
    float          q_scale;

    // Per-query committed key window [q_ks[t], q_ke[t])
    uint32_t       q_ks[LFM3_PREFILL_MAX_BATCH];
    uint32_t       q_ke[LFM3_PREFILL_MAX_BATCH];
    uint32_t       rt_max_ke[LFM3_PREFILL_MAX_BATCH * 4 / 32 + 1];

    // Optional uncommitted tail (verify tree or draft block)
    enum lfm3_fa_tail_mode tail_mode;
    const __fp16 *   tree_k;
    const __fp16 *   tree_v;
    const uint32_t * anc_mask;

    // Current KV block [kp0, kp0 + b_cnt)
    uint32_t       kp0;
    uint32_t       b_cnt;
    uint32_t       n_col_tiles;

    // VTCM scratch buffers (1.4-2.8 MB, well inside 8 MB VTCM)
    __fp16 *       vtcm_q_tiles;   // [n_row_tiles][4][1024]
    __fp16 *       vtcm_k_raw;     // [bc][128]
    __fp16 *       vtcm_k_tiles;   // [bc_tiles][4][1024]
    __fp16 *       vtcm_v_raw;     // [bc][128]
    __fp16 *       vtcm_v_tiles;   // [4][bc_tiles][1024]
    __fp16 *       vtcm_sp_tiles;  // [n_row_tiles][bc_tiles][1024] (S in, P out in-place!)
    __fp16 *       vtcm_do_tiles;  // [n_row_tiles][4][1024]
    float *        vtcm_acc;       // [n_rows_g][128]
    float *        vtcm_m;         // [n_rows_g]
    float *        vtcm_l;         // [n_rows_g]
    uint8_t *      vtcm_scales_qk; // [256]
    uint8_t *      vtcm_scales_id; // [256]
};

// Step 1: Pack Q into HMX row-tiles + zero running FP32 accumulators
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

// Step 2a: Copy K & V block into VTCM, interleave K (row-tiles) and V (col-tiles) for HMX
static void lfm3_hmx_fa_kv_prep_worker(const htp_thread_t * th, unsigned int n, unsigned int i, void * data) {
    (void) th;
    struct lfm3_hmx_fa_ctx * fa = (struct lfm3_hmx_fa_ctx *) data;
    const __fp16 * kc_head = fa->k_cache + (size_t) fa->hkv * fa->max_seq_len * LFM3_FA_D;
    const __fp16 * vc_head = fa->v_cache + (size_t) fa->hkv * fa->max_seq_len * LFM3_FA_D;
    const uint32_t padded_rows = fa->n_col_tiles * HMX_FP16_TILE_N_ROWS;

    for (uint32_t ct = i; ct < fa->n_col_tiles; ct += n) {
        const uint32_t r_start = ct * HMX_FP16_TILE_N_ROWS;
        const uint32_t valid   = (fa->b_cnt - r_start < 32u) ? (fa->b_cnt - r_start) : 32u;
        __fp16 * dst_k = fa->vtcm_k_raw + (size_t) r_start * LFM3_FA_D;
        __fp16 * dst_v = fa->vtcm_v_raw + (size_t) r_start * LFM3_FA_D;
        if (!fa->kv_mask) {
            const size_t bytes = (size_t) valid * LFM3_FA_D * sizeof(__fp16);
            memcpy(dst_k, kc_head + (size_t) (fa->kp0 + r_start) * LFM3_FA_D, bytes);
            memcpy(dst_v, vc_head + (size_t) (fa->kp0 + r_start) * LFM3_FA_D, bytes);
        } else {
            const uint32_t s0    = (fa->kp0 + r_start) & fa->kv_mask;
            const uint32_t first = (s0 + valid > fa->max_seq_len) ? (fa->max_seq_len - s0) : valid;
            const size_t   b1    = (size_t) first * LFM3_FA_D * sizeof(__fp16);
            memcpy(dst_k, kc_head + (size_t) s0 * LFM3_FA_D, b1);
            memcpy(dst_v, vc_head + (size_t) s0 * LFM3_FA_D, b1);
            if (first < valid) {
                const size_t b2 = (size_t) (valid - first) * LFM3_FA_D * sizeof(__fp16);
                memcpy(dst_k + (size_t) first * LFM3_FA_D, kc_head, b2);
                memcpy(dst_v + (size_t) first * LFM3_FA_D, vc_head, b2);
            }
        }
        if (valid < 32u) {
            const size_t pad_b = (size_t) (32u - valid) * LFM3_FA_D * sizeof(__fp16);
            memset(fa->vtcm_k_raw + (size_t) (r_start + valid) * LFM3_FA_D, 0, pad_b);
            memset(fa->vtcm_v_raw + (size_t) (r_start + valid) * LFM3_FA_D, 0, pad_b);
        }
        hmx_interleave_rows_to_tiles(fa->vtcm_k_tiles, fa->vtcm_k_raw,
                                     fa->b_cnt, LFM3_FA_D, LFM3_FA_D,
                                     r_start, r_start + 32u);
        hmx_interleave_cols_to_tiles(fa->vtcm_v_tiles, fa->vtcm_v_raw,
                                     padded_rows, LFM3_FA_D, LFM3_FA_D,
                                     fa->n_col_tiles, r_start, r_start + 32u);
    }
}

// Step 2b: HMX S = Q @ K^T (runs on ctx->hmx_queue!)
static void lfm3_hmx_fa_qk_worker(const htp_thread_t * th, void * data) {
    (void) th;
    struct lfm3_hmx_fa_ctx * fa = (struct lfm3_hmx_fa_ctx *) data;
    const size_t dot_stride = LFM3_FA_D_TILES * HMX_FP16_TILE_N_ELMS;

    asm volatile(HMX_CLRACC_F16());
    asm volatile(HMX_SET_BIAS("%0") :: "r"((unsigned int) (uintptr_t) fa->vtcm_scales_qk));

    for (uint32_t rt = 0; rt < fa->n_row_tiles; ++rt) {
        if (fa->kp0 >= fa->rt_max_ke[rt]) continue;
        const __fp16 * row_tiles = fa->vtcm_q_tiles + (size_t) rt * dot_stride;
        __fp16 *       s_row     = fa->vtcm_sp_tiles + (size_t) rt * fa->bc_tiles * HMX_FP16_TILE_N_ELMS;
        for (uint32_t ct = 0; ct < fa->n_col_tiles; ++ct) {
            if (fa->kp0 + ct * 32u >= fa->rt_max_ke[rt]) break;
            const __fp16 * col_tiles = fa->vtcm_k_tiles + (size_t) ct * dot_stride;
            hmx_fa_qk_dot_tile(row_tiles, col_tiles, s_row + (size_t) ct * HMX_FP16_TILE_N_ELMS, LFM3_FA_D_TILES);
        }
    }
}

// Helper: mask one 32-key score vector `sv` against [ks, ke) and block end `b_cnt`
static inline HVX_Vector lfm3_hmx_fa_mask_32(
        HVX_Vector sv, uint32_t kp0, uint32_t k_off, uint32_t b_cnt, uint32_t ks, uint32_t ke) {
    const uint32_t kp    = kp0 + k_off;
    const uint32_t cnt   = (b_cnt > k_off) ? ((b_cnt - k_off < 32u) ? (b_cnt - k_off) : 32u) : 0u;
    const uint32_t kp_hi = kp + cnt;
    if (cnt == 0u || kp >= ke || kp_hi <= ks) {
        return hvx_vec_splat_f32(-1e30f);
    }
    const uint32_t u0 = (ks > kp) ? (ks - kp) : 0u;
    const uint32_t u1 = (ke < kp_hi) ? (ke - kp) : cnt;
    if (u0 == 0u && u1 == 32u) {
        return sv;
    }
    float tmp[32] __attribute__((aligned(128)));
    *(HVX_Vector *) tmp = sv;
    for (uint32_t u = 0; u < u0; ++u) tmp[u] = -1e30f;
    for (uint32_t u = u1; u < 32u; ++u) tmp[u] = -1e30f;
    return *(const HVX_Vector *) tmp;
}

// Step 2c: 2-pass HVX Online Softmax -> Pack FP16 P tiles in-place into vtcm_sp_tiles
// Zero large stack arrays -> works for arbitrary BC (512, 1024, 2048)!
static void lfm3_hmx_fa_softmax_pack_p_worker(const htp_thread_t * th, unsigned int n, unsigned int i, void * data) {
    (void) th;
    struct lfm3_hmx_fa_ctx * fa = (struct lfm3_hmx_fa_ctx *) data;
    const uint32_t gqa        = fa->gqa;
    const uint32_t n_ct       = fa->n_col_tiles;
    const uint32_t n_rows_pad = fa->n_row_tiles * HMX_FP16_TILE_N_ROWS;
    const HVX_Vector v_neg_inf = hvx_vec_splat_f32(-1e30f);

    for (uint32_t r = i * 2; r < n_rows_pad; r += n * 2) {
        const uint32_t r0 = r / HMX_FP16_TILE_N_ROWS;
        const uint32_t r1 = r % HMX_FP16_TILE_N_ROWS;
        if (fa->kp0 >= fa->rt_max_ke[r0]) continue;

        __fp16 * sp_row = fa->vtcm_sp_tiles + (size_t) r0 * fa->bc_tiles * HMX_FP16_TILE_N_ELMS;
        const bool has_r0 = (r < fa->n_rows_g);
        const bool has_r1 = (r + 1 < fa->n_rows_g);
        if (!has_r0) {
            for (uint32_t ct = 0; ct < n_ct; ++ct) {
                ((HVX_Vector *) (sp_row + (size_t) ct * HMX_FP16_TILE_N_ELMS))[r1 / 2] = Q6_V_vzero();
            }
            continue;
        }

        const uint32_t t0  = r / gqa;
        const uint32_t ks0 = fa->q_ks[t0], ke0 = fa->q_ke[t0];
        const uint32_t t1  = has_r1 ? ((r + 1) / gqa) : 0u;
        const uint32_t ks1 = has_r1 ? fa->q_ks[t1] : 0u;
        const uint32_t ke1 = has_r1 ? fa->q_ke[t1] : 0u;

        // Pass 1: Find masked block max over sp_row (reading from 1-cycle VTCM)
        HVX_Vector vmax0 = v_neg_inf;
        HVX_Vector vmax1 = v_neg_inf;
        for (uint32_t ct = 0; ct < n_ct; ct += 2) {
            const uint32_t k_off = ct * 32u;
            const bool active0 = (fa->kp0 + k_off < fa->rt_max_ke[r0]);
            const bool active1 = (ct + 1 < n_ct && fa->kp0 + k_off + 32u < fa->rt_max_ke[r0]);
            if (!active0) break;

            const HVX_Vector * pv_s0 = ((const HVX_Vector *) (sp_row + (size_t) ct * HMX_FP16_TILE_N_ELMS)) + r1 / 2;
            const HVX_Vector   v_s0  = *pv_s0;
            const HVX_Vector   v_s1  = active1 ? *(pv_s0 + 16) : Q6_V_vzero();

            HVX_VectorPair vp   = Q6_W_vdeal_VVR(v_s1, v_s0, -2);
            HVX_VectorPair p_r0 = hvx_vec_f16_to_f32(Q6_V_lo_W(vp));
            vmax0 = Q6_Vsf_vmax_VsfVsf(vmax0, lfm3_hmx_fa_mask_32(Q6_V_lo_W(p_r0), fa->kp0, k_off, fa->b_cnt, ks0, ke0));
            if (active1) {
                vmax0 = Q6_Vsf_vmax_VsfVsf(vmax0, lfm3_hmx_fa_mask_32(Q6_V_hi_W(p_r0), fa->kp0, k_off + 32u, fa->b_cnt, ks0, ke0));
            }
            if (has_r1) {
                HVX_VectorPair p_r1 = hvx_vec_f16_to_f32(Q6_V_hi_W(vp));
                vmax1 = Q6_Vsf_vmax_VsfVsf(vmax1, lfm3_hmx_fa_mask_32(Q6_V_lo_W(p_r1), fa->kp0, k_off, fa->b_cnt, ks1, ke1));
                if (active1) {
                    vmax1 = Q6_Vsf_vmax_VsfVsf(vmax1, lfm3_hmx_fa_mask_32(Q6_V_hi_W(p_r1), fa->kp0, k_off + 32u, fa->b_cnt, ks1, ke1));
                }
            }
        }

        // Update running m, rescale running FP32 O (`vtcm_acc`) ONCE for this block
        const float bmax0  = hvx_vec_get_f32(hvx_vec_reduce_max_f32(vmax0));
        const float m_old0 = fa->vtcm_m[r];
        const float m_new0 = (bmax0 > m_old0) ? bmax0 : m_old0;
        if (m_old0 > -1e29f && m_new0 > m_old0) {
            const float rs0 = expf(m_old0 - m_new0);
            const HVX_Vector rv0 = hvx_vec_splat_f32(rs0);
            HVX_Vector * acc0 = (HVX_Vector *) (fa->vtcm_acc + (size_t) r * LFM3_FA_D);
            acc0[0] = Q6_Vsf_equals_Vqf32(Q6_Vqf32_vmpy_VsfVsf(acc0[0], rv0));
            acc0[1] = Q6_Vsf_equals_Vqf32(Q6_Vqf32_vmpy_VsfVsf(acc0[1], rv0));
            acc0[2] = Q6_Vsf_equals_Vqf32(Q6_Vqf32_vmpy_VsfVsf(acc0[2], rv0));
            acc0[3] = Q6_Vsf_equals_Vqf32(Q6_Vqf32_vmpy_VsfVsf(acc0[3], rv0));
            fa->vtcm_l[r] *= rs0;
        }
        fa->vtcm_m[r] = m_new0;
        const bool skip0 = (bmax0 < -1e29f || bmax0 < m_new0 - 14.0f);

        bool skip1 = true;
        float m_new1 = -1e30f;
        if (has_r1) {
            const float bmax1  = hvx_vec_get_f32(hvx_vec_reduce_max_f32(vmax1));
            const float m_old1 = fa->vtcm_m[r + 1];
            m_new1 = (bmax1 > m_old1) ? bmax1 : m_old1;
            if (m_old1 > -1e29f && m_new1 > m_old1) {
                const float rs1 = expf(m_old1 - m_new1);
                const HVX_Vector rv1 = hvx_vec_splat_f32(rs1);
                HVX_Vector * acc1 = (HVX_Vector *) (fa->vtcm_acc + (size_t) (r + 1) * LFM3_FA_D);
                acc1[0] = Q6_Vsf_equals_Vqf32(Q6_Vqf32_vmpy_VsfVsf(acc1[0], rv1));
                acc1[1] = Q6_Vsf_equals_Vqf32(Q6_Vqf32_vmpy_VsfVsf(acc1[1], rv1));
                acc1[2] = Q6_Vsf_equals_Vqf32(Q6_Vqf32_vmpy_VsfVsf(acc1[2], rv1));
                acc1[3] = Q6_Vsf_equals_Vqf32(Q6_Vqf32_vmpy_VsfVsf(acc1[3], rv1));
                fa->vtcm_l[r + 1] *= rs1;
            }
            fa->vtcm_m[r + 1] = m_new1;
            skip1 = (bmax1 < -1e29f || bmax1 < m_new1 - 14.0f);
        }

        // Pass 2: Compute P = exp(S - m_new), accumulate l_sum, pack P in-place into sp_row!
        const HVX_Vector vm0 = hvx_vec_splat_f32(m_new0);
        const HVX_Vector vm1 = hvx_vec_splat_f32(m_new1);
        HVX_Vector lacc0 = Q6_V_vzero();
        HVX_Vector lacc1 = Q6_V_vzero();

        for (uint32_t ct = 0; ct < n_ct; ct += 2) {
            const uint32_t k_off = ct * 32u;
            const bool active0 = (fa->kp0 + k_off < fa->rt_max_ke[r0]);
            const bool active1 = (ct + 1 < n_ct && fa->kp0 + k_off + 32u < fa->rt_max_ke[r0]);
            HVX_Vector * pv_out0 = ((HVX_Vector *) (sp_row + (size_t) ct * HMX_FP16_TILE_N_ELMS)) + r1 / 2;

            if (!active0 || (skip0 && skip1)) {
                *pv_out0 = Q6_V_vzero();
                if (ct + 1 < n_ct) *(pv_out0 + 16) = Q6_V_vzero();
                continue;
            }

            const HVX_Vector v_s0 = *pv_out0;
            const HVX_Vector v_s1 = active1 ? *(pv_out0 + 16) : Q6_V_vzero();
            HVX_VectorPair vp = Q6_W_vdeal_VVR(v_s1, v_s0, -2);

            HVX_Vector p0_hf = Q6_V_vzero();
            if (!skip0) {
                HVX_VectorPair p_r0 = hvx_vec_f16_to_f32(Q6_V_lo_W(vp));
                HVX_Vector sa = lfm3_hmx_fa_mask_32(Q6_V_lo_W(p_r0), fa->kp0, k_off, fa->b_cnt, ks0, ke0);
                HVX_Vector sb = active1 ? lfm3_hmx_fa_mask_32(Q6_V_hi_W(p_r0), fa->kp0, k_off + 32u, fa->b_cnt, ks0, ke0) : v_neg_inf;
                HVX_Vector pv0a = hvx_vec_exp_f32(Q6_Vsf_equals_Vqf32(Q6_Vqf32_vsub_VsfVsf(sa, vm0)));
                HVX_Vector pv0b = active1 ? hvx_vec_exp_f32(Q6_Vsf_equals_Vqf32(Q6_Vqf32_vsub_VsfVsf(sb, vm0))) : Q6_V_vzero();
                lacc0 = Q6_Vsf_equals_Vqf32(Q6_Vqf32_vadd_Vqf32Vsf(Q6_Vqf32_vadd_VsfVsf(pv0a, pv0b), lacc0));
                p0_hf = hvx_vec_f32_to_f16(pv0a, pv0b);
            }

            HVX_Vector p1_hf = Q6_V_vzero();
            if (!skip1) {
                HVX_VectorPair p_r1 = hvx_vec_f16_to_f32(Q6_V_hi_W(vp));
                HVX_Vector sa = lfm3_hmx_fa_mask_32(Q6_V_lo_W(p_r1), fa->kp0, k_off, fa->b_cnt, ks1, ke1);
                HVX_Vector sb = active1 ? lfm3_hmx_fa_mask_32(Q6_V_hi_W(p_r1), fa->kp0, k_off + 32u, fa->b_cnt, ks1, ke1) : v_neg_inf;
                HVX_Vector pv1a = hvx_vec_exp_f32(Q6_Vsf_equals_Vqf32(Q6_Vqf32_vsub_VsfVsf(sa, vm1)));
                HVX_Vector pv1b = active1 ? hvx_vec_exp_f32(Q6_Vsf_equals_Vqf32(Q6_Vqf32_vsub_VsfVsf(sb, vm1))) : Q6_V_vzero();
                lacc1 = Q6_Vsf_equals_Vqf32(Q6_Vqf32_vadd_Vqf32Vsf(Q6_Vqf32_vadd_VsfVsf(pv1a, pv1b), lacc1));
                p1_hf = hvx_vec_f32_to_f16(pv1a, pv1b);
            }

            HVX_VectorPair vp_p = Q6_W_vshuff_VVR(p1_hf, p0_hf, -2);
            *pv_out0 = Q6_V_lo_W(vp_p);
            if (ct + 1 < n_ct) {
                *(pv_out0 + 16) = Q6_V_hi_W(vp_p);
            }
        }

        if (!skip0) fa->vtcm_l[r]     += hvx_vec_get_f32(hvx_vec_reduce_sum_f32(lacc0));
        if (!skip1) fa->vtcm_l[r + 1] += hvx_vec_get_f32(hvx_vec_reduce_sum_f32(lacc1));
    }
}

// Step 2d: HMX dO = P @ V (runs on ctx->hmx_queue!)
static void lfm3_hmx_fa_pv_worker(const htp_thread_t * th, void * data) {
    (void) th;
    struct lfm3_hmx_fa_ctx * fa = (struct lfm3_hmx_fa_ctx *) data;
    const size_t v_stride = (size_t) fa->n_col_tiles * HMX_FP16_TILE_N_ELMS;

    asm volatile(HMX_CLRACC_F16());
    asm volatile(HMX_SET_BIAS("%0") :: "r"((unsigned int) (uintptr_t) fa->vtcm_scales_id));

    for (uint32_t rt = 0; rt < fa->n_row_tiles; ++rt) {
        if (fa->kp0 >= fa->rt_max_ke[rt]) continue;
        const __fp16 * p_row  = fa->vtcm_sp_tiles + (size_t) rt * fa->bc_tiles * HMX_FP16_TILE_N_ELMS;
        __fp16 *       do_row = fa->vtcm_do_tiles + (size_t) rt * LFM3_FA_D_TILES * HMX_FP16_TILE_N_ELMS;
        for (uint32_t dv = 0; dv < LFM3_FA_D_TILES; ++dv) {
            const __fp16 * v_col = fa->vtcm_v_tiles + (size_t) dv * v_stride;
            hmx_fa_qk_dot_tile(p_row, v_col, do_row + (size_t) dv * HMX_FP16_TILE_N_ELMS, fa->n_col_tiles);
        }
    }
}

// Step 2e: Parallel HVX add FP16 dO tiles into FP32 running O (`vtcm_acc`)
static void lfm3_hmx_fa_accum_o_worker(const htp_thread_t * th, unsigned int n, unsigned int i, void * data) {
    (void) th;
    struct lfm3_hmx_fa_ctx * fa = (struct lfm3_hmx_fa_ctx *) data;

    for (uint32_t r = i * 2; r < fa->n_rows_g; r += n * 2) {
        const uint32_t r0 = r / HMX_FP16_TILE_N_ROWS;
        const uint32_t r1 = r % HMX_FP16_TILE_N_ROWS;
        if (fa->kp0 >= fa->rt_max_ke[r0]) continue;

        const __fp16 * do_row = fa->vtcm_do_tiles + (size_t) r0 * LFM3_FA_D_TILES * HMX_FP16_TILE_N_ELMS;
        const HVX_Vector * d0 = ((const HVX_Vector *) (do_row + 0 * HMX_FP16_TILE_N_ELMS)) + r1 / 2;
        const HVX_Vector * d2 = ((const HVX_Vector *) (do_row + 2 * HMX_FP16_TILE_N_ELMS)) + r1 / 2;

        HVX_VectorPair vp01 = Q6_W_vdeal_VVR(*(d0 + 16), *d0, -2);
        HVX_VectorPair vp23 = Q6_W_vdeal_VVR(*(d2 + 16), *d2, -2);

        HVX_VectorPair f0a = hvx_vec_f16_to_f32(Q6_V_lo_W(vp01));
        HVX_VectorPair f0b = hvx_vec_f16_to_f32(Q6_V_lo_W(vp23));
        HVX_Vector * acc0 = (HVX_Vector *) (fa->vtcm_acc + (size_t) r * LFM3_FA_D);
        acc0[0] = Q6_Vsf_equals_Vqf32(Q6_Vqf32_vadd_VsfVsf(acc0[0], Q6_V_lo_W(f0a)));
        acc0[1] = Q6_Vsf_equals_Vqf32(Q6_Vqf32_vadd_VsfVsf(acc0[1], Q6_V_hi_W(f0a)));
        acc0[2] = Q6_Vsf_equals_Vqf32(Q6_Vqf32_vadd_VsfVsf(acc0[2], Q6_V_lo_W(f0b)));
        acc0[3] = Q6_Vsf_equals_Vqf32(Q6_Vqf32_vadd_VsfVsf(acc0[3], Q6_V_hi_W(f0b)));

        if (r + 1 < fa->n_rows_g) {
            HVX_VectorPair f1a = hvx_vec_f16_to_f32(Q6_V_hi_W(vp01));
            HVX_VectorPair f1b = hvx_vec_f16_to_f32(Q6_V_hi_W(vp23));
            HVX_Vector * acc1 = (HVX_Vector *) (fa->vtcm_acc + (size_t) (r + 1) * LFM3_FA_D);
            acc1[0] = Q6_Vsf_equals_Vqf32(Q6_Vqf32_vadd_VsfVsf(acc1[0], Q6_V_lo_W(f1a)));
            acc1[1] = Q6_Vsf_equals_Vqf32(Q6_Vqf32_vadd_VsfVsf(acc1[1], Q6_V_hi_W(f1a)));
            acc1[2] = Q6_Vsf_equals_Vqf32(Q6_Vqf32_vadd_VsfVsf(acc1[2], Q6_V_lo_W(f1b)));
            acc1[3] = Q6_Vsf_equals_Vqf32(Q6_Vqf32_vadd_VsfVsf(acc1[3], Q6_V_hi_W(f1b)));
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

// Execute Full HMX FP16 FlashAttention (Q@K^T + P@V on HMX) across all KV heads.
static inline bool lfm3_hmx_fa_execute(struct htp_context * ctx, struct lfm3_hmx_fa_ctx * fa) {
    if (!ctx->hmx_queue || !ctx->vtcm_base) return false;
    fa->gqa         = fa->n_head / fa->n_head_kv;
    fa->n_rows_g    = fa->m * fa->gqa;
    fa->n_row_tiles = (fa->n_rows_g + HMX_FP16_TILE_N_ROWS - 1) / HMX_FP16_TILE_N_ROWS;
    fa->q_scale     = 1.0f / sqrtf((float) LFM3_FA_D);

    // Choose largest BC that fits cleanly in VTCM (1024 for decode M<=32 -> 4x fewer barriers;
    // 512 for prefill M<=256 -> 2x fewer barriers!)
    fa->bc       = (fa->m <= 32u) ? 1024u : 512u;
    fa->bc_tiles = fa->bc / HMX_FP16_TILE_N_COLS;

    uint8_t * vp = ctx->vtcm_base;
    size_t sz_q  = hex_round_up((size_t) fa->n_row_tiles * LFM3_FA_D_TILES * HMX_FP16_TILE_SIZE, 2048);
    size_t sz_kr = hex_round_up((size_t) fa->bc * LFM3_FA_D * sizeof(__fp16), 2048);
    size_t sz_kt = hex_round_up((size_t) fa->bc_tiles * LFM3_FA_D_TILES * HMX_FP16_TILE_SIZE, 2048);
    size_t sz_vr = hex_round_up((size_t) fa->bc * LFM3_FA_D * sizeof(__fp16), 2048);
    size_t sz_vt = hex_round_up((size_t) LFM3_FA_D_TILES * fa->bc_tiles * HMX_FP16_TILE_SIZE, 2048);
    size_t sz_sp = hex_round_up((size_t) fa->n_row_tiles * fa->bc_tiles * HMX_FP16_TILE_SIZE, 2048);
    size_t sz_do = hex_round_up((size_t) fa->n_row_tiles * LFM3_FA_D_TILES * HMX_FP16_TILE_SIZE, 2048);
    size_t sz_ac = hex_round_up((size_t) fa->n_rows_g * LFM3_FA_D * sizeof(float), 2048);
    size_t sz_ml = hex_round_up((size_t) fa->n_rows_g * sizeof(float), 256);
    size_t sz_sc = 256;
    if (sz_q + sz_kr + sz_kt + sz_vr + sz_vt + sz_sp + sz_do + sz_ac + 2 * sz_ml + 2 * sz_sc > ctx->vtcm_size) {
        return false;
    }

    fa->vtcm_q_tiles   = (__fp16 *) vp; vp += sz_q;
    fa->vtcm_k_raw     = (__fp16 *) vp; vp += sz_kr;
    fa->vtcm_k_tiles   = (__fp16 *) vp; vp += sz_kt;
    fa->vtcm_v_raw     = (__fp16 *) vp; vp += sz_vr;
    fa->vtcm_v_tiles   = (__fp16 *) vp; vp += sz_vt;
    fa->vtcm_sp_tiles  = (__fp16 *) vp; vp += sz_sp;
    fa->vtcm_do_tiles  = (__fp16 *) vp; vp += sz_do;
    fa->vtcm_acc       = (float *)  vp; vp += sz_ac;
    fa->vtcm_m         = (float *)  vp; vp += sz_ml;
    fa->vtcm_l         = (float *)  vp; vp += sz_ml;
    fa->vtcm_scales_qk = vp;            vp += sz_sc;
    fa->vtcm_scales_id = vp;

    union { __fp16 f; uint16_t u; } sc_qk = { .f = (__fp16) fa->q_scale };
    hmx_init_column_scales(fa->vtcm_scales_qk, Q6_V_vsplat_R((uint32_t) sc_qk.u)); // {scale=q_scale, bias=0}
    hmx_init_column_scales(fa->vtcm_scales_id, Q6_V_vsplat_R(0x3c00u));            // {scale=1.0,     bias=0}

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
            for (uint32_t kp0 = global_ks; kp0 < global_ke; kp0 += fa->bc) {
                fa->kp0         = kp0;
                fa->b_cnt       = (global_ke - kp0 < fa->bc) ? (global_ke - kp0) : fa->bc;
                fa->n_col_tiles = (fa->b_cnt + HMX_FP16_TILE_N_COLS - 1) / HMX_FP16_TILE_N_COLS;

                work_queue_run(ctx->hvx_queue, lfm3_hmx_fa_kv_prep_worker, fa, (int) ctx->n_hvx);
                hmx_queue_push(ctx->hmx_queue, hmx_queue_make_desc(lfm3_hmx_fa_qk_worker, fa));
                hmx_queue_flush(ctx->hmx_queue);

                work_queue_run(ctx->hvx_queue, lfm3_hmx_fa_softmax_pack_p_worker, fa, (int) ctx->n_hvx);
                hmx_queue_push(ctx->hmx_queue, hmx_queue_make_desc(lfm3_hmx_fa_pv_worker, fa));
                hmx_queue_flush(ctx->hmx_queue);

                work_queue_run(ctx->hvx_queue, lfm3_hmx_fa_accum_o_worker, fa, (int) ctx->n_hvx);
            }
        }

        work_queue_run(ctx->hvx_queue, lfm3_hmx_fa_finalize_worker, fa, (int) ctx->n_hvx);
    }
    return true;
}

#endif // LFM3_HMX_FA_H
