#include "lfm3_forward.h"

#include <math.h>
#include <stdlib.h>
#include <string.h>
#include <HAP_farf.h>
#include <qurt_memory.h>

#include "htp-ops.h"
#include "work-queue.h"
#include "hex-utils.h"
#include "hvx-base.h"
#include "hvx-reduce.h"
#include "hvx-inverse.h"
#include "hvx-sqrt.h"
#include "hvx-exp.h"

#define LFM3_QK_K 256
struct __attribute__((packed)) lfm3_block_q6_K {
    uint8_t  ql[128];
    uint8_t  qh[64];
    int8_t   scales[16];
    uint16_t d;
};

void lfm3_dcache_flush(void * ptr, size_t bytes) {
    if (bytes == 0) return;
    uintptr_t a = (uintptr_t) ptr & ~(uintptr_t) 63;
    size_t sz = hex_round_up(((uintptr_t) ptr - a) + bytes, 64);
    qurt_mem_cache_clean((qurt_addr_t) a, sz, QURT_MEM_CACHE_FLUSH, QURT_MEM_DCACHE);
}

void lfm3_dcache_inv(void * ptr, size_t bytes) {
    if (bytes == 0) return;
    uintptr_t a = (uintptr_t) ptr & ~(uintptr_t) 63;
    size_t sz = hex_round_up(((uintptr_t) ptr - a) + bytes, 64);
    qurt_mem_cache_clean((qurt_addr_t) a, sz, QURT_MEM_CACHE_INVALIDATE, QURT_MEM_DCACHE);
}

static inline void dcache_flush(void * ptr, size_t bytes) { lfm3_dcache_flush(ptr, bytes); }
static inline void dcache_inv(void * ptr, size_t bytes)   { lfm3_dcache_inv(ptr, bytes); }

int lfm3_rt_load(struct lfm3_runtime * rt, const struct lfm3_model_desc * desc) {
    if (rt->conv_w_t) {
        free(rt->conv_w_t);
        rt->conv_w_t = NULL;
    }
    memset(rt, 0, sizeof(*rt));
    rt->desc = *desc;

    const float * rope_freqs = (const float *) (uintptr_t) desc->va_rope_freqs;
    const uint32_t half = desc->head_dim / 2;
    for (uint32_t i = 0; i < half && i < 64; ++i) {
        float freq_full = powf(desc->rope_freq_base,     -2.0f * (float) i / (float) desc->head_dim);
        float freq_swa  = powf(desc->rope_freq_base_swa, -2.0f * (float) i / (float) desc->head_dim);
        float factor    = rope_freqs ? rope_freqs[i] : 1.0f;
        rt->inv_freq_full[i] = freq_full / factor;
        rt->inv_freq_swa[i]  = freq_swa;
    }

    // Transpose shortconv.conv.weight from [H][l_cache] -> [l_cache][H] for 32-wide HVX
    if (desc->n_conv_layers > 0 && desc->l_cache > 0) {
        size_t bytes = (size_t) desc->n_conv_layers * desc->l_cache * desc->n_embd * sizeof(float);
        rt->conv_w_t = (float *) memalign(128, bytes);
        if (rt->conv_w_t) {
            for (uint32_t il = 0; il < desc->n_layer; ++il) {
                const struct lfm3_layer_desc * L = &desc->layers[il];
                if (L->is_attn) continue;
                const float * src = (const float *) (uintptr_t) L->va_sc_conv;
                float * dst = rt->conv_w_t + (size_t) L->conv_idx * desc->l_cache * desc->n_embd;
                for (uint32_t c = 0; c < desc->n_embd; ++c) {
                    for (uint32_t k = 0; k < desc->l_cache; ++k) {
                        dst[(size_t) k * desc->n_embd + c] = src[(size_t) c * desc->l_cache + k];
                    }
                }
            }
        }
    }

    rt->loaded = true;
    lfm3_rt_reset(rt);
    return 0;
}

void lfm3_rt_reset(struct lfm3_runtime * rt) {
    if (!rt || !rt->loaded) return;
    const struct lfm3_model_desc * d = &rt->desc;
    size_t conv_bytes = (size_t) d->n_conv_layers * d->n_embd * (d->l_cache - 1) * sizeof(float);
    if (d->va_conv_state && conv_bytes > 0) {
        memset((void *) (uintptr_t) d->va_conv_state, 0, conv_bytes);
        dcache_flush((void *) (uintptr_t) d->va_conv_state, conv_bytes);
    }
}

// --- 1. Q6_K Embedding Lookup ---
static void dequant_q6_k_row(const struct lfm3_block_q6_K * blocks, float * dst, uint32_t n_embd) {
    const uint32_t nb = n_embd / LFM3_QK_K;
    for (uint32_t i = 0; i < nb; ++i) {
        const struct lfm3_block_q6_K * b = blocks + i;
        const float d = (float) (*(const __fp16 *) &b->d);
        const uint8_t * ql = b->ql;
        const uint8_t * qh = b->qh;
        const int8_t  * sc = b->scales;
        float * y = dst + i * LFM3_QK_K;

        for (int n = 0; n < LFM3_QK_K; n += 128) {
            for (int l = 0; l < 32; ++l) {
                const int is = l / 16;
                const int8_t q1 = (int8_t) ((ql[l +  0] & 0xF) | (((qh[l] >> 0) & 3) << 4)) - 32;
                const int8_t q2 = (int8_t) ((ql[l + 32] & 0xF) | (((qh[l] >> 2) & 3) << 4)) - 32;
                const int8_t q3 = (int8_t) ((ql[l +  0] >> 4)  | (((qh[l] >> 4) & 3) << 4)) - 32;
                const int8_t q4 = (int8_t) ((ql[l + 32] >> 4)  | (((qh[l] >> 6) & 3) << 4)) - 32;
                y[l +  0] = d * (float) sc[is + 0] * (float) q1;
                y[l + 32] = d * (float) sc[is + 2] * (float) q2;
                y[l + 64] = d * (float) sc[is + 4] * (float) q3;
                y[l + 96] = d * (float) sc[is + 6] * (float) q4;
            }
            y  += 128;
            ql += 64;
            qh += 32;
            sc += 8;
        }
    }
}

