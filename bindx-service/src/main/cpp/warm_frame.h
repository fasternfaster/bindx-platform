// Frames one follow-up user turn for a reused (warm) llama context.
// The KV already ends inside the previous model reply. The model needs the template's own
// end-of-turn, user-turn open, user-turn close and generation prompt around the new text,
// or it ends its reply at the first token. The frame is cut out of a real template render
// of a probe conversation so it fits whatever template the GGUF ships.
#pragma once

#include <cstring>
#include <string>

namespace bindx {

constexpr const char* kWarmProbeUser1 = "BXWARMPROBEU1";
constexpr const char* kWarmProbeAssistant = "BXWARMPROBEA1";
constexpr const char* kWarmProbeUser2 = "BXWARMPROBEU2";

struct WarmFrame {
    std::string before;  // from the end of the assistant reply to the start of the new user text
    std::string after;   // from the end of the new user text to the end of the generation prompt
};

// `rendered` is the template output for [user U1, assistant A1, user U2] with the generation prompt on.
inline bool split_warm_frame(const std::string& rendered, WarmFrame& out) {
    const size_t a_len = std::strlen(kWarmProbeAssistant);
    const size_t u2_len = std::strlen(kWarmProbeUser2);
    const size_t a = rendered.find(kWarmProbeAssistant);
    if (a == std::string::npos || rendered.find(kWarmProbeAssistant, a + a_len) != std::string::npos) return false;
    const size_t after_a = a + a_len;
    const size_t u2 = rendered.find(kWarmProbeUser2, after_a);
    if (u2 == std::string::npos || rendered.find(kWarmProbeUser2, u2 + u2_len) != std::string::npos) return false;
    out.before = rendered.substr(after_a, u2 - after_a);
    out.after = rendered.substr(u2 + u2_len);
    // No turn boundary between the reply and the new text means the template cannot frame a follow-up.
    return !out.before.empty() && !out.after.empty();
}

}  // namespace bindx