// jstring / UTF-8 helpers, turn callbacks, token counting, chat templates, warm turns and ThoughtStandardizer.
// Part of llama_engine.cpp: #included there, in this order, so the whole engine stays one
// translation unit and its file-static state stays private. Not compiled on its own.

// Safely converts arbitrary UTF-8 / byte data into a valid Java UTF-16 jstring, replacing
// invalid/stray bytes with U+FFFD to avoid Android CheckJNI Modified-UTF8 aborts.
static jstring create_safe_jstring(JNIEnv* env, const std::string& utf8) {
    std::vector<jchar> u16;
    u16.reserve(utf8.size());
    const uint8_t* p = reinterpret_cast<const uint8_t*>(utf8.data());
    const uint8_t* end = p + utf8.size();

    while (p < end) {
        uint8_t c = *p;
        if (c < 0x80) {
            u16.push_back(static_cast<jchar>(c));
            p += 1;
        } else if ((c & 0xE0) == 0xC0) {
            if (p + 1 < end && (p[1] & 0xC0) == 0x80) {
                uint32_t cp = ((c & 0x1F) << 6) | (p[1] & 0x3F);
                if (cp >= 0x80) {
                    u16.push_back(static_cast<jchar>(cp));
                    p += 2;
                    continue;
                }
            }
            u16.push_back(0xFFFD);
            p += 1;
        } else if ((c & 0xF0) == 0xE0) {
            if (p + 2 < end && (p[1] & 0xC0) == 0x80 && (p[2] & 0xC0) == 0x80) {
                uint32_t cp = ((c & 0x0F) << 12) | ((p[1] & 0x3F) << 6) | (p[2] & 0x3F);
                if (cp >= 0x800 && (cp < 0xD800 || cp > 0xDFFF)) {
                    u16.push_back(static_cast<jchar>(cp));
                    p += 3;
                    continue;
                }
            }
            u16.push_back(0xFFFD);
            p += 1;
        } else if ((c & 0xF8) == 0xF0) {
            if (p + 3 < end && (p[1] & 0xC0) == 0x80 && (p[2] & 0xC0) == 0x80 && (p[3] & 0xC0) == 0x80) {
                uint32_t cp = ((c & 0x07) << 18) | ((p[1] & 0x3F) << 12) | ((p[2] & 0x3F) << 6) | (p[3] & 0x3F);
                if (cp >= 0x10000 && cp <= 0x10FFFF) {
                    cp -= 0x10000;
                    u16.push_back(static_cast<jchar>(0xD800 + (cp >> 10)));
                    u16.push_back(static_cast<jchar>(0xDC00 + (cp & 0x3FF)));
                    p += 4;
                    continue;
                }
            }
            u16.push_back(0xFFFD);
            p += 1;
        } else {
            u16.push_back(0xFFFD);
            p += 1;
        }
    }
    return env->NewString(u16.data(), static_cast<jsize>(u16.size()));
}

// Determines the number of trailing bytes at the end of `s` that form an incomplete multi-byte UTF-8 sequence.
// Returns 0 if `s` ends on a complete UTF-8 boundary (or contains trailing bytes that cannot form a valid sequence).
static size_t get_trailing_incomplete_utf8_bytes(const std::string& s) {
    if (s.empty()) return 0;

    size_t len = s.size();
    for (size_t i = 1; i <= 4 && i <= len; ++i) {
        unsigned char c = static_cast<unsigned char>(s[len - i]);
        if ((c & 0xC0) != 0x80) {
            // Found the lead byte of the trailing sequence
            size_t expected = 1;
            if ((c & 0x80) == 0x00) {
                expected = 1;
            } else if ((c & 0xE0) == 0xC0) {
                expected = 2;
            } else if ((c & 0xF0) == 0xE0) {
                expected = 3;
            } else if ((c & 0xF8) == 0xF0) {
                expected = 4;
            } else {
                return 0; // Invalid lead byte (>= 0xF8)
            }

            if (i < expected) {
                return i; // `i` bytes accumulated so far, `expected` needed
            } else {
                return 0; // Complete sequence
            }
        }
    }
    return 0;
}

static jmethodID turn_method(JNIEnv* env, jclass clazz, const char* name, const char* sig) {
    jmethodID method = env->GetMethodID(clazz, name, sig);
    if (env->ExceptionCheck()) {
        env->ExceptionClear();
        return nullptr;
    }
    return method;
}

static void call_turn_beat(JNIEnv* env, jobject engine, jmethodID method, jint context_tokens) {
    if (engine == nullptr || method == nullptr || env->ExceptionCheck()) return;
    env->CallVoidMethod(engine, method, context_tokens);
    if (env->ExceptionCheck()) env->ExceptionClear();
}

