package com.vimix.workbench.service;

import com.vimix.asset.model.StorageRows.ObjectRow;
import com.vimix.asset.model.StorageRows.Scope;
import com.vimix.asset.service.StorageService;
import com.vimix.common.config.VimixProperties;
import com.vimix.common.web.BusinessException;
import com.vimix.common.web.ErrorCode;
import com.vimix.common.web.GeneratedId;
import com.vimix.creator.service.CreatorService;
import com.vimix.creator.service.ReferenceService;
import com.vimix.work.model.WorkRows.WorkRow;
import com.vimix.work.service.WorkService;
import com.vimix.work.service.WorkService.SaveCommand;
import com.vimix.workbench.mapper.ProjectMapper;
import com.vimix.workbench.mapper.GenerationReviewMapper;
import com.vimix.workbench.mapper.CandidateUsageMapper;
import com.vimix.workbench.mapper.TaskMapper;
import com.vimix.workbench.model.WorkbenchRows.CandidateRow;
import com.vimix.workbench.model.WorkbenchRows.PlanRow;
import com.vimix.workbench.model.WorkbenchRows.ProjectRow;
import java.time.Clock;
import java.time.Instant;
import java.util.List;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * 临时候选：选中参与合成不续期、不入库；明确保存才进入作品库（先持久化成功再记 savedAt）；
 * 丢弃后在原保留期内可找回，不续期；到期自动清理无依赖文件。
 */
@Service
public class CandidateService {

    public record Group(String key, String name, Long creatorId, Long referenceVideoId) {
    }

    private final TaskMapper tasks;
    private final ProjectMapper projectMapper;
    private final ProjectService projects;
    private final PlanService plans;
    private final CreatorService creators;
    private final ReferenceService references;
    private final WorkService works;
    private final StorageService storage;
    private final VimixProperties properties;
    private final Clock clock;
    private final CandidateMediaAccess media;
    private final GenerationReviewMapper review;
    private final CandidateUsageMapper usage;

    public static final String IN_USE_MESSAGE = "这个结果正在被生成任务使用，请等待任务结束后再丢弃";

    public CandidateService(TaskMapper tasks, ProjectMapper projectMapper, ProjectService projects, PlanService plans,
            CreatorService creators, ReferenceService references, WorkService works, StorageService storage,
            VimixProperties properties, Clock clock, CandidateMediaAccess media, GenerationReviewMapper review,
            CandidateUsageMapper usage) {
        this.tasks = tasks;
        this.projectMapper = projectMapper;
        this.projects = projects;
        this.plans = plans;
        this.creators = creators;
        this.references = references;
        this.works = works;
        this.storage = storage;
        this.properties = properties;
        this.clock = clock;
        this.media = media;
        this.review = review;
        this.usage = usage;
    }

    public CandidateRow get(long userId, long id) {
        return tasks.candidate(userId, id).orElseThrow(BusinessException::notFound);
    }

    @Transactional
    public CandidateRow discard(long userId, long id) {
        usage.lockOwnerProjects(userId);
        CandidateRow c = tasks.lockCandidate(userId, id).orElseThrow(BusinessException::notFound);
        if ("AVAILABLE".equals(c.status()) || "PENDING".equals(c.status())) {
            if (c.objectId() != null && usage.inUse(userId, c.objectId())) {
                throw new BusinessException(ErrorCode.CONFLICT, IN_USE_MESSAGE);
            }
            if (tasks.discardCandidate(userId, id, c.status()) != 1) throw new BusinessException(ErrorCode.CONFLICT);
            review.clearCandidate(id);
        }
        return get(userId, id);
    }

    /** 在原始截止时刻之前找回；不恢复选中状态、不续期，也不创建任何计费记录。 */
    @Transactional
    public CandidateRow restore(long userId, long id) {
        CandidateRow c = tasks.lockCandidate(userId, id).orElseThrow(BusinessException::notFound);
        if ("AVAILABLE".equals(c.status())) {
            media.resolve(userId, id);
            return c;
        }
        var recovery = media.recovery(c);
        if (!recovery.canRestore()) throw new BusinessException(ErrorCode.CANDIDATE_EXPIRED,
                recovery.reason() == null ? "当前候选状态不能找回" : recovery.reason());
        if (tasks.restoreCandidate(userId, id, clock.instant()) != 1) {
            CandidateRow current = tasks.lockCandidate(userId, id).orElseThrow(BusinessException::notFound);
            if ("AVAILABLE".equals(current.status())) {
                media.resolve(userId, id);
                return current;
            }
            throw new BusinessException(ErrorCode.CONFLICT, "候选状态或保留期限已变化，请刷新后重试");
        }
        return get(userId, id);
    }

    /** 选定本镜参与合成：同镜其他候选取消选中；不改变 24 小时期限。 */
    public CandidateRow selectForCompose(long userId, long id, boolean selected) {
        CandidateRow c = requireAvailable(userId, id);
        if (!"VIDEO".equals(c.kind()) || c.shotNo() == null) {
            throw new BusinessException(ErrorCode.BAD_REQUEST, "只有镜头视频可选入合成");
        }
        tasks.selectCandidate(id, selected);
        if (selected) {
            tasks.unselectSiblings(c.projectId(), c.shotNo(), id);
        }
        return get(userId, id);
    }

