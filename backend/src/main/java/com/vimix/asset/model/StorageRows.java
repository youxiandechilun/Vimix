package com.vimix.asset.model;

import java.time.Instant;

public final class StorageRows {

    private StorageRows() {
    }

    /** PERSISTENT 计入用户空间；TEMPORARY 为候选；REFERENCE 为参考媒体技术缓存。 */
    public enum Scope { PERSISTENT, TEMPORARY, REFERENCE }

    public enum MediaKind { IMAGE, VIDEO, AUDIO, UNKNOWN }

    public record ObjectRow(long id, long ownerUserId, String scope, String sha256, long sizeBytes, String mimeType,
            String storageKey, Integer width, Integer height, Long durationMs, Instant createdAt) {

        public MediaKind kind() {
            if (mimeType.startsWith("image/")) {
                return MediaKind.IMAGE;
            }
            if (mimeType.startsWith("video/")) {
                return MediaKind.VIDEO;
            }
            if (mimeType.startsWith("audio/")) {
                return MediaKind.AUDIO;
            }
            return MediaKind.UNKNOWN;
        }
    }

    /** 文件头识别得到的真实类型与本地探测的规格。 */
    public record ProbeResult(String mimeType, String extension, MediaKind kind, Integer width, Integer height,
            Long durationMs) {
    }
}
