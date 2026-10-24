package com.vimix.workbench.model;

import java.time.Instant;

public final class UserTaskModels {
    private UserTaskModels() { }

    /** 列表专用投影，外部服务错误不直接向用户展示。 */
    public record UserTaskRow(long id, String taskType, String status, String title, String stepType,
            String stepStatus, Integer progressDone, Integer progressTotal, String errorCode, String internalErrorMessage,
            Long referenceVideoId, Long projectId, Instant createdAt, Instant updatedAt) {
        @Override public String toString() { return "UserTaskRow[id=" + id + ", errorCode=" + errorCode + "]"; }
    }

    public record UserTaskView(long id, String taskType, String status, String title, String progressText,
            Integer progressDone, Integer progressTotal, String errorMessage, Long referenceVideoId,
            Long projectId, Instant createdAt, Instant updatedAt) { }
}
