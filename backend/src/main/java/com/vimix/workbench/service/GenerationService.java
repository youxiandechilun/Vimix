package com.vimix.workbench.service;

import com.vimix.common.web.BusinessException;
import com.vimix.common.web.ErrorCode;
import com.vimix.common.web.GeneratedId;
import com.vimix.credit.model.CreditModels.AuthorizationRow;
import com.vimix.credit.service.BillingService;
import com.vimix.credit.service.BillingService.AuthorizationRequest;
import com.vimix.workbench.mapper.ProjectMapper;
import com.vimix.workbench.mapper.TaskMapper;
import com.vimix.workbench.mapper.GenerationInputMapper;
import com.vimix.workbench.mapper.AutomaticVideoMapper;
import com.vimix.workbench.mapper.GenerationReviewMapper;
import com.vimix.workbench.model.WorkbenchRows.PlanRow;
import com.vimix.workbench.model.WorkbenchRows.ShotRow;
import com.vimix.workbench.model.WorkbenchRows.TaskRow;
import com.vimix.workbench.service.GenerationPlanner.Quote;
import com.vimix.workbench.service.GenerationPlanner.QuoteLine;
import com.vimix.workbench.service.GenerationPlanner.UnitPlan;
import com.vimix.workbench.service.PlanService.PlanDetail;
import com.vimix.workbench.service.GenerationReviewService.ImageSelection;
import java.time.Clock;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;
import tools.jackson.databind.json.JsonMapper;

/**
 * 用户确认方案后提交生成：先展示实际模型、单价与数量；报价变化须重新确认；按模型分别原子预占。
 * 已确认版本不可重复启动；单镜重做为新授权的新单位，不重发其他成功镜头。
 */
@Service
public class GenerationService {

    public record ConfirmRequest(String idempotencyKey, Long imageModelId, Long videoModelId, Long expectedTotalMicro,
            String stage, List<ImageSelection> imageSelections, GenerationPlanner.ReviewQuote expectedReview,Long speechModelId) {
        public ConfirmRequest(String idempotencyKey,Long imageModelId,Long videoModelId,Long expectedTotalMicro,
                String stage,List<ImageSelection> imageSelections) {
            this(idempotencyKey,imageModelId,videoModelId,expectedTotalMicro,stage,imageSelections,null,null);
        }
    }

    public record TaskCard(long taskId) {
    }

    private final PlanService plans;
    private final GenerationPlanner planner;
    private final BillingService billing;
    private final TaskMapper tasks;
    private final TaskCreationService taskCreation;
    private final ProjectMapper projectMapper;
    private final GenerationRunner runner;
    private final TransactionTemplate transactions;
    private final JsonMapper json;
    private final Clock clock;
    private final GenerationReviewService review;
    private final GenerationReviewMapper reviewMapper;
    private final GenerationInputMapper inputMapper;
    private final GenerationInputService inputs;
    private final AutomaticVideoMapper automatic;
    @org.springframework.beans.factory.annotation.Autowired(required=false)
    private com.vimix.workbench.mapper.GenerationQualityMapper quality;
    @org.springframework.beans.factory.annotation.Autowired(required=false)
    private SourceAudioStrategy sourceAudio;
    @org.springframework.beans.factory.annotation.Autowired(required=false)
    @org.springframework.context.annotation.Lazy
    private AutomaticRepairService automaticRepairs;
    @org.springframework.beans.factory.annotation.Autowired
    private StudioVideoBindingService studioVideoBindings;
    @org.springframework.beans.factory.annotation.Autowired
    private CreationStudioService studioAssetPlans;

    public GenerationService(PlanService plans, GenerationPlanner planner, BillingService billing, TaskMapper tasks,
            ProjectMapper projectMapper, GenerationRunner runner, TransactionTemplate transactions, JsonMapper json,
            Clock clock, TaskCreationService taskCreation, GenerationReviewService review,
            GenerationReviewMapper reviewMapper, GenerationInputMapper inputMapper, GenerationInputService inputs) {
        this(plans, planner, billing, tasks, projectMapper, runner, transactions, json, clock, taskCreation, review,
                reviewMapper, inputMapper, inputs, null);
    }

