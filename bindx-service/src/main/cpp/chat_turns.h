// Splits flat Spoke/Playground transcripts ("System: ...\n\nUser: ...\nAssistant: ...\n\nUser: ...")
// into structured role/content turns for llama.cpp chat templates on cold prefills.
// Pure header so host C++ tests can include it directly without JNI or llama.cpp.
#pragma once

#include <cstddef>
#include <string>
#include <vector>

namespace bindx {

struct ChatTurn {
    std::string role;
    std::string content;
};

namespace detail {

inline std::string trim_chat_ws(const std::string& s) {
    const size_t start = s.find_first_not_of(" \t\r\n");
    if (start == std::string::npos) return "";
    const size_t end = s.find_last_not_of(" \t\r\n");
    return s.substr(start, end - start + 1);
}

inline void append_chat_turn(std::vector<ChatTurn>& out, const std::string& role, const std::string& raw) {
    const std::string text = trim_chat_ws(raw);
    if (text.empty()) return;
    if (!out.empty() && out.back().role == role) {
        out.back().content += "\n\n";
        out.back().content += text;
        return;
    }
    out.push_back(ChatTurn{role, text});
}

struct TurnMarker {
    size_t pos;
    size_t len;
    const char* role;
};

}  // namespace detail

inline std::vector<ChatTurn> parse_spoke_chat_turns(const std::string& source) {
    std::vector<ChatTurn> out;
    std::string rest = source;

    const std::string sys_prefix = "System: ";
    if (rest.rfind(sys_prefix, 0) == 0) {
        // Support both LF and CRLF blank-line separators.
        size_t sep = rest.find("\n\n");
        size_t sep_len = 2;
        const size_t crlf_sep = rest.find("\r\n\r\n");
        if (crlf_sep != std::string::npos && (sep == std::string::npos || crlf_sep < sep)) {
            sep = crlf_sep;
            sep_len = 4;
        }
        if (sep != std::string::npos) {
            const std::string sys = detail::trim_chat_ws(rest.substr(sys_prefix.size(), sep - sys_prefix.size()));
            if (!sys.empty()) {
                out.push_back(ChatTurn{"system", sys});
            }
            rest = rest.substr(sep + sep_len);
        }
    }

    const std::string trimmed_rest = detail::trim_chat_ws(rest);
    if (trimmed_rest.empty()) return out;

    const std::string user_marker = "User: ";
    const std::string assistant_marker = "Assistant: ";

    std::vector<detail::TurnMarker> markers;
    size_t first_user_idx = std::string::npos;
    size_t i = 0;
    while (i < rest.size()) {
        const bool at_line_start = (i == 0 || rest[i - 1] == '\n');
        if (at_line_start) {
            if (rest.compare(i, user_marker.size(), user_marker) == 0) {
                if (first_user_idx == std::string::npos) {
                    first_user_idx = markers.size();
                }
                markers.push_back(detail::TurnMarker{i, user_marker.size(), "user"});
                i += user_marker.size();
                continue;
            }
            if (rest.compare(i, assistant_marker.size(), assistant_marker) == 0) {
                markers.push_back(detail::TurnMarker{i, assistant_marker.size(), "assistant"});
                i += assistant_marker.size();
                continue;
            }
        }
        ++i;
    }

    // Only split into multi-turn roles when at least one "User: " marker exists.
    // This guards Turn-1 prompts that happen to contain "Assistant: ..." from being
    // misclassified or producing an invalid leading-assistant turn.
    if (first_user_idx == std::string::npos) {
        out.push_back(ChatTurn{"user", trimmed_rest});
        return out;
    }

    const size_t first_user_pos = markers[first_user_idx].pos;
    if (first_user_pos > 0) {
        detail::append_chat_turn(out, "user", rest.substr(0, first_user_pos));
    }

    for (size_t m = first_user_idx; m < markers.size(); ++m) {
        const size_t content_start = markers[m].pos + markers[m].len;
        const size_t content_end = (m + 1 < markers.size()) ? markers[m + 1].pos : rest.size();
        detail::append_chat_turn(out, markers[m].role, rest.substr(content_start, content_end - content_start));
    }

    const bool has_non_system = !out.empty() && out.back().role != "system";
    if (!has_non_system) {
        out.push_back(ChatTurn{"user", trimmed_rest});
    }
    return out;
}

}  // namespace bindx