static void call_turn_prefill(JNIEnv* env, jobject engine, jmethodID method, jint prompt_tokens, jlong prefill_ms) {
    if (engine == nullptr || method == nullptr || env->ExceptionCheck()) return;
    env->CallVoidMethod(engine, method, prompt_tokens, prefill_ms);
    if (env->ExceptionCheck()) env->ExceptionClear();
}

static void call_audio_chunk(JNIEnv* env, jobject engine, jmethodID method, const char* pcm_data, size_t pcm_len, int32_t sample_rate) {
    if (engine == nullptr || method == nullptr || pcm_data == nullptr || pcm_len == 0 || env->ExceptionCheck()) return;
    jbyteArray jarr = env->NewByteArray(static_cast<jsize>(pcm_len));
    if (jarr == nullptr || env->ExceptionCheck()) {
        env->ExceptionClear();
        return;
    }
    env->SetByteArrayRegion(jarr, 0, static_cast<jsize>(pcm_len), reinterpret_cast<const jbyte*>(pcm_data));
    env->CallVoidMethod(engine, method, jarr, static_cast<jint>(sample_rate));
    env->DeleteLocalRef(jarr);
    if (env->ExceptionCheck()) env->ExceptionClear();
}

static void call_turn_counts(
    JNIEnv* env,
    jobject engine,
    jmethodID method,
    jint prompt_tokens,
    jint completion_tokens,
    jint context_tokens,
    jlong prefill_ms,
    jint finish_code,
    const MediaEvalStats& media
) {
    if (engine == nullptr || method == nullptr || env->ExceptionCheck()) return;
    env->CallVoidMethod(engine, method, prompt_tokens, completion_tokens, context_tokens, prefill_ms, finish_code,
                        static_cast<jint>(media.image_count), static_cast<jint>(media.image_tokens),
                        static_cast<jlong>(std::llround(media.preprocess_ms)), static_cast<jlong>(std::llround(media.encode_ms)),
                        static_cast<jint>(media.audio_tokens), static_cast<jlong>(std::llround(media.audio_encode_ms)));
    if (env->ExceptionCheck()) env->ExceptionClear();
}

static void call_tool_calls(JNIEnv* env, jobject engine, jmethodID method, const std::string& json) {
    if (engine == nullptr || method == nullptr || json.empty() || env->ExceptionCheck()) return;
    jstring jjson = env->NewStringUTF(json.c_str());
    if (jjson == nullptr || env->ExceptionCheck()) {
        env->ExceptionClear();
        return;
    }
    env->CallVoidMethod(engine, method, jjson);
    env->DeleteLocalRef(jjson);
    if (env->ExceptionCheck()) env->ExceptionClear();
}

// True when the formatted prompt already starts with the BOS piece.
// llama_tokenize(add_special=true) would add a second one.
static bool starts_with_bos_piece(const std::string& text) {
    if (!g_active.vocab || text.empty()) return false;
    const llama_token bos = llama_vocab_bos(g_active.vocab);
    if (bos == LLAMA_TOKEN_NULL) return false;
    const std::string piece = common_token_to_piece(g_active.vocab, bos, true);
    return !piece.empty() && text.size() >= piece.size() && text.compare(0, piece.size(), piece) == 0;
}

static int tokenize_count(const std::string& formatted) {
    if (!g_active.vocab) return -1;
    const bool add_special = !starts_with_bos_piece(formatted);
    std::vector<llama_token> tokens(formatted.size() + 64);
    int n_tokens = llama_tokenize(
        g_active.vocab,
        formatted.c_str(),
        (int32_t)formatted.length(),
        tokens.data(),
        (int32_t)tokens.size(),
        add_special,
        true);
    if (n_tokens < 0) {
        tokens.resize((size_t)(-n_tokens));
        n_tokens = llama_tokenize(
            g_active.vocab,
            formatted.c_str(),
            (int32_t)formatted.length(),
            tokens.data(),
            (int32_t)tokens.size(),
            add_special,
            true);
    }
    return n_tokens;
}

static std::string lfm3_ascii_lower(std::string s) {
    for (char& c : s) {
        if (c >= 'A' && c <= 'Z') c = static_cast<char>(c - 'A' + 'a');
    }
    return s;
}

static bool lfm3_locale_known(const std::string& locale) {
    static const char* locales[] = {
        "en", "en-gb", "ar", "da", "de", "el", "es", "fi", "fr", "he",
        "it", "ja", "ko", "nl", "pl", "pt", "sv", "tr", "zh",
    };
    for (const char* item : locales) {
        if (locale == item) return true;
    }
    return false;
}

