package com.vimix.admin.service;

import com.vimix.admin.mapper.AdminQueryMapper;
import com.vimix.common.auth.AdminPrincipal;
import com.vimix.common.web.BusinessException;
import com.vimix.common.web.ErrorCode;
import com.vimix.common.web.GeneratedId;
import com.vimix.credit.mapper.OrderMapper;
import com.vimix.credit.model.OrderRows.PackageRow;
import com.vimix.credit.model.OrderRows.PaymentChannelRow;
import com.vimix.membership.mapper.MembershipMapper;
import com.vimix.membership.model.MembershipRows.PlanVersionRow;
import com.vimix.common.config.VimixProperties;
import java.time.Clock;
import java.util.List;
import org.springframework.stereotype.Service;
import tools.jackson.databind.json.JsonMapper;
import org.springframework.transaction.annotation.Transactional;

/**
 * 会员套餐、积分包与支付通道配置。改价／改权益只新增版本，不改写已购买快照；商业数值须在真实成本测试后发布。
 */
@Service
public class AdminCommerceService {

    public record PlanInput(Long planId, String code, String name, Integer levelRank, String badgeColor, long priceMinor,
            String currency, int periodDays, int creatorLimit, int assetImageLimit, int assetVideoLimit,
            int assetAudioLimit, int assetTextLimit, long maxImageBytes, long maxVideoBytes, long maxAudioBytes,
            int maxVideoSeconds, int maxAudioSeconds, long storageBytes, Integer workRetentionDays, boolean workPermanent,
            int recoveryDays, long cycleGrantPoints, boolean purchasable, String reason) {
    }

    public record PackageInput(Long packageId, String code, String name, long priceMinor, String currency, long points,
            String reason) {
    }

    /** config（易支付）：gateway／payTypes／notifyBaseUrl／returnUrl；merchantId 为商户 pid，secretEnv 为商户密钥变量名。 */
    public record ChannelInput(String provider, String status, String merchantId, String secretEnv,
            java.util.Map<String, Object> config, String reason) {
    }

    private final AdminQueryMapper mapper;
    private final MembershipMapper membership;
    private final OrderMapper orders;
    private final AdminAuthService audit;
    private final Clock clock;
    private final VimixProperties properties;
    private final JsonMapper json;

    public AdminCommerceService(AdminQueryMapper mapper, MembershipMapper membership, OrderMapper orders,
            AdminAuthService audit, Clock clock, VimixProperties properties, JsonMapper json) {
        this.properties = properties;
        this.json = json;
        this.mapper = mapper;
        this.membership = membership;
        this.orders = orders;
        this.audit = audit;
        this.clock = clock;
    }

    public List<PlanVersionRow> plans(AdminPrincipal admin) {
        admin.require("plans");
        return membership.allVersions();
    }

    @Transactional
    public PlanVersionRow savePlanVersion(AdminPrincipal admin, PlanInput in) {
        admin.require("plans");
        if (in.periodDays() < 1 || in.recoveryDays() < 0 || in.priceMinor() < 0 || in.creatorLimit() < 0
                || (!in.workPermanent() && (in.workRetentionDays() == null || in.workRetentionDays() < 1))) {
            throw new BusinessException(ErrorCode.BAD_REQUEST, "套餐参数无效");
        }
        long planId;
        if (in.planId() == null) {
            GeneratedId key = new GeneratedId();
            mapper.insertPlan(key, in.code(), in.name(), in.levelRank() == null ? 10 : in.levelRank(), in.badgeColor(),
                    clock.instant());
            planId = key.value();
        } else {
            planId = in.planId();
        }
        int version = mapper.maxPlanVersion(planId) + 1;
        PlanVersionRow row = new PlanVersionRow(0, planId, null, null, 0, false, null, version, in.priceMinor(),
                in.currency() == null ? "CNY" : in.currency(), in.periodDays(), in.creatorLimit(), in.assetImageLimit(),
                in.assetVideoLimit(), in.assetAudioLimit(), in.assetTextLimit(), in.maxImageBytes(), in.maxVideoBytes(),
                in.maxAudioBytes(), in.maxVideoSeconds(), in.maxAudioSeconds(), in.storageBytes(),
                in.workPermanent() ? null : in.workRetentionDays(), in.workPermanent(), in.recoveryDays(),
                in.cycleGrantPoints() * 1_000_000L, in.purchasable(), true);
        mapper.insertPlanVersion(row, version, clock.instant());
        audit.audit(admin.adminId(), "PLAN_VERSION", "plan", String.valueOf(planId), in.reason(), "v" + version);
        return membership.currentVersions().stream().filter(v -> v.planId() == planId).findFirst().orElseThrow();
    }

