package com.vimix.admin.service;

import com.vimix.account.mapper.VerificationMapper;
import com.vimix.account.service.MessageChannelService;
import com.vimix.account.model.AuthModels.ChannelRow;
import com.vimix.account.model.AuthModels.DevMailRow;
import com.vimix.account.model.AuthModels.MethodRow;
import com.vimix.account.model.AuthModels.PolicyRow;
import com.vimix.admin.mapper.AdminMapper;
import com.vimix.admin.mapper.AdminQueryMapper;
import com.vimix.admin.mapper.AdminQueryMapper.CostRow;
import com.vimix.admin.mapper.AdminQueryMapper.CreditStatRow;
import com.vimix.admin.mapper.AdminQueryMapper.TaskAdminRow;
import com.vimix.admin.model.AdminRows.AuditRow;
import com.vimix.admin.model.AdminDateRange;
import com.vimix.agent.service.AgentHostClient;
import com.vimix.common.auth.AdminPrincipal;
import com.vimix.common.config.VimixProperties;
import com.vimix.common.web.BusinessException;
import com.vimix.common.web.ErrorCode;
import com.vimix.common.web.PageResult;
import com.vimix.credit.mapper.OrderMapper;
import com.vimix.credit.model.OrderRows.OrderRow;
import java.time.Clock;
import java.time.LocalDate;
import java.util.List;
import java.util.Set;
import org.springframework.stereotype.Service;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/** 注册方式、验证码与通道、任务／成本／审计查询、SDK 宿主状态。 */
@Service
public class AdminOpsService {

    public record AccessConfig(List<MethodRow> methods, List<ChannelRow> channels, PolicyRow policy) {
    }

    /** config：SMTP 为 host／port／security／username／fromName；HTTP_SMS 为 url／method／contentType／headers／body／successContains。 */
    public record ChannelInput(String provider, String sender, String secretEnv, java.util.Map<String, Object> config,
            String reason) {
    }

    private final VerificationMapper verification;
    private final AdminQueryMapper queries;
    private final AdminMapper adminMapper;
    private final OrderMapper orders;
    private final AgentHostClient host;
    private final AdminAuthService audit;
    private final VimixProperties properties;
    private final Clock clock;
    private final MessageChannelService messages;
    private final JsonMapper json;

    public AdminOpsService(VerificationMapper verification, AdminQueryMapper queries, AdminMapper adminMapper,
            OrderMapper orders, AgentHostClient host, AdminAuthService audit, VimixProperties properties, Clock clock,
            MessageChannelService messages, JsonMapper json) {
        this.messages = messages;
        this.json = json;
        this.verification = verification;
        this.queries = queries;
        this.adminMapper = adminMapper;
        this.orders = orders;
        this.host = host;
        this.audit = audit;
        this.properties = properties;
        this.clock = clock;
    }

    public AccessConfig access(AdminPrincipal admin) {
        admin.require("channels");
        return new AccessConfig(verification.methods(), verification.channels(), verification.policy());
    }

    /** 关闭某注册方式立即阻止新注册，不影响既有账号登录；邮箱／手机号方式需通道已验证才对客户端展示。 */
    public AccessConfig setMethod(AdminPrincipal admin, String method, boolean enabled, String reason) {
        admin.require("channels");
        if (!Set.of("PASSWORD", "EMAIL", "PHONE").contains(method)) {
            throw new BusinessException(ErrorCode.BAD_REQUEST, "注册方式无效");
        }
        verification.updateMethod(method, enabled, admin.adminId(), clock.instant());
        audit.audit(admin.adminId(), "REGISTRATION_METHOD", "method", method, reason, String.valueOf(enabled));
        return access(admin);
    }

    public AccessConfig setChannel(AdminPrincipal admin, String channel, ChannelInput in) {
        admin.require("channels");
        if (!Set.of("EMAIL", "SMS").contains(channel)) {
            throw new BusinessException(ErrorCode.BAD_REQUEST, "通道无效");
        }
        Set<String> allowed = "EMAIL".equals(channel) ? Set.of("NONE", "DEV_MAILBOX", "SMTP") : Set.of("NONE", "DEV_MAILBOX", "HTTP_SMS");
        if (!allowed.contains(in.provider())) {
            throw new BusinessException(ErrorCode.BAD_REQUEST, "EMAIL".equals(channel) ? "邮件通道支持：未配置、开发信箱、SMTP"
                    : "短信通道支持：未配置、开发信箱、HTTP 短信网关");
        }
        java.util.Map<String, Object> cfg = in.config() == null ? java.util.Map.of() : in.config();
        if ("SMTP".equals(in.provider()) && (blank(cfg.get("host")) || in.sender() == null || !in.sender().contains("@"))) {
            throw new BusinessException(ErrorCode.BAD_REQUEST, "SMTP 需填写服务器地址与发件邮箱");
        }
        if ("HTTP_SMS".equals(in.provider()) && (blank(cfg.get("url"))
                || !(String.valueOf(cfg.get("url")).startsWith("https://") || properties.isLocal() && String.valueOf(cfg.get("url")).startsWith("http://")))) {
            throw new BusinessException(ErrorCode.BAD_REQUEST, "短信网关地址需为 https");
        }
        if (in.secretEnv() != null && !in.secretEnv().isBlank() && !in.secretEnv().matches("^[A-Za-z_][A-Za-z0-9_]*$")) {
            throw new BusinessException(ErrorCode.BAD_REQUEST, "密钥只填写环境变量名");
        }
        if ("DEV_MAILBOX".equals(in.provider()) && !properties.isLocal()) {
            throw new BusinessException(ErrorCode.BAD_REQUEST, "开发信箱仅限本机环境");
        }
        verification.updateChannel(channel, in.provider(), "NONE".equals(in.provider()) ? "UNCONFIGURED" : "UNVERIFIED",
                in.sender(), blankToNull(in.secretEnv()), cfg.isEmpty() ? null : json.writeValueAsString(cfg), clock.instant());
        audit.audit(admin.adminId(), "MESSAGE_CHANNEL", "channel", channel, in.reason(), in.provider());
        return access(admin);
    }

