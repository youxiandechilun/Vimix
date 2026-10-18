package com.vimix.common.auth;

import com.vimix.common.web.BusinessException;
import com.vimix.common.web.ErrorCode;
import java.util.Set;

/** 已认证管理员及其功能权限码。 */
public record AdminPrincipal(long adminId, String displayName, Set<String> permissions) {

    public void require(String permission) {
        if (!permissions.contains(permission)) {
            throw new BusinessException(ErrorCode.FORBIDDEN);
        }
    }

    public String operator() {
        return "admin:" + adminId;
    }
}