void lfm3_dequant_q6_k_row(const void * blocks, float * dst, uint32_t n_embd) {
    dequant_q6_k_row((const struct lfm3_block_q6_K *) blocks, dst, n_embd);
}

// --- 2. RMSNorm (parallel over tokens, or inline for M=1) ---
struct rms_norm_args {
    const float * src;
    const float * weight;
    float *       dst;
    uint32_t      m;
    uint32_t      dim;
    float         eps;
};

static void rms_norm_worker(const htp_thread_t * th, unsigned int n, unsigned int i, void * data) {
    (void) th;
    const struct rms_norm_args * a = (const struct rms_norm_args *) data;
    const uint32_t dim = a->dim;
    const uint32_t nvec = dim / 32;
    const HVX_Vector inv_dim_v = hvx_vec_splat_f32(1.0f / (float) dim);
    const HVX_Vector eps_v     = hvx_vec_splat_f32(a->eps);
    const HVX_Vector * restrict vw = (const HVX_Vector *) a->weight;

    for (uint32_t t = i; t < a->m; t += n) {
        const HVX_Vector * restrict vx = (const HVX_Vector *) (a->src + (size_t) t * dim);
        HVX_Vector * restrict       vy = (HVX_Vector *)       (a->dst + (size_t) t * dim);
        HVX_Vector sum_v = Q6_V_vzero();
        #pragma unroll(4)
        for (uint32_t k = 0; k < nvec; ++k) {
            HVX_Vector x = vx[k];
            sum_v = Q6_Vqf32_vadd_Vqf32Vqf32(sum_v, Q6_Vqf32_vmpy_VsfVsf(x, x));
        }
        sum_v = hvx_vec_reduce_sum_f32(Q6_Vsf_equals_Vqf32(sum_v));
        HVX_Vector mean_eps = Q6_Vqf32_vadd_Vqf32Vsf(Q6_Vqf32_vmpy_VsfVsf(sum_v, inv_dim_v), eps_v);
        HVX_Vector scale_v  = hvx_vec_rsqrt_f32(Q6_Vsf_equals_Vqf32(mean_eps));

        #pragma unroll(4)
        for (uint32_t k = 0; k < nvec; ++k) {
            HVX_Vector s = Q6_Vsf_equals_Vqf32(Q6_Vqf32_vmpy_VsfVsf(vx[k], scale_v));
            vy[k] = Q6_Vsf_equals_Vqf32(Q6_Vqf32_vmpy_VsfVsf(s, vw[k]));
        }
    }
}

void lfm3_run_rms_norm(struct htp_context * ctx, const float * src, const float * w, float * dst, uint32_t m, uint32_t dim, float eps) {
    struct rms_norm_args args = { src, w, dst, m, dim, eps };
    int nt = (int) (m < ctx->n_hvx ? m : ctx->n_hvx);
    work_queue_run(ctx->hvx_queue, rms_norm_worker, &args, nt);
}
static inline void run_rms_norm(struct htp_context * ctx, const float * src, const float * w, float * dst, uint32_t m, uint32_t dim, float eps) {
    lfm3_run_rms_norm(ctx, src, w, dst, m, dim, eps);
}

// --- 3. Post-RMSNorm + Residual Add: h[t] += RMSNorm(op_out[t], post_w) ---
struct post_norm_add_args {
    float *       h;
    const float * op_out;
    const float * post_w;
    uint32_t      m;
    uint32_t      dim;
    float         eps;
};