// Names from llama.cpp conversion/lfm3.py _tts_langs. en is American English, not "English".
static const char* lfm3_tts_lang_name(const std::string& locale) {
    if (locale == "en" || locale == "en-us") return "American English";
    if (locale == "en-gb") return "British English";
    if (locale == "ar") return "Arabic";
    if (locale == "da") return "Danish";
    if (locale == "de") return "German";
    if (locale == "el") return "Greek";
    if (locale == "es") return "Spanish";
    if (locale == "fi") return "Finnish";
    if (locale == "fr") return "French";
    if (locale == "he") return "Hebrew";
    if (locale == "it") return "Italian";
    if (locale == "ja") return "Japanese";
    if (locale == "ko") return "Korean";
    if (locale == "nl") return "Dutch";
    if (locale == "pl") return "Polish";
    if (locale == "pt") return "Portuguese";
    if (locale == "sv") return "Swedish";
    if (locale == "tr") return "Turkish";
    if (locale == "zh") return "Chinese";
    return "American English";
}

// Lfm3Voice.parse: the word before '(' or '@', never a substring of "female".
// Unknown gender or locale keeps female@en for that field and does not fail the turn.
static std::string lfm3_tts_system_line(const std::string& raw) {
    const std::string text = lfm3_trim(lfm3_ascii_lower(raw));
    std::string gender = "female";
    std::string locale = "en";
    bool unknown = false;
    if (!text.empty()) {
        const bool labelled = text.find('(') != std::string::npos && text.back() == ')';
        std::string parsed_gender;
        std::string parsed_locale = "en";
        if (labelled) {
            const size_t open = text.find('(');
            const size_t close = text.rfind(')');
            parsed_gender = lfm3_trim(text.substr(0, open));
            const std::string tag = lfm3_trim(text.substr(open + 1, close - open - 1));
            if (tag == "us") parsed_locale = "en";
            else if (tag == "uk") parsed_locale = "en-gb";
            else parsed_locale = tag;
        } else if (text.find('@') != std::string::npos) {
            const size_t at = text.find('@');
            parsed_gender = lfm3_trim(text.substr(0, at));
            parsed_locale = lfm3_trim(text.substr(at + 1));
            if (parsed_locale == "en-us") parsed_locale = "en";
        } else {
            parsed_gender = text;
        }
        if (parsed_gender == "female" || parsed_gender == "male") gender = parsed_gender;
        else unknown = true;
        if (lfm3_locale_known(parsed_locale)) locale = parsed_locale;
        else unknown = true;
    }
    if (unknown) {
        __android_log_print(
            ANDROID_LOG_WARN,
            TAG,
            "LFM3 mixed voice '%s' is unknown; using %s@%s",
            raw.c_str(),
            gender.c_str(),
            locale.c_str());
    }
    return std::string("Perform TTS in ") + lfm3_tts_lang_name(locale) + " using a " + gender + " voice.";
}

// The TTS sentence has to be inside the system role the chat template decodes.
// A blank line would split it into the user message. A warm suffix must not call this.
static void inject_tts_system_line(std::string& source, const std::string& line) {
    if (line.empty() || source.find(line) != std::string::npos) return;
    const std::string prefix = "System: ";
    if (source.compare(0, prefix.size(), prefix) == 0) {
        const size_t sep = source.find("\n\n");
        if (sep != std::string::npos) {
            source.insert(prefix.size(), sep == prefix.size() ? line : line + "\n");
            return;
        }
    }
    source.insert(0, prefix + line + "\n\n");
}

static void fill_chat_messages(const std::string& source, std::vector<common_chat_msg>& msgs) {
    const std::vector<bindx::ChatTurn> turns = bindx::parse_spoke_chat_turns(source);
    for (const auto& turn : turns) {
        common_chat_msg msg;
        msg.role = turn.role;
        msg.content = turn.content;
        msgs.push_back(std::move(msg));
    }
}

static bool legacy_apply_template(const std::string& source, const std::string& media_lead, std::string& out) {
    const char* chat_tmpl = resolve_chat_template(g_active.model, g_active.vocab);
    if (chat_tmpl == nullptr) return false;
    std::vector<bindx::ChatTurn> turns = bindx::parse_spoke_chat_turns(source);
    if (!media_lead.empty() && !turns.empty()) {
        auto& last = turns.back();
        last.content = last.content.empty() ? media_lead : (media_lead + last.content);
    }
    std::vector<llama_chat_message> msgs;
    msgs.reserve(turns.size());
    for (const auto& turn : turns) {
        msgs.push_back({turn.role.c_str(), turn.content.c_str()});
    }
    if (msgs.empty()) {
        msgs.push_back({"user", source.c_str()});
    }
    std::vector<char> tmpl_buf(source.length() * 4 + 256);
    int32_t applied = llama_chat_apply_template(
        chat_tmpl, msgs.data(), msgs.size(), true, tmpl_buf.data(), (int32_t)tmpl_buf.size());
    if (applied > (int32_t)tmpl_buf.size()) {
        tmpl_buf.resize((size_t)applied);
        applied = llama_chat_apply_template(
            chat_tmpl, msgs.data(), msgs.size(), true, tmpl_buf.data(), (int32_t)tmpl_buf.size());
    }
    if (applied <= 0 || applied > (int32_t)tmpl_buf.size()) return false;
    out.assign(tmpl_buf.data(), (size_t)applied);
    return true;
}

