package com.vimix.credit.service;

import com.vimix.common.web.BusinessException;
import com.vimix.common.web.ErrorCode;
import com.vimix.common.web.GeneratedId;
import com.vimix.credit.mapper.BillingMapper;
import com.vimix.credit.mapper.CreditMapper;
import com.vimix.credit.mapper.SdkBillingMapper;
import com.vimix.credit.model.CreditModels.AccountRow;
import com.vimix.credit.model.CreditModels.AllocationRow;
import com.vimix.credit.model.CreditModels.AuthorizationRow;
import com.vimix.credit.model.CreditModels.BatchRow;
import com.vimix.credit.model.CreditModels.MediaUnitRow;
import com.vimix.credit.model.CreditModels.UsageRow;
import com.vimix.credit.service.UsageNormalizer.Normalized;
import com.vimix.credit.service.UsageNormalizer.RawUsage;
import com.vimix.credit.service.UsageNormalizer.Rates;
import com.vimix.modelcfg.service.ModelCatalogService;
import java.math.BigDecimal;
import java.time.Clock;
import java.time.Instant;
import java.util.List;
import java.util.Objects;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * 授权上限原子预占、逐请求 usage 记录、媒体成功单位结算与最终释放。
 * 文本费用按同一授权单元累计精确值一次量化；结算＋保留预占不超过授权上限。
 */
@Service
public class BillingService {

    public record AuthorizationRequest(long userId, String idempotencyKey, String purpose, Long projectId,
            Long messageId, Long planVersionId, long modelConfigId, long priceVersionId, long maxMicro,
            int mediaUnits, long mediaUnitPriceMicro, boolean isDev) {
    }

    public record Shortfall(long availableMicro, long requiredMicro, long shortfallMicro) {
    }

    public record UsageResult(String integrity, long remainingBudgetMicro) {
    }

    private final CreditMapper creditMapper;
    private final BillingMapper billingMapper;
    private final ModelCatalogService catalog;
    private final SdkBillingMapper sdkCalls;
    private final Clock clock;

    public BillingService(CreditMapper creditMapper, BillingMapper billingMapper, ModelCatalogService catalog,
            SdkBillingMapper sdkCalls, Clock clock) {
        this.creditMapper = creditMapper;
        this.billingMapper = billingMapper;
        this.catalog = catalog;
        this.sdkCalls = sdkCalls;
        this.clock = clock;
    }

