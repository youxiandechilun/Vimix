package com.vimix.work.service;

import com.vimix.asset.model.AssetRows.AssetRow;
import com.vimix.asset.model.StorageRows.ObjectRow;
import com.vimix.asset.service.AssetService;
import com.vimix.asset.service.CapacityService.AssetType;
import com.vimix.asset.service.StorageService;
import com.vimix.common.web.BusinessException;
import com.vimix.common.web.ErrorCode;
import com.vimix.common.web.GeneratedId;
import com.vimix.common.web.PageResult;
import com.vimix.membership.model.MembershipRows.PlanVersionRow;
import com.vimix.membership.service.MembershipService;
import com.vimix.work.mapper.WorkMapper;
import com.vimix.work.model.WorkRows.GroupRow;
import com.vimix.work.model.WorkRows.WorkEventRow;
import com.vimix.work.model.WorkRows.WorkExtraRow;
import com.vimix.work.model.WorkRows.WorkRow;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.stream.Collectors;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * 最终作品：保存成功后才写 savedAt 并快照期限；自然到期进入恢复区（可下载、不可新创作引用）；
 * 主动延长／恢复按 max(原 expiresAt, 操作时刻＋当前权益天数) 或永久；移入素材库先建永久引用。
 */
@Service
public class WorkService {

    public static final int EXPIRING_DAYS = 3;

    /** 保存一份已持久化的最终结果。groupKey 为来源分组快照，不改变归属。 */
    public record SaveCommand(long userId, String workType, String title, ObjectRow persistentObject, String text,
            String groupKey, String groupName, Long creatorId, Long referenceVideoId, Long projectId, Long candidateId,
            boolean isDev) {
    }

    private final WorkMapper mapper;
    private final MembershipService membership;
    private final AssetService assets;
    private final StorageService storage;
    private final TransactionTemplate transactions;
    private final Clock clock;

    public WorkService(WorkMapper mapper, MembershipService membership, AssetService assets, StorageService storage,
            TransactionTemplate transactions, Clock clock) {
        this.mapper = mapper;
        this.membership = membership;
        this.assets = assets;
        this.storage = storage;
        this.transactions = transactions;
        this.clock = clock;
    }

    public WorkRow get(long userId, long id) {
        return mapper.find(userId, id).filter(w -> !"USER_DELETED".equals(w.status()))
                .orElseThrow(BusinessException::notFound);
    }

    /** 候选保存后临时文件即回收：候选卡片改用对应作品的文件预览（作品仍有效时）。 */
    public Optional<WorkRow> savedFromCandidate(long userId, long candidateId) {
        return mapper.findByCandidate(userId, candidateId)
                .filter(w -> List.of("ACTIVE", "PERMANENT", "RECOVERABLE").contains(w.status()));
    }

    public List<GroupRow> groups(long userId) {
        return mapper.groups(userId);
    }

    /** retention：ALL／LIMITED／PERMANENT／EXPIRING（3 天内到期）；sort：SAVED／EXPIRES／PURGE。 */
    public PageResult<WorkRow> list(long userId, boolean recovery, String groupKey, String type, String keyword,
            String retention, String sort, int page, int pageSize) {
        int size = PageResult.clampSize(pageSize);
        String kw = keyword == null || keyword.isBlank() ? null : keyword.strip();
        Instant expiringBefore = clock.instant().plus(Duration.ofDays(EXPIRING_DAYS));
        return new PageResult<>(mapper.list(userId, recovery, groupKey, type, kw, retention, expiringBefore, sort, size,
                PageResult.offset(page, size)), mapper.count(userId, recovery, groupKey, type, kw, retention,
                expiringBefore), Math.max(page, 1), size);
    }

    public Map<Long, WorkExtraRow> extras(long userId, List<WorkRow> rows) {
        if (rows.isEmpty()) {
            return Map.of();
        }
        return mapper.extras(userId, rows.stream().map(WorkRow::id).toList()).stream()
                .collect(Collectors.toMap(WorkExtraRow::id, e -> e));
    }

    public List<WorkEventRow> events(long userId, long id) {
        get(userId, id);
        return mapper.events(id);
    }

