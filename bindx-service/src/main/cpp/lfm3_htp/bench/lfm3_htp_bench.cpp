#include <cstdio>
#include <cstdlib>
#include <cstdint>
#include <cstring>
#include <dlfcn.h>
#include <string>

#include "AEEStdDef.h"
#include "AEEStdErr.h"
#include "remote.h"
#include "rpcmem.h"
#include "domain.h"
#include "lfm3_htp_iface.h"

// Thin dlopen wrapper for libcdsprpc.so so we don't need vendor .so at link time.
typedef void * (*rpcmem_alloc_pfn)(int, uint32_t, int);
typedef void * (*rpcmem_alloc2_pfn)(int, uint32_t, size_t);
typedef void   (*rpcmem_free_pfn)(void *);
typedef int    (*rpcmem_to_fd_pfn)(void *);
typedef int    (*fastrpc_mmap_pfn)(int, int, void *, int, size_t, enum fastrpc_map_flags);
typedef int    (*fastrpc_munmap_pfn)(int, int, void *, size_t);
typedef int    (*rh64_open_pfn)(const char *, remote_handle64 *);
typedef int    (*rh64_invoke_pfn)(remote_handle64, uint32_t, remote_arg *);
typedef int    (*rh64_close_pfn)(remote_handle64);
typedef int    (*rsc_pfn)(uint32_t, void *, uint32_t);

static rpcmem_alloc_pfn   p_rpcmem_alloc   = nullptr;
static rpcmem_alloc2_pfn  p_rpcmem_alloc2  = nullptr;
static rpcmem_free_pfn    p_rpcmem_free    = nullptr;
static rpcmem_to_fd_pfn   p_rpcmem_to_fd   = nullptr;
static fastrpc_mmap_pfn   p_fastrpc_mmap   = nullptr;
static fastrpc_munmap_pfn p_fastrpc_munmap = nullptr;
static rh64_open_pfn      p_rh64_open      = nullptr;
static rh64_invoke_pfn    p_rh64_invoke    = nullptr;
static rh64_close_pfn     p_rh64_close     = nullptr;
static rsc_pfn            p_rsc            = nullptr;

extern "C" {
int remote_handle64_open(const char * name, remote_handle64 * ph) { return p_rh64_open(name, ph); }
int remote_handle64_invoke(remote_handle64 h, uint32_t sc, remote_arg * pra) { return p_rh64_invoke(h, sc, pra); }
int remote_handle64_close(remote_handle64 h) { return p_rh64_close(h); }
}

static bool load_cdsprpc() {
    const char * paths[] = {
        "libcdsprpc.so",
        "/vendor/lib64/libcdsprpc.so",
        "/system/lib64/libcdsprpc.so",
    };
    void * lib = nullptr;
    for (const char * p : paths) {
        lib = dlopen(p, RTLD_NOW);
        if (lib) {
            printf("[bench] loaded %s\n", p);
            break;
        }
    }
    if (!lib) {
        fprintf(stderr, "[bench] dlopen(libcdsprpc.so) failed: %s\n", dlerror());
        return false;
    }
    p_rpcmem_alloc   = (rpcmem_alloc_pfn)   dlsym(lib, "rpcmem_alloc");
    p_rpcmem_alloc2  = (rpcmem_alloc2_pfn)  dlsym(lib, "rpcmem_alloc2");
    p_rpcmem_free    = (rpcmem_free_pfn)    dlsym(lib, "rpcmem_free");
    p_rpcmem_to_fd   = (rpcmem_to_fd_pfn)   dlsym(lib, "rpcmem_to_fd");
    p_fastrpc_mmap   = (fastrpc_mmap_pfn)   dlsym(lib, "fastrpc_mmap");
    p_fastrpc_munmap = (fastrpc_munmap_pfn) dlsym(lib, "fastrpc_munmap");
    p_rh64_open      = (rh64_open_pfn)      dlsym(lib, "remote_handle64_open");
    p_rh64_invoke    = (rh64_invoke_pfn)    dlsym(lib, "remote_handle64_invoke");
    p_rh64_close     = (rh64_close_pfn)     dlsym(lib, "remote_handle64_close");
    p_rsc            = (rsc_pfn)            dlsym(lib, "remote_session_control");
    return p_rpcmem_alloc && p_rpcmem_free && p_rpcmem_to_fd && p_rh64_open && p_rh64_invoke && p_rh64_close && p_rsc;
}