    @org.springframework.beans.factory.annotation.Autowired
    public GenerationService(PlanService plans, GenerationPlanner planner, BillingService billing, TaskMapper tasks,
            ProjectMapper projectMapper, GenerationRunner runner, TransactionTemplate transactions, JsonMapper json,
            Clock clock, TaskCreationService taskCreation, GenerationReviewService review,
            GenerationReviewMapper reviewMapper, GenerationInputMapper inputMapper, GenerationInputService inputs,
            AutomaticVideoMapper automatic) {
        this.plans = plans;
        this.planner = planner;
        this.billing = billing;
        this.tasks = tasks;
        this.taskCreation = taskCreation;
        this.projectMapper = projectMapper;
        this.runner = runner;
        this.transactions = transactions;
        this.json = json;
        this.clock = clock;
        this.review = review; this.reviewMapper = reviewMapper; this.inputMapper = inputMapper; this.inputs = inputs;
        this.automatic = automatic;
    }

    public Quote quote(long userId, long planId, Long imageModelId, Long videoModelId) {
        return quote(userId, planId, imageModelId, videoModelId, null);
    }

    public Quote quote(long userId, long planId, Long imageModelId, Long videoModelId, String requestedStage) {
        PlanDetail detail = plans.detail(userId, planId);
        String stage = GenerationPlanner.stage(requestedStage);
        return planner.quote(userId, detail, detail.shots(), imageModelId, videoModelId, stage,
                "VIDEOS".equals(stage) ? review.selected(planId) : java.util.Map.of());
    }

    public Quote quoteShot(long userId, long shotId, Long imageModelId, Long videoModelId) {
        return quoteShot(userId, shotId, imageModelId, videoModelId, null);
    }

    public Quote quoteShot(long userId, long shotId, Long imageModelId, Long videoModelId, String requestedStage) {
        ShotRow shot = plans.shot(shotId);
        PlanDetail detail = plans.detail(userId, shot.planVersionId());
        String stage = GenerationPlanner.stage(requestedStage);
        return planner.quote(userId, detail, List.of(shot), imageModelId, videoModelId, stage,
                "VIDEOS".equals(stage) ? review.selected(detail.plan().id()) : java.util.Map.of());
    }

    public TaskRow confirm(long userId, long planId, ConfirmRequest req) {
        String stage = GenerationPlanner.stage(req.stage());
        TaskRow existing = submission(userId, planId, req.idempotencyKey(), stage);
        if (existing != null) return existing;
        PlanDetail detail = plans.detail(userId, planId);
        if (("IMAGES".equals(stage) || "DIRECT_VIDEO".equals(stage) || GenerationPlanner.automatic(stage)) && "CONFIRMED".equals(detail.plan().status())) {
            throw new BusinessException(ErrorCode.TASK_ALREADY_SUBMITTED);
        }
        Quote quote = planner.quote(userId, detail, detail.shots(), req.imageModelId(), req.videoModelId(), stage,
                "VIDEOS".equals(stage) ? review.explicitSelections(detail.shots(), req.imageSelections()) : java.util.Map.of());
        return submit(userId, detail.plan(), quote, req, "GENERATE", "IMAGES".equals(stage) || "DIRECT_VIDEO".equals(stage) || GenerationPlanner.automatic(stage));
    }

    /** 结果回传重试时复用已提交的同一自动出片任务，查询先于方案终态校验。 */
    public TaskRow submission(long userId, long planId, String idempotencyKey) {
        return submission(userId, planId, idempotencyKey, "IMAGES");
    }

    public TaskRow submission(long userId, long planId, String idempotencyKey, String stage) {
        if (idempotencyKey == null || idempotencyKey.isBlank()) return null;
        return tasks.findByKey(userId, taskKey("GENERATE", planId, stage, idempotencyKey)).orElse(null);
    }

