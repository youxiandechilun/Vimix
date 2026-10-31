package com.vimix.credit.service;

import com.vimix.common.web.BusinessException;
import com.vimix.common.web.ErrorCode;
import com.vimix.credit.mapper.BillingMapper;
import com.vimix.credit.mapper.SdkBillingMapper;
import com.vimix.credit.model.CreditModels.AuthorizationRow;
import com.vimix.credit.model.CreditModels.UsageRow;
import com.vimix.credit.model.SdkBillingModels.CallRow;
import com.vimix.credit.model.SdkBillingModels.Charge;
import com.vimix.credit.model.SdkBillingModels.Decision;
import com.vimix.credit.model.SdkBillingModels.Outcome;
import com.vimix.credit.model.SdkBillingModels.RecordRequest;
import com.vimix.credit.model.SdkBillingModels.UnitRouteRow;
import com.vimix.modelcfg.service.ModelCatalogService;
import com.vimix.workbench.mapper.TaskMapper;
import com.vimix.workbench.model.WorkbenchRows.AgentUnitRow;
import java.math.BigDecimal;
import java.time.Clock;
import java.util.List;
import java.util.Objects;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.json.JsonMapper;

/** 一个 SDK charge 对应一个真实供应商请求；所有额度分配先锁业务授权，跨回调串行。 */
@Service
public class SdkBillingService {
    private final BillingMapper authorizations;
    private final SdkBillingMapper calls;
    private final BillingService billing;
    private final ModelCatalogService catalog;
    private final TaskMapper tasks;
    private final Clock clock;
    private final JsonMapper json;

    public SdkBillingService(BillingMapper authorizations, SdkBillingMapper calls, BillingService billing,
            ModelCatalogService catalog, TaskMapper tasks, Clock clock, JsonMapper json) {
        this.authorizations = authorizations; this.calls = calls; this.billing = billing;
        this.catalog = catalog; this.tasks = tasks; this.clock = clock;
        this.json = json;
    }

    @Transactional(isolation = org.springframework.transaction.annotation.Isolation.READ_COMMITTED)
    public Decision authorize(AgentUnitRow unit, Charge charge) {
        SdkBillingPolicy.charge(charge);
        AuthorizationRow auth = lock(unit, charge);
        AgentUnitRow current = tasks.lockUnit(unit.unitId()).orElseThrow(BusinessException::notFound);
        boolean active = List.of("RESERVED", "RUNNING").contains(auth.status())
                && List.of("STARTING", "RUNNING").contains(current.status());
        CallRow existing = calls.find(charge.id()).orElse(null);
        if (existing != null) {
            identity(existing, unit, auth, charge);
            boolean allowed = active && "RESERVED".equals(existing.status());
            return new Decision(allowed, allowed ? null : "该请求已经终结或等待核实");
        }
        if (!active) {
            return new Decision(false, "计费单元已结束，不能发起新请求");
        }
        UnitRouteRow route = route(unit, charge);
        long reserve = SdkBillingPolicy.reservation(route.contextWindow(), route.maxOutputTokens(), catalog.price(auth.priceVersionId()));
        BigDecimal completed = authorizations.usages(auth.id()).stream()
                .filter(u -> "COMPLETE".equals(u.integrity())).map(UsageRow::exactPoints)
                .reduce(BigDecimal.ZERO, BigDecimal::add);
        BigDecimal required = BigDecimal.valueOf(UsageNormalizer.toMicroCeil(completed))
                .add(BigDecimal.valueOf(auth.settledMediaMicro())).add(calls.reserved(auth.id()))
                .add(BigDecimal.valueOf(reserve));
        if (required.compareTo(BigDecimal.valueOf(auth.maxMicro())) > 0) {
            return new Decision(false, "剩余授权积分不足以覆盖本次模型请求上限", "TEXT_BUDGET_EXHAUSTED");
        }
        calls.insert(row(unit, auth, charge, reserve, route.contextWindow(), route.maxOutputTokens(), "RESERVED"), clock.instant());
        calls.placeholder(auth.id(), charge.id(), route.modelCode(), route.adapter(), auth.priceVersionId(), clock.instant());
        if (!"RUNNING".equals(auth.status())) authorizations.updateStatus(auth.id(), "RUNNING", clock.instant());
        return new Decision(true, null);
    }

