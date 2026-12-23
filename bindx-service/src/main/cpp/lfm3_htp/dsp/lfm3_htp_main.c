#include <HAP_farf.h>
#include <HAP_perf.h>
#include <AEEStdErr.h>
#include <HAP_compute_res.h>
#include <HAP_mem.h>
#include <HAP_power.h>
#include <HAP_dcvs.h>
#include <qurt.h>
#include <qurt_thread.h>
#include <qurt_memory.h>
#include <remote.h>
#include <stdlib.h>
#include <string.h>
#include <stdatomic.h>

#include "htp-thread.h"
#include "hex-utils.h"
#include "dma-proxy.h"
#include "dma-queue.h"
#include "hmx-queue.h"
#include "work-queue.h"

#define GGML_COMMON_DECL_C
#include "ggml-common.h"
#include "htp-ctx.h"
#include "htp-ops.h"
#include "htp-vtcm.h"
#include "htp-tensor.h"
#include "matmul-ops.h"
#include "matmul-hmx-f16.h"
#include "matmul-hmx-w8a8.h"

#include "lfm3_htp_iface.h"
#include "lfm3_forward.h"

#define DMA_PROXY_CAPACITY     64
#define DMA_PROXY_STACK_SIZE   16384
#define HMX_QUEUE_CAPACITY     128
#define HMX_QUEUE_STACK_SIZE   16384
#define WORK_QUEUE_STACK_SIZE  16384

atomic_uint htp_thread_count = 0;

struct lfm3_htp_handle {
    struct htp_context * ctx;
    bool                 session_active;
    struct lfm3_runtime  rt;
};

static int vtcm_release_callback(unsigned int rctx, void * state) {
    (void) rctx;
    struct htp_context * ctx = (struct htp_context *) state;
    atomic_store(&ctx->vtcm_needs_release, true);
    return 0;
}

static unsigned int vtcm_query_size(void) {
    unsigned int vtcm_size = 8 * 1024 * 1024;
    unsigned int vtcm_avail = 0;
    compute_res_vtcm_page_t total_layout, avail_layout;
    HAP_compute_res_query_VTCM(0, &vtcm_size, &total_layout, &vtcm_avail, &avail_layout);
    return vtcm_size;
}

static int vtcm_alloc(struct htp_context * ctx, uint64_t size_override) {
    unsigned int vtcm_size = vtcm_query_size();
    if (size_override) {
        vtcm_size = (unsigned int) size_override;
    }

    compute_res_attr_t attr;
    HAP_compute_res_attr_init(&attr);
    HAP_compute_res_attr_set_serialize(&attr, 0);
    HAP_compute_res_attr_set_cache_mode(&attr, 1);
    HAP_compute_res_attr_set_vtcm_param_v2(&attr, vtcm_size, vtcm_size, vtcm_size);
    HAP_compute_res_attr_set_release_callback(&attr, vtcm_release_callback, (void *) ctx);
    HAP_compute_res_attr_set_hmx_param(&attr, 1);

    uint32_t rctx = HAP_compute_res_acquire(&attr, 1000000);
    if (!rctx) {
        FARF(ERROR, "lfm3-htp: failed to acquire %u bytes VTCM", vtcm_size);
        return AEE_ENOMEMORY;
    }

    void * vtcm_ptr = NULL;
    if (HAP_compute_res_attr_get_vtcm_ptr_v2(&attr, &vtcm_ptr, &vtcm_size) != 0 ||
        vtcm_size < 2 * HTP_VTCM_GUARD_SIZE) {
        HAP_compute_res_release(rctx);
        FARF(ERROR, "lfm3-htp: failed to get VTCM ptr");
        return AEE_ENOMEMORY;
    }

    ctx->vtcm_base = (uint8_t *) vtcm_ptr;
    ctx->vtcm_size = htp_vtcm_usable_size(vtcm_size);
    ctx->vtcm_rctx = rctx;
    atomic_store(&ctx->vtcm_valid, false);
    atomic_store(&ctx->vtcm_needs_release, false);
    return 0;
}

static void vtcm_acquire_session(struct htp_context * ctx) {
    if (!atomic_load(&ctx->vtcm_valid)) {
        int err = HAP_compute_res_acquire_cached(ctx->vtcm_rctx, 1000000);
        if (err != 0) {
            FARF(ERROR, "lfm3-htp: HAP_compute_res_acquire_cached failed: 0x%08x", (unsigned) err);
            abort();
        }
        atomic_store(&ctx->vtcm_needs_release, false);
        atomic_store(&ctx->vtcm_valid, true);
    }
    if (ctx->hmx_queue) {
        hmx_queue_wakeup(ctx->hmx_queue);
    }
}

static void vtcm_release_session(struct htp_context * ctx) {
    dma_proxy_flush(ctx->dma_proxy);
    if (ctx->hmx_queue) {
        hmx_queue_suspend(ctx->hmx_queue);
        hmx_queue_flush(ctx->hmx_queue);
    }
    work_queue_suspend(ctx->hvx_queue);
    if (atomic_load(&ctx->vtcm_valid)) {
        atomic_store(&ctx->vtcm_valid, false);
        atomic_store(&ctx->vtcm_needs_release, false);
        HAP_compute_res_release_cached(ctx->vtcm_rctx);
    }
}

