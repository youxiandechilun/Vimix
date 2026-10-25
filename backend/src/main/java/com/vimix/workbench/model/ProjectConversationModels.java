package com.vimix.workbench.model;

import java.time.Instant;

/** 聊天收纳与独立分叉，不包含执行任务或计费授权。 */
public final class ProjectConversationModels {
    private ProjectConversationModels() { }

    public record ArchivedChat(long id, String title, Long creatorId, String mode, Instant updatedAt,
            Instant archivedAt) { }

    public record ArchiveState(long id, boolean archived, Instant archivedAt) { }

    public record ArchiveRow(long projectId, long userId, Instant archivedAt) { }

    public record ForkRequestRow(long userId, String idempotencyKey, long sourceProjectId,
            Long targetProjectId, Instant createdAt) { }
}
