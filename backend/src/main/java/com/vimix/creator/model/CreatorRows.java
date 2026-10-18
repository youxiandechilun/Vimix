package com.vimix.creator.model;

import java.time.Instant;

public final class CreatorRows {

    private CreatorRows() {
    }

    public record CreatorRow(long id, long userId, String platform, String sourceUid, String nickname, String signature,
            String homeUrl, Long avatarObjectId, Long followerCount, Long videoCount, String category,
            String syncStatus, Instant syncedAt, boolean isDev, Instant createdAt) {
    }

    public record CreatorListRow(long id, String nickname, String signature, String homeUrl, Long avatarObjectId,
            Long followerCount, Long videoCount, String category, String syncStatus, Instant syncedAt, boolean isDev,
            int referenceCount, int analyzedCount, int ruleCount, String tagNames) {
    }

    public record SyncJobRow(long id, long creatorId, long userId, int requestedPages, String status, int fetchedCount,
            int newCount, Instant earliestPublishedAt, Instant latestPublishedAt, String nextCursor, Boolean hasMore,
            String stopReason, String errorMessage, String sourceName, Instant startedAt, Instant finishedAt) {
    }

    public record ConnectionRow(long id, long userId, String platform, String status, String credentialCipher,
            String userAgent, Instant createdAt, Instant verifiedAt) {
    }

    public record TagRow(long id, String name, int creatorCount) {
    }

    public record ReferenceRow(long id, long userId, Long creatorId, String platform, String sourceVideoId,
            String sourceAuthorUid, String sourceAuthorName, String title, String description, String shareUrl,
            Long coverObjectId, Long mediaObjectId, String mediaStatus, Long durationMs, Instant publishedAt,
            Long likeCount, Long commentCount, Long shareCount, Long collectCount, Instant metricsFetchedAt,
            String contentType, String seriesName, String analysisStatus, boolean isDev, Instant createdAt) {
    }

    public record CommentRow(long id, long referenceVideoId, String sourceCommentId, String parentSourceCommentId,
            String authorUid, String authorName, String content, Long likeCount, Long replyCount, Instant commentedAt,
            Instant fetchedAt, Boolean isCreatorReply, String creatorReplyBasis) {
    }

    public record FetchStateRow(long referenceVideoId, String parentKey, String nextCursor, Boolean hasMore,
            int fetchedCount, String sortBasis, Instant fetchedAt) {
    }
}