    @Transactional
    public AuthorizationRow authorize(AuthorizationRequest req) {
        boolean freeSpeech = req.maxMicro() == 0 && "SPEECH".equals(req.purpose())
                && req.mediaUnits() == 1 && req.mediaUnitPriceMicro() == 0 && !req.isDev();
        if (req.maxMicro() <= 0 && !freeSpeech) {
            throw new BusinessException(ErrorCode.BAD_REQUEST, "授权上限必须大于 0");
        }
        var existing = billingMapper.findByKey(req.userId(), req.idempotencyKey());
        if (existing.isPresent()) {
            AuthorizationRow row = existing.get();
            if (row.priceVersionId() != req.priceVersionId() || row.maxMicro() != req.maxMicro()
                    || row.mediaUnits() != req.mediaUnits()
                    || freeSpeech && (row.modelConfigId() != req.modelConfigId() || !"SPEECH".equals(row.purpose())
                    || row.mediaUnitPriceMicro() != 0 || row.isDev())) {
                throw new BusinessException(ErrorCode.AUTHORIZATION_CHANGED);
            }
            return row;
        }
        if (freeSpeech) catalog.lockFreeLocalSpeechAuthorization(req.modelConfigId(), req.priceVersionId());
        else catalog.lockForAuthorization(req.modelConfigId(), req.priceVersionId());
        Instant now = clock.instant();
        AccountRow account = creditMapper.lockAccount(req.userId()).orElseThrow(BusinessException::notFound);
        if (account.availableMicro() < req.maxMicro()) {
            throw new BusinessException(ErrorCode.CREDIT_INSUFFICIENT, "积分不足",
                    new Shortfall(account.availableMicro(), req.maxMicro(), req.maxMicro() - account.availableMicro()));
        }
        List<BatchRow> batches = freeSpeech ? List.of() : creditMapper.lockSpendableBatches(req.userId(), now);
        GeneratedId key = new GeneratedId();
        AuthorizationRow draft = new AuthorizationRow(0, req.userId(), req.idempotencyKey(), req.purpose(),
                req.projectId(), req.messageId(), req.planVersionId(), req.modelConfigId(), req.priceVersionId(),
                req.maxMicro(), req.mediaUnits(), req.mediaUnitPriceMicro(), "RESERVED", 0, 0, BigDecimal.ZERO,
                req.isDev(), now);
        billingMapper.insert(key, draft, now);
        // 保留任务所需授权身份，但本机免费配音没有积分预占、批次分配或账单流水。
        if (freeSpeech) return billingMapper.find(key.value()).orElseThrow();
        long remaining = req.maxMicro();
        long reservedSoFar = 0;
        for (BatchRow batch : batches) {
            if (remaining == 0) {
                break;
            }
            long take = Math.min(remaining, batch.freeMicro());
            if (take <= 0) {
                continue;
            }
            billingMapper.insertAllocation(key.value(), batch.id(), take);
            creditMapper.adjustBatch(batch.id(), 0, take, 0);
            reservedSoFar += take;
            creditMapper.insertLedger("auth:" + key.value() + ":reserve:b" + batch.id(), req.userId(), batch.id(),
                    "RESERVE", -take, account.balanceMicro(), account.availableMicro() - reservedSoFar, key.value(),
                    null, "user:" + req.userId(), req.purpose(), req.isDev(), now);
            remaining -= take;
        }
        if (remaining > 0) {
            throw new IllegalStateException("账户可用额与批次剩余不一致 user=" + req.userId());
        }
        creditMapper.adjustAccount(req.userId(), 0, req.maxMicro(), 0, now);
        return billingMapper.find(key.value()).orElseThrow();
    }

    /** 媒体成功单位按固定积分结算；失败不扣；未知保留预占待核。同一 unitKey 只结算一次。 */
    @Transactional
    public void recordMediaUnit(long authorizationId, String unitKey, Long stepId, String status) {
        AuthorizationRow auth = billingMapper.lock(authorizationId).orElseThrow(BusinessException::notFound);
        if (closed(auth)) return;
        String modelCode = billingMapper.modelCode(auth.modelConfigId()).orElseThrow(BusinessException::notFound);
        Instant now = clock.instant();
        int inserted = billingMapper.insertMediaUnit(authorizationId, unitKey, stepId, modelCode,
                auth.mediaUnitPriceMicro(), status, now);
        requireMediaIdentity(auth, unitKey);
        boolean newlyDelivered = "DELIVERED".equals(status)
                && (inserted == 1 || billingMapper.resolveMediaUnit(authorizationId, unitKey, status, now) == 1);
        if (inserted == 0 && !"DELIVERED".equals(status)) {
            billingMapper.resolveMediaUnit(authorizationId, unitKey, status, now);
        }
        if (newlyDelivered) {
            long amount = Math.min(auth.mediaUnitPriceMicro(), auth.maxMicro() - auth.settledMicro());
            long done = settle(auth, amount, "media:" + unitKey, now);
            billingMapper.updateSettlement(authorizationId, "RUNNING", auth.settledTextMicro(),
                    auth.settledMediaMicro() + done, auth.exactTextPoints(), now);
        }
    }

