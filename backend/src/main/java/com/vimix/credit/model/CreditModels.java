package com.vimix.credit.model;

import java.math.BigDecimal;
import java.time.Instant;

/** 积分账本的数据库行模型。金额字段均为整数 microPoint。 */
public final class CreditModels {

    public static final long MICRO = 1_000_000L;

    private CreditModels() {
    }

    public record AccountRow(long userId, long balanceMicro, long reservedMicro, long refundFrozenMicro, long version) {

        public long availableMicro() {
            return balanceMicro - reservedMicro - refundFrozenMicro;
        }
    }

    public record BatchRow(long id, long userId, String sourceType, String sourceRef, long totalMicro, long usedMicro,
            long reservedMicro, long refundFrozenMicro, Instant creditedAt, Instant expiresAt, boolean isDev) {

        public long freeMicro() {
            return totalMicro - usedMicro - reservedMicro - refundFrozenMicro;
        }

        public long remainingMicro() {
            return totalMicro - usedMicro;
        }
    }

    public record LedgerRow(long id, String eventKey, String entryType, long amountMicro, long balanceAfterMicro,
            long availableAfterMicro, Long batchId, String batchSourceType, Long authorizationId, Long orderId,
            String note, boolean isDev, Instant createdAt) {
    }

    public record AuthorizationRow(long id, long userId, String idempotencyKey, String purpose, Long projectId,
            Long messageId, Long planVersionId, long modelConfigId, long priceVersionId, long maxMicro,
            int mediaUnits, long mediaUnitPriceMicro, String status, long settledTextMicro, long settledMediaMicro,
            BigDecimal exactTextPoints, boolean isDev, Instant createdAt) {

        public long settledMicro() {
            return settledTextMicro + settledMediaMicro;
        }
    }

    public record AllocationRow(long id, long authorizationId, long batchId, long reservedMicro, long settledMicro,
            long releasedMicro) {

        public long openMicro() {
            return reservedMicro - settledMicro - releasedMicro;
        }
    }

    public record UsageRow(long id, long authorizationId, String businessRequestId, String modelCode, String protocol,
            Long uncachedInputTokens, Long outputTokens, Long cacheReadTokens, Long cacheWriteTokens,
            BigDecimal exactPoints, String integrity, Instant createdAt) {
    }

    public record MediaUnitRow(long id, long authorizationId, String unitKey, String modelCode, long unitPriceMicro,
            String status) {
    }
}
