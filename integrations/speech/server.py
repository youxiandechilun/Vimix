"""Loopback-only OpenAI-compatible local Qwen speech service.

No browser text is sent outside the machine. CUDA workers exit after each request
so Whisper and TTS can share one GPU. A private local token is never logged.
"""
from __future__ import annotations

from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
from pathlib import Path
import argparse
import hashlib
import hmac
import json
import logging
import math
import os
import secrets
import shutil
import subprocess
import tempfile
import threading
import time

ROOT = Path(__file__).resolve().parents[2]
MODEL = "qwen3-tts-1.7b-local"
VOICES = {"alloy": "Serena", "ash": "Uncle_Fu", "ballad": "Dylan", "coral": "Vivian",
          "echo": "Dylan", "fable": "Uncle_Fu", "onyx": "Uncle_Fu", "nova": "Vivian",
          "sage": "Serena", "shimmer": "Serena", "verse": "Dylan", "marin": "Serena", "cedar": "Uncle_Fu",
          **{name.lower(): name for name in ("Vivian", "Serena", "Uncle_Fu", "Dylan", "Eric", "Ryan", "Aiden", "Ono_Anna", "Sohee")}}
LOG = logging.getLogger("local-speech")


class BusyError(RuntimeError):
    pass


def stop_worker(process):
    """Stop the Windows venv redirector and its real interpreter together."""
    if process.poll() is not None:
        return
    try:
        if os.name == "nt":
            subprocess.run(["taskkill", "/PID", str(process.pid), "/T", "/F"],
                stdout=subprocess.DEVNULL, stderr=subprocess.DEVNULL, timeout=6,
                creationflags=subprocess.CREATE_NO_WINDOW)
        else:
            process.kill()
    finally:
        if process.poll() is None:
            process.kill()
        process.wait(timeout=3)


def validate(body: object) -> dict:
    if not isinstance(body, dict) or body.get("model") != MODEL:
        raise ValueError("请选择已部署的本机Qwen3-TTS模型")
    text = body.get("input")
    if not isinstance(text, str) or not text.strip() or len(text) > 4096:
        raise ValueError("口播文案需为1—4096字")
    voice = body.get("voice", "alloy")
    if not isinstance(voice, str) or voice.lower() not in VOICES:
        raise ValueError("未知音色；可使用alloy、Serena、Vivian、Uncle_Fu、Dylan或Eric")
    speed = body.get("speed", 1)
    if isinstance(speed, bool) or not isinstance(speed, (int, float)) or not math.isfinite(speed) or not .25 <= speed <= 4:
        raise ValueError("语速需在0.25—4之间")
    fmt = body.get("response_format", "mp3")
    if fmt not in ("mp3", "wav"):
        raise ValueError("当前支持mp3或wav输出")
    return {"input": text.strip(), "speaker": VOICES[voice.lower()], "speed": float(speed), "format": fmt}


class SpeechEngine:
    def __init__(self, model_dir: Path, precision: str, ffmpeg: str):
        self.model_dir = model_dir
        self.precision = precision
        self.ffmpeg = ffmpeg
        self.cache = ROOT / "data/temporary/local-speech"
        self.cache.mkdir(parents=True, exist_ok=True)
        self.lock = threading.Lock()

    def generate(self, request: dict, key: str | None) -> Path:
        deadline = time.monotonic() + 172
        fingerprint = hashlib.sha256(json.dumps({"request": request, "precision": self.precision,
            "key": key or "preview"}, sort_keys=True, ensure_ascii=False).encode()).hexdigest()
        result = self.cache / f"{fingerprint}.{request['format']}"
        if not self.lock.acquire(timeout=1):
            raise BusyError("本机配音正在处理另一请求，请稍后重试")
        try:
            # Cache stays private on disk and is only returned after token validation.
            if result.is_file():
                return result
            with tempfile.TemporaryDirectory(prefix="request-", dir=self.cache) as directory:
                folder = Path(directory)
                body = folder / "request.json"
                body.write_text(json.dumps(request, ensure_ascii=False), encoding="utf-8")
                wav = folder / "speech.wav"
                with (folder / "worker.log").open("wb") as log:
                    process = subprocess.Popen([str(ROOT / "data/runtime/speech-venv/Scripts/python.exe"),
                        "-I", str(ROOT / "integrations/speech/worker.py"), "--request", str(body), "--output", str(wav),
                        "--model-dir", str(self.model_dir), "--precision", self.precision],
                        stdout=log, stderr=subprocess.STDOUT, creationflags=subprocess.CREATE_NO_WINDOW if os.name == "nt" else 0,
                        env=os.environ | {"PYTHONIOENCODING": "utf-8", "HF_HUB_OFFLINE": "1", "TRANSFORMERS_OFFLINE": "1"})
                    try:
                        process.wait(timeout=max(1, deadline - time.monotonic() - 22))
                    except subprocess.TimeoutExpired:
                        stop_worker(process)
                        raise
                    finally:
                        if process.poll() is None:
                            stop_worker(process)
                if process.returncode != 0:
                    LOG.error("CUDA worker failed; exit=%s", process.returncode)
                    # Retain diagnostic without copying user text or token to public logs.
                    shutil.copyfile(folder / "worker.log", self.cache / "last-worker-error.log")
                    raise RuntimeError("本机GPU配音未完成，请检查显存及本机服务日志")
                command = [self.ffmpeg, "-hide_banner", "-loglevel", "error", "-y", "-i", str(wav)]
                if request["speed"] != 1:
                    command += ["-af", f"atempo={request['speed']}"]
                command += ["-c:a", "libmp3lame", "-b:a", "160k"] if request["format"] == "mp3" else ["-c:a", "pcm_s16le"]
                staged = folder / ("encoded." + request["format"])
                subprocess.run(command + [str(staged)], stdout=subprocess.DEVNULL, stderr=subprocess.PIPE, check=True,
                    timeout=max(1, deadline-time.monotonic()-3), creationflags=subprocess.CREATE_NO_WINDOW if os.name == "nt" else 0)
                if staged.stat().st_size > 32 * 1024 * 1024:
                    raise ValueError("配音文件超过32MiB，请分段生成")
                wav.with_suffix(".json").replace(self.cache / f"{fingerprint}.json")
                staged.replace(result)
                return result
        finally:
            self.lock.release()


