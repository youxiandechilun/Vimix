package com.vimix.workbench.service;

import com.vimix.agent.model.AgentModels.InlineSkill;
import com.vimix.agent.model.AgentModels.UnitImage;
import com.vimix.agent.model.AgentModels.UnitResult;
import com.vimix.agent.service.AgentUnitService;
import com.vimix.agent.service.AgentUnitService.CompletionHandler;
import com.vimix.agent.service.AgentUnitService.StartRequest;
import com.vimix.asset.model.AssetRows.AssetListRow;
import com.vimix.asset.service.AssetService;
import com.vimix.asset.service.StorageService;
import com.vimix.common.web.BusinessException;
import com.vimix.common.web.ErrorCode;
import com.vimix.common.web.GeneratedId;
import com.vimix.credit.model.CreditModels;
import com.vimix.credit.model.CreditModels.AuthorizationRow;
import com.vimix.credit.service.BillingService;
import com.vimix.credit.service.BillingService.AuthorizationRequest;
import com.vimix.modelcfg.model.ModelRows.Kind;
import com.vimix.modelcfg.service.ModelCatalogService;
import com.vimix.modelcfg.service.ModelCatalogService.Resolved;
import com.vimix.workbench.mapper.ProjectMapper;
import com.vimix.workbench.mapper.TaskMapper;
import com.vimix.workbench.model.WorkbenchRows.AgentUnitRow;
import com.vimix.workbench.model.WorkbenchRows.ProjectRow;
import com.vimix.workbench.model.WorkbenchRows.TaskRow;
import java.io.IOException;
import java.nio.file.Files;
import java.time.Clock;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Base64;
import java.util.List;
import org.springframework.context.annotation.Lazy;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;
import tools.jackson.databind.json.JsonMapper;

/**
 * 工作台对话：每条发送都是一个新的授权计费单元（展示的本轮上限即授权），在原会话追加用户与 Agent 消息。
 * 余额不足时不创建消息，客户端保留草稿并展示缺口；运行中继续发送不改写已运行任务快照。
 */
@Service
public class ChatService implements CompletionHandler {

    public static final long DEFAULT_TURN_POINTS = 20;
    private static final long MAX_IMAGE_BYTES = 5L * 1024 * 1024;

    public record SendRequest(String text, String clientMessageId, Long textModelId, String reasoningEffort,
            Long maxPoints) {
    }

    public record PlanCard(long planVersionId) {
    }

    private final ProjectService projects;
    private final ProjectBriefService briefs;
    private final ProjectMapper projectMapper;
    private final TaskMapper tasks;
    private final ModelCatalogService catalog;
    private final BillingService billing;
    private final AgentUnitService units;
    private final AssetService assets;
    private final StorageService storage;
    private final TransactionTemplate transactions;
    private final RepeatConfigService repeatConfigs;
    private final JsonMapper json;
    private final Clock clock;

    public ChatService(ProjectService projects, ProjectBriefService briefs, ProjectMapper projectMapper, TaskMapper tasks, ModelCatalogService catalog,
            BillingService billing, AgentUnitService units, AssetService assets, StorageService storage,
            TransactionTemplate transactions, @Lazy RepeatConfigService repeatConfigs, JsonMapper json, Clock clock) {
        this.projects = projects;
        this.briefs = briefs;
        this.projectMapper = projectMapper;
        this.tasks = tasks;
        this.catalog = catalog;
        this.billing = billing;
        this.units = units;
        this.assets = assets;
        this.storage = storage;
        this.transactions = transactions;
        this.repeatConfigs = repeatConfigs;
        this.json = json;
        this.clock = clock;
    }

    public void send(long userId, long projectId, SendRequest req) {
        ProjectRow project = projects.get(userId, projectId);
        String text = req.text() == null ? "" : req.text().trim();
        if (text.isEmpty() || text.length() > 8000) {
            throw new BusinessException(ErrorCode.BAD_REQUEST, "消息需为 1—8000 个字符");
        }
        if (req.clientMessageId() == null || req.clientMessageId().isBlank() || req.clientMessageId().length() > 64) {
            throw new BusinessException(ErrorCode.BAD_REQUEST, "缺少消息幂等标识");
        }
        if (projectMapper.messageByClientId(projectId, req.clientMessageId()).isPresent()) {
            return;
        }
        Resolved resolved = catalog.resolve(userId, Kind.TEXT, req.textModelId());
        String effort = req.reasoningEffort();
        if (effort != null && !resolved.model().efforts().contains(effort)) {
            throw new BusinessException(ErrorCode.CAPABILITY_UNSUPPORTED, "当前模型不支持所选思考强度");
        }
        long points = req.maxPoints() == null ? DEFAULT_TURN_POINTS : Math.max(1, Math.min(req.maxPoints(), 500));
        AuthorizationRow auth = billing.authorize(new AuthorizationRequest(userId, "chat:" + projectId + ":"
                + req.clientMessageId(), "CHAT", projectId, null, null, resolved.model().id(), resolved.price().id(),
                points * CreditModels.MICRO, 0, 0, resolved.model().isDev()));
        Instant now = clock.instant();
        record Created(long agentMessageId, TaskRow task) {
        }
        Created created = transactions.execute(status -> {
            GeneratedId userMessage = new GeneratedId();
            projectMapper.insertMessage(userMessage, projectId, "USER", "TEXT", text, null, req.clientMessageId(), "DONE", now);
            GeneratedId agentMessage = new GeneratedId();
            projectMapper.insertMessage(agentMessage, projectId, "AGENT", "TEXT", "", null, null, "RUNNING", now);
            GeneratedId taskKey = new GeneratedId();
            tasks.insert(taskKey, new TaskRow(0, userId, projectId, agentMessage.value(), "CHAT", "RUNNING",
                    "chat:" + projectId + ":" + req.clientMessageId(), null, project.referenceVideoId(), auth.id(),
                    resolved.model().id(), resolved.price().id(), null, null, null, null, null, null,
                    resolved.model().isDev(), now, now), now);
            projectMapper.updateDraft(userId, projectId, null);
            projectMapper.updateTextModel(userId, projectId, req.textModelId(), effort);
            projects.touch(projectId);
            return new Created(agentMessage.value(), tasks.find(taskKey.value()).orElseThrow());
        });
        try {
            InlineSkill ruleSkill = briefs.ruleSkill(userId, projectId);
            units.start(new StartRequest(userId, created.task(), projectId, "CHAT", null, project.creatorId(),
                    created.agentMessageId(), resolved.model(), effort, instructions(project, ruleSkill), text,
                    images(userId, projectId, resolved.model().acceptsImages()), List.of("vimix-reference-recreation"),
                    ruleSkill == null ? List.of() : List.of(ruleSkill), List.of("vimix_project_get", "vimix_plan_save", "vimix_analysis_get"), 12));
        } catch (BusinessException ex) {
            billing.releaseUnused(auth.id());
            tasks.updateStatus(created.task().id(), "FAILED", ex.code().name(), ex.getMessage(), clock.instant());
            projectMapper.updateMessage(created.agentMessageId(), "未能开始：" + ex.getMessage(), "FAILED", null);
        }
    }

