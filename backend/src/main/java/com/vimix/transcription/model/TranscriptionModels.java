package com.vimix.transcription.model;

import java.time.Instant;

/** 转写请求状态与缓存身份；不保存凭据、媒体路径或媒体二进制。 */
public final class TranscriptionModels {
    private TranscriptionModels() { }

    public record RequestRow(long userId, String cacheKey, long objectId, String requestId, Long authorizationId,
            String status, String resultJson, String note, Instant createdAt, Instant updatedAt) { }

    public record Claim(RequestRow row, boolean send) { }
}
