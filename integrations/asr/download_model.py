"""下载经过官方 Systran SHA-256 校验的 large-v3 CTranslate2 模型。

ModelScope 为社区镜像，全部文件必须匹配固定的官方 Hugging Face 版本。
仅在本次进程绕过系统代理，不修改全局网络配置。分片可断点续传。
"""
from __future__ import annotations

import argparse
from concurrent.futures import ThreadPoolExecutor, as_completed
import hashlib
import json
from pathlib import Path
import time
import urllib.request


OFFICIAL_REVISION = "edaa852ec7e145841d8ffdb056a99866b5f0a478"
MIRROR_REVISION = "24dad542d3c19528ad5abbfdd27639a4edb46e26"
FILES = {
    "model.bin": (3087284237, "69f74147e3334731bc3a76048724833325d2ec74642fb52620eda87352e3d4f1"),
    "config.json": (2394, "a9306624f5ec14270a014b647e5c316b6e03a662c369758d1b90697a7b0655b9"),
    "preprocessor_config.json": (340, "7ccc62c6f2765af1f3b46c00c9b5894426835a05021c8b9c01eecb6dfb542711"),
    "tokenizer.json": (2480617, "6d8cbd7cd0d8d5815e478dac67b85a26bbe77c1f5e0c6d76d1ce2abc0e5f21ca"),
    "vocabulary.json": (1068114, "c69260f2ab26d659b7c398f9a2b2b48ed0df16c3b47d7326782fd9cba71690c1"),
}


def digest(path: Path) -> str:
    with path.open("rb") as stream:
        return hashlib.file_digest(stream, "sha256").hexdigest()


def download_part(url: str, target: Path, start: int, end: int, total: int, direct: bool) -> Path:
    expected = end - start + 1
    if target.is_file() and target.stat().st_size == expected:
        return target
    temporary = target.with_suffix(".tmp")
    for attempt in range(6):
        try:
            opener = urllib.request.build_opener(urllib.request.ProxyHandler({}) if direct else urllib.request.ProxyHandler())
            request = urllib.request.Request(url, headers={"Range": f"bytes={start}-{end}", "Accept-Encoding": "identity"})
            with opener.open(request, timeout=90) as response, temporary.open("wb") as output:
                full_file = start == 0 and end == total - 1
                range_matches = response.headers.get("Content-Range") == f"bytes {start}-{end}/{total}"
                # ModelScope 的小文件会返回 200（整文件），分片仍必须严格返回 206。
                if not ((response.status == 206 and range_matches) or (response.status == 200 and full_file)):
                    raise RuntimeError(f"Unexpected range response: {response.status}, {response.headers.get('Content-Range')}")
                remaining = expected
                while remaining:
                    block = response.read(min(1024 * 1024, remaining))
                    if not block:
                        raise RuntimeError(f"Incomplete part: missing {remaining} bytes")
                    output.write(block)
                    remaining -= len(block)
                if response.read(1):
                    raise RuntimeError("Server returned more bytes than requested")
            temporary.replace(target)
            return target
        except Exception:
            if attempt == 5:
                raise
            time.sleep(min(2 ** attempt, 10))
    raise AssertionError("unreachable")


def main() -> None:
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--target", type=Path, default=Path(__file__).resolve().parents[2] / "data/models/whisper/large-v3")
    parser.add_argument("--workers", type=int, default=4)
    parser.add_argument("--source", choices=("modelscope", "huggingface"), default="modelscope")
    parser.add_argument("--system-proxy", action="store_true")
    args = parser.parse_args()
    args.target.mkdir(parents=True, exist_ok=True)
    started = time.monotonic()
    if args.source == "modelscope":
        base = f"https://modelscope.cn/models/keepitsimple/faster-whisper-large-v3/resolve/{MIRROR_REVISION}/"
    else:
        base = f"https://huggingface.co/Systran/faster-whisper-large-v3/resolve/{OFFICIAL_REVISION}/"
    for name, (size, sha256) in FILES.items():
        destination = args.target / name
        if destination.is_file() and destination.stat().st_size == size and digest(destination) == sha256:
            print(f"Verified {name}", flush=True)
            continue
        parts = args.target / f".{name}.parts"
        parts.mkdir(exist_ok=True)
        chunk = 8 * 1024 * 1024
        ranges = [(start, min(start + chunk, size) - 1) for start in range(0, size, chunk)]
        completed = 0
        with ThreadPoolExecutor(max_workers=max(1, args.workers)) as executor:
            futures = [executor.submit(download_part, base + name, parts / f"{index:06d}.part", start, end, size,
                                       not args.system_proxy) for index, (start, end) in enumerate(ranges)]
            for future in as_completed(futures):
                completed += future.result().stat().st_size
                print(f"{name}: {completed}/{size} ({completed / size:.1%}), elapsed {time.monotonic() - started:.1f}s", flush=True)
        temporary = destination.with_suffix(destination.suffix + ".assembling")
        with temporary.open("wb") as output:
            for index in range(len(ranges)):
                with (parts / f"{index:06d}.part").open("rb") as part:
                    while block := part.read(1024 * 1024):
                        output.write(block)
        actual = digest(temporary)
        if actual != sha256:
            raise RuntimeError(f"{name} SHA-256 mismatch: expected {sha256}, received {actual}; model not activated")
        temporary.replace(destination)
        for index in range(len(ranges)):
            (parts / f"{index:06d}.part").unlink()
        parts.rmdir()
        print(f"Verified {name} SHA-256 {actual}", flush=True)
    (args.target / "verified-model.json").write_text(json.dumps({
        "model": "Systran/faster-whisper-large-v3", "revision": OFFICIAL_REVISION,
        "downloadSource": args.source, "files": {name: {"size": size, "sha256": sha} for name, (size, sha) in FILES.items()},
    }, indent=2), encoding="utf-8")
    print(f"Ready: {args.target}; total {time.monotonic() - started:.1f}s", flush=True)


if __name__ == "__main__":
    main()
