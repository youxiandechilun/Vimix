package com.vimix.asset.model;

import java.time.Instant;

public final class AssetRows {

    private AssetRows() {
    }

    public record AssetRow(long id, long userId, String assetType, String name, String description, Long objectId,
            String textContent, String source, Long sourceWorkId, Instant createdAt, Instant updatedAt) {
    }

    /** 列表投影：连同文件规格，避免逐行补查。 */
    public record AssetListRow(long id, String assetType, String name, String description, Long objectId,
            String textPreview, String source, Long sizeBytes, String mimeType, Integer width, Integer height,
            Long durationMs, Instant createdAt) {
    }

    public record ProfileRow(long id, long userId, String profileType, String name, String description,
            String factsText, Instant createdAt, Instant updatedAt) {
    }

    public record ProfileItemRow(long profileId, long assetId, String angleLabel, int sortNo, String assetType,
            String assetName, Long objectId) {
    }

    /** 素材被引用的位置，用于删除前提示。kind: PROJECT / SHOT / PROFILE */
    public record AssetReference(String kind, long refId, String label) {
    }
}
