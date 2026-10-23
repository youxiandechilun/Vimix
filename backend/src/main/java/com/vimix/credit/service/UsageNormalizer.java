package com.vimix.credit.service;

import java.math.BigDecimal;
import java.math.MathContext;

/**
 * 管理员原始证据对账：把供应商 usage 归入互斥的 U／O／R／W 四档并按价格版本精确计算积分。
 * 原始 input_tokens／prompt_tokens：OpenAI 两协议包含 cached，Anthropic 不含。
 * SDK BillingProvider 已归一化的 tokens 使用 SdkBillingPolicy，不能经过本映射再次减缓存。
 * reasoning 已包含在 output 内，不再叠加。映射版本随实测结果维护。
 */
public final class UsageNormalizer {

    public static final String MAPPING_VERSION = "sdk-0.12.1-v1";
    private static final BigDecimal MILLION = BigDecimal.valueOf(1_000_000L);

    public record RawUsage(boolean reported, Long input, Long output, Long cacheRead, Long cacheWrite) {
    }

    public record Rates(BigDecimal uncachedInput, BigDecimal output, BigDecimal cacheRead, BigDecimal cacheWrite) {

        public boolean complete() {
            return uncachedInput != null && output != null && cacheRead != null && cacheWrite != null;
        }
    }

    /** integrity: COMPLETE / MISSING / CONFLICT；非 COMPLETE 时各档与金额为空。 */
    public record Normalized(String integrity, Long uncachedInput, Long output, Long cacheRead, Long cacheWrite,
            BigDecimal exactPoints) {

        static Normalized of(String integrity) {
            return new Normalized(integrity, null, null, null, null, null);
        }
    }

    private UsageNormalizer() {
    }

    public static Normalized normalize(String protocol, RawUsage raw, Rates rates) {
        if (raw == null || !raw.reported() || raw.input() == null || raw.output() == null) {
            return Normalized.of("MISSING");
        }
        long input = raw.input();
        long output = raw.output();
        long read = raw.cacheRead() == null ? 0 : raw.cacheRead();
        long write = raw.cacheWrite() == null ? 0 : raw.cacheWrite();
        if (input < 0 || output < 0 || read < 0 || write < 0) {
            return Normalized.of("CONFLICT");
        }
        long uncached;
        switch (protocol) {
            case "anthropic-messages" -> uncached = input;
            case "openai-completions", "openai-responses" -> {
                uncached = input - read - write;
                if (uncached < 0) {
                    return Normalized.of("CONFLICT");
                }
            }
            default -> {
                return Normalized.of("CONFLICT");
            }
        }
        if (rates == null || !rates.complete()) {
            return Normalized.of("MISSING");
        }
        BigDecimal exact = BigDecimal.valueOf(uncached).multiply(rates.uncachedInput())
                .add(BigDecimal.valueOf(output).multiply(rates.output()))
                .add(BigDecimal.valueOf(read).multiply(rates.cacheRead()))
                .add(BigDecimal.valueOf(write).multiply(rates.cacheWrite()))
                .divide(MILLION, MathContext.DECIMAL128);
        return new Normalized("COMPLETE", uncached, output, read, write, exact);
    }

    /** 一个授权计费单元的累计精确积分只在此处量化一次：向上取整到 microPoint。 */
    public static long toMicroCeil(BigDecimal exactPoints) {
        return exactPoints.multiply(MILLION).setScale(0, java.math.RoundingMode.CEILING).longValueExact();
    }
}
