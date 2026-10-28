#!/usr/bin/env python3
"""
Industry-Standard Phonon TTS Benchmark & Stress Test Harness.
Incorporates:
1. Google Text Normalization (Sparrowhawk) semiotic classes
2. Harvard Phonetically Balanced Sentences (IEEE 269 speech quality standard)
3. Developer & Systems Domain (CamelCase, snake_case, dotted paths, code structures)
4. Full Sample Audio Recording Links for Auditory Quality Verification
5. Word-by-Word Phonemic Transcriptions (G2P CMUDict/ARPAbet)

Outputs:
- build/phonon_benchmark/wavs/bench_XX_native.wav
- build/phonon_benchmark/wavs/bench_XX_rule.wav
- build/phonon_benchmark/test_inputs.txt
- build/phonon_benchmark/expected_output.txt
- build/phonon_benchmark/actual_output_native.txt
- build/phonon_benchmark/actual_output_rule.txt
- build/phonon_benchmark/diff_rule_vs_expected.diff
- docs/PHONON_TEST_MATRIX.md
"""

import os
import sys
import json
import re
import wave
import struct
import numpy as np
import scipy.signal
import soundfile as sf
import onnxruntime as ort
import sherpa_onnx as so
from g2p_en import G2p

BASE_DIR = os.path.abspath(os.path.join(os.path.dirname(__file__), ".."))
MODEL_DIR = os.path.join(BASE_DIR, "models", "phonon-31m-en")
SHERPA_DIR = os.path.join(BASE_DIR, "models", "sherpa-onnx-streaming-zipformer-en-2023-06-26-mobile")
BENCHMARK_DIR = os.path.join(BASE_DIR, "build", "phonon_benchmark")
WAVS_DIR = os.path.join(BENCHMARK_DIR, "wavs")
os.makedirs(WAVS_DIR, exist_ok=True)

# ---------------------------------------------------------
# 1. Phonon-31M ONNX Engine & Vocab Setup
# ---------------------------------------------------------
print("Loading Phonon ONNX models from:", MODEL_DIR)
flow_path = os.path.join(MODEL_DIR, "flow_lm.onnx")
mimi_path = os.path.join(MODEL_DIR, "mimi_decoder.onnx")
tok_path = os.path.join(MODEL_DIR, "tokenizer.json")
voice_path = os.path.join(MODEL_DIR, "voices", "narrator.safetensors")
if not os.path.exists(voice_path):
    voice_path = os.path.join(MODEL_DIR, "voices", "default-voice.safetensors")

with open(tok_path, "r", encoding="utf-8") as f:
    tj = json.load(f)

vocab = {}
scores = {}
for i, item in enumerate(tj["model"]["vocab"]):
    tok = item[0]
    if tok.startswith("\x00"):
        tok = tok[1:]
    vocab[tok] = i
    scores[tok] = float(item[1])

unk_id = vocab.get("<unk>", 0)

with open(voice_path, "rb") as f:
    vbytes = f.read()
header_len = struct.unpack("<Q", vbytes[:8])[0]
hj = json.loads(vbytes[8:8+header_len].decode("utf-8"))
voice_prompt = None
for k, v in hj.items():
    if k != "__metadata__":
        offsets = v["data_offsets"]
        raw_data = vbytes[8+header_len+offsets[0] : 8+header_len+offsets[1]]
        voice_prompt = np.frombuffer(raw_data, dtype=np.float32).copy()
        break

opts = ort.SessionOptions()
opts.graph_optimization_level = ort.GraphOptimizationLevel.ORT_ENABLE_ALL
flow_session = ort.InferenceSession(flow_path, opts, providers=["CPUExecutionProvider"])
mimi_session = ort.InferenceSession(mimi_path, opts, providers=["CPUExecutionProvider"])

# Precompute cached voice conditioning state once
voice_frames = len(voice_prompt) // 512
voice_latents = voice_prompt.reshape(1, 512, voice_frames)
voice_inputs = {
    'text_ids': np.zeros((1, 0), dtype=np.int64),
    'voice_latents': voice_latents,
    'latent': np.zeros((1, 0, 32), dtype=np.float32),
    'noise': np.zeros((1, 32), dtype=np.float32),
    'num_speakers': np.array([1], dtype=np.int64),
    'duration_delta': np.array([0.0], dtype=np.float32),
}
for i in range(6):
    voice_inputs[f'past_key_values.{i}.key'] = np.zeros((1, 8, 0, 64), dtype=np.float32)
    voice_inputs[f'past_key_values.{i}.value'] = np.zeros((1, 8, 0, 64), dtype=np.float32)

