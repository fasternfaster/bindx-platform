#pragma once

#include <string>
#include <vector>
#include <unordered_map>
#include <map>
#include <algorithm>
#include <cstdint>
#include <cstring>
#include <cctype>

// Include embedded CLIP merges from stable-diffusion.cpp
#include "../stable-diffusion.cpp/src/tokenizers/vocab/clip_merges.hpp"

class ClipFastTokenizer {
public:
    static ClipFastTokenizer& getInstance() {
        static ClipFastTokenizer instance;
        return instance;
    }

    ClipFastTokenizer() {
        init();
    }

    std::vector<int32_t> encodePrompt(const std::string& prompt, size_t maxLen = 77) {
        std::vector<int32_t> result;
        result.reserve(maxLen);
        result.push_back(49406); // BOS: <|startoftext|>

        if (prompt.empty()) {
            while (result.size() < maxLen) {
                result.push_back(49407); // EOS / pad
            }
            return result;
        }

        // 1. Lowercase and split into words
        std::string text = prompt;
        std::transform(text.begin(), text.end(), text.begin(), [](unsigned char c) {
            return std::tolower(c);
        });

        std::vector<std::string> words;
        std::string current;
        for (char c : text) {
            if (std::isalnum(static_cast<unsigned char>(c)) || c == '\'') {
                current += c;
            } else {
                if (!current.empty()) {
                    words.push_back(current);
                    current.clear();
                }
                if (!std::isspace(static_cast<unsigned char>(c))) {
                    words.push_back(std::string(1, c));
                }
            }
        }
        if (!current.empty()) {
            words.push_back(current);
        }

        // 2. Tokenize each word
        for (const auto& w : words) {
            if (result.size() >= maxLen - 1) break;
            auto wordTokens = bpe(w);
            for (int32_t tok : wordTokens) {
                if (result.size() >= maxLen - 1) break;
                result.push_back(tok);
            }
        }

        // 3. Append EOS and pad to maxLen
        while (result.size() < maxLen) {
            result.push_back(49407); // EOS: <|endoftext|>
        }
        return result;
    }

private:
    std::unordered_map<std::string, int32_t> encoder_;
    std::map<std::pair<std::string, std::string>, int> bpeRanks_;

    void init() {
        int id = 0;
        // Printable ASCII
        for (int b = 33; b <= 126; ++b) {
            std::string s(1, static_cast<char>(b));
            encoder_[s] = id++;
        }
        // Extended latin
        for (int b = 161; b <= 172; ++b) {
            std::string s(1, static_cast<char>(b));
            encoder_[s] = id++;
        }
        for (int b = 174; b <= 255; ++b) {
            std::string s(1, static_cast<char>(b));
            encoder_[s] = id++;
        }
        // Others
        for (int b = 0; b < 256; ++b) {
            std::string s(1, static_cast<char>(b));
            if (encoder_.find(s) == encoder_.end()) {
                encoder_[s] = id++;
            }
        }
        // With </w>
        std::vector<std::string> baseTokens;
        for (const auto& pair : encoder_) {
            baseTokens.push_back(pair.first);
        }
        for (const auto& s : baseTokens) {
            encoder_[s + "</w>"] = id++;
        }

        // Load merges from clip_merges_utf8_c_str
        const char* p = reinterpret_cast<const char*>(clip_merges_utf8_c_str);
        size_t len = sizeof(clip_merges_utf8_c_str);
        size_t pos = 0;
        // Skip header
        while (pos < len && p[pos] != '\n') pos++;
        if (pos < len) pos++;

        int rank = 0;
        while (pos < len) {
            size_t start = pos;
            while (pos < len && p[pos] != '\n' && p[pos] != '\r') pos++;
            if (pos > start) {
                std::string line(p + start, pos - start);
                size_t sp = line.find(' ');
                if (sp != std::string::npos) {
                    std::string fst = line.substr(0, sp);
                    std::string snd = line.substr(sp + 1);
                    bpeRanks_[{fst, snd}] = rank++;
                    std::string merged = fst + snd;
                    if (encoder_.find(merged) == encoder_.end()) {
                        encoder_[merged] = id++;
                    }
                }
            }
            while (pos < len && (p[pos] == '\n' || p[pos] == '\r')) pos++;
        }
        encoder_["<|startoftext|>"] = 49406;
        encoder_["<|endoftext|>"] = 49407;
    }

    std::vector<int32_t> bpe(const std::string& token) {
        if (token.empty()) return {};
        std::vector<std::string> word;
        for (size_t i = 0; i < token.size(); ++i) {
            std::string s(1, token[i]);
            if (i == token.size() - 1) {
                s += "</w>";
            }
            word.push_back(s);
        }

        while (word.size() > 1) {
            // Find pair with lowest rank
            int minRank = 1000000;
            int bestIdx = -1;
            for (size_t i = 0; i < word.size() - 1; ++i) {
                auto it = bpeRanks_.find({word[i], word[i + 1]});
                if (it != bpeRanks_.end() && it->second < minRank) {
                    minRank = it->second;
                    bestIdx = static_cast<int>(i);
                }
            }
            if (bestIdx == -1) break;

            // Merge bestIdx and bestIdx + 1
            std::vector<std::string> nextWord;
            for (size_t i = 0; i < word.size(); ++i) {
                if (static_cast<int>(i) == bestIdx) {
                    nextWord.push_back(word[i] + word[i + 1]);
                    i++; // skip next
                } else {
                    nextWord.push_back(word[i]);
                }
            }
            word = std::move(nextWord);
        }

        std::vector<int32_t> tokenIds;
        for (const auto& part : word) {
            auto it = encoder_.find(part);
            if (it != encoder_.end()) {
                tokenIds.push_back(it->second);
            }
        }
        return tokenIds;
    }
};
