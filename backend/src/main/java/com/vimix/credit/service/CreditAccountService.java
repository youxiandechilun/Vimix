package com.vimix.credit.service;

import com.vimix.common.web.BusinessException;
import com.vimix.common.web.ErrorCode;
import com.vimix.common.web.GeneratedId;
import com.vimix.common.web.PageResult;
import com.vimix.credit.mapper.CreditMapper;
import com.vimix.credit.model.CreditModels.AccountRow;
import com.vimix.credit.model.CreditModels.BatchRow;
import com.vimix.credit.model.CreditModels.LedgerRow;
import java.time.Clock;
import java.time.Instant;
import java.util.List;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

/** 积分账户与入账批次。赠送、购买、调整分批记录，默认永久，不随会员到期清零。 */
@Service
public class CreditAccountService {

    public record CreditSummary(long balanceMicro, long reservedMicro, long refundFrozenMicro, long availableMicro,
            long grantRemainingMicro, long purchaseRemainingMicro, List<BatchRow> batches) {
    }

    private final CreditMapper mapper;
    private final Clock clock;

    public CreditAccountService(CreditMapper mapper, Clock clock) {
        this.mapper = mapper;
        this.clock = clock;
    }

    public void openAccount(long userId) {
        mapper.insertAccount(userId, clock.instant());
    }

    public CreditSummary summary(long userId) {
        AccountRow account = mapper.account(userId).orElseThrow(BusinessException::notFound);
        List<BatchRow> batches = mapper.batches(userId);
        long grant = batches.stream().filter(b -> "GRANT".equals(b.sourceType())).mapToLong(BatchRow::remainingMicro).sum();
        long purchase = batches.stream().filter(b -> "PURCHASE".equals(b.sourceType())).mapToLong(BatchRow::remainingMicro).sum();
        return new CreditSummary(account.balanceMicro(), account.reservedMicro(), account.refundFrozenMicro(),
                account.availableMicro(), grant, purchase, batches);
    }

    public PageResult<LedgerRow> ledger(long userId, List<String> types, int page, int pageSize) {
        int size = PageResult.clampSize(pageSize);
        return new PageResult<>(mapper.ledger(userId, types, size, PageResult.offset(page, size)),
                mapper.ledgerCount(userId, types), Math.max(page, 1), size);
    }

    /**
     * 入账一个批次。以 sourceType＋sourceRef 唯一，重复调用返回原批次，不重复到账。
     * 调用方需已处于事务中（周期赠送、支付到账在同一事务写入）。
     */
    @Transactional(propagation = Propagation.MANDATORY)
    public long credit(long userId, String sourceType, String sourceRef, long amountMicro, String operator,
            boolean isDev, String note) {
        if (amountMicro <= 0) {
            throw new BusinessException(ErrorCode.BAD_REQUEST, "入账积分必须为正数");
        }
        var existing = mapper.findBatch(sourceType, sourceRef);
        if (existing.isPresent()) {
            return existing.get().id();
        }
        Instant now = clock.instant();
        AccountRow account = mapper.lockAccount(userId).orElseThrow(BusinessException::notFound);
        GeneratedId key = new GeneratedId();
        try {
            mapper.insertBatch(key, userId, sourceType, sourceRef, amountMicro, isDev, now);
        } catch (DuplicateKeyException ex) {
            return mapper.findBatch(sourceType, sourceRef).orElseThrow().id();
        }
        mapper.adjustAccount(userId, amountMicro, 0, 0, now);
        mapper.insertLedger("credit:" + sourceType + ":" + sourceRef, userId, key.value(), "CREDIT", amountMicro,
                account.balanceMicro() + amountMicro, account.availableMicro() + amountMicro, null, null,
                operator, note, isDev, now);
        return key.value();
    }
}
