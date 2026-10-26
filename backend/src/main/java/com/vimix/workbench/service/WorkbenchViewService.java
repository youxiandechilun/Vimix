package com.vimix.workbench.service;

import com.vimix.workbench.mapper.GenerationReviewMapper;
import com.vimix.workbench.mapper.AutomaticVideoMapper;
import com.vimix.workbench.mapper.ProjectMapper;
import com.vimix.workbench.mapper.TaskMapper;
import com.vimix.workbench.model.WorkbenchRows.CandidateRow;
import com.vimix.workbench.model.WorkbenchRows.MessageRow;
import com.vimix.workbench.model.WorkbenchRows.PlanRow;
import com.vimix.workbench.model.WorkbenchRows.ShotRow;
import com.vimix.workbench.model.WorkbenchRows.StepRow;
import com.vimix.workbench.model.WorkbenchRows.TaskRow;
import com.vimix.workbench.service.ChatService.PlanCard;
import com.vimix.workbench.service.GenerationService.TaskCard;
import java.time.Clock;
import java.time.Instant;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;
import org.springframework.stereotype.Service;
import tools.jackson.databind.json.JsonMapper;

/** 原会话消息视图：Agent 消息内嵌紧凑方案卡与任务卡（步骤＋候选缩略），供 UI-04／07／08 状态呈现。 */
@Service
public class WorkbenchViewService {

    public record PlanSummary(long id, int versionNo, String title, String status, int shotCount, int totalDurationMs,
            boolean isDev, String outputKind, String aspectRatio) {
        public PlanSummary(long id, int versionNo, String title, String status, int shotCount, int totalDurationMs,
                boolean isDev, String outputKind) {
            this(id, versionNo, title, status, shotCount, totalDurationMs, isDev, outputKind, "9:16");
        }
    }

    public record StepView(int stepNo, String stepType, Integer shotNo, String status, String errorMessage, String errorCode) {
        public StepView(int stepNo,String stepType,Integer shotNo,String status,String errorMessage) {
            this(stepNo,stepType,shotNo,status,errorMessage,null);
        }
    }

    public record CandidateView(long id, String kind, String title, Integer shotNo, String url, String status,
            boolean selectedForCompose, Instant expiresAt, boolean isDev, Long planVersionId, Long shotId,
            boolean canRestore, String restoreUnavailableReason, boolean selectedForVideo) {
    }

    public record TaskView(long id, String taskType, String status, Integer progressDone, Integer progressTotal,
            String errorMessage, String progressText, List<StepView> steps, List<CandidateView> candidates, boolean isDev,
            Long planVersionId, String generationStage, String outputKind, boolean canResume,
            String resumeUnavailableReason, Long continuationTaskId) {
        public TaskView(long id,String taskType,String status,Integer progressDone,Integer progressTotal,
                String errorMessage,String progressText,List<StepView> steps,List<CandidateView> candidates,boolean isDev,
                Long planVersionId,String generationStage,String outputKind) {
            this(id,taskType,status,progressDone,progressTotal,errorMessage,progressText,steps,candidates,isDev,
                    planVersionId,generationStage,outputKind,false,null,null);
        }
    }

    public record MessageView(long id, String role, String kind, String content, String status, Instant createdAt,
            PlanSummary plan, TaskView task, TaskView chatTask) {
    }

    private final ProjectMapper projectMapper;
    private final TaskMapper tasks;
    private final PlanService plans;
    private final CandidateMediaAccess media;
    private final JsonMapper json;
    private final Clock clock;
    private final GenerationReviewMapper review;
    private final AutomaticVideoMapper automatic;
    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private com.vimix.workbench.mapper.GenerationContinuationMapper continuations;

    public WorkbenchViewService(ProjectMapper projectMapper, TaskMapper tasks, PlanService plans, CandidateMediaAccess media,
            JsonMapper json, Clock clock, GenerationReviewMapper review) {
        this(projectMapper, tasks, plans, media, json, clock, review, null);
    }

    @org.springframework.beans.factory.annotation.Autowired
    public WorkbenchViewService(ProjectMapper projectMapper, TaskMapper tasks, PlanService plans, CandidateMediaAccess media,
            JsonMapper json, Clock clock, GenerationReviewMapper review, AutomaticVideoMapper automatic) {
        this.projectMapper = projectMapper;
        this.tasks = tasks;
        this.plans = plans;
        this.media = media;
        this.json = json;
        this.clock = clock;
        this.review = review;
        this.automatic = automatic;
    }

    public List<MessageView> messages(long projectId) {
        List<MessageRow> rows = new java.util.ArrayList<>(projectMapper.recentMessages(projectId, 200));
        Collections.reverse(rows);
        Map<Long, TaskRow> chatTasks = tasks.byProject(projectId).stream().filter(t -> "CHAT".equals(t.taskType())
                && t.messageId() != null).collect(Collectors.toMap(TaskRow::messageId, t -> t, (a, b) -> b));
        return rows.stream().map(m -> view(m, chatTasks.get(m.id()))).toList();
    }

    public PlanSummary planSummary(PlanRow plan) {
        List<ShotRow> shots = plans.detail(plan).shots();
        return new PlanSummary(plan.id(), plan.versionNo(), plan.title(), plan.status(), shots.size(),
                shots.stream().mapToInt(ShotRow::durationMs).sum(), plan.isDev(), plan.outputKind(), plan.aspectRatio());
    }

