package com.vimix.analysis.service;

import com.vimix.agent.model.AgentModels.UnitResult;
import com.vimix.agent.service.AgentUnitService;
import com.vimix.agent.service.AgentUnitService.CompletionHandler;
import com.vimix.agent.service.AgentUnitService.StartRequest;
import com.vimix.common.web.BusinessException;
import com.vimix.common.web.ErrorCode;
import com.vimix.common.web.GeneratedId;
import com.vimix.credit.model.CreditModels;
import com.vimix.credit.model.CreditModels.AuthorizationRow;
import com.vimix.credit.service.BillingService;
import com.vimix.credit.service.BillingService.AuthorizationRequest;
import com.vimix.creator.mapper.ReferenceMapper;
import com.vimix.creator.model.CreatorRows.ReferenceRow;
import com.vimix.creator.service.CreatorService;
import com.vimix.creator.service.ReferenceService;
import com.vimix.modelcfg.model.ModelRows.Kind;
import com.vimix.modelcfg.service.ModelCatalogService;
import com.vimix.modelcfg.service.ModelCatalogService.Resolved;
import com.vimix.workbench.mapper.TaskMapper;
import com.vimix.workbench.model.WorkbenchRows.AgentUnitRow;
import com.vimix.workbench.model.WorkbenchRows.TaskRow;
import java.time.Clock;
import java.time.Instant;
import java.util.List;
import java.util.stream.Collectors;
import org.springframework.stereotype.Service;

/**
 * 主动发起的单视频分析与博主规则提炼：实际模型调用按本轮授权上限预占，按真实 usage 结算。
 * 浏览、收录与整理不会触发分析或扣积分。分析需要支持看图的文本路由。
 */
@Service
public class AnalysisTaskService implements CompletionHandler {

    public static final long DEFAULT_ANALYSIS_POINTS = 30;
    public static final long DEFAULT_DISTILL_POINTS = 30;

    private final ReferenceService references;
    private final ReferenceMapper referenceMapper;
    private final CreatorService creators;
    private final AnalysisService analyses;
    private final ModelCatalogService catalog;
    private final BillingService billing;
    private final AgentUnitService units;
    private final TaskMapper tasks;
    private final Clock clock;

    public AnalysisTaskService(ReferenceService references, ReferenceMapper referenceMapper, CreatorService creators,
            AnalysisService analyses, ModelCatalogService catalog, BillingService billing, AgentUnitService units,
            TaskMapper tasks, Clock clock) {
        this.references = references;
        this.referenceMapper = referenceMapper;
        this.creators = creators;
        this.analyses = analyses;
        this.catalog = catalog;
        this.billing = billing;
        this.units = units;
        this.tasks = tasks;
        this.clock = clock;
    }

    public TaskRow startAnalysis(long userId, long referenceId, Long modelId, Long maxPoints, String idempotencyKey) {
        ReferenceRow ref = references.get(userId, referenceId);
        String key = "analysis:" + referenceId + ":" + idempotencyKey;
        var existing = tasks.findByKey(userId, key);
        if (existing.isPresent()) {
            return existing.get();
        }
        if (ref.mediaObjectId() == null) {
            ref = references.fetchMedia(userId, referenceId);
        }
        Resolved resolved = catalog.resolve(userId, Kind.TEXT, modelId);
        if (!resolved.model().acceptsImages()) {
            throw new BusinessException(ErrorCode.CAPABILITY_UNSUPPORTED, "视频分析需要支持看图的文本模型");
        }
        long points = maxPoints == null ? DEFAULT_ANALYSIS_POINTS : Math.max(1, Math.min(maxPoints, 500));
        TaskRow task = createTask(userId, key, "ANALYSIS", referenceId, resolved, points);
        referenceMapper.updateAnalysisStatus(referenceId, "RUNNING");
        start(task, resolved, new StartRequest(userId, task, null, "ANALYSIS", referenceId, ref.creatorId(), null,
                resolved.model(), null, "参考视频ID：" + referenceId + "\n你负责拆解这条参考视频，按 Skill 要求输出带时间依据的分析并保存。",
                "请分析这条参考视频：「" + ref.title() + "」，作者：" + (ref.sourceAuthorName() == null ? "未知" : ref.sourceAuthorName())
                        + "。原发布文案：" + (ref.description() == null ? "（无）" : ref.description()),
                List.of(), List.of("vimix-video-analysis"),
                List.of("vimix_analysis_get", "vimix_media_evidence", "vimix_analysis_save"), 10), referenceId);
        return tasks.find(task.id()).orElseThrow();
    }

