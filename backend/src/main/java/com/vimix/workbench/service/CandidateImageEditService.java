package com.vimix.workbench.service;

import com.vimix.common.web.BusinessException;
import com.vimix.common.web.ErrorCode;
import com.vimix.common.auth.Tokens;
import com.vimix.workbench.mapper.GenerationInputMapper;
import com.vimix.workbench.mapper.TaskMapper;
import com.vimix.workbench.model.WorkbenchRows.ShotRow;
import com.vimix.workbench.model.WorkbenchRows.TaskRow;
import com.vimix.workbench.service.GenerationPlanner.Quote;
import com.vimix.workbench.service.GenerationService.ConfirmRequest;
import com.vimix.workbench.service.PlanService.PlanDetail;
import java.util.List;
import org.springframework.stereotype.Service;

/** 针对已有图片的新编辑任务；不覆盖原图，不授权或提交视频。 */
@Service
public class CandidateImageEditService {
    public record EditContext(long candidateId, long planVersionId, long shotId, String prompt) {}
    public record QuoteRequest(String prompt, Long imageModelId, List<Long> referenceAssetIds) {
        public QuoteRequest(String prompt, Long imageModelId) { this(prompt, imageModelId, List.of()); }
    }
    public record RedoRequest(String prompt, String idempotencyKey, Long expectedTotalMicro, Long imageModelId,
            List<Long> referenceAssetIds) {
        public RedoRequest(String prompt, String idempotencyKey, Long expectedTotalMicro, Long imageModelId) {
            this(prompt, idempotencyKey, expectedTotalMicro, imageModelId, List.of());
        }
    }
    private record Source(PlanDetail plan, ShotRow shot, long stepId) {}

    private final TaskMapper tasks;
    private final PlanService plans;
    private final GenerationReviewService review;
    private final GenerationInputMapper inputs;
    private final GenerationPlanner planner;
    private final GenerationService generation;

    public CandidateImageEditService(TaskMapper tasks, PlanService plans, GenerationReviewService review,
            GenerationInputMapper inputs, GenerationPlanner planner, GenerationService generation) {
        this.tasks = tasks; this.plans = plans; this.review = review; this.inputs = inputs;
        this.planner = planner; this.generation = generation;
    }

    public EditContext context(long userId, long candidateId) {
        Source source = source(userId, candidateId);
        String prompt = inputs.find(source.stepId()).map(r -> r.prompt()).orElse(source.shot().prompt());
        return new EditContext(candidateId, source.plan().plan().id(), source.shot().id(), prompt);
    }

    public Quote quote(long userId, long candidateId, QuoteRequest request) {
        Source source = source(userId, candidateId);
        return planner.imageEditQuote(userId, source.plan(), source.shot(), candidateId, prompt(request.prompt()),
                request.imageModelId(), request.referenceAssetIds());
    }

    public TaskRow redo(long userId, long candidateId, RedoRequest request) {
        if (request.idempotencyKey() == null || request.idempotencyKey().isBlank() || request.idempotencyKey().length() > 80) {
            throw new BusinessException(ErrorCode.BAD_REQUEST, "缺少有效提交标识");
        }
        // 在检查候选期限前恢复已受理任务，网络重投不会因用户随后丢弃原图而失去结果。
        var candidate = tasks.candidate(userId, candidateId).orElseThrow(BusinessException::notFound);
        var sourceTask = tasks.find(candidate.taskId()).orElseThrow(BusinessException::notFound);
        if (sourceTask.userId() != userId || sourceTask.planVersionId() == null || !"IMAGE".equals(candidate.kind())) {
            throw new BusinessException(ErrorCode.BAD_REQUEST, "图片没有关联可编辑方案");
        }
        String scopedKey = Tokens.sha256("image-edit:" + candidateId + ":" + request.idempotencyKey());
        TaskRow existing = generation.imageEditSubmission(userId, sourceTask.planVersionId(), scopedKey);
        if (existing != null) return existing;
        Source source = source(userId, candidateId);
        Quote quote = planner.imageEditQuote(userId, source.plan(), source.shot(), candidateId,
                prompt(request.prompt()), request.imageModelId(), request.referenceAssetIds());
        return generation.submitImageEdit(userId, source.plan().plan(), quote,
                new ConfirmRequest(scopedKey, request.imageModelId(), null, request.expectedTotalMicro(), "IMAGES", List.of()));
    }

    private Source source(long userId, long candidateId) {
        var candidate = tasks.candidate(userId, candidateId).orElseThrow(BusinessException::notFound);
        if (candidate.stepId() == null) throw new BusinessException(ErrorCode.BAD_REQUEST, "图片没有关联具体镜头");
        var task = tasks.find(candidate.taskId()).orElseThrow(BusinessException::notFound);
        if (task.planVersionId() == null) throw new BusinessException(ErrorCode.BAD_REQUEST, "这张图片没有关联可编辑方案");
        var plan = plans.detail(userId, task.planVersionId());
        var step = tasks.steps(task.id()).stream().filter(s -> s.id() == candidate.stepId()).findFirst()
                .orElseThrow(BusinessException::notFound);
        var shot = plan.shots().stream().filter(s -> step.shotId() != null && s.id() == step.shotId()).findFirst()
                .orElseThrow(BusinessException::notFound);
        review.validate(userId, plan.plan().id(), shot.id(), candidateId);
        return new Source(plan, shot, step.id());
    }

    private static String prompt(String value) {
        if (value == null || value.isBlank() || value.length() > 4000) {
            throw new BusinessException(ErrorCode.BAD_REQUEST, "请输入 1—4000 字的图片修改要求");
        }
        return value.trim();
    }
}
