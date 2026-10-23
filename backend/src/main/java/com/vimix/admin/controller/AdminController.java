package com.vimix.admin.controller;

import com.vimix.account.model.AuthModels.DevMailRow;
import com.vimix.account.model.AuthModels.PolicyRow;
import com.vimix.admin.mapper.AdminQueryMapper.CostRow;
import com.vimix.admin.mapper.AdminQueryMapper.CreditStatRow;
import com.vimix.admin.mapper.AdminQueryMapper.TaskAdminRow;
import com.vimix.admin.model.AdminRows.AuditRow;
import com.vimix.admin.service.AdminAuthService;
import com.vimix.admin.service.AdminBillingService;
import com.vimix.admin.service.AdminBillingService.PendingView;
import com.vimix.admin.service.AdminBillingService.UsageEvidence;
import com.vimix.admin.service.AdminAuthService.AdminLogin;
import com.vimix.admin.service.AdminCommerceService;
import com.vimix.admin.service.AdminCommerceService.PackageInput;
import com.vimix.admin.service.AdminCommerceService.PlanInput;
import com.vimix.admin.service.AdminCommerceService.PaymentChannelView;
import com.vimix.admin.service.AdminModelService;
import com.vimix.admin.service.AdminModelService.ModelView;
import com.vimix.admin.service.AdminModelService.PriceInput;
import com.vimix.modelcfg.service.ModelConnectionService.ConnectionInput;
import com.vimix.admin.service.AdminOpsService;
import com.vimix.admin.service.AdminOpsService.AccessConfig;
import com.vimix.admin.service.AdminUserService;
import com.vimix.admin.service.AdminUserService.UserDetail;
import com.vimix.admin.service.AdminUserService.UserSummary;
import com.vimix.common.auth.AdminPrincipal;
import com.vimix.common.web.ApiResponse;
import com.vimix.common.web.PageResult;
import com.vimix.credit.model.OrderRows.OrderRow;
import com.vimix.credit.model.OrderRows.PackageRow;
import com.vimix.membership.model.MembershipRows.PlanVersionRow;
import com.vimix.modelcfg.model.ModelRows.ModelRow;
import jakarta.servlet.http.HttpServletRequest;
import java.time.LocalDate;
import java.util.List;
import java.util.Set;
import org.springframework.format.annotation.DateTimeFormat;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import tools.jackson.databind.JsonNode;

/** 管理后台 API；每个操作在服务层校验权限码并记录审计。 */
@RestController
@RequestMapping("/api/admin")
public class AdminController {

    public record LoginRequest(String username, String password) {
    }

    public record Me(long adminId, String displayName, Set<String> permissions) {
    }

    public record ReasonRequest(String reason, Boolean enabled, String status, Long points) {
    }

    public record ModelSaveRequest(ModelRow model, String reason, ConnectionInput connection) {
    }

    private final AdminAuthService auth;
    private final AdminUserService users;
    private final AdminCommerceService commerce;
    private final AdminModelService models;
    private final AdminOpsService ops;
    private final AdminBillingService billing;

    public AdminController(AdminAuthService auth, AdminUserService users, AdminCommerceService commerce,
            AdminModelService models, AdminOpsService ops, AdminBillingService billing) {
        this.auth = auth;
        this.users = users;
        this.commerce = commerce;
        this.models = models;
        this.ops = ops;
        this.billing = billing;
    }

    @PostMapping("/auth/login")
    public ApiResponse<AdminLogin> login(@RequestBody LoginRequest request) {
        return ApiResponse.ok(auth.login(request.username(), request.password()));
    }

    @GetMapping("/me")
    public ApiResponse<Me> me(AdminPrincipal admin) {
        return ApiResponse.ok(new Me(admin.adminId(), admin.displayName(), admin.permissions()));
    }

    @PostMapping("/auth/logout")
    public ApiResponse<Void> logout(HttpServletRequest request) {
        String header = request.getHeader("Authorization");
        auth.logout(header == null ? "" : header.substring(Math.min(header.length(), 7)));
        return ApiResponse.ok(null);
    }

    @GetMapping("/users")
    public ApiResponse<PageResult<UserSummary>> users(AdminPrincipal admin, @RequestParam(required = false) String keyword,
            @RequestParam(defaultValue = "1") int page, @RequestParam(defaultValue = "20") int pageSize) {
        return ApiResponse.ok(users.search(admin, keyword, page, pageSize));
    }

