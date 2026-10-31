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
import com.vimix.workbench.model.VideoExecution;
import com.vimix.workbench.service.PlanService.PlanDetail;
import com.vimix.workbench.service.media.MediaReferencePolicy;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;
import org.springframework.stereotype.Service;

/**
 * 把确认的逐镜方案拆成实际请求供应商的生成单位并报价：图片按成功张、视频按成功条固定积分。
 * 支持先图后视频及确认整条报价后的自动生成；按镜头选择首帧重建或末帧续接。
 */
@Service
public class GenerationPlanner {
    @org.springframework.beans.factory.annotation.Autowired(required=false)
    @org.springframework.context.annotation.Lazy
    private PlanService studioPlans;

    /** 视频参考图上限（与 openai-video 的 reference_images 一致）。 */
    static final int MAX_REFERENCES = 7;

    static final String EDIT_PROMPT_PREFIX = "以输入图中的商品与人物为准，外观（形状、颜色、材质、标签文字与版式、面部、发型与服饰）"
            + "保持完全一致，不增删商品部件，生成这一镜的首帧静态画面：";

    /**
     * stepType: IMAGE / VIDEO / SPEECH；inputAssetId 为用户素材输入；inputCandidateId 为已审核候选图。
     * fromPreviousImage 保留旧响应字段但新任务始终为 false；阶段不能互相串联。
     * referenceAssetIds 为保持外观用的参考图素材（本镜绑定图与所属资料的多角度图），不含 inputAssetId。
     */
    public record UnitPlan(int stepNo, String stepType, long shotId, int shotNo, String method, Long inputAssetId,
            boolean fromPreviousImage, String prompt, int durationMs, List<Long> referenceAssetIds, Long inputCandidateId,
            Integer dependencyStepNo, String inputMode, String executionJson) {

        public UnitPlan {
            referenceAssetIds = referenceAssetIds == null ? List.of() : List.copyOf(referenceAssetIds);
            inputMode = inputMode == null ? "DIRECT" : inputMode;
        }

        public UnitPlan(int stepNo, String stepType, long shotId, int shotNo, String method, Long inputAssetId,
                boolean fromPreviousImage, String prompt, int durationMs, List<Long> referenceAssetIds, Long inputCandidateId,
                Integer dependencyStepNo, String inputMode) {
            this(stepNo,stepType,shotId,shotNo,method,inputAssetId,fromPreviousImage,prompt,durationMs,referenceAssetIds,inputCandidateId,dependencyStepNo,inputMode,null);
        }
        public UnitPlan(int stepNo, String stepType, long shotId, int shotNo, String method, Long inputAssetId,
                boolean fromPreviousImage, String prompt, int durationMs, List<Long> referenceAssetIds, Long inputCandidateId) {
            this(stepNo, stepType, shotId, shotNo, method, inputAssetId, fromPreviousImage, prompt, durationMs,
                    referenceAssetIds, inputCandidateId, null, "DIRECT", null);
        }
    }

    public record QuoteLine(String kind, long modelId, String modelName, long priceVersionId, long unitPriceMicro,
            int units, long subtotalMicro, boolean isDev, String source) {
    }

    public record Quote(long planVersionId, List<QuoteLine> lines, long totalMicro, long availableMicro,
            long shortfallMicro, List<String> blockers, List<UnitPlan> units, String stage, ReviewQuote review) {
        public Quote(long planVersionId,List<QuoteLine> lines,long totalMicro,long availableMicro,long shortfallMicro,
                List<String> blockers,List<UnitPlan> units,String stage) {
            this(planVersionId,lines,totalMicro,availableMicro,shortfallMicro,blockers,units,stage,null);
        }
    }
    public record ReviewQuote(long modelId,String modelName,long priceVersionId,long unitBudgetMicro,int units,
            long maxMicro,String reasoningEffort,String fingerprint,boolean isDev) { }

