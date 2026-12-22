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
#include "lfm3_d2t_48k.h"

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

static inline float fp16_to_fp32(uint16_t h) { __fp16 v; memcpy(&v, &h, 2); return (float) v; }
static inline uint16_t fp32_to_fp16(float f) { __fp16 v = (__fp16) f; uint16_t h; memcpy(&h, &v, 2); return h; }

#pragma pack(push, 1)
struct block_q4_0 { uint16_t d; uint8_t qs[16]; };
struct block_q8_0 { uint16_t d; int8_t  qs[32]; };
struct block_q6_K { uint8_t ql[128]; uint8_t qh[64]; int8_t scales[16]; uint16_t d; };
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
    const int c = e / 128, w = e % 128, g = w / 32, l = w % 32;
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
    const uint32_t n_sb = k / 256, n_k_tiles = n_sb * 8;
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
                        uint8_t * lo_pl = tile, * hi_pl = tile + 512;
                        uint16_t * sc_pl = (uint16_t *) (tile + 768);
                        for (uint32_t row = 0; row < 32; ++row) {
                            const uint32_t r = ct * 32 + row;
                            if (r >= n) continue;
                            const block_q6_K * b = &src[(size_t) r * n_sb + sb];
                            const float d = fp16_to_fp32(b->d);
                            for (int lk = 0; lk < 32; ++lk) {
                                const uint8_t q6 = q6_k_get_quant(b, (int) (kt_local * 32 + lk));
                                const int g = lk >> 2, pos = (int) row * 4 + (lk & 3);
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

static void quantize_q6k_rows_to_q4_0_tiled_parallel(
        const uint8_t * raw_q6k,
        const int32_t * d2t,
        uint32_t n_rows,
        uint32_t k,
        uint8_t * dst_tiled) {
    const block_q6_K * src = (const block_q6_K *) raw_q6k;
    const uint32_t n_col_tiles = (n_rows + 31) / 32;
    const uint32_t n_k_tiles   = k / 32;
    const uint32_t n_sb        = k / 256;

    std::vector<std::thread> pool;
    const unsigned nt = 6;
    for (unsigned tid = 0; tid < nt; ++tid) {
        pool.emplace_back([&, tid]() {
            const uint32_t ct0 = (n_col_tiles * tid) / nt;
            const uint32_t ct1 = (n_col_tiles * (tid + 1)) / nt;
            float row_f32[2048];
            block_q4_0 row_q4[64];
            for (uint32_t ct = ct0; ct < ct1; ++ct) {
                for (uint32_t row = 0; row < 32; ++row) {
                    const uint32_t dr = ct * 32 + row;
                    if (dr < n_rows) {
                        const uint32_t tr = d2t ? (uint32_t) d2t[dr] : dr;
                        // Dequantize Q6_K row -> F32
                        for (uint32_t sb = 0; sb < n_sb; ++sb) {
                            const block_q6_K * b = &src[(size_t) tr * n_sb + sb];
                            const float d = fp16_to_fp32(b->d);
                            for (int e = 0; e < 256; ++e) {
                                int q = (int) q6_k_get_quant(b, e) - 32;
                                row_f32[sb * 256 + e] = d * (float) b->scales[e / 16] * (float) q;
                            }
                        }
                        // Quantize F32 -> Q4_0 blocks and pack directly into HMX tile layout
                        for (uint32_t kt = 0; kt < n_k_tiles; ++kt) {
                            const float * x = row_f32 + kt * 32;
                            float amax = 0.0f, vmax = 0.0f;
                            for (int j = 0; j < 32; ++j) {
                                float av = fabsf(x[j]);
                                if (av > amax) { amax = av; vmax = x[j]; }
                            }
                            const float d = vmax / -8.0f;
                            const float id = (d != 0.0f) ? (1.0f / d) : 0.0f;
                            row_q4[kt].d = fp32_to_fp16(d);
                            for (int j = 0; j < 16; ++j) {
                                int xi0 = (int) (x[j]      * id + 8.5f);
                                int xi1 = (int) (x[j + 16] * id + 8.5f);
                                xi0 = xi0 < 0 ? 0 : (xi0 > 15 ? 15 : xi0);
                                xi1 = xi1 < 0 ? 0 : (xi1 > 15 ? 15 : xi1);
                                row_q4[kt].qs[j] = (uint8_t) (xi0 | (xi1 << 4));
                            }
                            uint8_t * tile_dst = dst_tiled + ((size_t) ct * n_k_tiles + kt) * TILE_SIZE_Q4_0;
                            uint16_t * scale_dst = (uint16_t *) (tile_dst + 512);
                            const uint8_t * qs = row_q4[kt].qs;
                            for (int j = 0; j < 4; ++j) {
                                tile_dst[0 * 128 + row * 4 + j] = (uint8_t) (((qs[4 + j] & 0x0F) << 4) | (qs[0 + j] & 0x0F));
                                tile_dst[1 * 128 + row * 4 + j] = (uint8_t) (((qs[12 + j] & 0x0F) << 4) | (qs[8 + j] & 0x0F));
                                tile_dst[2 * 128 + row * 4 + j] = (uint8_t) ((qs[4 + j] & 0xF0) | (qs[0 + j] >> 4));
                                tile_dst[3 * 128 + row * 4 + j] = (uint8_t) ((qs[12 + j] & 0xF0) | (qs[8 + j] >> 4));
                            }
                            scale_dst[row] = row_q4[kt].d;
                        }
                    } else {
                        for (uint32_t kt = 0; kt < n_k_tiles; ++kt) {
                            uint8_t * tile_dst = dst_tiled + ((size_t) ct * n_k_tiles + kt) * TILE_SIZE_Q4_0;
                            uint16_t * scale_dst = (uint16_t *) (tile_dst + 512);
                            for (int i = 0; i < 4; ++i) memset(tile_dst + i * 128 + row * 4, 0x88, 4);
                            scale_dst[row] = 0;
                        }
                    }
                }
            }
        });
    }
    for (auto & th : pool) th.join();
}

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
    size_t file_size = 0, data_offset = 0;
    std::unordered_map<std::string, GgufTensor> tensors;
    std::vector<std::string> vocab;
    std::unordered_map<std::string, uint32_t> u32_kv;
    std::unordered_map<std::string, float>    f32_kv;
    std::unordered_map<std::string, std::vector<uint32_t>> arr_u32;

    bool open(const char * path, bool read_vocab = false) {
        fd = ::open(path, O_RDONLY);
        if (fd < 0) { perror(path); return false; }
        struct stat st; fstat(fd, &st);
        file_size = (size_t) st.st_size;
        base = (const uint8_t *) mmap(nullptr, file_size, PROT_READ, MAP_PRIVATE, fd, 0);
        if (base == MAP_FAILED) { base = nullptr; return false; }

        size_t pos = 0;
        auto rd   = [&](void * dst, size_t n) { memcpy(dst, base + pos, n); pos += n; };
        auto r32  = [&]() { uint32_t v; rd(&v, 4); return v; };
        auto r64  = [&]() { uint64_t v; rd(&v, 8); return v; };
        auto rf32 = [&]() { float v; rd(&v, 4); return v; };
        auto rstr = [&]() { uint64_t n = r64(); std::string s((const char *)(base + pos), (size_t) n); pos += (size_t) n; return s; };

        if (memcmp(base, "GGUF", 4) != 0) return false;
        pos = 4; r32();
        uint64_t n_tensors = r64(), n_kv = r64();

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
            if (vt == 4 || vt == 5) u32_kv[k] = r32();
            else if (vt == 6) f32_kv[k] = rf32();
            else if (k == "tokenizer.ggml.tokens" && read_vocab) {
                uint32_t et = r32(); uint64_t n = r64(); (void) et;
                vocab.resize((size_t) n);
                for (uint64_t j = 0; j < n; ++j) vocab[j] = rstr();
            } else if (k == "lfm3.attention.head_count_kv" || k == "dflash.target_layers") {
                uint32_t et = r32(); uint64_t n = r64(); (void) et;
                auto & v = arr_u32[k]; v.resize((size_t) n);
                for (uint64_t j = 0; j < n; ++j) v[j] = r32();
            } else if (k == "lfm3.attention.sliding_window_pattern") {
                uint32_t et = r32(); uint64_t n = r64(); (void) et;
                auto & v = arr_u32[k]; v.resize((size_t) n);
                for (uint64_t j = 0; j < n; ++j) { uint8_t b = 0; rd(&b, 1); v[j] = b; }
            } else {
                skip_val(skip_val, vt);
            }
        }
        for (uint64_t i = 0; i < n_tensors; ++i) {
            GgufTensor t;
            t.name = rstr(); t.ndims = r32();
            for (uint32_t d = 0; d < t.ndims; ++d) t.dims[d] = r64();
            t.type = r32(); t.offset = r64();
            tensors[t.name] = t;
        }
        data_offset = align_up(pos, 32);
        return true;
    }

    const uint8_t * tensor_data(const std::string & name) const {
        auto it = tensors.find(name);
        if (it == tensors.end()) { fprintf(stderr, "Missing GGUF tensor: %s\n", name.c_str()); return nullptr; }
        return base + data_offset + it->second.offset;
    }
    ~GgufFile() { if (base) munmap((void *) base, file_size); if (fd >= 0) ::close(fd); }
};

