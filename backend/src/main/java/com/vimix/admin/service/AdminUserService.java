package com.vimix.admin.service;

import com.vimix.account.mapper.UserMapper;
import com.vimix.account.model.UserRow;
import com.vimix.asset.service.CapacityService;
import com.vimix.asset.service.CapacityService.Usage;
import com.vimix.common.auth.AdminPrincipal;
import com.vimix.common.web.BusinessException;
import com.vimix.common.web.ErrorCode;
import com.vimix.common.web.PageResult;
import com.vimix.credit.model.CreditModels;
import com.vimix.credit.service.CreditAccountService;
import com.vimix.credit.service.CreditAccountService.CreditSummary;
import com.vimix.membership.service.MembershipService;
import com.vimix.membership.service.MembershipService.Effective;
import java.time.Clock;
import java.util.UUID;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;

/** 后台用户与会员查看；人工调整积分须填写原因并记录审计。 */
@Service
public class AdminUserService {

    public record UserSummary(long id, String accountName, String nickname, String email, String phone, String status,
            boolean isDev, java.time.Instant createdAt) {
    }

    public record UserDetail(UserSummary user, Effective membership, CreditSummary credits, Usage usage) {
    }

    private final UserMapper users;
    private final MembershipService membership;
    private final CreditAccountService credits;
    private final CapacityService capacity;
    private final AdminAuthService audit;
    private final TransactionTemplate transactions;
    private final Clock clock;

    public AdminUserService(UserMapper users, MembershipService membership, CreditAccountService credits,
            CapacityService capacity, AdminAuthService audit, TransactionTemplate transactions, Clock clock) {
        this.users = users;
        this.membership = membership;
        this.credits = credits;
        this.capacity = capacity;
        this.audit = audit;
        this.transactions = transactions;
        this.clock = clock;
    }

    public PageResult<UserSummary> search(AdminPrincipal admin, String keyword, int page, int pageSize) {
        admin.require("users");
        int size = PageResult.clampSize(pageSize);
        String kw = keyword == null || keyword.isBlank() ? null : keyword.trim();
        return new PageResult<>(users.search(kw, size, PageResult.offset(page, size)).stream().map(AdminUserService::summary)
                .toList(), users.count(kw), Math.max(page, 1), size);
    }

    public UserDetail detail(AdminPrincipal admin, long userId) {
        admin.require("users");
        UserRow user = users.findById(userId).orElseThrow(BusinessException::notFound);
        return new UserDetail(summary(user), membership.effective(userId), credits.summary(userId), capacity.usage(userId));
    }

    public UserDetail setStatus(AdminPrincipal admin, long userId, String status, String reason) {
        admin.require("users");
        if (!"ACTIVE".equals(status) && !"DISABLED".equals(status)) {
            throw new BusinessException(ErrorCode.BAD_REQUEST, "状态无效");
        }
        requireReason(reason);
        users.findById(userId).orElseThrow(BusinessException::notFound);
        users.updateStatus(userId, status, clock.instant());
        audit.audit(admin.adminId(), "USER_STATUS", "user", String.valueOf(userId), reason, status);
        return detail(admin, userId);
    }

    /** 有来源的人工补偿：以 ADJUSTMENT 批次入账，记录原因与操作者。 */
    public UserDetail grantCredits(AdminPrincipal admin, long userId, long points, String reason) {
        admin.require("credits");
        requireReason(reason);
        if (points <= 0 || points > 1_000_000) {
            throw new BusinessException(ErrorCode.BAD_REQUEST, "补偿积分需为 1—1000000");
        }
        users.findById(userId).orElseThrow(BusinessException::notFound);
        String ref = "adj:" + UUID.randomUUID();
        transactions.executeWithoutResult(status -> credits.credit(userId, "ADJUSTMENT", ref, points * CreditModels.MICRO,
                admin.operator(), false, reason));
        audit.audit(admin.adminId(), "CREDIT_ADJUST", "user", String.valueOf(userId), reason, "+" + points + " 积分 " + ref);
        return detail(admin, userId);
    }

    private static void requireReason(String reason) {
        if (reason == null || reason.isBlank() || reason.length() > 500) {
            throw new BusinessException(ErrorCode.BAD_REQUEST, "请填写操作原因（500 字以内）");
        }
    }

    private static UserSummary summary(UserRow u) {
        return new UserSummary(u.id(), u.accountName(), u.nickname(), u.email(), u.phone(), u.status(), u.isDev(),
                u.createdAt());
    }
}
