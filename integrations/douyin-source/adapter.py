"""F2 → Vimix 数据源 DTO 适配。只做调用、字段映射与错误分类；分页、签名和请求均由 F2 现成实现完成。"""

from __future__ import annotations

import re
import json
import asyncio
from dataclasses import dataclass
from pathlib import Path
from typing import Any
from urllib.parse import urlsplit

import httpx
from f2.apps.douyin.crawler import DouyinCrawler
from f2.apps.douyin.filter import (
    PostCommentFilter,
    PostCommentReplyFilter,
    PostDetailFilter,
    UserPostFilter,
    UserProfileFilter,
)
from f2.apps.douyin.model import PostComment, PostCommentReply, PostDetail, UserPost, UserProfile, UserCollects
from f2.apps.douyin.utils import AwemeIdFetcher, ClientConfManager, SecUserIdFetcher
from f2.exceptions.api_exceptions import (
    APIConnectionError, APINotFoundError, APIRateLimitError, APITimeoutError, APIUnauthorizedError,
)
from guest_session import GuestSession

URL_PATTERN = re.compile(r"https?://[^\s，。]+")
MAX_DOWNLOAD_BYTES = 512 * 1024 * 1024


@dataclass
class SourceError(Exception):
    code: str
    message: str
    retryable: bool = False
    verification_url: str | None = None


def _text(value: Any) -> str | None:
    if value is None:
        return None
    if isinstance(value, list):
        value = value[0] if value else None
    return None if value in (None, "") else str(value)


def _int(value: Any) -> int | None:
    if isinstance(value, list):
        value = value[0] if value else None
    try:
        return None if value in (None, "") else int(value)
    except (TypeError, ValueError):
        return None


def _raw_list(model: Any, path: str) -> list:
    """读取未经 F2 本地时区格式化的原始字段（秒级时间戳）。"""
    try:
        values = model._get_list_attr_value(path)
    except Exception:
        return []
    return values if isinstance(values, list) else [values]


def _first_url(value: Any) -> str | None:
    if isinstance(value, dict):
        return _first_url(value.get("url_list") or value.get("url"))
    if isinstance(value, list):
        for item in value:
            found = _first_url(item)
            if found:
                return found
        return None
    return value if isinstance(value, str) and value.startswith("http") else None


