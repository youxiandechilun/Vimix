package com.vimix.admin.service;

import com.vimix.admin.mapper.AdminMapper;
import com.vimix.admin.model.AdminRows.AdminRow;
import com.vimix.common.auth.AdminPrincipal;
import com.vimix.common.auth.Tokens;
import com.vimix.common.web.BusinessException;
import com.vimix.common.web.ErrorCode;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.Arrays;
import java.util.Set;
import java.util.stream.Collectors;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;

/** 管理员登录与审计；管理员账号与用户账号分开。 */
@Service
public class AdminAuthService {

    /** 管理员会话有效期：登录后记住 7 天（关闭浏览器不失效，退出登录即作废）。 */
    static final Duration SESSION_TTL = Duration.ofDays(7);

    public record AdminLogin(String token, String displayName, Set<String> permissions) {
    }

    private final AdminMapper mapper;
    private final PasswordEncoder passwordEncoder;
    private final Clock clock;

    public AdminAuthService(AdminMapper mapper, PasswordEncoder passwordEncoder, Clock clock) {
        this.mapper = mapper;
        this.passwordEncoder = passwordEncoder;
        this.clock = clock;
    }

    public AdminLogin login(String username, String password) {
        AdminRow admin = mapper.findByUsername(username == null ? "" : username.trim())
                .filter(a -> "ACTIVE".equals(a.status()))
                .filter(a -> password != null && passwordEncoder.matches(password, a.passwordHash()))
                .orElseThrow(() -> new BusinessException(ErrorCode.LOGIN_FAILED));
        String token = Tokens.newToken();
        Instant now = clock.instant();
        mapper.insertSession(Tokens.sha256(token), admin.id(), now, now.plus(SESSION_TTL));
        audit(admin.id(), "ADMIN_LOGIN", "admin", String.valueOf(admin.id()), null, null);
        return new AdminLogin(token, admin.displayName(), permissions(admin));
    }

    public AdminPrincipal authenticate(String token) {
        AdminRow admin = mapper.findBySession(Tokens.sha256(token), clock.instant())
                .orElseThrow(() -> new BusinessException(ErrorCode.UNAUTHENTICATED));
        return new AdminPrincipal(admin.id(), admin.displayName(), permissions(admin));
    }

    public void logout(String token) {
        mapper.deleteSession(Tokens.sha256(token));
    }

    /** 记录管理员关键操作；detail 只放脱敏摘要。 */
    public void audit(Long adminId, String action, String targetType, String targetId, String reason, String detail) {
        mapper.insertAudit(adminId, action, targetType, targetId, reason,
                detail == null ? null : detail.substring(0, Math.min(detail.length(), 1000)), clock.instant());
    }

    private static Set<String> permissions(AdminRow admin) {
        return Arrays.stream(admin.permissions().split(",")).map(String::trim).filter(s -> !s.isEmpty())
                .collect(Collectors.toUnmodifiableSet());
    }
}
