"""F2 → Vimix 数据源 DTO 适配。只做调用、字段映射与错误分类；分页、签名和请求均由 F2 现成实现完成。"""

from __future__ import annotations

import re
from dataclasses import dataclass
from pathlib import Path
from typing import Any

import httpx
from f2.apps.douyin.crawler import DouyinCrawler
from f2.apps.douyin.filter import (
    PostCommentFilter,
    PostCommentReplyFilter,
    PostDetailFilter,
    UserPostFilter,
    UserProfileFilter,
)
from f2.apps.douyin.model import PostComment, PostCommentReply, PostDetail, UserPost, UserProfile
from f2.apps.douyin.utils import AwemeIdFetcher, ClientConfManager, SecUserIdFetcher, TokenManager

URL_PATTERN = re.compile(r"https?://[^\s，。]+")
MAX_DOWNLOAD_BYTES = 512 * 1024 * 1024


@dataclass
class SourceError(Exception):
    code: str
    message: str
    retryable: bool = False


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
    if isinstance(value, list):
        for item in value:
            found = _first_url(item)
            if found:
                return found
        return None
    return value if isinstance(value, str) and value.startswith("http") else None


class F2Adapter:
    """每次调用用调用方给出的 Cookie 建立 F2 crawler；未提供时使用 F2 生成的访客令牌（覆盖受限）。"""

    def _kwargs(self, body: dict) -> dict:
        conf = ClientConfManager.client()
        headers = dict(conf.get("headers") or {})
        if body.get("userAgent"):
            headers["User-Agent"] = str(body["userAgent"])[:300]
        cookie = body.get("cookie")
        guest = not cookie
        if guest:
            cookie = f"ttwid={TokenManager.gen_ttwid()}; msToken={TokenManager.gen_false_msToken()};"
        return {"headers": headers, "cookie": cookie, "proxies": {"http://": None, "https://": None},
                "timeout": 10, "_guest": guest}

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
        p = UserProfileFilter(response)
        if _text(p.nickname) is None:
            raise SourceError("NOT_FOUND", "未取得博主资料，可能链接失效或需要登录会话")
        return {"secUserId": _text(p.sec_user_id) or body["secUserId"], "nickname": _text(p.nickname),
                "signature": _text(p.signature), "avatarUrl": _first_url(p.avatar_url),
                "followerCount": _int(p.follower_count), "videoCount": _int(p.aweme_count),
                "guest": kwargs["_guest"]}

    async def creator_posts(self, body: dict) -> dict:
        kwargs = self._kwargs(body)
        cursor = int(body.get("cursor") or 0)
        count = max(1, min(int(body.get("count") or 18), 35))
        async with DouyinCrawler(kwargs) as crawler:
            response = await crawler.fetch_user_post(UserPost(max_cursor=cursor, count=count,
                                                              sec_user_id=str(body["secUserId"])))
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
        async with DouyinCrawler(kwargs) as crawler:
            response = await crawler.fetch_post_detail(PostDetail(aweme_id=str(body["awemeId"])))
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
        async with DouyinCrawler(kwargs) as crawler:
            response = await crawler.fetch_post_comment_reply(PostCommentReply(
                item_id=str(body["awemeId"]), comment_id=comment_id, cursor=cursor, count=count))
        page = PostCommentReplyFilter(response)
        return self._comment_page(page, comment_id, cursor, kwargs["_guest"])

    async def download(self, body: dict, target: Path) -> dict:
        url = str(body.get("url") or "")
        if not url.startswith("https://") and not url.startswith("http://"):
            raise SourceError("BAD_REQUEST", "媒体地址无效")
        kwargs = self._kwargs(body)
        headers = dict(kwargs["headers"]) | {"Cookie": kwargs["cookie"]}
        size = 0
        try:
            async with httpx.AsyncClient(follow_redirects=True, timeout=60, headers=headers) as client:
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
        items = []
        try:
            rows = page._to_list()
        except Exception:
            rows = []
        raw_times = _raw_list(page, "$.comments[*].create_time")
        for index, row in enumerate(rows):
            comment_id = _text(row.get("comment_id")) or _text(row.get("reply_id"))
            if comment_id is None:
                continue
            items.append({
                "commentId": comment_id,
                "parentId": parent_id,
                "replyToId": _text(row.get("reply_to_reply_id")),
                "authorSecUid": _text(row.get("sec_uid")),
                "authorName": _text(row.get("nickname")),
                "text": _text(row.get("comment_text")) or "",
                "createTime": _int(raw_times[index]) if index < len(raw_times) else None,
                "likeCount": _int(row.get("digg_count")),
                "replyCount": _int(row.get("reply_comment_total")),
            })
        next_cursor = _int(page.cursor)
        return {"items": items, "cursor": next_cursor, "hasMore": bool(page.has_more),
                "total": _int(page.total), "cursorAdvanced": next_cursor is not None and next_cursor != cursor,
                "guest": guest}
