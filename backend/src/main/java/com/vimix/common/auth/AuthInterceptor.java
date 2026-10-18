package com.vimix.common.auth;

import com.vimix.account.service.SessionService;
import com.vimix.admin.service.AdminAuthService;
import com.vimix.common.config.VimixProperties;
import com.vimix.common.web.BusinessException;
import com.vimix.common.web.ErrorCode;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.util.Optional;
import org.springframework.stereotype.Component;
import org.springframework.web.servlet.HandlerInterceptor;

/** 解析用户、管理员与内部宿主三类调用身份。公开路径由 WebConfig 排除。 */
@Component
public class AuthInterceptor implements HandlerInterceptor {

    public static final String USER_ATTR = "vimix.currentUser";
    public static final String ADMIN_ATTR = "vimix.admin";

    private final SessionService sessionService;
    private final AdminAuthService adminAuthService;
    private final VimixProperties properties;

    public AuthInterceptor(SessionService sessionService, AdminAuthService adminAuthService, VimixProperties properties) {
        this.sessionService = sessionService;
        this.adminAuthService = adminAuthService;
        this.properties = properties;
    }

    @Override
    public boolean preHandle(HttpServletRequest request, HttpServletResponse response, Object handler) {
        if ("OPTIONS".equalsIgnoreCase(request.getMethod())) {
            return true;
        }
        String path = request.getRequestURI();
        if (path.startsWith("/internal/")) {
            String token = Optional.ofNullable(request.getHeader("X-Internal-Token")).orElse("");
            if (!Tokens.constantTimeEquals(token, properties.internalToken())) {
                throw new BusinessException(ErrorCode.UNAUTHENTICATED);
            }
            return true;
        }
        String token = bearer(request).orElseThrow(() -> new BusinessException(ErrorCode.UNAUTHENTICATED));
        if (path.startsWith("/api/admin/")) {
            request.setAttribute(ADMIN_ATTR, adminAuthService.authenticate(token));
        } else {
            request.setAttribute(USER_ATTR, sessionService.authenticate(token));
        }
        return true;
    }

    static Optional<String> bearer(HttpServletRequest request) {
        String header = request.getHeader("Authorization");
        if (header != null && header.startsWith("Bearer ") && header.length() > 7) {
            return Optional.of(header.substring(7).trim());
        }
        return Optional.empty();
    }
}
