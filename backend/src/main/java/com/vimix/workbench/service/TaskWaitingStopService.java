package com.vimix.workbench.service;

import com.vimix.agent.service.AgentHostClient;
import com.vimix.common.web.BusinessException;
import com.vimix.common.web.ErrorCode;
import com.vimix.credit.service.BillingService;
import com.vimix.workbench.mapper.ProjectMapper;
import com.vimix.workbench.mapper.TaskMapper;
import java.time.Clock;
import java.util.Set;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

/** Ends obsolete business waiting, while keeping the original usage ledger and pending reservation intact. */
@Service
public class TaskWaitingStopService {
    private final TaskRecoveryService recovery;
    private final TaskMapper tasks;
    private final ProjectMapper projects;
    private final AgentHostClient host;
    private final BillingService billing;
    private final ChatStreamService streams;
    private final Clock clock;
    private final TransactionTemplate transactions;

    public TaskWaitingStopService(TaskRecoveryService recovery, TaskMapper tasks, ProjectMapper projects, AgentHostClient host,
            BillingService billing, ChatStreamService streams, Clock clock, PlatformTransactionManager manager) {
        this.recovery=recovery;this.tasks=tasks;this.projects=projects;this.host=host;this.billing=billing;
        this.streams=streams;this.clock=clock;this.transactions=new TransactionTemplate(manager);
    }

    public TaskRecoveryService.Recovery stop(long userId, long taskId) {
        var state=recovery.get(userId,taskId);
        var task=tasks.find(taskId).filter(value->value.userId()==userId).orElseThrow(BusinessException::notFound);
        if ("WAITING_STOPPED".equals(task.errorCode())) return state;
        if (!state.canStopWaiting()) throw new BusinessException(ErrorCode.CONFLICT,"请先核实原任务，仍在执行或有可找回结果时不能结束等待");
        var unit=task.sdkUnitId()==null?tasks.unitByTask(taskId).orElseThrow(BusinessException::notFound)
                :tasks.unit(task.sdkUnitId()).orElseThrow(BusinessException::notFound);
        if (!TaskRecoveryService.stoppable(task,unit) || !host.stopWaiting(unit.unitId()))
            throw new BusinessException(ErrorCode.CONFLICT,"原任务停止状态尚未确认，请再次核实");
        transactions.executeWithoutResult(ignored->{
            if (task.projectId()!=null) projects.lock(task.projectId()).filter(project->project.userId()==userId).orElseThrow(BusinessException::notFound);
            if (task.authorizationId()!=null) billing.lockAuthorization(task.authorizationId());
            var current=tasks.lockTask(taskId).filter(value->value.userId()==userId).orElseThrow(BusinessException::notFound);
            var currentUnit=tasks.lockUnit(unit.unitId()).orElseThrow(BusinessException::notFound);
            if ("WAITING_STOPPED".equals(current.errorCode())) return;
            if (!TaskRecoveryService.stoppable(current,currentUnit)) return; // A real terminal callback may have won the race.
            tasks.stopWaitingUnit(unit.unitId(),clock.instant());
            tasks.updateStatus(taskId,"FAILED","WAITING_STOPPED","已结束原结果等待；已收到内容、已保存步骤及原用量待核记录保留，可重新授权继续",clock.instant());
            for (var step:tasks.steps(taskId)) if (Set.of("QUEUED","RUNNING","UNKNOWN","CANCEL_REQUESTED").contains(step.status()))
                tasks.updateStep(step.id(),"CANCELLED",null,"WAITING_STOPPED","已结束原结果等待，已保存内容保留",clock.instant());
            if (current.messageId()!=null) tasks.stopWaitingMessage(current.messageId());
        });
        streams.finished(tasks.find(taskId).orElseThrow());
        return recovery.get(userId,taskId);
    }
}
