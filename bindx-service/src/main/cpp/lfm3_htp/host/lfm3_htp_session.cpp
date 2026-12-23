#include "lfm3_htp_session.h"

#include <android/log.h>
#include <fcntl.h>
#include <linux/dma-buf.h>
#include <sys/ioctl.h>
#include <sys/mman.h>
#include <sys/stat.h>
#include <unistd.h>

#include <algorithm>
#include <chrono>
#include <cmath>
#include <cstring>
#include <string>
#include <thread>
#include <unordered_map>
#include <vector>

#include "AEEStdDef.h"
#include "AEEStdErr.h"
#include "htp-drv.h"
#include "lfm3_htp_iface.h"
#include "lfm3_htp_types.h"
#include "lfm3_d2t_48k.h"

#ifndef CDSP_DOMAIN_ID
#define CDSP_DOMAIN_ID 3
#endif

#define LFM3_TAG "BindX_Lfm3Htp"

namespace bindx {

namespace {

#pragma pack(push, 1)
struct block_q4_0 { uint16_t d; uint8_t qs[16]; };
struct block_q8_0 { uint16_t d; int8_t  qs[32]; };
struct block_q6_K { uint8_t ql[128]; uint8_t qh[64]; int8_t scales[16]; uint16_t d; };
#pragma pack(pop)

constexpr size_t kTileSizeQ4_0 = 576;
constexpr size_t kTileSizeQ6_K = 896;

inline size_t align_up(size_t x, size_t a) { return (x + a - 1) & ~(a - 1); }

inline float fp16_to_fp32(uint16_t h) {
    __fp16 v;
    memcpy(&v, &h, 2);
    return (float) v;
}

inline uint16_t fp32_to_fp16(float f) {
    __fp16 v = (__fp16) f;
    uint16_t h;
    memcpy(&h, &v, 2);
    return h;
}

void repack_q4_0_to_tiled(const uint8_t * src_bytes, uint8_t * dst_bytes, uint32_t k, uint32_t n) {
    const auto * src = reinterpret_cast<const block_q4_0 *>(src_bytes);
    const uint32_t n_col_tiles = (n + 31) / 32;
    const uint32_t n_k_tiles   = (k + 31) / 32;
    const uint32_t row_stride  = k / 32;

    for (uint32_t ct = 0; ct < n_col_tiles; ++ct) {
        for (uint32_t kt = 0; kt < n_k_tiles; ++kt) {
            uint8_t * tile_dst = dst_bytes + ((size_t) ct * n_k_tiles + kt) * kTileSizeQ4_0;
            auto * scale_dst = reinterpret_cast<uint16_t *>(tile_dst + 512);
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

inline uint8_t q6_k_get_quant(const block_q6_K * b, int e) {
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

void repack_q6_k_to_tiled_parallel(const uint8_t * src_bytes, uint8_t * dst_bytes, uint32_t k, uint32_t n) {
    const auto * src = reinterpret_cast<const block_q6_K *>(src_bytes);
    const uint32_t n_col_tiles = (n + 31) / 32;
    const uint32_t n_sb = k / 256, n_k_tiles = n_sb * 8;
    const unsigned n_threads = 6;
    std::vector<std::thread> pool;
    pool.reserve(n_threads);
    for (unsigned tid = 0; tid < n_threads; ++tid) {
        pool.emplace_back([&, tid]() {
            const uint32_t ct0 = (n_col_tiles * tid) / n_threads;
            const uint32_t ct1 = (n_col_tiles * (tid + 1)) / n_threads;
            for (uint32_t ct = ct0; ct < ct1; ++ct) {
                for (uint32_t sb = 0; sb < n_sb; ++sb) {
                    for (uint32_t kt_local = 0; kt_local < 8; ++kt_local) {
                        uint8_t * tile = dst_bytes + ((size_t) ct * n_k_tiles + sb * 8 + kt_local) * kTileSizeQ6_K;
                        memset(tile, 0, kTileSizeQ6_K);
                        uint8_t * lo_pl = tile, * hi_pl = tile + 512;
                        auto * sc_pl = reinterpret_cast<uint16_t *>(tile + 768);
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

void dequant_q4_0_to_f32(const uint8_t * src_bytes, float * dst, uint32_t k, uint32_t n) {
    const auto * src = reinterpret_cast<const block_q4_0 *>(src_bytes);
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

void quantize_q6k_rows_to_q4_0_tiled_parallel(
        const uint8_t * raw_q6k,
        const int32_t * d2t,
        uint32_t n_rows,
        uint32_t k,
        uint8_t * dst_tiled) {
    const auto * src = reinterpret_cast<const block_q6_K *>(raw_q6k);
    const uint32_t n_col_tiles = (n_rows + 31) / 32;
    const uint32_t n_k_tiles   = k / 32;
    const uint32_t n_sb        = k / 256;

    std::vector<std::thread> pool;
    const unsigned nt = 6;
    pool.reserve(nt);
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
                        for (uint32_t sb = 0; sb < n_sb; ++sb) {
                            const block_q6_K * b = &src[(size_t) tr * n_sb + sb];
                            const float d = fp16_to_fp32(b->d);
                            for (int e = 0; e < 256; ++e) {
                                int q = (int) q6_k_get_quant(b, e) - 32;
                                row_f32[sb * 256 + e] = d * (float) b->scales[e / 16] * (float) q;
                            }
                        }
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
                            uint8_t * tile_dst = dst_tiled + ((size_t) ct * n_k_tiles + kt) * kTileSizeQ4_0;
                            auto * scale_dst = reinterpret_cast<uint16_t *>(tile_dst + 512);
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
                            uint8_t * tile_dst = dst_tiled + ((size_t) ct * n_k_tiles + kt) * kTileSizeQ4_0;
                            auto * scale_dst = reinterpret_cast<uint16_t *>(tile_dst + 512);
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

size_t q4_tiled_bytes(uint32_t k, uint32_t n) {
    return align_up((size_t) ((n + 31) / 32) * ((k + 31) / 32) * kTileSizeQ4_0, 4096);
}

size_t q6k_tiled_bytes(uint32_t k, uint32_t n) {
    return align_up((size_t) ((n + 31) / 32) * (k / 32) * kTileSizeQ6_K, 4096);
}

struct GgufTensor {
    std::string name;
    uint32_t    ndims = 0;
    uint64_t    dims[4] = {1, 1, 1, 1};
    uint32_t    type = 0;
    uint64_t    offset = 0;
};

struct GgufView {
    int owned_fd = -1;
    const uint8_t * base = nullptr;
    size_t file_size = 0;
    size_t data_offset = 0;
    std::unordered_map<std::string, GgufTensor> tensors;
    std::unordered_map<std::string, std::string> str_kv;
    std::unordered_map<std::string, uint32_t> u32_kv;
    std::unordered_map<std::string, float> f32_kv;
    std::unordered_map<std::string, std::vector<uint32_t>> arr_u32;

    bool mapFd(int fd, size_t size_hint) {
        if (fd < 0) return false;
        size_t sz = size_hint;
        if (sz == 0) {
            struct stat st {};
            if (fstat(fd, &st) != 0 || st.st_size <= 0) return false;
            sz = (size_t) st.st_size;
        }
        file_size = sz;
        base = static_cast<const uint8_t *>(mmap(nullptr, file_size, PROT_READ, MAP_PRIVATE, fd, 0));
        if (base == MAP_FAILED) { base = nullptr; return false; }
        return parse();
    }

    bool openPath(const std::string & path) {
        owned_fd = ::open(path.c_str(), O_RDONLY);
        if (owned_fd < 0) return false;
        return mapFd(owned_fd, 0);
    }

    bool parse() {
        if (!base || file_size < 24 || memcmp(base, "GGUF", 4) != 0) return false;
        size_t pos = 4;
        auto check = [&](size_t n) { return pos + n <= file_size; };
        auto rd   = [&](void * dst, size_t n) -> bool { if (!check(n)) return false; memcpy(dst, base + pos, n); pos += n; return true; };
        auto r32  = [&](uint32_t & v) { return rd(&v, 4); };
        auto r64  = [&](uint64_t & v) { return rd(&v, 8); };
        auto rf32 = [&](float & v)    { return rd(&v, 4); };
        auto rstr = [&](std::string & s) -> bool {
            uint64_t n = 0;
            if (!r64(n) || !check((size_t) n)) return false;
            s.assign(reinterpret_cast<const char *>(base + pos), (size_t) n);
            pos += (size_t) n;
            return true;
        };

        uint32_t ver = 0; uint64_t n_tensors = 0, n_kv = 0;
        if (!r32(ver) || !r64(n_tensors) || !r64(n_kv)) return false;

        auto skip_val = [&](auto & self, uint32_t vt) -> bool {
            switch (vt) {
                case 0: case 1: case 7: if (!check(1)) return false; pos += 1; return true;
                case 2: case 3: if (!check(2)) return false; pos += 2; return true;
                case 4: case 5: case 6: if (!check(4)) return false; pos += 4; return true;
                case 8: { uint64_t n = 0; if (!r64(n) || !check((size_t) n)) return false; pos += (size_t) n; return true; }
                case 9: {
                    uint32_t et = 0; uint64_t n = 0;
                    if (!r32(et) || !r64(n)) return false;
                    for (uint64_t i = 0; i < n; ++i) if (!self(self, et)) return false;
                    return true;
                }
                case 10: case 11: case 12: if (!check(8)) return false; pos += 8; return true;
                default: return false;
            }
        };

        for (uint64_t i = 0; i < n_kv; ++i) {
            std::string k; uint32_t vt = 0;
            if (!rstr(k) || !r32(vt)) return false;
            if (vt == 4 || vt == 5) {
                uint32_t v = 0; if (!r32(v)) return false; u32_kv[k] = v;
            } else if (vt == 6) {
                float v = 0; if (!rf32(v)) return false; f32_kv[k] = v;
            } else if (vt == 8 && (k == "general.architecture" || k == "general.name")) {
                std::string v; if (!rstr(v)) return false; str_kv[k] = std::move(v);
            } else if (k == "lfm3.attention.head_count_kv" || k == "dflash.target_layers") {
                uint32_t et = 0; uint64_t n = 0; if (!r32(et) || !r64(n)) return false;
                auto & v = arr_u32[k]; v.resize((size_t) n);
                for (uint64_t j = 0; j < n; ++j) if (!r32(v[j])) return false;
            } else if (k == "lfm3.attention.sliding_window_pattern") {
                uint32_t et = 0; uint64_t n = 0; if (!r32(et) || !r64(n)) return false;
                auto & v = arr_u32[k]; v.resize((size_t) n);
                for (uint64_t j = 0; j < n; ++j) { uint8_t b = 0; if (!rd(&b, 1)) return false; v[j] = b; }
            } else {
                if (!skip_val(skip_val, vt)) return false;
            }
        }
        for (uint64_t i = 0; i < n_tensors; ++i) {
            GgufTensor t;
            if (!rstr(t.name) || !r32(t.ndims) || t.ndims > 4) return false;
            for (uint32_t d = 0; d < t.ndims; ++d) if (!r64(t.dims[d])) return false;
            if (!r32(t.type) || !r64(t.offset)) return false;
            tensors[t.name] = std::move(t);
        }
        data_offset = align_up(pos, 32);
        return data_offset <= file_size;
    }

    const uint8_t * tensorData(const std::string & name) const {
        auto it = tensors.find(name);
        if (it == tensors.end()) return nullptr;
        return base + data_offset + it->second.offset;
    }

    ~GgufView() {
        if (base) munmap(const_cast<uint8_t *>(base), file_size);
        if (owned_fd >= 0) ::close(owned_fd);
    }
};

struct IonBuf {
    uint8_t * ptr    = nullptr;
    int       fd     = -1;
    size_t    size   = 0;
    uint64    dsp_va = 0;
};

bool alloc_ion(remote_handle64 h, size_t size, IonBuf & out) {
    out.size = size;
    out.ptr  = static_cast<uint8_t *>(rpcmem_alloc2(RPCMEM_HEAP_ID_SYSTEM, RPCMEM_DEFAULT_FLAGS, size));
    if (!out.ptr) {
        __android_log_print(ANDROID_LOG_ERROR, LFM3_TAG, "rpcmem_alloc2(%zu) failed", size);
        return false;
    }
    out.fd = rpcmem_to_fd(out.ptr);
    if (out.fd < 0) return false;
    fastrpc_mmap(CDSP_DOMAIN_ID, out.fd, out.ptr, 0, size, FASTRPC_MAP_FD);
    int err = lfm3_htp_iface_mmap_buf(h, out.fd, (uint64) size, &out.dsp_va);
    if (err != AEE_SUCCESS) {
        __android_log_print(ANDROID_LOG_ERROR, LFM3_TAG, "mmap_buf(%zu) failed: 0x%x", size, err);
        return false;
    }
    return true;
}

void sync_ion_to_dsp(const IonBuf & b) {
    if (b.fd < 0) return;
    struct dma_buf_sync s {};
    s.flags = DMA_BUF_SYNC_END | DMA_BUF_SYNC_WRITE;
    ioctl(b.fd, DMA_BUF_IOCTL_SYNC, &s);
}

void free_ion(remote_handle64 h, IonBuf & b) {
    if (b.dsp_va && h) {
        lfm3_htp_iface_munmap_buf(h, b.dsp_va, (uint64) b.size);
        b.dsp_va = 0;
    }
    if (b.ptr) {
        if (b.fd >= 0) fastrpc_munmap(CDSP_DOMAIN_ID, b.fd, b.ptr, b.size);
        rpcmem_free(b.ptr);
        b.ptr = nullptr;
        b.fd = -1;
    }
}

} // namespace

struct Lfm3HtpSession::Impl {
    remote_handle64 handle = 0;
    IonBuf body_buf;
    IonBuf lm_buf;
    IonBuf embd_buf;
    IonBuf state_buf;
    IonBuf df_buf;
    IonBuf df_state_buf;
    std::vector<int32_t> resident_tokens;
    std::vector<int32_t> ckpt_tokens;
    bool pending_restore_ckpt = false;
    uint32_t safe_rollback_limit = UINT32_MAX;
};

Lfm3HtpSession::~Lfm3HtpSession() {
    unload();
}

bool Lfm3HtpSession::isEligibleGguf(int target_fd, size_t target_size, const std::string & draft_path, int draft_fd) {
    if (target_fd < 0 || (draft_path.empty() && draft_fd < 0)) return false;
    GgufView tg, dg;
    const bool draft_ok = !draft_path.empty() ? dg.openPath(draft_path) : dg.mapFd(draft_fd, 0);
    if (!tg.mapFd(target_fd, target_size) || !draft_ok) return false;

    auto it_arch = tg.str_kv.find("general.architecture");
    auto it_darch = dg.str_kv.find("general.architecture");
    if (it_arch == tg.str_kv.end() || it_arch->second != "lfm3") return false;
    if (it_darch == dg.str_kv.end() || it_darch->second != "dflash") return false;

    if (tg.u32_kv["lfm3.block_count"] != 24) return false;
    if (tg.u32_kv["lfm3.embedding_length"] != 2048) return false;
    if (tg.u32_kv["lfm3.attention.key_length"] != 128) return false;
    if (tg.u32_kv["lfm3.shortconv.l_cache"] != 7) return false;

    auto it_embd = tg.tensors.find("token_embd.weight");
    if (it_embd == tg.tensors.end() || it_embd->second.type != 14 /* Q6_K */) return false;
    auto it_ffn0 = tg.tensors.find("blk.0.ffn_gate.weight");
    if (it_ffn0 == tg.tensors.end() || it_ffn0->second.type != 2 /* Q4_0 */) return false;

    if (dg.u32_kv["dflash.selector_rank"] != 256) return false;
    if (dg.u32_kv["dflash.block_size"] != 16) return false;
    if (dg.tensors.find("selector_predecessor.weight") == dg.tensors.end()) return false;

    return true;
}

bool Lfm3HtpSession::load(
        int target_fd,
        size_t target_size,
        const std::string & draft_path,
        int draft_fd,
        const std::string & native_lib_dir,
        uint32_t max_seq_len,
        uint32_t draft_vocab) {
    unload();

    auto t0 = std::chrono::steady_clock::now();
    GgufView tg, dg;
    const bool draft_ok = !draft_path.empty() ? dg.openPath(draft_path) : dg.mapFd(draft_fd, 0);
    if (!tg.mapFd(target_fd, target_size) || !draft_ok) {
        __android_log_print(ANDROID_LOG_ERROR, LFM3_TAG, "Failed to mmap target/draft GGUF");
        return false;
    }

    if (htpdrv_init() != 0) {
        __android_log_print(ANDROID_LOG_ERROR, LFM3_TAG, "htpdrv_init() failed");
        return false;
    }

    {
        struct remote_rpc_control_unsigned_module u {};
        u.domain = CDSP_DOMAIN_ID;
        u.enable = 1;
        int uerr = remote_session_control(DSPRPC_CONTROL_UNSIGNED_MODULE, &u, sizeof(u));
        if (uerr != AEE_SUCCESS) {
            __android_log_print(ANDROID_LOG_WARN, LFM3_TAG, "UNSIGNED_MODULE returned 0x%x", uerr);
        }
    }

    impl_ = new Impl();
    std::vector<std::string> uris;
    if (!native_lib_dir.empty()) {
        std::string p = native_lib_dir;
        if (p.back() != '/') p += '/';
        uris.push_back("file:///" + p + "liblfm3_htp_v79.so?lfm3_htp_iface_skel_handle_invoke&_modver=1.0&_dom=cdsp");
    }
    uris.push_back("file:///liblfm3_htp_v79.so?lfm3_htp_iface_skel_handle_invoke&_modver=1.0&_dom=cdsp");

    int err = AEE_EFAILED;
    for (const auto & uri : uris) {
        err = lfm3_htp_iface_open(uri.c_str(), &impl_->handle);
        if (err == AEE_SUCCESS) {
            __android_log_print(ANDROID_LOG_INFO, LFM3_TAG, "Opened DSP skel: %s", uri.c_str());
            break;
        }
    }
    if (err != AEE_SUCCESS) {
        __android_log_print(ANDROID_LOG_ERROR, LFM3_TAG, "Failed to open liblfm3_htp_v79.so: 0x%x", err);
        unload();
        return false;
    }

    uint32 n_hvx = 0, n_hmx = 0;
    uint64 vtcm_sz = 0;
    if (lfm3_htp_iface_init(impl_->handle, 0, 1, 0, 0, &n_hvx, &n_hmx, &vtcm_sz) != AEE_SUCCESS) {
        __android_log_print(ANDROID_LOG_ERROR, LFM3_TAG, "lfm3_htp_iface_init failed");
        unload();
        return false;
    }

    const uint32_t H = tg.u32_kv["lfm3.embedding_length"];
    const uint32_t FFN = tg.u32_kv["lfm3.feed_forward_length"];
    const uint32_t n_layer = tg.u32_kv["lfm3.block_count"];
    const uint32_t n_swa = tg.u32_kv["lfm3.attention.sliding_window"];
    const auto & embd_t = tg.tensors.at("token_embd.weight");
    const uint32_t V = (uint32_t) embd_t.dims[1];
    const auto & hkv_arr = tg.arr_u32["lfm3.attention.head_count_kv"];
    const auto & swa_arr = tg.arr_u32["lfm3.attention.sliding_window_pattern"];
    const uint32_t df_n_layer = dg.u32_kv["dflash.block_count"];

    uint32_t n_full_attn = 0, n_swa_attn = 0;
    for (uint32_t il = 0; il < n_layer; ++il) {
        if (hkv_arr[il] > 0) {
            if (swa_arr[il]) n_swa_attn++; else n_full_attn++;
        }
    }
    // Power-of-2 ring capacity for SWA layers: must hold n_swa + prefill chunk + verify batch
    uint32_t swa_cap = 512u;
    const uint32_t swa_min = n_swa + LFM3_PREFILL_MAX_BATCH + LFM3_MAX_BATCH;
    while (swa_cap < swa_min) swa_cap <<= 1;

    // Fit requested max_seq_len inside Hexagon CDSP's 32-bit VA budget (~1150 MB KV headroom
    // on top of ~1.69 GB fixed weights/scratch), then step down gracefully if ION alloc fails.
    const size_t bytes_per_tok_full = (size_t) (n_full_attn + df_n_layer) * 2 * 4 * 128 * 2;
    const size_t swa_fixed_bytes    = (size_t) n_swa_attn * 2 * swa_cap * 4 * 128 * 2;
    const size_t kv_va_budget       = 1150ULL * 1024 * 1024;
    if (bytes_per_tok_full > 0 && kv_va_budget > swa_fixed_bytes) {
        const uint32_t va_max_seq = (uint32_t) ((kv_va_budget - swa_fixed_bytes) / bytes_per_tok_full) & ~255u;
        if (va_max_seq >= 2048u && max_seq_len > va_max_seq) {
            max_seq_len = va_max_seq;
        }
    }

    const size_t body_cap   = 900ULL * 1024 * 1024;
    const size_t lm_cap     = q4_tiled_bytes(H, V);
    const size_t embd_cap   = align_up((size_t) V * (H / 256) * sizeof(block_q6_K), 4096);
    const size_t conv_bytes = align_up(13ULL * H * 6 * 4, 4096);
    const size_t scr_bytes  = 48ULL * 1024 * 1024;

    const size_t df_w_cap   = 340ULL * 1024 * 1024;
    const size_t tree_kv_b  = align_up(11ULL * 2 * LFM3_MAX_BATCH * 4 * 128 * 2, 4096);
    const size_t tree_bx_b  = align_up(13ULL * LFM3_MAX_BATCH * H * 4, 4096);
    const size_t tap_tree_b = align_up((size_t) LFM3_PREFILL_MAX_BATCH * 5 * H * 4, 4096);
    const size_t df_scr_b   = 24ULL * 1024 * 1024;

    if (!alloc_ion(impl_->handle, body_cap, impl_->body_buf) ||
        !alloc_ion(impl_->handle, lm_cap, impl_->lm_buf) ||
        !alloc_ion(impl_->handle, embd_cap, impl_->embd_buf) ||
        !alloc_ion(impl_->handle, df_w_cap, impl_->df_buf)) {
        unload();
        return false;
    }

    size_t kv_bytes = 0, df_kv_b = 0;
    uint32_t eff_swa_cap = 0;
    bool kv_ok = false;
    while (max_seq_len >= 2048u) {
        eff_swa_cap = (max_seq_len > swa_cap) ? swa_cap : max_seq_len;
        kv_bytes = align_up(
            (size_t) n_full_attn * 2 * max_seq_len * 4 * 128 * 2 +
            (size_t) n_swa_attn  * 2 * eff_swa_cap * 4 * 128 * 2, 4096);
        df_kv_b  = align_up((size_t) df_n_layer * 2 * max_seq_len * 4 * 128 * 2, 4096);
        if (alloc_ion(impl_->handle, kv_bytes + conv_bytes + scr_bytes, impl_->state_buf) &&
            alloc_ion(impl_->handle, df_kv_b + tree_kv_b + tree_bx_b + tap_tree_b + df_scr_b, impl_->df_state_buf)) {
            kv_ok = true;
            break;
        }
        free_ion(impl_->handle, impl_->state_buf);
        free_ion(impl_->handle, impl_->df_state_buf);
        if (max_seq_len <= 2048u) break;
        max_seq_len = std::max<uint32_t>(2048u, (max_seq_len * 3u / 4u) & ~255u);
    }
    if (!kv_ok) {
        unload();
        return false;
    }
    max_seq_len_ = max_seq_len;
    impl_->safe_rollback_limit = (n_swa_attn > 0 && max_seq_len > swa_cap && eff_swa_cap > n_swa)
            ? (eff_swa_cap - n_swa)
            : UINT32_MAX;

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
    desc.max_seq_len        = max_seq_len;
    desc.rms_eps            = tg.f32_kv["lfm3.attention.layer_norm_rms_epsilon"];
    desc.rope_freq_base     = tg.f32_kv["lfm3.rope.freq_base"];
    desc.rope_freq_base_swa = tg.f32_kv["lfm3.rope.freq_base_swa"];
    desc.lm_head_wtype      = 2; // Two-stage Q4_0 screen -> exact Q6_K rescore on DSP!

    const uint8_t * raw_embd = tg.tensorData("token_embd.weight");
    memcpy(impl_->embd_buf.ptr, raw_embd, (size_t) V * (H / 256) * sizeof(block_q6_K));
    desc.va_tok_embd_raw  = impl_->embd_buf.dsp_va;
    quantize_q6k_rows_to_q4_0_tiled_parallel(raw_embd, nullptr, V, H, impl_->lm_buf.ptr);
    desc.va_lm_head_tiled = impl_->lm_buf.dsp_va;

    size_t body_off = 0;
    auto body_alloc = [&](size_t sz, uint64_t & va_out) -> uint8_t * {
        sz = align_up(sz, 4096);
        uint8_t * p = impl_->body_buf.ptr + body_off;
        va_out = impl_->body_buf.dsp_va + body_off;
        body_off += sz;
        return p;
    };
    auto copy_f32_tg = [&](const std::string & name, size_t n_elems, uint64_t & va_out) {
        memcpy(body_alloc(n_elems * 4, va_out), tg.tensorData(name), n_elems * 4);
    };

    copy_f32_tg("output_norm.weight", H, desc.va_output_norm);
    copy_f32_tg("rope_freqs.weight", 64, desc.va_rope_freqs);

    struct LTask {
        uint8_t * p_gate, * p_up, * p_down, * p_sc_in, * p_sc_out, * p_qkv, * p_attn_out;
        float * p_attn_gate;
    };
    std::vector<LTask> ltasks(desc.n_layer);
    uint32_t attn_idx = 0, conv_idx = 0;
    size_t kv_off = 0;

    for (uint32_t il = 0; il < desc.n_layer; ++il) {
        auto & L = desc.layers[il];
        auto & T = ltasks[il];
        L.is_attn = hkv_arr[il] > 0 ? 1 : 0;
        L.is_swa  = swa_arr[il];
        if (L.is_attn) {
            L.attn_idx = attn_idx++;
            const bool use_ring = (L.is_swa != 0 && max_seq_len > swa_cap);
            L.kv_cap  = use_ring ? swa_cap : max_seq_len;
            L.kv_mask = use_ring ? (swa_cap - 1u) : 0u;
            const size_t half_b = (size_t) L.kv_cap * 4 * 128 * sizeof(uint16_t);
            L.va_k_cache = impl_->state_buf.dsp_va + kv_off;
            kv_off += half_b;
            L.va_v_cache = impl_->state_buf.dsp_va + kv_off;
            kv_off += half_b;
        } else {
            L.conv_idx = conv_idx++;
        }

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
            T.p_qkv       = body_alloc(q4_tiled_bytes(H, H + 1024 + 32), L.va_qkv);
            T.p_attn_out  = body_alloc(q4_tiled_bytes(H, H),             L.va_attn_out);
            T.p_attn_gate = nullptr;
            L.va_attn_gate = 0;
        }
    }
    desc.n_attn_layers = attn_idx;
    desc.n_conv_layers = conv_idx;
    desc.va_kv_cache   = impl_->state_buf.dsp_va;
    desc.va_conv_state = impl_->state_buf.dsp_va + kv_bytes;
    desc.va_scratch    = impl_->state_buf.dsp_va + kv_bytes + conv_bytes;

    {
        std::vector<std::thread> pool;
        for (unsigned tid = 0; tid < 6; ++tid) {
            pool.emplace_back([&, tid]() {
                const size_t exact_q = (size_t) (H / 32)   * (H / 32) * kTileSizeQ4_0;
                const size_t exact_k = (size_t) (512 / 32) * (H / 32) * kTileSizeQ4_0;
                for (uint32_t il = tid; il < desc.n_layer; il += 6) {
                    const auto & L = desc.layers[il]; const auto & T = ltasks[il];
                    std::string pfx = "blk." + std::to_string(il) + ".";
                    repack_q4_0_to_tiled(tg.tensorData(pfx + "ffn_gate.weight"), T.p_gate, H, FFN);
                    repack_q4_0_to_tiled(tg.tensorData(pfx + "ffn_up.weight"),   T.p_up,   H, FFN);
                    repack_q4_0_to_tiled(tg.tensorData(pfx + "ffn_down.weight"), T.p_down, FFN, H);
                    if (!L.is_attn) {
                        repack_q4_0_to_tiled(tg.tensorData(pfx + "shortconv.in_proj.weight"),  T.p_sc_in,  H, 3 * H);
                        repack_q4_0_to_tiled(tg.tensorData(pfx + "shortconv.out_proj.weight"), T.p_sc_out, H, H);
                    } else {
                        repack_q4_0_to_tiled(tg.tensorData(pfx + "attn_q.weight"),    T.p_qkv,                         H, H);
                        repack_q4_0_to_tiled(tg.tensorData(pfx + "attn_k.weight"),    T.p_qkv + exact_q,               H, 512);
                        repack_q4_0_to_tiled(tg.tensorData(pfx + "attn_v.weight"),    T.p_qkv + exact_q + exact_k,     H, 512);
                        repack_q4_0_to_tiled(tg.tensorData(pfx + "attn_gate.weight"), T.p_qkv + exact_q + 2 * exact_k, H, 16);
                        repack_q4_0_to_tiled(tg.tensorData(pfx + "attn_output.weight"), T.p_attn_out, H, H);
                    }
                }
            });
        }
        for (auto & th : pool) th.join();
    }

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
        uint8_t * p = impl_->df_buf.ptr + df_off;
        va_out = impl_->df_buf.dsp_va + df_off;
        df_off += sz;
        return p;
    };

    df.draft_vocab = std::min<uint32_t>(draft_vocab, V);
    if (df.draft_vocab == 48000u && V > 48000u) {
        auto * d2t_ptr = reinterpret_cast<int32_t *>(df_alloc((size_t) df.draft_vocab * sizeof(int32_t), df.va_draft_d2t));
        memcpy(d2t_ptr, kLfm3D2t48k, 48000 * sizeof(int32_t));
        // Ensure all ChatML & tool-calling special tokens are present in the 48k draft vocab
        const int32_t specials[] = { 124899, 124900, 124901, 124902, 125019, 125020, 125021, 125022 };
        uint32_t tail = 47999u;
        for (int32_t sp : specials) {
            if (sp < 0 || static_cast<uint32_t>(sp) >= V) continue;
            bool found = false;
            for (uint32_t i = 0; i < 48000u; ++i) {
                if (d2t_ptr[i] == sp) { found = true; break; }
            }
            if (!found && tail > 47980u) {
                d2t_ptr[tail--] = sp;
            }
        }
        uint8_t * p_dlm = df_alloc(q4_tiled_bytes(H, df.draft_vocab), df.va_draft_lm_head);
        quantize_q6k_rows_to_q4_0_tiled_parallel(raw_embd, d2t_ptr, df.draft_vocab, H, p_dlm);
        df.draft_lm_wtype = 2;
    } else if (df.draft_vocab < V) {
        auto * d2t_ptr = reinterpret_cast<int32_t *>(df_alloc((size_t) df.draft_vocab * sizeof(int32_t), df.va_draft_d2t));
        for (uint32_t i = 0; i < df.draft_vocab; ++i) d2t_ptr[i] = kLfm3D2t48k[i];
        uint8_t * p_dlm = df_alloc(q4_tiled_bytes(H, df.draft_vocab), df.va_draft_lm_head);
        quantize_q6k_rows_to_q4_0_tiled_parallel(raw_embd, d2t_ptr, df.draft_vocab, H, p_dlm);
        df.draft_lm_wtype = 2;
    } else {
        df.draft_lm_wtype   = 2;
        df.va_draft_lm_head = desc.va_lm_head_tiled;
        df.va_draft_d2t     = 0;
    }
    auto copy_f32_dg = [&](const std::string & name, size_t n_elems, uint64_t & va_out) {
        memcpy(df_alloc(n_elems * 4, va_out), dg.tensorData(name), n_elems * 4);
    };

    const uint32_t tap_d = df.n_target_layers * H;
    repack_q4_0_to_tiled(dg.tensorData("fc.weight"), df_alloc(q4_tiled_bytes(tap_d, H), df.va_fc), tap_d, H);
    copy_f32_dg("enc.output_norm.weight", H, df.va_enc_out_norm);
    copy_f32_dg("output_norm.weight",     H, df.va_out_norm);
    repack_q4_0_to_tiled(dg.tensorData("selector_hidden.weight"),
                         df_alloc(q4_tiled_bytes(H, df.selector_rank), df.va_sel_hidden), H, df.selector_rank);

    const size_t sel_q8_bytes = (size_t) V * (df.selector_rank / 32) * sizeof(block_q8_0);
    memcpy(df_alloc(sel_q8_bytes, df.va_sel_prev_q8), dg.tensorData("selector_predecessor.weight"), sel_q8_bytes);
    memcpy(df_alloc(sel_q8_bytes, df.va_sel_next_q8), dg.tensorData("selector_successor.weight"),   sel_q8_bytes);

    const size_t exact_q = (size_t) (H / 32)   * (H / 32) * kTileSizeQ4_0;
    const size_t exact_k = (size_t) (512 / 32) * (H / 32) * kTileSizeQ4_0;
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
        repack_q4_0_to_tiled(dg.tensorData(pfx + "attn_q.weight"), p_qkv,                   H, H);
        repack_q4_0_to_tiled(dg.tensorData(pfx + "attn_k.weight"), p_qkv + exact_q,         H, 512);
        repack_q4_0_to_tiled(dg.tensorData(pfx + "attn_v.weight"), p_qkv + exact_q + exact_k, H, 512);

        repack_q4_0_to_tiled(dg.tensorData(pfx + "attn_output.weight"),    df_alloc(q4_tiled_bytes(H, H),      L.va_attn_out),       H, H);
        repack_q4_0_to_tiled(dg.tensorData(pfx + "attn_conv_proj.weight"), df_alloc(q4_tiled_bytes(H, 512),    L.va_attn_conv_proj), H, 512);
        repack_q4_0_to_tiled(dg.tensorData(pfx + "ffn_conv_proj.weight"),  df_alloc(q4_tiled_bytes(H, 512),    L.va_ffn_conv_proj),  H, 512);
        repack_q4_0_to_tiled(dg.tensorData(pfx + "ffn_gate.weight"),       df_alloc(q4_tiled_bytes(H, df.n_ff),L.va_ffn_gate),       H, df.n_ff);
        repack_q4_0_to_tiled(dg.tensorData(pfx + "ffn_up.weight"),         df_alloc(q4_tiled_bytes(H, df.n_ff),L.va_ffn_up),         H, df.n_ff);
        repack_q4_0_to_tiled(dg.tensorData(pfx + "ffn_down.weight"),       df_alloc(q4_tiled_bytes(df.n_ff, H),L.va_ffn_down),       df.n_ff, H);
    }

    df.va_draft_kv_cache = impl_->df_state_buf.dsp_va;
    df.va_tree_kv        = df.va_draft_kv_cache + df_kv_b;
    df.va_tree_bx        = df.va_tree_kv        + tree_kv_b;
    df.va_tap_tree       = df.va_tree_bx        + tree_bx_b;
    df.va_draft_scratch  = df.va_tap_tree       + tap_tree_b;

    sync_ion_to_dsp(impl_->body_buf); sync_ion_to_dsp(impl_->lm_buf); sync_ion_to_dsp(impl_->embd_buf);
    sync_ion_to_dsp(impl_->state_buf); sync_ion_to_dsp(impl_->df_buf); sync_ion_to_dsp(impl_->df_state_buf);

    if (lfm3_htp_iface_load_model(impl_->handle, reinterpret_cast<const uint8 *>(&desc), (int) sizeof(desc)) != AEE_SUCCESS ||
        lfm3_htp_iface_load_dflash2(impl_->handle, reinterpret_cast<const uint8 *>(&df), (int) sizeof(df)) != AEE_SUCCESS) {
        __android_log_print(ANDROID_LOG_ERROR, LFM3_TAG, "DSP load_model/load_dflash2 failed");
        unload();
        return false;
    }

    loaded_ = true;
    auto t1 = std::chrono::steady_clock::now();
    __android_log_print(ANDROID_LOG_INFO, LFM3_TAG,
            "LFM3_HTP_ENGINE_READY hvx=%u hmx=%u vtcm=%lluKB max_seq=%u (full=%u swa=%u@%u kv=%.1fMB) draft_vocab=%u load=%.2fs",
            n_hvx, n_hmx, (unsigned long long) (vtcm_sz / 1024), max_seq_len,
            n_full_attn, n_swa_attn, eff_swa_cap, (double) (kv_bytes + df_kv_b) / (1024.0 * 1024.0),
            df.draft_vocab, std::chrono::duration<double>(t1 - t0).count());
    return true;
}

bool Lfm3HtpSession::resetState() {
    if (!loaded_ || !impl_) return false;
    impl_->resident_tokens.clear();
    impl_->ckpt_tokens.clear();
    impl_->pending_restore_ckpt = false;
    return lfm3_htp_iface_reset_state(impl_->handle) == AEE_SUCCESS;
}

int Lfm3HtpSession::matchResidentPrefix(const int32_t * tokens, int n_tokens) {
    if (!loaded_ || !impl_ || !tokens || n_tokens <= 0) return 0;
    impl_->pending_restore_ckpt = false;
    const size_t r = impl_->resident_tokens.size();
    if (r > 0 && static_cast<size_t>(n_tokens) > r &&
        memcmp(tokens, impl_->resident_tokens.data(), r * sizeof(int32_t)) == 0) {
        return static_cast<int>(r);
    }
    const size_t c = impl_->ckpt_tokens.size();
    if (c > 0 && static_cast<size_t>(n_tokens) > c && r >= c &&
        (r - c) < impl_->safe_rollback_limit &&
        memcmp(tokens, impl_->ckpt_tokens.data(), c * sizeof(int32_t)) == 0) {
        impl_->resident_tokens.resize(c);
        impl_->pending_restore_ckpt = true;
        return static_cast<int>(c);
    }
    return 0;
}

bool Lfm3HtpSession::prefillWithTaps(
        const int32_t * tokens,
        int n_tokens,
        int start_pos,
        int32_t & out_token,
        double & out_ms) {
    if (!loaded_ || !impl_ || !tokens || n_tokens <= 0) return false;
    if (start_pos == 0) {
        impl_->resident_tokens.clear();
        impl_->ckpt_tokens.clear();
        impl_->pending_restore_ckpt = false;
    } else if (static_cast<size_t>(start_pos) != impl_->resident_tokens.size()) {
        // State position mismatch; clear resident tracking so we never falsely reuse.
        impl_->resident_tokens.clear();
        impl_->ckpt_tokens.clear();
        impl_->pending_restore_ckpt = false;
    }

    // Snapshot conv_state right before trailing <think></think> (124901, 124902) when present,
    // because multi-tool / multi-turn ChatML templates strip empty <think></think> from history.
    int ckpt_rel = n_tokens;
    if (n_tokens >= 3 && tokens[n_tokens - 2] == 124901 && tokens[n_tokens - 1] == 124902) {
        ckpt_rel = n_tokens - 2;
    }

    uint64 total_us = 0;
    int32 tok = -1;
    float ml = 0.0f;
    int offset = 0;
    while (offset < n_tokens) {
        int chunk = std::min<int>(n_tokens - offset, LFM3_PREFILL_MAX_BATCH);
        if (offset < ckpt_rel && offset + chunk > ckpt_rel) {
            chunk = ckpt_rel - offset;
        }
        const bool is_last = (offset + chunk == n_tokens);
        const bool do_save_ckpt = (offset + chunk == ckpt_rel);
        uint32 flags = LFM3_FWD_FLAG_CAPTURE_TAPS | (is_last ? 0u : LFM3_FWD_FLAG_NO_LOGITS);
        if (offset == 0 && impl_->pending_restore_ckpt) {
            flags |= LFM3_FWD_FLAG_RESTORE_CONV_CKPT;
            impl_->pending_restore_ckpt = false;
        }
        if (do_save_ckpt) {
            flags |= LFM3_FWD_FLAG_SAVE_CONV_CKPT;
        }
        uint64 us = 0;
        int err = lfm3_htp_iface_forward_tokens(
                impl_->handle,
                reinterpret_cast<const int32 *>(tokens + offset),
                chunk,
                (int32) (start_pos + offset),
                flags,
                &tok,
                &ml,
                &us);
        if (err != AEE_SUCCESS) {
            __android_log_print(ANDROID_LOG_ERROR, LFM3_TAG, "prefillWithTaps failed at off=%d: 0x%x", offset, err);
            impl_->resident_tokens.clear();
            impl_->ckpt_tokens.clear();
            impl_->pending_restore_ckpt = false;
            return false;
        }
        total_us += us;
        offset += chunk;
    }
    if (static_cast<size_t>(start_pos) == impl_->resident_tokens.size()) {
        impl_->resident_tokens.insert(impl_->resident_tokens.end(), tokens, tokens + n_tokens);
        impl_->ckpt_tokens.assign(
                impl_->resident_tokens.begin(),
                impl_->resident_tokens.begin() + static_cast<ptrdiff_t>(start_pos + ckpt_rel));
    }
    out_token = tok;
    out_ms = (double) total_us / 1000.0;
    return true;
}

bool Lfm3HtpSession::specStep(
        int32_t anchor_tok,
        int32_t cur_pos,
        uint32_t tree_size,
        float temp,
        int32_t top_k,
        uint64_t rng_seed,
        int32_t * out_tokens,
        int max_out_tokens,
        int32_t & out_n_accepted,
        double & out_draft_ms,
        double & out_verify_ms,
        double & out_commit_ms) {
    if (!loaded_ || !impl_ || !out_tokens || max_out_tokens <= 0) return false;
    int32 n_acc = 0;
    uint64 du = 0, vu = 0, cu = 0;
    int err = lfm3_htp_iface_spec_step(
            impl_->handle,
            (int32) anchor_tok,
            (int32) cur_pos,
            (uint32) tree_size,
            temp,
            (int32) top_k,
            (uint64) rng_seed,
            0u,
            reinterpret_cast<int32 *>(out_tokens),
            max_out_tokens,
            &n_acc,
            &du,
            &vu,
            &cu);
    if (err != AEE_SUCCESS) {
        __android_log_print(ANDROID_LOG_ERROR, LFM3_TAG, "specStep failed at pos=%d: 0x%x", cur_pos, err);
        impl_->resident_tokens.clear();
        return false;
    }
    // spec_step commits `anchor_tok` at cur_pos and `out_tokens[0..n_acc-2]` at cur_pos+1..cur_pos+n_acc-1.
    // `out_tokens[n_acc-1]` is the next anchor (not yet committed to KV/short-conv).
    if (n_acc > 0 && static_cast<size_t>(cur_pos) == impl_->resident_tokens.size()) {
        impl_->resident_tokens.push_back(anchor_tok);
        for (int32 i = 0; i + 1 < n_acc; ++i) {
            impl_->resident_tokens.push_back(out_tokens[i]);
        }
    } else if (n_acc > 0) {
        impl_->resident_tokens.clear();
    }
    out_n_accepted = n_acc;
    out_draft_ms   = (double) du / 1000.0;
    out_verify_ms  = (double) vu / 1000.0;
    out_commit_ms  = (double) cu / 1000.0;
    return true;
}

void Lfm3HtpSession::unload() {
    loaded_ = false;
    if (!impl_) return;
    free_ion(impl_->handle, impl_->df_state_buf);
    free_ion(impl_->handle, impl_->df_buf);
    free_ion(impl_->handle, impl_->state_buf);
    free_ion(impl_->handle, impl_->embd_buf);
    free_ion(impl_->handle, impl_->lm_buf);
    free_ion(impl_->handle, impl_->body_buf);
    if (impl_->handle) {
        lfm3_htp_iface_stop(impl_->handle);
        lfm3_htp_iface_close(impl_->handle);
        impl_->handle = 0;
    }
    delete impl_;
    impl_ = nullptr;
}

} // namespace bindx
