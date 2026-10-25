package com.vimix.workbench.model;

import com.vimix.workbench.service.PlanService.PlanDetail;
import java.time.Instant;
import java.util.List;

/** 聊天与画布读取的同一份项目产物，不保存另一份候选副本。 */
public final class CreativeStateModels {
    private CreativeStateModels() {}
    public record CopyBlock(long messageId, String title, String text, Instant createdAt) {}
    public record CanvasCandidate(long candidateId, String kind, String title, String status, String taskStatus,
            Long planVersionId, Long shotId, Integer shotNo, String previewUrl, String thumbnailUrl, String textContent,
            Instant generatedAt, Instant expiresAt, boolean selectedForCompose, boolean selectedForVideo,
            boolean canRestore, String restoreUnavailableReason, boolean isDev) {}
    public record State(PlanDetail latestPlan, List<CopyBlock> copyBlocks, List<CanvasCandidate> candidates,
            List<ImageDesignModels.View> designs, boolean copyBlocksTruncated, boolean candidatesTruncated, boolean designsTruncated) {}
    public record History(String kind, List<CopyBlock> copyBlocks, List<CanvasCandidate> candidates,
            List<ImageDesignModels.View> designs, long total, int page, int pageSize) {}
    public record CandidateProjection(long id, long userId, long projectId, long taskId, Long stepId, Integer shotNo,
            String kind, String title, Long objectId, String textContent, String status, boolean selectedForCompose,
            boolean isDev, Instant generatedAt, Instant expiresAt, String taskStatus, Long planVersionId, Long shotId,
            boolean selectedForVideo) {}
}
