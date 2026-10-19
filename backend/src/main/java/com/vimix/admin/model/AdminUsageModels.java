package com.vimix.admin.model;

import java.time.Instant;
import java.util.List;

/** 使用记录公开契约；积分以十进制微积分字符串无损传输。 */
public final class AdminUsageModels {
    private AdminUsageModels() { }

    public record User(long id, String nickname, String accountName) { }

    public record Summary(long id, User user, String contentType, String purpose, String modelName,
            String modelCode, String status, long usageCalls, Long textTokens, long mediaDelivered,
            int mediaTotal, String consumedMicro, boolean isDev, Instant createdAt) { }

    public record Billing(String reservedMicro, String settledTextMicro, String settledMediaMicro,
            long pendingCalls, long unknownMedia) { }

    public record Call(long id, String businessRequestId, String providerRequestId, String modelCode,
            Long inputTokens, Long outputTokens, Long cacheReadTokens, Long cacheWriteTokens,
            String exactPoints, String integrity, Instant createdAt) { }

    public record Media(long id, String modelCode, String status, String unitPriceMicro) { }

    public record Task(long id, String taskType, String status, String errorCode, String errorMessage,
            Instant createdAt, Instant updatedAt) { }

    public record Detail(Summary summary, Billing billing, List<Call> calls, List<Media> mediaUnits,
            List<Task> tasks) { }
}