    @GetMapping("/users/{id}")
    public ApiResponse<UserDetail> user(AdminPrincipal admin, @PathVariable long id) {
        return ApiResponse.ok(users.detail(admin, id));
    }

    @PostMapping("/users/{id}/status")
    public ApiResponse<UserDetail> userStatus(AdminPrincipal admin, @PathVariable long id, @RequestBody ReasonRequest r) {
        return ApiResponse.ok(users.setStatus(admin, id, r.status(), r.reason()));
    }

    @PostMapping("/users/{id}/credits")
    public ApiResponse<UserDetail> grant(AdminPrincipal admin, @PathVariable long id, @RequestBody ReasonRequest r) {
        return ApiResponse.ok(users.grantCredits(admin, id, r.points() == null ? 0 : r.points(), r.reason()));
    }

    @GetMapping("/plans")
    public ApiResponse<List<PlanVersionRow>> plans(AdminPrincipal admin) {
        return ApiResponse.ok(commerce.plans(admin));
    }

    @PostMapping("/plans")
    public ApiResponse<PlanVersionRow> savePlan(AdminPrincipal admin, @RequestBody PlanInput input) {
        return ApiResponse.ok(commerce.savePlanVersion(admin, input));
    }

    @PostMapping("/plan-versions/{id}/enabled")
    public ApiResponse<Void> planEnabled(AdminPrincipal admin, @PathVariable long id, @RequestBody ReasonRequest r) {
        commerce.setPlanVersionEnabled(admin, id, Boolean.TRUE.equals(r.enabled()), r.reason());
        return ApiResponse.ok(null);
    }

    @GetMapping("/packages")
    public ApiResponse<List<PackageRow>> packages(AdminPrincipal admin) {
        return ApiResponse.ok(commerce.packages(admin));
    }

    @PostMapping("/packages")
    public ApiResponse<List<PackageRow>> savePackage(AdminPrincipal admin, @RequestBody PackageInput input) {
        commerce.savePackage(admin, input);
        return ApiResponse.ok(commerce.packages(admin));
    }

    @PostMapping("/package-versions/{id}/enabled")
    public ApiResponse<Void> packageEnabled(AdminPrincipal admin, @PathVariable long id, @RequestBody ReasonRequest r) {
        commerce.setPackageEnabled(admin, id, Boolean.TRUE.equals(r.enabled()), r.reason());
        return ApiResponse.ok(null);
    }

    @GetMapping("/payment-channels")
    public ApiResponse<List<PaymentChannelView>> paymentChannels(AdminPrincipal admin) {
        return ApiResponse.ok(commerce.paymentChannels(admin));
    }

    @PutMapping("/payment-channels/{channel}")
    public ApiResponse<List<PaymentChannelView>> savePaymentChannel(AdminPrincipal admin, @PathVariable String channel,
            @RequestBody AdminCommerceService.ChannelInput input) {
        commerce.savePaymentChannel(admin, channel, input);
        return ApiResponse.ok(commerce.paymentChannels(admin));
    }

    @GetMapping("/models")
    public ApiResponse<List<ModelView>> models(AdminPrincipal admin) {
        return ApiResponse.ok(models.list(admin));
    }

    @PostMapping("/models")
    public ApiResponse<ModelView> saveModel(AdminPrincipal admin, @RequestBody ModelSaveRequest request) {
        return ApiResponse.ok(models.save(admin, request.model(), request.reason(), request.connection()));
    }

    @PostMapping("/models/{id}/enabled")
    public ApiResponse<ModelView> modelEnabled(AdminPrincipal admin, @PathVariable long id, @RequestBody ReasonRequest r) {
        return ApiResponse.ok(models.setEnabled(admin, id, Boolean.TRUE.equals(r.enabled()), r.reason()));
    }

    @PostMapping("/models/{id}/default")
    public ApiResponse<ModelView> modelDefault(AdminPrincipal admin, @PathVariable long id, @RequestBody ReasonRequest r) {
        return ApiResponse.ok(models.setDefault(admin, id, r.reason()));
    }

    @PostMapping("/models/{id}/prices")
    public ApiResponse<ModelView> addPrice(AdminPrincipal admin, @PathVariable long id, @RequestBody PriceInput input) {
        return ApiResponse.ok(models.addPrice(admin, id, input));
    }

    @GetMapping("/access")
    public ApiResponse<AccessConfig> access(AdminPrincipal admin) {
        return ApiResponse.ok(ops.access(admin));
    }

