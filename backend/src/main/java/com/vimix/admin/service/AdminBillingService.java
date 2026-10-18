package com.vimix.admin.service;

import com.vimix.admin.mapper.AdminQueryMapper;
import com.vimix.admin.mapper.AdminQueryMapper.UsageEvidenceRow;
import com.vimix.common.auth.AdminPrincipal;
import com.vimix.common.web.BusinessException;
import com.vimix.common.web.ErrorCode;
import com.vimix.credit.mapper.BillingMapper;
import com.vimix.credit.model.CreditModels.AuthorizationRow;
import com.vimix.credit.model.CreditModels.MediaUnitRow;
import com.vimix.credit.model.CreditModels.UsageRow;
import com.vimix.credit.service.BillingService;
import com.vimix.credit.service.UsageNormalizer.RawUsage;
import java.util.List;
import org.springframework.stereotype.Service;

/**
 * 计费对账：列出缺失／矛盾 usage 或未知媒体结果的计费单元，由有 credits 权限的管理员按证据补录或由平台承担。
 * 不虚构真实 usage；每次处理写审计（原因与证据摘要）。
 */
@Service
public class AdminBillingService {

    public record PendingView(AuthorizationRow authorization, List<UsageRow> usages, List<MediaUnitRow> mediaUnits) {
    }

    public record UnitDetail(AuthorizationRow authorization, List<UsageEvidenceRow> usages, List<MediaUnitRow> mediaUnits) {
    }

    public record UsageEvidence(Long input, Long output, Long cacheRead, Long cacheWrite, String evidence, String reason) {
    }

    private final BillingMapper billingMapper;
    private final BillingService billing;
    private final AdminAuthService audit;
    private final AdminQueryMapper queries;

    public AdminBillingService(BillingMapper billingMapper, BillingService billing, AdminAuthService audit,
            AdminQueryMapper queries) {
        this.billingMapper = billingMapper;
        this.billing = billing;
        this.audit = audit;
        this.queries = queries;
    }

    public List<PendingView> pending(AdminPrincipal admin) {
        admin.require("credits");
        return billingMapper.pendingReconciliation(200).stream()
                .map(a -> new PendingView(a, billing.usages(a.id()), billing.mediaUnits(a.id()))).toList();
    }

    /** 任一计费单元的逐请求计量：供应商原始值、映射后四类 token 与精确积分（真实模型联调时核对 usage 映射）。 */
    public UnitDetail detail(AdminPrincipal admin, long authorizationId) {
        admin.require("credits");
        return new UnitDetail(billing.authorization(authorizationId), queries.usageEvidence(authorizationId),
                billing.mediaUnits(authorizationId));
    }

    public PendingView resolveUsage(AdminPrincipal admin, long authorizationId, long usageId, UsageEvidence in) {
        admin.require("credits");
        String reason = requireText(in.reason(), "请填写处理原因");
        String evidence = requireText(in.evidence(), "请填写证据来源（供应商账单、请求查询记录等）");
        AuthorizationRow after = billing.resolveUsage(authorizationId, usageId,
                new RawUsage(true, in.input(), in.output(), in.cacheRead(), in.cacheWrite()));
        audit.audit(admin.adminId(), "BILLING_USAGE_EVIDENCE", "billing_authorization", String.valueOf(authorizationId), reason,
                "usage=" + usageId + " in=" + in.input() + " out=" + in.output() + " cr=" + in.cacheRead() + " cw=" + in.cacheWrite()
                        + " 证据：" + evidence + " → " + after.status());
        return view(after);
    }

    public PendingView waive(AdminPrincipal admin, long authorizationId, String reason) {
        admin.require("credits");
        String why = requireText(reason, "请填写平台承担的原因");
        AuthorizationRow after = billing.waivePending(authorizationId);
        audit.audit(admin.adminId(), "BILLING_WAIVE", "billing_authorization", String.valueOf(authorizationId), why,
                "settledText=" + after.settledTextMicro() + " settledMedia=" + after.settledMediaMicro() + " → " + after.status());
        return view(after);
    }

    private PendingView view(AuthorizationRow a) {
        return new PendingView(a, billing.usages(a.id()), billing.mediaUnits(a.id()));
    }

    private static String requireText(String value, String message) {
        if (value == null || value.isBlank()) {
            throw new BusinessException(ErrorCode.BAD_REQUEST, message);
        }
        return value.strip();
    }
}
