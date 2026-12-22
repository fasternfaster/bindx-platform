#include <cstdio>
#include <cstdlib>
#include <cstdint>
#include <cstring>
#include <cmath>
#include <dlfcn.h>
#include <fcntl.h>
#include <sys/ioctl.h>
#include <sys/mman.h>
#include <sys/stat.h>
#include <unistd.h>
#include <linux/dma-buf.h>

#include <string>
#include <vector>
#include <unordered_map>
#include <thread>
#include <chrono>

#include "AEEStdDef.h"
#include "AEEStdErr.h"
#include "remote.h"
#include "rpcmem.h"
#include "domain.h"
#include "lfm3_htp_iface.h"
#include "lfm3_htp_types.h"

// --- dlopen wrapper for libcdsprpc.so ---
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
    const char * paths[] = { "libcdsprpc.so", "/vendor/lib64/libcdsprpc.so", "/system/lib64/libcdsprpc.so" };
    void * lib = nullptr;
    for (const char * p : paths) {
        if ((lib = dlopen(p, RTLD_NOW)) != nullptr) break;
    }
    if (!lib) { fprintf(stderr, "dlopen(libcdsprpc.so) failed: %s\n", dlerror()); return false; }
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
    uint8_t * ptr    = nullptr;
    int       fd     = -1;
    size_t    size   = 0;
    uint64    dsp_va = 0;
};

static bool alloc_ion(remote_handle64 h, size_t size, IonBuf & out) {
    out.size = size;
    out.ptr  = (uint8_t *) (p_rpcmem_alloc2
             ? p_rpcmem_alloc2(RPCMEM_HEAP_ID_SYSTEM, RPCMEM_DEFAULT_FLAGS, size)
             : p_rpcmem_alloc(RPCMEM_HEAP_ID_SYSTEM, RPCMEM_DEFAULT_FLAGS, (int) size));
    if (!out.ptr) { fprintf(stderr, "rpcmem_alloc(%zu) failed\n", size); return false; }
    out.fd = p_rpcmem_to_fd(out.ptr);
    if (out.fd < 0) return false;
    if (p_fastrpc_mmap) {
        p_fastrpc_mmap(CDSP_DOMAIN_ID, out.fd, out.ptr, 0, size, FASTRPC_MAP_FD);
    }
    int err = lfm3_htp_iface_mmap_buf(h, out.fd, (uint64) size, &out.dsp_va);
    if (err != AEE_SUCCESS) {
        fprintf(stderr, "mmap_buf(%zu) failed: 0x%x\n", size, err);
        return false;
    }
    return true;
}

static void sync_ion_to_dsp(const IonBuf & b) {
    if (b.fd < 0) return;
    struct dma_buf_sync s {};
    s.flags = DMA_BUF_SYNC_END | DMA_BUF_SYNC_WRITE;
    ioctl(b.fd, DMA_BUF_IOCTL_SYNC, &s);
}

static void free_ion(remote_handle64 h, IonBuf & b) {
    if (b.dsp_va) { lfm3_htp_iface_munmap_buf(h, b.dsp_va, (uint64) b.size); b.dsp_va = 0; }
    if (b.ptr) {
        if (p_fastrpc_munmap && b.fd >= 0) p_fastrpc_munmap(CDSP_DOMAIN_ID, b.fd, b.ptr, b.size);
        p_rpcmem_free(b.ptr);
        b.ptr = nullptr;
    }
}

// --- FP16 conversion helpers ---
static inline float fp16_to_fp32(uint16_t h) {
    __fp16 v;
    memcpy(&v, &h, 2);
    return (float) v;
}

static inline uint16_t fp32_to_fp16(float f) {
    __fp16 v = (__fp16) f;
    uint16_t h;
    memcpy(&h, &v, 2);
    return h;
}

// --- GGML quantization structs ---
#pragma pack(push, 1)
struct block_q4_0 {
    uint16_t d;
    uint8_t  qs[16];
};
struct block_q6_K {
    uint8_t  ql[128];
    uint8_t  qh[64];
    int8_t   scales[16];
    uint16_t d;
};
#pragma pack(pop)

static constexpr size_t TILE_SIZE_Q4_0 = 576;
static constexpr size_t TILE_SIZE_Q6_K = 896;

