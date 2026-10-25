"""真实本机 HTTP 验证备用地址、重试边界与失败文件清理，不访问外部平台。"""

from collections import Counter
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
from pathlib import Path
import socket
import tempfile
import threading
import time
import unittest
from unittest.mock import patch

from adapter import F2Adapter
from media_download import _headers, media_urls
from source_errors import SourceError

VIDEO = b"\x00\x00\x00\x18ftypmp42" + b"video-data" * 100


class MediaHandler(BaseHTTPRequestHandler):
    calls = Counter()
    received_headers = {}

    def log_message(self, *_):
        pass

    def do_GET(self):
        self.calls[self.path] += 1
        self.received_headers[self.path] = dict(self.headers)
        if self.path == "/disconnect":
            self.send_response(200)
            self.send_header("Content-Length", str(len(VIDEO) + 1000))
            self.end_headers()
            self.wfile.write(VIDEO[:20])
            self.wfile.flush()
            self.connection.shutdown(socket.SHUT_RDWR)
            self.connection.close()
            return
        if self.path in {"/redirect", "/loop"}:
            self.send_response(302)
            self.send_header("Location", "/loop" if self.path == "/loop" else "/success")
            self.end_headers()
            return
        if self.path.startswith("/status/"):
            status = int(self.path.rsplit("/", 1)[1])
        elif self.path == "/transient" and self.calls[self.path] == 1:
            status = 503
        else:
            status = 200
        self.send_response(status)
        self.send_header("Content-Type", "video/mp4")
        self.send_header("Content-Length", str(len(VIDEO) if status == 200 else 0))
        self.end_headers()
        if status == 200:
            if self.path == "/slow":
                time.sleep(0.2)
            try:
                self.wfile.write(VIDEO)
            except (BrokenPipeError, ConnectionResetError):
                pass


class MediaDownloadTest(unittest.IsolatedAsyncioTestCase):
    @classmethod
    def setUpClass(cls):
        cls.server = ThreadingHTTPServer(("127.0.0.1", 0), MediaHandler)
        cls.thread = threading.Thread(target=cls.server.serve_forever, daemon=True)
        cls.thread.start()
        cls.base = f"http://127.0.0.1:{cls.server.server_port}"

    @classmethod
    def tearDownClass(cls):
        cls.server.shutdown()
        cls.server.server_close()
        cls.thread.join()

    def setUp(self):
        MediaHandler.calls.clear()
        MediaHandler.received_headers.clear()
        self.directory = tempfile.TemporaryDirectory()
        self.addCleanup(self.directory.cleanup)
        self.target = Path(self.directory.name) / "media.bin"
        self.adapter = F2Adapter()

    async def download(self, *paths):
        return await self.adapter.download({"urls": [self.base + path for path in paths]}, self.target)

    async def test_disconnected_primary_uses_same_video_backup_without_partial_bytes(self):
        result = await self.download("/disconnect", "/success")
        self.assertEqual(result["sizeBytes"], len(VIDEO))
        self.assertEqual(self.target.read_bytes(), VIDEO)
        self.assertEqual(MediaHandler.calls, {"/disconnect": 1, "/success": 1})

    async def test_temporary_http_failure_is_retried_once_when_no_backup_succeeds(self):
        await self.download("/transient")
        self.assertEqual(MediaHandler.calls["/transient"], 2)
        self.assertEqual(self.target.read_bytes(), VIDEO)

    async def test_expired_address_is_not_retried_and_backup_can_succeed(self):
        await self.download("/status/403", "/success")
        self.assertEqual(MediaHandler.calls, {"/status/403": 1, "/success": 1})

    async def test_permanent_http_failure_is_not_retried(self):
        with self.assertRaises(SourceError) as raised:
            await self.download("/status/404")
        self.assertFalse(raised.exception.retryable)
        self.assertEqual(MediaHandler.calls["/status/404"], 1)
        self.assertFalse(self.target.exists())

    async def test_rate_limit_stops_without_retrying_or_changing_addresses(self):
        with self.assertRaises(SourceError) as raised:
            await self.download("/status/429", "/success")
        self.assertEqual(raised.exception.code, "RATE_LIMITED")
        self.assertEqual(MediaHandler.calls, {"/status/429": 1})
        self.assertFalse(self.target.exists())

    async def test_redirect_loop_has_a_limit_and_is_not_retried(self):
        with self.assertRaises(SourceError) as raised:
            await self.download("/loop")
        self.assertFalse(raised.exception.retryable)
        self.assertEqual(MediaHandler.calls["/loop"], 6)
        self.assertFalse(self.target.exists())

    async def test_all_failed_attempts_remove_partial_file_and_do_not_expose_signed_url(self):
        with self.assertRaises(SourceError) as raised:
            await self.download("/disconnect")
        self.assertEqual(raised.exception.code, "MEDIA_CONNECTION_FAILED")
        self.assertEqual(MediaHandler.calls["/disconnect"], 2)
        self.assertNotIn(self.base, raised.exception.message)
        self.assertFalse(self.target.exists())

    async def test_partial_response_is_not_saved_as_complete_media(self):
        with self.assertRaises(SourceError):
            await self.download("/status/206")
        self.assertEqual(MediaHandler.calls["/status/206"], 1)
        self.assertFalse(self.target.exists())

    async def test_redirect_and_legacy_single_address_keep_working_without_sending_cookie_to_cdn(self):
        await self.adapter.download({"url": self.base + "/redirect", "cookie": "private-cookie"}, self.target)
        self.assertEqual(self.target.read_bytes(), VIDEO)
        self.assertNotIn("Cookie", MediaHandler.received_headers["/success"])
        self.assertEqual(MediaHandler.received_headers["/success"]["Accept-Encoding"], "identity")

    async def test_size_limit_cleans_file_and_does_not_try_same_large_media_again(self):
        with patch("media_download.MAX_DOWNLOAD_BYTES", 16):
            with self.assertRaises(SourceError) as raised:
                await self.download("/success", "/transient")
        self.assertEqual(raised.exception.code, "MEDIA_TOO_LARGE")
        self.assertEqual(MediaHandler.calls, {"/success": 1})
        self.assertFalse(self.target.exists())

    async def test_total_budget_stops_pending_download_and_removes_incomplete_file(self):
        with patch("media_download.DOWNLOAD_BUDGET_SECONDS", 0.05):
            with self.assertRaises(SourceError) as raised:
                await self.download("/slow", "/success")
        self.assertEqual(raised.exception.code, "MEDIA_TIMEOUT")
        self.assertEqual(MediaHandler.calls, {"/slow": 1})
        self.assertFalse(self.target.exists())

    def test_candidates_preserve_source_order_and_cookie_is_scoped_to_official_https(self):
        urls = ["https://v1.douyinvod.com/a", "https://v2.zjcdn.com/a", "https://v1.douyinvod.com/a"]
        self.assertEqual(media_urls(urls), urls[:2])
        self.assertEqual(media_urls(["file:///private", "https://user:secret@douyin.com/a"]), [])
        base = {"Cookie": "do-not-copy", "Authorization": "do-not-copy"}
        self.assertEqual(_headers(base, "https://www.douyin.com/a", "owned-cookie")["Cookie"], "owned-cookie")
        for url in ("https://v3.douyinvod.com/a", "https://douyin.com.evil.test/a", "http://douyin.com/a"):
            headers = _headers(base, url, "owned-cookie")
            self.assertNotIn("Cookie", headers)
            self.assertNotIn("Authorization", headers)


if __name__ == "__main__":
    unittest.main()
