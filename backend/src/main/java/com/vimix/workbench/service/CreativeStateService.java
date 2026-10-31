package com.vimix.workbench.service;

import com.vimix.workbench.mapper.CreativeStateMapper;
import com.vimix.workbench.mapper.ProjectMapper;
import com.vimix.workbench.model.CreativeStateModels.*;
import com.vimix.workbench.model.WorkbenchRows.CandidateRow;
import java.time.Clock;
import java.util.List;
import com.vimix.common.web.BusinessException;
import com.vimix.common.web.ErrorCode;
import com.vimix.common.web.PageResult;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
public class CreativeStateService {
    private final ProjectService projects;
    private final ProjectMapper messages;
    private final CreativeStateMapper candidates;
    private final PlanService plans;
    private final CandidateMediaAccess media;
    private final ImageDesignService designs;
    private final Clock clock;

    public CreativeStateService(ProjectService projects, ProjectMapper messages, CreativeStateMapper candidates,
            PlanService plans, CandidateMediaAccess media, ImageDesignService designs, Clock clock) {
        this.projects = projects; this.messages = messages; this.candidates = candidates; this.plans = plans;
        this.media = media; this.designs = designs; this.clock = clock;
    }

    @Transactional(readOnly = true)
    public State get(long userId, long projectId) {
        projects.get(userId, projectId);
        var plan = plans.latest(projectId);
        List<CopyBlock> copies = copies(projectId, 100, 0);
        return new State(plan == null ? null : plans.detail(userId, plan.id()), copies,
                candidates.candidates(userId, projectId, 200, 0).stream().map(this::candidate).toList(), designs.list(userId, projectId),
                candidates.copyCount(projectId) > 100, candidates.candidateCount(userId, projectId) > 200, designs.count(userId, projectId) > 100);
    }

    @Transactional(readOnly = true)
    public History history(long userId, long projectId, String kind, int page, int pageSize) {
        return history(userId, projectId, kind, page, pageSize, false);
    }

    @Transactional(readOnly = true)
    public History history(long userId, long projectId, String kind, int page, int pageSize, boolean studio) {
        return history(userId,projectId,kind,page,pageSize,studio,false);
    }

    @Transactional(readOnly = true)
    public History history(long userId,long projectId,String kind,int page,int pageSize,boolean studio,boolean mediaOnly) {
        projects.get(userId, projectId);
        if (!List.of("CANDIDATE", "COPY", "DESIGN").contains(kind)) throw new BusinessException(ErrorCode.BAD_REQUEST, "创作记录分类无效");
        int current = Math.max(1, page), size = PageResult.clampSize(pageSize);
        if ((long) (current - 1) * size > Integer.MAX_VALUE) throw new BusinessException(ErrorCode.BAD_REQUEST, "页码超出范围");
        int offset = PageResult.offset(current, size);
        return switch (kind) {
            case "CANDIDATE" -> new History(kind, List.of(), (mediaOnly ? candidates.mediaCandidates(userId,projectId,size,offset) : studio ? candidates.studioCandidates(userId, projectId, size, offset)
                    : candidates.candidates(userId, projectId, size, offset)).stream().map(this::candidate).toList(), List.of(),
                    mediaOnly ? candidates.mediaCandidateCount(userId,projectId) : studio ? candidates.studioCandidateCount(userId, projectId) : candidates.candidateCount(userId, projectId), current, size);
            case "COPY" -> new History(kind, copies(projectId, size, offset), List.of(), List.of(), candidates.copyCount(projectId), current, size);
            default -> new History(kind, List.of(), List.of(), designs.page(userId, projectId, size, offset), designs.count(userId, projectId), current, size);
        };
    }

    private List<CopyBlock> copies(long projectId, int limit, int offset) {
        return candidates.copies(projectId, limit, offset).stream().map(m -> new CopyBlock(m.id(),
                m.content().length() > 30 ? m.content().substring(0, 30) + "…" : m.content(), m.content(), m.createdAt())).toList();
    }

    private CanvasCandidate candidate(CandidateProjection p) {
        CandidateRow c = new CandidateRow(p.id(), p.userId(), p.projectId(), p.taskId(), p.stepId(), p.shotNo(),
                p.kind(), p.title(), p.objectId(), p.textContent(), p.status(), p.selectedForCompose(), p.isDev(),
                p.generatedAt(), p.expiresAt());
        String status = "AVAILABLE".equals(c.status()) && !c.expiresAt().isAfter(clock.instant()) ? "EXPIRED" : c.status();
        var recovery = media.recovery(c);
        String preview = media.previewUrl(c);
        return new CanvasCandidate(c.id(), c.kind(), c.title(), status, p.taskStatus(), p.planVersionId(), p.shotId(),
                c.shotNo(), preview, "IMAGE".equals(c.kind()) ? preview : null, c.textContent(), c.generatedAt(),
                c.expiresAt(), c.selectedForCompose(), p.selectedForVideo() && preview != null,
                recovery.canRestore(), recovery.reason(), c.isDev());
    }
}
