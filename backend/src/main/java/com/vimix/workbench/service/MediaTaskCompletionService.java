package com.vimix.workbench.service;

import com.vimix.admin.service.AdminAuthService;
import com.vimix.common.config.MediaRecoveryProperties;
import com.vimix.common.web.GeneratedId;
import com.vimix.credit.model.CreditModels.AuthorizationRow;
import com.vimix.credit.service.BillingService;
import com.vimix.workbench.mapper.ProjectMapper;
import com.vimix.workbench.mapper.TaskMapper;
import com.vimix.workbench.model.WorkbenchRows.CandidateRow;
import com.vimix.workbench.model.WorkbenchRows.StepRow;
import com.vimix.workbench.model.WorkbenchRows.TaskRow;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Set;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;

/** 供应商IO在事务外；交付、失败与自动免除统一按授权→任务→步骤串行，迟到结果不能重新扣费。 */
@Service
public class MediaTaskCompletionService {
    private static final Set<String> CLOSED = Set.of("SETTLED", "RELEASED");
    private static final Set<String> ACTIVE = Set.of("QUEUED", "RUNNING", "UNKNOWN");
    private static final String SUBMISSION_RETRY = "MEDIA_SUBMISSION_RETRY";
    private final TaskMapper tasks;
    private final ProjectMapper projects;
    private final BillingService billing;
    private final GenerationInputService inputs;
    private final AdminAuthService audit;
    private final TransactionTemplate transactions;
    private final Clock clock;
    private final MediaRecoveryProperties policy;
    @org.springframework.beans.factory.annotation.Autowired(required=false)
    private com.vimix.workbench.mapper.GenerationQualityMapper quality;
    @org.springframework.beans.factory.annotation.Autowired(required=false)
    private PlanService studioPlans;

    public MediaTaskCompletionService(TaskMapper tasks, ProjectMapper projects, BillingService billing,
            GenerationInputService inputs, AdminAuthService audit, TransactionTemplate transactions, Clock clock,
            MediaRecoveryProperties policy) {
        this.tasks=tasks; this.projects=projects; this.billing=billing; this.inputs=inputs; this.audit=audit;
        this.transactions=transactions; this.clock=clock; this.policy=policy;
    }

    private record Locked(TaskRow task, StepRow step, AuthorizationRow authorization) { }
    private record Context(long taskId,long stepId,long authorizationId) { }

    /** 不可变关联在事务外解析，事务内首次读取即授权锁，不提前建立RR旧快照。 */
    private Context context(long taskId,long stepId) {
        var source=tasks.steps(taskId).stream().filter(s -> s.id()==stepId).findFirst().orElse(null);
        if (source==null) return null;
        Long authId=tasks.taskAuthorization(taskId, source.stepType()).orElse(null);
        return authId==null ? null : new Context(taskId,stepId,authId);
    }

    private Locked lock(Context context) {
        if (context==null) return null;
        var auth=billing.lockAuthorization(context.authorizationId);
        var task=tasks.lockTask(context.taskId).orElse(null);
        if (task==null) return null;
        var step=tasks.lockSteps(context.taskId).stream().filter(s -> s.id()==context.stepId).findFirst().orElse(null);
        return step==null ? null : new Locked(task,step,auth);
    }

    public boolean begin(long taskId, long stepId) {
        var context=context(taskId,stepId);
        return Boolean.TRUE.equals(transactions.execute(tx -> {
            var state=lock(context);
            if (state==null || !ACTIVE.contains(state.task.status()) || CLOSED.contains(state.authorization.status())
                    || !"QUEUED".equals(state.step.status())) return false;
            return tasks.updateStep(stepId,"RUNNING",null,null,null,clock.instant())==1;
        }));
    }

    public boolean submitted(long taskId, long stepId, String providerTaskId) {
        var context=context(taskId,stepId);
        return Boolean.TRUE.equals(transactions.execute(tx -> {
            var state=lock(context);
            if (!open(state) || !"RUNNING".equals(state.step.status())) return false;
            boolean saved=tasks.updateStep(stepId,"RUNNING",providerTaskId,null,null,clock.instant())==1;
            if (expired(state)) { expireLocked(state); return false; }
            return saved;
        }));
    }

    /** The adapter has proved that the first submission could not be accepted. Keep its unit and deadline. */
    public boolean claimUnsubmittedRetry(long taskId, long stepId) {
        var context=context(taskId,stepId);
        return Boolean.TRUE.equals(transactions.execute(tx -> {
            var state=lock(context);
            if (!open(state) || !Set.of("RUNNING","UNKNOWN").contains(state.task.status())
                    || !"RUNNING".equals(state.step.status()) || state.step.providerTaskId()!=null
                    || state.step.errorCode()!=null || expired(state)) return false;
            return tasks.updateStep(stepId,"RUNNING",null,SUBMISSION_RETRY,
                    "首次提交确认未受理，正在按原单位重试",clock.instant())==1;
        }));
    }

