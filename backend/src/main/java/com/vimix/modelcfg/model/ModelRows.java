package com.vimix.modelcfg.model;

import com.fasterxml.jackson.annotation.JsonIgnore;
import java.math.BigDecimal;
import java.time.Instant;
import java.util.Arrays;
import java.util.List;

public final class ModelRows {

    private ModelRows() {
    }

    public enum Kind { TEXT, IMAGE, VIDEO, TRANSCRIPTION, SPEECH }

    public record ModelRow(long id, String code, String displayName, String kind, String protocol, String provider,
            String baseUrl, String apiKeyEnv, String modelId, boolean acceptsImages, String reasoningEfforts,
            Integer contextWindow, Integer maxOutputTokens, String inputTypes, Integer maxDurationSeconds,
            boolean supportsCancel, String usageMappingVersion, boolean enabled, @JsonIgnore Boolean isDefault, boolean isDev,
            Instant updatedAt, Long connectionId) {

        public ModelRow {
            // 仅保留旧数据库列映射；公开 JSON 不接受该字段，缺省值统一为 false。
            isDefault = Boolean.TRUE.equals(isDefault);
        }

        public List<String> efforts() {
            return reasoningEfforts == null || reasoningEfforts.isBlank() ? List.of()
                    : Arrays.stream(reasoningEfforts.split(",")).map(String::trim).filter(s -> !s.isEmpty()).toList();
        }

        public List<String> inputs() {
            return inputTypes == null || inputTypes.isBlank() ? List.of()
                    : Arrays.stream(inputTypes.split(",")).map(String::trim).filter(s -> !s.isEmpty()).toList();
        }
    }

    public record PriceRow(long id, long modelConfigId, int versionNo, BigDecimal rateUncachedInput,
            BigDecimal rateOutput, BigDecimal rateCacheRead, BigDecimal rateCacheWrite, Long unitPriceMicro,
            String costEvidence, Instant effectiveAt, boolean enabled, Instant createdAt) {

        public boolean textReady() {
            return rateUncachedInput != null && rateOutput != null && rateCacheRead != null && rateCacheWrite != null;
        }

        public boolean mediaReady() {
            return unitPriceMicro != null && unitPriceMicro > 0;
        }
    }

    public record PreferenceRow(long userId, String kind, Long modelConfigId, String reasoningEffort) {
    }
}