struct FormattedPrompt {
    std::string text;
    std::unique_ptr<common_chat_session> session;
    // The model's template already closed thinking, so the caller must not append <think></think>.
    bool template_closed_thinking = false;
};

// Missing supports_tools means the template default, which is yes.
static bool resident_template_supports_tools() {
    if (!g_active.templates) return false;
    try {
        const common_json caps = common_chat_templates_get_caps(g_active.templates.get());
        if (!caps.contains("supports_tools") || !caps.at("supports_tools").is_boolean()) return true;
        return caps.at("supports_tools").get<bool>();
    } catch (const std::exception& e) {
        __android_log_print(ANDROID_LOG_WARN, TAG, "Template tool caps failed: %s", e.what());
        return true;
    }
}

static void prepend_system_line(std::vector<common_chat_msg>& msgs, const std::string& line) {
    if (line.empty()) return;
    if (!msgs.empty() && msgs.front().role == "system") {
        if (msgs.front().content.find(line) == std::string::npos) {
            msgs.front().content.insert(0, msgs.front().content.empty() ? line : line + "\n");
        }
        return;
    }
    common_chat_msg sys;
    sys.role = "system";
    sys.content = line;
    msgs.insert(msgs.begin(), std::move(sys));
}

// Runs the GGUF's embedded template. enable_thinking follows the thought budget.
// The session parses model output into reasoning vs answer. Spoke only sees <think>.
// messages_json is an OpenAI messages array. tools_json is an OpenAI tools array.
// A template that cannot call tools ignores both and renders the string prompt.
static FormattedPrompt format_with_template(
    const std::string& source,
    int max_thought_tokens,
    const std::string& messages_json = "",
    const std::string& tools_json = "",
    const std::string& system_line = "",
    const std::string& media_lead = ""
) {
    FormattedPrompt out;
    if (g_active.templates) {
        try {
            common_chat_templates_inputs inputs;
            const bool want_tools = !tools_json.empty();
            const bool caps_ok = !want_tools || resident_template_supports_tools();
            const bool structured = !messages_json.empty() && caps_ok;
            if (!caps_ok && want_tools) {
                __android_log_print(ANDROID_LOG_INFO, TAG, "Template cannot call tools; using the string prompt");
            }
            if (structured) {
                inputs.messages = common_chat_msgs_parse_oaicompat(common_json::parse(messages_json));
                prepend_system_line(inputs.messages, system_line);
                if (want_tools) {
                    inputs.tools = common_chat_tools_parse_oaicompat(common_json::parse(tools_json));
                    inputs.tool_choice = COMMON_CHAT_TOOL_CHOICE_AUTO;
                    inputs.parallel_tool_calls = false;
                }
            } else {
                fill_chat_messages(source, inputs.messages);
            }
            if (!media_lead.empty() && !inputs.messages.empty()) {
                auto& last = inputs.messages.back();
                last.content = last.content.empty() ? media_lead : (media_lead + last.content);
            }
            inputs.use_jinja = true;
            inputs.add_generation_prompt = true;
            inputs.reasoning_format = COMMON_REASONING_FORMAT_AUTO;
            inputs.enable_thinking = max_thought_tokens != 0;
            out.session = std::make_unique<common_chat_session>(
                g_active.templates.get(), g_active.vocab, inputs);
            // Upstream now returns prompt parts (template vs input); the engine tokenizes the joined text as before.
            out.text = out.session->prompt().str();
            if (max_thought_tokens == 0) {
                for (const auto& end : out.session->thinking_end_tags()) {
                    if (!end.empty() && out.text.find(end) != std::string::npos) {
                        out.template_closed_thinking = true;
                        break;
                    }
                }
            }
            const char* end = out.session->thinking_end_tags().empty()
                ? ""
                : out.session->thinking_end_tags().front().c_str();
            __android_log_print(
                ANDROID_LOG_INFO,
                TAG,
                "Jinja chat template enable_thinking=%d start='%s' end='%s'",
                inputs.enable_thinking ? 1 : 0,
                out.session->thinking_start_tag().c_str(),
                end);
            return out;
        } catch (const std::exception& e) {
            __android_log_print(ANDROID_LOG_WARN, TAG, "Jinja chat template failed: %s", e.what());
            out.session.reset();
            out.text.clear();
        }
    }
    if (!legacy_apply_template(source, media_lead, out.text)) {
        out.text.clear();
    }
    return out;
}