    public void finish(long taskId, long stepId, String status, String providerTaskId, String code, String message) {
        if (!Set.of("FAILED","UNKNOWN").contains(status)) throw new IllegalArgumentException("Unsupported media finish");
        var context=context(taskId,stepId);
        transactions.executeWithoutResult(tx -> {
            var state=lock(context);
            if (!open(state)) return;
            if ("UNKNOWN".equals(status) && expired(state)) { expireLocked(state); return; }
            if ("UNKNOWN".equals(status) && "UNKNOWN".equals(state.step.status())) {
                tasks.updateUnknownEvidence(stepId,providerTaskId,code,shortText(message));
            } else tasks.updateStep(stepId,status,providerTaskId,code,shortText(message),clock.instant());
            billing.recordMediaUnit(state.authorization.id(),key(state.step),stepId,status);
            if ("FAILED".equals(status)) {
                if (!studioImageBatch(state.task) && !(providerTaskId!=null && studioVideoBatch(state.task))
                        && Set.of("CONTENT_REJECTED","PROVIDER_REJECTED","PROVIDER_UNAVAILABLE","PROVIDER_FAILED").contains(code==null ? "" : code)) stopQueued(state);
                billing.releaseConfirmedMediaFailures(state.authorization.id());
                finishPhase(state);
            }
        });
        releaseInputs(taskId);
    }

    /** result对象在事务前落盘；本事务拒绝迟到交付时由调用方清理未引用对象。 */
    public boolean deliver(CandidateRow candidate) {
        var context=context(candidate.taskId(),candidate.stepId());
        boolean accepted=Boolean.TRUE.equals(transactions.execute(tx -> {
            var state=lock(context);
            if (!open(state) || !Set.of("RUNNING","UNKNOWN").contains(state.step.status())) return false;
            if (expired(state)) { expireLocked(state); return false; }
            billing.recordMediaUnit(state.authorization.id(),key(state.step),state.step.id(),"DELIVERED");
            tasks.insertCandidate(new GeneratedId(),candidate);
            tasks.updateStep(state.step.id(),"SUCCEEDED",null,null,null,clock.instant());
            return true;
        }));
        if (!accepted) releaseInputs(candidate.taskId());
        return accepted;
    }

    public boolean expire(long taskId, long stepId) {
        var context=context(taskId,stepId);
        boolean changed=Boolean.TRUE.equals(transactions.execute(tx -> {
            var state=lock(context);
            return open(state) && Set.of("RUNNING","UNKNOWN").contains(state.step.status()) && expired(state) && expireLocked(state);
        }));
        if (changed) releaseInputs(taskId);
        return changed;
    }

    private boolean expireLocked(Locked state) {
        String message="等待生成结果已超时，已自动停止并释放该单位积分；上游结果仍未确认";
        if (!billing.waiveMediaUnit(state.authorization.id(),key(state.step),state.step.id())) return false;
        tasks.updateStep(state.step.id(),"FAILED",null,"MEDIA_RECONCILIATION_EXPIRED",message,clock.instant());
        // 当前执行单位超时后停止本阶段尚未发送的单位，避免继续排队使用同一故障模型。
        if ("RUNNING".equals(state.step.status()) && !studioImageBatch(state.task)
                && !(state.step.providerTaskId()!=null && studioVideoBatch(state.task))) {
            stopQueued(state);
            billing.releaseConfirmedMediaFailures(state.authorization.id());
        }
        audit.audit(null,"MEDIA_RECONCILIATION_EXPIRED","task_step",String.valueOf(state.step.id()),message,
                "task="+state.task.id()+" authorization="+state.authorization.id()+"; unresolved result waived; no resubmission");
        finishPhase(state);
        return true;
    }

    private void stopQueued(Locked state) {
        for (var queued:tasks.lockSteps(state.task.id())) {
            if (!state.step.stepType().equals(queued.stepType()) || !"QUEUED".equals(queued.status())) continue;
            tasks.updateStep(queued.id(),"FAILED",null,"MEDIA_NOT_SUBMITTED","该阶段已停止，本单位未提交，未扣积分",clock.instant());
            billing.recordMediaUnit(state.authorization.id(),key(queued),queued.id(),"FAILED");
        }
    }