    /** 同一候选重复保存返回原作品，不刷新 savedAt 或期限。 */
    @Transactional
    public WorkRow save(SaveCommand cmd) {
        if (cmd.candidateId() != null) {
            var existing = mapper.findByCandidate(cmd.userId(), cmd.candidateId());
            if (existing.isPresent()) {
                return requireSavedVisible(existing.get());
            }
        }
        PlanVersionRow plan = membership.effective(cmd.userId()).plan();
        Instant savedAt = clock.instant();
        boolean permanent = plan.workPermanent();
        int retentionDays = plan.workRetentionDays() == null ? 7 : plan.workRetentionDays();
        Instant expiresAt = permanent ? null : savedAt.plus(Duration.ofDays(retentionDays));
        Instant purgeAt = permanent ? null : expiresAt.plus(Duration.ofDays(plan.recoveryDays()));
        WorkRow row = new WorkRow(0, cmd.userId(), cmd.workType(), truncate(cmd.title(), 100),
                cmd.persistentObject() == null ? null : cmd.persistentObject().id(), cmd.text(), cmd.groupKey(),
                truncate(cmd.groupName(), 100), cmd.creatorId(), cmd.referenceVideoId(), cmd.projectId(),
                cmd.candidateId(), savedAt, expiresAt, permanent, plan.recoveryDays(), purgeAt, plan.id(),
                permanent ? "PERMANENT" : "ACTIVE", null, 0, cmd.isDev());
        GeneratedId key = new GeneratedId();
        try {
            mapper.insert(key, row);
        } catch (DuplicateKeyException ex) {
            return requireSavedVisible(mapper.findByCandidate(cmd.userId(), cmd.candidateId()).orElseThrow());
        }
        mapper.insertEvent(key.value(), "SAVE", null, expiresAt, null, purgeAt, "user:" + cmd.userId(), savedAt);
        return get(cmd.userId(), key.value());
    }

    /** 有效作品主动延长或恢复区作品主动恢复，核当前权益。 */
    public WorkRow extendOrRecover(long userId, long id) {
        return transactions.execute(status -> {
            WorkRow work = lockOwned(userId, id);
            Instant now = clock.instant();
            switch (work.status()) {
                case "PERMANENT" -> {
                    return work;
                }
                case "ACTIVE", "RECOVERABLE" -> {
                    if ("RECOVERABLE".equals(work.status()) && work.purgeAt() != null && !now.isBefore(work.purgeAt())) {
                        throw new BusinessException(ErrorCode.WORK_RECOVERY_ENDED);
                    }
                }
                case "PURGE_PENDING" -> throw new BusinessException(ErrorCode.WORK_RECOVERY_ENDED);
                case "PURGED" -> throw new BusinessException(ErrorCode.WORK_PURGED);
                default -> throw new BusinessException(ErrorCode.CONFLICT, "该作品当前状态不能延长");
            }
            PlanVersionRow plan = membership.effective(userId).plan();
            boolean permanent = plan.workPermanent();
            int days = plan.workRetentionDays() == null ? 7 : plan.workRetentionDays();
            Instant candidate = now.plus(Duration.ofDays(days));
            Instant newExpires = permanent ? null : max(work.expiresAt(), candidate);
            int grace = Math.max(work.graceDays(), plan.recoveryDays());
            Instant newPurge = permanent ? null : max(work.purgeAt(), newExpires.plus(Duration.ofDays(grace)));
            String newStatus = permanent ? "PERMANENT" : "ACTIVE";
            if (mapper.updateRetention(id, work.version(), newExpires, permanent, grace, newPurge, newStatus) != 1) {
                throw new BusinessException(ErrorCode.CONFLICT);
            }
            mapper.insertEvent(id, "RECOVERABLE".equals(work.status()) ? "RECOVER" : "EXTEND", work.expiresAt(),
                    newExpires, work.purgeAt(), newPurge, "user:" + userId, now);
            return get(userId, id);
        });
    }