static inline size_t align_up(size_t x, size_t a) { return (x + a - 1) & ~(a - 1); }

static void repack_q4_0_to_tiled(const uint8_t * src_bytes, uint8_t * dst_bytes, uint32_t k, uint32_t n) {
    const block_q4_0 * src = (const block_q4_0 *) src_bytes;
    const uint32_t n_col_tiles = (n + 31) / 32;
    const uint32_t n_k_tiles   = (k + 31) / 32;
    const uint32_t row_stride  = k / 32;

    for (uint32_t ct = 0; ct < n_col_tiles; ++ct) {
        for (uint32_t kt = 0; kt < n_k_tiles; ++kt) {
            uint8_t * tile_dst = dst_bytes + ((size_t) ct * n_k_tiles + kt) * TILE_SIZE_Q4_0;
            uint16_t * scale_dst = (uint16_t *) (tile_dst + 512);
            for (uint32_t row = 0; row < 32; ++row) {
                const uint32_t r = ct * 32 + row;
                if (r < n && kt < row_stride) {
                    const block_q4_0 & b = src[(size_t) r * row_stride + kt];
                    const uint8_t * qs = b.qs;
                    for (int j = 0; j < 4; ++j) {
                        tile_dst[0 * 128 + row * 4 + j] = (uint8_t) (((qs[4 + j] & 0x0F) << 4) | (qs[0 + j] & 0x0F));
                        tile_dst[1 * 128 + row * 4 + j] = (uint8_t) (((qs[12 + j] & 0x0F) << 4) | (qs[8 + j] & 0x0F));
                        tile_dst[2 * 128 + row * 4 + j] = (uint8_t) ((qs[4 + j] & 0xF0) | (qs[0 + j] >> 4));
                        tile_dst[3 * 128 + row * 4 + j] = (uint8_t) ((qs[12 + j] & 0xF0) | (qs[8 + j] >> 4));
                    }
                    scale_dst[row] = b.d;
                } else {
                    for (int i = 0; i < 4; ++i) memset(tile_dst + i * 128 + row * 4, 0x88, 4);
                    scale_dst[row] = 0;
                }
            }
        }
    }
}

static inline uint8_t q6_k_get_quant(const block_q6_K * b, int e) {
    const int c = e / 128;
    const int w = e % 128;
    const int g = w / 32;
    const int l = w % 32;
    const uint8_t * ql = b->ql + c * 64;
    const uint8_t * qh = b->qh + c * 32;
    uint8_t lo, hi;
    switch (g) {
        case 0:  lo = ql[l]      & 0xF; hi = (qh[l] >> 0) & 3; break;
        case 1:  lo = ql[l + 32] & 0xF; hi = (qh[l] >> 2) & 3; break;
        case 2:  lo = ql[l]      >> 4;  hi = (qh[l] >> 4) & 3; break;
        default: lo = ql[l + 32] >> 4;  hi = (qh[l] >> 6) & 3; break;
    }
    return (uint8_t) (lo | (hi << 4));
}