    @Override
    public boolean supports(String purpose) {
        return "CHAT".equals(purpose);
    }

    @Override
    public void complete(AgentUnitRow unit, TaskRow task, UnitResult result) {
        boolean ok = "completed".equals(result.status());
        String content = result.finalText() == null || result.finalText().isBlank()
                ? (ok ? "（本轮没有文字回复）" : "本轮未完成：" + (result.error() == null ? "模型调用失败" : result.error()))
                : result.finalText();
        transactions.executeWithoutResult(status -> {
            if (unit.agentMessageId() != null) {
                projectMapper.updateMessage(unit.agentMessageId(), content, ok ? "DONE" : "FAILED", null);
            }
            if (unit.savedPlanId() != null && unit.projectId() != null) {
                projectMapper.insertMessage(new GeneratedId(), unit.projectId(), "AGENT", "PLAN", "文案与分镜已准备好",
                        json.writeValueAsString(new PlanCard(unit.savedPlanId())), null, "DONE", clock.instant());
                projectMapper.updateStatus(unit.projectId(), "PLAN_READY", clock.instant());
            }
            String taskStatus = ok ? "SUCCEEDED" : "cancelled".equals(result.status()) ? "CANCELLED" : "FAILED";
            tasks.updateStatus(task.id(), taskStatus, ok ? null : "UNIT_" + result.status().toUpperCase(),
                    ok ? null : result.error(), clock.instant());
        });
    }

    @Override
    public void afterComplete(AgentUnitRow unit, UnitResult result) {
        if ("completed".equals(result.status()) && unit.savedPlanId() != null && unit.projectId() != null) {
            repeatConfigs.maybeAutoGenerate(unit.userId(), unit.projectId(), unit.savedPlanId());
        }
    }

    /** 已选图片素材作为真实图像输入（仅当模型声明支持看图且单图不超过 5 MiB）。 */
    private List<UnitImage> images(long userId, long projectId, boolean acceptsImages) {
        if (!acceptsImages) {
            return List.of();
        }
        List<Long> ids = projects.selections(userId, projectId).stream().filter(s -> "ASSET".equals(s.itemType()))
                .map(s -> s.itemId()).toList();
        List<UnitImage> images = new ArrayList<>();
        for (AssetListRow asset : assets.byIds(userId, ids)) {
            if (!"IMAGE".equals(asset.assetType()) || asset.objectId() == null || images.size() >= 4
                    || asset.sizeBytes() == null || asset.sizeBytes() > MAX_IMAGE_BYTES) {
                continue;
            }
            var object = storage.object(asset.objectId());
            try {
                images.add(new UnitImage(asset.name(), object.mimeType(),
                        Base64.getEncoder().encodeToString(Files.readAllBytes(storage.path(object)))));
            } catch (IOException ignored) {
                // 文件不可用时不附图，Agent 通过项目资料得知素材名称
            }
        }
        return images;
    }

    static String instructions(ProjectRow project, InlineSkill ruleSkill) {
        String mode = "REFERENCE".equals(project.mode())
                ? "参考视频复刻" + switch (project.replaceMode()) {
                    case "PERSON" -> "（人物替换）";
                    case "PRODUCT" -> "（商品替换）";
                    case "BOTH" -> "（人物与商品同时替换）";
                    default -> "";
                }
                : "同风格创作";
        return "你是 Vimix 的创作助手，帮助用户基于抖音参考博主风格或具体参考视频准备可编辑的拍摄方案。\n"
                + "当前模式：" + mode + "。\n"
                + (ruleSkill == null ? "" : "项目已选用博主创作规则 Skill「" + ruleSkill.name() + "」：准备方案前先用 skill_load"
                        + " 加载它，按其中的策略、表达结构与视听方法组织方案；规则只约束风格，不是用户商品或人物事实。\n")
                + "用户需要方案、脚本或分镜时：先用 vimix_project_get 读取项目资料，再用 vimix_plan_save 保存方案。"
                + "保存后简要说明方案要点、待补素材与需要确认的地方。\n"
                + "不要声称已经开始生成、已经扣费或已经保存到作品库；生成必须由用户在界面确认。\n"
                + "用户只是闲聊或提问时直接回答，不要保存方案。回复使用简体中文，简洁清楚。";
    }
}
