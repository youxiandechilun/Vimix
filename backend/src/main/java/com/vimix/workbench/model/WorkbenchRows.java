package com.vimix.workbench.model;

import java.time.Instant;

public final class WorkbenchRows {

    private WorkbenchRows() {
    }

    public record ProjectRow(long id, long userId, Long creatorId, String mode, String replaceMode, String title,
            String status, Long referenceVideoId, Long ruleVersionId, String draftText, Long textModelId,
            String reasoningEffort, Instant createdAt, Instant updatedAt, String workspace) {
        @org.apache.ibatis.annotations.AutomapConstructor
        public ProjectRow { workspace = workspace == null ? "WORKBENCH" : workspace; }
        public ProjectRow(long id, long userId, Long creatorId, String mode, String replaceMode, String title,
                String status, Long referenceVideoId, Long ruleVersionId, String draftText, Long textModelId,
                String reasoningEffort, Instant createdAt, Instant updatedAt) {
            this(id, userId, creatorId, mode, replaceMode, title, status, referenceVideoId, ruleVersionId,
                    draftText, textModelId, reasoningEffort, createdAt, updatedAt, "WORKBENCH");
        }
    }

    public record SelectionRow(long projectId, String itemType, long itemId) {
    }

    public record MessageRow(long id, long projectId, String role, String kind, String content, String payloadJson,
            String clientMessageId, String status, Instant createdAt) {
    }

    public record PlanRow(long id, long projectId, int versionNo, String status, String title, String topic,
            String scriptText, String voicePlan, String subtitlePlan, String keepNotes, String changeNotes,
            String author, boolean isDev, Instant createdAt, Instant confirmedAt, String outputKind, String aspectRatio) {
        @org.apache.ibatis.annotations.AutomapConstructor
        public PlanRow { aspectRatio = aspectRatio == null || aspectRatio.isBlank() ? "9:16" : aspectRatio; }
        public PlanRow(long id, long projectId, int versionNo, String status, String title, String topic,
                String scriptText, String voicePlan, String subtitlePlan, String keepNotes, String changeNotes,
                String author, boolean isDev, Instant createdAt, Instant confirmedAt, String outputKind) {
            this(id, projectId, versionNo, status, title, topic, scriptText, voicePlan, subtitlePlan, keepNotes,
                    changeNotes, author, isDev, createdAt, confirmedAt, outputKind, "9:16");
        }
        public PlanRow(long id, long projectId, int versionNo, String status, String title, String topic,
                String scriptText, String voicePlan, String subtitlePlan, String keepNotes, String changeNotes,
                String author, boolean isDev, Instant createdAt, Instant confirmedAt) {
            this(id, projectId, versionNo, status, title, topic, scriptText, voicePlan, subtitlePlan, keepNotes,
                    changeNotes, author, isDev, createdAt, confirmedAt, "VIDEO", "9:16");
        }
    }

    public record ShotRow(long id, long planVersionId, int shotNo, int durationMs, String visual, String copyText,
            String subtitle, String audioNote, String generationMethod, String prompt, String sourceRange,
            boolean needsUpdate, String executionJson) {
        @org.apache.ibatis.annotations.AutomapConstructor
        public ShotRow { }
        public ShotRow(long id, long planVersionId, int shotNo, int durationMs, String visual, String copyText,
                String subtitle, String audioNote, String generationMethod, String prompt, String sourceRange, boolean needsUpdate) {
            this(id,planVersionId,shotNo,durationMs,visual,copyText,subtitle,audioNote,generationMethod,prompt,sourceRange,needsUpdate,null);
        }
    }

    public record ShotAssetRow(long shotId, long assetId, String role) {
    }

    public record TaskRow(long id, long userId, Long projectId, Long messageId, String taskType, String status,
            String idempotencyKey, Long planVersionId, Long referenceVideoId, Long authorizationId, Long modelConfigId,
            Long priceVersionId, Integer progressDone, Integer progressTotal, String sdkUnitId, String sdkRunId,
            String errorCode, String errorMessage, boolean isDev, Instant createdAt, Instant updatedAt) {
    }

    public record StepRow(long id, long taskId, int stepNo, String stepType, Long shotId, String status,
            String providerCode, String providerTaskId, String errorCode, String errorMessage, Instant startedAt,
            Instant finishedAt) {
    }

    public record CandidateRow(long id, long userId, long projectId, long taskId, Long stepId, Integer shotNo,
            String kind, String title, Long objectId, String textContent, String status, boolean selectedForCompose,
            boolean isDev, Instant generatedAt, Instant expiresAt) {
    }

    public record AgentUnitRow(String unitId, long userId, long taskId, Long projectId, String purpose,
            String tokenHash, String status, Long referenceVideoId, Long creatorId, Long savedPlanId,
            Long savedAnalysisId, Long savedRuleVersionId, Long agentMessageId, String sdkRunId, boolean cleaned,
            String progressText, Instant createdAt, Instant finishedAt) {
    }

    public record RepeatConfigRow(long projectId, boolean enabled, long planVersionId, Long imageModelId,
            Long videoModelId, long maxMicro, boolean pauseOnMissingAsset, boolean pauseOnCapabilityChange,
            Instant updatedAt) {
    }

    /** 元素画布设置；analysisId 为空时为项目整体创作要求，非空时为参考分析元素的替换选择。 */
    public record ElementBindingRow(long projectId, String elementId, Long analysisId, String elementType, String action,
            Long assetId, Long profileId, String textValue, Instant updatedAt) {
    }
}
