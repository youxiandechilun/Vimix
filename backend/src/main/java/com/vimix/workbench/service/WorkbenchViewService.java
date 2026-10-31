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

    public record StepView(int stepNo, String stepType, Integer shotNo, String status, String errorMessage, String errorCode,
            boolean resultRecovered) {
        public StepView(int stepNo,String stepType,Integer shotNo,String status,String errorMessage,String errorCode) {
            this(stepNo,stepType,shotNo,status,errorMessage,errorCode,false);
        }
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
            String resumeUnavailableReason, Long continuationTaskId,boolean canRecoverResult,boolean recoveryInProgress,
            int recoveredResultCount,String recoveryNote,List<QualityView> qualityReviews,SpeechTimingService.Repair audioTimingRepair,boolean canAutoRepair) {
        public TaskView(long id,String taskType,String status,Integer progressDone,Integer progressTotal,
                String errorMessage,String progressText,List<StepView> steps,List<CandidateView> candidates,boolean isDev,
                Long planVersionId,String generationStage,String outputKind,boolean canResume,String resumeUnavailableReason,Long continuationTaskId,
                boolean canRecoverResult,boolean recoveryInProgress,int recoveredResultCount,String recoveryNote,List<QualityView> qualityReviews,SpeechTimingService.Repair audioTimingRepair) {
            this(id,taskType,status,progressDone,progressTotal,errorMessage,progressText,steps,candidates,isDev,planVersionId,generationStage,outputKind,canResume,resumeUnavailableReason,continuationTaskId,canRecoverResult,recoveryInProgress,recoveredResultCount,recoveryNote,qualityReviews,audioTimingRepair,false);
        }
        public TaskView(long id,String taskType,String status,Integer progressDone,Integer progressTotal,
                String errorMessage,String progressText,List<StepView> steps,List<CandidateView> candidates,boolean isDev,
                Long planVersionId,String generationStage,String outputKind,boolean canResume,String resumeUnavailableReason,Long continuationTaskId,
                boolean canRecoverResult,boolean recoveryInProgress,int recoveredResultCount,String recoveryNote,List<QualityView> qualityReviews) {
            this(id,taskType,status,progressDone,progressTotal,errorMessage,progressText,steps,candidates,isDev,planVersionId,generationStage,
                    outputKind,canResume,resumeUnavailableReason,continuationTaskId,canRecoverResult,recoveryInProgress,recoveredResultCount,recoveryNote,qualityReviews,null);
        }
        public TaskView(long id,String taskType,String status,Integer progressDone,Integer progressTotal,
                String errorMessage,String progressText,List<StepView> steps,List<CandidateView> candidates,boolean isDev,
                Long planVersionId,String generationStage,String outputKind,boolean canResume,String resumeUnavailableReason,Long continuationTaskId,
                boolean canRecoverResult,boolean recoveryInProgress,int recoveredResultCount,String recoveryNote) {
            this(id,taskType,status,progressDone,progressTotal,errorMessage,progressText,steps,candidates,isDev,planVersionId,generationStage,
                    outputKind,canResume,resumeUnavailableReason,continuationTaskId,canRecoverResult,recoveryInProgress,recoveredResultCount,recoveryNote,List.of());
        }
        public TaskView(long id,String taskType,String status,Integer progressDone,Integer progressTotal,
                String errorMessage,String progressText,List<StepView> steps,List<CandidateView> candidates,boolean isDev,
                Long planVersionId,String generationStage,String outputKind,boolean canResume,String resumeUnavailableReason,Long continuationTaskId) {
            this(id,taskType,status,progressDone,progressTotal,errorMessage,progressText,steps,candidates,isDev,
                    planVersionId,generationStage,outputKind,canResume,resumeUnavailableReason,continuationTaskId,false,false,0,null);
        }
        public TaskView(long id,String taskType,String status,Integer progressDone,Integer progressTotal,
                String errorMessage,String progressText,List<StepView> steps,List<CandidateView> candidates,boolean isDev,
                Long planVersionId,String generationStage,String outputKind) {
            this(id,taskType,status,progressDone,progressTotal,errorMessage,progressText,steps,candidates,isDev,
                    planVersionId,generationStage,outputKind,false,null,null);
        }
    }
    public record QualityView(long stepId,int stepNo,Integer shotNo,String state,VideoQualityReport report) { }

    public record MessageView(long id, String role, String kind, String content, String status, Instant createdAt,
            PlanSummary plan, TaskView task, TaskView chatTask, List<ChatAttachmentService.View> attachments,
            com.vimix.workbench.model.ChatStreamModels.ChatProcess process,ProjectOutlineService.View outline) {
        public MessageView(long id,String role,String kind,String content,String status,Instant createdAt,
                PlanSummary plan,TaskView task,TaskView chatTask,List<ChatAttachmentService.View> attachments,
                com.vimix.workbench.model.ChatStreamModels.ChatProcess process) {
            this(id,role,kind,content,status,createdAt,plan,task,chatTask,attachments,process,null);
        }
        public MessageView(long id,String role,String kind,String content,String status,Instant createdAt,
                PlanSummary plan,TaskView task,TaskView chatTask,List<ChatAttachmentService.View> attachments) {
            this(id,role,kind,content,status,createdAt,plan,task,chatTask,attachments,null);
        }
        public MessageView(long id,String role,String kind,String content,String status,Instant createdAt,
                PlanSummary plan,TaskView task,TaskView chatTask) {
            this(id,role,kind,content,status,createdAt,plan,task,chatTask,List.of());
        }
    }

    private final ProjectMapper projectMapper;
    private final TaskMapper tasks;
    private final PlanService plans;
    private final CandidateMediaAccess media;
    private final JsonMapper json;
    private final Clock clock;
    private final GenerationReviewMapper review;
    private final AutomaticVideoMapper automatic;
    private ChatAttachmentService attachments;
    private ChatProcessService processes;
    private SpeechTimingService speechTiming;
    private ProjectOutlineService outlines;

    @org.springframework.beans.factory.annotation.Autowired
    public void configureOutlines(ProjectOutlineService outlines) { this.outlines=outlines; }

    @org.springframework.beans.factory.annotation.Autowired
    public void configureAttachments(ChatAttachmentService attachments) { this.attachments = attachments; }
    @org.springframework.beans.factory.annotation.Autowired
    public void configureProcesses(ChatProcessService processes) { this.processes = processes; }
    @org.springframework.beans.factory.annotation.Autowired
    public void configureSpeechTiming(SpeechTimingService speechTiming) { this.speechTiming = speechTiming; }
    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private com.vimix.workbench.mapper.GenerationContinuationMapper continuations;
    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private com.vimix.workbench.mapper.GenerationLateRecoveryMapper lateRecoveries;
    @org.springframework.beans.factory.annotation.Autowired(required=false)
    private com.vimix.workbench.mapper.GenerationQualityMapper quality;
    @org.springframework.beans.factory.annotation.Autowired(required=false)
    @org.springframework.context.annotation.Lazy
    private AutomaticRepairService automaticRepairs;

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
        this.processes = new ChatProcessService(null, tasks, json);
    }

    public List<MessageView> messages(long projectId) { return messages(projectId, false); }

    public List<MessageView> messages(long projectId, boolean studio) { return messages(projectId,studio,false); }

    public List<MessageView> messages(long projectId, boolean studio, boolean mediaOnly) {
        List<MessageRow> rows = new java.util.ArrayList<>(mediaOnly ? projectMapper.recentMediaMessages(projectId,200) : studio ? projectMapper.recentStudioMessages(projectId, 200) : projectMapper.recentMessages(projectId, 200));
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
        var downloading = steps.stream().filter(s -> MediaDeliveryProgress.downloading(s.errorCode()))
                .filter(s -> !java.util.Set.of("SUCCEEDED", "CANCELLED").contains(s.status())).findFirst().orElse(null);
        if (downloading != null) {
            String deliveryProgress=MediaDeliveryProgress.progress(downloading.stepType(),status,downloading.errorCode());
            if (deliveryProgress!=null) progress=deliveryProgress;
            error=MediaDeliveryProgress.message(downloading.stepType(),status,downloading.errorCode());
        }
        List<QualityView> qualityViews=quality==null ? List.of() : quality.byTask(t.id()).stream().map(r->{
            var step=steps.stream().filter(s->s.id()==r.stepId()).findFirst().orElseThrow();
            return new QualityView(r.stepId(),step.stepNo(),shotNos.get(r.stepId()),r.state(),
                    r.reportJson()==null ? null : json.readValue(r.reportJson(),VideoQualityReport.class));
        }).toList();
        if (qualityViews.stream().anyMatch(q->"RUNNING".equals(q.state())))
            progress="正在核对镜头动作、参考人物、实际台词与镜头衔接";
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
        var recoveryRows=lateRecoveries==null ? List.<com.vimix.workbench.mapper.GenerationLateRecoveryMapper.RecoveryRow>of()
                : lateRecoveries.byTask(t.id());
        var recoveredIds=recoveryRows.stream().filter(r->r.userId()==t.userId() && "RECOVERED".equals(r.state()) && r.candidateId()!=null)
                .filter(r->candidates.stream().anyMatch(c->c.id()==r.candidateId() && java.util.Set.of("AVAILABLE","SAVED").contains(c.status())))
                .map(r->r.stepId()).collect(Collectors.toSet());
        boolean checking=recoveryRows.stream().anyMatch(r->GenerationLateRecoveryService.active(r,now));
        boolean audioBlocked="AUDIO_TIMING_BLOCKED".equals(t.errorCode());
        boolean automaticAudioRepair=audioBlocked && speechTiming!=null && speechTiming.canAutoResume(t);
        boolean canResume=autoRun!=null && terminal && next==null && !checking && (!audioBlocked || automaticAudioRepair);
        String resumeReason=autoRun==null || canResume ? null : next!=null ? "已创建后续任务"
                : checking ? "正在核实并找回原请求结果" : audioBlocked ? "配音超出原确认时段；请调整配音语速，或同时延长镜头与配音时码，保存新方案后生成"
                : "UNKNOWN".equals(t.status()) ? "正在核实原请求，请等待核实结束" : null;
        var audioRepair=audioBlocked && speechTiming!=null ? speechTiming.repair(t) : null;
        if (audioRepair!=null) error=automaticAudioRepair
                ? "镜头 "+audioRepair.shotNo()+" 的配音超出原窗口，系统可保留完整台词自动适配节奏；继续生成时自动处理，原音频保留。"
                : SpeechTimingService.message(audioRepair.shotNo(),audioRepair.windowDurationMs(),audioRepair.actualDurationMs());
        boolean canRecover=terminal && next==null && !checking && steps.stream().filter(GenerationLateRecoveryService::eligible)
                .anyMatch(s->recoveryRows.stream().noneMatch(r->r.stepId()==s.id() && r.candidateId()!=null));
        String recoveryNote=checking ? "正在核实原请求并下载结果，未新增扣费"
                : recoveredIds.isEmpty() ? null : "已找回 "+recoveredIds.size()+" 项结果，未新增扣费；原截止记录保持不变，保留期从取回时间计算";
        // progressDone 始终为已处理的步骤数；找回结果通过独立元数据表达，不让处理进度倒退。
        return new TaskView(t.id(), t.taskType(), status, t.progressDone(), t.progressTotal(), error,
                progress, steps.stream().map(s -> new StepView(s.stepNo(), s.stepType(), shotNos.get(s.id()), s.status(),
                        MediaDeliveryProgress.downloading(s.errorCode())
                                ? MediaDeliveryProgress.message(s.stepType(),s.status(),s.errorCode()) : s.errorMessage(),
                        s.errorCode(),recoveredIds.contains(s.id()))).toList(), candidates, t.isDev(), t.planVersionId(), stage,
                t.planVersionId() == null ? null : plans.planRow(t.planVersionId()).outputKind(),canResume,resumeReason,next,
                canRecover,checking,recoveredIds.size(),recoveryNote,qualityViews,audioRepair,
                automaticRepairs!=null&&"VIDEO_QUALITY_BLOCKED".equals(t.errorCode())&&automaticRepairs.canDisplay(t.userId(),t.id()));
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
                && m.clientMessageId().matches("(?:automatic-video-paused|video-quality-paused):[1-9][0-9]*")) {
            try {
                long taskId=Long.parseLong(m.clientMessageId().substring(m.clientMessageId().indexOf(':')+1));
                task=tasks.find(taskId).filter(t->Long.valueOf(m.projectId()).equals(t.projectId()))
                        .filter(t->automatic!=null && automatic.find(t.id()).isPresent()).map(this::task).orElse(null);
            } catch (NumberFormatException ignored) { /* 仅解释服务端的受控通知标识。 */ }
        }
        TaskView chat = chatTask == null ? null : task(chatTask);
        var files = attachments != null && "USER".equals(m.role()) && m.payloadJson() != null
                ? projectMapper.projectOwner(m.projectId()).map(owner -> attachments.view(owner, m.payloadJson())).orElse(List.of())
                : List.<ChatAttachmentService.View>of();
        return new MessageView(m.id(), m.role(), m.kind(), m.content(), m.status(), m.createdAt(), plan, task, chat, files,
                processes.message(m, chatTask),"OUTLINE".equals(m.kind()) && outlines!=null && m.payloadJson()!=null
                        ? projectMapper.projectOwner(m.projectId()).map(owner->outlines.get(owner,json.readValue(m.payloadJson(),ProjectOutlineService.Card.class).outlineId())).orElse(null)
                        : null);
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
        if (task.idempotencyKey() != null && task.idempotencyKey().startsWith(prefix + "direct-video:")) return "DIRECT_VIDEO";
        if (task.idempotencyKey() != null && task.idempotencyKey().startsWith(prefix + "smart:")) return "SMART";
        if (task.idempotencyKey() != null && task.idempotencyKey().startsWith(prefix + "continuous:")) return "CONTINUOUS";
        if (task.idempotencyKey() != null && task.idempotencyKey().startsWith(prefix + "auto:")) return "AUTO";
        if (steps.isEmpty()) return null;
        if (steps.stream().allMatch(s -> "IMAGE".equals(s.stepType()))) return "IMAGES";
        if (steps.stream().allMatch(s -> "VIDEO".equals(s.stepType()))) return "VIDEOS";
        return null;
    }
}