    public void setPlanVersionEnabled(AdminPrincipal admin, long versionId, boolean enabled, String reason) {
        admin.require("plans");
        mapper.setPlanVersionEnabled(versionId, enabled);
        audit.audit(admin.adminId(), "PLAN_ENABLE", "plan_version", String.valueOf(versionId), reason, String.valueOf(enabled));
    }

    public List<PackageRow> packages(AdminPrincipal admin) {
        admin.require("plans");
        return orders.allPackages();
    }

    @Transactional
    public void savePackage(AdminPrincipal admin, PackageInput in) {
        admin.require("plans");
        if (in.points() <= 0 || in.priceMinor() <= 0) {
            throw new BusinessException(ErrorCode.BAD_REQUEST, "积分包价格与积分数需为正数");
        }
        long packageId;
        if (in.packageId() == null) {
            GeneratedId key = new GeneratedId();
            mapper.insertPackage(key, in.code(), in.name(), clock.instant());
            packageId = key.value();
        } else {
            packageId = in.packageId();
        }
        int version = mapper.maxPackageVersion(packageId) + 1;
        mapper.insertPackageVersion(packageId, version, in.priceMinor(), in.currency() == null ? "CNY" : in.currency(),
                in.points() * 1_000_000L, clock.instant());
        audit.audit(admin.adminId(), "PACKAGE_VERSION", "package", String.valueOf(packageId), in.reason(), "v" + version);
    }

    public void setPackageEnabled(AdminPrincipal admin, long versionId, boolean enabled, String reason) {
        admin.require("plans");
        mapper.setPackageVersionEnabled(versionId, enabled);
        audit.audit(admin.adminId(), "PACKAGE_ENABLE", "package_version", String.valueOf(versionId), reason, String.valueOf(enabled));
    }

    public List<PaymentChannelRow> paymentChannels(AdminPrincipal admin) {
        admin.require("channels");
        return orders.channels();
    }

    public void savePaymentChannel(AdminPrincipal admin, String channel, ChannelInput in) {
        admin.require("channels");
        if (!List.of("NONE", "DEV_SANDBOX", "EPAY").contains(in.provider())) {
            throw new BusinessException(ErrorCode.BAD_REQUEST, "支付通道支持：未配置、本机开发沙箱、易支付");
        }
        java.util.Map<String, Object> cfg = in.config() == null ? java.util.Map.of() : in.config();
        if ("EPAY".equals(in.provider())) {
            String gateway = cfg.get("gateway") == null ? "" : String.valueOf(cfg.get("gateway")).strip();
            if (!gateway.startsWith("https://") && !(properties.isLocal() && gateway.startsWith("http://"))) {
                throw new BusinessException(ErrorCode.BAD_REQUEST, "易支付网关地址需为 https");
            }
            if (in.merchantId() == null || in.merchantId().isBlank() || in.secretEnv() == null
                    || !in.secretEnv().matches("^[A-Za-z_][A-Za-z0-9_]*$")) {
                throw new BusinessException(ErrorCode.BAD_REQUEST, "易支付需填写商户 ID 与商户密钥的环境变量名");
            }
        }
        orders.updateChannel(channel, in.provider(), "NONE".equals(in.provider()) ? "UNCONFIGURED" : in.status(),
                in.merchantId(), in.secretEnv(), cfg.isEmpty() ? null : json.writeValueAsString(cfg), clock.instant());
        audit.audit(admin.adminId(), "PAYMENT_CHANNEL", "payment_channel", channel, in.reason(), in.provider());
    }
}