    @PostMapping("/access/methods/{method}")
    public ApiResponse<AccessConfig> method(AdminPrincipal admin, @PathVariable String method, @RequestBody ReasonRequest r) {
        return ApiResponse.ok(ops.setMethod(admin, method, Boolean.TRUE.equals(r.enabled()), r.reason()));
    }

    @PutMapping("/access/channels/{channel}")
    public ApiResponse<AccessConfig> channel(AdminPrincipal admin, @PathVariable String channel,
            @RequestBody AdminOpsService.ChannelInput input) {
        return ApiResponse.ok(ops.setChannel(admin, channel, input));
    }

    @PostMapping("/access/channels/{channel}/test")
    public ApiResponse<AccessConfig> testChannel(AdminPrincipal admin, @PathVariable String channel,
            @RequestParam(required = false) String target) {
        return ApiResponse.ok(ops.testChannel(admin, channel, target));
    }

    @PutMapping("/access/policy")
    public ApiResponse<AccessConfig> policy(AdminPrincipal admin, @RequestBody PolicyRow policy,
            @RequestParam(required = false) String reason) {
        return ApiResponse.ok(ops.setPolicy(admin, policy, reason));
    }

    @GetMapping("/dev-mailbox")
    public ApiResponse<List<DevMailRow>> devMailbox(AdminPrincipal admin) {
        return ApiResponse.ok(ops.devMailbox(admin));
    }

    @GetMapping("/tasks")
    public ApiResponse<PageResult<TaskAdminRow>> tasks(AdminPrincipal admin, @RequestParam(required = false) String status,
            @RequestParam(required = false) String type, @RequestParam(defaultValue = "1") int page,
            @RequestParam(defaultValue = "20") int pageSize) {
        return ApiResponse.ok(ops.tasks(admin, status, type, page, pageSize));
    }

    @GetMapping("/costs")
    public ApiResponse<PageResult<CostRow>> costs(AdminPrincipal admin, @RequestParam(defaultValue = "1") int page,
            @RequestParam(defaultValue = "20") int pageSize) {
        return ApiResponse.ok(ops.costs(admin, page, pageSize));
    }

    @GetMapping("/reconciliations")
    public ApiResponse<List<PendingView>> reconciliations(AdminPrincipal admin) {
        return ApiResponse.ok(billing.pending(admin));
    }

    @GetMapping("/billing-units/{id}")
    public ApiResponse<AdminBillingService.UnitDetail> billingUnit(AdminPrincipal admin, @PathVariable long id) {
        return ApiResponse.ok(billing.detail(admin, id));
    }

    @PostMapping("/reconciliations/{id}/usages/{usageId}")
    public ApiResponse<PendingView> resolveUsage(AdminPrincipal admin, @PathVariable long id, @PathVariable long usageId,
            @RequestBody UsageEvidence evidence) {
        return ApiResponse.ok(billing.resolveUsage(admin, id, usageId, evidence));
    }

    @PostMapping("/reconciliations/{id}/waive")
    public ApiResponse<PendingView> waive(AdminPrincipal admin, @PathVariable long id, @RequestBody ReasonRequest r) {
        return ApiResponse.ok(billing.waive(admin, id, r.reason()));
    }

    @GetMapping("/credit-stats")
    public ApiResponse<List<CreditStatRow>> creditStats(AdminPrincipal admin) {
        return ApiResponse.ok(ops.creditStats(admin));
    }

    @GetMapping("/orders")
    public ApiResponse<PageResult<OrderRow>> orders(AdminPrincipal admin, @RequestParam(required = false) Long userId,
            @RequestParam(required = false) String status, @RequestParam(defaultValue = "1") int page,
            @RequestParam(defaultValue = "20") int pageSize,
            @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate startDate,
            @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate endDate) {
        return ApiResponse.ok(ops.orders(admin, userId, status, page, pageSize, startDate, endDate));
    }

    @GetMapping("/audits")
    public ApiResponse<PageResult<AuditRow>> audits(AdminPrincipal admin, @RequestParam(defaultValue = "1") int page,
            @RequestParam(defaultValue = "20") int pageSize) {
        return ApiResponse.ok(ops.audits(admin, page, pageSize));
    }

    @GetMapping("/host")
    public ApiResponse<JsonNode> host(AdminPrincipal admin) {
        return ApiResponse.ok(ops.hostStatus(admin));
    }
}
