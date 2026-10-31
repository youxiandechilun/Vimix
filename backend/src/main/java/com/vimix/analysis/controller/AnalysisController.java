package com.vimix.analysis.controller;

import com.vimix.agent.model.AgentModels.InlineSkill;
import com.vimix.analysis.model.AnalysisModels.AnalysisRow;
import com.vimix.analysis.model.AnalysisModels.CreatorRuleBody;
import com.vimix.analysis.model.AnalysisModels.RuleVersionRow;
import com.vimix.analysis.model.AnalysisModels.VideoAnalysisReport;
import com.vimix.analysis.service.AnalysisService;
import com.vimix.analysis.service.AnalysisService.AnalysisView;
import com.vimix.analysis.service.AnalysisTaskService;
import com.vimix.analysis.service.RuleService;
import com.vimix.analysis.service.RuleService.RuleView;
import com.vimix.common.auth.CurrentUser;
import com.vimix.common.web.ApiResponse;
import com.vimix.workbench.model.WorkbenchRows.TaskRow;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import java.util.List;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PatchMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/v1")
public class AnalysisController {

    public record StartAnalysisRequest(Long modelId, Long maxPoints, @NotBlank @Size(max = 64) String idempotencyKey) {
    }

    public record EditAnalysisRequest(@Size(max = 32) String contentType, @NotBlank @Size(max = 1000) String summary,
            @NotNull VideoAnalysisReport report) {
    }

    public record DistillRequest(@Size(max = 64) String seriesName, @NotNull List<Long> analysisIds, Long modelId,
            Long maxPoints, @NotBlank @Size(max = 64) String idempotencyKey) {
    }

    public record EditRuleRequest(@NotNull Long creatorId, @NotBlank @Size(max = 64) String seriesName,
            @NotNull CreatorRuleBody body, List<Long> analysisIds) {
    }

    public record RenameRuleRequest(@NotBlank(message = "请输入规则名称") String name) {
    }

    public record EditExistingRuleRequest(@NotNull CreatorRuleBody body, List<Long> analysisIds) {
    }

    public record AnalysisList(List<AnalysisRow> versions, TaskRow latestTask) {
    }

    public record RuleVersionView(RuleVersionRow version, CreatorRuleBody body, List<Long> sampleAnalysisIds) {
    }

    private final AnalysisService analyses;
    private final AnalysisTaskService analysisTasks;
    private final RuleService rules;

    public AnalysisController(AnalysisService analyses, AnalysisTaskService analysisTasks, RuleService rules) {
        this.analyses = analyses;
        this.analysisTasks = analysisTasks;
        this.rules = rules;
    }

    @PostMapping("/references/{id}/analysis")
    public ApiResponse<TaskRow> start(CurrentUser user, @PathVariable long id, @Valid @RequestBody StartAnalysisRequest r) {
        return ApiResponse.ok(analysisTasks.startAnalysis(user.userId(), id, r.modelId(), r.maxPoints(), r.idempotencyKey()));
    }

    @GetMapping("/references/{id}/analyses")
    public ApiResponse<AnalysisList> versions(CurrentUser user, @PathVariable long id) {
        return ApiResponse.ok(new AnalysisList(analyses.versions(user.userId(), id),
                analysisTasks.latestAnalysisTask(user.userId(), id)));
    }

    @GetMapping("/analyses/{id}")
    public ApiResponse<AnalysisView> get(CurrentUser user, @PathVariable long id) {
        return ApiResponse.ok(analyses.getVisible(user.userId(), id));
    }

    /** 用户修正保存为新版本，不覆盖已有依据，不调用模型。 */
    @PutMapping("/analyses/{id}")
    public ApiResponse<AnalysisView> edit(CurrentUser user, @PathVariable long id, @Valid @RequestBody EditAnalysisRequest r) {
        return ApiResponse.ok(analyses.edit(user.userId(), id, r.contentType(), r.summary(), r.report()));
    }

