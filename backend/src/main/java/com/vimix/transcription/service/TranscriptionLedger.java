package com.vimix.transcription.service;

import com.vimix.analysis.service.TranscriptService.Transcript;
import com.vimix.credit.service.BillingService;
import com.vimix.credit.service.BillingService.AuthorizationRequest;
import com.vimix.modelcfg.service.ModelCatalogService.Resolved;
import com.vimix.transcription.mapper.TranscriptionMapper;
import com.vimix.transcription.model.TranscriptionModels.Claim;
import com.vimix.transcription.model.TranscriptionModels.RequestRow;
import java.time.Clock;
import java.util.UUID;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.json.JsonMapper;

/** 请求登记、预占、转写结果与结算在各自短事务中完成，远程 HTTP 不占数据库事务。 */
@Service
public class TranscriptionLedger {
    private final TranscriptionMapper mapper;
    private final BillingService billing;
    private final JsonMapper json;
    private final Clock clock;

    public TranscriptionLedger(TranscriptionMapper mapper, BillingService billing, JsonMapper json, Clock clock) {
        this.mapper = mapper; this.billing = billing; this.json = json; this.clock = clock;
    }

    /** 只有管理员已免除未知费用并释放授权后，下一次用户主动操作才可重新发起。 */
    public boolean retryAllowed(RequestRow row) {
        return row.authorizationId() != null && "RELEASED".equals(billing.authorization(row.authorizationId()).status());
    }

    @Transactional
    public Claim claim(long userId, long objectId, String cacheKey, Resolved model) {
        var now = clock.instant();
        mapper.ensure(userId, cacheKey, objectId, now);
        RequestRow row = mapper.lock(userId, cacheKey).orElseThrow();
        if ("COMPLETED".equals(row.status())) return new Claim(row, false);
        if ("UNKNOWN".equals(row.status()) && !retryAllowed(row)) {
            return new Claim(row, false);
        }
        String requestId = UUID.randomUUID().toString();
        long price = model.price().unitPriceMicro();
        var authorization = billing.authorize(new AuthorizationRequest(userId, "transcription:" + requestId,
                "TRANSCRIPTION", null, null, null, model.model().id(), model.price().id(), price, 1, price, false));
        billing.recordMediaUnit(authorization.id(), "transcription:" + requestId, null, "UNKNOWN");
        billing.finalizeAuthorization(authorization.id());
        if (mapper.begin(userId, cacheKey, requestId, authorization.id(), now) != 1) {
            throw new IllegalStateException("转写请求状态未更新");
        }
        return new Claim(mapper.lock(userId, cacheKey).orElseThrow(), true);
    }

    @Transactional
    public void complete(RequestRow request, Transcript result) {
        finish(request, "COMPLETED", json.writeValueAsString(result), result.note(), "DELIVERED");
    }

    @Transactional
    public void rejected(RequestRow request, String note) {
        finish(request, "FAILED", null, note, "FAILED");
    }

    private void finish(RequestRow request, String status, String result, String note, String unitStatus) {
        RequestRow row = mapper.lock(request.userId(), request.cacheKey()).orElseThrow();
        if (!request.requestId().equals(row.requestId()) || !"UNKNOWN".equals(row.status())) return;
        if (mapper.finish(row.userId(), row.cacheKey(), row.requestId(), status, result, note, clock.instant()) != 1) {
            throw new IllegalStateException("转写结果状态冲突");
        }
        billing.recordMediaUnit(row.authorizationId(), "transcription:" + row.requestId(), null, unitStatus);
        billing.finalizeAuthorization(row.authorizationId());
    }
}