static void post_norm_add_worker(const htp_thread_t * th, unsigned int n, unsigned int i, void * data) {
    (void) th;
    const struct post_norm_add_args * a = (const struct post_norm_add_args *) data;
    const uint32_t dim = a->dim;
    const uint32_t nvec = dim / 32;
    const HVX_Vector inv_dim_v = hvx_vec_splat_f32(1.0f / (float) dim);
    const HVX_Vector eps_v     = hvx_vec_splat_f32(a->eps);
    const HVX_Vector * restrict vw = (const HVX_Vector *) a->post_w;

    for (uint32_t t = i; t < a->m; t += n) {
        const HVX_Vector * restrict vx = (const HVX_Vector *) (a->op_out + (size_t) t * dim);
        HVX_Vector * restrict       vh = (HVX_Vector *)       (a->h      + (size_t) t * dim);
        if (vw) {
            HVX_Vector sum_v = Q6_V_vzero();
            #pragma unroll(4)
            for (uint32_t k = 0; k < nvec; ++k) {
                HVX_Vector x = vx[k];
                sum_v = Q6_Vqf32_vadd_Vqf32Vqf32(sum_v, Q6_Vqf32_vmpy_VsfVsf(x, x));
            }
            sum_v = hvx_vec_reduce_sum_f32(Q6_Vsf_equals_Vqf32(sum_v));
            HVX_Vector mean_eps = Q6_Vqf32_vadd_Vqf32Vsf(Q6_Vqf32_vmpy_VsfVsf(sum_v, inv_dim_v), eps_v);
            HVX_Vector scale_v  = hvx_vec_rsqrt_f32(Q6_Vsf_equals_Vqf32(mean_eps));

            #pragma unroll(4)
            for (uint32_t k = 0; k < nvec; ++k) {
                HVX_Vector s = Q6_Vsf_equals_Vqf32(Q6_Vqf32_vmpy_VsfVsf(vx[k], scale_v));
                HVX_Vector w = Q6_Vqf32_vmpy_VsfVsf(s, vw[k]);
                vh[k] = Q6_Vsf_equals_Vqf32(Q6_Vqf32_vadd_Vqf32Vsf(w, vh[k]));
            }
        } else {
            for (uint32_t k = 0; k < nvec; ++k) {
                vh[k] = Q6_Vsf_equals_Vqf32(Q6_Vqf32_vadd_VsfVsf(vh[k], vx[k]));
            }
        }
    }
}

void lfm3_run_post_norm_add(struct htp_context * ctx, float * h, const float * op_out, const float * post_w, uint32_t m, uint32_t dim, float eps) {
    struct post_norm_add_args args = { h, op_out, post_w, m, dim, eps };
    int nt = (int) (m < ctx->n_hvx ? m : ctx->n_hvx);
    work_queue_run(ctx->hvx_queue, post_norm_add_worker, &args, nt);
}
static inline void run_post_norm_add(struct htp_context * ctx, float * h, const float * op_out, const float * post_w, uint32_t m, uint32_t dim, float eps) {
    lfm3_run_post_norm_add(ctx, h, op_out, post_w, m, dim, eps);
}

// --- 4. Short-Conv (l_cache = 7, HVX 32-wide parallel across channel vectors) ---
// conv_w_t layout: [l_cache][n_embd], state layout: [l_cache - 1][n_embd]
struct shortconv_args {
    const float * bcx;       // [m, 3 * n_embd]
    const float * conv_w_t;  // [l_cache, n_embd]
    float *       state;     // [l_cache - 1, n_embd]
    float *       out_y;     // [m, n_embd]
    uint32_t      m;
    uint32_t      n_embd;
    uint32_t      l_cache;
};

static void shortconv_worker(const htp_thread_t * th, unsigned int n, unsigned int i, void * data) {
    (void) th;
    const struct shortconv_args * a = (const struct shortconv_args *) data;
    const uint32_t H    = a->n_embd;
    const uint32_t nvec = H >> 5;
    const uint32_t M    = a->m;
    const HVX_Vector * restrict wt = (const HVX_Vector *) a->conv_w_t;
    HVX_Vector * restrict       st = (HVX_Vector *) a->state;

    for (uint32_t v = i; v < nvec; v += n) {
        HVX_Vector s0 = st[0 * nvec + v];
        HVX_Vector s1 = st[1 * nvec + v];
        HVX_Vector s2 = st[2 * nvec + v];
        HVX_Vector s3 = st[3 * nvec + v];
        HVX_Vector s4 = st[4 * nvec + v];
        HVX_Vector s5 = st[5 * nvec + v];

        const HVX_Vector w0 = wt[0 * nvec + v];
        const HVX_Vector w1 = wt[1 * nvec + v];
        const HVX_Vector w2 = wt[2 * nvec + v];
        const HVX_Vector w3 = wt[3 * nvec + v];
        const HVX_Vector w4 = wt[4 * nvec + v];
        const HVX_Vector w5 = wt[5 * nvec + v];
        const HVX_Vector w6 = wt[6 * nvec + v];

        for (uint32_t t = 0; t < M; ++t) {
            const HVX_Vector * row = (const HVX_Vector *) (a->bcx + (size_t) t * (3 * H));
            const HVX_Vector vb = row[0 * nvec + v];
            const HVX_Vector vc = row[1 * nvec + v];
            const HVX_Vector vx = row[2 * nvec + v];
            const HVX_Vector bx = Q6_Vsf_equals_Vqf32(Q6_Vqf32_vmpy_VsfVsf(vb, vx));

            HVX_Vector acc = Q6_Vqf32_vmpy_VsfVsf(w0, s0);
            acc = Q6_Vqf32_vadd_Vqf32Vqf32(acc, Q6_Vqf32_vmpy_VsfVsf(w1, s1));
            acc = Q6_Vqf32_vadd_Vqf32Vqf32(acc, Q6_Vqf32_vmpy_VsfVsf(w2, s2));
            acc = Q6_Vqf32_vadd_Vqf32Vqf32(acc, Q6_Vqf32_vmpy_VsfVsf(w3, s3));
            acc = Q6_Vqf32_vadd_Vqf32Vqf32(acc, Q6_Vqf32_vmpy_VsfVsf(w4, s4));
            acc = Q6_Vqf32_vadd_Vqf32Vqf32(acc, Q6_Vqf32_vmpy_VsfVsf(w5, s5));
            acc = Q6_Vqf32_vadd_Vqf32Vqf32(acc, Q6_Vqf32_vmpy_VsfVsf(w6, bx));

            HVX_Vector * out = (HVX_Vector *) (a->out_y + (size_t) t * H);
            out[v] = Q6_Vsf_equals_Vqf32(Q6_Vqf32_vmpy_VsfVsf(vc, Q6_Vsf_equals_Vqf32(acc)));

            s0 = s1; s1 = s2; s2 = s3; s3 = s4; s4 = s5; s5 = bx;
        }
        st[0 * nvec + v] = s0;
        st[1 * nvec + v] = s1;
        st[2 * nvec + v] = s2;
        st[3 * nvec + v] = s3;
        st[4 * nvec + v] = s4;
        st[5 * nvec + v] = s5;
    }
}