// The empty thought block for a template that ignores enable_thinking, written in that
// template's own markers (Gemma 4 31B: <|channel>thought ... <channel|>; Qwen/DeepSeek:
// <think> ... </think>). A template without thought markers gets nothing: a foreign
// <think></think> is plain text to such a model, and the model echoed its tail ("</think>")
// into the reply (Sprint 22 Task 15, phone 2026-10-27 19:25). Gemma 4 E2B/E4B honor the
// flag and stop at <|turn>model; they never reach this. Null session = the legacy
// llama_chat_apply_template path, which only knows <think>.
// Returns "" when the prompt already closed (or never needs) the thought.
static std::string thought_skip_suffix(const common_chat_session* session, const std::string& prompt) {
    std::string start = "<think>";
    std::string end = "</think>";
    if (session != nullptr) {
        if (session->thinking_start_tag().empty() || session->thinking_end_tags().empty() ||
            session->thinking_end_tags().front().empty()) {
            return "";
        }
        start = session->thinking_start_tag();
        end = session->thinking_end_tags().front();
    }
    if (prompt.find(end) != std::string::npos) return "";
    // <think> templates put a newline after the close; Gemma 4 runs the answer on after <channel|>.
    const std::string tail = end == "</think>" ? "\n" : "";
    size_t last = prompt.find_last_not_of(" \n\r\t");
    std::string trimmed = last == std::string::npos ? "" : prompt.substr(0, last + 1);
    if (trimmed.size() >= start.size() &&
        trimmed.compare(trimmed.size() - start.size(), start.size(), start) == 0) {
        // The template opened the thought itself; only close it.
        return "\n" + end + tail;
    }
    return start + "\n" + end + tail;
}

// Wraps a follow-up user turn for a warm context: the template's end of the previous reply,
// the new user turn and the generation prompt. False when the template cannot frame it.
static bool build_warm_turn(const std::string& user_text, int max_thought_tokens, std::string& out) {
    if (!g_active.templates) {
        __android_log_print(ANDROID_LOG_WARN, TAG, "TEST_RT_04_6_MISS warm frame needs a Jinja chat template");
        return false;
    }
    try {
        common_chat_templates_inputs inputs;
        const struct { const char* role; const char* content; } probe[] = {
            {"user", bindx::kWarmProbeUser1},
            {"assistant", bindx::kWarmProbeAssistant},
            {"user", bindx::kWarmProbeUser2},
        };
        for (const auto& p : probe) {
            common_chat_msg msg;
            msg.role = p.role;
            msg.content = p.content;
            inputs.messages.push_back(std::move(msg));
        }
        inputs.use_jinja = true;
        inputs.add_generation_prompt = true;
        inputs.reasoning_format = COMMON_REASONING_FORMAT_AUTO;
        inputs.enable_thinking = max_thought_tokens != 0;
        common_chat_session session(g_active.templates.get(), g_active.vocab, inputs);
        bindx::WarmFrame frame;
        if (!bindx::split_warm_frame(session.prompt().str(), frame)) {
            __android_log_print(ANDROID_LOG_WARN, TAG, "TEST_RT_04_6_MISS warm frame not found in template render");
            return false;
        }
        out = frame.before + user_text + frame.after;
        if (max_thought_tokens == 0) {
            bool closed = false;
            for (const auto& end : session.thinking_end_tags()) {
                if (!end.empty() && frame.after.find(end) != std::string::npos) {
                    closed = true;
                    break;
                }
            }
            if (bindx::prefill_thought_skip(closed, g_active.template_owns_thinking_off)) {
                out.append(thought_skip_suffix(&session, out));
            }
        }
        __android_log_print(ANDROID_LOG_INFO, TAG, "TEST_RT_04_6_FRAME before=%zu after=%zu", frame.before.size(), frame.after.size());
        return true;
    } catch (const std::exception& e) {
        __android_log_print(ANDROID_LOG_WARN, TAG, "TEST_RT_04_6_MISS warm frame failed: %s", e.what());
        return false;
    }
}

// Drops a standard think tag the parser already left in a reasoning delta.
static std::string without_standard_think_tags(std::string text) {
    const char* opens[] = {"<think>\n", "<think>", "<thinking>\n", "<thinking>", "<think\n"};
    for (const char* open : opens) {
        size_t n = std::strlen(open);
        if (text.size() >= n && text.compare(0, n, open) == 0) {
            text.erase(0, n);
            break;
        }
    }
    const char* closes[] = {"\n</think>", "</think>", "\n</thinking>", "</thinking>"};
    for (const char* close : closes) {
        size_t n = std::strlen(close);
        if (text.size() >= n && text.compare(text.size() - n, n, close) == 0) {
            text.erase(text.size() - n);
            break;
        }
    }
    return text;
}

