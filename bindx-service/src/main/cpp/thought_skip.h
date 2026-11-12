// Whether a thinking-off turn gets an empty thought block appended after the chat template.
// A template that already closed its thought (Gemma 4 12B/26B/31B write
// <|channel>thought\n<channel|>, Qwen writes </think>) is left alone.
// A template whose enable_thinking=false render differs from enable_thinking=true
// owns that render: Gemma 4 E2B/E4B stop at <|turn>model, and an empty thought
// channel makes them write the chain of thought as the answer.
// A template that ignores the flag still needs the skip, in its own markers.
#pragma once

namespace bindx {

inline bool prefill_thought_skip(bool template_closed_thinking, bool template_owns_thinking_off) {
    return !template_closed_thinking && !template_owns_thinking_off;
}

}  // namespace bindx