    public TaskRow redoShot(long userId, long shotId, ConfirmRequest req) {
        if (GenerationPlanner.automatic(GenerationPlanner.stage(req.stage())) || "DIRECT_VIDEO".equals(GenerationPlanner.stage(req.stage()))) {
            throw new BusinessException(ErrorCode.BAD_REQUEST, "单镜重做请选择图片或视频阶段，自动成片从完整新方案开始");
        }
        ShotRow shot = plans.shot(shotId);
        PlanDetail detail = plans.detail(userId, shot.planVersionId());
        String stage = GenerationPlanner.stage(req.stage());
        if (req.idempotencyKey() != null && !req.idempotencyKey().isBlank()) {
            TaskRow existing = tasks.findByKey(userId, taskKey("REDO_SHOT", detail.plan().id(), stage, req.idempotencyKey())).orElse(null);
            if (existing != null) return existing;
        }
        if (!"CONFIRMED".equals(detail.plan().status())) {
            throw new BusinessException(ErrorCode.BAD_REQUEST, "请先确认方案后再单独重做镜头");
        }
        Quote quote = planner.quote(userId, detail, List.of(shot), req.imageModelId(), req.videoModelId(), stage,
                "VIDEOS".equals(stage) ? review.explicitSelections(List.of(shot), req.imageSelections()) : java.util.Map.of());
        return submit(userId, detail.plan(), quote, req, "REDO_SHOT", false);
    }

    TaskRow submitImageEdit(long userId, PlanRow plan, Quote quote, ConfirmRequest req) {
        return submit(userId, plan, quote, req, "REDO_SHOT", false);
    }

    TaskRow imageEditSubmission(long userId, long planId, String key) {
        return tasks.findByKey(userId, taskKey("REDO_SHOT", planId, "IMAGES", key)).orElse(null);
    }