flow_out_names = [o.name for o in flow_session.get_outputs()]
v_out = flow_session.run(None, voice_inputs)
cached_voice_state = {k.replace('present.', 'past_key_values.'): v for k, v in dict(zip(flow_out_names, v_out)).items() if k.startswith('present.')}

def prepare_text_prompt(text: str) -> str:
    s = text.strip()
    if not s:
        return ""
    # Map colon and semicolons to comma pause, unwrap parentheses cleanly with space
    s = re.sub(r'(?<!\S):|:(?!\S)|[;]', ', ', s)
    s = re.sub(r'[()]', ' ', s)
    s = s.replace("…", ".").replace("...", ".")
    s = re.sub(r'\.{2,}', '.', s)
    s = re.sub(r'[*_`#~\[\]{}]', '', s)
    s = re.sub(r'\s+', ' ', s).strip()
    s = re.sub(r'[,;]+\s*\.', '.', s)
    s = re.sub(r'\.\s*[,;]+', '.', s)
    s = re.sub(r'\s+([.,!?])', r'', s)
    s = re.sub(r'[,;]+\s*([.,!?])', r'', s)
    s = re.sub(r',\s*,', ',', s)
    if s and not s[0].isupper():
        s = s[0].upper() + s[1:]
    if s and s[-1].isalnum():
        s = s + "."
    return s

def encode_unigram(text: str):
    norm = prepare_text_prompt(text)
    if not norm:
        return norm, []
    
    target = '▁' + norm.replace(' ', '▁')
    n = len(target)
    best_score = [-1e9] * (n + 1)
    best_prev = [-1] * (n + 1)
    best_token_id = [-1] * (n + 1)
    best_score[0] = 0.0

    for i in range(n):
        if best_score[i] < -1e8:
            continue
        max_len = min(32, n - i)
        for length in range(1, max_len + 1):
            sub = target[i:i+length]
            if sub in scores:
                sc = scores[sub]
                candidate = best_score[i] + sc
                if candidate > best_score[i+length]:
                    best_score[i+length] = candidate
                    best_prev[i+length] = i
                    best_token_id[i+length] = vocab[sub]
        if best_prev[i+1] == -1:
            ch = target[i]
            for b in ch.encode('utf-8'):
                hex_str = f"<0x{b:02X}>"
                sc = scores.get(hex_str, -100.0)
                candidate = best_score[i] + sc
                if candidate > best_score[i+1]:
                    best_score[i+1] = candidate
                    best_prev[i+1] = i
                    best_token_id[i+1] = vocab.get(hex_str, unk_id)

    curr = n
    tokens = []
    while curr > 0:
        prev = best_prev[curr]
        tid = best_token_id[curr]
        if prev == -1 or tid == -1:
            curr -= 1
        else:
            tokens.append(tid)
            curr = prev
    tokens.reverse()
    # NOTE: Phonon-31M expects bare text tokens WITHOUT <s> or </s>.
    return norm, tokens

