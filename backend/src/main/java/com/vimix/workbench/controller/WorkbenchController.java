package com.vimix.workbench.controller;

import com.vimix.agent.service.AgentUnitService;
import com.vimix.common.auth.CurrentUser;
import com.vimix.common.web.ApiResponse;
import com.vimix.common.web.PageResult;
import com.vimix.work.model.WorkRows.WorkRow;
import com.vimix.workbench.model.WorkbenchRows.ProjectRow;
import com.vimix.workbench.model.WorkbenchRows.RepeatConfigRow;
import com.vimix.workbench.model.WorkbenchRows.SelectionRow;
import com.vimix.workbench.model.WorkbenchRows.TaskRow;
import com.vimix.workbench.service.CandidateService;
import com.vimix.workbench.service.ChatService;
import com.vimix.workbench.service.ChatService.SendRequest;
import com.vimix.workbench.service.ComposeService;
import com.vimix.workbench.service.ContextEstimateService;
import com.vimix.workbench.service.ContextEstimateService.ContextEstimate;
import com.vimix.workbench.service.ProjectService;
import com.vimix.workbench.service.ProjectService.Setup;
import com.vimix.workbench.service.ProjectService.Workspace;
import com.vimix.workbench.service.RepeatConfigService;
import com.vimix.workbench.service.WorkbenchViewService;
import com.vimix.workbench.service.WorkbenchViewService.CandidateView;
import com.vimix.workbench.service.WorkbenchViewService.MessageView;
import com.vimix.workbench.service.WorkbenchViewService.PlanSummary;
import com.vimix.workbench.service.PlanService;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import java.util.List;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/** 工作台：项目（会话）、选用资料、对话消息、候选与合成。 */
@RestController
@RequestMapping("/api/v1")
public class WorkbenchController {

    public record DraftRequest(@Size(max = 20000) String draft) {
    }

    public record ProjectTitleRequest(String title) { }

    public record SelectionRequest(@NotBlank String itemType, @NotNull Long itemId, boolean selected) {
    }

    public record SendMessageRequest(@Size(max = 8000) String text, @NotBlank @Size(max = 64) String clientMessageId,
            Long textModelId, @Size(max = 16) String reasoningEffort, Long maxPoints, Long candidateId,
            @Size(max = 8) List<com.vimix.workbench.service.CreativeReferenceService.Reference> references,
            @Size(max = 16) String audioIntent, @Size(max = 4) List<Long> audioAssetIds, @Size(max = 16) String intent,
            @Size(max = 16) List<Long> attachmentAssetIds) {
        public SendMessageRequest(String text,String clientMessageId,Long textModelId,String reasoningEffort,
                Long maxPoints,Long candidateId,List<com.vimix.workbench.service.CreativeReferenceService.Reference> references,
                String audioIntent,List<Long> audioAssetIds,String intent) {
            this(text,clientMessageId,textModelId,reasoningEffort,maxPoints,candidateId,references,audioIntent,audioAssetIds,intent,null);
        }
        public SendMessageRequest(String text,String clientMessageId,Long textModelId,String reasoningEffort,
                Long maxPoints,Long candidateId,List<com.vimix.workbench.service.CreativeReferenceService.Reference> references,
                String audioIntent,List<Long> audioAssetIds) {
            this(text,clientMessageId,textModelId,reasoningEffort,maxPoints,candidateId,references,audioIntent,audioAssetIds,null);
        }
        public SendMessageRequest(String text, String clientMessageId, Long textModelId, String reasoningEffort,
                Long maxPoints, Long candidateId, List<com.vimix.workbench.service.CreativeReferenceService.Reference> references,
                String audioIntent) {
            this(text, clientMessageId, textModelId, reasoningEffort, maxPoints, candidateId, references, audioIntent, null);
        }
    }

    public record KeyRequest(@NotBlank @Size(max = 64) String idempotencyKey) {
    }

    public record SelectRequest(boolean selected) {
    }

    public record ProjectDetail(ProjectRow project, List<SelectionRow> selections, PlanSummary latestPlan,
            RepeatConfigRow repeatConfig) {
    }

    private final ProjectService projects;
    private final ChatService chat;
    private final WorkbenchViewService views;
    private final CandidateService candidates;
    private final ComposeService compose;
    private final PlanService plans;
    private final ContextEstimateService contextEstimates;
    private final RepeatConfigService repeatConfigs;
    private final AgentUnitService units;

    public WorkbenchController(ProjectService projects, ChatService chat, WorkbenchViewService views,
            CandidateService candidates, ComposeService compose, PlanService plans,
            ContextEstimateService contextEstimates, RepeatConfigService repeatConfigs, AgentUnitService units) {
        this.projects = projects;
        this.chat = chat;
        this.views = views;
        this.candidates = candidates;
        this.compose = compose;
        this.plans = plans;
        this.contextEstimates = contextEstimates;
        this.repeatConfigs = repeatConfigs;
        this.units = units;
    }

    @GetMapping("/projects")
    public ApiResponse<List<ProjectRow>> list(CurrentUser user,
            @RequestParam(defaultValue = "WORKBENCH") Workspace workspace) {
        return ApiResponse.ok(projects.list(user.userId(), workspace));
    }

    @GetMapping("/projects/manage")
    public ApiResponse<PageResult<ProjectRow>> manage(CurrentUser user,
            @RequestParam(defaultValue = "false") boolean archived,
            @RequestParam(required = false) String keyword,
            @RequestParam(defaultValue = "1") int page, @RequestParam(defaultValue = "20") int pageSize) {
        return ApiResponse.ok(projects.manage(user.userId(), archived, keyword, page, pageSize));
    }

