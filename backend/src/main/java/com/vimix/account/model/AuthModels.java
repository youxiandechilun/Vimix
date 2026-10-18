package com.vimix.account.model;

import java.time.Instant;

/** 账号域的数据库行与枚举。 */
public final class AuthModels {

    private AuthModels() {
    }

    public enum Channel { EMAIL, SMS }

    public enum Purpose { REGISTER, LOGIN, BIND, RECOVER }

    public enum RegistrationMethod { PASSWORD, EMAIL, PHONE }

    public record VerificationRow(
            long id, String channel, String target, String purpose, Long userId, String codeHash,
            int attempts, Instant createdAt, Instant expiresAt, Instant consumedAt, Instant invalidatedAt) {

        public boolean usable(Instant now) {
            return consumedAt == null && invalidatedAt == null && expiresAt.isAfter(now);
        }
    }

    public record PolicyRow(int codeLength, int ttlSeconds, int resendSeconds, int maxAttempts) {
    }

    /** provider：NONE / DEV_MAILBOX / SMTP / HTTP_SMS；configJson 为非密钥参数，密钥值按 secretEnv 解析。 */
    public record ChannelRow(String channel, String provider, String status, String sender, String secretEnv,
            String configJson, Instant lastTestAt, String lastTestResult) {

        public boolean usable() {
            return !"NONE".equals(provider) && "VERIFIED".equals(status);
        }

        public boolean isDevMailbox() {
            return "DEV_MAILBOX".equals(provider);
        }
    }

    public record MethodRow(String method, boolean enabled) {
    }

    public record DevMailRow(long id, String channel, String target, String content, Instant createdAt) {
    }
}
