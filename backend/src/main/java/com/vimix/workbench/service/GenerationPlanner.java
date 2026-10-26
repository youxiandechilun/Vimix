package com.vimix.workbench.service;

import com.vimix.asset.model.AssetRows.AssetListRow;
import com.vimix.asset.service.AssetService;
import com.vimix.asset.service.ProfileService;
import com.vimix.common.web.BusinessException;
import com.vimix.common.web.ErrorCode;
import com.vimix.credit.service.CreditAccountService;
import com.vimix.modelcfg.model.ModelRows.Kind;
import com.vimix.modelcfg.service.ModelCatalogService;
import com.vimix.modelcfg.service.ModelCatalogService.Resolved;
import com.vimix.workbench.model.WorkbenchRows.ShotRow;
import com.vimix.workbench.service.PlanService.PlanDetail;
import com.vimix.workbench.service.media.MediaReferencePolicy;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;
import org.springframework.stereotype.Service;

/**
 * 把确认的逐镜方案拆成实际请求供应商的生成单位并报价：图片按成功张、视频按成功条固定积分。
 * 图片与视频分开报价；所有镜头先生成可检查图片，视频只能使用用户明确确认的候选图。
 */
@Service
public class GenerationPlanner {

    /** 视频参考图上限（与 openai-video 的 reference_images 一致）。 */
    static final int MAX_REFERENCES = 7;

    static final String EDIT_PROMPT_PREFIX = "以输入图中的商品与人物为准，外观（形状、颜色、材质、标签文字与版式、面部、发型与服饰）"
            + "保持完全一致，不增删商品部件，生成这一镜的首帧静态画面：";

    /**
     * stepType: IMAGE / VIDEO；inputAssetId 为用户素材输入；inputCandidateId 为已审核候选图。
     * fromPreviousImage 保留旧响应字段但新任务始终为 false；阶段不能互相串联。
     * referenceAssetIds 为保持外观用的参考图素材（本镜绑定图与所属资料的多角度图），不含 inputAssetId。
     */
    public record UnitPlan(int stepNo, String stepType, long shotId, int shotNo, String method, Long inputAssetId,
            boolean fromPreviousImage, String prompt, int durationMs, List<Long> referenceAssetIds, Long inputCandidateId,
            Integer dependencyStepNo, String inputMode) {

        public UnitPlan {
            referenceAssetIds = referenceAssetIds == null ? List.of() : List.copyOf(referenceAssetIds);
            inputMode = inputMode == null ? "DIRECT" : inputMode;
        }

        public UnitPlan(int stepNo, String stepType, long shotId, int shotNo, String method, Long inputAssetId,
                boolean fromPreviousImage, String prompt, int durationMs, List<Long> referenceAssetIds, Long inputCandidateId) {
            this(stepNo, stepType, shotId, shotNo, method, inputAssetId, fromPreviousImage, prompt, durationMs,
                    referenceAssetIds, inputCandidateId, null, "DIRECT");
        }
    }

    public record QuoteLine(String kind, long modelId, String modelName, long priceVersionId, long unitPriceMicro,
            int units, long subtotalMicro, boolean isDev, String source) {
    }

    public record Quote(long planVersionId, List<QuoteLine> lines, long totalMicro, long availableMicro,
            long shortfallMicro, List<String> blockers, List<UnitPlan> units, String stage) {
    }

    private final ModelCatalogService catalog;
    private final AssetService assets;
    private final CreditAccountService credits;
    private final ProfileService profiles;
    private final GenerationReviewService review;

    public GenerationPlanner(ModelCatalogService catalog, AssetService assets, CreditAccountService credits,
            ProfileService profiles, GenerationReviewService review) {
        this.catalog = catalog;
        this.assets = assets;
        this.credits = credits;
        this.profiles = profiles;
        this.review = review;
    }

    public Quote quote(long userId, PlanDetail plan, List<ShotRow> shots, Long imageModelId, Long videoModelId) {
        return quote(userId, plan, shots, imageModelId, videoModelId, "IMAGES", Map.of());
    }

    public static String stage(String value) {
        if (value == null || value.isBlank()) return "IMAGES";
        if (!List.of("IMAGES", "VIDEOS", "AUTO", "CONTINUOUS").contains(value)) {
            throw new BusinessException(ErrorCode.BAD_REQUEST, "生成阶段无效");
        }
        return value;
    }

    public static boolean automatic(String stage) { return "AUTO".equals(stage) || "CONTINUOUS".equals(stage); }