    public TaskView task(TaskRow t) {
        List<StepRow> steps = tasks.steps(t.id());
        Map<Long, Integer> shotNos = steps.stream().filter(s -> s.shotId() != null)
                .collect(Collectors.toMap(StepRow::id, s -> plans.shot(s.shotId()).shotNo(), (a, b) -> a));
        Instant now = clock.instant();
        List<CandidateView> candidates = tasks.candidatesByTask(t.id()).stream().map(c -> candidate(c, now)).toList();
        String progress = tasks.unitByTask(t.id()).map(u -> u.progressText()).orElse(null);
        if ("CHAT".equals(t.taskType())) progress = ChatProgressText.safe(progress);
        var autoRun=automatic==null || !"GENERATE".equals(t.taskType()) ? null : automatic.find(t.id()).orElse(null);
        String stage = autoRun==null ? generationStage(t, steps) : autoRun.mode();
        String status = t.status();
        String error = t.errorMessage();
        if (automatic != null && GenerationPlanner.automatic(stage) && "SUCCEEDED".equals(status)) {
            var run = autoRun;
            if (run != null && java.util.Set.of("WAITING", "COMPOSING").contains(run.state())) {
                status = "RUNNING"; progress = "片段已生成，正在自动拼接";
            } else if (run != null && "FAILED".equals(run.state())) {
                status = "PARTIAL"; error = run.errorMessage();
            }
        }
        Long next=continuations==null ? null : continuations.next(t.id()).orElse(null);
        boolean terminal=(java.util.Set.of("FAILED","PARTIAL","CANCELLED").contains(t.status())
                || "SUCCEEDED".equals(t.status()) && autoRun!=null && "FAILED".equals(autoRun.state()))
                && !steps.isEmpty() && steps.stream().allMatch(s->java.util.Set.of("SUCCEEDED","FAILED","CANCELLED").contains(s.status()));
        boolean canResume=autoRun!=null && terminal && next==null;
        String resumeReason=autoRun==null || canResume ? null : next!=null ? "已创建后续任务"
                : "UNKNOWN".equals(t.status()) ? "正在核实原请求，请等待核实结束" : null;
        return new TaskView(t.id(), t.taskType(), status, t.progressDone(), t.progressTotal(), error,
                progress, steps.stream().map(s -> new StepView(s.stepNo(), s.stepType(), shotNos.get(s.id()), s.status(),
                        s.errorMessage(),s.errorCode())).toList(), candidates, t.isDev(), t.planVersionId(), stage,
                t.planVersionId() == null ? null : plans.planRow(t.planVersionId()).outputKind(),canResume,resumeReason,next);
    }

    private MessageView view(MessageRow m, TaskRow chatTask) {
        PlanSummary plan = null;
        TaskView task = null;
        if ("PLAN".equals(m.kind()) && m.payloadJson() != null) {
            long planId = json.readValue(m.payloadJson(), PlanCard.class).planVersionId();
            plan = planSummaryById(planId);
        }
        if ("TASK".equals(m.kind()) && m.payloadJson() != null) {
            long taskId = json.readValue(m.payloadJson(), TaskCard.class).taskId();
            task = tasks.find(taskId).map(this::task).orElse(null);
        }
        if ("NOTICE".equals(m.kind()) && m.clientMessageId()!=null
                && m.clientMessageId().matches("automatic-video-paused:[1-9][0-9]*")) {
            try {
                long taskId=Long.parseLong(m.clientMessageId().substring("automatic-video-paused:".length()));
                task=tasks.find(taskId).filter(t->Long.valueOf(m.projectId()).equals(t.projectId()))
                        .filter(t->automatic!=null && automatic.find(t.id()).isPresent()).map(this::task).orElse(null);
            } catch (NumberFormatException ignored) { /* 仅解释服务端的受控通知标识。 */ }
        }
        TaskView chat = chatTask == null ? null : task(chatTask);
        return new MessageView(m.id(), m.role(), m.kind(), m.content(), m.status(), m.createdAt(), plan, task, chat);
    }

    private PlanSummary planSummaryById(long planId) {
        return planSummary(plans.planRow(planId));
    }

    public CandidateView candidate(long userId, long id) {
        return candidate(tasks.candidate(userId, id).orElseThrow(com.vimix.common.web.BusinessException::notFound),
                clock.instant());
    }

    private CandidateView candidate(CandidateRow c, Instant now) {
        boolean live = ("AVAILABLE".equals(c.status()) || "PENDING".equals(c.status())) && c.expiresAt().isAfter(now);
        String status = live ? c.status() : ("AVAILABLE".equals(c.status()) ? "EXPIRED" : c.status());
        var context = tasks.candidateContext(c.userId(), c.id()).orElse(new TaskMapper.CandidateContext(null, null));
        var recovery = media.recovery(c);
        boolean selected = context.shotId() != null && ("AVAILABLE".equals(status) || "SAVED".equals(status))
                && review.selectedCandidate(context.shotId()).filter(id -> id == c.id()).isPresent();
        return new CandidateView(c.id(), c.kind(), c.title(), c.shotNo(), media.previewUrl(c), status,
                c.selectedForCompose(), c.expiresAt(), c.isDev(), context.planVersionId(), context.shotId(),
                recovery.canRestore(), recovery.reason(), selected);
    }

    private static String generationStage(TaskRow task, List<StepRow> steps) {
        String prefix = "generate:" + task.planVersionId() + ":";
        if (task.idempotencyKey() != null && task.idempotencyKey().startsWith(prefix + "continuous:")) return "CONTINUOUS";
        if (task.idempotencyKey() != null && task.idempotencyKey().startsWith(prefix + "auto:")) return "AUTO";
        if (steps.isEmpty()) return null;
        if (steps.stream().allMatch(s -> "IMAGE".equals(s.stepType()))) return "IMAGES";
        if (steps.stream().allMatch(s -> "VIDEO".equals(s.stepType()))) return "VIDEOS";
        return null;
    }
}