static void lfm3_set_power_burst(struct htp_context * ctx, uint32_t power_mode) {
    (void) power_mode;
    HAP_power_request_t req;

    memset(&req, 0, sizeof(req));
    req.type    = HAP_power_set_apptype;
    req.apptype = HAP_POWER_COMPUTE_CLIENT_CLASS;
    HAP_power_set((void *) ctx, &req);

    memset(&req, 0, sizeof(req));
    req.type                              = HAP_power_set_DCVS_v3;
    req.dcvs_v3.set_dcvs_enable           = TRUE;
    req.dcvs_v3.dcvs_enable               = FALSE;
    req.dcvs_v3.set_bus_params            = TRUE;
    req.dcvs_v3.bus_params.min_corner     = HAP_DCVS_VCORNER_MAX;
    req.dcvs_v3.bus_params.max_corner     = HAP_DCVS_VCORNER_MAX;
    req.dcvs_v3.bus_params.target_corner  = HAP_DCVS_VCORNER_MAX;
    req.dcvs_v3.set_core_params           = TRUE;
    req.dcvs_v3.core_params.min_corner    = HAP_DCVS_VCORNER_MAX;
    req.dcvs_v3.core_params.max_corner    = HAP_DCVS_VCORNER_MAX;
    req.dcvs_v3.core_params.target_corner = HAP_DCVS_VCORNER_MAX;
    req.dcvs_v3.set_sleep_disable         = TRUE;
    req.dcvs_v3.sleep_disable             = TRUE;
#if (__HEXAGON_ARCH__ >= 79)
    HAP_set_dcvs_v3_protected_bus_corners(&req, 1);
    HAP_set_ddr_perf_mode(&req, 1);
#endif
    HAP_power_set((void *) ctx, &req);

    memset(&req, 0, sizeof(req));
    req.type         = HAP_power_set_HVX;
    req.hvx.power_up = TRUE;
    HAP_power_set((void *) ctx, &req);

#if __HVX_ARCH__ >= 75
    memset(&req, 0, sizeof(req));
    req.type                 = HAP_power_set_HMX_v2;
    req.hmx_v2.set_power     = TRUE;
    req.hmx_v2.power_up      = TRUE;
    req.hmx_v2.set_clock     = TRUE;
    req.hmx_v2.min_corner    = HAP_DCVS_EXP_VCORNER_MAX;
    req.hmx_v2.max_corner    = HAP_DCVS_EXP_VCORNER_MAX;
    req.hmx_v2.target_corner = HAP_DCVS_EXP_VCORNER_MAX;
    req.hmx_v2.perf_mode     = HAP_CLK_PERF_HIGH;
    HAP_power_set((void *) ctx, &req);
#endif
}

AEEResult lfm3_htp_iface_open(const char * uri, remote_handle64 * handle) {
    (void) uri;
    struct lfm3_htp_handle * h = calloc(1, sizeof(*h));
    if (!h) {
        return AEE_ENOMEMORY;
    }
    *handle = (remote_handle64) h;
    return AEE_SUCCESS;
}

static void ensure_session_active(struct lfm3_htp_handle * h) {
    if (!h->session_active) {
        vtcm_acquire_session(h->ctx);
        h->session_active = true;
    }
}

static void ensure_session_released(struct lfm3_htp_handle * h) {
    if (h->session_active && h->ctx) {
        vtcm_release_session(h->ctx);
        h->session_active = false;
    }
}

AEEResult lfm3_htp_iface_stop(remote_handle64 handle) {
    struct lfm3_htp_handle * h = (struct lfm3_htp_handle *) handle;
    if (!h || !h->ctx) {
        return AEE_SUCCESS;
    }
    ensure_session_released(h);
    struct htp_context * ctx = h->ctx;

    if (ctx->dma_proxy) {
        dma_proxy_free(ctx->dma_proxy);
        ctx->dma_proxy = NULL;
    }
    if (ctx->hmx_queue) {
        hmx_queue_free(ctx->hmx_queue);
        ctx->hmx_queue = NULL;
    }
    if (ctx->hvx_queue) {
        work_queue_free(ctx->hvx_queue);
        ctx->hvx_queue = NULL;
    }
    for (int i = 0; i < ctx->n_threads; i++) {
        if (ctx->dma[i]) {
            dma_queue_free(ctx->dma[i]);
            ctx->dma[i] = NULL;
        }
    }
    if (ctx->ddr_spad_base) {
        free(ctx->ddr_spad_base);
        ctx->ddr_spad_base = NULL;
    }
    if (ctx->vtcm_rctx) {
        HAP_compute_res_release(ctx->vtcm_rctx);
        ctx->vtcm_rctx = 0;
        ctx->vtcm_base = NULL;
    }
    HAP_power_destroy((void *) ctx);

    if (h->rt.conv_w_t) {
        free(h->rt.conv_w_t);
        h->rt.conv_w_t = NULL;
    }
    if (h->rt.conv_ckpt) {
        free(h->rt.conv_ckpt);
        h->rt.conv_ckpt = NULL;
    }
    free(ctx);
    h->ctx = NULL;
    return AEE_SUCCESS;
}

AEEResult lfm3_htp_iface_close(remote_handle64 handle) {
    struct lfm3_htp_handle * h = (struct lfm3_htp_handle *) handle;
    if (!h) {
        return AEE_EBADPARM;
    }
    lfm3_htp_iface_stop(handle);
    free(h);
    return AEE_SUCCESS;
}