    /** 通道测试：开发信箱写入一条测试消息；接口接受请求不等于真实送达。 */
    /** 按当前配置向 target 发送测试消息；成功（服务商受理）后通道变为已验证，可开放对应注册与登录方式。 */
    public AccessConfig testChannel(AdminPrincipal admin, String channel, String target) {
        admin.require("channels");
        ChannelRow row = verification.channel(channel);
        if (row == null || "NONE".equals(row.provider())) {
            verification.recordTest(channel, "UNCONFIGURED", "通道未配置", clock.instant());
            return access(admin);
        }
        String to = row.isDevMailbox() ? "admin-test" : target == null ? "" : target.strip();
        if (!row.isDevMailbox() && ("EMAIL".equals(channel) ? !to.matches("^[^\\s@]+@[^\\s@]+\\.[^\\s@]+$") : !to.matches("^\\+?\\d{6,15}$"))) {
            throw new BusinessException(ErrorCode.BAD_REQUEST, "EMAIL".equals(channel) ? "请填写接收测试邮件的邮箱" : "请填写接收测试短信的手机号");
        }
        try {
            String via = messages.sendTest(row, to);
            verification.recordTest(channel, "VERIFIED", "DEV_MAILBOX".equals(via) ? "开发信箱写入成功（非真实送达）"
                    : "服务商已受理测试消息（请确认已收到）", clock.instant());
        } catch (BusinessException ex) {
            verification.recordTest(channel, "FAILED", ex.getMessage().substring(0, Math.min(ex.getMessage().length(), 190)), clock.instant());
        }
        audit.audit(admin.adminId(), "MESSAGE_CHANNEL_TEST", "channel", channel, null, row.provider());
        return access(admin);
    }

    private static boolean blank(Object v) {
        return v == null || String.valueOf(v).isBlank();
    }

    private static String blankToNull(String v) {
        return v == null || v.isBlank() ? null : v.strip();
    }

    public AccessConfig setPolicy(AdminPrincipal admin, PolicyRow policy, String reason) {
        admin.require("channels");
        if (policy.codeLength() < 4 || policy.codeLength() > 8 || policy.ttlSeconds() < 60 || policy.resendSeconds() < 10
                || policy.maxAttempts() < 1 || policy.maxAttempts() > 10) {
            throw new BusinessException(ErrorCode.BAD_REQUEST, "验证码参数超出允许范围");
        }
        verification.updatePolicy(policy, clock.instant());
        audit.audit(admin.adminId(), "VERIFY_POLICY", "policy", "1", reason, policy.toString());
        return access(admin);
    }

    public List<DevMailRow> devMailbox(AdminPrincipal admin) {
        admin.require("channels");
        if (!properties.isLocal()) {
            throw new BusinessException(ErrorCode.FORBIDDEN, "开发信箱仅限本机环境");
        }
        return verification.recentDevMail(50);
    }

    public PageResult<TaskAdminRow> tasks(AdminPrincipal admin, String status, String type, int page, int pageSize) {
        admin.require("tasks");
        int size = PageResult.clampSize(pageSize);
        return new PageResult<>(queries.tasks(blank(status), blank(type), size, PageResult.offset(page, size)),
                queries.taskCount(blank(status), blank(type)), Math.max(page, 1), size);
    }

    public PageResult<CostRow> costs(AdminPrincipal admin, int page, int pageSize) {
        admin.require("credits");
        int size = PageResult.clampSize(pageSize);
        return new PageResult<>(queries.costs(size, PageResult.offset(page, size)), queries.costCount(), Math.max(page, 1), size);
    }

    public List<CreditStatRow> creditStats(AdminPrincipal admin) {
        admin.require("credits");
        return queries.creditStats();
    }

    public PageResult<OrderRow> orders(AdminPrincipal admin, Long userId, String status, int page, int pageSize) {
        return orders(admin, userId, status, page, pageSize, null, null);
    }

    public PageResult<OrderRow> orders(AdminPrincipal admin, Long userId, String status, int page, int pageSize,
            LocalDate startDate, LocalDate endDate) {
        admin.require("credits");
        AdminDateRange range = AdminDateRange.of(startDate, endDate);
        int size = PageResult.clampSize(pageSize);
        return new PageResult<>(orders.searchByDate(userId, blank(status), range.startInclusive(), range.endExclusive(), size, PageResult.offset(page, size)),
                orders.countByDate(userId, blank(status), range.startInclusive(), range.endExclusive()), Math.max(page, 1), size);
    }

    public PageResult<AuditRow> audits(AdminPrincipal admin, int page, int pageSize) {
        admin.require("audit");
        int size = PageResult.clampSize(pageSize);
        return new PageResult<>(adminMapper.audits(size, PageResult.offset(page, size)), adminMapper.auditCount(),
                Math.max(page, 1), size);
    }

    public JsonNode hostStatus(AdminPrincipal admin) {
        admin.require("models");
        return host.health();
    }

    private static String blank(String value) {
        return value == null || value.isBlank() ? null : value;
    }
}