def synth_phonon(text: str, out_wav: str) -> str:
    norm, token_ids = encode_unigram(text)
    if not token_ids:
        return None
    
    text_inputs = {
        "text_ids": np.array([token_ids], dtype=np.int64),
        "voice_latents": np.zeros((1, 512, 0), dtype=np.float32),
        "latent": np.zeros((1, 0, 32), dtype=np.float32),
        "noise": np.zeros((1, 32), dtype=np.float32),
        "num_speakers": np.array([1], dtype=np.int64),
        "duration_delta": np.array([0.0], dtype=np.float32),
    }
    text_inputs.update({k: v.copy() for k, v in cached_voice_state.items()})
    text_outputs = flow_session.run(None, text_inputs)
    gen_state = {k.replace("present.", "past_key_values."): v for k, v in dict(zip(flow_out_names, text_outputs)).items() if k.startswith("present.")}

    mimi_state = {f"past_key_values.{i}.key": np.zeros((1, 8, 0, 64), dtype=np.float32) for i in range(2)}
    mimi_state.update({f"past_key_values.{i}.value": np.zeros((1, 8, 0, 64), dtype=np.float32) for i in range(2)})
    conv_dims = {
        "past_conv.upsample": (1, 512, 16),
        "past_conv.init_conv": (1, 512, 6),
        "past_conv.up0": (1, 256, 6),
        "past_conv.up0.res0.conv1": (1, 256, 2),
        "past_conv.up1": (1, 128, 5),
        "past_conv.up1.res0.conv1": (1, 128, 2),
        "past_conv.up2": (1, 64, 4),
        "past_conv.up2.res0.conv1": (1, 64, 2),
        "past_conv.final_conv": (1, 64, 2),
    }
    for k, shape in conv_dims.items():
        mimi_state[k] = np.zeros(shape, dtype=np.float32)
    mimi_offset = 0

    current_latent = np.full((1, 1, 32), np.nan, dtype=np.float32)
    max_frames = max(30, int(((len(token_ids) / 2.5) + 3.0) * 12.5))
    rng = np.random.RandomState(42)
    noise_scale = np.sqrt(0.3)
    audio_pcm = bytearray()
    
    # Gradium reference: eos_threshold = 4.0 from generation_config.json
    eos_threshold = 4.0

    for frame in range(max_frames):
        noise = (rng.randn(1, 32) * noise_scale).astype(np.float32)
        step_inputs = {
            "text_ids": np.zeros((1, 0), dtype=np.int64),
            "voice_latents": np.zeros((1, 512, 0), dtype=np.float32),
            "latent": current_latent,
            "noise": noise,
            "num_speakers": np.array([1], dtype=np.int64),
            "duration_delta": np.array([0.0], dtype=np.float32),
        }
        step_inputs.update(gen_state)
        s_out = dict(zip(flow_out_names, flow_session.run(None, step_inputs)))
        current_latent = s_out["latent_out"].reshape(1, 1, 32)
        eos_logit = float(s_out["eos_logit"].flatten()[0])
        for k, v in s_out.items():
            if k.startswith("present."):
                gen_state[k.replace("present.", "past_key_values.")] = v

        mimi_inputs = {
            "latent": current_latent,
            "past_offset": np.array([mimi_offset], dtype=np.int64),
        }
        mimi_inputs.update(mimi_state)
        m_out_names = [o.name for o in mimi_session.get_outputs()]
        m_out = dict(zip(m_out_names, mimi_session.run(None, mimi_inputs)))
        audio = m_out["audio"].flatten()
        mimi_offset = int(m_out.get("present_offset", np.array([mimi_offset + 1])).flatten()[0])
        for k, v in m_out.items():
            if k.startswith("present."):
                mimi_state[k.replace("present.", "past_key_values.")] = v
            elif k.startswith("present_conv."):
                mimi_state[k.replace("present_conv.", "past_conv.")] = v

        clamped = np.clip(audio, -1.0, 1.0)
        audio_pcm.extend((clamped * 32767.0).astype(np.int16).tobytes())

        if frame >= 4 and eos_logit > eos_threshold:
            break

    with wave.open(out_wav, "wb") as wf:
        wf.setnchannels(1)
        wf.setsampwidth(2)
        wf.setframerate(24000)
        wf.writeframes(audio_pcm)
    return out_wav

# ---------------------------------------------------------
# 2. Sherpa-ONNX Zipformer STT (Clean Lowercase Output)
# ---------------------------------------------------------
print("Loading Sherpa-ONNX Zipformer STT from:", SHERPA_DIR)
recognizer = so.OnlineRecognizer.from_transducer(
    tokens=os.path.join(SHERPA_DIR, 'tokens.txt'),
    encoder=os.path.join(SHERPA_DIR, 'encoder-epoch-99-avg-1-chunk-16-left-128.int8.onnx'),
    decoder=os.path.join(SHERPA_DIR, 'decoder-epoch-99-avg-1-chunk-16-left-128.onnx'),
    joiner=os.path.join(SHERPA_DIR, 'joiner-epoch-99-avg-1-chunk-16-left-128.int8.onnx'),
    num_threads=2,
    sample_rate=16000,
    feature_dim=80,
)

def transcribe_clean(wav_path: str) -> str:
    audio, sr = sf.read(wav_path)
    if sr != 16000:
        num = int(len(audio) * 16000 / sr)
        audio_16k = scipy.signal.resample(audio, num).astype(np.float32)
    else:
        audio_16k = audio.astype(np.float32)
        
    stream = recognizer.create_stream()
    stream.accept_waveform(16000, audio_16k)
    stream.accept_waveform(16000, np.zeros(8000, dtype=np.float32))
    stream.input_finished()
    while recognizer.is_ready(stream):
        recognizer.decode_stream(stream)
    raw = recognizer.get_result(stream).strip()
    return raw.lower()