AEEResult lfm3_htp_iface_init(
        remote_handle64 handle,
        uint32_t n_hvx,
        uint32_t n_hmx,
        uint64_t vtcm_size,
        uint32_t power_mode,
        uint32_t * out_n_hvx,
        uint32_t * out_n_hmx,
        uint64_t * out_vtcm_size) {
    struct lfm3_htp_handle * h = (struct lfm3_htp_handle *) handle;
    if (!h) {
        return AEE_EBADPARM;
    }
    if (h->ctx) {
        return AEE_EITEMBUSY;
    }

    qurt_sysenv_max_hthreads_t hw_threads;
    qurt_sysenv_get_max_hw_threads(&hw_threads);
    uint32_t hw_nhvx = (qurt_hvx_get_units() >> 8) & 0xFF;
    uint32_t hw_nth  = hw_threads.max_hthreads;
    if (hw_nth > HTP_MAX_NTHREADS) hw_nth = HTP_MAX_NTHREADS;

    if (n_hvx == 0) n_hvx = hw_nhvx;
    if (n_hvx > HTP_MAX_NHVX) n_hvx = HTP_MAX_NHVX;
    if (n_hvx > hw_nth - 2) n_hvx = hw_nth - 2;

    uint32_t n_threads = hw_nth;

    size_t offset = sizeof(struct htp_context);
    size_t offset_wq = hex_align_up(offset, work_queue_alignof());
    offset = offset_wq + work_queue_sizeof(n_hvx, WORK_QUEUE_STACK_SIZE);

    size_t offset_dma = hex_align_up(offset, dma_queue_alignof());
    size_t size_dma = 0;
    for (uint32_t i = 0; i < n_threads; i++) {
        size_dma = hex_align_up(size_dma, dma_queue_alignof());
        size_dma += dma_queue_sizeof(256);
    }
    offset = offset_dma + size_dma;

    size_t offset_hmx = 0;
    if (n_hmx) {
        offset_hmx = hex_align_up(offset, hmx_queue_alignof());
        offset = offset_hmx + hmx_queue_sizeof(HMX_QUEUE_CAPACITY, HMX_QUEUE_STACK_SIZE);
    }

    size_t offset_dp = hex_align_up(offset, dma_proxy_alignof());
    offset = offset_dp + dma_proxy_sizeof(DMA_PROXY_CAPACITY, DMA_PROXY_STACK_SIZE);
    size_t footprint = hex_align_up(offset, 128);

    void * block = memalign(4096, footprint);
    if (!block) {
        return AEE_ENOMEMORY;
    }
    memset(block, 0, footprint);

    struct htp_context * ctx = (struct htp_context *) block;
    h->ctx         = ctx;
    ctx->footprint = footprint;
    ctx->n_threads = n_threads;
    ctx->n_hvx     = n_hvx;
    ctx->n_hvx_div = init_fastdiv_values(n_hvx);

    int fastrpc_tid  = qurt_thread_get_id();
    int fastrpc_prio = qurt_thread_get_priority(fastrpc_tid);
    int main_prio    = fastrpc_prio > 10 ? fastrpc_prio - 10 : 1;
    ctx->thread_id   = fastrpc_tid;
    ctx->thread_prio = main_prio;

    int err = vtcm_alloc(ctx, vtcm_size);
    if (err != 0) {
        lfm3_htp_iface_stop(handle);
        return AEE_ENOMEMORY;
    }

    lfm3_set_power_burst(ctx, power_mode);

    uint8_t * dma_ptr = (uint8_t *) ((uintptr_t) block + offset_dma);
    size_t size_dma_q = dma_queue_sizeof(256);
    for (int i = 0; i < ctx->n_threads; i++) {
        dma_ptr = (uint8_t *) hex_align_up((uintptr_t) dma_ptr, dma_queue_alignof());
        ctx->dma[i] = dma_queue_init(dma_ptr, 256, &ctx->trace[i]);
        dma_ptr += size_dma_q;
    }
    ctx->main_th = (htp_thread_t) { 0, ctx->dma[0], &ctx->trace[0] };

    ctx->ddr_spad_size = HTP_DDR_SPAD_SIZE;
    ctx->ddr_spad_base = memalign(128, ctx->ddr_spad_size);

    htp_thread_reset();

    ctx->hvx_queue = work_queue_init((void *) ((uintptr_t) block + offset_wq), n_hvx, WORK_QUEUE_STACK_SIZE, ctx->dma, ctx->trace);
    ctx->hmx_enabled = n_hmx;
    ctx->hmx_queue   = n_hmx ? hmx_queue_init((void *) ((uintptr_t) block + offset_hmx), HMX_QUEUE_CAPACITY, HMX_QUEUE_STACK_SIZE, ctx->vtcm_rctx, ctx->dma, ctx->trace) : NULL;
    ctx->dma_proxy   = dma_proxy_init((void *) ((uintptr_t) block + offset_dp), DMA_PROXY_CAPACITY, DMA_PROXY_STACK_SIZE, ctx->dma, ctx->trace);

    *out_n_hvx     = ctx->n_hvx;
    *out_n_hmx     = ctx->hmx_enabled;
    *out_vtcm_size = ctx->vtcm_size;
    return AEE_SUCCESS;
}

AEEResult lfm3_htp_iface_mmap_buf(remote_handle64 handle, int32_t fd, uint64_t size, uint64_t * dsp_va) {
    (void) handle;
    if (size > UINT32_MAX) {
        return AEE_EBADPARM;
    }
    void * va = HAP_mmap2(NULL, (size_t) size, HAP_PROT_READ | HAP_PROT_WRITE, 0, fd, 0);
    if (va == (void *) -1 || va == NULL) {
        FARF(ERROR, "lfm3-htp: HAP_mmap2 failed fd=%d size=%llu", fd, (unsigned long long) size);
        return AEE_EFAILED;
    }
    *dsp_va = (uint64_t) (uintptr_t) va;
    return AEE_SUCCESS;
}

AEEResult lfm3_htp_iface_munmap_buf(remote_handle64 handle, uint64_t dsp_va, uint64_t size) {
    (void) handle;
    if (dsp_va) {
        HAP_munmap2((void *) (uintptr_t) dsp_va, (size_t) size);
    }
    return AEE_SUCCESS;
}

