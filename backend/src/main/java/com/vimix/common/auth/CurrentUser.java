package com.vimix.common.auth;

/** 已认证的普通用户身份，由服务端会话解析，不接受客户端自报。 */
public record CurrentUser(long userId) {
}
