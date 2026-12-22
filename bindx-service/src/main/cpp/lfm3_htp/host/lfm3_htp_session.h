#pragma once

#include <cstddef>
#include <cstdint>
#include <string>

namespace bindx {

// Dedicated Hexagon HTP (v79+) LFM3 + DFlash2 speculative decoding engine session.
// Reads published Q4_0 GGUF weights directly from target_fd + draft_path, repacks them
// into HMX-friendly tile layouts inside zero-copy ION/rpcmem buffers, and executes
// single-RPC `draft -> 32-node tree-verify -> accept -> commit` cycles on HTP0.
class Lfm3HtpSession {
public:
    Lfm3HtpSession() = default;
    ~Lfm3HtpSession();

    Lfm3HtpSession(const Lfm3HtpSession &) = delete;
    Lfm3HtpSession & operator=(const Lfm3HtpSession &) = delete;

    // Lightweight GGUF header check (< 1 ms, zero weight I/O).
    // Returns true iff target_fd is an LFM3-1.7B Q4_0/Q6_K model and draft_path is a
    // compatible DFlash2 Q4_0 drafter.
    static bool isEligibleGguf(int target_fd, size_t target_size, const std::string & draft_path, int draft_fd = -1);

    // Opens liblfm3_htp_v79.so via FastRPC unsigned PD, repacks weights, and loads both
    // models onto HTP0. Returns false on any error (caller falls back to LlamaEngine).
    bool load(
        int target_fd,
        size_t target_size,
        const std::string & draft_path,
        int draft_fd,
        const std::string & native_lib_dir,
        uint32_t max_seq_len = 4096,
        uint32_t draft_vocab = 48000);

    bool isLoaded() const { return loaded_; }
    uint32_t maxSeqLen() const { return max_seq_len_; }

    // Resets KV cache and short-conv recurrent states for a new conversation.
    bool resetState();

    // Returns the number of leading prompt tokens that EXACTLY match the entire
    // sequence currently resident in HTP0's KV + short-conv + DFlash2 KV cache
    // (returns 0 if the resident cache is empty or does not match an exact prefix
    // of `tokens[0..n_tokens-1]`, or if `n_tokens <= resident_count`).
    int matchResidentPrefix(const int32_t * tokens, int n_tokens) const;

    // Prefills `n_tokens` starting at `start_pos` in chunks of <= LFM3_PREFILL_MAX_BATCH (128),
    // capturing target feature taps [3, 7, 11, 19, 23] and injecting them into DFlash2's KV cache.
    // Returns the argmax next token after the final prompt token in `out_token`.
    bool prefillWithTaps(
        const int32_t * tokens,
        int n_tokens,
        int start_pos,
        int32_t & out_token,
        double & out_ms);

    // Executes one full single-RPC `draft -> tree-verify -> accept -> commit` cycle on HTP0.
    bool specStep(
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
        double & out_commit_ms);

    void unload();

private:
    struct Impl;
    Impl * impl_ = nullptr;
    bool loaded_ = false;
    uint32_t max_seq_len_ = 0;
};

} // namespace bindx