AEEResult lfm3_htp_iface_bench_dma(
        remote_handle64 handle,
        uint64_t src_va,
        uint64_t total_bytes,
        uint32_t chunk_bytes,
        uint32_t iters,
        uint64_t * out_us) {
    struct lfm3_htp_handle * h = (struct lfm3_htp_handle *) handle;
    if (!h || !h->ctx || !src_va || !chunk_bytes || !iters) {
        return AEE_EBADPARM;
    }
    struct htp_context * ctx = h->ctx;
    vtcm_acquire_session(ctx);

    if (chunk_bytes * 2 > ctx->vtcm_size) {
        chunk_bytes = (uint32_t) ((ctx->vtcm_size / 2) & ~127u);
    }
    uint8_t * vtcm0 = ctx->vtcm_base;
    uint8_t * vtcm1 = ctx->vtcm_base + chunk_bytes;
    dma_queue * dq  = ctx->dma[0];

    uint64_t t0 = HAP_perf_get_time_us();
    for (uint32_t it = 0; it < iters; ++it) {
        uint64_t off = 0;
        uint32_t slot = 0;
        while (off < total_bytes) {
            uint32_t sz = (total_bytes - off < chunk_bytes) ? (uint32_t) (total_bytes - off) : chunk_bytes;
            dma_queue_push(dq, dma_make_data(slot ? vtcm1 : vtcm0, (dma_addr_t) (src_va + off)), sz, sz, sz, 1);
            if (off > 0) {
                dma_queue_pop(dq);
            }
            off += sz;
            slot ^= 1;
        }
        dma_queue_flush(dq);
    }
    uint64_t t1 = HAP_perf_get_time_us();

    vtcm_release_session(ctx);
    *out_us = t1 - t0;
    return AEE_SUCCESS;
}

// Small cache for build_hmx_kparams so we don't re-run the solver 97x per forward!
struct kparams_cache_entry {
    uint32_t k, n, m;
    int      wtype;
    uint8_t  use_w8a8, is_glu, has_norm, valid;
    struct htp_mm_kernel_params kp;
};
#define KPARAMS_CACHE_SIZE 64
static struct kparams_cache_entry g_kp_cache[KPARAMS_CACHE_SIZE];
static uint32_t g_kp_cache_next = 0;