    /** 明确保存为最终作品：复制到永久存储成功后才写作品记录；同一候选重复保存返回原作品。 */
    public WorkRow saveAsWork(long userId, long id) {
        CandidateRow c = get(userId, id);
        if ("SAVED".equals(c.status())) {
            return works.save(new SaveCommand(userId, c.kind(), c.title(), null, null, "", "", null, null, c.projectId(),
                    media.savedSource(userId, c.id()), c.isDev()));
        }
        c = requireAvailable(userId, id);
        ObjectRow persistent = c.objectId() == null ? null : storage.copyTo(media.resolve(userId, id), Scope.PERSISTENT);
        ProjectRow project = projects.get(userId, c.projectId());
        Group group = group(userId, project);
        WorkRow work = works.save(new SaveCommand(userId, c.kind(), titleFor(project, c), persistent, c.textContent(),
                group.key(), group.name(), group.creatorId(), group.referenceVideoId(), project.id(), c.id(), c.isDev()));
        if (tasks.transitionCandidate(id, "AVAILABLE", "SAVED") == 1) {
            if (c.objectId() != null) {
                storage.deleteIfUnreferenced(c.objectId());
            }
            var sourceTask = tasks.find(c.taskId()).orElse(null);
            if (sourceTask == null || sourceTask.planVersionId() == null || !plans.isStudio(sourceTask.planVersionId())) notice(project.id(), work);
        }
        return work;
    }

    /** 最终文案保存：方案文案作为文本作品进入作品库。 */
    public WorkRow saveScriptAsWork(long userId, long planId) {
        PlanRow plan = plans.detail(userId, planId).plan();
        ProjectRow project = projects.get(userId, plan.projectId());
        Group group = group(userId, project);
        WorkRow work = works.save(new SaveCommand(userId, "TEXT", plan.title() + " · 文案", null, plan.scriptText(),
                group.key(), group.name(), group.creatorId(), group.referenceVideoId(), project.id(), null, plan.isDev()));
        if (!plans.isStudio(planId)) notice(project.id(), work);
        return work;
    }

    /** 在原会话追加“已保存”提示，链接到作品库（全文／大尺寸由用户主动打开）。 */
    private void notice(long projectId, WorkRow work) {
        String type = switch (work.workType()) {
            case "IMAGE" -> "图片";
            case "VIDEO" -> "视频";
            case "AUDIO" -> "音频";
            default -> "文案";
        };
        projectMapper.insertMessage(new GeneratedId(), projectId, "AGENT", "NOTICE",
                work.sourceGroupName() + " / " + type + " / " + work.title() + "（作品ID：" + work.id() + "）", null, null,
                "DONE", clock.instant());
    }

    /** 合成结果作为新的临时候选写入（由合成任务调用）。 */
    public CandidateRow addComposed(long userId, long projectId, long taskId, ObjectRow object, boolean isDev) {
        Instant now = clock.instant();
        GeneratedId key = new GeneratedId();
        tasks.insertCandidate(key, new CandidateRow(0, userId, projectId, taskId, null, null, "VIDEO", "合成成片.mp4",
                object.id(), null, "AVAILABLE", false, isDev, now, now.plusSeconds(properties.candidateTtlHours() * 3600L)));
        return get(userId, key.value());
    }

    public List<CandidateRow> selectedForCompose(long projectId) {
        return tasks.selectedForCompose(projectId, clock.instant());
    }

    /** 作品来源分组快照：已添加博主 → 博主；仅单视频 → 原作者快照；否则未归属。不强迫添加博主。 */
    public Group group(long userId, ProjectRow project) {
        if (project.creatorId() != null) {
            var creator = creators.get(userId, project.creatorId());
            return new Group("creator:" + creator.id(), creator.nickname(), creator.id(), project.referenceVideoId());
        }
        if (project.referenceVideoId() != null) {
            var ref = references.get(userId, project.referenceVideoId());
            if (ref.creatorId() != null) {
                var creator = creators.get(userId, ref.creatorId());
                return new Group("creator:" + creator.id(), creator.nickname(), creator.id(), ref.id());
            }
            if (ref.sourceAuthorUid() != null) {
                return new Group("author:" + ref.sourceAuthorUid(), ref.sourceAuthorName() == null ? "未知作者"
                        : ref.sourceAuthorName(), null, ref.id());
            }
        }
        return new Group("unassigned", "未归属", null, project.referenceVideoId());
    }

    @Scheduled(fixedDelay = 300_000L, initialDelay = 60_000L)
    public void expireCandidates() {
        for (CandidateRow c : tasks.expired(clock.instant(), 200)) {
            if (tasks.transitionCandidate(c.id(), c.status(), "EXPIRED") == 1 && c.objectId() != null) {
                storage.deleteIfUnreferenced(c.objectId());
            }
        }
    }

    private CandidateRow requireAvailable(long userId, long id) {
        CandidateRow c = get(userId, id);
        if (!"AVAILABLE".equals(c.status()) || !c.expiresAt().isAfter(clock.instant())) {
            throw new BusinessException(ErrorCode.CANDIDATE_EXPIRED);
        }
        return c;
    }

    private static String titleFor(ProjectRow project, CandidateRow c) {
        String base = project.title() == null ? "作品" : project.title();
        return c.shotNo() == null ? base : base + " · 镜头" + c.shotNo();
    }
}
