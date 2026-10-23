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

    /** 数据库投影，不可直接公开；旧 secretEnv 仅用于未编辑记录，保存后迁入加密凭据。 */
    public record ChannelRow(String channel, String provider, String status, String sender, String secretEnv,
            String configJson, Instant lastTestAt, String lastTestResult, String secretCiphertext, long configVersion) {

        @Override public String toString() { return "ChannelRow[channel=" + channel + ", secret=[REDACTED]]"; }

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
