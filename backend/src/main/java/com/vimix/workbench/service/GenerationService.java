package com.vimix.workbench.service;

import com.vimix.common.web.BusinessException;
import com.vimix.common.web.ErrorCode;
import com.vimix.common.web.GeneratedId;
import com.vimix.credit.model.CreditModels.AuthorizationRow;
import com.vimix.credit.service.BillingService;
import com.vimix.credit.service.BillingService.AuthorizationRequest;
import com.vimix.workbench.mapper.ProjectMapper;
import com.vimix.workbench.mapper.TaskMapper;
import com.vimix.workbench.model.WorkbenchRows.PlanRow;
import com.vimix.workbench.model.WorkbenchRows.ShotRow;
import com.vimix.workbench.model.WorkbenchRows.TaskRow;
import com.vimix.workbench.service.GenerationPlanner.Quote;
import com.vimix.workbench.service.GenerationPlanner.QuoteLine;
import com.vimix.workbench.service.GenerationPlanner.UnitPlan;
import com.vimix.workbench.service.PlanService.PlanDetail;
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

    public record ConfirmRequest(String idempotencyKey, Long imageModelId, Long videoModelId, Long expectedTotalMicro) {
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

    public GenerationService(PlanService plans, GenerationPlanner planner, BillingService billing, TaskMapper tasks,
            ProjectMapper projectMapper, GenerationRunner runner, TransactionTemplate transactions, JsonMapper json,
            Clock clock, TaskCreationService taskCreation) {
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
    }

    public Quote quote(long userId, long planId, Long imageModelId, Long videoModelId) {
        PlanDetail detail = plans.detail(userId, planId);
        return planner.quote(userId, detail, detail.shots(), imageModelId, videoModelId);
    }

    public Quote quoteShot(long userId, long shotId, Long imageModelId, Long videoModelId) {
        ShotRow shot = plans.shot(shotId);
        PlanDetail detail = plans.detail(userId, shot.planVersionId());
        return planner.quote(userId, detail, List.of(shot), imageModelId, videoModelId);
    }

    public TaskRow confirm(long userId, long planId, ConfirmRequest req) {
        TaskRow existing = submission(userId, planId, req.idempotencyKey());
        if (existing != null) return existing;
        PlanDetail detail = plans.detail(userId, planId);
        if ("CONFIRMED".equals(detail.plan().status())) {
            throw new BusinessException(ErrorCode.TASK_ALREADY_SUBMITTED);
        }
        Quote quote = planner.quote(userId, detail, detail.shots(), req.imageModelId(), req.videoModelId());
        return submit(userId, detail.plan(), quote, req, "GENERATE", true);
    }

    /** 结果回传重试时复用已提交的同一自动出片任务，查询先于方案终态校验。 */
    public TaskRow submission(long userId, long planId, String idempotencyKey) {
        if (idempotencyKey == null || idempotencyKey.isBlank()) return null;
        return tasks.findByKey(userId, "generate:" + planId + ":" + idempotencyKey).orElse(null);
    }

    public TaskRow redoShot(long userId, long shotId, ConfirmRequest req) {
        ShotRow shot = plans.shot(shotId);
        PlanDetail detail = plans.detail(userId, shot.planVersionId());
        if (!"CONFIRMED".equals(detail.plan().status())) {
            throw new BusinessException(ErrorCode.BAD_REQUEST, "请先确认方案后再单独重做镜头");
        }
        Quote quote = planner.quote(userId, detail, List.of(shot), req.imageModelId(), req.videoModelId());
        return submit(userId, detail.plan(), quote, req, "REDO_SHOT", false);
    }

    private TaskRow submit(long userId, PlanRow plan, Quote quote, ConfirmRequest req, String taskType, boolean confirmPlan) {
        if (req.idempotencyKey() == null || req.idempotencyKey().isBlank()) {
            throw new BusinessException(ErrorCode.BAD_REQUEST, "缺少提交幂等标识");
        }
        String taskKey = taskType.toLowerCase() + ":" + plan.id() + ":" + req.idempotencyKey();
        var existing = tasks.findByKey(userId, taskKey);
        if (existing.isPresent()) {
            return existing.get();
        }
        if (!quote.blockers().isEmpty()) {
            throw new BusinessException(ErrorCode.CAPABILITY_UNSUPPORTED, String.join("；", quote.blockers()), quote);
        }
        if (req.expectedTotalMicro() == null || req.expectedTotalMicro() != quote.totalMicro()) {
            throw new BusinessException(ErrorCode.AUTHORIZATION_CHANGED, "价格或生成数量已变化，请重新确认", quote);
        }
        List<AuthorizationRow> auths = new ArrayList<>();
        try {
            for (QuoteLine line : quote.lines()) {
                auths.add(billing.authorize(new AuthorizationRequest(userId, taskKey + ":" + line.kind(), "GENERATION",
                        plan.projectId(), null, plan.id(), line.modelId(), line.priceVersionId(), line.subtotalMicro(),
                        line.units(), line.unitPriceMicro(), line.isDev())));
            }
        } catch (BusinessException ex) {
            auths.forEach(a -> billing.releaseUnused(a.id()));
            if (ex.code() == ErrorCode.CREDIT_INSUFFICIENT) {
                throw new BusinessException(ErrorCode.CREDIT_INSUFFICIENT, "积分不足",
                        new BillingService.Shortfall(quote.availableMicro(), quote.totalMicro(), quote.shortfallMicro()));
            }
            throw ex;
        }
        boolean isDev = quote.lines().stream().allMatch(QuoteLine::isDev);
        Instant now = clock.instant();
        TaskRow task;
        try {
            task = transactions.execute(status -> {
                if (confirmPlan) {
                    plans.confirm(userId, plan.id());
                }
                GeneratedId taskId = new GeneratedId();
                taskCreation.create(taskId, new TaskRow(0, userId, plan.projectId(), null, taskType, "QUEUED", taskKey, plan.id(),
                        null, null, null, null, 0, quote.units().size(), null, null, null, null, isDev, now, now), now);
                for (int i = 0; i < quote.lines().size(); i++) {
                    tasks.insertTaskAuthorization(taskId.value(), quote.lines().get(i).kind(), auths.get(i).id());
                }
                for (UnitPlan unit : quote.units()) {
                    tasks.insertStep(new GeneratedId(), taskId.value(), unit.stepNo(), unit.stepType(), unit.shotId(),
                            unit.stepType().equals("IMAGE") ? lineModel(quote, "IMAGE") : lineModel(quote, "VIDEO"));
                }
                GeneratedId message = new GeneratedId();
                projectMapper.insertMessage(message, plan.projectId(), "AGENT", "TASK",
                        "REDO_SHOT".equals(taskType) ? "已开始重做镜头，进度会在这里更新。" : "任务已开始，进度会在这里更新，你可以继续发消息。",
                        json.writeValueAsString(new TaskCard(taskId.value())), null, "DONE", now);
                tasks.link(taskId.value(), message.value(), null, null, null, now);
                projectMapper.updateStatus(plan.projectId(), "GENERATING", now);
                return tasks.find(taskId.value()).orElseThrow();
            });
        } catch (RuntimeException ex) {
            auths.forEach(a -> billing.releaseUnused(a.id()));
            throw ex;
        }
        runner.start(task.id());
        return task;
    }

    private static String lineModel(Quote quote, String kind) {
        return quote.lines().stream().filter(l -> l.kind().equals(kind)).map(l -> "model:" + l.modelId()).findFirst()
                .orElse(null);
    }
}