// Turns the template's reasoning/answer split into the one <think> stream Spoke reads.
// Fallback parser for XML <tool_call><function=name><parameter=k>v</parameter></function></tool_call>
// blocks that llama.cpp's strict PEG parser (e.g. qwen3-coder / LFM3) rejects when the tool name is
// a deferred/undeclared tool not listed in inputs.tools.
static common_json parse_xml_tool_calls_fallback(const std::string& raw) {
    common_json arr = common_json::array();
    if (raw.find("<function=") == std::string::npos) return arr;

    // Strip <think>...</think> and <thinking>...</thinking> blocks first.
    std::string text;
    text.reserve(raw.size());
    size_t i = 0;
    while (i < raw.size()) {
        const size_t o1 = raw.find("<think>", i);
        const size_t o2 = raw.find("<thinking>", i);
        const size_t o = std::min(o1, o2);
        if (o == std::string::npos) {
            text.append(raw, i, raw.size() - i);
            break;
        }
        text.append(raw, i, o - i);
        const bool long_tag = (o == o2);
        const std::string close_tag = long_tag ? "</thinking>" : "</think>";
        const size_t c = raw.find(close_tag, o + (long_tag ? 10 : 7));
        if (c == std::string::npos) break;
        i = c + close_tag.size();
    }

    auto trim = [](std::string s) {
        size_t a = s.find_first_not_of(" \t\r\n");
        if (a == std::string::npos) return std::string();
        size_t b = s.find_last_not_of(" \t\r\n");
        return s.substr(a, b - a + 1);
    };

    auto strip_edge_newlines = [](std::string s) {
        if (!s.empty() && s.front() == '\r') s.erase(0, 1);
        if (!s.empty() && s.front() == '\n') s.erase(0, 1);
        if (!s.empty() && s.back() == '\n') s.pop_back();
        if (!s.empty() && s.back() == '\r') s.pop_back();
        return s;
    };

    size_t tc_pos = 0;
    while (tc_pos < text.size()) {
        const size_t tc_open = text.find("<tool_call>", tc_pos);
        if (tc_open == std::string::npos) break;
        const size_t body_start = tc_open + 11;
        const size_t tc_close = text.find("</tool_call>", body_start);
        const size_t body_end = (tc_close == std::string::npos) ? text.size() : tc_close;
        tc_pos = (tc_close == std::string::npos) ? text.size() : (tc_close + 12);

        size_t fn_pos = body_start;
        while (fn_pos < body_end) {
            const size_t fn_open = text.find("<function=", fn_pos);
            if (fn_open == std::string::npos || fn_open >= body_end) break;
            const size_t name_start = fn_open + 10;
            const size_t name_end = text.find('>', name_start);
            if (name_end == std::string::npos || name_end >= body_end) break;
            const std::string name = trim(text.substr(name_start, name_end - name_start));
            const size_t fn_body_start = name_end + 1;
            const size_t fn_close = text.find("</function>", fn_body_start);
            const size_t fn_body_end = (fn_close == std::string::npos || fn_close > body_end) ? body_end : fn_close;
            fn_pos = (fn_close == std::string::npos || fn_close > body_end) ? body_end : (fn_close + 11);
            if (name.empty()) continue;

            common_json args = common_json::object();
            size_t p_pos = fn_body_start;
            while (p_pos < fn_body_end) {
                const size_t p_open = text.find("<parameter=", p_pos);
                if (p_open == std::string::npos || p_open >= fn_body_end) break;
                const size_t k_start = p_open + 11;
                const size_t k_end = text.find('>', k_start);
                if (k_end == std::string::npos || k_end >= fn_body_end) break;
                const std::string key = trim(text.substr(k_start, k_end - k_start));
                const size_t v_start = k_end + 1;
                const size_t p_close = text.find("</parameter>", v_start);
                if (p_close == std::string::npos || p_close > fn_body_end) break;
                p_pos = p_close + 12;
                if (key.empty()) continue;

                const std::string val = strip_edge_newlines(text.substr(v_start, p_close - v_start));
                const std::string tval = trim(val);
                bool stored_json = false;
                if (!tval.empty()) {
                    const char ch = tval.front();
                    if (ch == '{' || ch == '[' || ch == '"' || ch == '-' ||
                        (ch >= '0' && ch <= '9') || tval == "true" || tval == "false" || tval == "null") {
                        try {
                            args[key] = common_json::parse(tval);
                            stored_json = true;
                        } catch (const std::exception&) {
                            // Not valid JSON; keep raw string below.
                        }
                    }
                }
                if (!stored_json) {
                    args[key] = val;
                }
            }

            arr.push_back({
                {"id", "call_" + std::to_string(arr.size())},
                {"name", name},
                {"arguments", args.dump()},
            });
        }
    }
    return arr;
}