    private TaskRow submit(long userId, PlanRow plan, Quote quote, ConfirmRequest req, String taskType, boolean confirmPlan) {
        if (req.idempotencyKey() == null || req.idempotencyKey().isBlank()) {
            throw new BusinessException(ErrorCode.BAD_REQUEST, "缺少提交幂等标识");
        }
        if (req.idempotencyKey().length() > 80) throw new BusinessException(ErrorCode.BAD_REQUEST, "提交标识过长");
        String taskKey = taskKey(taskType, plan.id(), quote.stage(), req.idempotencyKey());
        if (taskKey.length() > 94) throw new BusinessException(ErrorCode.BAD_REQUEST, "提交标识过长");
        var existing = tasks.findByKey(userId, taskKey);
        if (existing.isPresent()) {
            return existing.get();
        }
        if ("GENERATE".equals(taskType)) guardActiveGeneration(userId,plan.projectId());
        if (!quote.blockers().isEmpty()) {
            throw new BusinessException(ErrorCode.CAPABILITY_UNSUPPORTED, String.join("；", quote.blockers()), quote);
        }
        if (req.expectedTotalMicro() == null || req.expectedTotalMicro() != quote.totalMicro()) {
            throw new BusinessException(ErrorCode.AUTHORIZATION_CHANGED, "价格或生成数量已变化，请重新确认", quote);
        }
        if (!java.util.Objects.equals(req.expectedReview(),quote.review()))
            throw new BusinessException(ErrorCode.AUTHORIZATION_CHANGED,"内容验收模型或授权上限已变化，请重新确认",quote);
        if (quote.lines().stream().filter(l->"SPEECH".equals(l.kind())).anyMatch(l->!Long.valueOf(l.modelId()).equals(req.speechModelId())))
            throw new BusinessException(ErrorCode.AUTHORIZATION_CHANGED,"口播配音模型已变化，请重新确认",quote);
        try {
            validateStudioAdmission(userId,plan,quote,false);
        } catch (BusinessException rejected) {
            var acknowledged=tasks.findByKey(userId,taskKey);
            if(acknowledged.isPresent())return acknowledged.get();
            throw rejected;
        }
        if(automaticRepairs!=null)automaticRepairs.guardRework(userId,plan,quote);
        List<AuthorizationRow> auths = new ArrayList<>();
        java.util.Map<Integer,AuthorizationRow> reviewAuths=new java.util.LinkedHashMap<>();
        try {
            for (QuoteLine line : quote.lines()) {
                auths.add(billing.authorize(new AuthorizationRequest(userId, taskKey + ":" + line.kind(), "SPEECH".equals(line.kind()) ? "SPEECH" : "GENERATION",
                        plan.projectId(), null, plan.id(), line.modelId(), line.priceVersionId(), line.subtotalMicro(),
                        line.units(), line.unitPriceMicro(), line.isDev())));
            }
            if (quote.review()!=null) {
                if (quality==null) throw new IllegalStateException("内容验收配置不可用");
                var q=quote.review();
                for (var unit:quote.units()) if ("VIDEO".equals(unit.stepType()))
                    reviewAuths.put(unit.stepNo(),billing.authorize(new AuthorizationRequest(userId,taskKey+":review:"+unit.stepNo(),
                            "VIDEO_REVIEW",plan.projectId(),null,plan.id(),q.modelId(),q.priceVersionId(),q.unitBudgetMicro(),0,0,q.isDev())));
            }
        } catch (BusinessException ex) {
            auths.forEach(a -> billing.releaseUnused(a.id()));
            reviewAuths.values().forEach(a -> billing.releaseUnused(a.id()));
            if (ex.code() == ErrorCode.CREDIT_INSUFFICIENT) {
                throw new BusinessException(ErrorCode.CREDIT_INSUFFICIENT, "积分不足",
                        new BillingService.Shortfall(quote.availableMicro(), quote.totalMicro(), quote.shortfallMicro()));
            }
            throw ex;
        } catch (RuntimeException ex) {
            auths.forEach(a -> billing.releaseUnused(a.id()));
            reviewAuths.values().forEach(a -> billing.releaseUnused(a.id()));
            throw ex;
        }
        boolean isDev = quote.lines().stream().allMatch(QuoteLine::isDev);
        Instant now = clock.instant();
        TaskRow task;
        try {
            task = transactions.execute(status -> {
                projectMapper.lock(plan.projectId()).filter(p -> p.userId() == userId).orElseThrow(BusinessException::notFound);
                reviewMapper.lockPlan(plan.id()).orElseThrow(BusinessException::notFound);
                TaskRow duplicate = tasks.findByKey(userId, taskKey).orElse(null);
                if (duplicate != null) return duplicate;
                if ("GENERATE".equals(taskType)) guardActiveGeneration(userId,plan.projectId());
                validateStudioAdmission(userId,plan,quote,true);
                boolean auto = GenerationPlanner.automatic(quote.stage());
                if ("GENERATE".equals(taskType) && (inputMapper.stageSubmitted(plan.id(), "DIRECT_VIDEO".equals(quote.stage()) ? "VIDEOS" : quote.stage())
                        || automatic != null && automatic.forPlan(plan.id()).isPresent()
                        || auto && (inputMapper.stageSubmitted(plan.id(), "IMAGES") || inputMapper.stageSubmitted(plan.id(), "VIDEOS")))) {
                    throw new BusinessException(ErrorCode.TASK_ALREADY_SUBMITTED, "该阶段已提交，请对需要修改的镜头单独重做");
                }
                if (confirmPlan) {
                    plans.confirm(userId, plan.id());
                }
                GeneratedId taskId = new GeneratedId();
                taskCreation.create(taskId, new TaskRow(0, userId, plan.projectId(), null, taskType, "QUEUED", taskKey, plan.id(),
                        null, null, null, null, 0, quote.units().size(), null, null, null, null, isDev, now, now), now);
                for (int i = 0; i < quote.lines().size(); i++) {
                    tasks.insertTaskAuthorization(taskId.value(), quote.lines().get(i).kind(), auths.get(i).id());
                }
                java.util.Map<Integer, Long> stepIds = new java.util.HashMap<>();
                for (UnitPlan unit : quote.units()) {
                    GeneratedId stepId = new GeneratedId();
                    tasks.insertStep(stepId, taskId.value(), unit.stepNo(), unit.stepType(), unit.shotId(),
                            lineModel(quote, unit.stepType()));
                    long modelId = quote.lines().stream().filter(l -> l.kind().equals(unit.stepType()))
                            .findFirst().orElseThrow().modelId();
                    if (unit.inputCandidateId() != null) review.validate(userId, plan.id(), unit.shotId(), unit.inputCandidateId());
                    Long sourceStepId = unit.dependencyStepNo() == null ? null : stepIds.get(unit.dependencyStepNo());
                    if (unit.dependencyStepNo() != null && sourceStepId == null) throw new IllegalStateException("自动生成的输入依赖顺序无效");
                    String inputStage = "SPEECH".equals(unit.stepType()) ? "SPEECH" : auto ? ("IMAGE".equals(unit.stepType()) ? "IMAGES" : "VIDEOS") : "DIRECT_VIDEO".equals(quote.stage()) ? "VIDEOS" : quote.stage();
                    if ("VIDEO".equals(plan.outputKind()) || "IMAGE".equals(plan.outputKind())) {
                        inputs.freeze(userId, stepId.value(), inputStage, modelId, unit, sourceStepId, plan.aspectRatio());
                    } else inputs.freeze(userId, stepId.value(), inputStage, modelId, unit, sourceStepId);
                    stepIds.put(unit.stepNo(), stepId.value());
                    if (reviewAuths.containsKey(unit.stepNo())) quality.insert(new com.vimix.workbench.mapper.GenerationQualityMapper.Row(
                            stepId.value(),taskId.value(),userId,reviewAuths.get(unit.stepNo()).id(),quote.review().modelId(),
                            json.writeValueAsString(quote.review()),null,"PENDING",null,now,now));
                }
                if (auto) {
                    if (automatic == null) throw new IllegalStateException("自动成片配置不可用");
                    if (sourceAudio != null) sourceAudio.freeze(userId,plan.projectId(),taskId.value(),plan.id(),plans.detail(userId,plan.id()).shots());
                    automatic.insert(taskId.value(), userId, plan.projectId(), plan.id(), quote.stage(), now);
                }
                GeneratedId message = new GeneratedId();
                projectMapper.insertMessage(message, plan.projectId(), "AGENT", "TASK",
                        auto ? ("SMART".equals(quote.stage()) ? "已开始按分镜生成：按需重建首帧、续接动作并执行配音；各镜通过内容验收后再继续，完成后应用后期效果并合成。"
                                : "CONTINUOUS".equals(quote.stage()) ? "已开始自动成片：连续动作使用末帧续接，新增素材或换场景时重建首帧，各镜先通过内容验收。"
                                : "已开始自动成片：分镜图片将自动作为视频首帧，完成后自动拼接。")
                                : "DIRECT_VIDEO".equals(quote.stage()) ? "已使用所选图片作为首帧开始生成视频。"
                                : "VIDEOS".equals(quote.stage()) ? "已按确认的图片开始生成视频。"
                                : !"VIDEO".equals(plan.outputKind()) ? "图片设计已提交生成，完成后可查看、修改或保存宣传图。"
                                : "图片生成已开始，完成后请检查并反馈，确认图片后再生成视频。",
                        json.writeValueAsString(new TaskCard(taskId.value())), null, "DONE", now);
                tasks.link(taskId.value(), message.value(), null, null, null, now);
                projectMapper.updateStatus(plan.projectId(), "GENERATING", now);
                var created=tasks.find(taskId.value()).orElseThrow();
                if(automaticRepairs!=null)automaticRepairs.onGenerationCreated(userId,plan,quote,req,created);
                return created;
            });
        } catch (RuntimeException ex) {
            auths.forEach(a -> billing.releaseUnused(a.id()));
            reviewAuths.values().forEach(a -> billing.releaseUnused(a.id()));
            throw ex;
        }
        if ("QUEUED".equals(task.status())) runner.start(task.id());
        return task;
    }

