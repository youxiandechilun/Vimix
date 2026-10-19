package com.vimix.asset.service;

import com.vimix.asset.mapper.CapacityMapper;
import com.vimix.common.web.BusinessException;
import com.vimix.common.web.ErrorCode;
import com.vimix.membership.model.MembershipRows.PlanVersionRow;
import com.vimix.membership.service.MembershipService;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

/**
 * 会员容量核验：超额只限制新增（含移入）与博主全量同步，不删除已有内容。
 * 并发新增时锁定用户行后核验，避免同一用户的批量上传透支。
 */
@Service
public class CapacityService {

    public enum AssetType { IMAGE, VIDEO, AUDIO, TEXT }

    public record Usage(int creators, int creatorLimit, int images, int imageLimit, int videos, int videoLimit,
            int audios, int audioLimit, int texts, int textLimit, long storageBytes, long storageLimit,
            boolean creatorOver, boolean assetOver) {
    }

    private final CapacityMapper mapper;
    private final MembershipService membershipService;

    public CapacityService(CapacityMapper mapper, MembershipService membershipService) {
        this.mapper = mapper;
        this.membershipService = membershipService;
    }

    public Usage usage(long userId) {
        PlanVersionRow plan = membershipService.effective(userId).plan();
        int creators = mapper.creatorCount(userId);
        int images = mapper.assetCount(userId, "IMAGE");
        int videos = mapper.assetCount(userId, "VIDEO");
        int audios = mapper.assetCount(userId, "AUDIO");
        int texts = mapper.assetCount(userId, "TEXT");
        long bytes = mapper.storageBytes(userId);
        boolean assetOver = images > plan.assetImageLimit() || videos > plan.assetVideoLimit()
                || audios > plan.assetAudioLimit() || texts > plan.assetTextLimit() || bytes > plan.storageBytes();
        return new Usage(creators, plan.creatorLimit(), images, plan.assetImageLimit(), videos, plan.assetVideoLimit(),
                audios, plan.assetAudioLimit(), texts, plan.assetTextLimit(), bytes, plan.storageBytes(),
                creators > plan.creatorLimit(), assetOver);
    }

    public PlanVersionRow plan(long userId) {
        return membershipService.effective(userId).plan();
    }

    /** 新增博主前核验；已有博主超额时仍可读，只阻止新增。 */
    @Transactional(propagation = Propagation.MANDATORY)
    public void requireCreatorSlot(long userId) {
        requireExistingUser(userId);
        PlanVersionRow plan = plan(userId);
        if (mapper.creatorCount(userId) >= plan.creatorLimit()) {
            throw new BusinessException(ErrorCode.CAPACITY_EXCEEDED,
                    "博主数量已达当前上限 " + plan.creatorLimit() + " 位，可移出部分博主或升级会员");
        }
    }

    /** 博主数超过上限时暂停全量同步。 */
    public boolean creatorsOverLimit(long userId) {
        return mapper.creatorCount(userId) > plan(userId).creatorLimit();
    }

    /** 新增素材（上传或作品移入）前核验数量、单文件大小、时长和总空间。 */
    @Transactional(propagation = Propagation.MANDATORY)
    public void requireAssetSlot(long userId, AssetType type, long sizeBytes, Long durationMs, boolean newPhysicalFile) {
        requireExistingUser(userId);
        PlanVersionRow plan = plan(userId);
        int count = mapper.assetCount(userId, type.name()) + mapper.uploadingCount(userId, type.name());
        int limit = switch (type) {
            case IMAGE -> plan.assetImageLimit();
            case VIDEO -> plan.assetVideoLimit();
            case AUDIO -> plan.assetAudioLimit();
            case TEXT -> plan.assetTextLimit();
        };
        if (count >= limit) {
            throw new BusinessException(ErrorCode.CAPACITY_EXCEEDED, label(type) + "素材数量已达当前上限 " + limit);
        }
        long maxBytes = switch (type) {
            case IMAGE -> plan.maxImageBytes();
            case VIDEO -> plan.maxVideoBytes();
            case AUDIO -> plan.maxAudioBytes();
            case TEXT -> 2L * 1024 * 1024;
        };
        if (sizeBytes > maxBytes) {
            throw new BusinessException(ErrorCode.FILE_REJECTED, "单个" + label(type) + "文件超过当前允许大小");
        }
        Integer maxSeconds = type == AssetType.VIDEO ? Integer.valueOf(plan.maxVideoSeconds())
                : type == AssetType.AUDIO ? Integer.valueOf(plan.maxAudioSeconds()) : null;
        if (maxSeconds != null && durationMs != null && durationMs > maxSeconds * 1000L) {
            throw new BusinessException(ErrorCode.FILE_REJECTED, label(type) + "时长超过当前允许的 " + maxSeconds + " 秒");
        }
        long used = mapper.storageBytes(userId) + mapper.uploadingBytes(userId);
        if (newPhysicalFile && used + sizeBytes > plan.storageBytes()) {
            throw new BusinessException(ErrorCode.CAPACITY_EXCEEDED, "素材空间不足，可删除部分素材或升级会员");
        }
    }

    public void requireStorageWithinLimit(long userId) {
        if (mapper.storageBytes(userId) > plan(userId).storageBytes()) {
            throw new BusinessException(ErrorCode.CAPACITY_EXCEEDED, "素材空间已超出当前上限，暂不能移入");
        }
    }

    public long maxBytes(long userId, AssetType type) {
        PlanVersionRow plan = plan(userId);
        return switch (type) {
            case IMAGE -> plan.maxImageBytes();
            case VIDEO -> plan.maxVideoBytes();
            case AUDIO -> plan.maxAudioBytes();
            case TEXT -> 2L * 1024 * 1024;
        };
    }

    private void requireExistingUser(long userId) {
        if (mapper.lockUser(userId) == null) {
            throw new BusinessException(ErrorCode.NOT_FOUND, "用户已不存在，无法新增内容");
        }
    }

    public static String label(AssetType type) {
        return switch (type) {
            case IMAGE -> "图片";
            case VIDEO -> "视频";
            case AUDIO -> "音频";
            case TEXT -> "文本";
        };
    }
}
