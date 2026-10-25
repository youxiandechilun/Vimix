package com.vimix.workbench.service;

import com.vimix.workbench.mapper.GenerationReviewMapper;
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
            boolean isDev, String outputKind) {
    }

    public record StepView(int stepNo, String stepType, Integer shotNo, String status, String errorMessage) {
    }

    public record CandidateView(long id, String kind, String title, Integer shotNo, String url, String status,
            boolean selectedForCompose, Instant expiresAt, boolean isDev, Long planVersionId, Long shotId,
            boolean canRestore, String restoreUnavailableReason, boolean selectedForVideo) {
    }

    public record TaskView(long id, String taskType, String status, Integer progressDone, Integer progressTotal,
            String errorMessage, String progressText, List<StepView> steps, List<CandidateView> candidates, boolean isDev,
            Long planVersionId, String generationStage, String outputKind) {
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

    public WorkbenchViewService(ProjectMapper projectMapper, TaskMapper tasks, PlanService plans, CandidateMediaAccess media,
            JsonMapper json, Clock clock, GenerationReviewMapper review) {
        this.projectMapper = projectMapper;
        this.tasks = tasks;
        this.plans = plans;
        this.media = media;
        this.json = json;
        this.clock = clock;
        this.review = review;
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
                shots.stream().mapToInt(ShotRow::durationMs).sum(), plan.isDev(), plan.outputKind());
    }

    public TaskView task(TaskRow t) {
        List<StepRow> steps = tasks.steps(t.id());
        Map<Long, Integer> shotNos = steps.stream().filter(s -> s.shotId() != null)
                .collect(Collectors.toMap(StepRow::id, s -> plans.shot(s.shotId()).shotNo(), (a, b) -> a));
        Instant now = clock.instant();
        List<CandidateView> candidates = tasks.candidatesByTask(t.id()).stream().map(c -> candidate(c, now)).toList();
        String progress = tasks.unitByTask(t.id()).map(u -> u.progressText()).orElse(null);
        if ("CHAT".equals(t.taskType())) progress = ChatProgressText.safe(progress);
        return new TaskView(t.id(), t.taskType(), t.status(), t.progressDone(), t.progressTotal(), t.errorMessage(),
                progress, steps.stream().map(s -> new StepView(s.stepNo(), s.stepType(), shotNos.get(s.id()), s.status(),
                        s.errorMessage())).toList(), candidates, t.isDev(), t.planVersionId(), generationStage(steps),
                t.planVersionId() == null ? null : plans.planRow(t.planVersionId()).outputKind());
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

    private static String generationStage(List<StepRow> steps) {
        if (steps.isEmpty()) return null;
        if (steps.stream().allMatch(s -> "IMAGE".equals(s.stepType()))) return "IMAGES";
        if (steps.stream().allMatch(s -> "VIDEO".equals(s.stepType()))) return "VIDEOS";
        return null;
    }
}