// With tools, a parsed call is not forwarded as text. Raw XML is dropped if the parser throws.
class ThoughtStandardizer {
public:
    ThoughtStandardizer(common_chat_session* session, bool tools_active)
        : session(session), tools_active(tools_active && session != nullptr) {}

    bool active() const { return session != nullptr && alive; }
    bool thinking() const { return open; }
    bool opened() const { return ever_opened; }
    const std::string& rawFed() const { return fed; }

    // True once the raw generation contains a template stop that ends a tool call.
    bool sawToolStop() const {
        if (!session || !tools_active) return false;
        for (const std::string& stop : session->additional_stops()) {
            if (!stop.empty() && fed.find(stop) != std::string::npos) return true;
        }
        return false;
    }

    // JSON array of {id, name, arguments}. Empty names are skipped. Empty when there is no call.
    std::string toolCallsJson() const {
        if (!session || !tools_active) return "";
        try {
            common_json arr = common_json::array();
            for (const auto& tc : session->msg().tool_calls) {
                if (tc.name.empty()) continue;
                arr.push_back({{"id", tc.id}, {"name", tc.name}, {"arguments", tc.arguments}});
            }
            if (arr.empty()) {
                arr = parse_xml_tool_calls_fallback(fed);
                if (!arr.empty()) {
                    __android_log_print(ANDROID_LOG_INFO, TAG,
                            "Fallback XML tool parser recovered %zu deferred/undeclared tool call(s)",
                            arr.size());
                }
            }
            if (arr.empty()) return "";
            return arr.dump();
        } catch (const std::exception& e) {
            __android_log_print(ANDROID_LOG_WARN, TAG, "Tool call export failed: %s", e.what());
            return "";
        }
    }

    std::string push(const common_chat_input& chunk) {
        if (chunk.empty()) return "";
        fed.append(chunk.text);
        if (!session || !alive) {
            if (tools_active) return "";
            if (open) {
                open = false;
                return "\n</think>\n" + chunk.text;
            }
            return chunk.text;
        }
        try {
            common_chat_msg prev = session->msg();
            session->feed(chunk);
            return render(common_chat_msg_diff::compute_diffs(prev, session->msg()));
        } catch (const std::exception& e) {
            if (tools_active) {
                __android_log_print(ANDROID_LOG_WARN, TAG, "Tool parse failed, dropping raw: %s", e.what());
                if (open) {
                    open = false;
                    return "\n</think>\n";
                }
                return "";
            }
            __android_log_print(ANDROID_LOG_WARN, TAG, "Thought parse failed, forwarding raw: %s", e.what());
            alive = false;
            std::string out = chunk.text;
            if (open) {
                open = false;
                out = "\n</think>\n" + chunk.text;
            }
            return out;
        }
    }

    std::string finish() {
        if (!session || !alive) {
            if (!open) return "";
            open = false;
            return "\n</think>\n";
        }
        try {
            common_chat_msg prev = session->msg();
            session->finish();
            std::string out = render(common_chat_msg_diff::compute_diffs(prev, session->msg()));
            if (open) {
                open = false;
                out += "\n</think>\n";
            }
            return out;
        } catch (const std::exception& e) {
            __android_log_print(ANDROID_LOG_WARN, TAG, "Thought finish failed: %s", e.what());
            alive = false;
            if (!open) return "";
            open = false;
            return "\n</think>\n";
        }
    }

    // Client close for a budget force-stop. The model's own end tag is kv_end_tag().
    std::string force_close() {
        if (session && alive) {
            try {
                const std::string tag_str = kv_end_tag();
                common_chat_input input = g_active.vocab
                    ? common_chat_input_tokenize(g_active.vocab, tag_str)
                    : common_chat_input(tag_str);
                session->feed(input);
            } catch (const std::exception& e) {
                __android_log_print(ANDROID_LOG_WARN, TAG, "Thought force-close parse failed: %s", e.what());
                alive = false;
            }
        }
        if (!open) return "";
        open = false;
        return "\n</think>\n";
    }

    std::string kv_end_tag() const {
        if (session) {
            const auto& ends = session->thinking_end_tags();
            if (!ends.empty() && !ends.front().empty()) return ends.front();
        }
        return "</think>\n";
    }

private:
    std::string render(const std::vector<common_chat_msg_diff>& diffs) {
        std::string out;
        for (const auto& diff : diffs) {
            if (!diff.reasoning_content_delta.empty()) {
                if (!open) {
                    out += "<think>\n";
                    open = true;
                    ever_opened = true;
                }
                out += without_standard_think_tags(diff.reasoning_content_delta);
            }
            if (!diff.content_delta.empty()) {
                // A call already started. Later text is the call syntax, not the answer.
                if (!(tools_active && calls_open)) {
                    if (open) {
                        out += "\n</think>\n";
                        open = false;
                    }
                    out += diff.content_delta;
                } else if (open) {
                    out += "\n</think>\n";
                    open = false;
                }
            }
            if (diff.tool_call_index != std::string::npos) calls_open = true;
        }
        return out;
    }