    @GetMapping("/tasks/{id}")
    public ApiResponse<TaskRow> task(CurrentUser user, @PathVariable long id) {
        return ApiResponse.ok(analysisTasks.task(user.userId(), id));
    }

    @GetMapping("/rules")
    public ApiResponse<List<RuleView>> allRules(CurrentUser user) {
        return ApiResponse.ok(rules.all(user.userId()));
    }

    @GetMapping("/creators/{id}/rules")
    public ApiResponse<List<RuleView>> creatorRules(CurrentUser user, @PathVariable long id) {
        return ApiResponse.ok(rules.byCreator(user.userId(), id));
    }

    @GetMapping("/references/{id}/rules")
    public ApiResponse<List<RuleView>> referenceRules(CurrentUser user, @PathVariable long id) {
        return ApiResponse.ok(rules.byReference(user.userId(), id));
    }

    @PostMapping("/references/{id}/rules/distill")
    public ApiResponse<TaskRow> distillReference(CurrentUser user, @PathVariable long id, @Valid @RequestBody DistillRequest r) {
        return ApiResponse.ok(analysisTasks.startReferenceDistill(user.userId(), id, r.seriesName(), r.analysisIds(),
                r.modelId(), r.maxPoints(), r.idempotencyKey()));
    }

    @PatchMapping("/rules/{id}/name")
    public ApiResponse<RuleView> renameRule(CurrentUser user, @PathVariable long id,
            @Valid @RequestBody RenameRuleRequest r) {
        return ApiResponse.ok(rules.rename(user.userId(), id, r.name()));
    }

    @GetMapping("/creators/{id}/analyses")
    public ApiResponse<List<AnalysisRow>> creatorAnalyses(CurrentUser user, @PathVariable long id) {
        return ApiResponse.ok(analyses.latestByCreator(user.userId(), id));
    }

    @PostMapping("/creators/{id}/rules/distill")
    public ApiResponse<TaskRow> distill(CurrentUser user, @PathVariable long id, @Valid @RequestBody DistillRequest r) {
        return ApiResponse.ok(analysisTasks.startDistill(user.userId(), id, r.seriesName(), r.analysisIds(), r.modelId(),
                r.maxPoints(), r.idempotencyKey()));
    }

    @GetMapping("/rule-versions/{id}")
    public ApiResponse<RuleVersionView> ruleVersion(CurrentUser user, @PathVariable long id) {
        RuleVersionRow version = rules.version(user.userId(), id);
        return ApiResponse.ok(new RuleVersionView(version, rules.body(version), rules.samples(id)));
    }

    /** 规则版本对应的 SKILL.md（与工作台对话加载的文本一致），用于查看与导出。 */
    @GetMapping("/rule-versions/{id}/skill")
    public ApiResponse<InlineSkill> ruleSkill(CurrentUser user, @PathVariable long id) {
        return ApiResponse.ok(rules.skill(user.userId(), rules.version(user.userId(), id)));
    }

    @PostMapping("/rules/versions")
    public ApiResponse<RuleVersionRow> editRule(CurrentUser user, @Valid @RequestBody EditRuleRequest r) {
        return ApiResponse.ok(rules.saveVersion(user.userId(), r.creatorId(), r.seriesName(), r.body(), r.analysisIds(),
                "USER", false));
    }

    /** 已有规则按稳定 ID 保存正文，名称变更不会创建另一条规则。 */
    @PostMapping("/rules/{id}/versions")
    public ApiResponse<RuleVersionRow> editExistingRule(CurrentUser user, @PathVariable long id,
            @Valid @RequestBody EditExistingRuleRequest r) {
        return ApiResponse.ok(rules.saveVersionForRule(user.userId(), id, r.body(), r.analysisIds()));
    }

    @PostMapping("/rule-versions/{id}/adopt")
    public ApiResponse<RuleVersionRow> adopt(CurrentUser user, @PathVariable long id) {
        return ApiResponse.ok(rules.adopt(user.userId(), id));
    }
}
