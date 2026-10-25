import urllib.request
import json
import base64
import numpy as np
import wave
import os
import sys

BASE_DIR = os.path.abspath(os.path.join(os.path.dirname(__file__), ".."))
sys.path.insert(0, os.path.join(BASE_DIR, "scripts"))
from test_phonon_matrix import transcribe_clean

def fetch_and_test(text: str, voice_id="4SZHfMpw-p46Ywgs"):
    url = 'https://gradium.ai/demo/speech/tts'
    payload = {
        'text': text,
        'voice_id': voice_id,
        'json_config': json.dumps({'rewrite_rules': 'en'})
    }

    req = urllib.request.Request(
        url,
        data=json.dumps(payload).encode('utf-8'),
        headers={'Content-Type': 'application/json', 'User-Agent': 'Mozilla/5.0'},
        method='POST'
    )

    content = urllib.request.urlopen(req).read().decode('utf-8')

    raw_pcm = bytearray()
    chunk_count = 0
    for line in content.strip().split('\n'):
        line = line.strip()
        if not line:
            continue
        try:
            obj = json.loads(line)
            if obj.get('type') == 'audio':
                raw_pcm.extend(base64.b64decode(obj['audio']))
                chunk_count += 1
        except Exception as e:
            pass

    out_wav = os.path.join(BASE_DIR, "build", "phonon_benchmark", "gradium_endpoint.wav")
    with wave.open(out_wav, 'wb') as wf:
        wf.setnchannels(1)
        wf.setsampwidth(2)
        wf.setframerate(48000)
        wf.writeframes(raw_pcm)

    stt = transcribe_clean(out_wav)
    print(f"\n[Gradium Web Endpoint] '{text}'")
    print(f"  Chunks: {chunk_count} ({chunk_count * 0.08:.2f}s)")
    print(f"  PCM bytes: {len(raw_pcm)} (int16 @ 48kHz)")
    print(f"  Sherpa STT: '{stt}'")
    return stt, out_wav

if __name__ == "__main__":
    fetch_and_test("Bring items, e.g. apples and oranges, i.e. fresh fruit.")
    fetch_and_test("Explain refraction.")
    fetch_and_test("Light travels through different materials (media).")
    fetch_and_test("It exits a new medium.")
    fetch_and_test("It moves into water, or glass).")
