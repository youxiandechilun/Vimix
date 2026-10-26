package com.vimix.workbench.service;

import com.vimix.common.web.BusinessException;
import com.vimix.common.web.ErrorCode;
import com.vimix.credit.model.CreditModels;
import com.vimix.modelcfg.model.ModelRows.Kind;
import com.vimix.modelcfg.service.ModelCatalogService;
import com.vimix.workbench.mapper.ProjectMapper;
import com.vimix.workbench.model.WorkbenchRows.RepeatConfigRow;
import com.vimix.workbench.service.GenerationPlanner.Quote;
import com.vimix.workbench.service.GenerationService.ConfirmRequest;
import java.time.Clock;
import org.springframework.context.annotation.Lazy;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * 重复任务“按此配置直接出片”：只能由用户主动开启，并明确模型、积分上限与暂停条件。
 * 配置仅保留历史查询；生成必须经过方案、图片两个用户确认步骤。
 */
@Service
public class RepeatConfigService {

    public record RepeatRequest(boolean enabled, Long planVersionId, Long imageModelId, Long videoModelId,
            Long maxPoints, Boolean pauseOnMissingAsset, Boolean pauseOnCapabilityChange) {
    }

    private final ProjectMapper mapper;
    private final ProjectService projects;
    private final PlanService plans;
    private final GenerationService generation;
    private final Clock clock;
    private final ModelCatalogService catalog;

    public RepeatConfigService(ProjectMapper mapper, ProjectService projects, PlanService plans,
            @Lazy GenerationService generation, Clock clock, ModelCatalogService catalog) {
        this.mapper = mapper;
        this.projects = projects;
        this.plans = plans;
        this.generation = generation;
        this.clock = clock;
        this.catalog = catalog;
    }

    public RepeatConfigRow find(long projectId) {
        return mapper.repeatConfig(projectId).orElse(null);
    }

    public RepeatConfigRow get(long userId, long projectId) {
        projects.get(userId, projectId);
        return find(projectId);
    }

    @Transactional
    public RepeatConfigRow save(long userId, long projectId, RepeatRequest r) {
        projects.get(userId, projectId);
        if (r.enabled()) {
            throw new BusinessException(ErrorCode.BAD_REQUEST, "请在每个方案中一次确认模型和完整费用后自动成片，尚未启用跨方案长期付费授权");
        }
        Long planId = r.planVersionId();
        if (planId == null) {
            var latest = plans.latest(projectId);
            if (latest == null) {
                throw new BusinessException(ErrorCode.BAD_REQUEST, "请先保存一版方案，再配置直接出片");
            }
            planId = latest.id();
        }
        plans.detail(userId, planId);
        if (r.imageModelId() != null) catalog.lockSelection(r.imageModelId(), Kind.IMAGE);
        if (r.videoModelId() != null) catalog.lockSelection(r.videoModelId(), Kind.VIDEO);
        long points = r.maxPoints() == null ? 100 : Math.max(1, Math.min(r.maxPoints(), 100_000));
        mapper.upsertRepeatConfig(new RepeatConfigRow(projectId, r.enabled(), planId, r.imageModelId(), r.videoModelId(),
                points * CreditModels.MICRO, !Boolean.FALSE.equals(r.pauseOnMissingAsset()),
                !Boolean.FALSE.equals(r.pauseOnCapabilityChange()), null), clock.instant());
        return find(projectId);
    }

    /** 旧自动出片配置同样暂停，不因历史开启状态跳过用户审核。 */
    public void maybeAutoGenerate(long userId, long projectId, long planId) {
        String noticeKey = "auto-plan-paused:" + planId;
        if (generation.submission(userId, planId, "auto-" + planId) != null
                || mapper.messageByClientId(projectId, noticeKey).isPresent()) return;
        RepeatConfigRow config = find(projectId);
        if (config == null || !config.enabled()) {
            return;
        }
        mapper.insertNoticeOnce(projectId, noticeKey, "方案已准备好，确认模型和完整费用后将自动生成首帧、视频并拼接成片。", clock.instant());
    }
}
