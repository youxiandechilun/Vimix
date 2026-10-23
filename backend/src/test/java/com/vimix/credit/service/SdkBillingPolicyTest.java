package com.vimix.credit.service;

import static org.junit.jupiter.api.Assertions.*;

import com.vimix.common.web.BusinessException;
import com.vimix.credit.model.SdkBillingModels.Outcome;
import com.vimix.credit.model.SdkBillingModels.Tokens;
import com.vimix.modelcfg.model.ModelRows.ModelRow;
import com.vimix.modelcfg.model.ModelRows.PriceRow;
import java.math.BigDecimal;
import org.junit.jupiter.api.Test;

class SdkBillingPolicyTest {
    static ModelRow model() {
        return new ModelRow(99, "sdk-test", "测试", "TEXT", "openai-completions", "test", null, null,
                "test-model", false, null, 100, 10, "text", null, false, null, true, false, true, null, null);
    }

    static PriceRow price() {
        return new PriceRow(99, 99, 1, new BigDecimal("2"), new BigDecimal("4"), new BigDecimal("1"),
                new BigDecimal("3"), null, "测试证据", null, true, null);
    }

    @Test
    void reservationUsesTheMostExpensiveInputTierAndConfiguredOutputLimit() {
        assertEquals(340L, SdkBillingPolicy.reservation(model(), price()));
    }

    @Test
    void nativeInputIsNotReducedByCacheAgain() {
        var tokens = new Tokens(10L, 1L, 5L, 2L);
        assertEquals(35L, UsageNormalizer.toMicroCeil(SdkBillingPolicy.exact(tokens, price())));
    }

    @Test
    void missingNegativeUnsafeOrOverLimitTokensAreRejected() {
        for (Tokens tokens : new Tokens[] { new Tokens(null, 1L, 0L, 0L), new Tokens(-1L, 1L, 0L, 0L),
                new Tokens(9_007_199_254_740_992L, 1L, 0L, 0L) }) {
            assertThrows(BusinessException.class, () -> SdkBillingPolicy.outcome(
                    new Outcome("settled", 1L, tokens, null, null, null, null)));
        }
        assertThrows(BusinessException.class, () -> SdkBillingPolicy.withinBounds(new Tokens(80L, 1L, 30L, 0L), 100, 10));
        assertThrows(BusinessException.class, () -> SdkBillingPolicy.withinBounds(new Tokens(10L, 11L, 0L, 0L), 100, 10));
    }

    @Test
    void revisionAndStatusMustBeExplicit() {
        assertThrows(BusinessException.class, () -> SdkBillingPolicy.outcome(new Outcome("settled", 0L, null, null, null, null, null)));
        assertThrows(BusinessException.class, () -> SdkBillingPolicy.outcome(new Outcome("unexpected", 1L, null, null, null, null, null)));
    }

    @Test
    void fractionalCostsAreRoundedOnlyAfterAccumulation() {
        PriceRow fractional = new PriceRow(99, 99, 1, new BigDecimal("0.1"), BigDecimal.ZERO,
                BigDecimal.ZERO, BigDecimal.ZERO, null, null, null, true, null);
        BigDecimal first = SdkBillingPolicy.exact(new Tokens(1L, 0L, 0L, 0L), fractional);
        assertEquals(1L, UsageNormalizer.toMicroCeil(first.add(first)));
        assertEquals(2L, UsageNormalizer.toMicroCeil(first) + UsageNormalizer.toMicroCeil(first));
    }

    @Test
    void jsonDecimalAndNumericStringCannotBeSilentlyCoerced() {
        var json = tools.jackson.databind.json.JsonMapper.builder().build();
        assertThrows(RuntimeException.class, () -> json.readValue("{\"input\":1.5,\"output\":0,\"cacheRead\":0,\"cacheWrite\":0}", Tokens.class));
        assertThrows(RuntimeException.class, () -> json.readValue("{\"input\":\"1\",\"output\":0,\"cacheRead\":0,\"cacheWrite\":0}", Tokens.class));
        assertEquals(new Tokens(1L, 0L, 0L, 0L), json.readValue("{\"input\":1,\"output\":0,\"cacheRead\":0,\"cacheWrite\":0}", Tokens.class));
    }
}
