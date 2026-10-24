"""仅复用匿名访客的 ttwid，不读取或保存用户的登录 Cookie。"""

from __future__ import annotations

import time
from collections.abc import Callable
from threading import Lock

from f2.apps.douyin.utils import TokenManager
from f2.exceptions.api_exceptions import APIConnectionError, APIResponseError, APITimeoutError


class GuestSession:
    def __init__(self, *, ttl_seconds: float = 600,
                 token_factory: Callable[[], str] | None = None,
                 clock: Callable[[], float] = time.monotonic,
                 pause: Callable[[float], None] = time.sleep):
        self._ttl_seconds = ttl_seconds
        self._token_factory = token_factory
        self._clock = clock
        self._pause = pause
        self._lock = Lock()
        self._ttwid: str | None = None
        self._expires_at = 0.0

    def cookie(self) -> str:
        with self._lock:
            if self._ttwid is None or self._clock() >= self._expires_at:
                # F2 的令牌请求沿用其网络配置；不修改进程或用户的代理设置。
                # 仅网络连接／超时可重试，认证、验证、限流失败原样向上传递。
                factory = self._token_factory or TokenManager.gen_ttwid
                for attempt in range(2):
                    try:
                        token = factory()
                        if not token:
                            raise APIResponseError("访客令牌响应为空")
                        break
                    except (APIConnectionError, APITimeoutError):
                        if attempt == 1:
                            raise
                        self._pause(0.25)
                # 只有成功取得令牌后才更新缓存；失败不得延长旧令牌有效期。
                self._ttwid = token
                self._expires_at = self._clock() + self._ttl_seconds
            ttwid = self._ttwid
        return f"ttwid={ttwid}; msToken={TokenManager.gen_false_msToken()};"