struct IonBuf {
    void * ptr    = nullptr;
    int    fd     = -1;
    size_t size   = 0;
    uint64 dsp_va = 0;
};

static bool alloc_ion(remote_handle64 h, size_t size, IonBuf & out) {
    out.size = size;
    out.ptr  = p_rpcmem_alloc2
             ? p_rpcmem_alloc2(RPCMEM_HEAP_ID_SYSTEM, RPCMEM_DEFAULT_FLAGS, size)
             : p_rpcmem_alloc(RPCMEM_HEAP_ID_SYSTEM, RPCMEM_DEFAULT_FLAGS, (int) size);
    if (!out.ptr) {
        fprintf(stderr, "[bench] rpcmem_alloc(%zu) failed\n", size);
        return false;
    }
    out.fd = p_rpcmem_to_fd(out.ptr);
    if (out.fd < 0) {
        fprintf(stderr, "[bench] rpcmem_to_fd failed\n");
        return false;
    }
    memset(out.ptr, 0x11, size);
    if (p_fastrpc_mmap) {
        int merr = p_fastrpc_mmap(CDSP_DOMAIN_ID, out.fd, out.ptr, 0, size, FASTRPC_MAP_FD);
        if (merr != 0) {
            fprintf(stderr, "[bench] fastrpc_mmap failed: 0x%x (continuing to HAP_mmap2)\n", merr);
        }
    }
    int err = lfm3_htp_iface_mmap_buf(h, out.fd, (uint64_t) size, &out.dsp_va);
    if (err != AEE_SUCCESS) {
        fprintf(stderr, "[bench] lfm3_htp_iface_mmap_buf(%zu) failed: 0x%x\n", size, err);
        return false;
    }
    return true;
}

static void free_ion(remote_handle64 h, IonBuf & b) {
    if (b.dsp_va) {
        lfm3_htp_iface_munmap_buf(h, b.dsp_va, (uint64_t) b.size);
        b.dsp_va = 0;
    }
    if (b.ptr) {
        if (p_fastrpc_munmap && b.fd >= 0) {
            p_fastrpc_munmap(CDSP_DOMAIN_ID, b.fd, b.ptr, b.size);
        }
        p_rpcmem_free(b.ptr);
        b.ptr = nullptr;
    }
}

// HTP_TYPE constants (matching ggml/htp-ops.h)
static constexpr uint32_t WTYPE_Q4_0 = 2;
static constexpr uint32_t WTYPE_Q6_K = 14;

