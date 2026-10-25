package com.vimix.workbench.model;

import java.time.Instant;
import java.util.List;

/** 图片设计的结构化观察与用户可编辑生成稿；观察不构成商品事实。 */
public final class ImageDesignModels {
    private ImageDesignModels() {}

    public record Draft(String outputKind, String title, List<Long> sourceAssetIds, List<String> visibleElements,
            List<String> colorPalette, String composition, List<String> visibleText, List<String> uncertainties,
            String headline, String body, String prompt, String aspectRatio) {}

    public record EditRequest(String title, List<Long> sourceAssetIds, List<String> visibleElements,
            List<String> colorPalette, String composition, List<String> visibleText, List<String> uncertainties,
            String headline, String body, String prompt, String aspectRatio, Long expectedPlanVersionId) {}

    public record View(long id, long planVersionId, String outputKind, String title, List<Long> sourceAssetIds,
            List<String> visibleElements, List<String> colorPalette, String composition, List<String> visibleText,
            List<String> uncertainties, String headline, String body, String prompt, String aspectRatio, Instant createdAt) {}

    public record Row(long id, long projectId, long planVersionId, String designJson, Instant createdAt) {}
}