    public void stopStudioVideoSubmissions(long taskId) {
        var queued=tasks.steps(taskId).stream().filter(step->"VIDEO".equals(step.stepType())&&"QUEUED".equals(step.status())).findFirst().orElse(null);
        if(queued==null)return;
        var context=context(taskId,queued.id());
        transactions.executeWithoutResult(ignored->{
            var state=lock(context);
            if(state==null||!studioVideoBatch(state.task))return;
            stopQueued(state);
            billing.releaseConfirmedMediaFailures(state.authorization.id());
            finishPhase(state);
        });
        releaseInputs(taskId);
    }

    /** 独立设定图批量逐项失败后继续；工作台和有依赖的自动链保留原有停止规则。 */
    private boolean studioImageBatch(TaskRow task) {
        return studioPlans!=null && task.planVersionId()!=null && studioPlans.isStudio(task.planVersionId())
                && tasks.lockSteps(task.id()).stream().allMatch(step -> "IMAGE".equals(step.stepType()));
    }
    private boolean studioVideoBatch(TaskRow task) {
        return studioPlans!=null && task.planVersionId()!=null && studioPlans.isStudio(task.planVersionId())
                && task.idempotencyKey()!=null && task.idempotencyKey().startsWith("generate:"+task.planVersionId()+":direct-video:")
                && !inputs.hasDependencies(task.id()) && tasks.lockSteps(task.id()).stream().allMatch(step->"VIDEO".equals(step.stepType()));
    }

    /** 管理员已结束对账的任务不依赖供应商和目录仍然存在。 */
    public void closeReconciled(long taskId, long stepId) {
        var context=context(taskId,stepId);
        transactions.executeWithoutResult(tx -> {
            var state=lock(context);
            if (state==null || !CLOSED.contains(state.authorization.status()) || !ACTIVE.contains(state.step.status())) return;
            tasks.updateStep(stepId,"CANCELLED",null,"RECONCILIATION_CLOSED",
                    "管理员已结束结果核实，未确认的结果不会重新提交",clock.instant());
            aggregate(taskId,tasks.lockSteps(taskId));
        });
        releaseInputs(taskId);
    }

    /** 进程退出后只核实可能已提交的步骤；自动链尚未提交的步骤持久等待依赖恢复。 */
    public void interrupted(long taskId) {
        var task=tasks.find(taskId).orElse(null);
        if (task==null || !ACTIVE.contains(task.status())) return;
        boolean pipeline=inputs.hasDependencies(taskId) || studioImageBatch(task);
        for (var source:tasks.steps(taskId)) {
            if (!Set.of("IMAGE","VIDEO","SPEECH").contains(source.stepType()) || !ACTIVE.contains(source.status())) continue;
            var context=context(taskId,source.id());
            transactions.executeWithoutResult(tx -> {
                var state=lock(context);
                if (!open(state) || "UNKNOWN".equals(state.step.status())) return;
                boolean unstarted="QUEUED".equals(state.step.status());
                if (pipeline && unstarted) return;
                String status=unstarted ? "FAILED" : "UNKNOWN";
                tasks.updateStep(source.id(),status,null,unstarted ? "MEDIA_NOT_SUBMITTED" : "RESULT_UNKNOWN",
                        unstarted ? "执行已中断，本单位尚未提交，未扣积分" : "执行已中断，将核实原请求并在期限内结束",clock.instant());
                billing.recordMediaUnit(state.authorization.id(),key(state.step),source.id(),status);
                if (unstarted) billing.releaseConfirmedMediaFailures(state.authorization.id());
            });
        }
        complete(taskId);
    }

    /** 只在本阶段所有步骤已尝试结束后终结授权；排队中的单位仍保有预算。 */
    public void complete(long taskId) {
        for (String kind:List.of("IMAGE","VIDEO","SPEECH")) {
            Long id=tasks.taskAuthorization(taskId,kind).orElse(null);
            if (id==null) continue;
            transactions.executeWithoutResult(tx -> {
                var authorization=billing.lockAuthorization(id);
                var task=tasks.lockTask(taskId).orElse(null);
                if (task==null) return;
                var steps=tasks.lockSteps(taskId);
                if (steps.stream().noneMatch(s -> kind.equals(s.stepType()) && Set.of("QUEUED","RUNNING").contains(s.status()))) {
                    billing.finalizeAuthorization(id);
                }
                if (!CLOSED.contains(authorization.status()) || ACTIVE.contains(task.status())) aggregate(taskId,steps);
            });
        }
        releaseInputs(taskId);
    }

    private void finishPhase(Locked state) {
        var steps=tasks.lockSteps(state.task.id());
        if (steps.stream().noneMatch(s -> state.step.stepType().equals(s.stepType()) && Set.of("QUEUED","RUNNING").contains(s.status()))) {
            billing.finalizeAuthorization(state.authorization.id());
        }
        aggregate(state.task.id(),steps);
    }

