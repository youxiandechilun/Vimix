package com.vimix.workbench.service;

import com.vimix.asset.model.AssetRows.AssetListRow;
import com.vimix.asset.service.AssetService;
import com.vimix.common.web.BusinessException;
import com.vimix.credit.service.CreditAccountService;
import com.vimix.modelcfg.model.ModelRows.Kind;
import com.vimix.modelcfg.service.ModelCatalogService;
import com.vimix.modelcfg.service.ModelCatalogService.Resolved;
import com.vimix.workbench.model.WorkbenchRows.ShotRow;
import com.vimix.workbench.service.PlanService.PlanDetail;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;
import org.springframework.stereotype.Service;

/**
 * 把确认的逐镜方案拆成实际请求供应商的生成单位并报价：图片按成功张、视频按成功条固定积分。
 * 图生视频无输入图时先生成关键帧图片（单独计费），辅助图不暗含免费。
 */
@Service
public class GenerationPlanner {

    /** stepType: IMAGE / VIDEO；inputAssetId 为用户素材输入；fromPreviousImage 表示用本镜关键帧图作输入。 */
    public record UnitPlan(int stepNo, String stepType, long shotId, int shotNo, String method, Long inputAssetId,
            boolean fromPreviousImage, String prompt, int durationMs) {
    }

    public record QuoteLine(String kind, long modelId, String modelName, long priceVersionId, long unitPriceMicro,
            int units, long subtotalMicro, boolean isDev, String source) {
    }

    public record Quote(long planVersionId, List<QuoteLine> lines, long totalMicro, long availableMicro,
            long shortfallMicro, List<String> blockers, List<UnitPlan> units) {
    }

    private final ModelCatalogService catalog;
    private final AssetService assets;
    private final CreditAccountService credits;

    public GenerationPlanner(ModelCatalogService catalog, AssetService assets, CreditAccountService credits) {
        this.catalog = catalog;
        this.assets = assets;
        this.credits = credits;
    }

    public Quote quote(long userId, PlanDetail plan, List<ShotRow> shots, Long imageModelId, Long videoModelId) {
        List<String> blockers = new ArrayList<>();
        List<Long> assetIds = plan.shotAssets().values().stream().flatMap(List::stream).distinct().toList();
        Map<Long, AssetListRow> assetMap = assets.byIds(userId, assetIds).stream()
                .collect(Collectors.toMap(AssetListRow::id, a -> a));
        List<UnitPlan> units = new ArrayList<>();
        int step = 1;
        for (ShotRow shot : shots) {
            List<AssetListRow> inputs = plan.shotAssets().getOrDefault(shot.id(), List.of()).stream()
                    .map(assetMap::get).filter(a -> a != null).toList();
            Long image = inputs.stream().filter(a -> "IMAGE".equals(a.assetType())).map(AssetListRow::id).findFirst().orElse(null);
            Long video = inputs.stream().filter(a -> "VIDEO".equals(a.assetType())).map(AssetListRow::id).findFirst().orElse(null);
            switch (shot.generationMethod()) {
                case "TEXT_TO_IMAGE" -> units.add(unit(step++, "IMAGE", shot, null, false));
                case "IMAGE_EDIT" -> {
                    if (image == null) {
                        blockers.add("镜头 " + shot.shotNo() + " 为图像编辑，需要先选择一张图片素材");
                    }
                    units.add(unit(step++, "IMAGE", shot, image, false));
                }
                case "IMAGE_TO_VIDEO" -> {
                    if (image == null) {
                        units.add(unit(step++, "IMAGE", shot, null, false));
                        units.add(unit(step++, "VIDEO", shot, null, true));
                    } else {
                        units.add(unit(step++, "VIDEO", shot, image, false));
                    }
                }
                case "VIDEO_TO_VIDEO" -> {
                    if (video == null) {
                        blockers.add("镜头 " + shot.shotNo() + " 为视频生视频，需要先选择一段视频素材");
                    }
                    units.add(unit(step++, "VIDEO", shot, video, false));
                }
                default -> units.add(unit(step++, "VIDEO", shot, null, false));
            }
        }
        List<QuoteLine> lines = new ArrayList<>();
        int imageUnits = (int) units.stream().filter(u -> "IMAGE".equals(u.stepType())).count();
        int videoUnits = units.size() - imageUnits;
        if (imageUnits > 0) {
            line(userId, Kind.IMAGE, imageModelId, imageUnits, lines, blockers, units, assetMap);
        }
        if (videoUnits > 0) {
            line(userId, Kind.VIDEO, videoModelId, videoUnits, lines, blockers, units, assetMap);
        }
        long total = lines.stream().mapToLong(QuoteLine::subtotalMicro).sum();
        long available = credits.summary(userId).availableMicro();
        return new Quote(plan.plan().id(), lines, total, available, Math.max(0, total - available), blockers, units);
    }

    private void line(long userId, Kind kind, Long explicitId, int count, List<QuoteLine> lines, List<String> blockers,
            List<UnitPlan> units, Map<Long, AssetListRow> assetMap) {
        Resolved resolved;
        try {
            resolved = catalog.resolve(userId, kind, explicitId);
        } catch (BusinessException ex) {
            blockers.add((kind == Kind.IMAGE ? "图片模型：" : "视频模型：") + ex.getMessage());
            return;
        }
        List<String> inputs = resolved.model().inputs();
        if (kind == Kind.VIDEO) {
            boolean needsImage = units.stream().anyMatch(u -> "VIDEO".equals(u.stepType())
                    && (u.fromPreviousImage() || (u.inputAssetId() != null && "IMAGE".equals(assetMap.get(u.inputAssetId()).assetType()))));
            boolean needsVideo = units.stream().anyMatch(u -> "VIDEO_TO_VIDEO".equals(u.method()));
            if (needsImage && !inputs.contains("image")) {
                blockers.add("所选视频模型不支持图生视频，可改为文生视频或更换模型");
            }
            if (needsVideo && !inputs.contains("video")) {
                blockers.add("所选视频模型不支持视频生视频");
            }
        }
        long price = resolved.price().unitPriceMicro();
        lines.add(new QuoteLine(kind.name(), resolved.model().id(), resolved.model().displayName(), resolved.price().id(),
                price, count, price * count, resolved.model().isDev(), resolved.source()));
    }

    private static UnitPlan unit(int stepNo, String type, ShotRow shot, Long inputAssetId, boolean fromPrevious) {
        return new UnitPlan(stepNo, type, shot.id(), shot.shotNo(), shot.generationMethod(), inputAssetId, fromPrevious,
                shot.prompt(), shot.durationMs());
    }
}