// Helper: build htp_mm_kernel_params for a 2D HMX GEMM (or fused SwiGLU) with optional fused RMSNorm
static bool build_hmx_kparams(
        struct htp_context * ctx,
        uint32_t k,
        uint32_t n,
        uint32_t m,
        int wtype,
        bool use_w8a8,
        bool is_glu,
        bool has_norm,
        float norm_eps,
        struct htp_mm_kernel_params * kp) {
    for (uint32_t i = 0; i < KPARAMS_CACHE_SIZE; ++i) {
        const struct kparams_cache_entry * e = &g_kp_cache[i];
        if (e->valid && e->k == k && e->n == n && e->m == m &&
            e->wtype == wtype && e->use_w8a8 == (uint8_t) use_w8a8 &&
            e->is_glu == (uint8_t) is_glu && e->has_norm == (uint8_t) has_norm) {
            *kp = e->kp;
            if (has_norm) kp->norm_eps = norm_eps;
            return true;
        }
    }

    memset(kp, 0, sizeof(*kp));
    const uint32_t k_pad = hex_round_up(k, 32);
    const uint32_t n_pad = hex_round_up(n, 32);
    const uint32_t m_pad = hex_round_up(m < 32 ? 32 : m, 32);
    const int aligned_tile_size = htp_tensor_get_tile_padded_size(wtype);
    const int n_hvx = (int) ctx->n_hvx;
    const bool pipeline = true;
    const size_t norm_size = has_norm ? htp_mm_fused_norm_vtcm_bytes(k_pad) : 0;

    const int kernel_type = use_w8a8 ? HTP_MM_KERNEL_HMX_W8A8_2D : HTP_MM_KERNEL_HMX_F16_2D;
    size_t m_chunk = 0, n_chunk = 0, vtcm_size = 0;
    int act_hvx = 0;

    bool ok = false;
    if (is_glu) {
        ok = htp_mm_hmx_solve_2d_params_glu(
                kernel_type, wtype, k_pad, n_pad, m_pad, m, n_hvx, pipeline,
                aligned_tile_size, sizeof(float), 0, norm_size, ctx->vtcm_size,
                &m_chunk, &n_chunk, &act_hvx, &vtcm_size);
    } else {
        ok = htp_mm_hmx_solve_2d_params_ex_scaled(
                kernel_type, wtype, k_pad, 0, n_pad, m_pad, m, n_hvx, pipeline,
                false, aligned_tile_size, 0, 0, norm_size, sizeof(float), sizeof(float),
                ctx->vtcm_size, &m_chunk, &n_chunk, &act_hvx, &vtcm_size);
    }
    if (!ok) {
        return false;
    }

    const uint32_t hmx_n_groups = use_w8a8
                                ? ((k_pad + HTP_MM_HMX_W8A8_KGROUP - 1u) / HTP_MM_HMX_W8A8_KGROUP)
                                : 1u;
    const uint32_t n_k_tiles = (k_pad / 32u) > 0 ? (k_pad / 32u) : 1u;

    kp->kernel_type       = (uint8_t) kernel_type;
    kp->flags             = pipeline ? HTP_MM_FLAG_PIPELINE : 0;
    kp->glu_op            = is_glu ? HTP_OP_GLU_SWIGLU : 0;
    kp->norm_w_idx        = has_norm ? 3 : 0;
    kp->norm_eps          = has_norm ? norm_eps : 0.0f;
    kp->n_hmx             = 1;
    kp->n_hvx             = (uint8_t) n_hvx;
    kp->n_act_hvx         = (uint8_t) act_hvx;
    kp->n_weights         = is_glu ? 2 : 1;
    kp->m_chunk           = (uint32_t) m_chunk;
    kp->n_chunk           = (uint32_t) n_chunk;
    kp->tile_size         = htp_tensor_get_tile_size(wtype);
    kp->aligned_tile_size = (uint32_t) aligned_tile_size;
    kp->vtcm_size         = (uint32_t) vtcm_size;
    kp->hmx_n_groups      = hmx_n_groups;
    kp->div_n_act_hvx     = init_fastdiv_values((uint32_t) act_hvx);
    kp->div_ne00_padded   = init_fastdiv_values(k_pad);
    kp->div_hmx_n_groups  = init_fastdiv_values(hmx_n_groups);
    kp->div_n_k_tiles     = init_fastdiv_values(n_k_tiles);

    struct kparams_cache_entry * slot = &g_kp_cache[g_kp_cache_next++ & (KPARAMS_CACHE_SIZE - 1)];
    slot->k = k; slot->n = n; slot->m = m; slot->wtype = wtype;
    slot->use_w8a8 = (uint8_t) use_w8a8; slot->is_glu = (uint8_t) is_glu;
    slot->has_norm = (uint8_t) has_norm;
    slot->kp = *kp;
    slot->valid = 1;
    return true;
}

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
        float norm_eps) {
    const bool has_norm = (norm_w_va != 0);
    struct htp_mm_kernel_params kp;
    if (!build_hmx_kparams(ctx, k, n, m, wtype, use_w8a8, false, has_norm, norm_eps, &kp)) {
        FARF(ERROR, "lfm3-htp: build_hmx_kparams failed k=%u n=%u m=%u wtype=%d w8a8=%d norm=%d",
             k, n, m, wtype, (int) use_w8a8, (int) has_norm);
        return -1;
    }

    struct htp_tensor t_norm;
    memset(&t_norm, 0, sizeof(t_norm));
    if (has_norm) {
        t_norm.type  = HTP_TYPE_F32;
        t_norm.ne[0] = k; t_norm.ne[1] = 1; t_norm.ne[2] = 1; t_norm.ne[3] = 1;
        t_norm.data  = norm_w_va;
    }

    struct htp_ops_context octx;
    memset(&octx, 0, sizeof(octx));
    octx.ctx       = ctx;
    octx.n_hvx     = ctx->n_hvx;
    octx.n_hvx_div = ctx->n_hvx_div;
    if (has_norm) octx.src[3] = &t_norm;
    memcpy(octx.kernel_params, &kp, sizeof(kp));

    const int weight_stride = (int) (((k / htp_tensor_get_tile_k(wtype)) * htp_tensor_get_tile_size(wtype)) / 32);

    const hmx_mm_2d_params_t p = {
        .weight_dma        = ctx->dma[0],
        .dst_dma_addr      = (dma_addr_t) d_va,
        .bias_addr         = 0,
        .bias_bytes        = 0,
        .scale_addr        = 0,
        .scale_bytes       = 0,
        .scale_per_channel = false,
        .act_dma_addr      = (dma_addr_t) a_va,
        .weight            = (dma_addr_t) w_va,
        .m                 = (int) m,
        .k                 = (int) k,
        .n                 = (int) n,
        .act_stride        = (int) k,
        .act_elem_size     = sizeof(float),
        .weight_stride     = weight_stride,
        .weight_type       = wtype,
        .k_valid           = (int) k,
        .dst_stride        = (int) n,
        .bias_stride       = 0,
        .dst_cols          = (int) n,
        .dst_elem_size     = sizeof(float),
        .bias_elem_size    = 0,
    };

    return use_w8a8 ? hmx_w8a8_mm_2d(&octx, &kp, &p) : hmx_f16_mm_2d(&octx, &kp, &p);
}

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
        float norm_eps) {
    const bool has_norm = (norm_w_va != 0);
    struct htp_mm_kernel_params kp;
    if (!build_hmx_kparams(ctx, k, n, m, wtype, use_w8a8, true, has_norm, norm_eps, &kp)) {
        FARF(ERROR, "lfm3-htp: build_hmx_kparams(glu) failed k=%u n=%u m=%u norm=%d", k, n, m, (int) has_norm);
        return -1;
    }

    struct htp_tensor t_gate, t_up, t_act, t_dst, t_norm;
    memset(&t_gate, 0, sizeof(t_gate));
    memset(&t_up,   0, sizeof(t_up));
    memset(&t_act,  0, sizeof(t_act));
    memset(&t_dst,  0, sizeof(t_dst));
    memset(&t_norm, 0, sizeof(t_norm));

    const uint32_t weight_stride = ((k / htp_tensor_get_tile_k(wtype)) * htp_tensor_get_tile_size(wtype)) / 32;

    t_gate.type = (uint32_t) wtype;
    t_gate.ne[0] = k; t_gate.ne[1] = n; t_gate.ne[2] = 1; t_gate.ne[3] = 1;
    t_gate.nb[1] = weight_stride;
    t_gate.data  = w_gate_va;

    t_up = t_gate;
    t_up.data = w_up_va;

    t_act.type = HTP_TYPE_F32;
    t_act.ne[0] = k; t_act.ne[1] = m; t_act.ne[2] = 1; t_act.ne[3] = 1;
    t_act.nb[0] = sizeof(float);
    t_act.nb[1] = k * sizeof(float);
    t_act.data  = a_va;

    t_dst.type = HTP_TYPE_F32;
    t_dst.ne[0] = n; t_dst.ne[1] = m; t_dst.ne[2] = 1; t_dst.ne[3] = 1;
    t_dst.nb[0] = sizeof(float);
    t_dst.nb[1] = n * sizeof(float);
    t_dst.data  = d_va;

    if (has_norm) {
        t_norm.type  = HTP_TYPE_F32;
        t_norm.ne[0] = k; t_norm.ne[1] = 1; t_norm.ne[2] = 1; t_norm.ne[3] = 1;
        t_norm.data  = norm_w_va;
    }

    struct htp_ops_context octx;
    memset(&octx, 0, sizeof(octx));
    octx.ctx       = ctx;
    octx.n_hvx     = ctx->n_hvx;
    octx.n_hvx_div = ctx->n_hvx_div;
    octx.src[0]    = &t_gate;
    octx.src[1]    = &t_up;
    octx.src[2]    = &t_act;
    if (has_norm) octx.src[3] = &t_norm;
    octx.dsts[0]   = &t_dst;
    memcpy(octx.kernel_params, &kp, sizeof(kp));

    int ret = use_w8a8 ? hmx_w8a8_mm_nx_glu_2d(&octx, &kp) : hmx_f16_mm_nx_glu_2d(&octx, &kp);
    return (ret == HTP_STATUS_OK) ? 0 : -1;
}

