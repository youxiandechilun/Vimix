"""同一媒体的备用地址下载；只重试有限的暂时网络故障，失败文件不会留作成功结果。"""

from __future__ import annotations

import asyncio
import logging
from pathlib import Path
from urllib.parse import urlsplit

import httpx

from source_errors import SourceError

LOG = logging.getLogger("douyin-source")
MAX_DOWNLOAD_BYTES = 512 * 1024 * 1024
MAX_DOWNLOAD_URLS = 3
DOWNLOAD_TIMEOUT = httpx.Timeout(30, connect=8)
DOWNLOAD_BUDGET_SECONDS = 150
RETRY_HTTP_STATUSES = {408, 425, 500, 502, 503, 504}


def media_urls(value: object) -> list[str]:
    """保留源服务给出的同一清晰度地址顺序，去重并限制尝试数量。"""
    values = value if isinstance(value, list) else [value]
    urls: list[str] = []
    for candidate in values:
        if not isinstance(candidate, str) or any(ord(char) < 32 for char in candidate):
            continue
        try:
            parsed = urlsplit(candidate)
            if parsed.scheme not in ("http", "https") or not parsed.hostname or parsed.username or parsed.password:
                continue
        except ValueError:
            continue
        if candidate not in urls:
            urls.append(candidate)
        if len(urls) == MAX_DOWNLOAD_URLS:
            break
    return urls


def _headers(base: dict[str, str], url: str, cookie: str | None) -> dict[str, str]:
    headers = {key: value for key, value in base.items() if key.lower() not in {"cookie", "authorization"}}
    headers.update({"Referer": "https://www.douyin.com/", "Accept-Encoding": "identity"})
    parsed = urlsplit(url)
    host = (parsed.hostname or "").lower()
    if cookie and parsed.scheme == "https" and (host == "douyin.com" or host.endswith(".douyin.com")):
        headers["Cookie"] = cookie
    return headers


async def _attempt(client: httpx.AsyncClient, url: str, target: Path, headers: dict[str, str]) -> int:
    size = 0
    async with client.stream("GET", url, headers=headers) as response:
        status = response.status_code
        if status == 429:
            raise SourceError("RATE_LIMITED", "媒体请求过于频繁，请稍后重试")
        if status != 200:
            raise SourceError("MEDIA_UNAVAILABLE", f"媒体下载失败（HTTP {status}）", status in RETRY_HTTP_STATUSES)
        with target.open("wb") as output:
            async for chunk in response.aiter_bytes(64 * 1024):
                size += len(chunk)
                if size > MAX_DOWNLOAD_BYTES:
                    raise SourceError("MEDIA_TOO_LARGE", "媒体超过下载上限")
                output.write(chunk)
    if not size:
        raise SourceError("MEDIA_UNAVAILABLE", "媒体为空")
    return size


async def download(urls: list[str], target: Path, headers: dict[str, str], cookie: str | None = None) -> dict:
    candidates = media_urls(urls)
    if not candidates:
        raise SourceError("BAD_REQUEST", "媒体地址无效")
    failure = SourceError("MEDIA_UNAVAILABLE", "媒体暂不可用，请重新获取后重试", True)
    completed = False
    try:
        async with asyncio.timeout(DOWNLOAD_BUDGET_SECONDS):
            async with httpx.AsyncClient(follow_redirects=True, max_redirects=5,
                                         timeout=DOWNLOAD_TIMEOUT, trust_env=False) as client:
                pending = candidates
                for attempt in range(2):
                    retry: list[str] = []
                    for url in pending:
                        target.unlink(missing_ok=True)
                        try:
                            size = await _attempt(client, url, target, _headers(headers, url, cookie))
                            completed = True
                            return {"path": str(target), "sizeBytes": size}
                        except httpx.TimeoutException:
                            failure = SourceError("MEDIA_TIMEOUT", "媒体下载超时，已尝试原视频的备用地址，请稍后重试", True)
                            retry.append(url)
                        except (httpx.NetworkError, httpx.RemoteProtocolError) as exc:
                            failure = SourceError("MEDIA_CONNECTION_FAILED", "视频服务器连接失败，已尝试原视频的备用地址，请检查网络后重试", True)
                            retry.append(url)
                            LOG.warning("媒体连接失败 host=%s attempt=%d type=%s", urlsplit(url).hostname,
                                        attempt + 1, type(exc).__name__)
                        except httpx.HTTPError:
                            failure = SourceError("MEDIA_UNAVAILABLE", "媒体地址或响应异常，请重新获取后重试")
                        except SourceError as exc:
                            if exc.code in {"MEDIA_TOO_LARGE", "RATE_LIMITED"}:
                                raise
                            failure = exc
                            if exc.retryable:
                                retry.append(url)
                    if not retry or attempt == 1:
                        break
                    pending = retry
                    await asyncio.sleep(0.25)
        raise failure
    except TimeoutError as exc:
        raise SourceError("MEDIA_TIMEOUT", "媒体下载超时，已尝试原视频的备用地址，请稍后重试", True) from exc
    finally:
        if not completed:
            target.unlink(missing_ok=True)