    /** 单个未知媒体由平台承担，不改变其他媒体或文本计量；可重复调用。 */
    @Transactional
    public boolean waiveMediaUnit(long authorizationId, String unitKey, Long stepId) {
        AuthorizationRow auth = billingMapper.lock(authorizationId).orElseThrow(BusinessException::notFound);
        if (closed(auth)) return false;
        String modelCode = billingMapper.modelCode(auth.modelConfigId()).orElseThrow(BusinessException::notFound);
        Instant now = clock.instant();
        billingMapper.insertMediaUnit(authorizationId, unitKey, stepId, modelCode,
                auth.mediaUnitPriceMicro(), "UNKNOWN", now);
        requireMediaIdentity(auth, unitKey);
        boolean changed = billingMapper.resolveMediaUnit(authorizationId, unitKey, "WAIVED", now) == 1;
        releaseConfirmedMediaFailures(authorizationId);
        return changed;
    }

    /** 阶段仍在执行时只释放明确失败／免除的份额，尚未记录的排队单位继续保有预算。 */
    @Transactional
    public void releaseConfirmedMediaFailures(long authorizationId) {
        AuthorizationRow auth = billingMapper.lock(authorizationId).orElseThrow(BusinessException::notFound);
        if (closed(auth) || auth.mediaUnits() <= 0 || !billingMapper.lockUsages(authorizationId).isEmpty()) return;
        long failed = billingMapper.lockMediaUnits(authorizationId).stream()
                .filter(u -> "FAILED".equals(u.status()) || "WAIVED".equals(u.status())).count();
        long remaining = Math.max(0, auth.maxMicro() - auth.settledMicro());
        long releasedBudget = mediaBudget(auth, failed, remaining);
        release(auth, "media", remaining - releasedBudget, clock.instant());
    }

    /** 终态结算：文本按累计精确值一次量化；有待核项时保留必要预占进入对账，否则释放剩余。 */
    @Transactional
    public AuthorizationRow finalizeAuthorization(long authorizationId) {
        AuthorizationRow auth = billingMapper.lock(authorizationId).orElseThrow(BusinessException::notFound);
        if (closed(auth)) {
            return auth;
        }
        Instant now = clock.instant();
        List<UsageRow> usages = billingMapper.lockUsages(authorizationId);
        List<MediaUnitRow> units = billingMapper.lockMediaUnits(authorizationId);
        boolean textPending = usages.stream().anyMatch(u -> !"COMPLETE".equals(u.integrity()) && !"WAIVED".equals(u.integrity()));
        boolean mediaPending = units.stream().anyMatch(u -> "UNKNOWN".equals(u.status()));
        BigDecimal exact = completeExact(usages);
        long target = Math.min(UsageNormalizer.toMicroCeil(exact), auth.maxMicro() - auth.settledMediaMicro());
        long delta = Math.max(0, target - auth.settledTextMicro());
        long done = delta > 0 ? settle(auth, delta, "text:" + target, now) : 0;
        long settledText = auth.settledTextMicro() + done;
        String status;
        if (textPending || mediaPending) {
            status = "RECONCILING";
            if (!textPending) {
                long unknown = units.stream().filter(u -> "UNKNOWN".equals(u.status())).count();
                long remaining = Math.max(0, auth.maxMicro() - settledText - auth.settledMediaMicro());
                release(auth, "pending", mediaBudget(auth, unknown, remaining), now);
            }
        } else {
            release(auth, "final", 0, now);
            status = settledText + auth.settledMediaMicro() > 0 ? "SETTLED" : "RELEASED";
        }
        billingMapper.updateSettlement(authorizationId, status, settledText, auth.settledMediaMicro(), exact, now);
        return billingMapper.find(authorizationId).orElseThrow();
    }

