package com.vimix.admin.service;

import com.vimix.admin.mapper.AdminQueryMapper;
import com.vimix.common.auth.AdminPrincipal;
import com.vimix.common.web.BusinessException;
import com.vimix.common.web.ErrorCode;
import com.vimix.common.web.GeneratedId;
import com.vimix.credit.mapper.OrderMapper;
import com.vimix.credit.model.OrderRows.PackageRow;
import com.vimix.credit.model.OrderRows.PaymentChannelRow;
import com.vimix.credit.service.EpayService.EpayConfig;
import com.vimix.credit.service.PaymentSecretVault;
import com.vimix.membership.mapper.MembershipMapper;
import com.vimix.membership.model.MembershipRows.PlanVersionRow;
import com.vimix.common.config.VimixProperties;
import java.time.Clock;
import java.net.URI;
import java.util.List;
import java.util.Objects;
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

    /** secret 仅用于写入；空值保留已配置密钥，不回传也不写入审计。 */
    public record ChannelInput(String provider, String status, String merchantId, String secret,
            EpayConfig config, String reason) {
        @Override
        public String toString() {
            return "ChannelInput[provider=" + provider + ", status=" + status + ", secret=REDACTED]";
        }
    }

    /** 支付配置公开投影不包含密钥密文和历史环境变量名。 */
    public record PaymentChannelView(String channel, String provider, String status, String merchantId,
            boolean secretConfigured, String configJson) {
    }

    private final AdminQueryMapper mapper;
    private final MembershipMapper membership;
    private final OrderMapper orders;
    private final AdminAuthService audit;
    private final Clock clock;
    private final VimixProperties properties;
    private final JsonMapper json;
    private final PaymentSecretVault paymentSecrets;

    public AdminCommerceService(AdminQueryMapper mapper, MembershipMapper membership, OrderMapper orders,
            AdminAuthService audit, Clock clock, VimixProperties properties, JsonMapper json,
            PaymentSecretVault paymentSecrets) {
        this.paymentSecrets = paymentSecrets;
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

    public List<PaymentChannelView> paymentChannels(AdminPrincipal admin) {
        admin.require("channels");
        return orders.channels().stream().map(row -> new PaymentChannelView(row.channel(), row.provider(), row.status(),
                row.merchantId(), row.isEpay() && hasSecret(row), row.configJson())).toList();
    }

    @Transactional
    public void savePaymentChannel(AdminPrincipal admin, String channel, ChannelInput in) {
        admin.require("channels");
        if (in.provider() == null || !List.of("NONE", "DEV_SANDBOX", "EPAY").contains(in.provider())) {
            throw new BusinessException(ErrorCode.BAD_REQUEST, "支付通道支持：未配置、本机开发沙箱、易支付");
        }
        if (!"NONE".equals(in.provider()) && !List.of("ACTIVE", "DISABLED").contains(Objects.toString(in.status(), ""))) {
            throw new BusinessException(ErrorCode.BAD_REQUEST, "请选择启用或停用状态");
        }
        if ("DEV_SANDBOX".equals(in.provider()) && !properties.isLocal()) {
            throw new BusinessException(ErrorCode.BAD_REQUEST, "开发沙箱仅限本机环境使用");
        }
        String reason = in.reason() == null ? "" : in.reason().strip();
        if (reason.isBlank() || reason.length() > 500) throw new BusinessException(ErrorCode.BAD_REQUEST, "请填写 1 至 500 字的修改原因");
        PaymentChannelRow existing = orders.lockChannel(channel).orElseThrow(BusinessException::notFound);
        String canonicalChannel = existing.channel();
        String merchantId = in.merchantId() == null ? null : in.merchantId().strip();
        if (merchantId != null && merchantId.length() > 64) throw new BusinessException(ErrorCode.BAD_REQUEST, "商户号不能超过 64 字");
        String ciphertext = null;
        EpayConfig config = null;
        if ("EPAY".equals(in.provider())) {
            ciphertext = existing.secretCiphertext();
            config = validatePaymentConfig(in.config());
            if (merchantId == null || merchantId.isBlank()) throw new BusinessException(ErrorCode.BAD_REQUEST, "请填写易支付商户 ID");
            String secret = in.secret() == null ? "" : in.secret().strip();
            if (!secret.isEmpty()) {
                if (secret.length() > 512 || secret.chars().anyMatch(Character::isISOControl)) {
                    throw new BusinessException(ErrorCode.BAD_REQUEST, "商户密钥不能超过 512 字且不能含控制字符");
                }
                ciphertext = paymentSecrets.encrypt(canonicalChannel, secret, orders.configuredPaymentSecrets() > 0);
            } else if (!existing.isEpay() || !Objects.equals(existing.merchantId(), merchantId) || !hasSecret(existing)) {
                throw new BusinessException(ErrorCode.BAD_REQUEST, "首次配置或更换商户时请填写商户密钥");
            }
            // 留空保留时也检查主密钥与密文可用，避免将不可解密的通道继续启用。
            paymentSecrets.decrypt(canonicalChannel, ciphertext);
        }
        reason = paymentAuditReason(reason, existing, in.secret(), ciphertext);
        int changed = orders.updateChannel(canonicalChannel, in.provider(), "NONE".equals(in.provider()) ? "UNCONFIGURED" : in.status(),
                merchantId, ciphertext, config == null ? null : json.writeValueAsString(config), clock.instant());
        if (changed != 1) throw new BusinessException(ErrorCode.CONFLICT);
        audit.audit(admin.adminId(), "PAYMENT_CHANNEL", "payment_channel", canonicalChannel, reason, in.provider());
    }

    private String paymentAuditReason(String reason, PaymentChannelRow existing, String newSecret, String newCiphertext) {
        String safe = reason;
        if (hasSecret(existing)) {
            try {
                String oldSecret = paymentSecrets.decrypt(existing.channel(), existing.secretCiphertext());
                safe = safe.replace(oldSecret, "[密钥已隐藏]").replace(existing.secretCiphertext(), "[密钥已隐藏]");
            } catch (BusinessException ex) {
                // 清除损坏或主密钥丢失的旧密钥时仍允许关闭支付，但不能审计未经检查的自由文本。
                return "支付配置已更新；原密钥不可用，修改原因已隐藏";
            }
        }
        if (newSecret != null && !newSecret.isBlank()) safe = safe.replace(newSecret.strip(), "[密钥已隐藏]");
        if (newCiphertext != null) safe = safe.replace(newCiphertext, "[密钥已隐藏]");
        return safe;
    }

    private EpayConfig validatePaymentConfig(EpayConfig config) {
        if (config == null) throw new BusinessException(ErrorCode.BAD_REQUEST, "请填写易支付网关配置");
        String gateway = paymentUrl(config.gateway(), true);
        List<String> types = config.payTypes();
        if (types == null || types.isEmpty() || types.size() > 3 || types.stream().anyMatch(type ->
                type == null || !List.of("alipay", "wxpay", "qqpay").contains(type))) {
            throw new BusinessException(ErrorCode.BAD_REQUEST, "请选择支持的支付方式");
        }
        return new EpayConfig(gateway, types.stream().distinct().toList(), paymentUrl(config.notifyBaseUrl(), false),
                paymentUrl(config.returnUrl(), false));
    }

    private String paymentUrl(String input, boolean required) {
        if (input == null || input.isBlank()) {
            if (required) throw new BusinessException(ErrorCode.BAD_REQUEST, "请填写易支付网关地址");
            return null;
        }
        try {
            URI uri = URI.create(input.strip());
            if (input.length() > 2000 || uri.getHost() == null || uri.getUserInfo() != null || uri.getFragment() != null
                    || !("https".equalsIgnoreCase(uri.getScheme()) || properties.isLocal() && "http".equalsIgnoreCase(uri.getScheme()))) {
                throw new IllegalArgumentException();
            }
            return uri.toString();
        } catch (IllegalArgumentException ex) {
            throw new BusinessException(ErrorCode.BAD_REQUEST, "支付地址需为完整 HTTPS 地址，本机允许 HTTP");
        }
    }

    private static boolean hasSecret(PaymentChannelRow row) {
        return row.secretCiphertext() != null && !row.secretCiphertext().isBlank();
    }
}