// --- 5. GQA Attention (QK-norm + NeoX RoPE + FP16 KV append + SWA/Full SDPA + Sigmoid Gate) ---
struct attn_args {
    float *       qkv;        // [m, n_embd + 2*n_kv_embd] (modified in-place for Q/K norm+rope)
    const float * h_norm;     // [m, n_embd] (for attn_gate)
    const float * q_norm_w;   // [head_dim]
    const float * k_norm_w;   // [head_dim]
    const float * attn_gate;  // [n_head, n_embd]
    const float * inv_freq;   // [head_dim / 2]
    __fp16 *      k_cache;    // [max_seq_len, n_kv_embd]
    __fp16 *      v_cache;    // [max_seq_len, n_kv_embd]
    float *       attn_out;   // [m, n_embd]
    uint32_t      m;
    uint32_t      start_pos;
    uint32_t      n_embd;
    uint32_t      n_head;
    uint32_t      n_head_kv;
    uint32_t      head_dim;
    uint32_t      n_swa;
    uint32_t      is_swa;
    float         rms_eps;
};

static void attn_prep_kv_and_q(const struct attn_args * a) {
    const uint32_t D = a->head_dim;
    const uint32_t half = D / 2;
    const uint32_t qkv_stride = a->n_embd + 2 * a->n_head_kv * D;
    const uint32_t kv_dim = a->n_head_kv * D;
    const float inv_d = 1.0f / (float) D;

    for (uint32_t t = 0; t < a->m; ++t) {
        const uint32_t pos = a->start_pos + t;
        float * q_base = a->qkv + (size_t) t * qkv_stride;
        float * k_base = q_base + a->n_embd;
        float * v_base = k_base + kv_dim;

        // Precompute cos/sin for this token position
        float cos_t[64], sin_t[64];
        for (uint32_t i = 0; i < half; ++i) {
            float theta = (float) pos * a->inv_freq[i];
            cos_t[i] = cosf(theta);
            sin_t[i] = sinf(theta);
        }

        // Q: per-head RMSNorm + NeoX RoPE
        for (uint32_t h = 0; h < a->n_head; ++h) {
            float * q = q_base + h * D;
            float ss = 0.0f;
            for (uint32_t d = 0; d < D; ++d) ss += q[d] * q[d];
            float sc = 1.0f / sqrtf(ss * inv_d + a->rms_eps);
            for (uint32_t d = 0; d < D; ++d) q[d] = q[d] * sc * a->q_norm_w[d];
            for (uint32_t i = 0; i < half; ++i) {
                float x0 = q[i], x1 = q[i + half];
                q[i]        = x0 * cos_t[i] - x1 * sin_t[i];
                q[i + half] = x0 * sin_t[i] + x1 * cos_t[i];
            }
        }

        // K: per-head RMSNorm + NeoX RoPE + store FP16 K & V into KV cache
        __fp16 * kc_dst = a->k_cache + (size_t) pos * kv_dim;
        __fp16 * vc_dst = a->v_cache + (size_t) pos * kv_dim;
        for (uint32_t h = 0; h < a->n_head_kv; ++h) {
            float * k = k_base + h * D;
            const float * v = v_base + h * D;
            float ss = 0.0f;
            for (uint32_t d = 0; d < D; ++d) ss += k[d] * k[d];
            float sc = 1.0f / sqrtf(ss * inv_d + a->rms_eps);
            for (uint32_t d = 0; d < D; ++d) k[d] = k[d] * sc * a->k_norm_w[d];
            for (uint32_t i = 0; i < half; ++i) {
                float x0 = k[i], x1 = k[i + half];
                k[i]        = x0 * cos_t[i] - x1 * sin_t[i];
                k[i + half] = x0 * sin_t[i] + x1 * cos_t[i];
            }
            __fp16 * kc_h = kc_dst + h * D;
            __fp16 * vc_h = vc_dst + h * D;
            for (uint32_t d = 0; d < D; ++d) {
                kc_h[d] = (__fp16) k[d];
                vc_h[d] = (__fp16) v[d];
            }
        }
    }
}

static inline float hvx_fwd_dot_f32(const float * restrict a, const float * restrict b, uint32_t dim) {
    const HVX_Vector * va = (const HVX_Vector *) a;
    const HVX_Vector * vb = (const HVX_Vector *) b;
    const uint32_t nvec = dim >> 5;
    HVX_Vector s0 = Q6_V_vzero(), s1 = Q6_V_vzero();
    for (uint32_t k = 0; k < nvec; k += 2) {
        s0 = Q6_Vqf32_vadd_Vqf32Vqf32(s0, Q6_Vqf32_vmpy_VsfVsf(va[k],     vb[k]));
        s1 = Q6_Vqf32_vadd_Vqf32Vqf32(s1, Q6_Vqf32_vmpy_VsfVsf(va[k + 1], vb[k + 1]));
    }
    return hvx_vec_get_f32(hvx_vec_reduce_sum_f32(Q6_Vsf_equals_Vqf32(Q6_Vqf32_vadd_Vqf32Vqf32(s0, s1))));
}

