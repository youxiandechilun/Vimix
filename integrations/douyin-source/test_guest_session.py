"""访客令牌缓存、失败重试与已有登录身份隔离；不调用外网。"""

import asyncio
import concurrent.futures
import os
import threading
import unittest
from unittest.mock import AsyncMock, Mock, patch

from adapter import F2Adapter
from guest_session import GuestSession
from f2.exceptions.api_exceptions import (
    APIConnectionError, APINotFoundError, APIRateLimitError, APITimeoutError, APIUnauthorizedError,
)


class GuestSessionTest(unittest.TestCase):
    def test_success_is_reused_until_ttl_then_refreshed(self):
        now = [0.0]
        factory = Mock(side_effect=["first", "second"])
        guest = GuestSession(token_factory=factory, clock=lambda: now[0], ttl_seconds=10)
        self.assertIn("ttwid=first;", guest.cookie())
        now[0] = 9.9
        self.assertIn("ttwid=first;", guest.cookie())
        now[0] = 10
        self.assertIn("ttwid=second;", guest.cookie())
        self.assertEqual(factory.call_count, 2)

    def test_two_threads_generate_only_one_ttwid(self):
        gate = threading.Barrier(2)
        factory = Mock(return_value="shared-guest")
        guest = GuestSession(token_factory=factory)

        def fetch():
            gate.wait(timeout=3)
            return guest.cookie()

        with concurrent.futures.ThreadPoolExecutor(max_workers=2) as pool:
            results = list(pool.map(lambda _: fetch(), range(2)))
        self.assertTrue(all("ttwid=shared-guest;" in r for r in results))
        factory.assert_called_once()

    def test_network_failure_is_retried_once_and_never_cached(self):
        factory = Mock(side_effect=[APIConnectionError("offline"), APITimeoutError("timeout"), "recovered"])
        pause = Mock()
        guest = GuestSession(token_factory=factory, pause=pause)
        with self.assertRaises(APITimeoutError):
            guest.cookie()
        self.assertIn("ttwid=recovered;", guest.cookie())
        self.assertEqual(factory.call_count, 3)
        pause.assert_called_once_with(0.25)

    def test_failed_refresh_does_not_return_or_extend_expired_token(self):
        now = [0.0]
        factory = Mock(side_effect=["old", APIConnectionError("offline"), APIConnectionError("offline"), "new"])
        guest = GuestSession(token_factory=factory, clock=lambda: now[0], ttl_seconds=10, pause=Mock())
        self.assertIn("ttwid=old;", guest.cookie())
        now[0] = 10
        with self.assertRaises(APIConnectionError):
            guest.cookie()
        self.assertIn("ttwid=new;", guest.cookie())
        self.assertEqual(factory.call_count, 4)

    def test_authentication_and_rate_limit_are_not_replayed(self):
        for error in (APIUnauthorizedError("login", 401), APIRateLimitError("slow", 429)):
            factory = Mock(side_effect=error)
            pause = Mock()
            with self.assertRaises(type(error)):
                GuestSession(token_factory=factory, pause=pause).cookie()
            factory.assert_called_once()
            pause.assert_not_called()

    def test_logged_in_cookie_bypasses_guest_cache_and_keeps_proxy_environment(self):
        adapter = F2Adapter()
        adapter._guest_session = Mock()
        with patch.dict(os.environ, {"HTTP_PROXY": "http://proxy.test:8080"}):
            result = adapter._kwargs({"cookie": "sessionid=account-a; msToken=a", "userAgent": "account-agent"})
            self.assertEqual(result["cookie"], "sessionid=account-a; msToken=a")
            self.assertFalse(result["_guest"])
            other = adapter._kwargs({"cookie": "sessionid=account-b; msToken=b"})
            self.assertEqual(other["cookie"], "sessionid=account-b; msToken=b")
            self.assertEqual(os.environ["HTTP_PROXY"], "http://proxy.test:8080")
        adapter._guest_session.cookie.assert_not_called()


class VideoDetailRetryTest(unittest.TestCase):
    def test_network_detail_failure_retries_with_same_identity(self):
        adapter = F2Adapter()
        crawler = Mock()
        crawler.fetch_post_detail = AsyncMock(side_effect=[APIConnectionError("network"), {
            "status_code": 0, "aweme_detail": {"aweme_id": "123", "desc": "title"},
        }])
        context = Mock()
        context.__aenter__ = AsyncMock(return_value=crawler)
        context.__aexit__ = AsyncMock(return_value=None)
        with patch("adapter.DouyinCrawler", return_value=context) as cls, \
                patch("adapter.PostDetail"), patch("adapter.asyncio.sleep", new_callable=AsyncMock):
            result = asyncio.run(adapter.video_detail({"awemeId": "123", "cookie": "sessionid=only-account"}))
        self.assertEqual(result["awemeId"], "123")
        self.assertEqual(crawler.fetch_post_detail.await_count, 2)
        self.assertTrue(all(call.args[0]["cookie"] == "sessionid=only-account" for call in cls.call_args_list))

    def test_rate_limit_does_not_retry_and_failure_classes_are_distinct(self):
        adapter = F2Adapter()
        crawler = Mock()
        crawler.fetch_post_detail = AsyncMock(side_effect=APIRateLimitError("slow", 429))
        context = Mock()
        context.__aenter__ = AsyncMock(return_value=crawler)
        context.__aexit__ = AsyncMock(return_value=None)
        with patch("adapter.DouyinCrawler", return_value=context), patch("adapter.PostDetail"):
            with self.assertRaises(APIRateLimitError):
                asyncio.run(adapter.video_detail({"awemeId": "123", "cookie": "sessionid=account"}))
        self.assertEqual(crawler.fetch_post_detail.await_count, 1)
        self.assertEqual(adapter.failure(APIConnectionError("network")).code, "UPSTREAM_CONNECTION_FAILED")
        self.assertEqual(adapter.failure(APITimeoutError("timeout")).code, "UPSTREAM_TIMEOUT")
        self.assertEqual(adapter.failure(APINotFoundError("gone")).code, "NOT_FOUND")
        self.assertEqual(adapter.failure(APIRateLimitError("slow", 429)).code, "RATE_LIMITED")


if __name__ == "__main__":
    unittest.main()
