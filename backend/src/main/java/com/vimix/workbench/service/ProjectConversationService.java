package com.vimix.workbench.service;

import com.vimix.common.web.BusinessException;
import com.vimix.common.web.ErrorCode;
import com.vimix.common.web.GeneratedId;
import com.vimix.common.web.PageResult;
import com.vimix.workbench.mapper.ProjectConversationMapper;
import com.vimix.workbench.mapper.ProjectMapper;
import com.vimix.workbench.model.ProjectConversationModels.ArchivedChat;
import com.vimix.workbench.model.ProjectConversationModels.ArchiveState;
import com.vimix.workbench.model.WorkbenchRows.ProjectRow;
import java.time.Clock;
import java.util.UUID;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/** 聊天归档只改变列表收纳；分叉事务不启动模型或复制执行、授权与临时结果。 */
@Service
public class ProjectConversationService {
    private final ProjectConversationMapper mapper;
    private final ProjectMapper projects;
    private final ProjectForkCopier copier;
    private final Clock clock;

    public ProjectConversationService(ProjectConversationMapper mapper, ProjectMapper projects, ProjectForkCopier copier,
            Clock clock) {
        this.mapper = mapper;
        this.projects = projects;
        this.copier = copier;
        this.clock = clock;
    }

    @Transactional(readOnly = true)
    public PageResult<ArchivedChat> archived(long userId, int page, int pageSize) {
        int current = Math.max(1, page);
        int size = PageResult.clampSize(pageSize);
        if ((long) (current - 1) * size > Integer.MAX_VALUE) {
            throw new BusinessException(ErrorCode.BAD_REQUEST, "页码超出可查询范围");
        }
        return new PageResult<>(mapper.archived(userId, size, PageResult.offset(current, size)),
                mapper.archivedCount(userId), current, size);
    }

    @Transactional
    public ArchiveState archive(long userId, long id, boolean archived) {
        ownedLocked(userId, id);
        if (archived) mapper.addArchive(userId, id, clock.instant());
        else if (mapper.removeArchive(userId, id) == 1) projects.touch(id, clock.instant());
        return mapper.archive(userId, id).map(row -> new ArchiveState(id, true, row.archivedAt()))
                .orElse(new ArchiveState(id, false, null));
    }

    @Transactional
    public ProjectRow fork(long userId, long sourceId, String idempotencyKey) {
        String key = uuid(idempotencyKey);
        var now = clock.instant();
        mapper.claimFork(userId, key, sourceId, now);
        var request = mapper.lockFork(userId, key).orElseThrow();
        if (request.sourceProjectId() != sourceId) {
            throw new BusinessException(ErrorCode.CONFLICT, "同一分叉请求不能用于不同聊天，请重新操作");
        }
        if (request.targetProjectId() != null) {
            return projects.find(userId, request.targetProjectId()).orElseThrow(BusinessException::notFound);
        }
        ProjectRow source = ownedLocked(userId, sourceId);
        if (!"WORKBENCH".equals(source.workspace())) {
            throw new BusinessException(ErrorCode.BAD_REQUEST, "创作空间项目不能作为工作台聊天分叉");
        }
        if (mapper.hasActiveChat(sourceId)) {
            throw new BusinessException(ErrorCode.CONFLICT, "当前回复尚未结束，请等待回复完成后再分叉对话");
        }
        GeneratedId target = new GeneratedId();
        mapper.insertForkProject(target, source, forkTitle(source.title()), copier.hasPlans(sourceId) ? "PLAN_READY" : "DRAFT", now);
        copier.copy(sourceId, target.value(), now);
        if (mapper.completeFork(userId, key, target.value()) != 1) {
            throw new BusinessException(ErrorCode.CONFLICT, "分叉请求状态已变化，请刷新后重试");
        }
        return projects.find(userId, target.value()).orElseThrow(BusinessException::notFound);
    }

    private ProjectRow ownedLocked(long userId, long id) {
        return projects.lock(id).filter(row -> row.userId() == userId).orElseThrow(BusinessException::notFound);
    }

    private static String uuid(String value) {
        try {
            UUID parsed = UUID.fromString(value == null ? "" : value);
            if (!parsed.toString().equalsIgnoreCase(value)) throw new IllegalArgumentException();
            return parsed.toString();
        } catch (IllegalArgumentException ex) {
            throw new BusinessException(ErrorCode.BAD_REQUEST, "分叉请求需要有效的 UUID 幂等标识");
        }
    }

    private static String forkTitle(String title) {
        String suffix = " · 分叉";
        return title.substring(0, Math.min(title.length(), 100 - suffix.length())) + suffix;
    }
}
