"""Download the pinned upstream Qwen CustomVoice model, verify LFS SHA256.

Only model/configuration files are downloaded, with resumable partial downloads.
The inference service later uses local_files_only; user text never leaves this PC.
"""
from __future__ import annotations

from concurrent.futures import ThreadPoolExecutor, as_completed
from pathlib import Path, PurePosixPath
import hashlib
import json
import time
import urllib.request
import argparse
import importlib.util
import shutil

REPO = "Qwen/Qwen3-TTS-12Hz-1.7B-CustomVoice"
REVISION = "0c0e3051f131929182e2c023b9537f8b1c68adfe"
ROOT = Path(__file__).resolve().parents[2]
DESTINATION = ROOT / "data/models/speech/Qwen3-TTS-12Hz-1.7B-CustomVoice"
SOURCE = "modelscope"


def large_download(name: str, output: Path, partial: Path, size: int, expected: str) -> dict:
    spec = importlib.util.spec_from_file_location("asr_model_download", ROOT / "integrations/asr/download_model.py")
    downloader = importlib.util.module_from_spec(spec)
    spec.loader.exec_module(downloader)
    offset = partial.stat().st_size if partial.is_file() else 0
    if offset > size:
        raise ValueError("Partial model is larger than the upstream file")
    pieces = output.with_name(output.name + ".ranges")
    pieces.mkdir(exist_ok=True)
    ranges = [(start, min(start + 8 * 1024 * 1024, size) - 1) for start in range(offset, size, 8 * 1024 * 1024)]
    url = f"https://modelscope.cn/models/{REPO}/resolve/master/{name}"
    completed = offset
    with ThreadPoolExecutor(max_workers=6) as pool:
        futures = [pool.submit(downloader.download_part, url, pieces / f"{start}.part", start, end, size, True)
                   for start, end in ranges]
        for future in as_completed(futures):
            completed += future.result().stat().st_size
            if (completed - offset) // (64 * 1024 * 1024) != (completed - offset - future.result().stat().st_size) // (64 * 1024 * 1024):
                print(f"{name}: {completed/1024**2:.0f}/{size/1024**2:.0f} MiB", flush=True)
    with partial.open("ab") as stream:
        for start, _ in ranges:
            with (pieces / f"{start}.part").open("rb") as source:
                shutil.copyfileobj(source, stream, 1024 * 1024)
    with partial.open("rb") as stream:
        actual = hashlib.file_digest(stream, "sha256").hexdigest()
    if partial.stat().st_size != size or actual != expected:
        raise ValueError("Model SHA256 or size mismatch; model not activated")
    partial.replace(output)
    for start, _ in ranges:
        (pieces / f"{start}.part").unlink()
    pieces.rmdir()
    print(f"Verified {name}: {size} bytes", flush=True)
    return {"file": name, "bytes": size, "sha256": actual}


def download(item: dict) -> dict:
    name = item["rfilename"]
    relative = PurePosixPath(name)
    if relative.is_absolute() or ".." in relative.parts:
        raise ValueError("Invalid upstream model path")
    output = DESTINATION.joinpath(*relative.parts)
    output.parent.mkdir(parents=True, exist_ok=True)
    expected = item.get("lfs", {}).get("sha256")
    size = item.get("size")
    if output.is_file() and (size is None or output.stat().st_size == size):
        if not expected or hashlib.file_digest(output.open("rb"), "sha256").hexdigest() == expected:
            return {"file": name, "bytes": output.stat().st_size, "sha256": expected}
    partial = output.with_name(output.name + ".part")
    if SOURCE == "modelscope" and size and size > 32 * 1024 * 1024 and expected:
        return large_download(name, output, partial, size, expected)
    for attempt in range(5):
        try:
            offset = partial.stat().st_size if partial.is_file() else 0
            url = (f"https://modelscope.cn/models/{REPO}/resolve/master/{name}" if SOURCE == "modelscope"
                   else f"https://huggingface.co/{REPO}/resolve/{REVISION}/{name}")
            request = urllib.request.Request(url,
                                             headers={"Range": f"bytes={offset}-"} if offset else {})
            with urllib.request.urlopen(request, timeout=60) as response:
                append = offset > 0 and response.status == 206
                if not append:
                    offset = 0
                progress = offset
                with partial.open("ab" if append else "wb") as stream:
                    while block := response.read(256 * 1024):
                        stream.write(block)
                        offset += len(block)
                        if offset - progress >= 64 * 1024 * 1024:
                            print(f"{name}: {offset / 1024**2:.0f} MiB downloaded", flush=True)
                            progress = offset
            if size is not None and partial.stat().st_size != size:
                raise OSError("Model file size mismatch")
            with partial.open("rb") as stream:
                actual = hashlib.file_digest(stream, "sha256").hexdigest()
            if expected and actual != expected:
                raise ValueError("Model file SHA256 mismatch")
            partial.replace(output)
            print(f"Verified {name}: {output.stat().st_size} bytes", flush=True)
            return {"file": name, "bytes": output.stat().st_size, "sha256": actual}
        except OSError as error:
            print(f"Retry {name}: {type(error).__name__} (attempt {attempt + 1})", flush=True)
            if attempt == 4:
                raise
            time.sleep(2)
    raise AssertionError("unreachable")


def main():
    global SOURCE
    parser = argparse.ArgumentParser()
    parser.add_argument("--source", choices=("modelscope", "huggingface"), default="modelscope")
    SOURCE = parser.parse_args().source
    DESTINATION.mkdir(parents=True, exist_ok=True)
    with urllib.request.urlopen(f"https://huggingface.co/api/models/{REPO}/revision/{REVISION}?blobs=true", timeout=60) as response:
        metadata = json.load(response)
    items = [item for item in metadata["siblings"] if item["rfilename"] != ".gitattributes"]
    print(f"Downloading {REPO} at {REVISION}, {sum(item.get('size', 0) for item in items)/1024**3:.2f} GiB", flush=True)
    with ThreadPoolExecutor(max_workers=3) as pool:
        downloaded = list(pool.map(download, items))
    (DESTINATION / "deployment-manifest.json").write_text(json.dumps({"repository": REPO, "revision": REVISION, "source": SOURCE,
          "files": downloaded}, ensure_ascii=False, indent=2), encoding="utf-8")
    print("Model ready:", DESTINATION, flush=True)


if __name__ == "__main__":
    main()
