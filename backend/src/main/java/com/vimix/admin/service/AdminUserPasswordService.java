package com.vimix.admin.service;

import com.vimix.account.mapper.SessionMapper;
import com.vimix.account.mapper.UserMapper;
import com.vimix.account.service.AuthService;
import com.vimix.common.auth.AdminPrincipal;
import com.vimix.common.web.BusinessException;
import com.vimix.common.web.ErrorCode;
import java.time.Clock;
import org.springframework.dao.ConcurrencyFailureException;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;

/** 管理员重置用户密码，并撤销已有登录会话；不改变账号启停状态。 */
@Service
public class AdminUserPasswordService {
    private final UserMapper users;
    private final SessionMapper sessions;
    private final PasswordEncoder passwords;
    private final AdminAuthService audit;
    private final Clock clock;
    private final TransactionTemplate transactions;

    public AdminUserPasswordService(UserMapper users, SessionMapper sessions, PasswordEncoder passwords,
            AdminAuthService audit, Clock clock, TransactionTemplate transactions) {
        this.users = users;
        this.sessions = sessions;
        this.passwords = passwords;
        this.audit = audit;
        this.clock = clock;
        this.transactions = transactions;
    }

    public void resetPassword(AdminPrincipal admin, long userId, String newPassword, String reason) {
        admin.require("users");
        if (userId <= 0) {
            throw new BusinessException(ErrorCode.BAD_REQUEST, "请选择要重置密码的用户");
        }
        AuthService.validatePassword(newPassword);
        String trimmedReason = reason == null ? "" : reason.trim();
        if (trimmedReason.isBlank() || trimmedReason.length() > 500) {
            throw new BusinessException(ErrorCode.BAD_REQUEST, "请填写重置原因（500 字以内）");
        }
        // 管理员误把新密码填入原因时，审计也不保存明文密码。
        String auditReason = reason.replace(newPassword, "[密码已隐藏]").trim();
        try {
            transactions.executeWithoutResult(status -> {
                users.findById(userId).orElseThrow(BusinessException::notFound);
                if (users.updatePassword(userId, passwords.encode(newPassword), clock.instant()) != 1) {
                    throw changed();
                }
                sessions.deleteByUserId(userId);
                audit.audit(admin.adminId(), "USER_PASSWORD_RESET", "user", String.valueOf(userId), auditReason,
                        "已重置用户密码并撤销全部已有登录会话");
            });
        } catch (ConcurrencyFailureException ex) {
            throw changed();
        }
    }

    private static BusinessException changed() {
        return new BusinessException(ErrorCode.CONFLICT, "密码重置未完成，用户信息可能已发生变化，请刷新后重试");
    }
}
