"""使用实际 F2 Filter 验证缺失字段、头像与内嵌回复，不调用外网。"""
import unittest
import asyncio
from unittest.mock import AsyncMock, Mock, patch

from f2.apps.douyin.filter import PostCommentFilter, PostCommentReplyFilter
from adapter import F2Adapter, SourceError
from f2.exceptions.api_exceptions import APIRateLimitError, APIUnauthorizedError


class CommentMappingTest(unittest.TestCase):
    def test_video_details_keep_all_native_same_quality_backup_addresses(self):
        urls = ["https://v3.douyinvod.com/original", "https://v5.zjcdn.com/original"]
        crawler = Mock()
        crawler.fetch_post_detail = AsyncMock(return_value={"status_code": 0, "aweme_detail": {
            "aweme_id": "same-original", "video": {"play_addr": {"url_list": urls}},
        }})
        context = Mock()
        context.__aenter__ = AsyncMock(return_value=crawler)
        context.__aexit__ = AsyncMock(return_value=None)
        with patch("adapter.DouyinCrawler", return_value=context), patch("adapter.PostDetail"):
            detail = asyncio.run(F2Adapter().video_detail({"awemeId": "same-original", "cookie": "sessionid=test"}))
        self.assertEqual(detail["playUrl"], urls[0])
        self.assertEqual(detail["playUrls"], urls)
        self.assertEqual(F2Adapter._video_from_post({"video_play_addr": urls})["playUrls"], urls)

    def test_missing_user_does_not_shift_following_authors_or_dates(self):
        raw = {"comments": [
            {"cid": "1", "text": "第一条", "create_time": 100},
            {"cid": "2", "text": "第二条", "create_time": 200,
             "user": {"nickname": "小明 / 原始昵称", "sec_uid": "user-2",
                      "avatar_thumb": {"url_list": ["https://example.com/avatar.webp"]}}},
        ], "cursor": 20, "has_more": 1, "total": 2}
        page = F2Adapter._comment_page(PostCommentFilter(raw), None, 0, True)
        self.assertIsNone(page["items"][0]["authorName"])
        self.assertEqual(page["items"][1]["authorName"], "小明 / 原始昵称")
        self.assertEqual(page["items"][1]["authorSecUid"], "user-2")
        self.assertEqual(page["items"][1]["createTime"], 200)
        self.assertEqual(page["items"][1]["avatarUrl"], "https://example.com/avatar.webp")

    def test_embedded_creator_reply_keeps_parent_and_author(self):
        raw = {"comments": [{"cid": "top", "text": "问题", "reply_comment_total": 4,
                "reply_comment": [{"cid": "reply", "text": "博主回答", "user": {"sec_uid": "creator", "nickname": "作者"}}]}],
               "cursor": 20, "has_more": 1}
        page = F2Adapter._comment_page(PostCommentFilter(raw), None, 0, True)
        self.assertEqual(len(page["items"]), 2)
        self.assertEqual(page["items"][1]["parentId"], "top")
        self.assertEqual(page["items"][1]["authorSecUid"], "creator")
        self.assertTrue(page["hasMore"])

    def test_reply_endpoint_uses_requested_root_parent(self):
        page = F2Adapter._comment_page(PostCommentReplyFilter({"comments": [{"cid": "r", "text": "回复"}], "cursor": 3, "has_more": 0}), "top", 0, False)
        self.assertEqual(page["items"][0]["parentId"], "top")
        self.assertFalse(page["hasMore"])

    def test_challenge_preserves_only_official_verification_url(self):
        link = "https://verify.snssdk.com/captcha/test"
        with self.assertRaises(SourceError) as raised:
            F2Adapter._check_response({"status_code": 1105, "verify_check_info": '{"verify_url":"' + link + '"}'})
        self.assertEqual(raised.exception.code, "VERIFICATION_REQUIRED")
        self.assertEqual(raised.exception.verification_url, link)
        self.assertIsNone(F2Adapter._verification_url("https://douyin.com.evil.test/verify"))
        self.assertIsNone(F2Adapter._verification_url("https://user:pass@douyin.com/verify"))

    def test_rate_limit_and_authentication_errors_remain_distinct(self):
        self.assertEqual(F2Adapter.failure(APIRateLimitError("test", 429)).code, "RATE_LIMITED")
        self.assertEqual(F2Adapter.failure(APIUnauthorizedError("test", 401)).code, "LOGIN_REQUIRED")
        self.assertEqual(F2Adapter.failure(APIUnauthorizedError("test", 403)).code, "VERIFICATION_REQUIRED")
        with self.assertRaises(SourceError) as raised:
            F2Adapter._check_response({"status_code": 429, "message": "too many requests"})
        self.assertEqual(raised.exception.code, "RATE_LIMITED")


if __name__ == "__main__":
    unittest.main()
