"""本机口播转写：faster-whisper（CTranslate2）把音频转成带时间戳的分句 JSON。

默认 large-v3 / CUDA float16；VIMIX_WHISPER_MODEL、VIMIX_WHISPER_DEVICE、VIMIX_WHISPER_COMPUTE_TYPE 可覆盖。
显式 CPU 兼容用法：python -I transcribe.py --audio <wav> --device cpu --model small --compute-type int8
输出（stdout，UTF-8 JSON）：{"language","durationSec","model","segments":[{"startSec","endSec","text","noSpeechProb"}]}
优先使用 models-dir/<model> 的已验证本机模型，否则从 Hugging Face 下载；--offline 强制离线。
可先运行 download_model.py 下载并验证 large-v3。不上传音频，不调用收费服务。
GPU 与本机口播共用文件锁；本次进程结束释放显存。任何加载或推理失败都会明确报错，不切换小模型或 CPU。
"""

from __future__ import annotations

import argparse
from contextlib import nullcontext
import gc
import importlib.util
import json
import os
import sys
from pathlib import Path


_DLL_HANDLES = []


def cuda_dll_directories(project_root: Path) -> list[Path]:
    """只在当前进程注册受控运行库，不修改系统 PATH 或加载另一环境的 Python 包。"""
    candidates = [Path(p) for p in os.environ.get("VIMIX_CUDA_DLL_DIR", "").split(os.pathsep) if p]
    for path in sys.path:
        if path and Path(path).name == "site-packages":
            candidates.extend((Path(path) / "nvidia").glob("*/bin"))
    candidates.extend((project_root / "data" / "runtime" / "cuda-libs" / "nvidia").glob("*/bin"))
    candidates.append(project_root / "data" / "runtime" / "speech-venv" / "Lib" / "site-packages" / "torch" / "lib")
    return list(dict.fromkeys(p.resolve() for p in candidates if p.is_dir()))


def configure_cuda_dlls(project_root: Path) -> None:
    if os.name != "nt":
        return
    directories = cuda_dll_directories(project_root)
    for directory in directories:
        _DLL_HANDLES.append(os.add_dll_directory(str(directory)))
    if directories:
        os.environ["PATH"] = os.pathsep.join(str(p) for p in directories) + os.pathsep + os.environ.get("PATH", "")


def gpu_guard(project_root: Path):
    lock_module = project_root / "integrations" / "audio_gpu_lock.py"
    spec = importlib.util.spec_from_file_location("vimix_audio_gpu_lock", lock_module)
    if spec is None or spec.loader is None:
        raise RuntimeError("本机音频 GPU 互斥组件不可用")
    module = importlib.util.module_from_spec(spec)
    spec.loader.exec_module(module)
    # 即使调用者指定另一模型目录，仍与 TTS 共用同一张显卡的互斥锁。
    return module.gpu_lock(project_root / "data" / "run" / "local-audio-gpu.lock", timeout=600)


def main(argv: list[str]) -> int:
    for stream in (sys.stdout, sys.stderr):
        if hasattr(stream, "reconfigure"):
            stream.reconfigure(encoding="utf-8")
    parser = argparse.ArgumentParser()
    parser.add_argument("--audio", required=True, type=Path)
    project_root = Path(__file__).resolve().parents[2]
    parser.add_argument("--device", choices=("cuda", "cpu"), default=os.getenv("VIMIX_WHISPER_DEVICE", "cuda"))
    parser.add_argument("--model", default=os.getenv("VIMIX_WHISPER_MODEL", "large-v3"))
    parser.add_argument("--compute-type", choices=("float16", "float32", "int8", "int8_float16", "bfloat16"),
                        default=os.getenv("VIMIX_WHISPER_COMPUTE_TYPE"))
    parser.add_argument("--models-dir", type=Path, default=project_root / "data" / "models" / "whisper")
    parser.add_argument("--language", default=None, help="留空自动识别；中文短视频可传 zh")
    parser.add_argument("--threads", type=int, default=2)
    parser.add_argument("--offline", action="store_true", help="仅使用已下载模型，不访问下载服务")
    args = parser.parse_args(argv)
    if not args.audio.is_file():
        print(json.dumps({"error": "音频文件不存在"}, ensure_ascii=False))
        return 2

    args.compute_type = args.compute_type or ("float16" if args.device == "cuda" else "int8")
    try:
        if args.device == "cuda":
            configure_cuda_dlls(project_root)
        from faster_whisper import WhisperModel
        from opencc import OpenCC

        guard = gpu_guard(project_root) if args.device == "cuda" else nullcontext()
        with guard:
            model = None
            try:
                local_model = args.models_dir / args.model
                model_source = str(local_model) if (local_model / "verified-model.json").is_file() else args.model
                model = WhisperModel(model_source, device=args.device, compute_type=args.compute_type,
                                     cpu_threads=max(1, args.threads), download_root=str(args.models_dir),
                                     local_files_only=args.offline)
                segments, info = model.transcribe(
                    str(args.audio), language=args.language, vad_filter=True, beam_size=5, condition_on_previous_text=False,
                    temperature=0.0,
                )
                segments = list(segments)
                simplify = OpenCC("t2s").convert
                out = []
                for s in segments:
                    text = simplify(s.text.strip()) if info.language == "zh" else s.text.strip()
                    if text and s.no_speech_prob < 0.6 and s.avg_logprob > -1.0:
                        out.append({"startSec": round(s.start, 2), "endSec": round(s.end, 2), "text": text,
                                    "noSpeechProb": round(s.no_speech_prob, 3)})
                print(json.dumps({"language": info.language if out else None, "durationSec": round(info.duration, 2),
                                  "model": args.model, "device": args.device, "computeType": args.compute_type,
                                  "segments": out}, ensure_ascii=False))
            finally:
                # 失败路径也在交还 GPU 锁前释放模型；进程随后退出，彻底回收 CUDA 上下文。
                del model
                gc.collect()
    except Exception as error:
        print(f"本机 Whisper {args.model}/{args.device}/{args.compute_type} 失败：{error}", file=sys.stderr)
        print(json.dumps({"error": str(error), "model": args.model, "device": args.device,
                          "computeType": args.compute_type}, ensure_ascii=False))
        return 3
    return 0


if __name__ == "__main__":
    raise SystemExit(main(sys.argv[1:]))