    private void releaseInputs(long taskId) {
        if (quality!=null && quality.byTask(taskId).stream().anyMatch(r->Set.of("PENDING","RUNNING").contains(r.state()))) return;
        var all=tasks.steps(taskId);
        if (all.stream().noneMatch(s -> ACTIVE.contains(s.status()))) inputs.releaseCompletedInputs(all);
    }

    private void aggregate(long taskId,List<StepRow> steps) {
        if (steps.isEmpty()) return;
        if (steps.stream().anyMatch(s -> Set.of("QUEUED","RUNNING").contains(s.status()))) {
            // 父身份待核实仅阻塞它的造型；独立项已完成后，批次明确保留 UNKNOWN 等原请求取回。
            var task=tasks.find(taskId).orElse(null);
            if (task!=null && steps.stream().noneMatch(s->"RUNNING".equals(s.status()))
                    && steps.stream().anyMatch(s->"UNKNOWN".equals(s.status())) && studioImageBatch(task))
                tasks.updateStatus(taskId,"UNKNOWN","RESULT_UNKNOWN","正在核实主角色原请求",clock.instant());
            return;
        }
        long ok=steps.stream().filter(s -> "SUCCEEDED".equals(s.status())).count();
        if (quality!=null && quality.byTask(taskId).stream().anyMatch(r->Set.of("REWORK","NEEDS_REVIEW").contains(r.state()))) {
            tasks.updateProgress(taskId,steps.size(),steps.size(),clock.instant());
            tasks.updateStatus(taskId,"PARTIAL","VIDEO_QUALITY_BLOCKED","内容验收未通过或证据不足，已暂停；请查看验收意见与实际片段",clock.instant());
            var task=tasks.find(taskId).orElseThrow();
            if (task.projectId()!=null) projects.updateStatus(task.projectId(),"REVIEWING",clock.instant());
            return;
        }
        if (ok==steps.size() && quality!=null && quality.byTask(taskId).stream().anyMatch(r->Set.of("PENDING","RUNNING").contains(r.state()))) {
            tasks.updateProgress(taskId,steps.size(),steps.size(),clock.instant());
            tasks.updateStatus(taskId,"RUNNING",null,"片段已交付，正在核对内容、声音与衔接",clock.instant());
            return;
        }
        boolean unknown=steps.stream().anyMatch(s -> "UNKNOWN".equals(s.status()));
        boolean expired=steps.stream().anyMatch(s -> "MEDIA_RECONCILIATION_EXPIRED".equals(s.errorCode()));
        boolean closed=steps.stream().anyMatch(s -> "RECONCILIATION_CLOSED".equals(s.errorCode()));
        String status=unknown ? "UNKNOWN" : ok==steps.size() ? "SUCCEEDED" : ok>0 ? "PARTIAL" : closed ? "CANCELLED" : "FAILED";
        String code=unknown ? "RESULT_UNKNOWN" : expired ? "MEDIA_RECONCILIATION_EXPIRED" : closed ? "RECONCILIATION_CLOSED"
                : "FAILED".equals(status) ? "GENERATION_FAILED" : null;
        String message=unknown ? "正在核实原请求，超过期限未交付将自动释放积分"
                : expired ? "未交付的结果已自动结束并释放积分" : closed ? "管理员已结束结果核实"
                : "FAILED".equals(status) ? "生成失败，未交付单位未扣积分" : null;
        tasks.updateProgress(taskId,steps.size(),steps.size(),clock.instant());
        tasks.updateStatus(taskId,status,code,message,clock.instant());
        var task=tasks.find(taskId).orElseThrow();
        if (task.projectId()!=null) projects.updateStatus(task.projectId(),ok>0 ? "REVIEWING" : "PLAN_READY",clock.instant());
    }

    private boolean expired(Locked state) {
        boolean hasId=state.step.providerTaskId()!=null && !state.step.providerTaskId().isBlank();
        Instant from=state.step.startedAt();
        if (from==null) from=state.step.finishedAt()==null ? state.task.createdAt() : state.step.finishedAt();
        return !from.plus(Duration.ofMinutes(hasId ? policy.taskDeadlineMinutes() : policy.noTaskIdMinutes())).isAfter(clock.instant());
    }

    private static boolean open(Locked state) {
        return state!=null && !CLOSED.contains(state.authorization.status()) && ACTIVE.contains(state.step.status());
    }
    private static String key(StepRow step) { return "task:"+step.taskId()+":step:"+step.stepNo(); }
    private static String shortText(String text) { return text==null ? null : text.substring(0,Math.min(300,text.length())); }
}