class F2Adapter:
    """每次调用用调用方给出的 Cookie 建立 F2 crawler；未提供时使用 F2 生成的访客令牌（覆盖受限）。"""

    def __init__(self):
        self._guest_session = GuestSession()

    def _kwargs(self, body: dict) -> dict:
        conf = ClientConfManager.client()
        headers = dict(conf.get("headers") or {})
        if body.get("userAgent"):
            headers["User-Agent"] = str(body["userAgent"])[:300]
        cookie = body.get("cookie")
        guest = not cookie
        if guest:
            cookie = self._guest_session.cookie()
        return {"headers": headers, "cookie": cookie, "proxies": {"http://": None, "https://": None},
                "timeout": 10, "max_retries": 1, "_guest": guest}

    @staticmethod
    def failure(exc: Exception) -> SourceError:
        if isinstance(exc, APIRateLimitError) or getattr(exc, "status_code", None) == 429:
            return SourceError("RATE_LIMITED", "抖音请求频繁，采集已暂停，请稍后重试")
        if isinstance(exc, APIUnauthorizedError):
            if getattr(exc, "status_code", None) == 403:
                return SourceError("VERIFICATION_REQUIRED", "抖音要求安全验证，请到账号管理打开官方页面处理")
            return SourceError("LOGIN_REQUIRED", "抖音登录会话已失效，请重新登录")
        if isinstance(exc, APITimeoutError):
            return SourceError("UPSTREAM_TIMEOUT", "连接抖音数据源超时，请检查网络或代理后重试", True)
        if isinstance(exc, APIConnectionError):
            return SourceError("UPSTREAM_CONNECTION_FAILED", "连接抖音数据源失败，请检查网络或代理后重试", True)
        if isinstance(exc, APINotFoundError):
            return SourceError("NOT_FOUND", "未找到该抖音作品或资料，可能已删除或不可见")
        return SourceError("UPSTREAM_ERROR", "数据源暂未返回有效结果，请稍后重试", True)

    @staticmethod
    def _verification_url(value: Any) -> str | None:
        if not isinstance(value, str) or len(value) > 4000:
            return None
        try:
            url = urlsplit(value)
            host = (url.hostname or "").lower()
            if url.scheme != "https" or url.username or url.password or url.port not in (None, 443):
                return None
            if any(host == d or host.endswith("." + d) for d in ("douyin.com", "bytedance.com", "byteacct.com", "snssdk.com", "zijieapi.com")):
                return value
        except ValueError:
            pass
        return None

    @staticmethod
    def _check_response(raw: dict, guest: bool = False) -> None:
        containers = [raw]
        for key in ("verify_check_info", "verify_info", "captcha", "data"):
            value = raw.get(key)
            if isinstance(value, str):
                try:
                    value = json.loads(value)
                except (ValueError, TypeError):
                    value = None
            if isinstance(value, dict):
                containers.append(value)
        for obj in containers:
            for key in ("verify_url", "verifyUrl", "verification_url", "challenge_url", "redirect_url"):
                url = F2Adapter._verification_url(obj.get(key))
                if url:
                    raise SourceError("VERIFICATION_REQUIRED", "抖音要求安全或身份验证，请打开官方验证链接", False, url)
        if raw.get("status_code") not in (None, 0):
            message = str(raw.get("status_msg") or raw.get("message") or "").lower()
            if any(s in message for s in ("captcha", "verify", "验证", "人脸")):
                raise SourceError("VERIFICATION_REQUIRED", "抖音要求安全或身份验证，请在官方页面完成")
            if any(s in message for s in ("login", "登录")):
                raise SourceError("LOGIN_REQUIRED", "抖音登录会话不可用，请重新登录")
            if raw.get("status_code") == 429 or any(s in message for s in ("too many", "频繁", "rate limit")):
                raise SourceError("RATE_LIMITED", "抖音请求频繁，采集已暂停")
            raise SourceError("UPSTREAM_ERROR", "抖音暂未返回可用数据，请稍后重试", True)

    async def session_check(self, body: dict) -> dict:
        if not body.get("cookie"):
            raise SourceError("LOGIN_REQUIRED", "请先登录抖音账号")
        async with DouyinCrawler(self._kwargs(body)) as crawler:
            # 只用登录后接口的响应结构确认会话；不保留或返回用户收藏内容。
            raw = await crawler.fetch_user_collects(UserCollects(cursor=0, count=1))
        self._check_response(raw)
        if raw.get("status_code") == 0 and "collects_list" in raw:
            return {"loggedIn": True}
        raise SourceError("UPSTREAM_ERROR", "上游未确认登录状态，请打开官方窗口检查；原会话已保留", True)

    async def parse(self, body: dict) -> dict:
        raw = str(body.get("url") or "")
        match = URL_PATTERN.search(raw)
        if not match:
            raise SourceError("LINK_INVALID", "未找到可识别的链接")
        url = match.group(0)
        try:
            if "/user/" in url:
                return {"kind": "creator", "secUserId": await SecUserIdFetcher.get_sec_user_id(url), "url": url}
            if "/video/" in url or "/note/" in url or "modal_id=" in url:
                return {"kind": "video", "awemeId": await AwemeIdFetcher.get_aweme_id(url), "url": url}
            try:
                return {"kind": "video", "awemeId": await AwemeIdFetcher.get_aweme_id(url), "url": url}
            except Exception:
                return {"kind": "creator", "secUserId": await SecUserIdFetcher.get_sec_user_id(url), "url": url}
        except SourceError:
            raise
        except Exception as exc:
            raise SourceError("LINK_INVALID", "链接无法解析为抖音主页或作品") from exc

    async def creator_profile(self, body: dict) -> dict:
        kwargs = self._kwargs(body)
        async with DouyinCrawler(kwargs) as crawler:
            response = await crawler.fetch_user_profile(UserProfile(sec_user_id=str(body["secUserId"])))
        self._check_response(response, kwargs["_guest"])
        p = UserProfileFilter(response)
        if _text(p.nickname) is None:
            raise SourceError("NOT_FOUND", "未取得博主资料，可能链接失效或需要登录会话")
        return {"secUserId": _text(p.sec_user_id) or body["secUserId"], "nickname": _text(p.nickname),
                "signature": _text(p.signature_raw), "avatarUrl": _first_url(p._to_raw().get("user", {}).get("avatar_larger")) or _first_url(p.avatar_url),
                "followerCount": _int(p.follower_count), "videoCount": _int(p.aweme_count),
                "guest": kwargs["_guest"]}

    async def creator_posts(self, body: dict) -> dict:
        kwargs = self._kwargs(body)
        cursor = int(body.get("cursor") or 0)
        count = max(1, min(int(body.get("count") or 18), 35))
        async with DouyinCrawler(kwargs) as crawler:
            response = await crawler.fetch_user_post(UserPost(max_cursor=cursor, count=count,
                                                              sec_user_id=str(body["secUserId"])))
        self._check_response(response, kwargs["_guest"])
        page = UserPostFilter(response)
        items = []
        if page.has_aweme:
            raw_times = _raw_list(page, "$.aweme_list[*].create_time")
            # UserPostFilter 未暴露互动统计，按原始路径读取（与列表同序）
            stats = {key: _raw_list(page, f"$.aweme_list[*].statistics.{field}") for key, field in
                     (("likeCount", "digg_count"), ("commentCount", "comment_count"), ("shareCount", "share_count"),
                      ("collectCount", "collect_count"))}
            for index, row in enumerate(page._to_list()):
                item = self._video_from_post(row)
                item["createTime"] = _int(raw_times[index]) if index < len(raw_times) else None
                for key, values in stats.items():
                    item[key] = _int(values[index]) if index < len(values) else None
                items.append(item)
        next_cursor = _int(page.max_cursor)
        return {"items": items, "cursor": next_cursor, "hasMore": bool(page.has_more),
                "cursorAdvanced": next_cursor is not None and next_cursor != cursor, "guest": kwargs["_guest"]}

    async def video_detail(self, body: dict) -> dict:
        kwargs = self._kwargs(body)
        for attempt in range(2):
            try:
                async with DouyinCrawler(kwargs) as crawler:
                    response = await crawler.fetch_post_detail(PostDetail(aweme_id=str(body["awemeId"])))
                break
            except (APIConnectionError, APITimeoutError):
                if attempt == 1:
                    raise
                await asyncio.sleep(0.25)
        self._check_response(response, kwargs["_guest"])
        d = PostDetailFilter(response)
        if _text(d.aweme_id) is None:
            raise SourceError("NOT_FOUND", "未取得作品详情，可能作品不可见或需要登录会话")
        return {
            "awemeId": _text(d.aweme_id), "authorSecUid": _text(d.sec_user_id), "authorName": _text(d.nickname),
            "desc": _text(d.desc) or "", "createTime": _int(d._get_attr_value("$.aweme_detail.create_time")), "durationMs": _int(d.duration),
            "likeCount": _int(d.digg_count), "commentCount": _int(d.comment_count),
            "shareCount": _int(d.share_count), "collectCount": _int(d.collect_count),
            "coverUrl": _first_url(d.cover), "playUrl": _first_url(d.video_play_addr),
            "awemeType": _int(d.aweme_type), "guest": kwargs["_guest"],
        }

    async def comments(self, body: dict) -> dict:
        kwargs = self._kwargs(body)
        cursor = int(body.get("cursor") or 0)
        count = max(1, min(int(body.get("count") or 20), 50))
        async with DouyinCrawler(kwargs) as crawler:
            response = await crawler.fetch_post_comment(PostComment(aweme_id=str(body["awemeId"]), cursor=cursor,
                                                                    count=count))
        page = PostCommentFilter(response)
        return self._comment_page(page, None, cursor, kwargs["_guest"])

    async def replies(self, body: dict) -> dict:
        kwargs = self._kwargs(body)
        cursor = int(body.get("cursor") or 0)
        count = max(1, min(int(body.get("count") or 20), 50))
        comment_id = str(body["commentId"])
        try:
            async with DouyinCrawler(kwargs) as crawler:
                response = await crawler.fetch_post_comment_reply(PostCommentReply(
                    item_id=str(body["awemeId"]), comment_id=comment_id, cursor=cursor, count=min(count, 3)))
        except Exception as exc:
            if isinstance(exc, (APIRateLimitError, APIUnauthorizedError)):
                raise self.failure(exc) from exc
            if kwargs["_guest"]:
                raise SourceError("LOGIN_REQUIRED", "更多回复暂不可获取，请连接抖音登录会话后重试；已获取的回复会保留") from exc
            raise SourceError("UPSTREAM_ERROR", "回复暂不可获取，请稍后重试或重新连接抖音", True) from exc
        page = PostCommentReplyFilter(response)
        return self._comment_page(page, comment_id, cursor, kwargs["_guest"])

    async def download(self, body: dict, target: Path) -> dict:
        url = str(body.get("url") or "")
        if not url.startswith("https://") and not url.startswith("http://"):
            raise SourceError("BAD_REQUEST", "媒体地址无效")
        headers = dict(ClientConfManager.client().get("headers") or {})
        headers["Referer"] = "https://www.douyin.com/"
        if body.get("userAgent"):
            headers["User-Agent"] = str(body["userAgent"])[:300]
        host = (urlsplit(url).hostname or "").lower()
        if body.get("cookie") and url.startswith("https://") and (host == "douyin.com" or host.endswith(".douyin.com")):
            headers["Cookie"] = str(body["cookie"])
        size = 0
        try:
            async with httpx.AsyncClient(follow_redirects=True, timeout=60, headers=headers, trust_env=False) as client:
                async with client.stream("GET", url) as response:
                    if response.status_code != 200:
                        raise SourceError("MEDIA_UNAVAILABLE", f"媒体下载失败（HTTP {response.status_code}）", True)
                    with target.open("wb") as fh:
                        async for chunk in response.aiter_bytes(64 * 1024):
                            size += len(chunk)
                            if size > MAX_DOWNLOAD_BYTES:
                                raise SourceError("MEDIA_TOO_LARGE", "媒体超过下载上限")
                            fh.write(chunk)
        except SourceError:
            target.unlink(missing_ok=True)
            raise
        except httpx.HTTPError as exc:
            target.unlink(missing_ok=True)
            raise SourceError("MEDIA_UNAVAILABLE", "媒体下载失败", True) from exc
        if size == 0:
            target.unlink(missing_ok=True)
            raise SourceError("MEDIA_UNAVAILABLE", "媒体为空")
        return {"path": str(target), "sizeBytes": size}

    @staticmethod
    def _video_from_post(row: dict) -> dict:
        return {
            "awemeId": _text(row.get("aweme_id")), "authorSecUid": _text(row.get("sec_user_id")),
            "authorName": _text(row.get("nickname")), "desc": _text(row.get("desc")) or "",
            "createTime": _int(row.get("create_time")), "durationMs": _int(row.get("video_duration")),
            "coverUrl": _first_url(row.get("cover")), "playUrl": _first_url(row.get("video_play_addr")),
            "awemeType": _int(row.get("aweme_type")),
        }

    @staticmethod
    def _comment_page(page: PostCommentFilter, parent_id: str | None, cursor: int, guest: bool) -> dict:
        # 按每条原始对象取字段，避免 F2 的并列字段数组在缺失用户信息时错位；保留内嵌回复。
        raw = page._to_raw()
        F2Adapter._check_response(raw, guest)
        items: list[dict] = []
        def append(row: dict, parent: str | None) -> None:
            comment_id = _text(row.get("cid"))
            if not comment_id:
                return
            user = row.get("user") or {}
            items.append({"commentId": comment_id, "parentId": parent,
                          "replyToId": _text(row.get("reply_to_reply_id")),
                          "authorSecUid": _text(user.get("sec_uid")), "authorName": _text(user.get("nickname")),
                          "avatarUrl": _first_url(user.get("avatar_thumb")) or _first_url(user.get("avatar_medium")),
                          "text": _text(row.get("text")) or "", "createTime": _int(row.get("create_time")),
                          "likeCount": _int(row.get("digg_count")), "replyCount": _int(row.get("reply_comment_total"))})
            for reply in row.get("reply_comment") or []:
                if isinstance(reply, dict):
                    append(reply, parent or comment_id)
        for row in raw.get("comments") or []:
            if isinstance(row, dict):
                append(row, parent_id)
        next_cursor = _int(page.cursor)
        return {"items": items, "cursor": next_cursor, "hasMore": bool(page.has_more),
                "total": _int(page.total), "cursorAdvanced": next_cursor is not None and next_cursor != cursor,
                "guest": guest}