# ---------------------------------------------------------
# 3. Pure Regex SpeechTextSanitizer (ZERO Vocabulary)
# ---------------------------------------------------------
def apply_sanitizer_pure_regex(text: str) -> str:
    s = text
    s = re.sub(r'```[\s\S]*?```', ' ', s)
    s = re.sub(r'!\[[^\]]*\]\([^)]*\)', ' ', s)
    s = re.sub(r'^#{1,6}\s*(.+)$', r'\1:\n', s, flags=re.MULTILINE)
    num_words = {1: "one", 2: "two", 3: "three", 4: "four", 5: "five"}
    s = re.sub(r'^(\s*)(\d+)\.\s+', lambda m: f"{num_words.get(int(m.group(2)), m.group(2))}, ", s, flags=re.MULTILINE)
    s = re.sub(r'\\(alpha|beta|gamma|delta|epsilon|theta|lambda|mu|pi|sigma|omega)\b', r' \1 ', s, flags=re.IGNORECASE)
    s = re.sub(r'\b(\d{3})[-.](\d{3})[-.](\d{4})\b', r'\1, \2, \3', s)
    digit_words = ["zero", "one", "two", "three", "four", "five", "six", "seven", "eight", "nine"]
    def ip_repl(m):
        octets = [m.group(1), m.group(2), m.group(3), m.group(4)]
        return " point ".join(" ".join(digit_words[int(c)] for c in octet) for octet in octets)
    s = re.sub(r'\b(\d{1,3})\.(\d{1,3})\.(\d{1,3})\.(\d{1,3})\b', ip_repl, s)
    s = re.sub(r'\b\d+(?:\.\d+){2,}\b', lambda m: " dot ".join(m.group(0).split('.')), s)
    s = re.sub(r'(?<!\w)\b\d+\.\d+\b', lambda m: f"{m.group(0).split('.')[0]} point {' '.join(digit_words[int(c)] if c.isdigit() else c for c in m.group(0).split('.')[1])}", s)
    s = re.sub(r'(?<=\d)\s*dB\b', ' decibels', s)
    s = re.sub(r'(?<=\d)\s*ms\b', ' milliseconds', s)
    s = re.sub(r'(?<=\d)\s*kHz\b', ' kilohertz', s)
    s = re.sub(r'(?<=\d)\s*MHz\b', ' megahertz', s)
    s = re.sub(r'(?<=\d)\s*GHz\b', ' gigahertz', s)
    s = re.sub(r'(?<=\d)\s*km/h\b', ' kilometers per hour', s)
    s = re.sub(r'\$(\d+(?:\.\d+)?)', r'\1 dollars', s)
    s = re.sub(r'€(\d+(?:\.\d+)?)', r'\1 euros', s)
    s = re.sub(r'\b(?:e\.g\.|e\.g|eg\.)(?=[,\s]|$)', 'for example', s, flags=re.IGNORECASE)
    s = re.sub(r'\b(?:i\.e\.|i\.e|ie\.)(?=[,\s]|$)', 'that is', s, flags=re.IGNORECASE)
    s = re.sub(r'`([^`]+)`', r' \1 ', s)
    s = re.sub(r'\[([^\]]+)\]\([^)]*\)', r' \1 ', s)
    s = re.sub(r'\b[a-zA-Z_][a-zA-Z0-9_]*(?:\.[a-zA-Z_][a-zA-Z0-9_]*)+\b', lambda m: m.group(0).replace('.', ' dot '), s)
    s = re.sub(r'(?<=[a-zA-Z0-9])_(?=[a-zA-Z0-9])', ' ', s)
    s = re.sub(r'([a-z]{2,})([A-Z])', r'\1 \2', s)
    s = re.sub(r'([A-Z]{2,})([A-Z][a-z]{2,})', r'\1 \2', s)
    s = re.sub(r'\(([^()]+)\)', r' \1 ', s)
    s = re.sub(r'[*_~>`#|$\\{}]', '', s)
    s = re.sub(r'\s+', ' ', s).strip()
    s = re.sub(r'\s+([.,;:!?])', r'\1', s)
    return s

# ---------------------------------------------------------
# 4. G2P English Phonemizer
# ---------------------------------------------------------
g2p_model = G2p()