    /**
     * 对账（管理员）：为一条缺失／矛盾的 usage 补录有证据的原始计量。按原价格版本与协议映射归一化，
     * 仍不完整则拒绝；随后重新终态结算（其余待核项仍保留预占）。
     */
    @Transactional
    public AuthorizationRow resolveUsage(long authorizationId, long usageId, RawUsage raw) {
        AuthorizationRow auth = billingMapper.lock(authorizationId).orElseThrow(BusinessException::notFound);
        if (!"RECONCILING".equals(auth.status()) && !"AWAITING_USAGE".equals(auth.status())) {
            throw new BusinessException(ErrorCode.CONFLICT, "该计费单元不在待对账状态");
        }
        UsageRow row = billingMapper.lockUsages(authorizationId).stream().filter(u -> u.id() == usageId).findFirst()
                .orElseThrow(BusinessException::notFound);
        var price = catalog.price(auth.priceVersionId());
        Normalized n = UsageNormalizer.normalize(row.protocol(),
                raw, new Rates(price.rateUncachedInput(), price.rateOutput(), price.rateCacheRead(), price.rateCacheWrite()));
        if (!"COMPLETE".equals(n.integrity())) {
            throw new BusinessException(ErrorCode.BAD_REQUEST, "补录的计量不完整或与协议映射矛盾，请核对原始用量");
        }
        UsageRow resolved = new UsageRow(row.id(), authorizationId, row.businessRequestId(), row.modelCode(), row.protocol(),
                n.uncachedInput(), n.output(), n.cacheRead(), n.cacheWrite(), n.exactPoints(), "COMPLETE", row.createdAt());
        if (billingMapper.resolveUsage(resolved, raw.input(), raw.output(), raw.cacheRead(), raw.cacheWrite()) != 1) {
            throw new BusinessException(ErrorCode.CONFLICT, "该用量已核实，无需重复补录");
        }
        sdkCalls.reconciled(authorizationId, row.businessRequestId(), clock.instant());
        return finalizeAuthorization(authorizationId);
    }

    /** 对账（管理员）：缺证据的待核文本与未知媒体由平台承担，只结算已核实部分并释放其余预占。 */
    @Transactional
    public AuthorizationRow waivePending(long authorizationId) {
        AuthorizationRow auth = billingMapper.lock(authorizationId).orElseThrow(BusinessException::notFound);
        if (!"RECONCILING".equals(auth.status()) && !"AWAITING_USAGE".equals(auth.status())) {
            throw new BusinessException(ErrorCode.CONFLICT, "该计费单元不在待对账状态");
        }
        billingMapper.waiveUsages(authorizationId);
        sdkCalls.waive(authorizationId, clock.instant());
        billingMapper.waiveMediaUnits(authorizationId, clock.instant());
        return finalizeAuthorization(authorizationId);
    }

    /** 未发起外部请求即失败时整笔释放。 */
    @Transactional
    public void releaseUnused(long authorizationId) {
        AuthorizationRow auth = billingMapper.lock(authorizationId).orElseThrow(BusinessException::notFound);
        if (auth.settledMicro() == 0 && billingMapper.lockUsages(authorizationId).isEmpty()
                && billingMapper.lockMediaUnits(authorizationId).isEmpty()) {
            Instant now = clock.instant();
            release(auth, "unused", 0, now);
            billingMapper.updateStatus(authorizationId, "RELEASED", now);
        } else {
            finalizeAuthorization(authorizationId);
        }
    }

    public AuthorizationRow authorization(long authorizationId) {
        return billingMapper.find(authorizationId).orElseThrow(BusinessException::notFound);
    }

    /** 单元完成与请求授权遵守同一锁顺序：授权 → 单元，避免结束期间新增请求。 */
    @Transactional(propagation = org.springframework.transaction.annotation.Propagation.MANDATORY)
    public AuthorizationRow lockAuthorization(long authorizationId) {
        return billingMapper.lock(authorizationId).orElseThrow(BusinessException::notFound);
    }

    public List<UsageRow> usages(long authorizationId) {
        return billingMapper.usages(authorizationId);
    }

    public List<MediaUnitRow> mediaUnits(long authorizationId) {
        return billingMapper.mediaUnits(authorizationId);
    }

