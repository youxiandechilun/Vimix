package com.vimix.workbench.model;

import com.vimix.workbench.service.PlanService.PlanDraft;
import java.time.Instant;
import java.util.List;
import java.util.Map;

/** 编辑文档不等同已确认执行输入；发布后生成单独的不可变方案版本。 */
public final class CreationStudioModels {
    private CreationStudioModels() { }

    public record Document(long projectId, long revision, Map<String, Object> document, Instant updatedAt) { }
    public record SaveDocument(long expectedRevision, Map<String, Object> document) { }
    public record PublishPlan(long expectedRevision, PlanDraft draft) { }
    public record MediaPlan(String kind, String prompt, String title, String aspectRatio,
            List<Long> referenceAssetIds, Integer count, Integer durationSeconds, Long firstFrameAssetId,
            Long expectedRevision,String studioShotId) {
        public MediaPlan(String kind,String prompt,String title,String aspectRatio,List<Long> referenceAssetIds,
                Integer count,Integer durationSeconds,Long firstFrameAssetId) {
            this(kind,prompt,title,aspectRatio,referenceAssetIds,count,durationSeconds,firstFrameAssetId,null,null);
        }
        public MediaPlan(String kind,String prompt,String title,String aspectRatio,List<Long> referenceAssetIds,
                Integer count,Integer durationSeconds) {
            this(kind,prompt,title,aspectRatio,referenceAssetIds,count,durationSeconds,null,null,null);
        }
    }
    public record MediaBatchPlan(String title,List<MediaPlan> items,Long expectedRevision) {
        public MediaBatchPlan(String title,List<MediaPlan> items){this(title,items,null);}
    }
    public record AssetPlanItem(String assetKey, String prompt, List<Long> referenceAssetIds,
            String identitySourceKey, String aspectRatio) {
        public AssetPlanItem(String assetKey,String prompt,List<Long> referenceAssetIds) {
            this(assetKey,prompt,referenceAssetIds,null,null);
        }
    }
    public record AssetPlanRow(long shotId,String assetKey,Long identitySourceShotId,String aspectRatio) { }
    public record AssetPlans(long expectedRevision, String title, String aspectRatio, List<AssetPlanItem> items) { }
    public record Row(long projectId, long revision, String documentJson, Instant updatedAt) { }
}
