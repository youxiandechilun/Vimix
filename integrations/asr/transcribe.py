"""本机口播转写：faster-whisper（CTranslate2，CPU int8）把一段音频转成带时间戳的分句 JSON。

由后端以项目 .venv 的 Python 调用：python -I transcribe.py --audio <wav> [--model small] [--models-dir <dir>]
输出（stdout，UTF-8 JSON）：{"language","durationSec","model","segments":[{"startSec","endSec","text","noSpeechProb"}]}
首次运行会从 Hugging Face 下载模型到 models-dir（small 约 480MB），之后离线可用。不上传音频，不调用任何云服务。
"""

from __future__ import annotations

import argparse
import json
import sys
from pathlib import Path


def main(argv: list[str]) -> int:
    sys.stdout.reconfigure(encoding="utf-8")
    parser = argparse.ArgumentParser()
    parser.add_argument("--audio", required=True, type=Path)
    parser.add_argument("--model", default="small")
    parser.add_argument("--models-dir", type=Path, default=None)
    parser.add_argument("--language", default=None, help="留空自动识别；中文短视频可传 zh")
    parser.add_argument("--threads", type=int, default=2)
    args = parser.parse_args(argv)
    if not args.audio.is_file():
        print(json.dumps({"error": "音频文件不存在"}, ensure_ascii=False))
        return 2

    from faster_whisper import WhisperModel  # 延迟导入：参数错误时不加载模型

    # 与后端、数据库和桌面端同机运行：限制线程数；系统可提交内存不足（mkl_malloc 失败）时退到更小的 base 模型
    used = None
    for name in dict.fromkeys([args.model, "base"]):
        try:
            model = WhisperModel(name, device="cpu", compute_type="int8", cpu_threads=max(1, args.threads),
                                 download_root=str(args.models_dir) if args.models_dir else None)
            segments, info = model.transcribe(
                str(args.audio), language=args.language, vad_filter=True, beam_size=5, condition_on_previous_text=False,
                temperature=0.0,  # 采样回退在纯音乐片段上会触发 CTranslate2 内存分配失败；贪心解码配合下方置信度过滤即可
            )
            segments = list(segments)  # 生成器在迭代时才解码，放进 try 以便同样能回退
            used = name
            break
        except RuntimeError as error:
            if "mkl_malloc" not in str(error) and "memory" not in str(error).lower():
                raise
            print(f"{name} 模型内存不足，尝试更小的模型", file=sys.stderr)
    if used is None:
        print(json.dumps({"error": "内存不足：系统可提交内存已接近上限，无法加载转写模型"}, ensure_ascii=False))
        return 3
    from opencc import OpenCC

    simplify = OpenCC("t2s").convert  # Whisper 常输出繁体，统一为简体
    out = []
    for s in segments:
        text = simplify(s.text.strip()) if info.language == "zh" else s.text.strip()
        # 无人声段（纯音乐、环境声）上 Whisper 会“幻听”出文字：丢弃无语音概率高或几乎不含信息的片段
        if text and s.no_speech_prob < 0.6 and s.avg_logprob > -1.0:
            out.append({"startSec": round(s.start, 2), "endSec": round(s.end, 2), "text": text,
                        "noSpeechProb": round(s.no_speech_prob, 3)})
    print(json.dumps({"language": info.language if out else None, "durationSec": round(info.duration, 2), "model": used,
                      "segments": out}, ensure_ascii=False))
    return 0


if __name__ == "__main__":
    raise SystemExit(main(sys.argv[1:]))
