package com.vimix.workbench.service;

import com.vimix.asset.model.AssetRows.AssetListRow;
import com.vimix.asset.service.AssetService;
import com.vimix.asset.service.ProfileService;
import com.vimix.common.web.BusinessException;
import com.vimix.credit.service.CreditAccountService;
import com.vimix.modelcfg.model.ModelRows.Kind;
import com.vimix.modelcfg.service.ModelCatalogService;
import com.vimix.modelcfg.service.ModelCatalogService.Resolved;
import com.vimix.workbench.model.WorkbenchRows.ShotRow;
import com.vimix.workbench.service.PlanService.PlanDetail;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;
import org.springframework.stereotype.Service;

/**
 * 把确认的逐镜方案拆成实际请求供应商的生成单位并报价：图片按成功张、视频按成功条固定积分。
 * 图生视频无输入图时先生成关键帧图片（单独计费），辅助图不暗含免费。
 * 图生视频绑定了人物／商品资料图（或多张图）时，先用图像编辑以这些图生成本镜首帧（单独按图片计费），再用首帧做图生视频；
 * 只绑定一张普通素材图时直接把它作为首帧。绑定资料图的镜头把资料的多角度图作为参考图一并传给编辑与视频，保持外观一致。
 */
@Service
public class GenerationPlanner {

    /** 视频参考图上限（与 openai-video 的 reference_images 一致）。 */
    static final int MAX_REFERENCES = 7;

    static final String EDIT_PROMPT_PREFIX = "以输入图中的商品与人物为准，外观（形状、颜色、材质、标签文字与版式、面部、发型与服饰）"
            + "保持完全一致，不增删商品部件，生成这一镜的首帧静态画面：";

    /**
     * stepType: IMAGE / VIDEO；inputAssetId 为用户素材输入；fromPreviousImage 表示用本镜关键帧图作输入。
     * referenceAssetIds 为保持外观用的参考图素材（本镜绑定图与所属资料的多角度图），不含 inputAssetId。
     */
    public record UnitPlan(int stepNo, String stepType, long shotId, int shotNo, String method, Long inputAssetId,
            boolean fromPreviousImage, String prompt, int durationMs, List<Long> referenceAssetIds) {

        public UnitPlan {
            referenceAssetIds = referenceAssetIds == null ? List.of() : List.copyOf(referenceAssetIds);
        }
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
    private final ProfileService profiles;

    public GenerationPlanner(ModelCatalogService catalog, AssetService assets, CreditAccountService credits,
            ProfileService profiles) {
        this.catalog = catalog;
        this.assets = assets;
        this.credits = credits;
        this.profiles = profiles;
    }

    public Quote quote(long userId, PlanDetail plan, List<ShotRow> shots, Long imageModelId, Long videoModelId) {
        List<String> blockers = new ArrayList<>();
        Map<Long, List<Long>> profileImages = profiles.imageGroups(userId);
        LinkedHashSet<Long> assetIds = new LinkedHashSet<>();
        plan.shotAssets().values().forEach(ids -> ids.forEach(id -> {
            assetIds.add(id);
            assetIds.addAll(profileImages.getOrDefault(id, List.of()));
        }));
        Map<Long, AssetListRow> assetMap = assets.byIds(userId, List.copyOf(assetIds)).stream()
                .collect(Collectors.toMap(AssetListRow::id, a -> a));
        List<UnitPlan> units = new ArrayList<>();
        int step = 1;
        for (ShotRow shot : shots) {
            List<AssetListRow> inputs = plan.shotAssets().getOrDefault(shot.id(), List.of()).stream()
                    .map(assetMap::get).filter(a -> a != null).toList();
            List<Long> images = inputs.stream().filter(a -> "IMAGE".equals(a.assetType())).map(AssetListRow::id).toList();
            Long image = images.isEmpty() ? null : images.get(0);
            Long video = inputs.stream().filter(a -> "VIDEO".equals(a.assetType())).map(AssetListRow::id).findFirst().orElse(null);
            List<Long> references = references(images, profileImages, assetMap);
            boolean material = images.stream().anyMatch(profileImages::containsKey);
            switch (shot.generationMethod()) {
                case "TEXT_TO_IMAGE" -> units.add(unit(step++, "IMAGE", shot, null, false));
                case "IMAGE_EDIT" -> {
                    if (image == null) {
                        blockers.add("镜头 " + shot.shotNo() + " 为图像编辑，需要先选择一张图片素材");
                    }
                    units.add(unit(step++, "IMAGE", shot, image, false, shot.prompt(), without(references, image)));
                }
                case "IMAGE_TO_VIDEO" -> {
                    if (image == null) {
                        units.add(unit(step++, "IMAGE", shot, null, false));
                        units.add(unit(step++, "VIDEO", shot, null, true));
                    } else if (material || images.size() > 1) {
                        // 资料图是外观参考而非成片首帧：先编辑出本镜场景的首帧，再图生视频，参考图贯穿两步
                        units.add(unit(step++, "IMAGE", shot, image, false, EDIT_PROMPT_PREFIX + shot.prompt(),
                                without(references, image)));
                        units.add(unit(step++, "VIDEO", shot, null, true, shot.prompt(), references));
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
                default -> units.add(unit(step++, "VIDEO", shot, null, false, shot.prompt(), references));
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

    /** 本镜参考图：先是绑定的图片，再补所属资料的其他图片，去重后最多 {@link #MAX_REFERENCES} 张。 */
    private static List<Long> references(List<Long> images, Map<Long, List<Long>> profileImages,
            Map<Long, AssetListRow> assetMap) {
        LinkedHashSet<Long> refs = new LinkedHashSet<>(images);
        images.forEach(id -> refs.addAll(profileImages.getOrDefault(id, List.of())));
        return refs.stream().filter(id -> assetMap.get(id) != null && "IMAGE".equals(assetMap.get(id).assetType()))
                .limit(MAX_REFERENCES).toList();
    }

    private static List<Long> without(List<Long> ids, Long excluded) {
        return ids.stream().filter(id -> !id.equals(excluded)).toList();
    }

    private static UnitPlan unit(int stepNo, String type, ShotRow shot, Long inputAssetId, boolean fromPrevious) {
        return unit(stepNo, type, shot, inputAssetId, fromPrevious, shot.prompt(), List.of());
    }

    private static UnitPlan unit(int stepNo, String type, ShotRow shot, Long inputAssetId, boolean fromPrevious,
            String prompt, List<Long> references) {
        return new UnitPlan(stepNo, type, shot.id(), shot.shotNo(), shot.generationMethod(), inputAssetId, fromPrevious,
                prompt, shot.durationMs(), references);
    }
}