static inline int run_hmx_gemm_2d(
        struct htp_context * ctx, uint64_t w_va, uint64_t a_va, uint64_t d_va,
        uint32_t k, uint32_t n, uint32_t m, int wtype, bool use_w8a8) {
    return lfm3_run_hmx_gemm_2d(ctx, w_va, a_va, d_va, k, n, m, wtype, use_w8a8);
}

static inline int run_hmx_glu_2d(
        struct htp_context * ctx, uint64_t w_gate_va, uint64_t w_up_va, uint64_t a_va, uint64_t d_va,
        uint32_t k, uint32_t n, uint32_t m, int wtype, bool use_w8a8) {
    return lfm3_run_hmx_glu_2d(ctx, w_gate_va, w_up_va, a_va, d_va, k, n, m, wtype, use_w8a8);
}

AEEResult lfm3_htp_iface_bench_gemm(
        remote_handle64 handle,
        uint64_t w_va,
        uint64_t w2_va,
        uint64_t a_va,
        uint64_t d_va,
        uint32_t k,
        uint32_t n,
        uint32_t m,
        uint32_t wtype,
        uint32_t mode,
        uint32_t iters,
        uint64_t * out_us) {
    struct lfm3_htp_handle * h = (struct lfm3_htp_handle *) handle;
    if (!h || !h->ctx || !w_va || !a_va || !d_va || !iters) {
        return AEE_EBADPARM;
    }
    struct htp_context * ctx = h->ctx;
    vtcm_acquire_session(ctx);

    const bool use_w8a8 = (mode == 1 || mode == 3);
    const bool is_glu   = (mode == 2 || mode == 3);

    // Warmup 1 iter
    int ret = is_glu
            ? run_hmx_glu_2d(ctx, w_va, w2_va, a_va, d_va, k, n, m, (int) wtype, use_w8a8)
            : run_hmx_gemm_2d(ctx, w_va, a_va, d_va, k, n, m, (int) wtype, use_w8a8);
    if (ret != 0) {
        vtcm_release_session(ctx);
        return AEE_EFAILED;
    }

    uint64_t t0 = HAP_perf_get_time_us();
    for (uint32_t it = 0; it < iters; ++it) {
        ret = is_glu
            ? run_hmx_glu_2d(ctx, w_va, w2_va, a_va, d_va, k, n, m, (int) wtype, use_w8a8)
            : run_hmx_gemm_2d(ctx, w_va, a_va, d_va, k, n, m, (int) wtype, use_w8a8);
        if (ret != 0) {
            vtcm_release_session(ctx);
            return AEE_EFAILED;
        }
    }
    uint64_t t1 = HAP_perf_get_time_us();

    vtcm_release_session(ctx);
    *out_us = t1 - t0;
    return AEE_SUCCESS;
}

// Compute tiled weight bytes for (k, n, wtype)
static uint64_t tiled_weight_bytes(uint32_t k, uint32_t n, int wtype) {
    uint32_t tile_k = htp_tensor_get_tile_k(wtype);
    uint32_t tile_sz = htp_tensor_get_tile_padded_size(wtype);
    uint64_t n_tiles_k = (k + tile_k - 1u) / tile_k;
    uint64_t n_tiles_n = (n + 31u) / 32u;
    return hex_round_up(n_tiles_k * n_tiles_n * tile_sz, 4096u);
}

static uint64_t next_weight_va(uint64_t base, uint64_t cap, uint64_t * cursor, uint64_t sz) {
    if (*cursor + sz > cap) {
        *cursor = 0;
    }
    uint64_t va = base + *cursor;
    *cursor += sz;
    return va;
}

