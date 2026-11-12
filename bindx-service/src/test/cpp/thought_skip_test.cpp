// Host test for thought_skip.h. Build and run from bindx-platform:
//   g++ -std=c++17 -I bindx-service/src/main/cpp bindx-service/src/test/cpp/thought_skip_test.cpp -o thought_skip_test && ./thought_skip_test
#include <cstdio>

#include "thought_skip.h"

static int g_failed = 0;

static void check(bool ok, const char* what) {
    if (!ok) {
        std::printf("FAIL: %s\n", what);
        g_failed++;
    }
}

int main() {
    // Gemma 4 E2B/E4B: thinking-off stops at <|turn>model. The render differs from thinking-on.
    check(!bindx::prefill_thought_skip(false, true), "E2B owns thinking-off, no empty channel");
    // Gemma 4 31B and Qwen: the template already wrote its end tag.
    check(!bindx::prefill_thought_skip(true, true), "closed template is not prefilled again");
    check(!bindx::prefill_thought_skip(true, false), "closed template that ignores the flag is not prefilled again");
    // A template that ignores enable_thinking and did not close still gets its own markers.
    check(bindx::prefill_thought_skip(false, false), "ignored flag still gets the empty block");
    if (g_failed == 0) std::printf("thought_skip_test: all passed\n");
    return g_failed == 0 ? 0 : 1;
}