static void repack_q6_k_to_tiled_parallel(const uint8_t * src_bytes, uint8_t * dst_bytes, uint32_t k, uint32_t n) {
    const block_q6_K * src = (const block_q6_K *) src_bytes;
    const uint32_t n_col_tiles = (n + 31) / 32;
    const uint32_t n_sb        = k / 256;
    const uint32_t n_k_tiles   = n_sb * 8;

    const unsigned n_threads = 6;
    std::vector<std::thread> pool;
    for (unsigned tid = 0; tid < n_threads; ++tid) {
        pool.emplace_back([&, tid]() {
            const uint32_t ct0 = (n_col_tiles * tid) / n_threads;
            const uint32_t ct1 = (n_col_tiles * (tid + 1)) / n_threads;
            for (uint32_t ct = ct0; ct < ct1; ++ct) {
                for (uint32_t sb = 0; sb < n_sb; ++sb) {
                    for (uint32_t kt_local = 0; kt_local < 8; ++kt_local) {
                        uint8_t * tile = dst_bytes + ((size_t) ct * n_k_tiles + sb * 8 + kt_local) * TILE_SIZE_Q6_K;
                        memset(tile, 0, TILE_SIZE_Q6_K);
                        uint8_t * lo_pl = tile;
                        uint8_t * hi_pl = tile + 512;
                        uint16_t * sc_pl = (uint16_t *) (tile + 768);

                        for (uint32_t row = 0; row < 32; ++row) {
                            const uint32_t r = ct * 32 + row;
                            if (r >= n) continue;
                            const block_q6_K * b = &src[(size_t) r * n_sb + sb];
                            const float d = fp16_to_fp32(b->d);
                            for (int lk = 0; lk < 32; ++lk) {
                                const uint8_t q6 = q6_k_get_quant(b, (int) (kt_local * 32 + lk));
                                const int g   = lk >> 2;
                                const int pos = (int) row * 4 + (lk & 3);
                                lo_pl[(g >> 1) * 128 + pos] |= (uint8_t) ((q6 & 0xF) << ((g & 1) * 4));
                                hi_pl[(g >> 2) * 128 + pos] |= (uint8_t) ((q6 >> 4) << ((g & 3) * 2));
                            }
                            for (int sub = 0; sub < 2; ++sub) {
                                sc_pl[sub * 32 + row] = fp32_to_fp16(d * (float) b->scales[kt_local * 2 + sub]);
                            }
                        }
                    }
                }
            }
        });
    }
    for (auto & th : pool) th.join();
}

static void dequant_q4_0_to_f32(const uint8_t * src_bytes, float * dst, uint32_t k, uint32_t n) {
    const block_q4_0 * src = (const block_q4_0 *) src_bytes;
    const uint32_t nb = k / 32;
    for (uint32_t r = 0; r < n; ++r) {
        for (uint32_t b = 0; b < nb; ++b) {
            const block_q4_0 & blk = src[(size_t) r * nb + b];
            const float d = fp16_to_fp32(blk.d);
            float * y = dst + (size_t) r * k + b * 32;
            for (int j = 0; j < 16; ++j) {
                y[j]      = d * ((int) (blk.qs[j] & 0x0F) - 8);
                y[j + 16] = d * ((int) (blk.qs[j] >> 4)   - 8);
            }
        }
    }
}

// --- Minimal GGUF v3 Reader ---
struct GgufTensor {
    std::string name;
    uint32_t    ndims = 0;
    uint64_t    dims[4] = {1, 1, 1, 1};
    uint32_t    type = 0;
    uint64_t    offset = 0;
};

struct GgufFile {
    int fd = -1;
    const uint8_t * base = nullptr;
    size_t file_size = 0;
    size_t data_offset = 0;
    std::unordered_map<std::string, GgufTensor> tensors;
    std::vector<std::string> vocab;
    uint32_t n_layer = 24, n_embd = 2048, n_ff = 7680, n_head = 16, n_swa = 256, l_cache = 7;
    float rms_eps = 1e-5f, rope_base = 1000000.0f, rope_base_swa = 10000.0f;
    std::vector<uint32_t> head_count_kv;
    std::vector<uint32_t> swa_pattern;