    private long settle(AuthorizationRow auth, long amount, String eventPrefix, Instant now) {
        if (amount <= 0) {
            return 0;
        }
        AccountRow account = creditMapper.lockAccount(auth.userId()).orElseThrow();
        List<AllocationRow> allocations = billingMapper.lockAllocations(auth.id());
        creditMapper.lockBatches(allocations.stream().map(AllocationRow::batchId).toList());
        long left = amount;
        long balance = account.balanceMicro();
        long available = account.availableMicro();
        for (AllocationRow allocation : allocations) {
            long take = Math.min(left, allocation.openMicro());
            if (take <= 0) {
                continue;
            }
            String eventKey = "auth:" + auth.id() + ":" + eventPrefix + ":b" + allocation.batchId();
            if (creditMapper.ledgerExists(eventKey) > 0) {
                left -= take;
                continue;
            }
            billingMapper.adjustAllocation(allocation.id(), take, 0);
            creditMapper.adjustBatch(allocation.batchId(), take, -take, 0);
            creditMapper.adjustAccount(auth.userId(), -take, -take, 0, now);
            balance -= take;
            creditMapper.insertLedger(eventKey, auth.userId(), allocation.batchId(), "SETTLE", -take, balance,
                    available, auth.id(), null, "system", auth.purpose(), auth.isDev(), now);
            left -= take;
            if (left == 0) {
                break;
            }
        }
        return amount - left;
    }

    private void release(AuthorizationRow auth, String eventPrefix, long retainedMicro, Instant now) {
        if (auth.maxMicro() == 0) return; // 免费本机授权没有分配批次，也不产生零金额释放流水。
        AccountRow account = creditMapper.lockAccount(auth.userId()).orElseThrow();
        List<AllocationRow> allocations = billingMapper.lockAllocations(auth.id());
        creditMapper.lockBatches(allocations.stream().map(AllocationRow::batchId).toList());
        long available = account.availableMicro();
        long left = Math.max(0, allocations.stream().mapToLong(AllocationRow::openMicro).sum() - retainedMicro);
        for (AllocationRow allocation : allocations) {
            long open = Math.min(left, allocation.openMicro());
            if (open <= 0) {
                continue;
            }
            billingMapper.adjustAllocation(allocation.id(), 0, open);
            creditMapper.adjustBatch(allocation.batchId(), 0, -open, 0);
            creditMapper.adjustAccount(auth.userId(), 0, -open, 0, now);
            available += open;
            creditMapper.insertLedger("auth:" + auth.id() + ":release:" + eventPrefix + ":b" + allocation.batchId()
                            + ":r" + (allocation.releasedMicro() + open),
                    auth.userId(), allocation.batchId(), "RELEASE", open, account.balanceMicro(), available,
                    auth.id(), null, "system", auth.purpose(), auth.isDev(), now);
            left -= open;
        }
    }

    private void requireMediaIdentity(AuthorizationRow auth, String unitKey) {
        billingMapper.lockMediaUnit(unitKey).ifPresent(row -> {
            if (row.authorizationId() != auth.id())
                throw new BusinessException(ErrorCode.CONFLICT, "媒体单位已绑定其他计费授权");
        });
    }

    private static boolean closed(AuthorizationRow auth) {
        return "SETTLED".equals(auth.status()) || "RELEASED".equals(auth.status());
    }

    /** 避免数量乘单价溢出，同时不超过授权尚未结算的部分。 */
    private static long mediaBudget(AuthorizationRow auth, long units, long remaining) {
        long price = auth.mediaUnitPriceMicro();
        return price <= 0 || units <= 0 ? 0 : units > remaining / price ? remaining : units * price;
    }

    private static BigDecimal completeExact(List<UsageRow> usages) {
        return usages.stream().filter(u -> "COMPLETE".equals(u.integrity()))
                .map(UsageRow::exactPoints).filter(Objects::nonNull)
                .reduce(BigDecimal.ZERO, BigDecimal::add);
    }
}
