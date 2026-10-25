package com.vimix.workbench.service;

import com.vimix.common.web.BusinessException;
import com.vimix.credit.service.BillingService;
import com.vimix.modelcfg.model.ModelRows.Kind;
import com.vimix.modelcfg.service.ModelCatalogService;
import com.vimix.workbench.mapper.TaskMapper;
import com.vimix.workbench.model.WorkbenchRows.ProjectRow;
import com.vimix.workbench.model.WorkbenchRows.TaskRow;
import java.time.Clock;
import java.time.Instant;
import java.util.Comparator;
import org.springframework.stereotype.Service;
import tools.jackson.databind.json.JsonMapper;

/**
 * 上下文用量环的数据：三种口径分开——本次有效上下文估算、最近一次请求的供应商 usage、声明容量与输出预留。
 * SDK 未提供实时上下文测量 API，因此只给“估算”，未知时为空，不以 0 冒充。
 */
@Service
public class ContextEstimateService {

    public record LastUsage(Long inputTokens, Long outputTokens, Long cacheReadTokens, Instant at) {
    }

    public record ContextEstimate(String modelName, Integer contextWindow, Integer maxOutputTokens, Long estimatedTokens,
            Double estimatedRatio, String basis, LastUsage lastRequest, Instant measuredAt) {
    }

    private final ProjectService projects;
    private final ProjectBriefService briefs;
    private final ModelCatalogService catalog;
    private final TaskMapper tasks;
    private final BillingService billing;
    private final JsonMapper json;
    private final Clock clock;
    private final ProjectAgentContextService contexts;

    public ContextEstimateService(ProjectService projects, ProjectBriefService briefs, ModelCatalogService catalog,
            TaskMapper tasks, BillingService billing, JsonMapper json, Clock clock, ProjectAgentContextService contexts) {
        this.projects = projects;
        this.briefs = briefs;
        this.catalog = catalog;
        this.tasks = tasks;
        this.billing = billing;
        this.json = json;
        this.clock = clock;
        this.contexts = contexts;
    }

    public ContextEstimate estimate(long userId, long projectId) {
        ProjectRow project = projects.get(userId, projectId);
        ModelCatalogService.Resolved resolved;
        try {
            resolved = catalog.resolve(userId, Kind.TEXT, project.textModelId());
        } catch (BusinessException ex) {
            return new ContextEstimate(null, null, null, null, null, "当前没有可用的文本模型，无法估算", null, clock.instant());
        }
        var ruleSkill = briefs.ruleSkill(userId, projectId);
        String material = ChatService.instructions(project, ruleSkill) + (ruleSkill == null ? "" : ruleSkill.source())
                + json.writeValueAsString(contexts.context(userId, projectId, null))
                + (project.draftText() == null ? "" : project.draftText());
        long estimated = Math.round(material.length() / 2.0) + 1200;
        Integer window = resolved.model().contextWindow();
        Integer reserve = resolved.model().maxOutputTokens();
        Double ratio = window == null ? null
                : Math.min(1.0, estimated / (double) Math.max(1, window - (reserve == null ? 0 : reserve)));
        LastUsage last = tasks.byProject(projectId).stream().filter(t -> "CHAT".equals(t.taskType()) && t.authorizationId() != null)
                .max(Comparator.comparing(TaskRow::id))
                .flatMap(t -> billing.usages(t.authorizationId()).stream().filter(u -> "COMPLETE".equals(u.integrity()))
                        .reduce((a, b) -> b)
                        .map(u -> new LastUsage(u.uncachedInputTokens() == null ? null
                                : u.uncachedInputTokens() + (u.cacheReadTokens() == null ? 0 : u.cacheReadTokens()),
                                u.outputTokens(), u.cacheReadTokens(), u.createdAt())))
                .orElse(null);
        return new ContextEstimate(resolved.model().displayName(), window, reserve, estimated, ratio,
                "估算：按下一轮将带入的指令、已选资料与草稿字符数（约 2 字符／token，另加约 1200 token 的 Skill 与工具定义）计算；"
                        + "包含最近12条已完成对话（合计最多24000字）、当前方案、画布与音轨的有界业务上下文；"
                        + "图片像素、尚未转写音频和工具后续返回可能增加实际用量。容量为模型配置的声明值。",
                last, clock.instant());
    }
}