    @PutMapping("/projects/{id}/title")
    public ApiResponse<ProjectRow> rename(CurrentUser user, @PathVariable long id, @RequestBody ProjectTitleRequest request) {
        return ApiResponse.ok(projects.rename(user.userId(), id, request.title()));
    }

    @PostMapping("/projects")
    public ApiResponse<ProjectDetail> create(CurrentUser user, @RequestBody Setup setup) {
        return ApiResponse.ok(detail(user.userId(), projects.create(user.userId(), setup).id()));
    }

    @GetMapping("/projects/{id}")
    public ApiResponse<ProjectDetail> get(CurrentUser user, @PathVariable long id) {
        return ApiResponse.ok(detail(user.userId(), id));
    }

    @PutMapping("/projects/{id}/setup")
    public ApiResponse<ProjectDetail> setup(CurrentUser user, @PathVariable long id, @RequestBody Setup setup) {
        projects.updateSetup(user.userId(), id, setup);
        return ApiResponse.ok(detail(user.userId(), id));
    }

    @PutMapping("/projects/{id}/draft")
    public ApiResponse<Void> draft(CurrentUser user, @PathVariable long id, @Valid @RequestBody DraftRequest request) {
        projects.saveDraft(user.userId(), id, request.draft());
        return ApiResponse.ok(null);
    }

    @PostMapping("/projects/{id}/selections")
    public ApiResponse<List<SelectionRow>> select(CurrentUser user, @PathVariable long id,
            @Valid @RequestBody SelectionRequest request) {
        projects.select(user.userId(), id, request.itemType(), request.itemId(), request.selected());
        return ApiResponse.ok(projects.selections(user.userId(), id));
    }

    @DeleteMapping("/projects/{id}")
    public ApiResponse<Void> delete(CurrentUser user, @PathVariable long id) {
        projects.delete(user.userId(), id);
        return ApiResponse.ok(null);
    }

    @GetMapping("/projects/{id}/messages")
    public ApiResponse<List<MessageView>> messages(CurrentUser user, @PathVariable long id,
            @RequestParam(defaultValue = "false") boolean studio, @RequestParam(defaultValue = "") String workshop) {
        projects.get(user.userId(), id);
        return ApiResponse.ok(views.messages(id, studio, "media".equals(workshop)));
    }

    @PostMapping("/projects/{id}/messages")
    public ApiResponse<List<MessageView>> send(CurrentUser user, @PathVariable long id,
            @Valid @RequestBody SendMessageRequest r) {
        chat.send(user.userId(), id, new SendRequest(r.text(), r.clientMessageId(), r.textModelId(), r.reasoningEffort(),
                r.maxPoints(), r.candidateId(), r.references(), r.audioIntent(), r.audioAssetIds(),r.intent(),r.attachmentAssetIds()));
        return ApiResponse.ok(views.messages(id));
    }

    @GetMapping("/projects/{id}/context")
    public ApiResponse<ContextEstimate> context(CurrentUser user, @PathVariable long id) {
        return ApiResponse.ok(contextEstimates.estimate(user.userId(), id));
    }

    @GetMapping("/projects/{id}/repeat-config")
    public ApiResponse<RepeatConfigRow> repeatConfig(CurrentUser user, @PathVariable long id) {
        return ApiResponse.ok(repeatConfigs.get(user.userId(), id));
    }

    @PutMapping("/projects/{id}/repeat-config")
    public ApiResponse<RepeatConfigRow> saveRepeatConfig(CurrentUser user, @PathVariable long id,
            @RequestBody RepeatConfigService.RepeatRequest request) {
        return ApiResponse.ok(repeatConfigs.save(user.userId(), id, request));
    }

    @PostMapping("/projects/{id}/compose")
    public ApiResponse<TaskRow> compose(CurrentUser user, @PathVariable long id, @Valid @RequestBody KeyRequest request) {
        return ApiResponse.ok(compose.compose(user.userId(), id, request.idempotencyKey()));
    }

    @PostMapping("/candidates/{id}/discard")
    public ApiResponse<CandidateView> discard(CurrentUser user, @PathVariable long id) {
        candidates.discard(user.userId(), id);
        return ApiResponse.ok(views.candidate(user.userId(), id));
    }

    @PostMapping("/candidates/{id}/restore")
    public ApiResponse<CandidateView> restore(CurrentUser user, @PathVariable long id) {
        candidates.restore(user.userId(), id);
        return ApiResponse.ok(views.candidate(user.userId(), id));
    }

    @PostMapping("/candidates/{id}/select")
    public ApiResponse<Void> selectCandidate(CurrentUser user, @PathVariable long id, @RequestBody SelectRequest request) {
        candidates.selectForCompose(user.userId(), id, request.selected());
        return ApiResponse.ok(null);
    }

    @PostMapping("/candidates/{id}/save")
    public ApiResponse<WorkRow> save(CurrentUser user, @PathVariable long id) {
        return ApiResponse.ok(candidates.saveAsWork(user.userId(), id));
    }

    @PostMapping("/plans/{id}/save-script")
    public ApiResponse<WorkRow> saveScript(CurrentUser user, @PathVariable long id) {
        plans.detail(user.userId(), id);
        return ApiResponse.ok(candidates.saveScriptAsWork(user.userId(), id));
    }

    @PostMapping("/tasks/{id}/cancel")
    public ApiResponse<Boolean> cancel(CurrentUser user, @PathVariable long id) {
        return ApiResponse.ok(units.cancel(user.userId(), id));
    }

    private ProjectDetail detail(long userId, long id) {
        ProjectRow project = projects.get(userId, id);
        var latest = plans.latest(id);
        return new ProjectDetail(project, projects.selections(userId, id), latest == null ? null : views.planSummary(latest),
                repeatConfigs.find(id));
    }
}