static inline void hvx_fwd_dot4_q4_f16_128(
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

static inline float hvx_fwd_dot_q4_k16_128(const HVX_Vector q[4], const __fp16 * restrict k16) {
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

static inline void hvx_fwd_acc_f16_128(HVX_Vector acc[4], const __fp16 * restrict v16, HVX_Vector pv) {
    const HVX_Vector * vv = (const HVX_Vector *) v16;
    HVX_VectorPair p0 = hvx_vec_f16_to_f32(vv[0]);
    HVX_VectorPair p1 = hvx_vec_f16_to_f32(vv[1]);
    acc[0] = Q6_Vsf_equals_Vqf32(Q6_Vqf32_vadd_Vqf32Vsf(Q6_Vqf32_vmpy_VsfVsf(pv, Q6_V_lo_W(p0)), acc[0]));
    acc[1] = Q6_Vsf_equals_Vqf32(Q6_Vqf32_vadd_Vqf32Vsf(Q6_Vqf32_vmpy_VsfVsf(pv, Q6_V_hi_W(p0)), acc[1]));
    acc[2] = Q6_Vsf_equals_Vqf32(Q6_Vqf32_vadd_Vqf32Vsf(Q6_Vqf32_vmpy_VsfVsf(pv, Q6_V_lo_W(p1)), acc[2]));
    acc[3] = Q6_Vsf_equals_Vqf32(Q6_Vqf32_vadd_Vqf32Vsf(Q6_Vqf32_vmpy_VsfVsf(pv, Q6_V_hi_W(p1)), acc[3]));
}

static void attn_sdpa_worker(const htp_thread_t * th, unsigned int n, unsigned int i, void * data) {
    (void) th;
    const struct attn_args * a = (const struct attn_args *) data;
    const uint32_t D = a->head_dim;
    const uint32_t qkv_stride = a->n_embd + 2 * a->n_head_kv * D;
    const uint32_t kv_dim = a->n_head_kv * D;
    const uint32_t gqa_ratio = a->n_head / a->n_head_kv;
    const float q_scale = 1.0f / sqrtf((float) D);

    for (uint32_t hq = i; hq < a->n_head; hq += n) {
        const uint32_t hkv = hq / gqa_ratio;
        const float * gate_w = a->attn_gate + (size_t) hq * a->n_embd;

        for (uint32_t t = 0; t < a->m; ++t) {
            const uint32_t pos = a->start_pos + t;
            const uint32_t k_start = (a->is_swa && pos >= a->n_swa) ? (pos - a->n_swa + 1) : 0;
            const uint32_t k_end   = pos + 1;

            const HVX_Vector * qv_ptr = (const HVX_Vector *) (a->qkv + (size_t) t * qkv_stride + hq * D);
            HVX_Vector qv[4]  = { qv_ptr[0], qv_ptr[1], qv_ptr[2], qv_ptr[3] };
            HVX_Vector acc[4] = { Q6_V_vzero(), Q6_V_vzero(), Q6_V_vzero(), Q6_V_vzero() };
            float m_max = -1e30f;
            float l_sum = 0.0f;

            float scores[32] __attribute__((aligned(128)));
            float probs[32]  __attribute__((aligned(128)));
            for (uint32_t kp0 = k_start; kp0 < k_end; kp0 += 32) {
                const uint32_t cnt = (k_end - kp0 < 32) ? (k_end - kp0) : 32;
                const __fp16 * kc_head = a->k_cache + hkv * D;
                uint32_t j = 0;
                for (; j + 3 < cnt; j += 4) {
                    hvx_fwd_dot4_q4_f16_128(qv,
                            kc_head + (size_t) (kp0 + j + 0) * kv_dim,
                            kc_head + (size_t) (kp0 + j + 1) * kv_dim,
                            kc_head + (size_t) (kp0 + j + 2) * kv_dim,
                            kc_head + (size_t) (kp0 + j + 3) * kv_dim,
                            q_scale, &scores[j]);
                }
                for (; j < cnt; ++j) {
                    scores[j] = hvx_fwd_dot_q4_k16_128(qv, kc_head + (size_t) (kp0 + j) * kv_dim) * q_scale;
                }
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
                for (uint32_t j = 0; j < cnt; ++j) {
                    const float p = probs[j];
                    l_sum += p;
                    const __fp16 * vc = a->v_cache + (size_t) (kp0 + j) * kv_dim + hkv * D;
                    hvx_fwd_acc_f16_128(acc, vc, hvx_vec_splat_f32(p));
                }
            }

            const float * hn = a->h_norm + (size_t) t * a->n_embd;
            const float g_dot = hvx_fwd_dot_f32(gate_w, hn, a->n_embd);
            const float gate = 1.0f / (1.0f + expf(-g_dot));
            const HVX_Vector inv_lg = hvx_vec_splat_f32(gate / l_sum);

            HVX_Vector * dst = (HVX_Vector *) (a->attn_out + (size_t) t * a->n_embd + hq * D);
            dst[0] = Q6_Vsf_equals_Vqf32(Q6_Vqf32_vmpy_VsfVsf(acc[0], inv_lg));
            dst[1] = Q6_Vsf_equals_Vqf32(Q6_Vqf32_vmpy_VsfVsf(acc[1], inv_lg));
            dst[2] = Q6_Vsf_equals_Vqf32(Q6_Vqf32_vmpy_VsfVsf(acc[2], inv_lg));
            dst[3] = Q6_Vsf_equals_Vqf32(Q6_Vqf32_vmpy_VsfVsf(acc[3], inv_lg));
        }
    }
}

// --- 6. Argmax over logits (parallel across vocab) ---
struct argmax_args {
    const float * logits;
    uint32_t      n_vocab;
    int32_t       best_idx[8];
    float         best_val[8];
};

static void argmax_worker(const htp_thread_t * th, unsigned int n, unsigned int i, void * data) {
    (void) th;
    struct argmax_args * a = (struct argmax_args *) data;
    const uint32_t chunk = ((a->n_vocab + n - 1) / n + 127u) & ~127u;
    const uint32_t v0 = i * chunk;
    const uint32_t v1 = (v0 + chunk < a->n_vocab) ? (v0 + chunk) : a->n_vocab;
    int32_t bi = (int32_t) v0;
    float   bv = -1e30f;
    uint32_t v = v0;
    const uint32_t v_vec_end = v1 & ~127u;
    for (; v < v_vec_end; v += 128) {
        const HVX_Vector * vp = (const HVX_Vector *) (a->logits + v);
        HVX_Vector vm = Q6_Vsf_vmax_VsfVsf(
                Q6_Vsf_vmax_VsfVsf(vp[0], vp[1]),
                Q6_Vsf_vmax_VsfVsf(vp[2], vp[3]));
        if (hvx_vec_get_f32(hvx_vec_reduce_max_f32(vm)) <= bv) continue;
        for (uint32_t u = 0; u < 128; ++u) {
            if (a->logits[v + u] > bv) { bv = a->logits[v + u]; bi = (int32_t) (v + u); }
        }
    }
    for (; v < v1; ++v) {
        if (a->logits[v] > bv) { bv = a->logits[v]; bi = (int32_t) v; }
    }
    a->best_idx[i] = bi;
    a->best_val[i] = bv;
}

int32_t lfm3_run_argmax(struct htp_context * ctx, const float * logits, uint32_t n_vocab, float * out_max_val) {
    struct argmax_args am;
    am.logits  = logits;
    am.n_vocab = n_vocab;
    int nt = (int) (ctx->n_hvx < 8 ? ctx->n_hvx : 8);
    work_queue_run(ctx->hvx_queue, argmax_worker, &am, nt);

    int32_t best_i = am.best_idx[0];
    float   best_v = am.best_val[0];
    for (int k = 1; k < nt; ++k) {
        if (am.best_val[k] > best_v) {
            best_v = am.best_val[k];
            best_i = am.best_idx[k];
        }
    }
    if (out_max_val) *out_max_val = best_v;
    return best_i;
}

// --- Main 24-Layer LFM3 Forward Pass ---
int lfm3_rt_forward(
        struct htp_context * ctx,
        struct lfm3_runtime * rt,
        const int32_t * tokens,
        int32_t n_tokens,
        int32_t start_pos,
        uint32_t flags,
        int32_t * out_token,
        float * out_max_logit) {
    if (!rt || !rt->loaded || n_tokens <= 0 || n_tokens > LFM3_MAX_BATCH) {
        return -1;
    }

    const struct lfm3_model_desc * d = &rt->desc;
    const uint32_t M    = (uint32_t) n_tokens;
    const uint32_t H    = d->n_embd;
    const uint32_t FFN  = d->n_ff;
    const uint32_t KV_D = d->n_head_kv * d->head_dim;
    const uint32_t QKV_D = H + 2 * KV_D;
    const bool use_w8a8 = (flags & LFM3_FWD_FLAG_USE_F16_HMX) == 0;

    // Partition scratch buffer with FIXED offsets (sized for LFM3_MAX_BATCH)
    // so CPU-written buffers (h, h_norm, tmp) NEVER overlap DMA-written buffers (op_out, bcx, ffn, logits)!
    uint64_t sc = d->va_scratch;
    const size_t sz_h      = hex_round_up((size_t) LFM3_MAX_BATCH * H * sizeof(float), 4096);
    const size_t sz_bcx    = hex_round_up((size_t) LFM3_MAX_BATCH * 3 * H * sizeof(float), 4096);
    const size_t sz_ffn    = hex_round_up((size_t) LFM3_MAX_BATCH * FFN * sizeof(float), 4096);
    const size_t sz_logits = hex_round_up((size_t) d->n_vocab * sizeof(float), 4096);

    uint64_t va_h      = sc; sc += sz_h;
    uint64_t va_h_norm = sc; sc += sz_h;
    uint64_t va_op_out = sc; sc += sz_h;
    uint64_t va_tmp    = sc; sc += sz_h;
    uint64_t va_bcx    = sc; sc += sz_bcx;
    uint64_t va_ffn    = sc; sc += sz_ffn;
    uint64_t va_logits = sc; sc += sz_logits;

    float * h_ptr      = (float *) (uintptr_t) va_h;
    float * h_norm_ptr = (float *) (uintptr_t) va_h_norm;
    float * op_out_ptr = (float *) (uintptr_t) va_op_out;
    float * tmp_ptr    = (float *) (uintptr_t) va_tmp;
    float * bcx_ptr    = (float *) (uintptr_t) va_bcx;
    float * logits_ptr = (float *) (uintptr_t) va_logits;

    // 1. Token embedding lookup (raw Q6_K rows -> F32 h)
    const size_t row_blocks = H / LFM3_QK_K;
    const struct lfm3_block_q6_K * embd_base = (const struct lfm3_block_q6_K *) (uintptr_t) d->va_tok_embd_raw;
    for (uint32_t t = 0; t < M; ++t) {
        int32_t tok = tokens[t];
        if (tok < 0 || (uint32_t) tok >= d->n_vocab) tok = 0;
        dequant_q6_k_row(embd_base + (size_t) tok * row_blocks, h_ptr + (size_t) t * H, H);
    }

    // 2. 24 Transformer / Short-Conv layers
    const size_t kv_layer_elems = (size_t) 2 * d->max_seq_len * KV_D;
    const size_t conv_layer_elems = (size_t) H * (d->l_cache - 1);

    const bool capture_taps = ((flags & LFM3_FWD_FLAG_CAPTURE_TAPS) != 0) && rt->df2_loaded;
    float * tap_dst_base = capture_taps ? (float *) (uintptr_t) rt->df2.va_tap_tree : NULL;
    const uint32_t n_taps = capture_taps ? rt->df2.n_target_layers : 0;

    for (uint32_t il = 0; il < d->n_layer; ++il) {
        const struct lfm3_layer_desc * L = &d->layers[il];

        // Capture target layer input tap (res->t_layer_inp[il]) for DFlash2
        if (capture_taps) {
            for (uint32_t ti = 0; ti < n_taps; ++ti) {
                if (rt->df2.target_layers[ti] == il) {
                    for (uint32_t t = 0; t < M; ++t) {
                        memcpy(tap_dst_base + (size_t) t * (n_taps * H) + (size_t) ti * H,
                               h_ptr + (size_t) t * H,
                               (size_t) H * sizeof(float));
                    }
                    break;
                }
            }
        }

        // Pre-operator RMSNorm: h -> h_norm
        run_rms_norm(ctx, h_ptr, (const float *) (uintptr_t) L->va_attn_norm, h_norm_ptr, M, H, d->rms_eps);
        dcache_flush(h_norm_ptr, (size_t) M * H * sizeof(float));

        if (!L->is_attn) {
            // --- Short-Conv Layer ---
            // in_proj: h_norm (M x H) -> bcx (M x 3H)
            if (lfm3_run_hmx_gemm_2d(ctx, L->va_sc_in_proj, va_h_norm, va_bcx, H, 3 * H, M, HTP_TYPE_Q4_0, use_w8a8) != 0) {
                FARF(ERROR, "lfm3: layer %u sc in_proj failed", il);
                return -1;
            }
            dcache_inv(bcx_ptr, (size_t) M * 3 * H * sizeof(float));

            // Causal 7-tap ShortConv (HVX 32-wide): bcx -> tmp
            float * st = (float *) (uintptr_t) d->va_conv_state + (size_t) L->conv_idx * conv_layer_elems;
            const float * wt = rt->conv_w_t + (size_t) L->conv_idx * d->l_cache * H;
            struct shortconv_args sc_args = {
                .bcx      = bcx_ptr,
                .conv_w_t = wt,
                .state    = st,
                .out_y    = tmp_ptr,
                .m        = M,
                .n_embd   = H,
                .l_cache  = d->l_cache,
            };
            work_queue_run(ctx->hvx_queue, shortconv_worker, &sc_args, (int) ctx->n_hvx);
            dcache_flush(tmp_ptr, (size_t) M * H * sizeof(float));

            // out_proj: tmp (M x H) -> op_out (M x H)
            if (lfm3_run_hmx_gemm_2d(ctx, L->va_sc_out_proj, va_tmp, va_op_out, H, H, M, HTP_TYPE_Q4_0, use_w8a8) != 0) {
                FARF(ERROR, "lfm3: layer %u sc out_proj failed", il);
                return -1;
            }
            dcache_inv(op_out_ptr, (size_t) M * H * sizeof(float));
        } else {
            // --- GQA Attention Layer ---
            // Fused QKV proj: h_norm (M x H) -> bcx (M x QKV_D)
            if (lfm3_run_hmx_gemm_2d(ctx, L->va_qkv, va_h_norm, va_bcx, H, QKV_D, M, HTP_TYPE_Q4_0, use_w8a8) != 0) {
                FARF(ERROR, "lfm3: layer %u qkv failed", il);
                return -1;
            }
            dcache_inv(bcx_ptr, (size_t) M * QKV_D * sizeof(float));

            __fp16 * kv_base = (__fp16 *) (uintptr_t) d->va_kv_cache + (size_t) L->attn_idx * kv_layer_elems;
            __fp16 * k_cache = kv_base;
            __fp16 * v_cache = kv_base + (size_t) d->max_seq_len * KV_D;

            struct attn_args aa = {
                .qkv       = bcx_ptr,
                .h_norm    = h_norm_ptr,
                .q_norm_w  = (const float *) (uintptr_t) L->va_q_norm,
                .k_norm_w  = (const float *) (uintptr_t) L->va_k_norm,
                .attn_gate = (const float *) (uintptr_t) L->va_attn_gate,
                .inv_freq  = L->is_swa ? rt->inv_freq_swa : rt->inv_freq_full,
                .k_cache   = k_cache,
                .v_cache   = v_cache,
                .attn_out  = tmp_ptr,
                .m         = M,
                .start_pos = (uint32_t) start_pos,
                .n_embd    = H,
                .n_head    = d->n_head,
                .n_head_kv = d->n_head_kv,
                .head_dim  = d->head_dim,
                .n_swa     = d->n_swa,
                .is_swa    = L->is_swa,
                .rms_eps   = d->rms_eps,
            };
            attn_prep_kv_and_q(&aa);
            work_queue_run(ctx->hvx_queue, attn_sdpa_worker, &aa, (int) ctx->n_hvx);
            // Discard dirty L2 lines in bcx_ptr (modified in-place by attn_prep_kv_and_q)
            // so future DMA writes to va_bcx cannot race with L2 writebacks!
            dcache_inv(bcx_ptr, (size_t) M * QKV_D * sizeof(float));
            dcache_flush(tmp_ptr, (size_t) M * H * sizeof(float));

            // attn_output: tmp (M x H) -> op_out (M x H)
            if (lfm3_run_hmx_gemm_2d(ctx, L->va_attn_out, va_tmp, va_op_out, H, H, M, HTP_TYPE_Q4_0, use_w8a8) != 0) {
                FARF(ERROR, "lfm3: layer %u attn_out failed", il);
                return -1;
            }
            dcache_inv(op_out_ptr, (size_t) M * H * sizeof(float));
        }

        // Post-operator RMSNorm + residual add: h += RMSNorm(op_out, post_attn_norm)
        run_post_norm_add(ctx, h_ptr, op_out_ptr, (const float *) (uintptr_t) L->va_post_attn_norm, M, H, d->rms_eps);

        // Pre-FFN RMSNorm: h -> h_norm
        run_rms_norm(ctx, h_ptr, (const float *) (uintptr_t) L->va_ffn_norm, h_norm_ptr, M, H, d->rms_eps);
        dcache_flush(h_norm_ptr, (size_t) M * H * sizeof(float));

        // Fused SwiGLU FFN: gate+up -> ffn_mid (M x FFN)
        if (lfm3_run_hmx_glu_2d(ctx, L->va_ffn_gate, L->va_ffn_up, va_h_norm, va_ffn, H, FFN, M, HTP_TYPE_Q4_0, use_w8a8) != 0) {
            FARF(ERROR, "lfm3: layer %u ffn glu failed", il);
            return -1;
        }
        // FFN down: ffn_mid (M x FFN) -> op_out (M x H)
        // Note: ffn_mid was written by DMA and is read directly by DMA -> no CPU cache touch needed!
        if (lfm3_run_hmx_gemm_2d(ctx, L->va_ffn_down, va_ffn, va_op_out, FFN, H, M, HTP_TYPE_Q4_0, use_w8a8) != 0) {
            FARF(ERROR, "lfm3: layer %u ffn down failed", il);
            return -1;
        }
        dcache_inv(op_out_ptr, (size_t) M * H * sizeof(float));

        // Post-FFN RMSNorm + residual add: h += RMSNorm(op_out, post_ffn_norm)
        run_post_norm_add(ctx, h_ptr, op_out_ptr, (const float *) (uintptr_t) L->va_post_ffn_norm, M, H, d->rms_eps);
    }

    // If capturing taps for DFlash2, inject them into DFlash2 KV cache right now
    if (capture_taps) {
        dcache_flush(tap_dst_base, (size_t) M * n_taps * H * sizeof(float));
        if (lfm3_df2_inject(ctx, rt, rt->df2.va_tap_tree, M, (uint32_t) start_pos, use_w8a8) != 0) {
            FARF(ERROR, "lfm3: prefill dflash2 inject failed");
            return -1;
        }
    }

    // 3. Final output_norm + lm_head on the LAST token (row M-1)
    if (flags & LFM3_FWD_FLAG_NO_LOGITS) {
        *out_token     = -1;
        *out_max_logit = 0.0f;
        return 0;
    }

    const float * last_h = h_ptr + (size_t) (M - 1) * H;
    run_rms_norm(ctx, last_h, (const float *) (uintptr_t) d->va_output_norm, h_norm_ptr, 1, H, d->rms_eps);
    dcache_flush(h_norm_ptr, (size_t) H * sizeof(float));

    if (lfm3_run_hmx_gemm_2d(ctx, d->va_lm_head_tiled, va_h_norm, va_logits, H, d->n_vocab, 1, (int) d->lm_head_wtype, use_w8a8) != 0) {
        FARF(ERROR, "lfm3: lm_head failed");
        return -1;
    }
    dcache_inv(logits_ptr, (size_t) d->n_vocab * sizeof(float));

    struct argmax_args am;
    am.logits  = logits_ptr;
    am.n_vocab = d->n_vocab;
    int nt = (int) (ctx->n_hvx < 8 ? ctx->n_hvx : 8);
    work_queue_run(ctx->hvx_queue, argmax_worker, &am, nt);

    int32_t best_i = am.best_idx[0];
    float   best_v = am.best_val[0];
    for (int k = 1; k < nt; ++k) {
        if (am.best_val[k] > best_v) {
            best_v = am.best_val[k];
            best_i = am.best_idx[k];
        }
    }
    *out_token     = best_i;
    *out_max_logit = best_v;
    return 0;
}
