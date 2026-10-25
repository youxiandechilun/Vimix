package com.vimix.workbench.service;

import com.vimix.asset.model.StorageRows.ObjectRow;
import com.vimix.common.web.BusinessException;
import com.vimix.common.web.ErrorCode;
import com.vimix.workbench.mapper.GenerationReviewMapper;
import com.vimix.workbench.mapper.TaskMapper;
import com.vimix.workbench.model.WorkbenchRows.CandidateRow;
import com.vimix.workbench.model.WorkbenchRows.ShotRow;
import java.time.Clock;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/** 审核图片、明确逐镜视频输入，并验证候选仍能使用。 */
@Service
public class GenerationReviewService {
    public record ImageSelection(long shotId, long candidateId) {}
    private final GenerationReviewMapper mapper;
    private final TaskMapper tasks;
    private final PlanService plans;
    private final CandidateMediaAccess media;
    private final Clock clock;

    public GenerationReviewService(GenerationReviewMapper mapper, TaskMapper tasks, PlanService plans,
            CandidateMediaAccess media, Clock clock) {
        this.mapper = mapper;
        this.tasks = tasks;
        this.plans = plans;
        this.media = media;
        this.clock = clock;
    }

    public Map<Long, Long> selected(long planId) {
        Map<Long, Long> selected = new LinkedHashMap<>();
        mapper.byPlan(planId).forEach(r -> selected.put(r.shotId(), r.candidateId()));
        return Map.copyOf(selected);
    }

    /** 仅接受确认表单列出的完整映射，不能用服务器最近结果补齐缺项。 */
    public Map<Long, Long> explicitSelections(List<ShotRow> shots, List<ImageSelection> selections) {
        if (selections == null || selections.size() != shots.size()) {
            throw new BusinessException(ErrorCode.BAD_REQUEST, "请逐镜确认用于生成视频的图片");
        }
        Map<Long, Long> result = new LinkedHashMap<>();
        for (ImageSelection selection : selections) {
            if (selection == null || selection.candidateId() <= 0 || result.putIfAbsent(selection.shotId(), selection.candidateId()) != null
                    || shots.stream().noneMatch(s -> s.id() == selection.shotId())) {
                throw new BusinessException(ErrorCode.BAD_REQUEST, "图片确认列表无效，请重新选择");
            }
        }
        return Map.copyOf(result);
    }

    public ObjectRow validate(long userId, long planId, long shotId, long candidateId) {
        mapper.lockCandidate(userId, candidateId).orElseThrow(BusinessException::notFound);
        CandidateRow candidate = tasks.candidate(userId, candidateId).orElseThrow(BusinessException::notFound);
        if (candidate.stepId() == null) throw new BusinessException(ErrorCode.BAD_REQUEST, "图片没有关联具体镜头");
        var task = tasks.find(candidate.taskId()).orElseThrow(BusinessException::notFound);
        var step = tasks.steps(task.id()).stream().filter(s -> s.id() == candidate.stepId()).findFirst()
                .orElseThrow(BusinessException::notFound);
        if (!"IMAGE".equals(candidate.kind()) || task.userId() != userId || task.planVersionId() == null || task.planVersionId() != planId
                || step.shotId() == null || step.shotId() != shotId) {
            throw new BusinessException(ErrorCode.BAD_REQUEST, "所选图片不属于当前方案的这个镜头");
        }
        return media.resolve(userId, candidateId);
    }

    @Transactional
    public void select(long userId, long candidateId, boolean selected) {
        CandidateRow candidate = tasks.candidate(userId, candidateId).orElseThrow(BusinessException::notFound);
        if (candidate.stepId() == null) throw new BusinessException(ErrorCode.BAD_REQUEST, "图片没有关联具体镜头");
        var task = tasks.find(candidate.taskId()).orElseThrow(BusinessException::notFound);
        if (task.planVersionId() == null) throw new BusinessException(ErrorCode.BAD_REQUEST, "该图片没有关联方案");
        var detail = plans.detail(userId, task.planVersionId());
        if (selected && !"VIDEO".equals(detail.plan().outputKind())) {
            throw new BusinessException(ErrorCode.BAD_REQUEST, "海报和商品宣传图不能直接选作视频首帧，请先保存为图片素材再加入视频方案");
        }
        var step = tasks.steps(task.id()).stream().filter(s -> s.id() == candidate.stepId()).findFirst()
                .orElseThrow(BusinessException::notFound);
        if (step.shotId() == null || !"IMAGE".equals(candidate.kind())) {
            throw new BusinessException(ErrorCode.BAD_REQUEST, "请选择具体镜头的生成图片");
        }
        if (selected) {
            validate(userId, detail.plan().id(), step.shotId(), candidateId);
            mapper.select(step.shotId(), candidateId, clock.instant());
        } else {
            mapper.unselect(step.shotId(), candidateId);
        }
    }
}