    common_chat_session* session = nullptr;
    bool tools_active = false;
    bool calls_open = false;
    std::string fed;
    bool open = false;
    bool ever_opened = false;
    bool alive = true;
};

// Same chat-template split as a cold prefill, then llama_tokenize. Does not touch KV.
static int count_prefill_tokens(const std::string& source) {
    if (!g_active.model || !g_active.vocab) return -1;
    if (source.empty()) return 0;
    FormattedPrompt formatted = format_with_template(source, -1);
    if (formatted.text.empty()) return -1;
    return tokenize_count(formatted.text);
}

extern "C" JNIEXPORT jint JNICALL
Java_org_bindx_runtime_engine_LlamaEngine_nativeCountTokens(
    JNIEnv* env,
    jobject /* thiz */,
    jstring jtext
) {
    std::shared_lock<std::shared_mutex> lock(g_weights_mutex, std::try_to_lock);
    if (!lock.owns_lock()) return -1;
    if (jtext == nullptr) return -1;
    const char* chars = env->GetStringUTFChars(jtext, nullptr);
    if (chars == nullptr) return -1;
    std::string source(chars);
    env->ReleaseStringUTFChars(jtext, chars);
    return count_prefill_tokens(source);
}

extern "C" JNIEXPORT jint JNICALL
Java_org_bindx_runtime_engine_LlamaEngine_templateSupportsToolsNative(
    JNIEnv* /* env */,
    jobject /* thiz */
) {
    std::shared_lock<std::shared_mutex> lock(g_weights_mutex, std::try_to_lock);
    if (!lock.owns_lock() || !g_active.templates) return -1;
    return resident_template_supports_tools() ? 1 : 0;
}

// Caps of a template string copied from the GGUF header. Does not load weights.
// An empty string is the chatml default, which can call tools. A parse failure stays unknown.
static int template_string_supports_tools(const std::string& tool_use, const std::string& fallback) {
    const std::string& src = !tool_use.empty() ? tool_use : fallback;
    if (src.empty()) return 1;
    try {
        auto tmpls = common_chat_templates_init(nullptr, src);
        if (!tmpls) return -1;
        const common_json caps = common_chat_templates_get_caps(tmpls.get());
        if (!caps.contains("supports_tools") || !caps.at("supports_tools").is_boolean()) return 1;
        return caps.at("supports_tools").get<bool>() ? 1 : 0;
    } catch (...) {
        return -1;
    }
}

extern "C" JNIEXPORT jint JNICALL
Java_org_bindx_runtime_engine_LlamaEngine_templateCapsSupportsToolsNative(
    JNIEnv* env,
    jobject /* thiz */,
    jstring jdefault,
    jstring jtool
) {
    std::string fallback;
    std::string tool_use;
    if (jdefault != nullptr) {
        const char* chars = env->GetStringUTFChars(jdefault, nullptr);
        if (chars != nullptr) {
            fallback.assign(chars);
            env->ReleaseStringUTFChars(jdefault, chars);
        }
    }
    if (jtool != nullptr) {
        const char* chars = env->GetStringUTFChars(jtool, nullptr);
        if (chars != nullptr) {
            tool_use.assign(chars);
            env->ReleaseStringUTFChars(jtool, chars);
        }
    }
    return template_string_supports_tools(tool_use, fallback);
}

// Thinking capability of a template string copied from the GGUF header. Does not load weights.
// Empty string (no embedded Jinja template) stays unknown (-1) so legacy behavior is preserved.
static int template_string_supports_thinking(const std::string& fallback) {
    if (fallback.empty()) return -1;
    try {
        auto tmpls = common_chat_templates_init(nullptr, fallback);
        if (!tmpls) return -1;
        return template_supports_thinking(tmpls.get()) ? 1 : 0;
    } catch (...) {
        return -1;
    }
}

extern "C" JNIEXPORT jint JNICALL
Java_org_bindx_runtime_engine_LlamaEngine_templateCapsSupportsThinkingNative(
    JNIEnv* env,
    jobject /* thiz */,
    jstring jdefault
) {
    std::string fallback;
    if (jdefault != nullptr) {
        const char* chars = env->GetStringUTFChars(jdefault, nullptr);
        if (chars != nullptr) {
            fallback.assign(chars);
            env->ReleaseStringUTFChars(jdefault, chars);
        }
    }
    return template_string_supports_thinking(fallback);
}
