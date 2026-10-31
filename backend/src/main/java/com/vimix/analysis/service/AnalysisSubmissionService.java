package com.vimix.analysis.service;

import com.vimix.analysis.mapper.AnalysisSubmissionMapper;
import com.vimix.common.auth.Tokens;
import com.vimix.common.web.BusinessException;
import com.vimix.common.web.ErrorCode;
import com.vimix.common.web.GeneratedId;
import com.vimix.credit.model.CreditModels;
import com.vimix.credit.service.BillingService;
import com.vimix.credit.service.BillingService.AuthorizationRequest;
import com.vimix.creator.mapper.ReferenceMapper;
import com.vimix.modelcfg.service.ModelCatalogService.Resolved;
import com.vimix.workbench.mapper.TaskMapper;
import com.vimix.workbench.model.WorkbenchRows.TaskRow;
import com.vimix.workbench.service.TaskCreationService;
import java.time.Clock;
import java.util.List;
import java.util.Optional;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionTemplate;

/** 接收任务只做数据库检查、预占和持久化；不在事务中获取媒体或调用宿主。 */
@Service
public class AnalysisSubmissionService {
    public record Submission(TaskRow task, boolean created) { }

    private final AnalysisSubmissionMapper submissions;
    private final ReferenceMapper references;
    private final TaskMapper tasks;
    private final TaskCreationService taskCreation;
    private final BillingService billing;
    private final Clock clock;
    private final TransactionTemplate transactions;

    public AnalysisSubmissionService(AnalysisSubmissionMapper submissions, ReferenceMapper references,
            TaskMapper tasks, BillingService billing, Clock clock, PlatformTransactionManager manager,
            TaskCreationService taskCreation) {
        this.submissions = submissions;
        this.references = references;
        this.tasks = tasks;
        this.taskCreation = taskCreation;
        this.billing = billing;
        this.clock = clock;
        this.transactions = new TransactionTemplate(manager);
        this.transactions.setIsolationLevel(TransactionDefinition.ISOLATION_READ_COMMITTED);
    }

    public Submission accept(long userId, String key, String type, long resourceId, Resolved resolved, long points) {
        return accept(userId, key, type, resourceId, resolved, points, null, null, false);
    }

    /** 已接收的同一次提交回放原快照，即使目录中的模型随后被停用。 */
    public Optional<TaskRow> replay(long userId, String key, Long explicitModelId, long points) {
        var existing = tasks.findByKey(userId, key);
        existing.ifPresent(task -> validateReplay(task, explicitModelId, points));
        return existing;
    }

    public Submission acceptDistill(long userId, long creatorId, String clientKey, String seriesName,
            List<Long> analysisIds, Resolved resolved, long points) {
        String prefix = "distill:" + creatorId + ":" + Tokens.sha256(clientKey).substring(0, 32) + ":";
        String content = seriesName + "\n" + analysisIds.stream().sorted().distinct().map(String::valueOf)
                .collect(java.util.stream.Collectors.joining(","));
        String key = prefix + Tokens.sha256(content).substring(0, 32);
        return accept(userId, key, "DISTILL", creatorId, resolved, points, prefix, "distill:" + creatorId + ":" + clientKey, false);
    }

    public Submission acceptReferenceDistill(long userId, long videoId, String clientKey, String seriesName,
            List<Long> analysisIds, Resolved resolved, long points) {
        String prefix = referenceDistillPrefix(videoId, clientKey);
        String key = prefix + distillContentHash(seriesName, analysisIds);
        return accept(userId, key, "DISTILL", videoId, resolved, points, prefix, null, true);
    }

    public Optional<TaskRow> replayReferenceDistill(long userId, long videoId, String clientKey, String seriesName,
            List<Long> analysisIds, Long modelId, long points) {
        String prefix = referenceDistillPrefix(videoId, clientKey);
        String key = prefix + distillContentHash(seriesName, analysisIds);
        var existing = submissions.distillByClientKey(userId, prefix);
        existing.ifPresent(task -> {
            validateReplay(task, modelId, points);
            if (!key.equals(task.idempotencyKey())) {
                throw new BusinessException(ErrorCode.CONFLICT, "相同提交标识的规则名称或样本不同，请核实原请求");
            }
        });
        return existing;
    }

    private static String referenceDistillPrefix(long videoId, String clientKey) {
        return "distill:reference:" + videoId + ":" + Tokens.sha256(clientKey).substring(0, 32) + ":";
    }

    public static String distillContentHash(String seriesName, List<Long> analysisIds) {
        String content = seriesName + "\n" + analysisIds.stream().sorted().distinct().map(String::valueOf)
                .collect(java.util.stream.Collectors.joining(","));
        return Tokens.sha256(content).substring(0, 32);
    }