    bool open(const char * path) {
        fd = ::open(path, O_RDONLY);
        if (fd < 0) { perror("open gguf"); return false; }
        struct stat st;
        fstat(fd, &st);
        file_size = (size_t) st.st_size;
        base = (const uint8_t *) mmap(nullptr, file_size, PROT_READ, MAP_PRIVATE, fd, 0);
        if (base == MAP_FAILED) { perror("mmap gguf"); base = nullptr; return false; }

        size_t pos = 0;
        auto rd = [&](void * dst, size_t n) { memcpy(dst, base + pos, n); pos += n; };
        auto r32 = [&]() { uint32_t v; rd(&v, 4); return v; };
        auto r64 = [&]() { uint64_t v; rd(&v, 8); return v; };
        auto rf32 = [&]() { float v; rd(&v, 4); return v; };
        auto rstr = [&]() {
            uint64_t n = r64();
            std::string s((const char *) (base + pos), (size_t) n);
            pos += (size_t) n;
            return s;
        };

        if (memcmp(base, "GGUF", 4) != 0) return false;
        pos = 4;
        uint32_t ver = r32();
        uint64_t n_tensors = r64();
        uint64_t n_kv = r64();
        (void) ver;

        auto skip_val = [&](auto & self, uint32_t vt) -> void {
            switch (vt) {
                case 0: case 1: case 7: pos += 1; break;
                case 2: case 3: pos += 2; break;
                case 4: case 5: case 6: pos += 4; break;
                case 8: { uint64_t n = r64(); pos += (size_t) n; break; }
                case 9: { uint32_t et = r32(); uint64_t n = r64(); for (uint64_t i = 0; i < n; ++i) self(self, et); break; }
                case 10: case 11: case 12: pos += 8; break;
            }
        };

        for (uint64_t i = 0; i < n_kv; ++i) {
            std::string k = rstr();
            uint32_t vt = r32();
            if (k == "lfm3.block_count") n_layer = r32();
            else if (k == "lfm3.embedding_length") n_embd = r32();
            else if (k == "lfm3.feed_forward_length") n_ff = r32();
            else if (k == "lfm3.attention.head_count") n_head = r32();
            else if (k == "lfm3.attention.sliding_window") n_swa = r32();
            else if (k == "lfm3.shortconv.l_cache") l_cache = r32();
            else if (k == "lfm3.attention.layer_norm_rms_epsilon") rms_eps = rf32();
            else if (k == "lfm3.rope.freq_base") rope_base = rf32();
            else if (k == "lfm3.rope.freq_base_swa") rope_base_swa = rf32();
            else if (k == "lfm3.attention.head_count_kv") {
                uint32_t et = r32(); uint64_t n = r64(); (void) et;
                head_count_kv.resize((size_t) n);
                for (uint64_t j = 0; j < n; ++j) head_count_kv[j] = r32();
            } else if (k == "lfm3.attention.sliding_window_pattern") {
                uint32_t et = r32(); uint64_t n = r64(); (void) et;
                swa_pattern.resize((size_t) n);
                for (uint64_t j = 0; j < n; ++j) { uint8_t b = 0; rd(&b, 1); swa_pattern[j] = b; }
            } else if (k == "tokenizer.ggml.tokens") {
                uint32_t et = r32(); uint64_t n = r64(); (void) et;
                vocab.resize((size_t) n);
                for (uint64_t j = 0; j < n; ++j) vocab[j] = rstr();
            } else {
                skip_val(skip_val, vt);
            }
        }

        for (uint64_t i = 0; i < n_tensors; ++i) {
            GgufTensor t;
            t.name = rstr();
            t.ndims = r32();
            for (uint32_t d = 0; d < t.ndims; ++d) t.dims[d] = r64();
            t.type = r32();
            t.offset = r64();
            tensors[t.name] = t;
        }
        data_offset = align_up(pos, 32);
        return true;
    }

    const uint8_t * tensor_data(const std::string & name) const {
        auto it = tensors.find(name);
        if (it == tensors.end()) {
            fprintf(stderr, "Missing GGUF tensor: %s\n", name.c_str());
            return nullptr;
        }
        return base + data_offset + it->second.offset;
    }

    ~GgufFile() {
        if (base) munmap((void *) base, file_size);
        if (fd >= 0) ::close(fd);
    }
};

static size_t q4_tiled_bytes(uint32_t k, uint32_t n) {
    return align_up((size_t) ((n + 31) / 32) * ((k + 31) / 32) * TILE_SIZE_Q4_0, 4096);
}

static size_t q6k_tiled_bytes(uint32_t k, uint32_t n) {
    return align_up((size_t) ((n + 31) / 32) * (k / 32) * TILE_SIZE_Q6_K, 4096);
}

