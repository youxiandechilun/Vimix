package com.vimix.analysis.service;

import com.vimix.agent.model.AgentModels.UnitResult;
import com.vimix.agent.service.AgentUnitService.CompletionHandler;
import com.vimix.agent.service.AgentUnitService.StartRequest;
import com.vimix.analysis.model.AnalysisExecutionError;
import com.vimix.common.web.BusinessException;
import com.vimix.common.web.ErrorCode;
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
    private final AnalysisSubmissionService submissions;
    private final AnalysisTaskRunner runner;
    private final TaskMapper tasks;
    private final Clock clock;

    public AnalysisTaskService(ReferenceService references, ReferenceMapper referenceMapper, CreatorService creators,
            AnalysisService analyses, ModelCatalogService catalog, AnalysisSubmissionService submissions, AnalysisTaskRunner runner,
            TaskMapper tasks, Clock clock) {
        this.references = references;
        this.referenceMapper = referenceMapper;
        this.creators = creators;
        this.analyses = analyses;
        this.catalog = catalog;
        this.submissions = submissions;
        this.runner = runner;
        this.tasks = tasks;
        this.clock = clock;
    }

    public TaskRow startAnalysis(long userId, long referenceId, Long modelId, Long maxPoints, String idempotencyKey) {
        ReferenceRow ref = references.get(userId, referenceId);
        String key = "analysis:" + referenceId + ":" + idempotencyKey;
        long points = maxPoints == null ? DEFAULT_ANALYSIS_POINTS : Math.max(1, Math.min(maxPoints, 500));
        var replay = submissions.replay(userId, key, modelId, points);
        if (replay.isPresent()) return replay.get();
        Resolved resolved = catalog.resolve(userId, Kind.TEXT, modelId);
        if (!resolved.model().acceptsImages()) {
            throw new BusinessException(ErrorCode.CAPABILITY_UNSUPPORTED, "视频分析需要支持看图的文本模型");
        }
        var submission = submissions.accept(userId, key, "ANALYSIS", referenceId, resolved, points);
        TaskRow task = submission.task();
        if (!submission.created()) return task;
        runner.dispatch(task, new StartRequest(userId, task, null, "ANALYSIS", referenceId, ref.creatorId(), null,
                resolved.model(), null, "参考视频ID：" + referenceId + "\n你负责拆解这条参考视频，按 Skill 要求输出带时间依据的分析并保存。",
                "请分析这条参考视频：「" + ref.title() + "」，作者：" + (ref.sourceAuthorName() == null ? "未知" : ref.sourceAuthorName())
                        + "。原发布文案：" + (ref.description() == null ? "（无）" : ref.description()),
                List.of(), List.of("vimix-video-analysis"),
                List.of("vimix_analysis_get", "vimix_media_evidence", "vimix_analysis_save"), 24));
        return task;
    }

    public TaskRow startDistill(long userId, long creatorId, String seriesName, List<Long> analysisIds, Long modelId,
            Long maxPoints, String idempotencyKey) {
        var creator = creators.get(userId, creatorId);
        if (analysisIds == null || analysisIds.isEmpty()) {
            throw new BusinessException(ErrorCode.BAD_REQUEST, "请至少选择一条已分析的作品");
        }
        long points = maxPoints == null ? DEFAULT_DISTILL_POINTS : Math.max(1, Math.min(maxPoints, 500));
        String series = seriesName == null || seriesName.isBlank() ? "默认系列" : seriesName.trim();
        var replay = submissions.replayDistill(userId, creatorId, idempotencyKey, series, analysisIds, modelId, points);
        if (replay.isPresent()) return replay.get();
        analysisIds.forEach(id -> analyses.getVisible(userId, id));
        Resolved resolved = catalog.resolve(userId, Kind.TEXT, modelId);
        var submission = submissions.acceptDistill(userId, creatorId, idempotencyKey, series, analysisIds, resolved, points);
        TaskRow task = submission.task();
        if (!submission.created()) return task;
        String ids = analysisIds.stream().map(String::valueOf).collect(Collectors.joining(","));
        runner.dispatch(task, new StartRequest(userId, task, null, "DISTILL", null, creatorId, null, resolved.model(), null,
                "博主ID：" + creatorId + "\n系列：" + series + "\n分析ID：" + ids
                        + "\n你负责基于所选样本分析整理该系列的创作规则草案并保存，样本少时标为初步。",
                "请为博主「" + creator.nickname() + "」的「" + series + "」系列整理创作规则，样本 " + analysisIds.size() + " 条。",
                List.of(), List.of("vimix-blogger-distillation"), List.of("vimix_analysis_get", "vimix_profile_save"), 8));
        return task;
    }

    public TaskRow startReferenceDistill(long userId, long referenceId, String seriesName, List<Long> analysisIds,
            Long modelId, Long maxPoints, String idempotencyKey) {
        var reference = references.get(userId, referenceId);
        if (analysisIds == null || analysisIds.size() != 1 || analysisIds.getFirst() == null) {
            throw new BusinessException(ErrorCode.BAD_REQUEST, "请选择该视频的一份分析报告提炼规则");
        }
        String series = seriesName == null || seriesName.isBlank() ? "单视频创作规则" : seriesName.trim();
        if (series.length() > 64) throw new BusinessException(ErrorCode.BAD_REQUEST, "规则名称不能超过64个字符");
        long points = maxPoints == null ? DEFAULT_DISTILL_POINTS : Math.max(1, Math.min(maxPoints, 500));
        var replay = submissions.replayReferenceDistill(userId, referenceId, idempotencyKey, series, analysisIds, modelId, points);
        if (replay.isPresent()) return replay.get();
        var sample = analyses.getVisible(userId, analysisIds.getFirst()).row();
        if (sample.referenceVideoId() != referenceId) {
            throw new BusinessException(ErrorCode.BAD_REQUEST, "请选择当前视频的分析报告，不能混用其他视频样本");
        }
        Resolved resolved = catalog.resolve(userId, Kind.TEXT, modelId);
        var submission = submissions.acceptReferenceDistill(userId, referenceId, idempotencyKey, series, analysisIds, resolved, points);
        TaskRow task = submission.task();
        if (!submission.created()) return task;
        runner.dispatch(task, new StartRequest(userId, task, null, "DISTILL", referenceId, null, null, resolved.model(), null,
                "参考视频ID：" + referenceId + "\n规则名称：" + series + "\n分析ID：" + sample.id()
                        + "\n这是独立的单视频规则提炼，不属于博主系列。仅基于指定分析版本整理可迁移的创作策略和表达方法，"
                        + "明确单视频样本和初步置信度，不推断博主稳定风格。保存时creatorId必须省略或为null，名称与分析ID保持上述值。",
                "请从参考视频「" + reference.title() + "」提炼「" + series + "」规则草案，供后续创作选择采用。",
                List.of(), List.of("vimix-blogger-distillation"), List.of("vimix_analysis_get", "vimix_profile_save"), 8));
        return task;
    }

    @Override
    public boolean supports(String purpose) {
        return "ANALYSIS".equals(purpose) || "DISTILL".equals(purpose);
    }

    @Override
    public void complete(AgentUnitRow unit, TaskRow task, UnitResult result) {
        boolean saved = "ANALYSIS".equals(unit.purpose()) ? unit.savedAnalysisId() != null : unit.savedRuleVersionId() != null;
        var completion = AnalysisExecutionError.completion(result.status(), saved, result.error());
        boolean ok = "SUCCEEDED".equals(completion.status());
        if ("ANALYSIS".equals(unit.purpose()) && unit.referenceVideoId() != null) {
            referenceMapper.updateAnalysisStatus(unit.referenceVideoId(), saved ? "DONE"
                    : analyses.latest(unit.userId(), unit.referenceVideoId()) != null ? "DONE" : "FAILED");
        }
        tasks.updateStatus(task.id(), completion.status(), completion.errorCode(), completion.errorMessage(), clock.instant());
        var steps = tasks.steps(task.id());
        for (int i = 0; i < steps.size(); i++) {
            boolean last = i == steps.size() - 1;
            tasks.updateStep(steps.get(i).id(), last ? completion.status() : "SUCCEEDED", null,
                    last ? completion.errorCode() : null, last ? completion.errorMessage() : null, clock.instant());
        }
        if (!steps.isEmpty()) tasks.updateProgress(task.id(), ok ? steps.size() : steps.size() - 1, steps.size(), clock.instant());
    }

    public TaskRow task(long userId, long taskId) {
        return tasks.find(taskId).filter(t -> t.userId() == userId).orElseThrow(BusinessException::notFound);
    }

    public TaskRow latestAnalysisTask(long userId, long referenceId) {
        references.get(userId, referenceId);
        return tasks.latestAnalysis(referenceId).orElse(null);
    }
}