    /** 已接收的样本可以退出目录，原请求仍须返回原任务；新提交随后再检查报告可见性。 */
    public Optional<TaskRow> replayDistill(long userId, long creatorId, String clientKey, String seriesName,
            List<Long> analysisIds, Long modelId, long points) {
        String prefix = "distill:" + creatorId + ":" + Tokens.sha256(clientKey).substring(0, 32) + ":";
        String content = seriesName + "\n" + analysisIds.stream().sorted().distinct().map(String::valueOf)
                .collect(java.util.stream.Collectors.joining(","));
        String key = prefix + Tokens.sha256(content).substring(0, 32);
        var existing = submissions.distillByClientKey(userId, prefix);
        if (existing.isEmpty()) existing = tasks.findByKey(userId, "distill:" + creatorId + ":" + clientKey);
        existing.ifPresent(task -> {
            validateReplay(task, modelId, points);
            if (task.idempotencyKey().startsWith(prefix) && !key.equals(task.idempotencyKey())) {
                throw new BusinessException(ErrorCode.CONFLICT, "相同提交标识的系列或样本不同，请重新确认");
            }
        });
        return existing;
    }

    private Submission accept(long userId, String key, String type, long resourceId, Resolved resolved, long points,
            String distillPrefix, String legacyKey, boolean referenceDistill) {
        Submission result = transactions.execute(ignored -> {
            if ("ANALYSIS".equals(type) || referenceDistill) {
                submissions.lockReference(userId, resourceId).orElseThrow(BusinessException::notFound);
            } else {
                submissions.lockCreator(userId, resourceId).orElseThrow(BusinessException::notFound);
            }
            var existing = distillPrefix == null ? tasks.findByKey(userId, key)
                    : submissions.distillByClientKey(userId, distillPrefix);
            if (existing.isEmpty() && legacyKey != null) existing = tasks.findByKey(userId, legacyKey);
            if (existing.isPresent()) {
                validateReplay(existing.get(), resolved, points);
                if (distillPrefix != null && existing.get().idempotencyKey().startsWith(distillPrefix)
                        && !key.equals(existing.get().idempotencyKey())) {
                    throw new BusinessException(ErrorCode.CONFLICT, "相同提交标识的系列或样本不同，请重新确认");
                }
                return new Submission(existing.get(), false);
            }
            if ("ANALYSIS".equals(type)) {
                var active = tasks.activeAnalysis(userId, resourceId);
                if (active.isPresent()) {
                    throw new BusinessException(ErrorCode.CONFLICT, "该视频已有分析任务，请到任务列表查看进度");
                }
            }
            var authorization = billing.authorize(new AuthorizationRequest(userId, key, type, null, null, null,
                    resolved.model().id(), resolved.price().id(), points * CreditModels.MICRO, 0, 0,
                    resolved.model().isDev()));
            var now = clock.instant();
            GeneratedId id = new GeneratedId();
            boolean analysis = "ANALYSIS".equals(type);
            Long referenceId = analysis || referenceDistill ? resourceId : null;
            taskCreation.create(id, new TaskRow(0, userId, null, null, type, "QUEUED", key, null, referenceId,
                    authorization.id(), resolved.model().id(), resolved.price().id(), 0, analysis ? 3 : 2,
                    null, null, null, null, resolved.model().isDev(), now, now), now);
            List<String> steps = analysis ? List.of("MEDIA_FETCH", "MODEL_START", "ANALYSIS")
                    : List.of("MODEL_START", "DISTILL");
            for (int i = 0; i < steps.size(); i++) {
                tasks.insertStep(new GeneratedId(), id.value(), i + 1, steps.get(i), null, null);
            }
            if (analysis) references.updateAnalysisStatus(referenceId, "RUNNING");
            return new Submission(tasks.find(id.value()).orElseThrow(), true);
        });
        if (result == null) throw new IllegalStateException("分析任务提交未返回结果");
        return result;
    }

    private void validateReplay(TaskRow task, Resolved resolved, long points) {
        validateReplay(task, resolved.model().id(), points);
    }

    private void validateReplay(TaskRow task, Long explicitModelId, long points) {
        if (task.modelConfigId() == null || explicitModelId != null && !task.modelConfigId().equals(explicitModelId)
                || billing.authorization(task.authorizationId()).maxMicro() != points * CreditModels.MICRO) {
            throw new BusinessException(ErrorCode.AUTHORIZATION_CHANGED, "相同提交标识的模型或授权上限不同，请重新确认");
        }
    }
}