    @Transactional(isolation = org.springframework.transaction.annotation.Isolation.READ_COMMITTED)
    public void record(AgentUnitRow unit, RecordRequest request) {
        if (request == null) throw new BusinessException(ErrorCode.BAD_REQUEST);
        Charge c = request.charge(); Outcome o = request.outcome();
        SdkBillingPolicy.charge(c); SdkBillingPolicy.outcome(o);
        AuthorizationRow auth = lock(unit, c);
        CallRow call = calls.find(c.id()).orElse(null);
        if (call == null) {
            // 明确拒绝/未到达的授权也会回报 void；持久化撤销，阻止迟到授权重新预占。
            if (!"void".equals(o.status())) throw new BusinessException(ErrorCode.CONFLICT, "SDK 请求尚未获得授权");
            // 未获授权的 void 只撤销该请求，不会记费；模型配置变化后仍须允许旧路由补偿。
            call = row(unit, auth, c, 0, 0, 0, "VOID");
            calls.insert(call, clock.instant());
        }
        identity(call, unit, auth, c);
        if (o.revision() <= call.revision() || List.of("RECONCILED", "WAIVED").contains(call.status())) return;
        String state = o.status().toUpperCase(java.util.Locale.ROOT);
        if (List.of("SETTLED", "VOID").contains(call.status()) && call.revision() > 0) {
            if (!call.status().equals(state)) throw new BusinessException(ErrorCode.CONFLICT, "SDK 已终结账单不能改写状态");
            return;
        }
        if (List.of("SETTLED", "RELEASED").contains(auth.status()) && !"void".equals(o.status())) {
            throw new BusinessException(ErrorCode.CONFLICT, "已结清授权不能新增扣费");
        }
        if (!"VOID".equals(call.status())) {
            UsageRow usage = usage(auth, c, o, call);
            if (calls.usage(usage, o.responseId()) != 1) throw new IllegalStateException("SDK 请求缺少唯一计量记录");
        }
        if (calls.outcome(c.id(), state, o, json.writeValueAsString(o), clock.instant()) != 1) {
            throw new IllegalStateException("SDK 计费版本写入失败");
        }
        if ("RECONCILING".equals(auth.status()) || "AWAITING_USAGE".equals(auth.status())) {
            billing.finalizeAuthorization(auth.id());
        }
    }

    private UsageRow usage(AuthorizationRow auth, Charge c, Outcome o, CallRow call) {
        String integrity = switch (o.status()) { case "settled" -> "COMPLETE"; case "void" -> "WAIVED"; default -> "MISSING"; };
        var t = "settled".equals(o.status()) ? o.tokens() : null;
        BigDecimal exact = null;
        if (t != null) {
            SdkBillingPolicy.withinBounds(t, call.contextWindow(), call.maxOutputTokens());
            exact = SdkBillingPolicy.exact(t, catalog.price(auth.priceVersionId()));
            if (UsageNormalizer.toMicroCeil(exact) > call.reservedPointMicro()) {
                throw new BusinessException(ErrorCode.CONFLICT, "SDK 请求费用超过请求积分预留");
            }
        }
        return new UsageRow(0, auth.id(), c.id(), null, null, t == null ? null : t.input(), t == null ? null : t.output(),
                t == null ? null : t.cacheRead(), t == null ? null : t.cacheWrite(), exact, integrity, null);
    }

    private AuthorizationRow lock(AgentUnitRow unit, Charge c) {
        var task = tasks.find(unit.taskId()).orElseThrow(BusinessException::notFound);
        if (task.authorizationId() == null) throw new BusinessException(ErrorCode.FORBIDDEN, "该单元没有计费授权");
        AuthorizationRow auth = authorizations.lock(task.authorizationId()).orElseThrow(BusinessException::notFound);
        if (auth.userId() != unit.userId() || task.userId() != unit.userId()
                || !Objects.equals(c.account(), "user:" + unit.userId())) {
            throw new BusinessException(ErrorCode.FORBIDDEN, "SDK 计费账户与任务归属不符");
        }
        return auth;
    }

    private UnitRouteRow route(AgentUnitRow unit, Charge c) {
        UnitRouteRow route = calls.unitRoute(unit.unitId()).orElseThrow(BusinessException::notFound);
        if (route.modelCode() == null || !"text".equals(c.kind())
                || !Objects.equals(route.model(), c.model()) || !Objects.equals(route.adapter(), c.adapter())) {
            throw new BusinessException(ErrorCode.FORBIDDEN, "SDK 请求模型或协议与任务授权不符");
        }
        return route;
    }

    private static void identity(CallRow row, AgentUnitRow unit, AuthorizationRow auth, Charge c) {
        Charge original = new Charge(row.chargeId(), row.account(), row.purpose(), row.projectId(), row.sessionId(),
                row.runId(), row.routeId(), row.kind(), row.model(), row.adapter(), row.reservedMicros());
        if (!row.unitId().equals(unit.unitId()) || row.authorizationId() != auth.id() || row.userId() != unit.userId()
                || !original.equals(c)) throw new BusinessException(ErrorCode.FORBIDDEN, "SDK 请求标识已绑定其他请求或账户");
    }

    private CallRow row(AgentUnitRow unit, AuthorizationRow auth, Charge c, long reserve, int context,
            int output, String status) {
        return new CallRow(c.id(), unit.unitId(), auth.id(), unit.userId(), c.account(), c.purpose(), c.projectId(),
                c.sessionId(), c.runId(), c.routeId(), c.kind(), c.model(), c.adapter(), c.reservedMicros(), reserve,
                context, output, status, 0, null, null, null, null, json.writeValueAsString(c), null, null);
    }
}
