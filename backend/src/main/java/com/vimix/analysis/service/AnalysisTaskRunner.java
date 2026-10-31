package com.vimix.analysis.service;

import com.vimix.agent.service.AgentUnitService;
import com.vimix.agent.service.AgentUnitService.StartRequest;
import com.vimix.analysis.model.AnalysisPreparationError;
import com.vimix.common.web.BusinessException;
import com.vimix.common.web.ErrorCode;
import com.vimix.credit.service.BillingService;
import com.vimix.creator.mapper.ReferenceMapper;
import com.vimix.creator.service.ReferenceService;
import com.vimix.workbench.mapper.TaskMapper;
import com.vimix.workbench.model.WorkbenchRows.StepRow;
import com.vimix.workbench.model.WorkbenchRows.TaskRow;
import java.time.Clock;
import java.time.Instant;
import java.util.List;
import java.util.concurrent.Executor;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.event.EventListener;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

/** 提交事务提交以后执行耗时准备；重启只结束未启动单元，不自动重发收费请求。 */
@Service
public class AnalysisTaskRunner {
    private static final Logger log = LoggerFactory.getLogger(AnalysisTaskRunner.class);
    private final ReferenceService references;
    private final ReferenceMapper referenceMapper;
    private final AnalysisService analyses;
    private final BillingService billing;
    private final AgentUnitService units;
    private final TaskMapper tasks;
    private final Clock clock;
    private final Executor executor;
    private final TransactionTemplate transactions;
    private final Instant startupBefore;

    public AnalysisTaskRunner(ReferenceService references, ReferenceMapper referenceMapper, AnalysisService analyses,
            BillingService billing, AgentUnitService units, TaskMapper tasks, Clock clock,
            @Qualifier("jobExecutor") Executor executor, PlatformTransactionManager manager) {
        this.references = references;
        this.referenceMapper = referenceMapper;
        this.analyses = analyses;
        this.billing = billing;
        this.units = units;
        this.tasks = tasks;
        this.clock = clock;
        this.executor = executor;
        this.transactions = new TransactionTemplate(manager);
        this.startupBefore = clock.instant().truncatedTo(java.time.temporal.ChronoUnit.MILLIS);
    }

    public void dispatch(TaskRow task, StartRequest request) {
        try {
            executor.execute(() -> prepare(task, request));
        } catch (RuntimeException ex) {
            fail(task, ErrorCode.AGENT_UNAVAILABLE.name(), "后台任务队列暂不可用，请稍后重新提交");
        }
    }

    private void prepare(TaskRow task, StartRequest request) {
        try {
            if (tasks.claimQueued(task.id(), clock.instant()) != 1) return;
            List<StepRow> steps = tasks.steps(task.id());
            int startIndex = 0;
            if ("ANALYSIS".equals(task.taskType()) && task.referenceVideoId() != null) {
                advance(steps.getFirst(), "RUNNING");
                var reference = references.get(task.userId(), task.referenceVideoId());
                if (reference.mediaObjectId() == null) reference = references.fetchMedia(task.userId(), reference.id());
                if (reference == null || reference.mediaObjectId() == null) {
                    throw new BusinessException(ErrorCode.SOURCE_UNAVAILABLE, "未获取到可用的视频媒体");
                }
                advance(steps.getFirst(), "SUCCEEDED");
                updateRunningProgress(task.id(), 1, steps.size());
                startIndex = 1;
            }
            advance(steps.get(startIndex), "RUNNING");
            units.start(request);
            advance(steps.get(startIndex), "SUCCEEDED");
            advance(steps.getLast(), "RUNNING");
            // 宿主可能在启动 HTTP 返回前已回传终态，不能把完成进度写回准备进度。
            updateRunningProgress(task.id(), startIndex + 1, steps.size());
        } catch (RuntimeException ex) {
            ErrorCode code = ex instanceof BusinessException business ? business.code() : ErrorCode.INTERNAL_ERROR;
            var category = ex instanceof BusinessException business ? AnalysisPreparationError.classify(business) : null;
            fail(task, category == null ? code.name() : category.name(),
                    category == null ? code.defaultMessage() : category.message());
            log.warn("后台分析准备失败 task={} code={} exception={}", task.id(), code, ex.getClass().getSimpleName());
        }
    }

    private void advance(StepRow step, String status) {
        tasks.advancePreparationStep(step.id(), status, clock.instant());
    }

    private void updateRunningProgress(long taskId, int done, int total) {
        transactions.executeWithoutResult(ignored -> {
            var current = tasks.lockTask(taskId).orElse(null);
            if (current != null && "RUNNING".equals(current.status())) {
                tasks.updateProgress(taskId, done, total, clock.instant());
            }
        });
    }

    private void fail(TaskRow task, String code, String message) {
        transactions.executeWithoutResult(ignored -> {
            if (task.authorizationId() != null) billing.lockAuthorization(task.authorizationId());
            TaskRow current = tasks.lockTask(task.id()).orElse(null);
            if (current == null || !List.of("QUEUED", "RUNNING").contains(current.status())) return;
            boolean dispatched = current.sdkUnitId() != null;
            String detail = dispatched ? "模型启动结果暂不确定，正在等待原任务确认，请勿重复提交" : message;
            String failureCode = dispatched ? "UNIT_STALE" : code;
            tasks.updateStatus(task.id(), dispatched ? "UNKNOWN" : "FAILED", failureCode, detail, clock.instant());
            for (StepRow step : tasks.steps(task.id())) {
                if ("RUNNING".equals(step.status())) {
                    tasks.updateStep(step.id(), dispatched ? "UNKNOWN" : "FAILED", null, failureCode, detail, clock.instant());
                } else if ("QUEUED".equals(step.status()) && !dispatched) {
                    tasks.updateStep(step.id(), "CANCELLED", null, null, null, clock.instant());
                }
            }
            if (!dispatched) {
                if (task.authorizationId() != null) billing.releaseUnused(task.authorizationId());
                restoreReference(task);
            }
        });
    }

    private void restoreReference(TaskRow task) {
        if ("ANALYSIS".equals(task.taskType()) && task.referenceVideoId() != null) {
            referenceMapper.updateAnalysisStatus(task.referenceVideoId(),
                    analyses.latest(task.userId(), task.referenceVideoId()) == null ? "FAILED" : "DONE");
        }
    }

    @EventListener(ApplicationReadyEvent.class)
    public void recoverInterruptedPreparation() {
        for (TaskRow task : tasks.interruptedAnalyses(startupBefore)) {
            fail(task, "PREPARATION_INTERRUPTED", "服务重启中断了准备过程，文字模型未启动，已释放文字预算，请重新提交");
        }
    }
}