def main():
    parser = argparse.ArgumentParser()
    parser.add_argument("--port", type=int, default=18091)
    parser.add_argument("--precision", choices=("bf16", "nf4"), default="bf16")
    parser.add_argument("--model-dir", type=Path, default=ROOT / "data/models/speech/Qwen3-TTS-12Hz-1.7B-CustomVoice")
    parser.add_argument("--ffmpeg", default=shutil.which("ffmpeg") or str(Path("E:/tools/ffmpeg-9.0.2-essentials_build/bin/ffmpeg.exe")))
    args = parser.parse_args()
    token_path = ROOT / "data/secrets/local-speech-token.txt"
    token_path.parent.mkdir(parents=True, exist_ok=True)
    if not token_path.is_file():
        token_path.write_text(secrets.token_urlsafe(32), encoding="utf-8")
    token = token_path.read_text(encoding="utf-8").strip()
    if len(token) < 20:
        raise RuntimeError("本机语音密钥无效")
    if not (args.model_dir / "deployment-manifest.json").is_file():
        raise RuntimeError("配音模型尚未完整下载并校验，请先执行download_model.py")
    engine = SpeechEngine(args.model_dir, args.precision, args.ffmpeg)

    class Handler(BaseHTTPRequestHandler):
        def log_message(self, fmt, *values):
            LOG.info("%s %s", self.command, self.path)

        def reply(self, status, payload):
            content = json.dumps(payload, ensure_ascii=False).encode("utf-8")
            self.send_response(status)
            self.send_header("Content-Type", "application/json; charset=utf-8")
            self.send_header("Content-Length", str(len(content)))
            self.end_headers()
            self.wfile.write(content)

        def authorized(self):
            return hmac.compare_digest(self.headers.get("Authorization", ""), f"Bearer {token}")

        def do_GET(self):
            if self.path == "/health":
                self.reply(200, {"status": "ok", "model": MODEL, "device": "cuda", "precision": args.precision})
            elif not self.authorized():
                self.reply(401, {"error": {"message": "Unauthorized"}})
            elif self.path == "/v1/models":
                self.reply(200, {"object": "list", "data": [{"id": MODEL, "object": "model", "owned_by": "local"}]})
            elif self.path == "/v1/audio/voices":
                self.reply(200, {"voices": sorted(VOICES), "default": "alloy", "defaultSpeaker": "Serena"})
            else:
                self.reply(404, {"error": {"message": "Not found"}})

        def do_POST(self):
            if not self.authorized():
                return self.reply(401, {"error": {"message": "Unauthorized"}})
            if self.path != "/v1/audio/speech":
                return self.reply(404, {"error": {"message": "Not found"}})
            try:
                length = int(self.headers.get("Content-Length", "0"))
                if not 0 < length <= 65536:
                    return self.reply(413, {"error": {"message": "Request too large"}})
                request = validate(json.loads(self.rfile.read(length)))
                output = engine.generate(request, self.headers.get("Idempotency-Key"))
                audio = output.read_bytes()
                self.send_response(200)
                self.send_header("Content-Type", "audio/mpeg" if request["format"] == "mp3" else "audio/wav")
                self.send_header("Content-Length", str(len(audio)))
                self.end_headers()
                self.wfile.write(audio)
            except (ValueError, json.JSONDecodeError):
                self.reply(422, {"error": {"message": "配音参数无效，请检查模型、文案、音色和语速"}})
            except BusyError:
                self.reply(429, {"error": {"message": "本机配音正在生成，请稍后重试"}})
            except subprocess.TimeoutExpired:
                self.reply(422, {"error": {"message": "本机GPU繁忙或文案过长，本次已停止，请分段生成"}})
            except (RuntimeError, OSError, subprocess.CalledProcessError):
                self.reply(422, {"error": {"message": "本机配音生成未完成，请检查本机GPU与服务日志"}})

    logging.basicConfig(level=logging.INFO, format="%(asctime)s %(levelname)s %(message)s")
    server = ThreadingHTTPServer(("127.0.0.1", args.port), Handler)
    LOG.info("Local Qwen3 TTS listening on 127.0.0.1:%s; CUDA worker per request", args.port)
    server.serve_forever()


if __name__ == "__main__":
    main()