    private final ModelCatalogService catalog;
    private final AssetService assets;
    private final CreditAccountService credits;
    private final ProfileService profiles;
    private final GenerationReviewService review;
    @org.springframework.beans.factory.annotation.Autowired(required=false)
    private GenerationQualityPolicy qualityPolicy;
    @org.springframework.beans.factory.annotation.Autowired(required=false)
    private com.vimix.audio.service.LocalSpeechAvailability speechAvailability;
    @org.springframework.beans.factory.annotation.Autowired(required=false)
    @org.springframework.context.annotation.Lazy
    private ElementCanvasService elementCanvas;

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
        if (!List.of("IMAGES", "VIDEOS", "AUTO", "CONTINUOUS", "SMART", "DIRECT_VIDEO").contains(value)) {
            throw new BusinessException(ErrorCode.BAD_REQUEST, "生成阶段无效");
        }
        return value;
    }

    public static boolean automatic(String stage) { return stage!=null && Set.of("AUTO", "CONTINUOUS", "SMART").contains(stage); }

    /** 继续使用原任务冻结的单位，不重新读取已编辑的方案或项目资料。 */
    public Quote quoteRetry(long userId, long planId, List<UnitPlan> units, Long imageModelId, Long videoModelId,
            String stage, List<String> inputBlockers) {
        return quoteRetry(userId,planId,units,imageModelId,videoModelId,null,stage,inputBlockers,false);
    }
    public Quote quoteRetry(long userId,long planId,List<UnitPlan> units,Long imageModelId,Long videoModelId,
            Long speechModelId,String stage,List<String> inputBlockers,boolean reviewRequired) {
        return quoteRetry(userId,planId,units,imageModelId,videoModelId,speechModelId,stage,inputBlockers,reviewRequired,0);
    }
    public Quote quoteRetry(long userId,long planId,List<UnitPlan> units,Long imageModelId,Long videoModelId,
            Long speechModelId,String stage,List<String> inputBlockers,boolean reviewRequired,int reusedVideosToReview) {
        if (reusedVideosToReview<0) throw new IllegalArgumentException("无效的复用片段验收数量");
        List<String> blockers = new ArrayList<>(inputBlockers);
        List<QuoteLine> lines = new ArrayList<>();
        int images = (int) units.stream().filter(u -> "IMAGE".equals(u.stepType())).count();
        int videos = (int) units.stream().filter(u -> "VIDEO".equals(u.stepType())).count();
        int speeches = (int) units.stream().filter(u -> "SPEECH".equals(u.stepType())).count();
        if (images > 0) line(userId, Kind.IMAGE, imageModelId, images, lines, blockers, units, Map.of());
        if (videos > 0) line(userId, Kind.VIDEO, videoModelId, videos, lines, blockers, units, Map.of());
        if (speeches > 0) line(userId,Kind.SPEECH,speechModelId,speeches,lines,blockers,units,Map.of());
        long total = lines.stream().mapToLong(QuoteLine::subtotalMicro).sum();
        ReviewQuote quality = reviewRequired && qualityPolicy!=null ? qualityPolicy.quote(userId,planId,videos+reusedVideosToReview,blockers) : null;
        if (quality!=null) total+=quality.maxMicro();
        long available = credits.summary(userId).availableMicro();
        return new Quote(planId, lines, total, available, Math.max(0, total - available), blockers, units, stage,quality);
    }

    public Quote quote(long userId, PlanDetail plan, List<ShotRow> shots, Long imageModelId, Long videoModelId,
            String requestedStage, Map<Long, Long> imageSelections) {
        String stage = stage(requestedStage);
        List<String> blockers = new ArrayList<>();
        if ("VIDEO".equals(plan.plan().outputKind())) blockers.addAll(VideoContinuity.blockers(shots));
        if ("DIRECT_VIDEO".equals(stage)) return directVideoQuote(userId,plan,shots,videoModelId);
        if (!automatic(stage) && (!plan.firstFrameAssets().isEmpty() || shots.stream().anyMatch(shot->"REFERENCE_TO_VIDEO".equals(shot.generationMethod()))))
            throw new BusinessException(ErrorCode.BAD_REQUEST,"首帧与参考图独立输入的方案请使用独立视频生成，不能改走首帧重建流程");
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
        Map<Long,Integer> settingSteps=new java.util.HashMap<>();
        int step = 1;
        for (ShotRow shot : shots) {
            List<AssetListRow> inputs = plan.shotAssets().getOrDefault(shot.id(), List.of()).stream()
                    .map(assetMap::get).filter(a -> a != null).toList();
            List<Long> images = inputs.stream().filter(a -> "IMAGE".equals(a.assetType())).map(AssetListRow::id).toList();
            Long image = images.isEmpty() ? null : images.get(0);
            List<Long> references = references(images, profileImages, assetMap);
            if ("IMAGES".equals(stage)) {
                var setting=plan.studioAssetItems().get(shot.id());
                Long identity=setting==null ? null : setting.identitySourceShotId();
                Integer identityStep=identity==null ? null : settingSteps.get(identity);
                if (identity!=null && identityStep==null) blockers.add("镜头 "+shot.shotNo()+" 的主角色必须位于本批较早步骤");
                if ("IMAGE_EDIT".equals(shot.generationMethod()) && image == null && identity==null) {
                    blockers.add("镜头 " + shot.shotNo() + " 为图像编辑，需要先选择一张图片素材");
                }
                String prompt = setting!=null ? shot.prompt() : "VIDEO".equals(plan.plan().outputKind()) ? VideoPromptCompiler.image(shot,!references.isEmpty(),false)
                        : image == null ? shot.prompt() : ("IMAGE".equals(plan.plan().outputKind())
                        ? "以输入参考图片为视觉依据，按下列要求创作一张完整图片，保持明确指定的主体身份、外观与构图约束："
                        : "以输入图片里的真实商品、人物外观为准，按照以下独立图片设计生成完整宣传图，不生成视频或分镜：") + shot.prompt();
                settingSteps.put(shot.id(),step);
                units.add(new UnitPlan(step++, "IMAGE", shot.id(), shot.shotNo(), image == null && identity==null ? "TEXT_TO_IMAGE" : "IMAGE_EDIT",
                        identity==null ? image : null, false, prompt, shot.durationMs(), identity==null ? without(references, image) : references,
                        null,identityStep,identity==null ? "DIRECT" : "IDENTITY_IMAGE",shot.executionJson()));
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
                appendSpeechUnits(shot,units,blockers);
                step=units.size()+1;
                // 视频统一从审核图片开始，不能隐式补图或使用最新结果替代用户选择。
                units.add(new UnitPlan(step++, "VIDEO", shot.id(), shot.shotNo(), "IMAGE_TO_VIDEO", null, false,
                        VideoPromptCompiler.video(shot,false), shot.durationMs(), references, selected,null,"DIRECT",shot.executionJson()));
            }
        }
        List<QuoteLine> lines = new ArrayList<>();
        int imageUnits = (int) units.stream().filter(u -> "IMAGE".equals(u.stepType())).count();
        int videoUnits = (int) units.stream().filter(u->"VIDEO".equals(u.stepType())).count();
        int speechUnits = (int) units.stream().filter(u->"SPEECH".equals(u.stepType())).count();
        if (imageUnits > 0) {
            line(userId, Kind.IMAGE, imageModelId, imageUnits, lines, blockers, units, assetMap);
        }
        if (videoUnits > 0) {
            line(userId, Kind.VIDEO, videoModelId, videoUnits, lines, blockers, units, assetMap);
        }
        if (speechUnits>0) line(userId,Kind.SPEECH,null,speechUnits,lines,blockers,units,assetMap);
        long total = lines.stream().mapToLong(QuoteLine::subtotalMicro).sum();
        long available = credits.summary(userId).availableMicro();
        return new Quote(plan.plan().id(), lines, total, available, Math.max(0, total - available), blockers, sceneIntent(userId,plan,units), stage);
    }

    /** 影像工坊单镜：首帧与外观参考分别冻结，仅调用视频模型。 */
    private Quote directVideoQuote(long userId, PlanDetail plan, List<ShotRow> shots, Long videoModelId) {
        if (!"VIDEO".equals(plan.plan().outputKind()) || shots.isEmpty() || shots.size()>300
                || shots.size()!=plan.shots().size() || (shots.size()>1&&(studioPlans==null||!studioPlans.isStudio(plan.plan().id()))))
            throw new BusinessException(ErrorCode.BAD_REQUEST,"直接视频生成需要创作空间的完整视频镜头集合");
        var blockers=new ArrayList<String>();List<UnitPlan> units=new ArrayList<>();
        Map<Long,AssetListRow> assetMap=new java.util.HashMap<>();
        for(var shot:shots) {
            var references=plan.shotAssets().getOrDefault(shot.id(),List.of());
            Long firstFrame=plan.firstFrameAssets().get(shot.id());
            if(firstFrame==null && "IMAGE_TO_VIDEO".equals(shot.generationMethod()) && references.size()==1) {
                firstFrame=references.getFirst();references=List.of();
            }
            var ids=new LinkedHashSet<>(references);if(firstFrame!=null)ids.add(firstFrame);
            var owned=assets.byIds(userId,List.copyOf(ids)).stream().collect(Collectors.toMap(AssetListRow::id,item->item));
            assetMap.putAll(owned);
            if(!Set.of("TEXT_TO_VIDEO","IMAGE_TO_VIDEO","REFERENCE_TO_VIDEO").contains(shot.generationMethod()))blockers.add("该方案不支持独立视频生成");
            if("IMAGE_TO_VIDEO".equals(shot.generationMethod()) && firstFrame==null)blockers.add("首帧图已缺失，请重新选择");
            if(ids.stream().anyMatch(id->!owned.containsKey(id)||!"IMAGE".equals(owned.get(id).assetType())))blockers.add("首帧或参考图已失效，请重新选择本人可用图片");
            if(firstFrame!=null&&references.contains(firstFrame))blockers.add("首帧图无需重复加入参考图");
            // DIRECT_VIDEO is the explicit client prompt. Never append workbench
            // direction, acceptance or a hidden image-generation requirement.
            units.add(new UnitPlan(units.size()+1,"VIDEO",shot.id(),shot.shotNo(),firstFrame!=null?"IMAGE_TO_VIDEO":references.isEmpty()?"TEXT_TO_VIDEO":"REFERENCE_TO_VIDEO",firstFrame,
                    false,shot.prompt(),shot.durationMs(),references,null,null,"DIRECT",shot.executionJson()));
        }
        List<QuoteLine> lines=new ArrayList<>();
        line(userId,Kind.VIDEO,videoModelId,units.size(),lines,blockers,units,assetMap);
        long total=lines.stream().mapToLong(QuoteLine::subtotalMicro).sum(), available=credits.summary(userId).availableMicro();
        return new Quote(plan.plan().id(),lines,total,available,Math.max(0,total-available),blockers,units,"DIRECT_VIDEO");
    }

    private Quote automaticQuote(long userId, PlanDetail plan, List<ShotRow> shots, Long imageModelId,
            Long videoModelId, String stage) {
        if (!"VIDEO".equals(plan.plan().outputKind())) {
            throw new BusinessException(ErrorCode.BAD_REQUEST, "静态图片设计不使用视频自动成片");
        }
        List<String> blockers = new ArrayList<>();
        blockers.addAll(VideoContinuity.blockers(shots));
        List<UnitPlan> units = new ArrayList<>();
        Map<Long, List<Long>> groups = profiles.imageGroups(userId);
        LinkedHashSet<Long> ids = new LinkedHashSet<>();
        plan.shotAssets().values().forEach(values -> values.forEach(id -> {
            ids.add(id); ids.addAll(groups.getOrDefault(id, List.of()));
        }));
        ids.addAll(plan.firstFrameAssets().values());
        Map<Long, AssetListRow> assetMap = assets.byIds(userId, List.copyOf(ids)).stream()
                .collect(Collectors.toMap(AssetListRow::id, a -> a));
        Integer previousVideo = null;
        List<Long> previousReferences = List.of();
        VideoExecution previousExecution = null;
        for (ShotRow shot : shots.stream().sorted(java.util.Comparator.comparingInt(ShotRow::shotNo)).toList()) {
            appendSpeechUnits(shot,units,blockers);
            for(Long reference:plan.shotAssets().getOrDefault(shot.id(),List.of()))if(!assetMap.containsKey(reference)||!"IMAGE".equals(assetMap.get(reference).assetType()))
                blockers.add("镜头 "+shot.shotNo()+" 的参考图片已不可用，请重新选择");
            List<Long> images = plan.shotAssets().getOrDefault(shot.id(), List.of()).stream()
                    .filter(id -> assetMap.containsKey(id) && "IMAGE".equals(assetMap.get(id).assetType())).toList();
            List<Long> refs = references(images, groups, assetMap);
            VideoExecution execution = VideoExecution.read(shot.executionJson());
            Long suppliedFrame=plan.firstFrameAssets().get(shot.id());
            if(suppliedFrame!=null) {
                AssetListRow frame=assetMap.get(suppliedFrame);
                if(frame==null||!"IMAGE".equals(frame.assetType()))blockers.add("镜头 "+shot.shotNo()+" 的首帧图片已不可用");
                int number=units.size()+1;
                units.add(new UnitPlan(number,"VIDEO",shot.id(),shot.shotNo(),"IMAGE_TO_VIDEO",suppliedFrame,false,
                        VideoPromptCompiler.video(shot,false),shot.durationMs(),without(refs,suppliedFrame),null,null,"DIRECT",shot.executionJson()));
                previousVideo=number;previousReferences=refs;previousExecution=execution;continue;
            }
            boolean declaredContinuation = previousExecution!=null && execution!=null && execution.continuity()!=null
                    && "CONTINUE".equals(execution.transition()) && !"CUT".equals(execution.continuity().type())
                    && java.util.Objects.equals(previousExecution.endScene(),execution.startScene());
            boolean declaredCut = execution!=null && execution.continuity()!=null && "CUT".equals(execution.continuity().type());
            boolean sceneChanged = previousExecution!=null && execution!=null && !declaredContinuation
                    && (!java.util.Objects.equals(previousExecution.endScene(),execution.startScene())
                        || !java.util.Objects.equals(previousExecution.camera(),execution.camera())
                        || !java.util.Objects.equals(previousExecution.cameraPosition(),execution.cameraPosition())
                        || !java.util.Objects.equals(previousExecution.shotSize(),execution.shotSize()));
            boolean rebuild = "AUTO".equals(stage) || previousVideo==null || !previousReferences.containsAll(refs) || sceneChanged || declaredCut
                    || execution!=null && !"CONTINUE".equals(execution.transition())
                    || "SMART".equals(stage) && execution==null;
            Integer source;
            String mode;
            if (rebuild) {
                boolean fromPrevious = previousVideo!=null && !"AUTO".equals(stage);
                Long image = fromPrevious || images.isEmpty() ? null : images.getFirst();
                source = units.size() + 1;
                units.add(new UnitPlan(source, "IMAGE", shot.id(), shot.shotNo(), image == null && !fromPrevious ? "TEXT_TO_IMAGE" : "IMAGE_EDIT",
                        image, false, VideoPromptCompiler.image(shot,!refs.isEmpty(),fromPrevious), shot.durationMs(),
                        without(refs, image), null,fromPrevious ? previousVideo : null,
                        fromPrevious ? "PREVIOUS_VIDEO_LAST_FRAME" : "DIRECT",shot.executionJson()));
                mode = "GENERATED_IMAGE";
            } else {
                source = previousVideo;
                mode = "PREVIOUS_VIDEO_LAST_FRAME";
            }
            int number = units.size() + 1;
            units.add(new UnitPlan(number, "VIDEO", shot.id(), shot.shotNo(), "IMAGE_TO_VIDEO", null, false,
                    VideoPromptCompiler.video(shot,!rebuild), shot.durationMs(), "AUTO".equals(stage) ? refs : List.of(), null, source, mode,shot.executionJson()));
            previousVideo = number;
            previousReferences = refs; previousExecution=execution;
        }
        if (units.isEmpty()) blockers.add("请先生成包含镜头的创作方案");
        List<QuoteLine> lines = new ArrayList<>();
        int imageCount = (int) units.stream().filter(u -> "IMAGE".equals(u.stepType())).count();
        int videoCount = (int) units.stream().filter(u -> "VIDEO".equals(u.stepType())).count();
        int speechCount = (int) units.stream().filter(u -> "SPEECH".equals(u.stepType())).count();
        if (imageCount > 0) line(userId, Kind.IMAGE, imageModelId, imageCount, lines, blockers, units, assetMap);
        if (videoCount > 0) line(userId, Kind.VIDEO, videoModelId, videoCount, lines, blockers, units, assetMap);
        if (speechCount > 0) line(userId, Kind.SPEECH, null, speechCount, lines, blockers, units, assetMap);
        long total = lines.stream().mapToLong(QuoteLine::subtotalMicro).sum();
        ReviewQuote quality = qualityPolicy==null ? null : qualityPolicy.quote(userId,plan.plan().id(),videoCount,blockers);
        if (quality!=null) total+=quality.maxMicro();
        long available = credits.summary(userId).availableMicro();
        return new Quote(plan.plan().id(), lines, total, available, Math.max(0, total - available), blockers, sceneIntent(userId,plan,units), stage,quality);
    }

    private List<UnitPlan> sceneIntent(long userId,PlanDetail plan,List<UnitPlan> units) {
        if(elementCanvas==null || !"VIDEO".equals(plan.plan().outputKind()))return units;
        var view=elementCanvas.view(userId,plan.plan().projectId());
        if(view==null || !"REFERENCE".equals(view.source()))return units;
        var selected=new LinkedHashSet<Long>();
        for(var element:view.elements())if("SCENE".equals(element.element().type())&&"REPLACE".equals(element.action())
                &&!element.stale()&&element.replacement()!=null)selected.addAll(element.replacement().assetIds());
        if(selected.isEmpty())return units;
        return units.stream().map(unit->{
            if(!Set.of("IMAGE","VIDEO").contains(unit.stepType()))return unit;
            var bound=plan.shotAssets().getOrDefault(unit.shotId(),List.of()).stream().filter(selected::contains).toList();
            if(bound.isEmpty())return unit;
            String prompt=VideoPromptCompiler.sceneReplacement(unit.prompt(),VideoExecution.read(unit.executionJson()),bound);
            return new UnitPlan(unit.stepNo(),unit.stepType(),unit.shotId(),unit.shotNo(),unit.method(),unit.inputAssetId(),unit.fromPreviousImage(),
                    prompt,unit.durationMs(),unit.referenceAssetIds(),unit.inputCandidateId(),unit.dependencyStepNo(),unit.inputMode(),unit.executionJson());
        }).toList();
    }

    private static void appendSpeechUnits(ShotRow shot,List<UnitPlan> units,List<String> blockers) {
        var execution=VideoExecution.read(shot.executionJson());
        if (execution==null) return;
        for (var speech:execution.speech()) if ("SYNTHESIZED".equals(speech.source())) {
            if ("DIALOGUE".equals(speech.kind())) blockers.add("镜头 "+shot.shotNo()+" 的画内人物对白不能只做无声口型再叠配音：当前流程未接入音频驱动口型。请选择视频原声对白，或改为旁白／画外人物对白");
            units.add(new UnitPlan(units.size()+1,"SPEECH",shot.id(),shot.shotNo(),"SPEECH",null,false,
                    speech.text(),speech.endMs()-speech.startMs(),List.of(),null,null,"DIRECT",
                    tools.jackson.databind.json.JsonMapper.builder().build().writeValueAsString(speech)));
        }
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
            blockers.add((kind == Kind.IMAGE ? "图片模型：" : kind==Kind.SPEECH ? "配音模型：" : "视频模型：") + ex.getMessage());
            return;
        }
        List<String> inputs = resolved.model().inputs();
        if (kind==Kind.SPEECH && speechAvailability!=null) {
            String unavailable=speechAvailability.problem(resolved.model());
            if (unavailable!=null) blockers.add(unavailable);
        }
        if (kind == Kind.IMAGE) {
            int limit = MediaReferencePolicy.imageInputs(resolved.model().protocol());
            units.stream().filter(unit -> "IMAGE".equals(unit.stepType()))
                    .filter(unit -> (unit.inputAssetId() == null && unit.inputCandidateId() == null && unit.dependencyStepNo()==null ? 0 : 1)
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
                // 旧审核首帧与自动分镜已在图片阶段合入资料图；仅保留独立视频中用户明确选的辅助参考。
                units.replaceAll(u -> "VIDEO".equals(u.stepType()) && (u.inputCandidateId()!=null || !"DIRECT".equals(u.inputMode())) ? new UnitPlan(u.stepNo(), u.stepType(), u.shotId(),
                        u.shotNo(), u.method(), u.inputAssetId(), u.fromPreviousImage(), u.prompt(), u.durationMs(),
                        List.of(), u.inputCandidateId(), u.dependencyStepNo(), u.inputMode(),u.executionJson()) : u);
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
            var videoInputs=MediaReferencePolicy.videoInputs(resolved.model());
            if (units.stream().anyMatch(unit->"VIDEO".equals(unit.stepType()) && !unit.referenceAssetIds().isEmpty())
                    && videoInputs!=null && !videoInputs.referenceImagesReady()) blockers.add(videoInputs.unavailableReason());
            if (videoInputs!=null && !videoInputs.referenceImagesWithFirstFrame()
                    && units.stream().anyMatch(unit->"VIDEO".equals(unit.stepType()) && unit.inputAssetId()!=null && !unit.referenceAssetIds().isEmpty()))
                blockers.add("当前视频型号未接入首帧与辅助参考图同时提交，请分别使用");
            boolean needsImage = units.stream().anyMatch(u -> "VIDEO".equals(u.stepType())
                    && ("IMAGE_TO_VIDEO".equals(u.method()) || !u.referenceAssetIds().isEmpty() || u.inputCandidateId() != null || u.fromPreviousImage() || !"DIRECT".equals(u.inputMode())
                    || (u.inputAssetId() != null && assetMap.get(u.inputAssetId()) != null
                    && "IMAGE".equals(assetMap.get(u.inputAssetId()).assetType()))));
            boolean needsVideo = units.stream().anyMatch(u -> "VIDEO_TO_VIDEO".equals(u.method()));
            if (videoInputs!=null && !videoInputs.firstFrame() && units.stream().anyMatch(u->"VIDEO".equals(u.stepType())
                    && ("IMAGE_TO_VIDEO".equals(u.method()) || u.inputCandidateId()!=null || u.inputAssetId()!=null || !"DIRECT".equals(u.inputMode()))))
                blockers.add("当前视频适配器不支持首帧图输入");
            if (needsImage && !inputs.contains("image")) {
                blockers.add("所选视频模型不支持图生视频，请更换支持图片输入的视频模型");
            }
            if (!inputs.contains("text") && units.stream().anyMatch(u->"VIDEO".equals(u.stepType()) && "TEXT_TO_VIDEO".equals(u.method())
                    && u.inputAssetId()==null && u.inputCandidateId()==null && u.referenceAssetIds().isEmpty() && "DIRECT".equals(u.inputMode())))
                blockers.add("所选视频模型不支持纯文字创作，请选择图片输入或更换模型");
            if (needsVideo && !inputs.contains("video")) {
                blockers.add("所选视频模型不支持视频生视频");
            }
        }
        if (kind == Kind.IMAGE && units.stream().anyMatch(u -> "IMAGE_EDIT".equals(u.method())) && !inputs.contains("image")) {
            blockers.add("所选图片模型不支持图片编辑，请更换支持图片输入的模型");
        }
        if (kind==Kind.SPEECH && (!"openai-speech".equals(resolved.model().protocol()) || resolved.model().isDev()))
            blockers.add("所选配音模型尚未接入真实语音合成协议");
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
