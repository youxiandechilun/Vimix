package com.vimix.credit.model;

import java.time.Instant;

public final class OrderRows {

    private OrderRows() {
    }

    public record PackageRow(long id, long packageId, String code, String name, int versionNo, long priceMinor,
            String currency, long creditMicro, boolean enabled) {
    }

    /** provider：NONE / DEV_SANDBOX / EPAY；configJson 为网关地址、支付方式等非密钥参数。 */
    public record PaymentChannelRow(String channel, String provider, String status, String merchantId, String secretCiphertext,
            String configJson) {

        @Override
        public String toString() {
            return "PaymentChannelRow[channel=" + channel + ", provider=" + provider + ", status=" + status + "]";
        }

        public boolean isEpay() {
            return "EPAY".equals(provider);
        }

        public boolean active() {
            return !"NONE".equals(provider) && "ACTIVE".equals(status);
        }

        public boolean isDevSandbox() {
            return "DEV_SANDBOX".equals(provider);
        }
    }

    public record OrderRow(long id, String orderNo, long userId, String orderType, long skuVersionId, String skuName,
            long amountMinor, String currency, long creditMicro, String channel, String merchantId, String providerTxId,
            String status, String returnContext, boolean isDev, Instant expiresAt, Instant paidAt, Instant creditedAt,
            Instant createdAt) {
    }
}
