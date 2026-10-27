package com.vimix.work.service;

import com.vimix.asset.service.StorageService;
import com.vimix.common.web.BusinessException;
import com.vimix.common.web.ErrorCode;
import com.vimix.common.web.PageResult;
import com.vimix.work.mapper.WorkCandidateMapper;
import com.vimix.work.mapper.WorkCandidateMapper.PendingRow;
import com.vimix.workbench.service.CandidateMediaAccess;
import com.vimix.workbench.service.CandidateService;
import com.vimix.workbench.mapper.CandidateUsageMapper;
import java.time.Clock;
import java.time.Instant;
import java.util.List;
import org.springframework.stereotype.Service;

@Service
public class WorkCandidateService {
    public record PendingView(long id, long projectId, String projectTitle, String kind, String title,
            Integer shotNo, String previewUrl, String textContent, Instant generatedAt, Instant expiresAt,
            boolean isDev, boolean studio, boolean canSave, String unavailableReason, boolean canDiscard, String discardUnavailableReason) { }

    private final WorkCandidateMapper mapper;
    private final CandidateMediaAccess media;
    private final StorageService storage;
    private final Clock clock;
    private final CandidateUsageMapper usage;

    public WorkCandidateService(WorkCandidateMapper mapper, CandidateMediaAccess media, StorageService storage, Clock clock,
            CandidateUsageMapper usage) {
        this.mapper = mapper; this.media = media; this.storage = storage; this.clock = clock;
        this.usage = usage;
    }

    public PageResult<PendingView> list(long userId, String group, String type, String keyword, int page, int pageSize) {
        String kind = clean(type);
        if (kind != null && !List.of("IMAGE", "VIDEO", "AUDIO", "TEXT").contains(kind)) {
            throw new BusinessException(ErrorCode.BAD_REQUEST, "不支持的结果类型");
        }
        int size = PageResult.clampSize(pageSize);
        String groupKey = clean(group), search = clean(keyword);
        Instant now = clock.instant();
        var rows = mapper.list(userId, groupKey, kind, search, now, size, PageResult.offset(page, size));
        return new PageResult<>(rows.stream().map(this::view).toList(),
                mapper.count(userId, groupKey, kind, search, now), Math.max(1, page), size);
    }

    private PendingView view(PendingRow row) {
        String url = null, reason = null;
        if (!"TEXT".equals(row.kind())) {
            try { url = storage.signedUrl(media.resolve(row.userId(), row.id()).id()); }
            catch (BusinessException ex) { reason = ex.getMessage(); }
        }
        boolean inUse = row.objectId() != null && usage.inUse(row.userId(), row.objectId());
        return new PendingView(row.id(), row.projectId(), row.projectTitle(), row.kind(), row.title(), row.shotNo(),
                url, row.textContent(), row.generatedAt(), row.expiresAt(), row.isDev(), row.studio(), reason == null, reason,
                !inUse, inUse ? CandidateService.IN_USE_MESSAGE : null);
    }

    private static String clean(String value) { return value == null || value.isBlank() ? null : value.strip(); }
}
