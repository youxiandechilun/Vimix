package com.vimix.membership.model;

import java.time.Instant;

public final class MembershipRows {

    private MembershipRows() {
    }

    /** 套餐版本连同套餐名称、等级；购买与保存时快照此版本。 */
    public record PlanVersionRow(long id, long planId, String planCode, String planName, int levelRank, boolean isBase,
            String badgeColor, int versionNo, long priceMinor, String currency, int periodDays, int creatorLimit,
            int assetImageLimit, int assetVideoLimit, int assetAudioLimit, int assetTextLimit, long maxImageBytes,
            long maxVideoBytes, long maxAudioBytes, int maxVideoSeconds, int maxAudioSeconds, long storageBytes,
            Integer workRetentionDays, boolean workPermanent, int recoveryDays, long cycleGrantMicro,
            boolean purchasable, boolean enabled) {
    }

    public record EntitlementRow(long id, long userId, long planVersionId, Long orderId, Instant startsAt,
            Instant endsAt, String status, Long upgradedFromId, Instant createdAt) {
    }

    public record CycleRow(long id, long entitlementId, int cycleNo, Instant startsAt, Instant endsAt,
            long targetGrantMicro, long grantedTotalMicro) {
    }
}