    public TaskRow startDistill(long userId, long creatorId, String seriesName, List<Long> analysisIds, Long modelId,
            Long maxPoints, String idempotencyKey) {
        var creator = creators.get(userId, creatorId);
        if (analysisIds == null || analysisIds.isEmpty()) {
            throw new BusinessException(ErrorCode.BAD_REQUEST, "请至少选择一条已分析的作品");
        }
        analysisIds.forEach(id -> analyses.get(userId, id));
        String key = "distill:" + creatorId + ":" + idempotencyKey;
        var existing = tasks.findByKey(userId, key);
        if (existing.isPresent()) {
            return existing.get();
        }
        Resolved resolved = catalog.resolve(userId, Kind.TEXT, modelId);
        long points = maxPoints == null ? DEFAULT_DISTILL_POINTS : Math.max(1, Math.min(maxPoints, 500));
        TaskRow task = createTask(userId, key, "DISTILL", null, resolved, points);
        String series = seriesName == null || seriesName.isBlank() ? "默认系列" : seriesName.trim();
        String ids = analysisIds.stream().map(String::valueOf).collect(Collectors.joining(","));
        start(task, resolved, new StartRequest(userId, task, null, "DISTILL", null, creatorId, null, resolved.model(), null,
                "博主ID：" + creatorId + "\n系列：" + series + "\n分析ID：" + ids
                        + "\n你负责基于所选样本分析整理该系列的创作规则草案并保存，样本少时标为初步。",
                "请为博主「" + creator.nickname() + "」的「" + series + "」系列整理创作规则，样本 " + analysisIds.size() + " 条。",
                List.of(), List.of("vimix-blogger-distillation"), List.of("vimix_analysis_get", "vimix_profile_save"), 8), null);
        return tasks.find(task.id()).orElseThrow();
    }

    @Override
    public boolean supports(String purpose) {
        return "ANALYSIS".equals(purpose) || "DISTILL".equals(purpose);
    }

    @Override
    public void complete(AgentUnitRow unit, TaskRow task, UnitResult result) {
        boolean saved = "ANALYSIS".equals(unit.purpose()) ? unit.savedAnalysisId() != null : unit.savedRuleVersionId() != null;
        boolean ok = "completed".equals(result.status()) && saved;
        if ("ANALYSIS".equals(unit.purpose()) && unit.referenceVideoId() != null) {
            referenceMapper.updateAnalysisStatus(unit.referenceVideoId(), saved ? "DONE"
                    : analyses.latest(unit.userId(), unit.referenceVideoId()) != null ? "DONE" : "FAILED");
        }
        tasks.updateStatus(task.id(), ok ? "SUCCEEDED" : "FAILED", ok ? null : "NOT_SAVED",
                ok ? null : (result.error() == null ? "模型未保存结果" : result.error()), clock.instant());
    }

    private TaskRow createTask(long userId, String key, String type, Long referenceId, Resolved resolved, long points) {
        AuthorizationRow auth = billing.authorize(new AuthorizationRequest(userId, key, type, null, null, null,
                resolved.model().id(), resolved.price().id(), points * CreditModels.MICRO, 0, 0, resolved.model().isDev()));
        Instant now = clock.instant();
        GeneratedId id = new GeneratedId();
        tasks.insert(id, new TaskRow(0, userId, null, null, type, "RUNNING", key, null, referenceId, auth.id(),
                resolved.model().id(), resolved.price().id(), null, null, null, null, null, null, resolved.model().isDev(),
                now, now), now);
        return tasks.find(id.value()).orElseThrow();
    }

    private void start(TaskRow task, Resolved resolved, StartRequest request, Long referenceId) {
        try {
            units.start(request);
        } catch (BusinessException ex) {
            billing.releaseUnused(task.authorizationId());
            tasks.updateStatus(task.id(), "FAILED", ex.code().name(), ex.getMessage(), clock.instant());
            if (referenceId != null) {
                referenceMapper.updateAnalysisStatus(referenceId, analyses.latest(task.userId(), referenceId) != null ? "DONE" : "NONE");
            }
            throw ex;
        }
    }

    public TaskRow task(long userId, long taskId) {
        return tasks.find(taskId).filter(t -> t.userId() == userId).orElseThrow(BusinessException::notFound);
    }

    public TaskRow latestAnalysisTask(long userId, long referenceId) {
        references.get(userId, referenceId);
        return tasks.latestAnalysis(referenceId).orElse(null);
    }
}