int main(int argc, char ** argv) {
    (void) argc; (void) argv;
    if (!load_cdsprpc()) {
        return 1;
    }

    // Enable unsigned PD on CDSP
    {
        struct remote_rpc_control_unsigned_module u;
        u.domain = CDSP_DOMAIN_ID;
        u.enable = 1;
        int err = p_rsc(DSPRPC_CONTROL_UNSIGNED_MODULE, &u, sizeof(u));
        if (err != AEE_SUCCESS) {
            fprintf(stderr, "[bench] DSPRPC_CONTROL_UNSIGNED_MODULE failed: 0x%x\n", err);
            return 1;
        }
    }

    remote_handle64 h = 0;
    const char * uris[] = {
        "file:///liblfm3_htp_v79.so?lfm3_htp_iface_skel_handle_invoke&_modver=1.0&_dom=cdsp",
        "file:///data/local/tmp/lfm3_htp/liblfm3_htp_v79.so?lfm3_htp_iface_skel_handle_invoke&_modver=1.0&_dom=cdsp",
    };
    int err = AEE_EFAILED;
    for (const char * uri : uris) {
        err = lfm3_htp_iface_open(uri, &h);
        if (err == AEE_SUCCESS) {
            printf("[bench] opened DSP skel: %s\n", uri);
            break;
        }
        fprintf(stderr, "[bench] open(%s) -> 0x%x\n", uri, err);
    }
    if (err != AEE_SUCCESS) {
        return 1;
    }

    uint32 n_hvx = 0, n_hmx = 0;
    uint64 vtcm_sz = 0;
    err = lfm3_htp_iface_init(h, 0, 1, 0, 0, &n_hvx, &n_hmx, &vtcm_sz);
    if (err != AEE_SUCCESS) {
        fprintf(stderr, "[bench] init failed: 0x%x\n", err);
        lfm3_htp_iface_close(h);
        return 1;
    }
    printf("[bench] HTP0 ready: n_hvx=%u n_hmx=%u vtcm=%llu KB\n",
           n_hvx, n_hmx, (unsigned long long) (vtcm_sz / 1024));

    IonBuf weights, act, dst;
    const size_t W_BYTES = 384ULL * 1024 * 1024; // 384 MB (> 40x L2 cache)
    const size_t A_BYTES =   4ULL * 1024 * 1024;
    const size_t D_BYTES =  32ULL * 1024 * 1024;

    if (!alloc_ion(h, W_BYTES, weights) ||
        !alloc_ion(h, A_BYTES, act) ||
        !alloc_ion(h, D_BYTES, dst)) {
        lfm3_htp_iface_stop(h);
        lfm3_htp_iface_close(h);
        return 1;
    }

    // 1. Raw DMA bandwidth test
    {
        uint64 us = 0;
        const uint32_t iters = 5;
        err = lfm3_htp_iface_bench_dma(h, weights.dsp_va, W_BYTES, 2 * 1024 * 1024, iters, &us);
        if (err == AEE_SUCCESS && us > 0) {
            double gb = (double) W_BYTES * iters / 1e9;
            double sec = (double) us / 1e6;
            printf("\n[1] Raw HTP DMA (DRAM -> VTCM, 384 MB x %u): %.2f ms/pass => %.2f GB/s\n",
                   iters, (double) us / (iters * 1000.0), gb / sec);
        }
    }

    // 2. Microbenchmark individual LFM3 GEMM shapes (M=16 and M=32, F16 vs W8A8)
    printf("\n[2] Individual HMX GEMM Shapes (Q4_0 / Q6_K):\n");
    struct Shape { const char * name; uint32_t k, n, wtype, mode_f16, mode_w8a8; };
    const Shape shapes[] = {
        { "FFN gate+up GLU (2048->7680x2 Q4_0)", 2048,  7680, WTYPE_Q4_0, 2, 3 },
        { "FFN down        (7680->2048   Q4_0)", 7680,  2048, WTYPE_Q4_0, 0, 1 },
        { "ShortConv in    (2048->6144   Q4_0)", 2048,  6144, WTYPE_Q4_0, 0, 1 },
        { "lm_head 48k     (2048->48000  Q4_0)", 2048, 48000, WTYPE_Q4_0, 0, 1 },
        { "lm_head 48k     (2048->48000  Q6_K)", 2048, 48000, WTYPE_Q6_K, 0, 1 },
        { "lm_head 128k    (2048->128000 Q4_0)", 2048,128000, WTYPE_Q4_0, 0, 1 },
        { "lm_head 128k    (2048->128000 Q6_K)", 2048,128000, WTYPE_Q6_K, 0, 1 },
    };
    const uint64_t w2_va = weights.dsp_va + 64ULL * 1024 * 1024;
    for (uint32_t m : { 16u, 32u }) {
        printf("  --- M = %u ---\n", m);
        for (const auto & s : shapes) {
            uint64 us_f16 = 0, us_w8 = 0;
            const uint32_t iters = 10;
            int e1 = lfm3_htp_iface_bench_gemm(h, weights.dsp_va, w2_va, act.dsp_va, dst.dsp_va,
                                               s.k, s.n, m, s.wtype, s.mode_f16, iters, &us_f16);
            int e2 = lfm3_htp_iface_bench_gemm(h, weights.dsp_va, w2_va, act.dsp_va, dst.dsp_va,
                                               s.k, s.n, m, s.wtype, s.mode_w8a8, iters, &us_w8);
            printf("  %-38s | F16: %6.3f ms (%s) | W8A8: %6.3f ms (%s)\n",
                   s.name,
                   (double) us_f16 / (iters * 1000.0), e1 == 0 ? "ok" : "ERR",
                   (double) us_w8  / (iters * 1000.0), e2 == 0 ? "ok" : "ERR");
        }
    }

    // 3. Full LFM3-1.7B (24L) Verify + DFlash2 (5L) Draft + lm_head Cycle
    printf("\n[3] Full LFM3-1.7B (24L) Verify + DFlash2 (5L) Draft Cycle (Stage 0 Gate <= 45 ms):\n");
    struct CycleCfg {
        const char * label;
        uint32_t verify_m, draft_m, lm_v, lm_d, lm_wt, mode;
    };
    const CycleCfg cfgs[] = {
        { "M_v=16 M_d=16 | W8A8 | lm=128k/48k Q6_K", 16, 16, 128000, 48000, WTYPE_Q6_K, 1 },
        { "M_v=16 M_d=16 | W8A8 | lm=128k/48k Q4_0", 16, 16, 128000, 48000, WTYPE_Q4_0, 1 },
        { "M_v=16 M_d=16 | F16  | lm=128k/48k Q4_0", 16, 16, 128000, 48000, WTYPE_Q4_0, 0 },
        { "M_v=32 M_d=16 | W8A8 | lm=128k/48k Q6_K", 32, 16, 128000, 48000, WTYPE_Q6_K, 1 },
        { "M_v=32 M_d=16 | W8A8 | lm=128k/48k Q4_0", 32, 16, 128000, 48000, WTYPE_Q4_0, 1 },
        { "M_v=32 M_d=16 | F16  | lm=128k/48k Q4_0", 32, 16, 128000, 48000, WTYPE_Q4_0, 0 },
    };

    const uint32_t cycle_iters = 5;
    for (const auto & c : cfgs) {
        uint64 uv = 0, ud = 0, ulv = 0, uld = 0;
        err = lfm3_htp_iface_bench_cycle(
                h, weights.dsp_va, W_BYTES, act.dsp_va, dst.dsp_va,
                c.verify_m, c.draft_m, c.lm_v, c.lm_d, c.lm_wt, c.mode, cycle_iters,
                &uv, &ud, &ulv, &uld);
        if (err != AEE_SUCCESS) {
            printf("  %-42s | FAILED (0x%x)\n", c.label, err);
            continue;
        }
        double mv  = (double) uv  / (cycle_iters * 1000.0);
        double mlv = (double) ulv / (cycle_iters * 1000.0);
        double md  = (double) ud  / (cycle_iters * 1000.0);
        double mld = (double) uld / (cycle_iters * 1000.0);
        double tot = mv + mlv + md + mld;
        double tps55 = 5.5 / (tot / 1000.0);
        double tps62 = 6.2 / (tot / 1000.0);
        printf("  %-42s | vBody=%5.2f vLM=%4.2f dBody=%4.2f dLM=%4.2f | TOT=%5.2f ms | @5.5=%5.1f @6.2=%5.1f tok/s [%s]\n",
               c.label, mv, mlv, md, mld, tot, tps55, tps62,
               tot <= 45.0 ? "PASS" : "OVER");
    }

    free_ion(h, dst);
    free_ion(h, act);
    free_ion(h, weights);
    lfm3_htp_iface_stop(h);
    lfm3_htp_iface_close(h);
    return 0;
}
