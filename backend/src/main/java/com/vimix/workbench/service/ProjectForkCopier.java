package com.vimix.workbench.service;

import com.vimix.common.web.BusinessException;
import com.vimix.common.web.ErrorCode;
import com.vimix.common.web.GeneratedId;
import com.vimix.workbench.mapper.PlanMapper;
import com.vimix.workbench.mapper.ProjectConversationMapper;
import com.vimix.workbench.mapper.ProjectMapper;
import com.vimix.workbench.model.WorkbenchRows.MessageRow;
import com.vimix.workbench.model.WorkbenchRows.PlanRow;
import com.vimix.workbench.model.WorkbenchRows.ShotRow;
import java.time.Instant;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;
import org.springframework.stereotype.Component;
import tools.jackson.databind.json.JsonMapper;

/** 仅在分叉服务持有源项目锁和事务时使用；所有方案、镜头及消息生成新ID。 */
@Component
public class ProjectForkCopier {
    private final ProjectConversationMapper conversations;
    private final ProjectMapper projects;
    private final PlanMapper plans;
    private final JsonMapper json;

    public ProjectForkCopier(ProjectConversationMapper conversations, ProjectMapper projects, PlanMapper plans,
            JsonMapper json) {
        this.conversations = conversations;
        this.projects = projects;
        this.plans = plans;
        this.json = json;
    }

    public boolean hasPlans(long sourceId) { return plans.latest(sourceId).isPresent(); }

    public void copy(long sourceId, long targetId, Instant now) {
        conversations.copySelections(sourceId, targetId, now);
        conversations.copyElementBindings(sourceId, targetId, now);
        Map<Long, Long> planIds = copyPlans(sourceId, targetId, now);
        long afterId = 0;
        while (true) {
            List<MessageRow> messages = conversations.messagesToFork(sourceId, afterId);
            for (MessageRow message : messages) copyMessage(message, targetId, planIds);
            if (messages.size() < 200) break;
            afterId = messages.getLast().id();
        }
    }

    private Map<Long, Long> copyPlans(long sourceId, long targetId, Instant now) {
        Map<Long, Long> ids = new HashMap<>();
        int latestVersion = 0;
        for (PlanRow source : plans.versions(sourceId)) {
            latestVersion = Math.max(latestVersion, source.versionNo());
            GeneratedId target = new GeneratedId();
            plans.insert(target, new PlanRow(0, targetId, source.versionNo(), "DRAFT", source.title(), source.topic(),
                    source.scriptText(), source.voicePlan(), source.subtitlePlan(), source.keepNotes(), source.changeNotes(),
                    source.author(), source.isDev(), now, null), now);
            ids.put(source.id(), target.value());
            copyShots(source.id(), target.value());
        }
        conversations.supersedeForkHistory(targetId, latestVersion);
        return ids;
    }

    private void copyShots(long sourcePlanId, long targetPlanId) {
        List<ShotRow> shots = plans.shots(sourcePlanId);
        var assets = shots.isEmpty() ? Map.<Long, List<com.vimix.workbench.model.WorkbenchRows.ShotAssetRow>>of()
                : plans.shotAssets(shots.stream().map(ShotRow::id).toList()).stream()
                        .collect(Collectors.groupingBy(com.vimix.workbench.model.WorkbenchRows.ShotAssetRow::shotId));
        for (ShotRow shot : shots) {
            GeneratedId target = new GeneratedId();
            plans.insertShot(target, new ShotRow(0, targetPlanId, shot.shotNo(), shot.durationMs(), shot.visual(),
                    shot.copyText(), shot.subtitle(), shot.audioNote(), shot.generationMethod(), shot.prompt(),
                    shot.sourceRange(), shot.needsUpdate()));
            for (var asset : assets.getOrDefault(shot.id(), List.of())) {
                plans.insertShotAsset(target.value(), asset.assetId(), asset.role());
            }
        }
    }

    private void copyMessage(MessageRow source, long targetId, Map<Long, Long> planIds) {
        String kind = source.kind();
        String content = source.content();
        String payload = null;
        String status = "RUNNING".equals(source.status()) ? "DONE" : source.status();
        if ("PLAN".equals(kind)) {
            long original = planCardId(source);
            Long planId = planIds.get(original);
            if (planId == null) {
                throw new BusinessException(ErrorCode.CONFLICT, "原聊天的方案记录不完整，分叉未保存，请刷新后重试");
            }
            payload = json.writeValueAsString(new ChatService.PlanCard(planId));
            status = "DONE";
        } else if ("TASK".equals(kind)) {
            kind = "NOTICE";
            content = "原对话的生成任务保留在原对话中；分叉不会复制或重新执行该任务。";
            status = "DONE";
        }
        projects.insertMessage(new GeneratedId(), targetId, source.role(), kind, content, payload,
                null, status, source.createdAt());
    }

    private long planCardId(MessageRow message) {
        try {
            var node = json.readTree(message.payloadJson());
            if (node == null || !node.isObject() || !node.path("planVersionId").isIntegralNumber()
                    || !node.path("planVersionId").canConvertToLong()) {
                throw new IllegalArgumentException();
            }
            return node.path("planVersionId").asLong();
        } catch (RuntimeException ex) {
            throw new BusinessException(ErrorCode.CONFLICT, "原聊天的方案消息无法读取，分叉未保存，请刷新后重试");
        }
    }
}