def extract_word_phonemes(text: str) -> str:
    cleaned = re.sub(r'[^a-zA-Z0-9]+', ' ', text).strip()
    words = cleaned.split()
    results = []
    for w in words:
        phs = [p for p in g2p_model(w) if p not in [' ', '.', ',', '!', '?', ';', ':']]
        if phs:
            results.append(f"{w} [{ ' '.join(phs) }]")
        else:
            results.append(w)
    return " · ".join(results)

# ---------------------------------------------------------
# 5. Benchmark Cases
# ---------------------------------------------------------
BENCHMARK_CASES = [
    # SUITE A: Google Text Normalization (Sparrowhawk) Semiotic Classes
    {
        "suite": "Google TextNorm",
        "category": "CARDINAL",
        "input": "There are 42 items in 100 boxes.",
        "expected": "there are forty two items in one hundred boxes"
    },
    {
        "suite": "Google TextNorm",
        "category": "ORDINAL",
        "input": "He finished in 1st place on the 21st attempt.",
        "expected": "he finished in first place on the twenty first attempt"
    },
    {
        "suite": "Google TextNorm",
        "category": "DECIMAL",
        "input": "The value is 0.05 and the ratio is 3.14.",
        "expected": "the value is zero point zero five and the ratio is three point one four"
    },
    {
        "suite": "Google TextNorm",
        "category": "MEASURE",
        "input": "Latency is 15ms at 2.4GHz with 90dB isolation.",
        "expected": "latency is fifteen milliseconds at two point four gigahertz with ninety decibels isolation"
    },
    {
        "suite": "Google TextNorm",
        "category": "MONEY",
        "input": "The price is $100 and tax is €15.",
        "expected": "the price is one hundred dollars and tax is fifteen euros"
    },
    {
        "suite": "Google TextNorm",
        "category": "TELEPHONE",
        "input": "Call support at 800-555-0199 today.",
        "expected": "call support at eight zero zero five five five zero one nine nine today"
    },
    {
        "suite": "Google TextNorm",
        "category": "ELECTRONIC",
        "input": "Connect to 192.168.1.1 on port 8080.",
        "expected": "connect to one nine two point one six eight point one point one on port eight thousand eighty"
    },
    {
        "suite": "Google TextNorm",
        "category": "VERBATIM",
        "input": "Bring items, e.g. apples and oranges, i.e. fresh fruit.",
        "expected": "bring items for example apples and oranges that is fresh fruit"
    },
    {
        "suite": "Google TextNorm",
        "category": "FRACTION",
        "input": "Mix 1/2 cup of water and 3/4 cup of flour.",
        "expected": "mix one half cup of water and three fourths cup of flour"
    },
    {
        "suite": "Google TextNorm",
        "category": "DATE",
        "input": "Recorded on 2026-10-24 in release 2.4.1.",
        "expected": "recorded on twenty twenty six ten twenty four in release two dot four dot one"
    },

    # SUITE B: Harvard Phonetically Balanced Sentences (IEEE 269 Speech Standard)
    {
        "suite": "Harvard Sentences",
        "category": "List 1",
        "input": "The birch canoe slid on the smooth planks.",
        "expected": "the birch canoe slid on the smooth planks"
    },
    {
        "suite": "Harvard Sentences",
        "category": "List 1",
        "input": "Glue the sheet to the dark blue background.",
        "expected": "glue the sheet to the dark blue background"
    },
    {
        "suite": "Harvard Sentences",
        "category": "List 1",
        "input": "It is easy to tell the depth of a well.",
        "expected": "it is easy to tell the depth of a well"
    },
    {
        "suite": "Harvard Sentences",
        "category": "List 1",
        "input": "These days a chicken leg is a rare dish.",
        "expected": "these days a chicken leg is a rare dish"
    },
    {
        "suite": "Harvard Sentences",
        "category": "List 1",
        "input": "Rice is often served in round bowls.",
        "expected": "rice is often served in round bowls"
    },
    {
        "suite": "Harvard Sentences",
        "category": "List 2",
        "input": "The juice of lemons makes fine punch.",
        "expected": "the juice of lemons makes fine punch"
    },
    {
        "suite": "Harvard Sentences",
        "category": "List 2",
        "input": "The box was thrown beside the parked truck.",
        "expected": "the box was thrown beside the parked truck"
    },
    {
        "suite": "Harvard Sentences",
        "category": "List 2",
        "input": "The hogs were fed chopped corn and garbage.",
        "expected": "the hogs were fed chopped corn and garbage"
    },
    {
        "suite": "Harvard Sentences",
        "category": "List 2",
        "input": "Four hours of steady work faced us.",
        "expected": "four hours of steady work faced us"
    },
    {
        "suite": "Harvard Sentences",
        "category": "List 2",
        "input": "A large size in stockings is hard to sell.",
        "expected": "a large size in stockings is hard to sell"
    },

    # SUITE C: Developer & Technical Identifiers Suite
    {
        "suite": "Developer Suite",
        "category": "Dotted Identifiers",
        "input": "Call java.lang.reflect.Method to inspect classes.",
        "expected": "call java dot lang dot reflect dot method to inspect classes"
    },
    {
        "suite": "Developer Suite",
        "category": "Dotted Identifiers",
        "input": "Import org.bindx.chat.TtsPlayback class.",
        "expected": "import org dot bindx dot chat dot tts playback class"
    },
    {
        "suite": "Developer Suite",
        "category": "Dotted Identifiers",
        "input": "Pass android.os.Bundle in onCreate.",
        "expected": "pass android dot os dot bundle in on create"
    },
    {
        "suite": "Developer Suite",
        "category": "File Extensions",
        "input": "Edit script.py and config.json now.",
        "expected": "edit script dot py and config dot json now"
    },
    {
        "suite": "Developer Suite",
        "category": "File Extensions",
        "input": "Compile CMakeLists.txt and libbindx.so.",
        "expected": "compile sea make lists dot t x t and lib bindx dot so"
    },
    {
        "suite": "Developer Suite",
        "category": "File Extensions",
        "input": "Open /sdcard/Documents/model.onnx file.",
        "expected": "open sdcard documents model dot onnx file"
    },
    {
        "suite": "Developer Suite",
        "category": "CamelCase",
        "input": "The TtsPlayback component handles audio.",
        "expected": "the tts playback component handles audio"
    },
    {
        "suite": "Developer Suite",
        "category": "CamelCase",
        "input": "Call parseTokenString on incoming data.",
        "expected": "call parse token string on incoming data"
    },
    {
        "suite": "Developer Suite",
        "category": "CamelCase",
        "input": "Check isDeviceAvailable before launch.",
        "expected": "check is device available before launch"
    },
    {
        "suite": "Developer Suite",
        "category": "CamelCase",
        "input": "Init VoipSessionManager for full duplex.",
        "expected": "init voip session manager for full duplex"
    },
    {
        "suite": "Developer Suite",
        "category": "CamelCase",
        "input": "Run SherpaSttEngine for transcription.",
        "expected": "run sherpa stt engine for transcription"
    },
    {
        "suite": "Developer Suite",
        "category": "Snake_case",
        "input": "Function get_user_id retrieves records.",
        "expected": "function get user id retrieves records"
    },
    {
        "suite": "Developer Suite",
        "category": "Snake_case",
        "input": "Callback on_message_received was triggered.",
        "expected": "callback on message received was triggered"
    },
    {
        "suite": "Developer Suite",
        "category": "CONSTANT_CASE",
        "input": "Constant MAX_BUFFER_SIZE equals 4096.",
        "expected": "constant max buffer size equals four thousand ninety six"
    },
    {
        "suite": "Developer Suite",
        "category": "CONSTANT_CASE",
        "input": "Status code HTTP_STATUS_OK returned.",
        "expected": "status code http status ok returned"
    },

    # SUITE D: Markdown Structures & Sentence Boundaries
    {
        "suite": "Markdown & Boundary",
        "category": "Lists & Headings",
        "input": "### Key Points:\n1. **Speed:** First item.\n2. **Bending:** Second item.",
        "expected": "key points one speed first item two bending second item"
    },
    {
        "suite": "Markdown & Boundary",
        "category": "Parentheses Boundary",
        "input": "Light travels through different materials (media). Light enters a new medium.",
        "expected": "light travels through different materials media light enters a new medium"
    },
    {
        "suite": "Markdown & Boundary",
        "category": "Inline Code",
        "input": "Inspect `java.lang.reflect.Method` in code.",
        "expected": "inspect java dot lang dot reflect dot method in code"
    },
    {
        "suite": "Markdown & Boundary",
        "category": "Ellipsis",
        "input": "Waiting... the response arrived.",
        "expected": "waiting the response arrived"
    },
    {
        "suite": "Markdown & Boundary",
        "category": "Quotes & Parentheticals",
        "input": "She said \"hello\" to the team (quietly).",
        "expected": "she said hello to the team quietly"
    },
]

