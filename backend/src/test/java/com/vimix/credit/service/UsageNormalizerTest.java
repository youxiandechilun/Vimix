package com.vimix.credit.service;

import static org.junit.jupiter.api.Assertions.assertEquals;

import com.vimix.credit.service.UsageNormalizer.Normalized;
import com.vimix.credit.service.UsageNormalizer.RawUsage;
import com.vimix.credit.service.UsageNormalizer.Rates;
import java.math.BigDecimal;
import org.junit.jupiter.api.Test;

/** 会员详细方案 4.2 的归桶算例与 3.1 的一次量化规则。 */
class UsageNormalizerTest {

    private static final Rates RATES = new Rates(new BigDecimal("2"), new BigDecimal("8"), new BigDecimal("0.5"),
            new BigDecimal("2.5"));

    @Test
    void openAiInputIncludesCachedTokens() {
        Normalized n = UsageNormalizer.normalize("openai-completions", new RawUsage(true, 1000L, 200L, 300L, 0L), RATES);
        assertEquals("COMPLETE", n.integrity());
        assertEquals(700L, n.uncachedInput());
        assertEquals(300L, n.cacheRead());
        assertEquals(200L, n.output());
    }

    @Test
    void anthropicInputIsAlreadyUncached() {
        Normalized n = UsageNormalizer.normalize("anthropic-messages", new RawUsage(true, 700L, 200L, 300L, 0L), RATES);
        assertEquals(700L, n.uncachedInput());
        assertEquals(300L, n.cacheRead());
    }

    @Test
    void reasoningIncludedInOutputIsNotAddedAgain() {
        Normalized n = UsageNormalizer.normalize("openai-responses", new RawUsage(true, 100L, 200L, 0L, 0L), RATES);
        assertEquals(200L, n.output());
    }

    @Test
    void missingUsageIsNeverZero() {
        assertEquals("MISSING", UsageNormalizer.normalize("openai-completions", new RawUsage(false, null, null, null, null),
                RATES).integrity());
        assertEquals("CONFLICT", UsageNormalizer.normalize("openai-completions", new RawUsage(true, 100L, 10L, 300L, 0L),
                RATES).integrity());
    }

    @Test
    void exactPointsAreQuantizedOnceWithCeiling() {
        Normalized n = UsageNormalizer.normalize("openai-completions", new RawUsage(true, 1000L, 200L, 300L, 0L), RATES);
        // (700×2 + 200×8 + 300×0.5) / 1e6 = 0.00315 积分
        assertEquals(0, new BigDecimal("0.00315").compareTo(n.exactPoints()));
        assertEquals(3150L, UsageNormalizer.toMicroCeil(n.exactPoints()));
        // 三次各 0.0000001 积分的调用合计后只取整一次：0.0000003 → 1 microPoint，而不是 3
        BigDecimal tiny = new BigDecimal("0.0000001");
        assertEquals(1L, UsageNormalizer.toMicroCeil(tiny.add(tiny).add(tiny)));
    }
}
