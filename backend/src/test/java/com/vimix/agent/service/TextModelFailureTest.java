package com.vimix.agent.service;

import static org.junit.jupiter.api.Assertions.*;
import com.vimix.agent.model.TextModelFailure;
import org.junit.jupiter.api.Test;

class TextModelFailureTest {
    @Test void exactUpstreamCategoriesRemainDistinctAndContainNoProviderDiagnostics() {
        for(String code:java.util.List.of("UPSTREAM_RESPONSE_INTERRUPTED","UPSTREAM_UNAVAILABLE","UPSTREAM_RATE_LIMITED","UPSTREAM_AUTH_FAILED","UPSTREAM_USAGE_UNCONFIRMED")) {
            assertEquals(code,TextModelFailure.from(code).code());
            assertNull(TextModelFailure.from(code+" private-provider-url"));
        }
    }
    @Test void aTruncatedValidJsonPrefixHasTheSameTransportCategoryAsAnInterruptedStream() {
        for(String detail:java.util.List.of("Provider JSON ended before completion","stream ended without a terminal status", "Upstream response stream was interrupted: private-diagnostic")) {
            var failure=TextModelFailure.from(detail);
            assertEquals("UPSTREAM_RESPONSE_INTERRUPTED",failure.code());
            assertFalse(failure.message().contains("private"));
        }
    }
    @Test void completeMalformedJsonAndSemanticContradictionsAreNotRelabeledAsTransportInterruptions() {
        assertNull(TextModelFailure.from("Unexpected token x in JSON"));
        assertNull(TextModelFailure.from("Responses terminal text differs from streamed text"));
        assertNull(TextModelFailure.from(null));
    }
    @Test void budgetRefusalRecognizesOnlyTheFixedCodeOrVerifiedLegacySdkMessage() {
        for(String detail:java.util.List.of("TEXT_BUDGET_EXHAUSTED","Billing refused: TEXT_BUDGET_EXHAUSTED",
                "Billing refused: 剩余授权积分不足以覆盖本次模型请求上限")) {
            var failure=TextModelFailure.from(detail);
            assertEquals("TEXT_BUDGET_EXHAUSTED",failure.code());
            assertTrue(failure.message().contains("调整预算重新授权"));
            assertFalse(failure.message().contains("未扣"));
        }
        for(String detail:java.util.List.of("Provider says budget too low","TEXT_BUDGET_EXHAUSTED private-data",
                "Billing refused: 剩余授权积分不足以覆盖本次模型请求上限 private-data"))assertNull(TextModelFailure.from(detail));
    }
}