    /** 继续使用原任务冻结的单位，不重新读取已编辑的方案或项目资料。 */
    public Quote quoteRetry(long userId, long planId, List<UnitPlan> units, Long imageModelId, Long videoModelId,
            String stage, List<String> inputBlockers) {
        List<String> blockers = new ArrayList<>(inputBlockers);
        List<QuoteLine> lines = new ArrayList<>();
        int images = (int) units.stream().filter(u -> "IMAGE".equals(u.stepType())).count();
        int videos = units.size() - images;
        if (images > 0) line(userId, Kind.IMAGE, imageModelId, images, lines, blockers, units, Map.of());
        if (videos > 0) line(userId, Kind.VIDEO, videoModelId, videos, lines, blockers, units, Map.of());
        long total = lines.stream().mapToLong(QuoteLine::subtotalMicro).sum();
        long available = credits.summary(userId).availableMicro();
        return new Quote(planId, lines, total, available, Math.max(0, total - available), blockers, units, stage);
    }

    public Quote quote(long userId, PlanDetail plan, List<ShotRow> shots, Long imageModelId, Long videoModelId,
            String requestedStage, Map<Long, Long> imageSelections) {
        String stage = stage(requestedStage);
        List<String> blockers = new ArrayList<>();
        if (automatic(stage)) return automaticQuote(userId, plan, shots, imageModelId, videoModelId, stage);
        if ("VIDEOS".equals(stage) && !"VIDEO".equals(plan.plan().outputKind())) {
            throw new BusinessException(ErrorCode.BAD_REQUEST, "海报和商品宣传图只生成静态图片，不能提交视频阶段");
        }
        if ("VIDEOS".equals(stage) && !"CONFIRMED".equals(plan.plan().status())) {
            blockers.add("请先确认方案并生成图片，再审核图片后开始视频");
        }
        Map<Long, List<Long>> profileImages = "VIDEO".equals(plan.plan().outputKind()) ? profiles.imageGroups(userId) : Map.of();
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
            List<Long> references = references(images, profileImages, assetMap);
            if ("IMAGES".equals(stage)) {
                if ("IMAGE_EDIT".equals(shot.generationMethod()) && image == null) {
                    blockers.add("镜头 " + shot.shotNo() + " 为图像编辑，需要先选择一张图片素材");
                }
                String prompt = image == null ? shot.prompt() : ("VIDEO".equals(plan.plan().outputKind()) ? EDIT_PROMPT_PREFIX
                        : "以输入图片里的真实商品、人物外观为准，按照以下独立图片设计生成完整宣传图，不生成视频或分镜：") + shot.prompt();
                units.add(new UnitPlan(step++, "IMAGE", shot.id(), shot.shotNo(), image == null ? "TEXT_TO_IMAGE" : "IMAGE_EDIT",
                        image, false, prompt, shot.durationMs(), without(references, image), null));
            } else {
                if ("VIDEO_TO_VIDEO".equals(shot.generationMethod())) {
                    blockers.add("镜头 " + shot.shotNo() + " 的视频转换暂不支持同时使用审核图片，请先将方案改为图生视频");
                }
                Long selected = imageSelections.get(shot.id());
                if (selected == null) blockers.add("镜头 " + shot.shotNo() + " 请先选择并确认一张生成图片");
                else {
                    try { review.validate(userId, plan.plan().id(), shot.id(), selected); }
                    catch (BusinessException ex) { blockers.add("镜头 " + shot.shotNo() + "：" + ex.getMessage()); }
                }
                // 视频统一从审核图片开始，不能隐式补图或使用最新结果替代用户选择。
                units.add(new UnitPlan(step++, "VIDEO", shot.id(), shot.shotNo(), "IMAGE_TO_VIDEO", null, false,
                        shot.prompt(), shot.durationMs(), references, selected));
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
        return new Quote(plan.plan().id(), lines, total, available, Math.max(0, total - available), blockers, units, stage);
    }

    private Quote automaticQuote(long userId, PlanDetail plan, List<ShotRow> shots, Long imageModelId,
            Long videoModelId, String stage) {
        if (!"VIDEO".equals(plan.plan().outputKind())) {
            throw new BusinessException(ErrorCode.BAD_REQUEST, "静态图片设计不使用视频自动成片");
        }
        List<String> blockers = new ArrayList<>();
        List<UnitPlan> units = new ArrayList<>();
        Map<Long, List<Long>> groups = profiles.imageGroups(userId);
        LinkedHashSet<Long> ids = new LinkedHashSet<>();
        plan.shotAssets().values().forEach(values -> values.forEach(id -> {
            ids.add(id); ids.addAll(groups.getOrDefault(id, List.of()));
        }));
        Map<Long, AssetListRow> assetMap = assets.byIds(userId, List.copyOf(ids)).stream()
                .collect(Collectors.toMap(AssetListRow::id, a -> a));
        Integer previousVideo = null;
        for (ShotRow shot : shots.stream().sorted(java.util.Comparator.comparingInt(ShotRow::shotNo)).toList()) {
            List<Long> images = plan.shotAssets().getOrDefault(shot.id(), List.of()).stream()
                    .filter(id -> assetMap.containsKey(id) && "IMAGE".equals(assetMap.get(id).assetType())).toList();
            List<Long> refs = references(images, groups, assetMap);
            Integer source;
            String mode;
            if ("AUTO".equals(stage) || previousVideo == null) {
                Long image = images.isEmpty() ? null : images.getFirst();
                source = units.size() + 1;
                units.add(new UnitPlan(source, "IMAGE", shot.id(), shot.shotNo(), image == null ? "TEXT_TO_IMAGE" : "IMAGE_EDIT",
                        image, false, image == null ? shot.prompt() : EDIT_PROMPT_PREFIX + shot.prompt(), shot.durationMs(),
                        without(refs, image), null));
                mode = "GENERATED_IMAGE";
            } else {
                source = previousVideo;
                mode = "PREVIOUS_VIDEO_LAST_FRAME";
            }
            int number = units.size() + 1;
            units.add(new UnitPlan(number, "VIDEO", shot.id(), shot.shotNo(), "IMAGE_TO_VIDEO", null, false,
                    shot.prompt(), shot.durationMs(), "AUTO".equals(stage) ? refs : List.of(), null, source, mode));
            previousVideo = number;
        }
        if (units.isEmpty()) blockers.add("请先生成包含镜头的创作方案");
        List<QuoteLine> lines = new ArrayList<>();
        int imageCount = (int) units.stream().filter(u -> "IMAGE".equals(u.stepType())).count();
        int videoCount = (int) units.stream().filter(u -> "VIDEO".equals(u.stepType())).count();
        if (imageCount > 0) line(userId, Kind.IMAGE, imageModelId, imageCount, lines, blockers, units, assetMap);
        if (videoCount > 0) line(userId, Kind.VIDEO, videoModelId, videoCount, lines, blockers, units, assetMap);
        long total = lines.stream().mapToLong(QuoteLine::subtotalMicro).sum();
        long available = credits.summary(userId).availableMicro();
        return new Quote(plan.plan().id(), lines, total, available, Math.max(0, total - available), blockers, units, stage);
    }

    public Quote imageEditQuote(long userId, PlanDetail plan, ShotRow shot, long candidateId, String prompt, Long modelId) {
        return imageEditQuote(userId, plan, shot, candidateId, prompt, modelId, List.of());
    }

    public Quote imageEditQuote(long userId, PlanDetail plan, ShotRow shot, long candidateId, String prompt, Long modelId,
            List<Long> referenceAssetIds) {
        review.validate(userId, plan.plan().id(), shot.id(), candidateId);
        List<Long> references = referenceAssetIds == null ? List.of() : referenceAssetIds.stream().distinct().toList();
        if (references.size() > 3) throw new BusinessException(ErrorCode.BAD_REQUEST, "目标图片之外最多添加 3 张商品参考图");
        references.forEach(id -> {
            if (id == null || id <= 0 || !"IMAGE".equals(assets.get(userId, id).assetType())) {
                throw new BusinessException(ErrorCode.BAD_REQUEST, "商品参考素材必须是本人可用图片");
            }
        });
        List<UnitPlan> units = List.of(new UnitPlan(1, "IMAGE", shot.id(), shot.shotNo(), "IMAGE_EDIT", null,
                false, prompt, shot.durationMs(), references, candidateId));
        List<QuoteLine> lines = new ArrayList<>();
        List<String> blockers = new ArrayList<>();
        line(userId, Kind.IMAGE, modelId, 1, lines, blockers, units, Map.of());
        long total = lines.stream().mapToLong(QuoteLine::subtotalMicro).sum();
        long available = credits.summary(userId).availableMicro();
        return new Quote(plan.plan().id(), lines, total, available, Math.max(0, total - available), blockers, units, "IMAGES");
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
        if (kind == Kind.IMAGE) {
            int limit = MediaReferencePolicy.imageInputs(resolved.model().protocol());
            units.stream().filter(unit -> "IMAGE".equals(unit.stepType()))
                    .filter(unit -> (unit.inputAssetId() == null && unit.inputCandidateId() == null ? 0 : 1)
                            + unit.referenceAssetIds().size() > limit)
                    .forEach(unit -> blockers.add("画面 " + unit.shotNo() + " 超过所选图片协议的 " + limit
                            + " 张输入图上限，请减少参考图片或更换模型"));
        }
        if (kind == Kind.VIDEO) {
            Integer maxDuration = resolved.model().maxDurationSeconds();
            boolean yuanAi = "yuanai-video".equals(resolved.model().protocol());
            Integer protocolLimit = switch (resolved.model().protocol()) {
                case "yuanai-video" -> 6;
                case "openai-video" -> 15;
                case "ark-video" -> 10;
                default -> null;
            };
            if (protocolLimit != null) maxDuration = maxDuration == null ? protocolLimit : Math.min(maxDuration, protocolLimit);
            if (yuanAi) {
                maxDuration = maxDuration == null ? 6 : Math.min(maxDuration, 6);
                // 此协议的已验证输入为一张审核首帧；商品多角度图已在图片阶段合入首帧。
                // 不把自动附加的本地资料图发送成未经验证的 reference_images 形状。
                units.replaceAll(u -> "VIDEO".equals(u.stepType()) ? new UnitPlan(u.stepNo(), u.stepType(), u.shotId(),
                        u.shotNo(), u.method(), u.inputAssetId(), u.fromPreviousImage(), u.prompt(), u.durationMs(),
                        List.of(), u.inputCandidateId(), u.dependencyStepNo(), u.inputMode()) : u);
            }
            if (maxDuration != null) {
                int limit = maxDuration;
                units.stream().filter(u -> "VIDEO".equals(u.stepType()) && u.durationMs() > (long) limit * 1000)
                        .forEach(u -> blockers.add("镜头 " + u.shotNo() + " 超过所选视频模型的 " + limit + " 秒上限，请先调整方案"));
            }
            int referenceLimit = MediaReferencePolicy.videoReferences(resolved.model().protocol());
            units.stream().filter(unit -> "VIDEO".equals(unit.stepType()) && unit.referenceAssetIds().size() > referenceLimit)
                    .forEach(unit -> blockers.add("镜头 " + unit.shotNo() + " 的额外参考图超过协议支持的 " + referenceLimit
                            + " 张；请在图片阶段合成主体，或更换支持这些参考图的视频模型"));
            boolean needsImage = units.stream().anyMatch(u -> "VIDEO".equals(u.stepType())
                    && (u.inputCandidateId() != null || u.fromPreviousImage() || !"DIRECT".equals(u.inputMode())
                    || (u.inputAssetId() != null && assetMap.get(u.inputAssetId()) != null
                    && "IMAGE".equals(assetMap.get(u.inputAssetId()).assetType()))));
            boolean needsVideo = units.stream().anyMatch(u -> "VIDEO_TO_VIDEO".equals(u.method()));
            if (needsImage && !inputs.contains("image")) {
                blockers.add("所选视频模型不支持图生视频，请更换支持图片输入的视频模型");
            }
            if (needsVideo && !inputs.contains("video")) {
                blockers.add("所选视频模型不支持视频生视频");
            }
        }
        if (kind == Kind.IMAGE && units.stream().anyMatch(u -> "IMAGE_EDIT".equals(u.method())) && !inputs.contains("image")) {
            blockers.add("所选图片模型不支持图片编辑，请更换支持图片输入的模型");
        }
        long price = resolved.price().unitPriceMicro();
        lines.add(new QuoteLine(kind.name(), resolved.model().id(), resolved.model().displayName(), resolved.price().id(),
                price, count, price * count, resolved.model().isDev(), resolved.source()));
    }

    /** 本镜参考图：先是明确绑定图，再补资料其他角度；保留全部ID供报价检查，不能截断后假装全部使用。 */
    private static List<Long> references(List<Long> images, Map<Long, List<Long>> profileImages,
            Map<Long, AssetListRow> assetMap) {
        LinkedHashSet<Long> refs = new LinkedHashSet<>(images);
        images.forEach(id -> refs.addAll(profileImages.getOrDefault(id, List.of())));
        return refs.stream().filter(id -> assetMap.get(id) != null && "IMAGE".equals(assetMap.get(id).assetType()))
                .toList();
    }

    private static List<Long> without(List<Long> ids, Long excluded) {
        return ids.stream().filter(id -> !id.equals(excluded)).toList();
    }

}
