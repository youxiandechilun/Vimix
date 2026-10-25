package com.vimix.creator.model;

import java.util.List;

/** 数据源 sidecar 的类型化响应（来自 F2 映射）。字段可能缺失，缺失按未知处理。 */
public final class SourceDtos {

    private SourceDtos() {
    }

    public record ParsedLink(String kind, String secUserId, String awemeId, String url) {
    }

    public record CreatorProfile(String secUserId, String nickname, String signature, String avatarUrl,
            Long followerCount, Long videoCount, boolean guest) {
    }

    public record VideoItem(String awemeId, String authorSecUid, String authorName, String desc, Long createTime,
            Long durationMs, Long likeCount, Long commentCount, Long shareCount, Long collectCount, String coverUrl,
            String playUrl, Integer awemeType, List<String> playUrls) {
        public VideoItem {
            playUrls = playUrls == null || playUrls.isEmpty()
                    ? playUrl == null || playUrl.isBlank() ? List.of() : List.of(playUrl)
                    : List.copyOf(playUrls);
        }
    }

    public record PostPage(List<VideoItem> items, Long cursor, boolean hasMore, boolean cursorAdvanced, boolean guest) {
    }

    public record CommentItem(String commentId, String parentId, String replyToId, String authorSecUid,
            String authorName, String text, Long createTime, Long likeCount, Long replyCount, String avatarUrl) {
    }

    public record CommentPage(List<CommentItem> items, Long cursor, boolean hasMore, Long total, boolean cursorAdvanced,
            boolean guest) {
    }

    public record Download(String path, long sizeBytes) {
    }

    public record SessionCheck(boolean loggedIn) {
    }

    public record SourceErrorBody(String code, String message, Boolean retryable, String verificationUrl) {
    }
}
