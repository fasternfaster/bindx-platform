import os
import sys
import wave
import json
import struct
import numpy as np
import scipy.signal
import soundfile as sf
import onnxruntime as ort
import sherpa_onnx as so
from transformers import AutoTokenizer

BASE_DIR = os.path.abspath(os.path.join(os.path.dirname(__file__), ".."))
MODEL_DIR = os.path.join(BASE_DIR, "models", "phonon-31m-en")
SHERPA_DIR = os.path.join(BASE_DIR, "models", "sherpa-onnx-streaming-zipformer-en-2023-06-26-mobile")

# 1. Load Tokenizer & Models
tok = AutoTokenizer.from_pretrained(MODEL_DIR)
flow_session = ort.InferenceSession(os.path.join(MODEL_DIR, "flow_lm.onnx"), providers=["CPUExecutionProvider"])
mimi_session = ort.InferenceSession(os.path.join(MODEL_DIR, "mimi_decoder.onnx"), providers=["CPUExecutionProvider"])

# 2. Load Harper Voice: 4SZHfMpw-p46Ywgs.bin (Harper (US).bin)
voice_path = os.path.join(MODEL_DIR, "voices", "Harper (US).bin")
with open(voice_path, "rb") as f:
    vbytes = f.read()

# .bin files in voices catalog are raw float32 arrays
voice_prompt = np.frombuffer(vbytes, dtype=np.float32).copy()
print(f"Harper voice prompt: {len(voice_prompt)} floats ({len(voice_prompt)//512} frames)")

# 3. Precompute voice conditioning state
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
voice_state = {k.replace('present.', 'past_key_values.'): v for k, v in dict(zip(flow_out_names, v_out)).items() if k.startswith('present.')}

# 4. Generate local audio for exact prompt
text = "Bring items, e.g. apples and oranges, i.e. fresh fruit."
token_ids = tok(text)["input_ids"]
print(f"Text tokens ({len(token_ids)}):", token_ids)

t_inputs = {
    'text_ids': np.array([token_ids], dtype=np.int64),
    'voice_latents': np.zeros((1, 512, 0), dtype=np.float32),
    'latent': np.zeros((1, 0, 32), dtype=np.float32),
    'noise': np.zeros((1, 32), dtype=np.float32),
    'num_speakers': np.array([1], dtype=np.int64),
    'duration_delta': np.array([0.0], dtype=np.float32),
}
t_inputs.update(voice_state)
t_out = flow_session.run(None, t_inputs)
gen_state = {k.replace('present.', 'past_key_values.'): v for k, v in dict(zip(flow_out_names, t_out)).items() if k.startswith('present.')}

# Mimi state
mimi_state = {f'past_key_values.{i}.key': np.zeros((1, 8, 0, 64), dtype=np.float32) for i in range(2)}
mimi_state.update({f'past_key_values.{i}.value': np.zeros((1, 8, 0, 64), dtype=np.float32) for i in range(2)})
conv_dims = {
    'past_conv.upsample': (1, 512, 16),
    'past_conv.init_conv': (1, 512, 6),
    'past_conv.up0': (1, 256, 6),
    'past_conv.up0.res0.conv1': (1, 256, 2),
    'past_conv.up1': (1, 128, 5),
    'past_conv.up1.res0.conv1': (1, 128, 2),
    'past_conv.up2': (1, 64, 4),
    'past_conv.up2.res0.conv1': (1, 64, 2),
    'past_conv.final_conv': (1, 64, 2),
}
for k, shape in conv_dims.items():
    mimi_state[k] = np.zeros(shape, dtype=np.float32)
mimi_offset = 0

current_latent = np.full((1, 1, 32), np.nan, dtype=np.float32)
audio_pcm = bytearray()
rng = np.random.RandomState(42)
noise_scale = np.sqrt(0.3)

eos_logits = []
for frame in range(120):
    noise = (rng.randn(1, 32) * noise_scale).astype(np.float32)
    step_inputs = {
        'text_ids': np.zeros((1, 0), dtype=np.int64),
        'voice_latents': np.zeros((1, 512, 0), dtype=np.float32),
        'latent': current_latent,
        'noise': noise,
        'num_speakers': np.array([1], dtype=np.int64),
        'duration_delta': np.array([0.0], dtype=np.float32),
    }
    step_inputs.update(gen_state)
    s_out = dict(zip(flow_out_names, flow_session.run(None, step_inputs)))
    current_latent = s_out['latent_out'].reshape(1, 1, 32)
    eos_logit = float(s_out['eos_logit'].flatten()[0])
    eos_logits.append(eos_logit)
    for k, v in s_out.items():
        if k.startswith('present.'):
            gen_state[k.replace('present.', 'past_key_values.')] = v

    m_inputs = {'latent': current_latent, 'past_offset': np.array([mimi_offset], dtype=np.int64)}
    m_inputs.update(mimi_state)
    m_out = dict(zip([o.name for o in mimi_session.get_outputs()], mimi_session.run(None, m_inputs)))
    audio = m_out['audio'].flatten()
    mimi_offset = int(m_out.get('present_offset', np.array([mimi_offset + 1])).flatten()[0])
    for k, v in m_out.items():
        if k.startswith('present.'):
            mimi_state[k.replace('present.', 'past_key_values.')] = v
        elif k.startswith('present_conv.'):
            mimi_state[k.replace('present_conv.', 'past_conv.')] = v

    clamped = np.clip(audio, -1.0, 1.0)
    audio_pcm.extend((clamped * 32767.0).astype(np.int16).tobytes())

    if eos_logit > 4.0:
        print(f"Local EOS triggered at frame {frame} (eos_logit={eos_logit:.2f})")
        break

local_wav = os.path.join(BASE_DIR, "build", "phonon_benchmark", "local_harper_test.wav")
with wave.open(local_wav, 'wb') as wf:
    wf.setnchannels(1)
    wf.setsampwidth(2)
    wf.setframerate(24000)
    wf.writeframes(audio_pcm)

print(f"Saved local Harper WAV: {local_wav} ({len(audio_pcm)/2/24000:.2f}s, {len(eos_logits)} frames)")

sys.path.insert(0, os.path.join(BASE_DIR, "scripts"))
from test_phonon_matrix import transcribe_clean
stt_local = transcribe_clean(local_wav)
gt_wav = os.path.join(BASE_DIR, "build", "phonon_benchmark", "gradium_harper_ground_truth.wav")
stt_gt = transcribe_clean(gt_wav)

print(f"\n--- SIDE BY SIDE COMPARISON ---")
print(f"Target Text: '{text}'")
print(f"Gradium Server STT: '{stt_gt}'")
print(f"Local Engine STT:   '{stt_local}'")
