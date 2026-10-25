package com.vimix.work.model;

import java.time.Instant;

public final class WorkRows {

    private WorkRows() {
    }

    public record WorkRow(long id, long userId, String workType, String title, Long objectId, String textContent,
            String sourceGroupKey, String sourceGroupName, Long sourceCreatorId, Long sourceReferenceVideoId,
            Long projectId, Long candidateId, Instant savedAt, Instant expiresAt, boolean permanent, int graceDays,
            Instant purgeAt, Long retentionPlanVersionId, String status, Long movedAssetId, long version, boolean isDev) {
    }

    public record GroupRow(String sourceGroupKey, String sourceGroupName, Long sourceCreatorId, int imageCount,
            int videoCount, int textCount, int recoverableCount, int audioCount) {
    }

    public record WorkExtraRow(long id, String projectTitle, Long durationMs) {
    }

    public record WorkEventRow(long id, long workId, String eventType, Instant oldExpiresAt, Instant newExpiresAt,
            Instant oldPurgeAt, Instant newPurgeAt, String operator, Instant createdAt) {
    }
}