AEEResult lfm3_htp_iface_bench_cycle(
        remote_handle64 handle,
        uint64_t weights_va,
        uint64_t weights_bytes,
        uint64_t act_va,
        uint64_t dst_va,
        uint32_t verify_m,
        uint32_t draft_m,
        uint32_t lm_verify_vocab,
        uint32_t lm_draft_vocab,
        uint32_t lm_wtype,
        uint32_t mode,
        uint32_t iters,
        uint64_t * out_verify_us,
        uint64_t * out_draft_us,
        uint64_t * out_lm_verify_us,
        uint64_t * out_lm_draft_us) {
    struct lfm3_htp_handle * h = (struct lfm3_htp_handle *) handle;
    if (!h || !h->ctx || !weights_va || !act_va || !dst_va || !iters) {
        return AEE_EBADPARM;
    }
    struct htp_context * ctx = h->ctx;
    vtcm_acquire_session(ctx);

    const bool use_w8a8 = (mode != 0);
    const int  q4 = HTP_TYPE_Q4_0;
    const int  lm_wt = (int) lm_wtype;

    uint64_t acc_verify = 0, acc_draft = 0, acc_lm_v = 0, acc_lm_d = 0;
    uint64_t cursor = 0;

    // 1 warmup + `iters` timed iterations
    for (uint32_t it = 0; it <= iters; ++it) {
        int ret = 0;
        uint64_t t0 = HAP_perf_get_time_us();

        // === 1. LFM3-1.7B 24-layer verify (13 short-conv + 11 GQA attn) ===
        for (int layer = 0; layer < 24; ++layer) {
            const bool is_attn = (layer >= 2 && (layer % 2) == 0);
            if (!is_attn) {
                // Short-conv: in_proj (2048->6144), out_proj (2048->2048)
                uint64_t w_in  = next_weight_va(weights_va, weights_bytes, &cursor, tiled_weight_bytes(2048, 6144, q4));
                uint64_t w_out = next_weight_va(weights_va, weights_bytes, &cursor, tiled_weight_bytes(2048, 2048, q4));
                ret |= run_hmx_gemm_2d(ctx, w_in,  act_va, dst_va, 2048, 6144, verify_m, q4, use_w8a8);
                ret |= run_hmx_gemm_2d(ctx, w_out, act_va, dst_va, 2048, 2048, verify_m, q4, use_w8a8);
            } else {
                // GQA attention: qkv fused (2048->3072), attn_out (2048->2048)
                uint64_t w_qkv = next_weight_va(weights_va, weights_bytes, &cursor, tiled_weight_bytes(2048, 3072, q4));
                uint64_t w_o   = next_weight_va(weights_va, weights_bytes, &cursor, tiled_weight_bytes(2048, 2048, q4));
                ret |= run_hmx_gemm_2d(ctx, w_qkv, act_va, dst_va, 2048, 3072, verify_m, q4, use_w8a8);
                ret |= run_hmx_gemm_2d(ctx, w_o,   act_va, dst_va, 2048, 2048, verify_m, q4, use_w8a8);
            }
            // SwiGLU FFN: fused gate+up (2048->7680 x2) + down (7680->2048)
            uint64_t w_gate = next_weight_va(weights_va, weights_bytes, &cursor, tiled_weight_bytes(2048, 7680, q4));
            uint64_t w_up   = next_weight_va(weights_va, weights_bytes, &cursor, tiled_weight_bytes(2048, 7680, q4));
            uint64_t w_down = next_weight_va(weights_va, weights_bytes, &cursor, tiled_weight_bytes(7680, 2048, q4));
            ret |= run_hmx_glu_2d (ctx, w_gate, w_up, act_va, dst_va, 2048, 7680, verify_m, q4, use_w8a8);
            ret |= run_hmx_gemm_2d(ctx, w_down,       act_va, dst_va, 7680, 2048, verify_m, q4, use_w8a8);
        }
        uint64_t t1 = HAP_perf_get_time_us();

        // === 2. Verify lm_head (2048 -> lm_verify_vocab) ===
        if (lm_verify_vocab > 0) {
            uint64_t w_lm = next_weight_va(weights_va, weights_bytes, &cursor, tiled_weight_bytes(2048, lm_verify_vocab, lm_wt));
            ret |= run_hmx_gemm_2d(ctx, w_lm, act_va, dst_va, 2048, lm_verify_vocab, verify_m, lm_wt, use_w8a8);
        }
        uint64_t t2 = HAP_perf_get_time_us();

        // === 3. DFlash2 5-layer drafter (draft_m = 16) ===
        {
            uint64_t w_fc = next_weight_va(weights_va, weights_bytes, &cursor, tiled_weight_bytes(10240, 2048, q4));
            ret |= run_hmx_gemm_2d(ctx, w_fc, act_va, dst_va, 10240, 2048, draft_m, q4, use_w8a8);
        }
        for (int layer = 0; layer < 5; ++layer) {
            uint64_t w_qkv  = next_weight_va(weights_va, weights_bytes, &cursor, tiled_weight_bytes(2048, 3072, q4));
            uint64_t w_o    = next_weight_va(weights_va, weights_bytes, &cursor, tiled_weight_bytes(2048, 2048, q4));
            uint64_t w_ac   = next_weight_va(weights_va, weights_bytes, &cursor, tiled_weight_bytes(2048, 512,  q4));
            uint64_t w_fc2  = next_weight_va(weights_va, weights_bytes, &cursor, tiled_weight_bytes(2048, 512,  q4));
            uint64_t w_gate = next_weight_va(weights_va, weights_bytes, &cursor, tiled_weight_bytes(2048, 6144, q4));
            uint64_t w_up   = next_weight_va(weights_va, weights_bytes, &cursor, tiled_weight_bytes(2048, 6144, q4));
            uint64_t w_down = next_weight_va(weights_va, weights_bytes, &cursor, tiled_weight_bytes(6144, 2048, q4));
            ret |= run_hmx_gemm_2d(ctx, w_qkv,  act_va, dst_va, 2048, 3072, draft_m, q4, use_w8a8);
            ret |= run_hmx_gemm_2d(ctx, w_o,    act_va, dst_va, 2048, 2048, draft_m, q4, use_w8a8);
            ret |= run_hmx_gemm_2d(ctx, w_ac,   act_va, dst_va, 2048, 512,  draft_m, q4, use_w8a8);
            ret |= run_hmx_gemm_2d(ctx, w_fc2,  act_va, dst_va, 2048, 512,  draft_m, q4, use_w8a8);
            ret |= run_hmx_glu_2d (ctx, w_gate, w_up, act_va, dst_va, 2048, 6144, draft_m, q4, use_w8a8);
            ret |= run_hmx_gemm_2d(ctx, w_down,       act_va, dst_va, 6144, 2048, draft_m, q4, use_w8a8);
        }
        {
            uint64_t w_sel = next_weight_va(weights_va, weights_bytes, &cursor, tiled_weight_bytes(2048, 256, q4));
            ret |= run_hmx_gemm_2d(ctx, w_sel, act_va, dst_va, 2048, 256, draft_m, q4, use_w8a8);
        }
        uint64_t t3 = HAP_perf_get_time_us();

        // === 4. Draft pruned 48k lm_head (2048 -> lm_draft_vocab) ===
        if (lm_draft_vocab > 0) {
            uint64_t w_lm = next_weight_va(weights_va, weights_bytes, &cursor, tiled_weight_bytes(2048, lm_draft_vocab, lm_wt));
            ret |= run_hmx_gemm_2d(ctx, w_lm, act_va, dst_va, 2048, lm_draft_vocab, draft_m, lm_wt, use_w8a8);
        }
        uint64_t t4 = HAP_perf_get_time_us();

        if (ret != 0) {
            vtcm_release_session(ctx);
            return AEE_EFAILED;
        }
        if (it > 0) {
            acc_verify += (t1 - t0);
            acc_lm_v   += (t2 - t1);
            acc_draft  += (t3 - t2);
            acc_lm_d   += (t4 - t3);
        }
    }

    vtcm_release_session(ctx);
    *out_verify_us    = acc_verify;
    *out_draft_us     = acc_draft;
    *out_lm_verify_us = acc_lm_v;
    *out_lm_draft_us  = acc_lm_d;
    return AEE_SUCCESS;
}

