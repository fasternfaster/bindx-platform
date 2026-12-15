// Host test for chat_turns.h. Build and run from bindx-platform:
//   g++ -std=c++17 -I bindx-service/src/main/cpp bindx-service/src/test/cpp/chat_turns_test.cpp -o chat_turns_test && ./chat_turns_test
#include <cstdio>
#include <string>
#include <vector>

#include "chat_turns.h"

static int g_failed = 0;

static void check(bool ok, const char* what) {
    if (!ok) {
        std::printf("FAIL: %s\n", what);
        g_failed++;
    }
}

int main() {
    // 1. Single-turn user without markers.
    {
        const auto turns = bindx::parse_spoke_chat_turns("Hello there");
        check(turns.size() == 1, "single user size");
        check(turns[0].role == "user" && turns[0].content == "Hello there", "single user content");
    }

    // 2. System + single user without User: marker.
    {
        const auto turns = bindx::parse_spoke_chat_turns("System: Be brief.\n\nWhat is 2+2?");
        check(turns.size() == 2, "sys + user size");
        check(turns[0].role == "system" && turns[0].content == "Be brief.", "sys content");
        check(turns[1].role == "user" && turns[1].content == "What is 2+2?", "user after sys");
    }

    // 3. Multi-turn System / User / Assistant / User.
    {
        const std::string prompt =
            "System: Helpful.\n\n"
            "User: Hi\n"
            "Assistant: Hello!\n\n"
            "User: How are you?";
        const auto turns = bindx::parse_spoke_chat_turns(prompt);
        check(turns.size() == 4, "multi-turn size");
        check(turns[0].role == "system" && turns[0].content == "Helpful.", "mt sys");
        check(turns[1].role == "user" && turns[1].content == "Hi", "mt u1");
        check(turns[2].role == "assistant" && turns[2].content == "Hello!", "mt a1");
        check(turns[3].role == "user" && turns[3].content == "How are you?", "mt u2");
    }

    // 4. Consecutive User turns (e.g. Context Memory Anchor + User:) merge with \n\n.
    {
        const std::string prompt =
            "[Context Memory Anchor: prior summary]\n\n"
            "User: Follow up\n"
            "Assistant: Sure\n\n"
            "User: Next";
        const auto turns = bindx::parse_spoke_chat_turns(prompt);
        check(turns.size() == 3, "anchor merge size");
        check(turns[0].role == "user" &&
                  turns[0].content == "[Context Memory Anchor: prior summary]\n\nFollow up",
              "anchor merged with user");
        check(turns[1].role == "assistant" && turns[1].content == "Sure", "anchor a1");
        check(turns[2].role == "user" && turns[2].content == "Next", "anchor u2");
    }

    // 5. Consecutive Assistant turns (e.g. tool preface + tool result + answer) merge with \n\n.
    {
        const std::string prompt =
            "User: Check weather\n"
            "Assistant: Let me check.\n\n"
            "Assistant: weather: Sunny 72F\n\n"
            "Assistant: It is sunny and 72F.\n\n"
            "User: Thanks";
        const auto turns = bindx::parse_spoke_chat_turns(prompt);
        check(turns.size() == 3, "consecutive assistant merge size");
        check(turns[0].role == "user" && turns[0].content == "Check weather", "ca u1");
        check(turns[1].role == "assistant" &&
                  turns[1].content == "Let me check.\n\nweather: Sunny 72F\n\nIt is sunny and 72F.",
              "ca merged assistant");
        check(turns[2].role == "user" && turns[2].content == "Thanks", "ca u2");
    }

    // 6. Turn-1 prompt containing "Assistant: hello" without any "User: " stays single user.
    {
        const std::string prompt = "Please parse this log:\nAssistant: hello";
        const auto turns = bindx::parse_spoke_chat_turns(prompt);
        check(turns.size() == 1, "turn-1 guard size");
        check(turns[0].role == "user" && turns[0].content == prompt, "turn-1 guard content");
    }

    // 7. CRLF handling.
    {
        const std::string prompt = "System: Sys\r\n\r\nUser: U1\r\nAssistant: A1\r\n\r\nUser: U2";
        const auto turns = bindx::parse_spoke_chat_turns(prompt);
        check(turns.size() == 4, "crlf size");
        check(turns[0].role == "system" && turns[0].content == "Sys", "crlf sys");
        check(turns[1].role == "user" && turns[1].content == "U1", "crlf u1");
        check(turns[2].role == "assistant" && turns[2].content == "A1", "crlf a1");
        check(turns[3].role == "user" && turns[3].content == "U2", "crlf u2");
    }

    if (g_failed == 0) {
        std::printf("PASS: all chat_turns tests\n");
    }
    return g_failed == 0 ? 0 : 1;
}
