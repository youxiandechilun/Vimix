package com.vimix.workbench.service;

import com.vimix.agent.service.AgentHostClient;
import com.vimix.common.web.BusinessException;
import com.vimix.common.web.ErrorCode;
import com.vimix.credit.service.BillingService;
import com.vimix.workbench.mapper.TaskMapper;
import com.vimix.workbench.model.WorkbenchRows.TaskRow;
import java.util.Set;
import org.springframework.stereotype.Service;

/** Reconcile one original text task. New paid work still uses the explicit business submission flow. */
@Service
public class TaskRecoveryService {
    public record Recovery(long taskId, String state, String message, boolean canRecover, boolean canRetry, boolean billingPending, boolean canStopWaiting) {}
    private static final Set<String> TEXT_TASKS = Set.of("CHAT", "STUDIO", "ANALYSIS", "DISTILL");
    private static final Set<String> RETRY_ERRORS = Set.of("UNIT_FAILED", "UNIT_INTERRUPTED", "PLAN_NOT_SAVED", "OUTLINE_NOT_SAVED",
            "STUDIO_MODEL_FAILED", "STUDIO_MODEL_TIMEOUT", "STUDIO_NOT_STARTED", "STUDIO_RESULT_INVALID", "NOT_SAVED", "ANALYSIS_EXECUTION_FAILED",
            "ANALYSIS_INTERRUPTED", "UPSTREAM_RESPONSE_INTERRUPTED", "UPSTREAM_UNAVAILABLE", "UPSTREAM_RATE_LIMITED",
            "UPSTREAM_USAGE_UNCONFIRMED", "STREAM_RESULT_MISMATCH", "AGENT_UNAVAILABLE", "CHAT_PREPARATION_FAILED",
            "PREPARATION_INTERRUPTED", "WAITING_STOPPED", "TEXT_BUDGET_EXHAUSTED");
    private final TaskMapper tasks;
    private final AgentHostClient host;
    private final BillingService billing;

    public TaskRecoveryService(TaskMapper tasks, AgentHostClient host, BillingService billing) {
        this.tasks = tasks; this.host = host; this.billing = billing;
    }

    public Recovery get(long userId, long taskId) { return inspect(owned(userId, taskId)); }

    public Recovery recover(long userId, long taskId) {
        TaskRow task = owned(userId, taskId);
        Recovery current = inspect(task);
        if (!current.canRecover()) return current;
        try { host.recovery(unitId(task), true); }
        catch (BusinessException unavailable) {
            return new Recovery(taskId, "DELIVERY_PENDING", "原结果仍在保留，暂时未能完成核实，可稍后再试", true, false, pending(task), false);
        }
        return inspect(owned(userId, taskId));
    }

    private Recovery inspect(TaskRow task) {
        boolean pending = pending(task);
        if ("SUCCEEDED".equals(task.status())) return view(task, "COMPLETED", "已有结果已保存，可继续查看和使用", false, false, pending);
        if (Set.of("FAILED", "CANCELLED", "PARTIAL").contains(task.status())) {
            boolean retry = "FAILED".equals(task.status()) && task.errorCode() != null && RETRY_ERRORS.contains(task.errorCode());
            return view(task, retry ? "RETRY_ALLOWED" : "FINISHED", retry
                    ? retryMessage(task) + (pending ? "；原请求用量仍待核实" : "")
                    : "原任务已结束，已保存内容和费用记录保留", false, retry, pending);
        }
        String unitId = unitId(task);
        if (unitId != null) {
            try {
                var recovery = host.recovery(unitId, false);
                if ("RUNNING".equals(recovery.state())) return view(task, "RUNNING", "原任务仍在后台执行或自动恢复，可继续等待", false, false, pending);
                if ("DELIVERY_PENDING".equals(recovery.state())) return view(task, "DELIVERY_PENDING", "原执行已结束，正在等待结果核实，可重新获取原结果", true, false, pending);
                if (Set.of("UNAVAILABLE", "STOPPED").contains(recovery.state())
                        && tasks.unit(unitId).filter(unit -> stoppable(task, unit)).isPresent())
                    return new Recovery(task.id(), "VERIFY_REQUIRED", "原执行已停止，可结束等待并从保留内容重新授权继续；原费用记录仍保留待核", false, false, pending, true);
            } catch (BusinessException unavailable) { /* A missing receipt never proves the provider request was not sent. */ }
            return view(task, "VERIFY_REQUIRED", "暂时无法取得原执行状态，已保留内容和授权记录，可稍后再核实", false, false, pending);
        }
        if ("UNKNOWN".equals(task.status())) return view(task, "VERIFY_REQUIRED", "原请求状态仍待核实，已保留内容和授权记录，可稍后再核实", false, false, pending);
        return view(task, "RUNNING", "任务正在准备或等待原执行结果", false, false, pending);
    }

    static boolean stoppable(TaskRow task, com.vimix.workbench.model.WorkbenchRows.AgentUnitRow unit) {
        return "UNKNOWN".equals(task.status()) && "UNIT_STALE".equals(task.errorCode()) && "FAILED".equals(unit.status())
                && unit.userId() == task.userId() && unit.taskId() == task.id();
    }

    private static String retryMessage(TaskRow task) {
        if("TEXT_BUDGET_EXHAUSTED".equals(task.errorCode()))
            return "本次授权剩余额度不足，任务已停止；已有内容和已保存步骤保留，请核对用量后调整预算重新授权继续";
        if("STUDIO_RESULT_INVALID".equals(task.errorCode()))
            return "原结果未通过结构或原文校验，原草稿未修改；请核对输入后从原页面重新授权重试，新请求将使用当前结构化结果合同";
        return "已收到内容和已保存步骤保留，可从原页面重新授权继续";
    }

    private String unitId(TaskRow task) {
        return task.sdkUnitId() != null ? task.sdkUnitId() : tasks.unitByTask(task.id())
                .filter(unit -> unit.userId() == task.userId() && unit.taskId() == task.id())
                .map(unit -> unit.unitId()).orElse(null);
    }

    private TaskRow owned(long userId, long taskId) {
        TaskRow task = tasks.find(taskId).filter(value -> value.userId() == userId).orElseThrow(BusinessException::notFound);
        if (!TEXT_TASKS.contains(task.taskType())) throw new BusinessException(ErrorCode.BAD_REQUEST, "该入口仅核实原文字任务，媒体请求请使用原任务结果查询");
        return task;
    }

    private boolean pending(TaskRow task) {
        return task.authorizationId() != null && (Set.of("RECONCILING", "AWAITING_USAGE").contains(billing.authorization(task.authorizationId()).status())
                ||billing.usages(task.authorizationId()).stream().anyMatch(usage->!Set.of("COMPLETE","WAIVED").contains(usage.integrity())));
    }

    private static Recovery view(TaskRow task, String state, String message, boolean recover, boolean retry, boolean pending) {
        return new Recovery(task.id(), state, message, recover, retry, pending, false);
    }
}
