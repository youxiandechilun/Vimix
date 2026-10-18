package com.vimix.membership.service;

import com.vimix.common.web.BusinessException;
import com.vimix.common.web.ErrorCode;
import com.vimix.common.web.GeneratedId;
import com.vimix.credit.service.CreditAccountService;
import com.vimix.membership.mapper.MembershipMapper;
import com.vimix.membership.model.MembershipRows.CycleRow;
import com.vimix.membership.model.MembershipRows.EntitlementRow;
import com.vimix.membership.model.MembershipRows.PlanVersionRow;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * 会员权益：每次购买形成一个权益周期；周期生效时只赠一次积分。
 * 续费排在现有周期之后；升级立即生效并按“目标赠送额－本周期累计已赠”补差；降级排到下周期。
 */
@Service
public class MembershipService {

    private static final Logger log = LoggerFactory.getLogger(MembershipService.class);

    /** 当前生效状态：entitlement 为空表示基础账号。 */
    public record Effective(PlanVersionRow plan, EntitlementRow entitlement, EntitlementRow queued) {

        public boolean isMember() {
            return entitlement != null;
        }
    }

    private final MembershipMapper mapper;
    private final CreditAccountService creditAccountService;
    private final TransactionTemplate transactions;
    private final Clock clock;

    public MembershipService(MembershipMapper mapper, CreditAccountService creditAccountService,
            TransactionTemplate transactions, Clock clock) {
        this.mapper = mapper;
        this.creditAccountService = creditAccountService;
        this.transactions = transactions;
        this.clock = clock;
    }

    public Effective effective(long userId) {
        Instant now = clock.instant();
        Optional<EntitlementRow> active = mapper.activeAt(userId, now);
        EntitlementRow queued = mapper.latest(userId).filter(e -> e.startsAt().isAfter(now)).orElse(null);
        if (active.isPresent()) {
            return new Effective(planVersion(active.get().planVersionId()), active.get(), queued);
        }
        return new Effective(basePlan(), null, queued);
    }

    public PlanVersionRow basePlan() {
        return mapper.baseVersion().orElseThrow(() -> new IllegalStateException("缺少基础账号权益配置"));
    }

    public PlanVersionRow planVersion(long id) {
        return mapper.version(id).orElseThrow(BusinessException::notFound);
    }

    public List<PlanVersionRow> purchasablePlans() {
        return mapper.currentVersions().stream().filter(v -> !v.isBase() && v.purchasable()).toList();
    }

    public List<CycleRow> cycles(long entitlementId) {
        return mapper.cycles(entitlementId);
    }

    /** 支付到账后激活会员；同一订单只激活一次。必须在到账事务内调用。 */
    @Transactional(propagation = Propagation.MANDATORY)
    public EntitlementRow activate(long userId, long planVersionId, long orderId, boolean isDev) {
        Optional<EntitlementRow> existing = mapper.byOrder(orderId);
        if (existing.isPresent()) {
            return existing.get();
        }
        PlanVersionRow target = planVersion(planVersionId);
        if (target.isBase() || !target.enabled()) {
            throw new BusinessException(ErrorCode.BAD_REQUEST, "该套餐不可购买");
        }
        Instant now = clock.instant();
        Duration period = Duration.ofDays(target.periodDays());
        Optional<EntitlementRow> active = mapper.activeAt(userId, now);
        GeneratedId key = new GeneratedId();
        if (active.isEmpty()) {
            mapper.insertEntitlement(key, userId, planVersionId, orderId, now, now.plus(period), null, now);
            grantCycle(key.value(), userId, now, now.plus(period), target.cycleGrantMicro(), 0, isDev);
            return mapper.byOrder(orderId).orElseThrow();
        }
        PlanVersionRow current = planVersion(active.get().planVersionId());
        if (target.levelRank() > current.levelRank()) {
            long granted = mapper.cycles(active.get().id()).stream().mapToLong(CycleRow::grantedTotalMicro).sum();
            mapper.closeEntitlement(active.get().id(), "UPGRADED", now);
            mapper.insertEntitlement(key, userId, planVersionId, orderId, now, now.plus(period), active.get().id(), now);
            grantCycle(key.value(), userId, now, now.plus(period), target.cycleGrantMicro(), granted, isDev);
        } else {
            Instant start = mapper.latest(userId).map(EntitlementRow::endsAt).filter(end -> end.isAfter(now)).orElse(now);
            mapper.insertEntitlement(key, userId, planVersionId, orderId, start, start.plus(period), null, now);
        }
        return mapper.byOrder(orderId).orElseThrow();
    }

    /**
     * 周期赠送：cycle 记录唯一；本次入账量＝max(0, 目标－累计已赠)。
     * 升级时 alreadyGranted 为原周期累计已赠，保留已用、不重发整月。
     */
    private void grantCycle(long entitlementId, long userId, Instant startsAt, Instant endsAt, long target,
            long alreadyGranted, boolean isDev) {
        mapper.insertCycle(entitlementId, 1, startsAt, endsAt, target, alreadyGranted);
        CycleRow cycle = mapper.cycles(entitlementId).getFirst();
        long delta = cycle.targetGrantMicro() - cycle.grantedTotalMicro();
        if (delta <= 0) {
            return;
        }
        if (mapper.updateGranted(entitlementId, 1, cycle.grantedTotalMicro(), cycle.targetGrantMicro()) == 1) {
            creditAccountService.credit(userId, "GRANT", "ent:" + entitlementId + ":c1", delta, "system", isDev,
                    "会员周期赠送");
        }
    }

    /** 已开始但尚未建立赠送记录的排队周期（续费）在生效时赠送一次。 */
    @Scheduled(fixedDelay = 60_000L, initialDelay = 30_000L)
    public void grantStartedCycles() {
        for (EntitlementRow entitlement : mapper.startedWithoutCycle(clock.instant(), 100)) {
            try {
                transactions.executeWithoutResult(status -> {
                    PlanVersionRow plan = planVersion(entitlement.planVersionId());
                    grantCycle(entitlement.id(), entitlement.userId(), entitlement.startsAt(), entitlement.endsAt(),
                            plan.cycleGrantMicro(), 0, false);
                });
            } catch (RuntimeException ex) {
                log.error("会员周期赠送失败 entitlement={}", entitlement.id(), ex);
            }
        }
    }
}
