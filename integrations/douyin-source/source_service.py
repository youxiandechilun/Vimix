"""Vimix 抖音数据源 sidecar：包装 F2（Johnserf-Seed/f2@f6be8c0，Apache-2.0）的现成解析、分页与下载能力。

只在本机内部监听，所有请求需携带 X-Internal-Token。不自写签名算法或采集请求；
Cookie 仅由 Spring Boot 按连接归属传入，不写日志、不返回调用方。
"""

from __future__ import annotations

import argparse
import asyncio
import json
import logging
import os
import sys
import uuid
from dataclasses import dataclass
from http import HTTPStatus
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
from pathlib import Path

from adapter import SourceError, F2Adapter

LOG = logging.getLogger("douyin-source")
SOURCE_NAME = "f2"
SOURCE_VERSION = "f6be8c0ffba9a127075bbeafe4838716650b6325"
MAX_REQUEST_BYTES = 1024 * 1024
REQUEST_TIMEOUT_SECONDS = 15


@dataclass(frozen=True)
class ServiceConfig:
    host: str
    port: int
    token: str
    download_dir: Path


class SourceHandler(BaseHTTPRequestHandler):
    config: ServiceConfig
    adapter: F2Adapter

    def setup(self) -> None:
        super().setup()
        self.connection.settimeout(REQUEST_TIMEOUT_SECONDS)

    def log_message(self, fmt: str, *args: object) -> None:  # 访问日志只记录路径与状态，不含正文
        LOG.info("%s %s", self.command, self.path.split("?")[0])

    def do_GET(self) -> None:
        if not self._authorized():
            return
        if self.path == "/health":
            self._send(HTTPStatus.OK, {"source": SOURCE_NAME, "version": SOURCE_VERSION, "status": "ok"})
            return
        self._send(HTTPStatus.NOT_FOUND, {"error": {"code": "NOT_FOUND", "message": "未知接口"}})

    def do_POST(self) -> None:
        if not self._authorized():
            return
        try:
            lengths = self.headers.get_all("Content-Length", [])
            if self.headers.get("Transfer-Encoding") or len(lengths) > 1:
                raise ValueError("unsupported request framing")
            raw_length = lengths[0] if lengths else "0"
            if not raw_length.isascii() or not raw_length.isdecimal():
                raise ValueError("invalid content length")
            length = int(raw_length)
            if length > MAX_REQUEST_BYTES:
                self._send(HTTPStatus.REQUEST_ENTITY_TOO_LARGE,
                           {"error": {"code": "BAD_REQUEST", "message": "请求内容过大"}})
                return
            raw = self.rfile.read(length)
            if len(raw) != length:
                raise ValueError("incomplete request body")
            body = json.loads(raw or b"{}")
            if not isinstance(body, dict):
                raise ValueError("body must be object")
        except TimeoutError:
            self._send(HTTPStatus.REQUEST_TIMEOUT,
                       {"error": {"code": "BAD_REQUEST", "message": "请求读取超时"}})
            return
        except (ValueError, RecursionError):
            self._send(HTTPStatus.BAD_REQUEST, {"error": {"code": "BAD_REQUEST", "message": "请求格式错误"}})
            return
        routes = {
            "/parse": self.adapter.parse,
            "/creator/profile": self.adapter.creator_profile,
            "/creator/posts": self.adapter.creator_posts,
            "/video/detail": self.adapter.video_detail,
            "/video/comments": self.adapter.comments,
            "/video/replies": self.adapter.replies,
            "/session/check": self.adapter.session_check,
            "/media/download": self._download,
        }
        handler = routes.get(self.path)
        if handler is None:
            self._send(HTTPStatus.NOT_FOUND, {"error": {"code": "NOT_FOUND", "message": "未知接口"}})
            return
        try:
            result = asyncio.run(handler(body))
            self._send(HTTPStatus.OK, {"data": result, "source": SOURCE_NAME, "version": SOURCE_VERSION})
        except SourceError as exc:
            self._send(HTTPStatus.OK, {"error": {"code": exc.code, "message": exc.message, "retryable": exc.retryable, "verificationUrl": exc.verification_url},
                                       "source": SOURCE_NAME, "version": SOURCE_VERSION})
        except Exception as exc:  # 原始异常可能含带令牌的 URL，只记录类型。
            LOG.warning("数据源调用失败 path=%s type=%s", self.path, type(exc).__name__)
            error = self.adapter.failure(exc)
            self._send(HTTPStatus.OK, {"error": {"code": error.code, "message": error.message, "retryable": error.retryable},
                                       "source": SOURCE_NAME, "version": SOURCE_VERSION})

    async def _download(self, body: dict) -> dict:
        target = self.config.download_dir / f"{uuid.uuid4().hex}.bin"
        return await self.adapter.download(body, target)

    def _authorized(self) -> bool:
        if self.headers.get("X-Internal-Token") != self.config.token:
            self._send(HTTPStatus.UNAUTHORIZED, {"error": {"code": "UNAUTHENTICATED", "message": "未授权"}})
            return False
        return True

    def _send(self, status: HTTPStatus, payload: dict) -> None:
        data = json.dumps(payload, ensure_ascii=False).encode("utf-8")
        self.send_response(status)
        self.send_header("Content-Type", "application/json; charset=utf-8")
        self.send_header("Content-Length", str(len(data)))
        self.end_headers()
        self.wfile.write(data)


def main(argv: list[str]) -> int:
    parser = argparse.ArgumentParser(description="Vimix 抖音数据源 sidecar（F2）")
    parser.add_argument("--host", default="127.0.0.1")
    parser.add_argument("--port", type=int, default=int(os.environ.get("VIMIX_SOURCE_PORT", "18095")))
    parser.add_argument("--data-dir", default=os.environ.get("VIMIX_DATA_DIR", str(Path(__file__).resolve().parents[2] / "data")))
    parser.add_argument("--log-file", default=None)
    args = parser.parse_args(argv)
    token = os.environ.get("VIMIX_INTERNAL_TOKEN", "local-internal-token-change-me")
    download_dir = Path(args.data_dir).resolve() / "temporary" / "source-downloads"
    download_dir.mkdir(parents=True, exist_ok=True)
    handlers: list[logging.Handler] = [logging.StreamHandler(sys.stdout)]
    if args.log_file:
        handlers.append(logging.FileHandler(args.log_file, encoding="utf-8"))
    logging.basicConfig(level=logging.INFO, format="%(asctime)s %(levelname)s %(name)s %(message)s", handlers=handlers)
    logging.getLogger("httpx").setLevel(logging.WARNING)  # httpx 的 INFO 会打印带令牌的完整 URL
    SourceHandler.config = ServiceConfig(args.host, args.port, token, download_dir)
    SourceHandler.adapter = F2Adapter()
    server = ThreadingHTTPServer((args.host, args.port), SourceHandler)
    LOG.info("douyin-source 监听 %s:%s（F2 %s）", args.host, args.port, SOURCE_VERSION[:7])
    try:
        server.serve_forever()
    except KeyboardInterrupt:
        pass
    finally:
        server.server_close()
    return 0


if __name__ == "__main__":
    sys.exit(main(sys.argv[1:]))