    private static String lineModel(Quote quote, String kind) {
        return quote.lines().stream().filter(l -> l.kind().equals(kind)).map(l -> "model:" + l.modelId()).findFirst()
                .orElse(null);
    }

    private void validateStudioAdmission(long userId,PlanRow plan,Quote quote,boolean locked) {
        if(studioVideoBindings!=null)studioVideoBindings.validateFirstFrameConfirmation(userId,plan.projectId(),plan.id(),quote.units(),locked);
        if(studioAssetPlans!=null&&"IMAGE".equals(plan.outputKind()))
            studioAssetPlans.validateAssetPlanConfirmation(plan.projectId(),plan.id(),quote.units(),locked);
    }

    private void guardActiveGeneration(long userId,long projectId) {
        if (projectMapper.hasActiveMediaGeneration(userId,projectId))
            throw new BusinessException(ErrorCode.VERSION_CONFLICT,"当前项目仍有生成或合成任务，请先查看原任务结果，避免重复提交");
    }

    private static String taskKey(String type, long planId, String stage, String key) {
        return type.toLowerCase() + ":" + planId + ":" + switch (stage) {
            case "VIDEOS" -> "videos:";
            case "AUTO" -> "auto:";
            case "CONTINUOUS" -> "continuous:";
            case "SMART" -> "smart:";
            case "DIRECT_VIDEO" -> "direct-video:";
            default -> "";
        } + key;
    }
}
