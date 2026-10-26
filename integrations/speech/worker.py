"""One CUDA request per process; exit releases GPU allocations for Whisper."""
from __future__ import annotations

import argparse
import importlib.util
import json
from pathlib import Path
import sys
import time
import re

ROOT = Path(__file__).resolve().parents[2]


def text_chunks(text: str, limit: int = 100) -> list[str]:
    """Bound decoder context while retaining every character and natural pauses."""
    chunks = []
    while len(text) > limit:
        punctuation = [index + 1 for index, ch in enumerate(text[:limit]) if ch in "。！？；，.!?;\n"]
        end = punctuation[-1] if punctuation and punctuation[-1] >= limit // 2 else limit
        chunks.append(text[:end])
        text = text[end:]
    if text:
        chunks.append(text)
    return chunks


def main():
    parser = argparse.ArgumentParser()
    parser.add_argument("--request", required=True, type=Path)
    parser.add_argument("--output", required=True, type=Path)
    parser.add_argument("--model-dir", required=True, type=Path)
    parser.add_argument("--precision", choices=("bf16", "nf4"), default="bf16")
    args = parser.parse_args()
    request = json.loads(args.request.read_text(encoding="utf-8"))
    spec = importlib.util.spec_from_file_location("audio_gpu_lock", ROOT / "integrations/audio_gpu_lock.py")
    module = importlib.util.module_from_spec(spec)
    spec.loader.exec_module(module)
    started = time.monotonic()
    with module.gpu_lock(ROOT / "data/run/local-audio-gpu.lock", timeout=300):
        import torch
        import soundfile as sf
        import numpy as np
        from qwen_tts import Qwen3TTSModel
        torch.set_num_threads(4)
        if not torch.cuda.is_available():
            raise RuntimeError("CUDA不可用，请检查NVIDIA驱动及GPU版PyTorch；本服务不自动退回CPU")
        options = dict(device_map="cuda:0", dtype=torch.bfloat16, attn_implementation="sdpa", local_files_only=True)
        if args.precision == "nf4":
            from transformers import BitsAndBytesConfig
            options["quantization_config"] = BitsAndBytesConfig(load_in_4bit=True,
                bnb_4bit_quant_type="nf4", bnb_4bit_compute_dtype=torch.bfloat16)
        model = Qwen3TTSModel.from_pretrained(str(args.model_dir), **options)
        audio = []
        chunks = text_chunks(request["input"])
        with torch.inference_mode():
            for text in chunks:
                if not text.strip():
                    continue
                waves, rate = model.generate_custom_voice(text=text, language="Chinese",
                    speaker=request["speaker"], instruct="根据文案语义使用自然、清晰、流畅的普通话，停顿合理；保持同一音色，不增删或改写任何文字。",
                    max_new_tokens=1600)
                # A short sentence reaching the codec token budget is incomplete;
                # reject it rather than publishing truncated audio as a success.
                if len(waves[0]) / rate >= 125:
                    raise RuntimeError("口播片段超过完整生成上限，请缩短文案")
                if audio:
                    audio.append(np.zeros(int(rate * .12), dtype=np.float32))
                audio.append(waves[0])
        wave = np.concatenate(audio)
        sf.write(str(args.output), wave, rate, subtype="PCM_16")
        info = {"model": "Qwen3-TTS-12Hz-1.7B-CustomVoice", "device": "cuda:0",
                "gpu": torch.cuda.get_device_name(0), "precision": args.precision, "speaker": request["speaker"],
                "parameterDevices": sorted({str(parameter.device) for parameter in model.model.parameters()}),
                "sampleRate": rate, "durationSec": len(wave) / rate, "chunks": len(chunks),
                "elapsedSec": round(time.monotonic() - started, 3),
                "peakAllocatedMiB": round(torch.cuda.max_memory_allocated() / 1024**2, 1)}
        args.output.with_suffix(".json").write_text(json.dumps(info, ensure_ascii=False, indent=2), encoding="utf-8")
        print(json.dumps(info, ensure_ascii=False), flush=True)


if __name__ == "__main__":
    sys.stdout.reconfigure(encoding="utf-8")
    main()