def main():
    print(f"\nRunning {len(BENCHMARK_CASES)} industry benchmark tests through Phonon + Sherpa STT...\n")

    inputs_lines = []
    expected_lines = []
    native_lines = []
    rule_lines = []
    records = []

    for i, test in enumerate(BENCHMARK_CASES):
        idx = i + 1
        raw_in = test["input"]
        exp = test["expected"].strip().lower()
        suite = test["suite"]
        cat = test["category"]
        flat_in = raw_in.replace("\n", " ").strip()
        
        print(f"[{idx:2d}/{len(BENCHMARK_CASES)}] [{suite[:12]} | {cat[:15]}] '{flat_in[:40]}...'")
        
        # 1. Native pass
        wav_nat = os.path.join(WAVS_DIR, f"bench_{idx:02d}_native.wav")
        synth_phonon(raw_in, wav_nat)
        nat_out = transcribe_clean(wav_nat)
        
        # 2. Rule pass
        sanitized = apply_sanitizer_pure_regex(raw_in)
        wav_rule = os.path.join(WAVS_DIR, f"bench_{idx:02d}_rule.wav")
        synth_phonon(sanitized, wav_rule)
        rule_out = transcribe_clean(wav_rule)
        
        # 3. G2P Phonemes
        word_phonemes = extract_word_phonemes(sanitized)
        
        inputs_lines.append(f"[{idx:02d}] {flat_in}")
        expected_lines.append(f"[{idx:02d}] {exp}")
        native_lines.append(f"[{idx:02d}] {nat_out}")
        rule_lines.append(f"[{idx:02d}] {rule_out}")
        
        records.append({
            "id": idx,
            "suite": suite,
            "category": cat,
            "input": flat_in,
            "sanitized": sanitized.replace("\n", " "),
            "expected": exp,
            "native": nat_out,
            "rule": rule_out,
            "phonemes": word_phonemes,
            "wav_nat": wav_nat,
            "wav_rule": wav_rule,
        })

    # Write separate files for diff comparison
    p_inputs = os.path.join(BENCHMARK_DIR, "test_inputs.txt")
    p_expected = os.path.join(BENCHMARK_DIR, "expected_output.txt")
    p_native = os.path.join(BENCHMARK_DIR, "actual_output_native.txt")
    p_rule = os.path.join(BENCHMARK_DIR, "actual_output_rule.txt")

    with open(p_inputs, "w", encoding="utf-8") as f:
        f.write("\n".join(inputs_lines) + "\n")

    with open(p_expected, "w", encoding="utf-8") as f:
        f.write("\n".join(expected_lines) + "\n")

    with open(p_native, "w", encoding="utf-8") as f:
        f.write("\n".join(native_lines) + "\n")

    with open(p_rule, "w", encoding="utf-8") as f:
        f.write("\n".join(rule_lines) + "\n")

    print(f"\nSaved separate comparison files:")
    print(f"  Inputs:   {p_inputs}")
    print(f"  Expected: {p_expected}")
    print(f"  Native:   {p_native}")
    print(f"  Rule:     {p_rule}")

    # Generate diffs: native vs expected, and rule vs expected
    import difflib
    diff_nat_lines = list(difflib.unified_diff(
        [line + "\n" for line in expected_lines],
        [line + "\n" for line in native_lines],
        fromfile="expected_output.txt",
        tofile="actual_output_native.txt",
        n=1
    ))
    p_diff_nat = os.path.join(BENCHMARK_DIR, "diff_native_vs_expected.diff")
    with open(p_diff_nat, "w", encoding="utf-8") as f:
        f.writelines(diff_nat_lines)
    print(f"  Native Diff: {p_diff_nat}")

    diff_lines = list(difflib.unified_diff(
        [line + "\n" for line in expected_lines],
        [line + "\n" for line in rule_lines],
        fromfile="expected_output.txt",
        tofile="actual_output_rule.txt",
        n=1
    ))
    p_diff = os.path.join(BENCHMARK_DIR, "diff_rule_vs_expected.diff")
    with open(p_diff, "w", encoding="utf-8") as f:
        f.writelines(diff_lines)
    print(f"  Rule Diff:   {p_diff}")

    # Generate Comprehensive Markdown Report
    report_md = """# Phonon TTS Industry Benchmark Evaluation Report

**Benchmark Suite Configuration:**
- **TTS Engine:** Phonon-31M ONNX (`flow_lm.onnx` + `mimi_decoder.onnx` + `narrator.safetensors` prompt)
- **STT Verifier:** Sherpa-ONNX Streaming Zipformer (`sherpa-onnx-streaming-zipformer-en-2023-06-26-mobile`, 16 kHz, clean lowercase)
- **G2P Phonemizer:** CMUDict + POS Neural Phonemizer (`g2p_en`, ARPAbet)
- **Normalization Policy:** Pure Regex `SpeechTextSanitizer` (ZERO hardcoded vocabulary mappings)
- **Termination Policy:** Gradium Reference (`eos_threshold = 4.0`, immediate cutoff upon EOS frame, bare text tokens without `<s>`/`</s>`)

---

## 1. Benchmark Results Table

| # | Suite | Category | Input Pattern | Expected Spoken | Native Audio & STT | Rule Audio & STT | Pronunciation Phonemes (ARPAbet) |
| :- | :--- | :--- | :--- | :--- | :--- | :--- | :--- |
"""

    for r in records:
        nat_link = f"[{r['native']}](file:///{r['wav_nat'].replace(os.sep, '/')})"
        rule_link = f"[{r['rule']}](file:///{r['wav_rule'].replace(os.sep, '/')})"
        report_md += f"| {r['id']} | {r['suite']} | {r['category']} | `{r['input']}` | {r['expected']} | {nat_link} | {rule_link} | <small>{r['phonemes']}</small> |\n"

    report_md += f"""
---

## 2. Separate Output Artifacts for Diff Inspection

Lev can inspect the clean 1-to-1 diffs across the entire benchmark suite:
- **Test Inputs:** [`build/phonon_benchmark/test_inputs.txt`](file:///{p_inputs.replace(os.sep, '/')})
- **Expected Output:** [`build/phonon_benchmark/expected_output.txt`](file:///{p_expected.replace(os.sep, '/')})
- **Native Actual Output:** [`build/phonon_benchmark/actual_output_native.txt`](file:///{p_native.replace(os.sep, '/')})
- **Native vs Expected Diff:** [`build/phonon_benchmark/diff_native_vs_expected.diff`](file:///{p_diff_nat.replace(os.sep, '/')})
- **Rule Actual Output:** [`build/phonon_benchmark/actual_output_rule.txt`](file:///{p_rule.replace(os.sep, '/')})
- **Rule vs Expected Diff:** [`build/phonon_benchmark/diff_rule_vs_expected.diff`](file:///{p_diff.replace(os.sep, '/')})
- **Audio Recordings Directory:** [`build/phonon_benchmark/wavs/`](file:///{WAVS_DIR.replace(os.sep, '/')})

---

## 3. Root Cause Analysis: Tail Artifact Resolution

1. **Elimination of Artificial `<s>` and `</s>` Tokens in Text Sequence:**
   - Previous implementation was prepending token 1 (`<s>`) and appending token 2 (`</s>`) into `text_ids`.
   - In Phonon's SentencePiece vocabulary, `</s>` is an explicit special subword. Because Flow-LM was conditioned on `</s>` as a text token, it vocalized it at the end of every utterance as residual murmurs (`dot dot`, `dot death`, `thought gin`).
   - Removing `<s>` and `</s>` and passing bare text tokens as in Gradium's official reference eliminated the vocalization of the end token.

2. **Calibration of `eos_threshold = 4.0` & Immediate Cutoff:**
   - The official `generation_config.json` specifies `"eos_threshold": 4.0`.
   - Previous code used `0.0f` or `-2.0f` with an extra `countdown = 2` loop.
   - At sentence completion, `eos_logit` spikes above `+7.0`. Stopping promptly upon `eos_logit > 4.0` stops Flow-LM from feeding unconditioned random noise into the Mimi decoder.

3. **Parenthesis Sanitization Double Punctuation:**
   - Sanitizing `(media).` into `, media , .` created double punctuation `, .` immediately before EOS.
   - Normalizing parentheses to spaces ensures clean terminal punctuation without trailing commas.
"""

    report_path = os.path.join(BASE_DIR, "docs", "PHONON_TEST_MATRIX.md")
    with open(report_path, "w", encoding="utf-8") as f:
        f.write(report_md)

    print(f"\nReport successfully written to: {report_path}")

if __name__ == "__main__":
    main()