AEEResult lfm3_htp_iface_load_model(remote_handle64 handle, const uint8_t * desc_bytes, int desc_bytesLen) {
    struct lfm3_htp_handle * h = (struct lfm3_htp_handle *) handle;
    if (!h || !h->ctx || !desc_bytes || desc_bytesLen != (int) sizeof(struct lfm3_model_desc)) {
        FARF(ERROR, "lfm3-htp: load_model bad size %d (expected %zu)", desc_bytesLen, sizeof(struct lfm3_model_desc));
        return AEE_EBADPARM;
    }
    struct lfm3_model_desc desc;
    memcpy(&desc, desc_bytes, sizeof(desc));
    return lfm3_rt_load(&h->rt, &desc) == 0 ? AEE_SUCCESS : AEE_EFAILED;
}

AEEResult lfm3_htp_iface_reset_state(remote_handle64 handle) {
    struct lfm3_htp_handle * h = (struct lfm3_htp_handle *) handle;
    if (!h || !h->ctx) {
        return AEE_EBADPARM;
    }
    ensure_session_released(h);
    lfm3_rt_reset(&h->rt);
    return AEE_SUCCESS;
}

AEEResult lfm3_htp_iface_forward_tokens(
        remote_handle64 handle,
        const int32_t * tokens,
        int tokensLen,
        int32_t start_pos,
        uint32_t flags,
        int32_t * out_token,
        float * out_max_logit,
        uint64_t * out_us) {
    struct lfm3_htp_handle * h = (struct lfm3_htp_handle *) handle;
    if (!h || !h->ctx || !h->rt.loaded || !tokens || tokensLen <= 0) {
        return AEE_EBADPARM;
    }
    ensure_session_active(h);

    uint64_t t0 = HAP_perf_get_time_us();
    int ret = lfm3_rt_forward(h->ctx, &h->rt, tokens, tokensLen, start_pos, flags, out_token, out_max_logit);
    uint64_t t1 = HAP_perf_get_time_us();

    *out_us = t1 - t0;
    return (ret == 0) ? AEE_SUCCESS : AEE_EFAILED;
}

AEEResult lfm3_htp_iface_load_dflash2(remote_handle64 handle, const uint8_t * desc_bytes, int desc_bytesLen) {
    struct lfm3_htp_handle * h = (struct lfm3_htp_handle *) handle;
    if (!h || !h->ctx || !desc_bytes || desc_bytesLen != (int) sizeof(struct dflash2_model_desc)) {
        FARF(ERROR, "lfm3-htp: load_dflash2 bad size %d (expected %zu)", desc_bytesLen, sizeof(struct dflash2_model_desc));
        return AEE_EBADPARM;
    }
    struct dflash2_model_desc df2;
    memcpy(&df2, desc_bytes, sizeof(df2));
    return lfm3_df2_load(&h->rt, &df2) == 0 ? AEE_SUCCESS : AEE_EFAILED;
}

AEEResult lfm3_htp_iface_spec_step(
        remote_handle64 handle,
        int32_t anchor_tok,
        int32_t cur_pos,
        uint32_t tree_size,
        float temp,
        int32_t top_k,
        uint64_t rng_seed,
        uint32_t flags,
        int32_t * out_tokens,
        int out_tokensLen,
        int32_t * out_n_accepted,
        uint64_t * out_draft_us,
        uint64_t * out_verify_us,
        uint64_t * out_commit_us) {
    struct lfm3_htp_handle * h = (struct lfm3_htp_handle *) handle;
    if (!h || !h->ctx || !h->rt.loaded || !h->rt.df2_loaded || !out_tokens || out_tokensLen <= 0) {
        return AEE_EBADPARM;
    }
    ensure_session_active(h);

    int ret = lfm3_df2_spec_step(
            h->ctx, &h->rt, anchor_tok, cur_pos, tree_size, temp, top_k, rng_seed, flags,
            out_tokens, out_tokensLen, out_n_accepted, out_draft_us, out_verify_us, out_commit_us);

    return (ret == 0) ? AEE_SUCCESS : AEE_EFAILED;
}