    /** 添加到永久素材库：复用已有素材，不改变作品状态或保留期限。 */
    public AssetRow moveToAssets(long userId, long id) {
        return transactions.execute(status -> {
            WorkRow work = lockOwned(userId, id);
            if (!List.of("ACTIVE", "PERMANENT", "RECOVERABLE").contains(work.status())) {
                throw new BusinessException(work.status().equals("PURGED") ? ErrorCode.WORK_PURGED
                        : ErrorCode.WORK_RECOVERY_ENDED);
            }
            if ("RECOVERABLE".equals(work.status()) && work.purgeAt() != null && !clock.instant().isBefore(work.purgeAt())) {
                throw new BusinessException(ErrorCode.WORK_RECOVERY_ENDED);
            }
            var existing = assets.findFromWork(userId, id);
            if (existing.isPresent()) return existing.get();
            ObjectRow object = work.objectId() == null ? null : storage.object(work.objectId());
            AssetType type = AssetType.valueOf(work.workType());
            AssetRow asset = assets.createFromWork(userId, type, work.title(), object, work.textContent(), id);
            if (mapper.updateStatus(id, work.version(), work.status(), asset.id()) != 1) {
                throw new BusinessException(ErrorCode.CONFLICT);
            }
            mapper.insertEvent(id, "MOVE", work.expiresAt(), work.expiresAt(), work.purgeAt(), work.purgeAt(), "user:" + userId, clock.instant());
            return asset;
        });
    }

    public void delete(long userId, long id) {
        WorkRow work = transactions.execute(status -> {
            WorkRow w = mapper.lock(id).filter(row -> row.userId() == userId).orElseThrow(BusinessException::notFound);
            // 两个页面同时删除同一作品，只有第一次记录事件和触发文件引用检查。
            if ("USER_DELETED".equals(w.status())) return null;
            if (mapper.updateStatus(id, w.version(), "USER_DELETED", null) != 1) {
                throw new BusinessException(ErrorCode.CONFLICT);
            }
            mapper.insertEvent(id, "DELETE", w.expiresAt(), null, w.purgeAt(), null, "user:" + userId, clock.instant());
            return w;
        });
        if (work != null && work.objectId() != null) {
            storage.deleteIfUnreferenced(work.objectId());
        }
    }

    private WorkRow requireSavedVisible(WorkRow work) {
        if ("USER_DELETED".equals(work.status())) {
            throw new BusinessException(ErrorCode.CONFLICT, "这份结果保存的作品已删除，不能再次保存同一候选");
        }
        return work;
    }

    /** 下载：有效、永久与恢复期内均可下载，不扣积分、不刷新期限。 */
    public String downloadUrl(long userId, long id) {
        WorkRow work = get(userId, id);
        requireDownloadable(work);
        return work.objectId() == null ? null : storage.signedUrl(work.objectId(), Duration.ofMinutes(30));
    }

    /** 新创作引用前调用：恢复区与已清理作品不可引用。 */
    public WorkRow requireUsableForCreation(long userId, long id) {
        WorkRow work = get(userId, id);
        switch (work.status()) {
            case "ACTIVE", "PERMANENT" -> {
                return work;
            }
            case "RECOVERABLE" -> throw new BusinessException(ErrorCode.WORK_RECOVERABLE);
            case "PURGED" -> throw new BusinessException(ErrorCode.WORK_PURGED);
            default -> throw new BusinessException(ErrorCode.WORK_RECOVERY_ENDED);
        }
    }

    private void requireDownloadable(WorkRow work) {
        if (!List.of("ACTIVE", "PERMANENT", "RECOVERABLE").contains(work.status())) {
            throw new BusinessException("PURGED".equals(work.status()) ? ErrorCode.WORK_PURGED : ErrorCode.WORK_RECOVERY_ENDED);
        }
    }

    private WorkRow lockOwned(long userId, long id) {
        WorkRow work = mapper.lock(id).filter(w -> w.userId() == userId).orElseThrow(BusinessException::notFound);
        if ("USER_DELETED".equals(work.status())) {
            throw BusinessException.notFound();
        }
        return work;
    }

    private static Instant max(Instant a, Instant b) {
        if (a == null) {
            return b;
        }
        return a.isAfter(b) ? a : b;
    }

    private static String truncate(String value, int max) {
        return value == null || value.length() <= max ? value : value.substring(0, max);
    }
}