static size_t q4_tiled_bytes(uint32_t k, uint32_t n) {
    return align_up((size_t) ((n + 31) / 32) * ((k + 31) / 32) * TILE_SIZE_Q4_0, 4096);
}
static size_t q6k_tiled_bytes(uint32_t k, uint32_t n) {
    return align_up((size_t) ((n + 31) / 32) * (k / 32) * TILE_SIZE_Q6_K, 4096);
}

static void print_tokens_text(const std::vector<int32> & toks, const std::vector<std::string> & vocab) {
    for (int32 t : toks) {
        if (t < 0 || (size_t) t >= vocab.size()) continue;
        const std::string & piece = vocab[t];
        for (size_t i = 0; i < piece.size(); ++i) {
            if ((uint8_t) piece[i] == 0xC4 && i + 1 < piece.size() && (uint8_t) piece[i + 1] == 0xA0) { putchar(' '); ++i; }
            else if ((uint8_t) piece[i] == 0xC4 && i + 1 < piece.size() && (uint8_t) piece[i + 1] == 0x8A) { putchar('\n'); ++i; }
            else putchar(piece[i]);
        }
    }
    putchar('\n');
}

int main(int argc, char ** argv) {
    const char * target_path = (argc > 1) ? argv[1]
        : "/sdcard/Documents/LLM Models/LiquidAI/LFM3-1.7B-GGUF/LFM3-1.7B-QAD-Q4_0.gguf";
    const char * draft_path = (argc > 2) ? argv[2]
        : "/sdcard/Documents/LLM Models/LiquidAI/LFM3-1.7B-GGUF/LFM3-1.7B-DFlash2-Q4_0.gguf";
    const int gen_tokens   = (argc > 3) ? atoi(argv[3]) : 256;
    const uint32_t tree_sz = (argc > 4) ? (uint32_t) atoi(argv[4]) : 32u;
    const uint32_t d_vocab = (argc > 5) ? (uint32_t) atoi(argv[5]) : 48000u;

    auto t0 = std::chrono::steady_clock::now();
    GgufFile tg, dg;
    if (!tg.open(target_path, true)) return 1;
    if (!dg.open(draft_path, false)) return 1;

    if (!load_cdsprpc()) return 1;
    {
        struct remote_rpc_control_unsigned_module u { CDSP_DOMAIN_ID, 1 };
        if (p_rsc(DSPRPC_CONTROL_UNSIGNED_MODULE, &u, sizeof(u)) != AEE_SUCCESS) return 1;
    }

    remote_handle64 h = 0;
    const char * uri = "file:///liblfm3_htp_v79.so?lfm3_htp_iface_skel_handle_invoke&_modver=1.0&_dom=cdsp";
    if (lfm3_htp_iface_open(uri, &h) != AEE_SUCCESS) return 1;

    uint32 n_hvx = 0, n_hmx = 0; uint64 vtcm_sz = 0;
    if (lfm3_htp_iface_init(h, 0, 1, 0, 0, &n_hvx, &n_hmx, &vtcm_sz) != AEE_SUCCESS) return 1;
    printf("[stage2] HTP0 ready: n_hvx=%u n_hmx=%u vtcm=%llu KB | tree=%u draft_vocab=%u\n",
           n_hvx, n_hmx, (unsigned long long) (vtcm_sz / 1024), tree_sz, d_vocab);

    const uint32_t H = tg.u32_kv["lfm3.embedding_length"];
    const uint32_t FFN = tg.u32_kv["lfm3.feed_forward_length"];
    const uint32_t V = (uint32_t) tg.vocab.size();
    const uint32_t MAX_SEQ = 2048;

    // Allocate ION arenas for Target + DFlash2
    IonBuf body_buf, lm_buf, embd_buf, state_buf, df_buf, df_state_buf;
    const size_t BODY_CAP   = 900ULL * 1024 * 1024;
    const size_t LM_CAP     = q4_tiled_bytes(H, V); // Two-stage Q4_0 128k screen + exact Q6_K rescore!
    const size_t EMBD_CAP   = align_up((size_t) V * (H / 256) * sizeof(block_q6_K), 4096);
    const size_t KV_BYTES   = align_up(11ULL * 2 * MAX_SEQ * 4 * 128 * 2, 4096);
    const size_t CONV_BYTES = align_up(13ULL * H * 6 * 4, 4096);
    const size_t SCR_BYTES  = 48ULL * 1024 * 1024; // 48 MB for M=32 tree verify + 32*128k logits

    const size_t DF_W_CAP   = 340ULL * 1024 * 1024; // 154 MB Q4_0 + 70 MB Q8_0 selectors + 55 MB Q4_0 draft lm_head + F32 norms/convs
    const size_t DF_KV_B    = align_up(5ULL * 2 * MAX_SEQ * 4 * 128 * 2, 4096);
    const size_t TREE_KV_B  = align_up(11ULL * 2 * LFM3_MAX_BATCH * 4 * 128 * 2, 4096);
    const size_t TREE_BX_B  = align_up(13ULL * LFM3_MAX_BATCH * H * 4, 4096);
    const size_t TAP_TREE_B = align_up((size_t) LFM3_MAX_BATCH * 5 * H * 4, 4096);
    const size_t DF_SCR_B   = 24ULL * 1024 * 1024;

    if (!alloc_ion(h, BODY_CAP, body_buf) ||
        !alloc_ion(h, LM_CAP, lm_buf) ||
        !alloc_ion(h, EMBD_CAP, embd_buf) ||
        !alloc_ion(h, KV_BYTES + CONV_BYTES + SCR_BYTES, state_buf) ||
        !alloc_ion(h, DF_W_CAP, df_buf) ||
        !alloc_ion(h, DF_KV_B + TREE_KV_B + TREE_BX_B + TAP_TREE_B + DF_SCR_B, df_state_buf)) {
        return 1;
    }

    // --- 1. Populate Target lfm3_model_desc ---
    struct lfm3_model_desc desc {};
    desc.n_layer            = tg.u32_kv["lfm3.block_count"];
    desc.n_embd             = H;
    desc.n_ff               = FFN;
    desc.n_vocab            = V;
    desc.n_head             = tg.u32_kv["lfm3.attention.head_count"];
    desc.n_head_kv          = 4;
    desc.head_dim           = 128;
    desc.n_swa              = tg.u32_kv["lfm3.attention.sliding_window"];
    desc.l_cache            = tg.u32_kv["lfm3.shortconv.l_cache"];
    desc.max_seq_len        = MAX_SEQ;
    desc.rms_eps            = tg.f32_kv["lfm3.attention.layer_norm_rms_epsilon"];
    desc.rope_freq_base     = tg.f32_kv["lfm3.rope.freq_base"];
    desc.rope_freq_base_swa = tg.f32_kv["lfm3.rope.freq_base_swa"];
    desc.lm_head_wtype      = 2; // HTP_TYPE_Q4_0 (screen -> exact Q6_K rescore on DSP!)

    const uint8_t * raw_embd = tg.tensor_data("token_embd.weight");
    memcpy(embd_buf.ptr, raw_embd, (size_t) V * (H / 256) * sizeof(block_q6_K));
    desc.va_tok_embd_raw  = embd_buf.dsp_va;
    quantize_q6k_rows_to_q4_0_tiled_parallel(raw_embd, nullptr, V, H, lm_buf.ptr);
    desc.va_lm_head_tiled = lm_buf.dsp_va;

    size_t body_off = 0;
    auto body_alloc = [&](size_t sz, uint64_t & va_out) -> uint8_t * {
        sz = align_up(sz, 4096);
        uint8_t * p = body_buf.ptr + body_off;
        va_out = body_buf.dsp_va + body_off;
        body_off += sz;
        return p;
    };
    auto copy_f32_tg = [&](const std::string & name, size_t n_elems, uint64_t & va_out) {
        memcpy(body_alloc(n_elems * 4, va_out), tg.tensor_data(name), n_elems * 4);
    };

    copy_f32_tg("output_norm.weight", H, desc.va_output_norm);
    copy_f32_tg("rope_freqs.weight", 64, desc.va_rope_freqs);

    struct LTask {
        uint8_t * p_gate, * p_up, * p_down, * p_sc_in, * p_sc_out, * p_qkv, * p_attn_out;
        float * p_attn_gate;
    };
    std::vector<LTask> ltasks(desc.n_layer);
    uint32_t attn_idx = 0, conv_idx = 0;
    const auto & hkv_arr = tg.arr_u32["lfm3.attention.head_count_kv"];
    const auto & swa_arr = tg.arr_u32["lfm3.attention.sliding_window_pattern"];

    for (uint32_t il = 0; il < desc.n_layer; ++il) {
        auto & L = desc.layers[il];
        auto & T = ltasks[il];
        L.is_attn = hkv_arr[il] > 0 ? 1 : 0;
        L.is_swa  = swa_arr[il];
        if (L.is_attn) L.attn_idx = attn_idx++; else L.conv_idx = conv_idx++;

        std::string pfx = "blk." + std::to_string(il) + ".";
        copy_f32_tg(pfx + "attn_norm.weight",           H, L.va_attn_norm);
        copy_f32_tg(pfx + "post_attention_norm.weight", H, L.va_post_attn_norm);
        copy_f32_tg(pfx + "ffn_norm.weight",            H, L.va_ffn_norm);
        copy_f32_tg(pfx + "post_ffw_norm.weight",       H, L.va_post_ffn_norm);
        T.p_gate = body_alloc(q4_tiled_bytes(H, FFN), L.va_ffn_gate);
        T.p_up   = body_alloc(q4_tiled_bytes(H, FFN), L.va_ffn_up);
        T.p_down = body_alloc(q4_tiled_bytes(FFN, H), L.va_ffn_down);
        if (!L.is_attn) {
            copy_f32_tg(pfx + "shortconv.conv.weight", (size_t) desc.l_cache * H, L.va_sc_conv);
            T.p_sc_in  = body_alloc(q4_tiled_bytes(H, 3 * H), L.va_sc_in_proj);
            T.p_sc_out = body_alloc(q4_tiled_bytes(H, H),     L.va_sc_out_proj);
        } else {
            copy_f32_tg(pfx + "attn_q_norm.weight", 128, L.va_q_norm);
            copy_f32_tg(pfx + "attn_k_norm.weight", 128, L.va_k_norm);
            T.p_qkv       = body_alloc(q4_tiled_bytes(H, H + 1024 + 32), L.va_qkv); // fused Q+K+V+Gate!
            T.p_attn_out  = body_alloc(q4_tiled_bytes(H, H),             L.va_attn_out);
            T.p_attn_gate = nullptr;
            L.va_attn_gate = 0;
        }
    }
    desc.n_attn_layers = attn_idx;
    desc.n_conv_layers = conv_idx;
    desc.va_kv_cache   = state_buf.dsp_va;
    desc.va_conv_state = state_buf.dsp_va + KV_BYTES;
    desc.va_scratch    = state_buf.dsp_va + KV_BYTES + CONV_BYTES;

    // Repack 24 target layers in parallel
    {
        std::vector<std::thread> pool;
        for (unsigned tid = 0; tid < 6; ++tid) {
            pool.emplace_back([&, tid]() {
                const size_t exact_q = (size_t) (H / 32)   * (H / 32) * TILE_SIZE_Q4_0;
                const size_t exact_k = (size_t) (512 / 32) * (H / 32) * TILE_SIZE_Q4_0;
                for (uint32_t il = tid; il < desc.n_layer; il += 6) {
                    const auto & L = desc.layers[il]; const auto & T = ltasks[il];
                    std::string pfx = "blk." + std::to_string(il) + ".";
                    repack_q4_0_to_tiled(tg.tensor_data(pfx + "ffn_gate.weight"), T.p_gate, H, FFN);
                    repack_q4_0_to_tiled(tg.tensor_data(pfx + "ffn_up.weight"),   T.p_up,   H, FFN);
                    repack_q4_0_to_tiled(tg.tensor_data(pfx + "ffn_down.weight"), T.p_down, FFN, H);
                    if (!L.is_attn) {
                        repack_q4_0_to_tiled(tg.tensor_data(pfx + "shortconv.in_proj.weight"),  T.p_sc_in,  H, 3 * H);
                        repack_q4_0_to_tiled(tg.tensor_data(pfx + "shortconv.out_proj.weight"), T.p_sc_out, H, H);
                    } else {
                        repack_q4_0_to_tiled(tg.tensor_data(pfx + "attn_q.weight"),    T.p_qkv,                             H, H);
                        repack_q4_0_to_tiled(tg.tensor_data(pfx + "attn_k.weight"),    T.p_qkv + exact_q,                   H, 512);
                        repack_q4_0_to_tiled(tg.tensor_data(pfx + "attn_v.weight"),    T.p_qkv + exact_q + exact_k,         H, 512);
                        repack_q4_0_to_tiled(tg.tensor_data(pfx + "attn_gate.weight"), T.p_qkv + exact_q + 2 * exact_k,     H, 16);
                        repack_q4_0_to_tiled(tg.tensor_data(pfx + "attn_output.weight"), T.p_attn_out, H, H);
                    }
                }
            });
        }
        for (auto & th : pool) th.join();
    }

    // --- 2. Populate DFlash2 dflash2_model_desc ---
    struct dflash2_model_desc df {};
    df.n_layer          = dg.u32_kv["dflash.block_count"];
    df.n_embd           = dg.u32_kv["dflash.embedding_length"];
    df.n_ff             = dg.u32_kv["dflash.feed_forward_length"];
    df.n_head           = dg.u32_kv["dflash.attention.head_count"];
    df.n_head_kv        = dg.u32_kv["dflash.attention.head_count_kv"];
    df.head_dim         = dg.u32_kv["dflash.attention.key_length"];
    df.block_size       = dg.u32_kv["dflash.block_size"];
    df.conv_kernel_size = dg.u32_kv["dflash.conv_kernel_size"];
    df.conv_group_size  = dg.u32_kv["dflash.conv_group_size"];
    df.selector_rank    = dg.u32_kv["dflash.selector_rank"];
    df.selector_top_k   = dg.u32_kv["dflash.selector_top_k"];
    df.mask_token_id    = dg.u32_kv["tokenizer.ggml.mask_token_id"];
    df.rms_eps          = dg.f32_kv["dflash.attention.layer_norm_rms_epsilon"];
    df.rope_freq_base   = dg.f32_kv["dflash.rope.freq_base"];

    const auto & tlayers = dg.arr_u32["dflash.target_layers"];
    df.n_target_layers = (uint32_t) tlayers.size();
    for (uint32_t i = 0; i < df.n_target_layers; ++i) df.target_layers[i] = tlayers[i];

    size_t df_off = 0;
    auto df_alloc = [&](size_t sz, uint64_t & va_out) -> uint8_t * {
        sz = align_up(sz, 4096);
        if (df_off + sz > DF_W_CAP) { fprintf(stderr, "df_buf overflow!\n"); exit(1); }
        uint8_t * p = df_buf.ptr + df_off;
        va_out = df_buf.dsp_va + df_off;
        df_off += sz;
        return p;
    };

    // Pruned Q4_0 draft lm_head using Liquid AI's exact token_freq_mix.npy top-48k table
    // (plus ensuring <|im_end|>=124900 and </think>=124902 are present for ChatML!)
    df.draft_vocab = d_vocab;
    if (d_vocab == 48000u && V > 48000u) {
        int32_t * d2t_ptr = (int32_t *) df_alloc((size_t) d_vocab * sizeof(int32_t), df.va_draft_d2t);
        memcpy(d2t_ptr, kLfm3D2t48k, 48000 * sizeof(int32_t));
        d2t_ptr[47998] = 124900; // <|im_end|>
        d2t_ptr[47999] = 124902; // </think>
        uint8_t * p_dlm = df_alloc(q4_tiled_bytes(H, d_vocab), df.va_draft_lm_head);
        quantize_q6k_rows_to_q4_0_tiled_parallel(raw_embd, d2t_ptr, d_vocab, H, p_dlm);
        df.draft_lm_wtype = 2; // HTP_TYPE_Q4_0
    } else if (d_vocab < V) {
        int32_t * d2t_ptr = (int32_t *) df_alloc((size_t) d_vocab * sizeof(int32_t), df.va_draft_d2t);
        for (uint32_t i = 0; i < d_vocab; ++i) d2t_ptr[i] = kLfm3D2t48k[i];
        uint8_t * p_dlm = df_alloc(q4_tiled_bytes(H, d_vocab), df.va_draft_lm_head);
        quantize_q6k_rows_to_q4_0_tiled_parallel(raw_embd, d2t_ptr, d_vocab, H, p_dlm);
        df.draft_lm_wtype = 2; // HTP_TYPE_Q4_0
    } else {
        df.draft_lm_wtype   = 2;
        df.va_draft_lm_head = desc.va_lm_head_tiled;
        df.va_draft_d2t     = 0;
    }
    auto copy_f32_dg = [&](const std::string & name, size_t n_elems, uint64_t & va_out) {
        memcpy(df_alloc(n_elems * 4, va_out), dg.tensor_data(name), n_elems * 4);
    };

    const uint32_t tap_d = df.n_target_layers * H;
    repack_q4_0_to_tiled(dg.tensor_data("fc.weight"), df_alloc(q4_tiled_bytes(tap_d, H), df.va_fc), tap_d, H);
    copy_f32_dg("enc.output_norm.weight", H, df.va_enc_out_norm);
    copy_f32_dg("output_norm.weight",     H, df.va_out_norm);
    repack_q4_0_to_tiled(dg.tensor_data("selector_hidden.weight"),
                         df_alloc(q4_tiled_bytes(H, df.selector_rank), df.va_sel_hidden), H, df.selector_rank);

    const size_t sel_q8_bytes = (size_t) V * (df.selector_rank / 32) * sizeof(block_q8_0);
    memcpy(df_alloc(sel_q8_bytes, df.va_sel_prev_q8), dg.tensor_data("selector_predecessor.weight"), sel_q8_bytes);
    memcpy(df_alloc(sel_q8_bytes, df.va_sel_next_q8), dg.tensor_data("selector_successor.weight"),   sel_q8_bytes);

    const size_t exact_q = (size_t) (H / 32)   * (H / 32) * TILE_SIZE_Q4_0;
    const size_t exact_k = (size_t) (512 / 32) * (H / 32) * TILE_SIZE_Q4_0;
    for (uint32_t dl = 0; dl < df.n_layer; ++dl) {
        auto & L = df.layers[dl];
        std::string pfx = "blk." + std::to_string(dl) + ".";
        copy_f32_dg(pfx + "attn_norm.weight",   H,   L.va_attn_norm);
        copy_f32_dg(pfx + "ffn_norm.weight",    H,   L.va_ffn_norm);
        copy_f32_dg(pfx + "attn_q_norm.weight", 128, L.va_q_norm);
        copy_f32_dg(pfx + "attn_k_norm.weight", 128, L.va_k_norm);
        copy_f32_dg(pfx + "attn_conv_base", (size_t) H * 4, L.va_attn_conv_base);
        copy_f32_dg(pfx + "ffn_conv_base",  (size_t) H * 4, L.va_ffn_conv_base);

        uint8_t * p_qkv = df_alloc(q4_tiled_bytes(H, H + 1024), L.va_qkv);
        L.va_kv_only = L.va_qkv + exact_q;
        repack_q4_0_to_tiled(dg.tensor_data(pfx + "attn_q.weight"), p_qkv,                   H, H);
        repack_q4_0_to_tiled(dg.tensor_data(pfx + "attn_k.weight"), p_qkv + exact_q,         H, 512);
        repack_q4_0_to_tiled(dg.tensor_data(pfx + "attn_v.weight"), p_qkv + exact_q + exact_k, H, 512);

        repack_q4_0_to_tiled(dg.tensor_data(pfx + "attn_output.weight"),    df_alloc(q4_tiled_bytes(H, H),      L.va_attn_out),       H, H);
        repack_q4_0_to_tiled(dg.tensor_data(pfx + "attn_conv_proj.weight"), df_alloc(q4_tiled_bytes(H, 512),    L.va_attn_conv_proj), H, 512);
        repack_q4_0_to_tiled(dg.tensor_data(pfx + "ffn_conv_proj.weight"),  df_alloc(q4_tiled_bytes(H, 512),    L.va_ffn_conv_proj),  H, 512);
        repack_q4_0_to_tiled(dg.tensor_data(pfx + "ffn_gate.weight"),       df_alloc(q4_tiled_bytes(H, df.n_ff),L.va_ffn_gate),       H, df.n_ff);
        repack_q4_0_to_tiled(dg.tensor_data(pfx + "ffn_up.weight"),         df_alloc(q4_tiled_bytes(H, df.n_ff),L.va_ffn_up),         H, df.n_ff);
        repack_q4_0_to_tiled(dg.tensor_data(pfx + "ffn_down.weight"),       df_alloc(q4_tiled_bytes(df.n_ff, H),L.va_ffn_down),       df.n_ff, H);
    }

    df.va_draft_kv_cache = df_state_buf.dsp_va;
    df.va_tree_kv        = df.va_draft_kv_cache + DF_KV_B;
    df.va_tree_bx        = df.va_tree_kv        + TREE_KV_B;
    df.va_tap_tree       = df.va_tree_bx        + TREE_BX_B;
    df.va_draft_scratch  = df.va_tap_tree       + TAP_TREE_B;

    sync_ion_to_dsp(body_buf); sync_ion_to_dsp(lm_buf); sync_ion_to_dsp(embd_buf);
    sync_ion_to_dsp(state_buf); sync_ion_to_dsp(df_buf); sync_ion_to_dsp(df_state_buf);

    printf("[stage2] df2: L=%u H=%u FFN=%u Hq=%u Hkv=%u D=%u B=%u rank=%u topk=%u mask=%u ntaps=%u taps=[%u,%u,%u,%u,%u]\n",
           df.n_layer, df.n_embd, df.n_ff, df.n_head, df.n_head_kv, df.head_dim,
           df.block_size, df.selector_rank, df.selector_top_k, df.mask_token_id, df.n_target_layers,
           df.target_layers[0], df.target_layers[1], df.target_layers[2], df.target_layers[3], df.target_layers[4]);
    printf("[stage2] VAs: body=0x%llx lm=0x%llx embd=0x%llx state=0x%llx df=0x%llx df_state=0x%llx\n",
           (unsigned long long) body_buf.dsp_va, (unsigned long long) lm_buf.dsp_va,
           (unsigned long long) embd_buf.dsp_va, (unsigned long long) state_buf.dsp_va,
           (unsigned long long) df_buf.dsp_va, (unsigned long long) df_state_buf.dsp_va);

    if (lfm3_htp_iface_load_model(h, (const uint8 *) &desc, (int) sizeof(desc)) != AEE_SUCCESS) return 1;
    if (lfm3_htp_iface_load_dflash2(h, (const uint8 *) &df, (int) sizeof(df)) != AEE_SUCCESS) return 1;

    auto t1 = std::chrono::steady_clock::now();
    printf("[stage2] loaded Target (%.1f MB) + DFlash2 (%.1f MB) in %.2f s\n",
           (double) body_off / 1048576.0, (double) df_off / 1048576.0,
           std::chrono::duration<double>(t1 - t0).count());

    // Prompt: BOS + "The capital of France is"
    auto find_tok = [&](const std::string & s) -> int32_t {
        for (size_t i = 0; i < tg.vocab.size(); ++i) if (tg.vocab[i] == s) return (int32_t) i;
        return -1;
    };
    std::vector<int32> prompt = { 124894 };
    for (const char * w : { "The", "Ġcapital", "Ġof", "ĠFrance", "Ġis" }) {
        int32_t id = find_tok(w);
        if (id >= 0) prompt.push_back(id);
    }

    // === TEST 1: Plain Greedy Baseline (64 tokens) ===
    const int PARITY_N = 64;
    std::vector<int32> plain_toks;
    {
        lfm3_htp_iface_reset_state(h);
        int32 tok = -1; float ml = 0; uint64 us = 0;
        lfm3_htp_iface_forward_tokens(h, prompt.data(), (int) prompt.size(), 0, 0, &tok, &ml, &us);
        plain_toks.push_back(tok);
        uint64 dec_us = 0;
        for (int s = 1; s < PARITY_N; ++s) {
            uint64 su = 0;
            lfm3_htp_iface_forward_tokens(h, &tok, 1, (int32) prompt.size() + s - 1, 0, &tok, &ml, &su);
            plain_toks.push_back(tok);
            dec_us += su;
        }
        printf("\n[TEST 1] Plain Greedy (%d tok): %.2f ms/tok (%.2f tok/s)\n",
               PARITY_N - 1, (double) dec_us / ((PARITY_N - 1) * 1000.0),
               1000.0 / ((double) dec_us / ((PARITY_N - 1) * 1000.0)));
    }

    // === TEST 2: DFlash2 Greedy Speculative Tree-Verify (256 tokens + parity check on first 64!) ===
    auto run_spec = [&](const char * label, int target_gen, float temp, int top_k, bool check_parity) {
        lfm3_htp_iface_reset_state(h);
        int32 anchor = -1; float ml = 0; uint64 pre_us = 0;
        int perr = lfm3_htp_iface_forward_tokens(h, prompt.data(), (int) prompt.size(), 0,
                                                 LFM3_FWD_FLAG_CAPTURE_TAPS, &anchor, &ml, &pre_us);
        if (perr != AEE_SUCCESS) {
            fprintf(stderr, "[%s] prefill_with_taps failed: 0x%x\n", label, perr);
            return;
        }
        printf("[%s] prefill_with_taps OK in %.2f ms -> anchor=%d (logit=%.3f)\n",
               label, (double) pre_us / 1000.0, anchor, ml);
        std::vector<int32> spec_toks;
        spec_toks.push_back(anchor);

        int32 cur_pos = (int32) prompt.size();
        uint64 sum_d = 0, sum_v = 0, sum_c = 0;
        uint64 sum_vg = 0, sum_vsc = 0, sum_va = 0, sum_vn = 0, sum_vlm = 0;
        int rounds = 0;
        uint64_t rng = 0x123456789ABCDEF0ULL;

        auto wall0 = std::chrono::steady_clock::now();
        while ((int) spec_toks.size() < target_gen) {
            int32 out_buf[32] = {};
            int32 n_acc = 0;
            uint64 du = 0, vu = 0, cu = 0;
            int err = lfm3_htp_iface_spec_step(
                    h, anchor, cur_pos, tree_sz, temp, top_k, rng, 0,
                    out_buf, 32, &n_acc, &du, &vu, &cu);
            if (err != AEE_SUCCESS || n_acc <= 0) {
                fprintf(stderr, "[%s] spec_step failed at round %d (err=0x%x, n_acc=%d)\n", label, rounds, err, n_acc);
                break;
            }
            for (int k = 0; k < n_acc && (int) spec_toks.size() < target_gen; ++k) {
                spec_toks.push_back(out_buf[k]);
            }
            sum_vg  += (uint32_t) out_buf[27];
            sum_vsc += (uint32_t) out_buf[28];
            sum_va  += (uint32_t) out_buf[29];
            sum_vn  += (uint32_t) out_buf[30];
            sum_vlm += (uint32_t) out_buf[31];
            anchor   = out_buf[n_acc - 1];
            cur_pos += n_acc;
            sum_d   += du;
            sum_v   += vu;
            sum_c   += cu;
            rounds++;
            rng ^= (uint64_t) rounds * 0x9E3779B97F4A7C15ULL;
        }
        auto wall1 = std::chrono::steady_clock::now();
        double wall_s = std::chrono::duration<double>(wall1 - wall0).count();
        int new_toks = (int) spec_toks.size() - 1;
        double d_ms = (double) sum_d / (rounds * 1000.0);
        double v_ms = (double) sum_v / (rounds * 1000.0);
        double c_ms = (double) sum_c / (rounds * 1000.0);
        double tot_ms = d_ms + v_ms + c_ms;
        double mean_acc = (double) new_toks / (double) rounds;
        double dsp_tps  = (double) new_toks / ((double) (sum_d + sum_v + sum_c) / 1e6);
        double wall_tps = (double) new_toks / wall_s;

        printf("\n[%s] %d tokens in %d rounds | mean_acc = %.2f tok/round\n", label, new_toks, rounds, mean_acc);
        printf("  Timing/round: draft=%5.2f ms | verify=%5.2f ms | commit=%4.2f ms | TOTAL=%5.2f ms\n",
               d_ms, v_ms, c_ms, tot_ms);
        printf("  Verify split: gemm=%5.2f sc=%4.2f attn=%4.2f norm=%4.2f lm=%4.2f ms\n",
               (double) sum_vg / (rounds * 1000.0), (double) sum_vsc / (rounds * 1000.0),
               (double) sum_va / (rounds * 1000.0), (double) sum_vn / (rounds * 1000.0),
               (double) sum_vlm / (rounds * 1000.0));
        printf("  Throughput:   DSP=%.2f tok/s | Wall=%.2f tok/s [%s]\n",
               dsp_tps, wall_tps, wall_tps >= 120.0 ? "PASS >= 120 tok/s" : "BELOW 120");

        if (check_parity) {
            int mismatches = 0;
            for (int i = 0; i < PARITY_N && i < (int) spec_toks.size(); ++i) {
                if (spec_toks[i] != plain_toks[i]) {
                    if (mismatches < 5) {
                        printf("  [PARITY MISMATCH] idx=%d plain=%d spec=%d\n", i, plain_toks[i], spec_toks[i]);
                    }
                    mismatches++;
                }
            }
            printf("  Greedy Parity (first %d tok): %s (%d mismatches)\n",
                   PARITY_N, mismatches == 0 ? "EXACT MATCH!" : "MISMATCH", mismatches);
        }
        printf("  Sample text: ");
        std::vector<int32> preview(spec_toks.begin(), spec_toks.begin() + std::min<size_t>(spec_toks.size(), 80));
        print_tokens_text(preview, tg.vocab);
    };

    run_spec("TEST 2: DFlash2 Greedy (T=0.0)",          gen_tokens, 0.0f, 50, true);
    run_spec("TEST 3: DFlash2 Sampled (T=0.1, K=50)",   gen_tokens, 0.1f, 50, false);

    // TEST 4: Real ChatML Instruct Prompt (how Spoke Chat / Liquid AI benchmarks run LFM3-1.7B-QAD!)
    {
        std::vector<int32> chat_prompt;
        auto push_if = [&](const char * s) { int32_t id = find_tok(s); if (id >= 0) chat_prompt.push_back(id); };
        chat_prompt.push_back(124894); // <|startoftext|>
        push_if("<|im_start|>"); push_if("user"); push_if("Ċ");
        for (const char * w : { "Explain", "Ġhow", "Ġphotosynthesis", "Ġworks", "Ġin", "Ġdetail", "." }) push_if(w);
        push_if("<|im_end|>"); push_if("Ċ");
        push_if("<|im_start|>"); push_if("assistant"); push_if("Ċ");
        if (chat_prompt.size() >= 10) {
            prompt = chat_prompt;
            run_spec("TEST 4: ChatML Greedy (T=0.0)",        gen_tokens, 0.0f, 50, false);
            run_spec("TEST 5: ChatML Sampled (T=0.1, K=50)", gen_tokens, 0.1f, 50, false);
        }
    }

    free_ion(h, df_state_buf); free_ion(h, df_buf);
    free_ion(h, state_buf); free_ion(h, embd_buf); free_ion(h, lm_buf); free_ion(h, body_buf);
    lfm3_htp_iface_stop(h);
    lfm3_htp_iface_close(h);
    return 0;
}