int main(int argc, char ** argv) {
    const char * model_path = (argc > 1) ? argv[1]
        : "/sdcard/Documents/LLM Models/LiquidAI/LFM3-1.7B-GGUF/LFM3-1.7B-QAD-Q4_0.gguf";
    const int gen_tokens = (argc > 2) ? atoi(argv[2]) : 64;
    const bool use_f16   = (argc > 3) ? (atoi(argv[3]) != 0) : false;

    auto t_start = std::chrono::steady_clock::now();
    GgufFile gguf;
    if (!gguf.open(model_path)) return 1;
    printf("[stage1] opened GGUF: %u layers, H=%u, FFN=%u, vocab=%zu\n",
           gguf.n_layer, gguf.n_embd, gguf.n_ff, gguf.vocab.size());

    if (!load_cdsprpc()) return 1;
    {
        struct remote_rpc_control_unsigned_module u;
        u.domain = CDSP_DOMAIN_ID;
        u.enable = 1;
        if (p_rsc(DSPRPC_CONTROL_UNSIGNED_MODULE, &u, sizeof(u)) != AEE_SUCCESS) return 1;
    }

    remote_handle64 h = 0;
    const char * uri = "file:///liblfm3_htp_v79.so?lfm3_htp_iface_skel_handle_invoke&_modver=1.0&_dom=cdsp";
    if (lfm3_htp_iface_open(uri, &h) != AEE_SUCCESS) {
        fprintf(stderr, "[stage1] open failed\n");
        return 1;
    }

    uint32 n_hvx = 0, n_hmx = 0;
    uint64 vtcm_sz = 0;
    if (lfm3_htp_iface_init(h, 0, 1, 0, 0, &n_hvx, &n_hmx, &vtcm_sz) != AEE_SUCCESS) return 1;
    printf("[stage1] HTP0 ready: n_hvx=%u n_hmx=%u vtcm=%llu KB\n", n_hvx, n_hmx, (unsigned long long) (vtcm_sz / 1024));

    const uint32_t H = gguf.n_embd;
    const uint32_t FFN = gguf.n_ff;
    const uint32_t V = (uint32_t) gguf.vocab.size();
    const uint32_t MAX_SEQ = 2048;

    // Allocate ION arenas:
    // 1. body_weights (~860 MB: 24L tiled Q4_0 + F32 norms + conv + attn_gate)
    // 2. lm_head_tiled (~240 MB: tiled Q6_K)
    // 3. tok_embd_raw (~215 MB: raw Q6_K)
    // 4. state_buf (~64 MB: FP16 KV cache + F32 conv state + 32 MB scratch)
    IonBuf body_buf, lm_buf, embd_buf, state_buf;
    const size_t BODY_CAP  = 900ULL * 1024 * 1024;
    const size_t LM_CAP    = q6k_tiled_bytes(H, V);
    const size_t EMBD_CAP  = align_up((size_t) V * (H / 256) * sizeof(block_q6_K), 4096);
    const size_t KV_BYTES  = align_up(11ULL * 2 * MAX_SEQ * 4 * 128 * 2, 4096);
    const size_t CONV_BYTES= align_up(13ULL * H * (gguf.l_cache - 1) * 4, 4096);
    const size_t SCR_BYTES = 32ULL * 1024 * 1024;

    if (!alloc_ion(h, BODY_CAP, body_buf) ||
        !alloc_ion(h, LM_CAP, lm_buf) ||
        !alloc_ion(h, EMBD_CAP, embd_buf) ||
        !alloc_ion(h, KV_BYTES + CONV_BYTES + SCR_BYTES, state_buf)) {
        return 1;
    }

    struct lfm3_model_desc desc;
    memset(&desc, 0, sizeof(desc));
    desc.n_layer            = gguf.n_layer;
    desc.n_embd             = H;
    desc.n_ff               = FFN;
    desc.n_vocab            = V;
    desc.n_head             = gguf.n_head;
    desc.n_head_kv          = 4;
    desc.head_dim           = 128;
    desc.n_swa              = gguf.n_swa;
    desc.l_cache            = gguf.l_cache;
    desc.max_seq_len        = MAX_SEQ;
    desc.rms_eps            = gguf.rms_eps;
    desc.rope_freq_base     = gguf.rope_base;
    desc.rope_freq_base_swa = gguf.rope_base_swa;
    desc.lm_head_wtype      = 14; // HTP_TYPE_Q6_K

    // Copy raw token_embd & repack tiled lm_head
    const uint8_t * raw_embd = gguf.tensor_data("token_embd.weight");
    memcpy(embd_buf.ptr, raw_embd, (size_t) V * (H / 256) * sizeof(block_q6_K));
    desc.va_tok_embd_raw  = embd_buf.dsp_va;
    printf("[stage1] repacking lm_head (128k x 2048 Q6_K)...\n");
    repack_q6_k_to_tiled_parallel(raw_embd, lm_buf.ptr, H, V);
    desc.va_lm_head_tiled = lm_buf.dsp_va;

    // Helper to allocate from body_buf
    size_t body_off = 0;
    auto body_alloc = [&](size_t sz, uint64_t & va_out) -> uint8_t * {
        sz = align_up(sz, 4096);
        if (body_off + sz > BODY_CAP) { fprintf(stderr, "body_buf overflow!\n"); exit(1); }
        uint8_t * p = body_buf.ptr + body_off;
        va_out = body_buf.dsp_va + body_off;
        body_off += sz;
        return p;
    };
    auto copy_f32 = [&](const std::string & name, size_t n_elems, uint64_t & va_out) {
        uint8_t * p = body_alloc(n_elems * sizeof(float), va_out);
        memcpy(p, gguf.tensor_data(name), n_elems * sizeof(float));
    };

    copy_f32("output_norm.weight", H, desc.va_output_norm);
    copy_f32("rope_freqs.weight", 64, desc.va_rope_freqs);

    // Pre-assign layer offsets and repack 24 layers in parallel
    struct LayerTask {
        uint32_t il;
        uint8_t * p_gate; uint8_t * p_up; uint8_t * p_down;
        uint8_t * p_sc_in; uint8_t * p_sc_out;
        uint8_t * p_qkv; uint8_t * p_attn_out; float * p_attn_gate;
    };
    std::vector<LayerTask> tasks(desc.n_layer);

    uint32_t attn_idx = 0, conv_idx = 0;
    for (uint32_t il = 0; il < desc.n_layer; ++il) {
        auto & L = desc.layers[il];
        auto & T = tasks[il];
        T.il = il;
        L.is_attn = (gguf.head_count_kv[il] > 0) ? 1 : 0;
        L.is_swa  = gguf.swa_pattern[il];
        if (L.is_attn) L.attn_idx = attn_idx++;
        else           L.conv_idx = conv_idx++;

        std::string pfx = "blk." + std::to_string(il) + ".";
        copy_f32(pfx + "attn_norm.weight",           H, L.va_attn_norm);
        copy_f32(pfx + "post_attention_norm.weight", H, L.va_post_attn_norm);
        copy_f32(pfx + "ffn_norm.weight",            H, L.va_ffn_norm);
        copy_f32(pfx + "post_ffw_norm.weight",       H, L.va_post_ffn_norm);

        T.p_gate = body_alloc(q4_tiled_bytes(H, FFN), L.va_ffn_gate);
        T.p_up   = body_alloc(q4_tiled_bytes(H, FFN), L.va_ffn_up);
        T.p_down = body_alloc(q4_tiled_bytes(FFN, H), L.va_ffn_down);

        if (!L.is_attn) {
            copy_f32(pfx + "shortconv.conv.weight", (size_t) desc.l_cache * H, L.va_sc_conv);
            T.p_sc_in  = body_alloc(q4_tiled_bytes(H, 3 * H), L.va_sc_in_proj);
            T.p_sc_out = body_alloc(q4_tiled_bytes(H, H),     L.va_sc_out_proj);
        } else {
            copy_f32(pfx + "attn_q_norm.weight", 128, L.va_q_norm);
            copy_f32(pfx + "attn_k_norm.weight", 128, L.va_k_norm);
            T.p_qkv       = body_alloc(q4_tiled_bytes(H, H + 1024), L.va_qkv);
            T.p_attn_out  = body_alloc(q4_tiled_bytes(H, H),        L.va_attn_out);
            T.p_attn_gate = (float *) body_alloc(16 * H * sizeof(float), L.va_attn_gate);
        }
    }
    desc.n_attn_layers = attn_idx;
    desc.n_conv_layers = conv_idx;

    printf("[stage1] repacking 24 layers Q4_0 weights (%.1f MB)...\n", (double) body_off / (1024.0 * 1024.0));
    {
        std::vector<std::thread> pool;
        const unsigned nt = 6;
        for (unsigned tid = 0; tid < nt; ++tid) {
            pool.emplace_back([&, tid]() {
                for (uint32_t il = tid; il < desc.n_layer; il += nt) {
                    const auto & L = desc.layers[il];
                    const auto & T = tasks[il];
                    std::string pfx = "blk." + std::to_string(il) + ".";
                    repack_q4_0_to_tiled(gguf.tensor_data(pfx + "ffn_gate.weight"), T.p_gate, H, FFN);
                    repack_q4_0_to_tiled(gguf.tensor_data(pfx + "ffn_up.weight"),   T.p_up,   H, FFN);
                    repack_q4_0_to_tiled(gguf.tensor_data(pfx + "ffn_down.weight"), T.p_down, FFN, H);
                    if (!L.is_attn) {
                        repack_q4_0_to_tiled(gguf.tensor_data(pfx + "shortconv.in_proj.weight"),  T.p_sc_in,  H, 3 * H);
                        repack_q4_0_to_tiled(gguf.tensor_data(pfx + "shortconv.out_proj.weight"), T.p_sc_out, H, H);
                    } else {
                        // Fuse Q (2048) + K (512) + V (512) along col-tiles!
                        const size_t sz_q = q4_tiled_bytes(H, H);
                        const size_t sz_k = q4_tiled_bytes(H, 512);
                        // Note: q4_tiled_bytes rounds up to 4096; exact tiled size without 4096 pad:
                        const size_t exact_q = (size_t) (H / 32)   * (H / 32) * TILE_SIZE_Q4_0;
                        const size_t exact_k = (size_t) (512 / 32) * (H / 32) * TILE_SIZE_Q4_0;
                        (void) sz_q; (void) sz_k;
                        repack_q4_0_to_tiled(gguf.tensor_data(pfx + "attn_q.weight"), T.p_qkv,                   H, H);
                        repack_q4_0_to_tiled(gguf.tensor_data(pfx + "attn_k.weight"), T.p_qkv + exact_q,         H, 512);
                        repack_q4_0_to_tiled(gguf.tensor_data(pfx + "attn_v.weight"), T.p_qkv + exact_q + exact_k, H, 512);
                        repack_q4_0_to_tiled(gguf.tensor_data(pfx + "attn_output.weight"), T.p_attn_out, H, H);
                        dequant_q4_0_to_f32 (gguf.tensor_data(pfx + "attn_gate.weight"),   T.p_attn_gate, H, 16);
                    }
                }
            });
        }
        for (auto & th : pool) th.join();
    }

    desc.va_kv_cache   = state_buf.dsp_va;
    desc.va_conv_state = state_buf.dsp_va + KV_BYTES;
    desc.va_scratch    = state_buf.dsp_va + KV_BYTES + CONV_BYTES;

    sync_ion_to_dsp(body_buf);
    sync_ion_to_dsp(lm_buf);
    sync_ion_to_dsp(embd_buf);
    sync_ion_to_dsp(state_buf);

    auto t_loaded = std::chrono::steady_clock::now();
    printf("[stage1] weights repacked in %.2f s\n",
           std::chrono::duration<double>(t_loaded - t_start).count());

    if (lfm3_htp_iface_load_model(h, (const uint8 *) &desc, (int) sizeof(desc)) != AEE_SUCCESS) {
        fprintf(stderr, "[stage1] load_model failed\n");
        return 1;
    }

    // Simple test prompt: BOS (124894) + "The capital of France is"
    auto find_tok = [&](const std::string & s) -> int32_t {
        for (size_t i = 0; i < gguf.vocab.size(); ++i) {
            if (gguf.vocab[i] == s) return (int32_t) i;
        }
        return -1;
    };
    std::vector<int32> prompt;
    prompt.push_back(124894); // <|startoftext|>
    const char * words[] = { "The", "Ġcapital", "Ġof", "ĠFrance", "Ġis" };
    for (const char * w : words) {
        int32_t id = find_tok(w);
        if (id >= 0) prompt.push_back(id);
    }
    printf("[stage1] prompt (%zu tokens):", prompt.size());
    for (int32 t : prompt) printf(" %d", t);
    printf("\n");

    // Test A: Prefill 1 token at a time (M=1) to isolate M=1 vs M>1
    const uint32 flags = use_f16 ? LFM3_FWD_FLAG_USE_F16_HMX : 0;
    int32 next_tok = -1;
    float max_logit = 0.0f;
    uint64 prefill_us = 0;
    for (size_t i = 0; i < prompt.size(); ++i) {
        uint64 step_us = 0;
        uint32 f = flags | ((i + 1 < prompt.size()) ? LFM3_FWD_FLAG_NO_LOGITS : 0u);
        if (lfm3_htp_iface_forward_tokens(h, &prompt[i], 1, (int32) i, f, &next_tok, &max_logit, &step_us) != AEE_SUCCESS) {
            fprintf(stderr, "[stage1] prefill M=1 failed at %zu\n", i);
            return 1;
        }
        prefill_us += step_us;
    }
    printf("[stage1] prefill (M=1 x %zu) in %.2f ms -> first tok=%d (%s) (logit=%.3f)\n",
           prompt.size(), (double) prefill_us / 1000.0, next_tok,
           (next_tok >= 0 && (size_t) next_tok < gguf.vocab.size()) ? gguf.vocab[next_tok].c_str() : "?",
           max_logit);

    // Reset and Test B: Batched prefill (M = prompt.size())
    lfm3_htp_iface_reset_state(h);
    prefill_us = 0;
    if (lfm3_htp_iface_forward_tokens(h, prompt.data(), (int) prompt.size(), 0, flags, &next_tok, &max_logit, &prefill_us) != AEE_SUCCESS) {
        fprintf(stderr, "[stage1] prefill failed\n");
        return 1;
    }
    printf("[stage1] prefill (M=%zu batch) in %.2f ms -> first tok=%d (%s) (logit=%.3f)\n",
           prompt.size(), (double) prefill_us / 1000.0, next_tok,
           (next_tok >= 0 && (size_t) next_tok < gguf.vocab.size()) ? gguf.vocab[next_tok].c_str() : "?",
           max_logit);

    std::vector<int32> generated;
    generated.push_back(next_tok);
    uint64 total_decode_us = 0;
    int32 pos = (int32) prompt.size();

    for (int step = 1; step < gen_tokens; ++step) {
        int32 cur_tok = next_tok;
        uint64 step_us = 0;
        if (lfm3_htp_iface_forward_tokens(h, &cur_tok, 1, pos, flags, &next_tok, &max_logit, &step_us) != AEE_SUCCESS) {
            fprintf(stderr, "[stage1] decode step %d failed\n", step);
            break;
        }
        generated.push_back(next_tok);
        total_decode_us += step_us;
        pos++;
    }

    double decode_ms = (double) total_decode_us / 1000.0;
    double ms_per_tok = decode_ms / (double) (generated.size() - 1);
    printf("\n[stage1] Plain Decode (%s): %zu tokens in %.1f ms => %.2f ms/tok (%.2f tok/s)\n",
           use_f16 ? "HMX-F16" : "HMX-W8A8",
           generated.size() - 1, decode_ms, ms_per_tok, 1000.0 / ms_per_tok);

    printf("[stage1] Token IDs:");
    for (int32 t : generated) printf(" %d", t);
    printf("\n[stage1] Text: ");
    for (int32 t : generated) {
        if (t >= 0 && (size_t) t < gguf.vocab.size()) {
            std::string piece = gguf.vocab[t];
            // Replace GPT-2 BPE Ġ (0xC4 0xA0) with space and Ċ (0xC4 0x8A) with newline
            for (size_t i = 0; i < piece.size(); ++i) {
                if ((uint8_t) piece[i] == 0xC4 && i + 1 < piece.size() && (uint8_t) piece[i + 1] == 0xA0) {
                    putchar(' '); ++i;
                } else if ((uint8_t) piece[i] == 0xC4 && i + 1 < piece.size() && (uint8_t) piece[i + 1] == 0x8A) {
                    putchar('\n'); ++i;
                } else {
                    putchar(piece[i]);
                }
            }
        }
    }
    printf("\n");

    free_ion(h, state_buf);
    free_ion(h, embd_buf);
    free_ion(h, lm_buf);
    free_ion(h, body_buf);
    lfm3_htp_iface_stop(h);
    lfm3_htp_iface_close(h);
    return 0;
}
