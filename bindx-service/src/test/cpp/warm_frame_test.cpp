// Host test for warm_frame.h. Build and run from bindx-platform:
//   g++ -std=c++17 -I bindx-service/src/main/cpp bindx-service/src/test/cpp/warm_frame_test.cpp -o warm_frame_test && ./warm_frame_test
#include <cstdio>
#include <string>

#include "warm_frame.h"

static int g_failed = 0;

static void check(bool ok, const char* what) {
    if (!ok) {
        std::printf("FAIL: %s\n", what);
        g_failed++;
    }
}

int main() {
    // Gemma-style render of [user U1, assistant A1, user U2] with the generation prompt on.
    const std::string gemma =
        "<bos><|turn>user\nBXWARMPROBEU1<turn|>\n<|turn>model\nBXWARMPROBEA1<turn|>\n"
        "<|turn>user\nBXWARMPROBEU2<turn|>\n<|turn>model\n";
    bindx::WarmFrame frame;
    check(bindx::split_warm_frame(gemma, frame), "gemma render splits");
    check(frame.before == "<turn|>\n<|turn>user\n", "before closes the reply and opens the user turn");
    check(frame.after == "<turn|>\n<|turn>model\n", "after closes the user turn and opens the reply");
    const std::string warm = frame.before + "hi how are you" + frame.after;
    check(warm == "<turn|>\n<|turn>user\nhi how are you<turn|>\n<|turn>model\n", "framed follow-up carries turn markers");

    // ChatML style.
    const std::string chatml =
        "<|im_start|>user\nBXWARMPROBEU1<|im_end|>\n<|im_start|>assistant\nBXWARMPROBEA1<|im_end|>\n"
        "<|im_start|>user\nBXWARMPROBEU2<|im_end|>\n<|im_start|>assistant\n";
    check(bindx::split_warm_frame(chatml, frame), "chatml render splits");
    check(frame.before == "<|im_end|>\n<|im_start|>user\n", "chatml before");

    // A template that drops the assistant text cannot be framed.
    check(!bindx::split_warm_frame("<bos>user BXWARMPROBEU1 BXWARMPROBEU2 model", frame), "missing reply sentinel fails");
    // Sentinels back to back have no turn boundary.
    check(!bindx::split_warm_frame("BXWARMPROBEA1BXWARMPROBEU2 tail", frame), "no boundary fails");
    // A sentinel that repeats is ambiguous.
    check(!bindx::split_warm_frame(gemma + "BXWARMPROBEU2", frame), "repeated user sentinel fails");

    if (g_failed == 0) std::printf("warm_frame_test: all passed\n");
    return g_failed == 0 ? 0 : 1;
}