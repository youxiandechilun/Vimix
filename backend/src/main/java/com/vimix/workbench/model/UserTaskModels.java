package com.vimix.workbench.model;

import java.time.Instant;
import java.util.List;

public final class UserTaskModels {
    private UserTaskModels() { }

    public record TaskListQuery(String status, String type, String keyword, Long creatorId,
            Instant createdFrom, Instant createdTo) { }

    /** 列表专用投影，外部服务错误不直接向用户展示。 */
    public record UserTaskRow(long id, String taskType, String status, String title, String stepType,
            String stepStatus, Integer progressDone, Integer progressTotal, String errorCode, String internalErrorMessage,
            String unitProgressText,
            Long referenceVideoId, Long projectId, Instant createdAt, Instant updatedAt,
            Long creatorId, String creatorName, Long inputTokens, Long outputTokens, boolean canCancel, Long analysisId,
            boolean hasConversation) {
        @Override public String toString() { return "UserTaskRow[id=" + id + ", errorCode=" + errorCode + "]"; }
    }

    public record UserTaskView(long id, String taskType, String status, String title, String progressText,
            Integer progressDone, Integer progressTotal, String errorMessage, Long referenceVideoId,
            Long projectId, Instant createdAt, Instant updatedAt, Long creatorId, String creatorName,
            Long inputTokens, Long outputTokens, boolean canCancel, Long analysisId, boolean hasConversation, String errorCode) { }

    /** 内部步骤投影；原始异常只用于已知类别识别，不进入公开响应。 */
    public record UserTaskStepRow(long id, int stepNo, String stepType, String status, String errorCode,
            String internalErrorMessage, boolean providerTaskRecorded, Instant startedAt, Instant finishedAt) {
        @Override public String toString() { return "UserTaskStepRow[id=" + id + ", errorCode=" + errorCode + "]"; }
    }

    public record UserTaskStepContent(long stepId, String summary) { }

    public record UserTaskStepView(long id, int stepNo, String stepType, String status, String progressText,
            String errorMessage, Instant startedAt, Instant finishedAt) { }

    public record UserTaskActivity(UserTaskView task, List<UserTaskStepView> steps, String errorCode) { }
}
