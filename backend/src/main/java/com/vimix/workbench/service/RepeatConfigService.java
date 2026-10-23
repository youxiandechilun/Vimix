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
 * 方案保存后若报价在上限内、能力与素材满足则自动提交；否则在原会话暂停并说明原因。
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

    /** Agent 新保存方案后调用：仅在用户已开启时尝试；任何超出配置的情况暂停并返回原因。 */
    public void maybeAutoGenerate(long userId, long projectId, long planId) {
        String noticeKey = "auto-plan-paused:" + planId;
        if (generation.submission(userId, planId, "auto-" + planId) != null
                || mapper.messageByClientId(projectId, noticeKey).isPresent()) return;
        RepeatConfigRow config = find(projectId);
        if (config == null || !config.enabled()) {
            return;
        }
        String reason;
        try {
            Quote quote = generation.quote(userId, planId, config.imageModelId(), config.videoModelId());
            if (!quote.blockers().isEmpty()) {
                reason = "素材或模型能力不满足：" + String.join("；", quote.blockers());
            } else if (quote.totalMicro() > config.maxMicro()) {
                reason = "预计消耗 " + quote.totalMicro() / CreditModels.MICRO + " 积分，超过已设上限 "
                        + config.maxMicro() / CreditModels.MICRO + " 积分";
            } else {
                generation.confirm(userId, planId, new ConfirmRequest("auto-" + planId, config.imageModelId(),
                        config.videoModelId(), quote.totalMicro()));
                return;
            }
        } catch (BusinessException ex) {
            reason = ex.getMessage();
        }
        mapper.insertNoticeOnce(projectId, noticeKey, "已暂停直接出片：" + reason + "。请确认后手动开始。", clock.instant());
    }
}
