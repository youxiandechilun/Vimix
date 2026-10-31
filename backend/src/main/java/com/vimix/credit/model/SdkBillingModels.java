package com.vimix.credit.model;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import java.time.Instant;
import tools.jackson.databind.annotation.JsonDeserialize;

/** SDK BillingProvider 原生请求；USD 微元只作证据，客户积分由价格快照计算。 */
public final class SdkBillingModels {
    private SdkBillingModels() { }

    @JsonIgnoreProperties(ignoreUnknown = true)
    public record Charge(String id, String account, String purpose, String projectId, String sessionId,
            String runId, String routeId, String kind, String model, String adapter,
            @JsonDeserialize(using = SdkIntegerDeserializer.class) Long reservedMicros) { }

    /** 四档互斥计量；input 已排除缓存，禁止再次按供应商协议减缓存。 */
    public record Tokens(@JsonDeserialize(using = SdkIntegerDeserializer.class) Long input,
            @JsonDeserialize(using = SdkIntegerDeserializer.class) Long output,
            @JsonDeserialize(using = SdkIntegerDeserializer.class) Long cacheRead,
            @JsonDeserialize(using = SdkIntegerDeserializer.class) Long cacheWrite) { }

    @JsonIgnoreProperties(ignoreUnknown = true)
    public record Outcome(String status, @JsonDeserialize(using = SdkIntegerDeserializer.class) Long revision,
            Tokens tokens, @JsonDeserialize(using = SdkIntegerDeserializer.class) Long chargedMicros, String reference,
            String reason, String responseId) { }

    public record RecordRequest(Charge charge, Outcome outcome) { }
    public record Decision(boolean allowed, String reason, String code) {
        public Decision(boolean allowed, String reason) { this(allowed, reason, null); }
    }

    public record UnitRouteRow(String modelCode, String model, String adapter, Integer contextWindow,
            Integer maxOutputTokens) { }

    public record CallRow(String chargeId, String unitId, long authorizationId, long userId, String account,
            String purpose, String projectId, String sessionId, String runId, String routeId, String kind,
            String model, String adapter, long reservedMicros, long reservedPointMicro, int contextWindow,
            int maxOutputTokens, String status, long revision, Long chargedMicros, String reference,
            String reason, String responseId, String chargeJson, String outcomeJson, Instant createdAt) { }
}
