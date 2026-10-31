package com.vimix.analysis.service;

import static org.junit.jupiter.api.Assertions.*;

import com.vimix.analysis.model.AnalysisExecutionError;
import org.junit.jupiter.api.Test;

class AnalysisExecutionErrorTest {
    private static final String MISMATCH = "Responses terminal text differs from streamed text";

    @Test
    void upstreamDiagnosticsUseOnlyExactSafeCodesAndPreserveCompletedResults() {
        for (String code : java.util.List.of("UPSTREAM_RESPONSE_INTERRUPTED", "UPSTREAM_UNAVAILABLE",
                "UPSTREAM_RATE_LIMITED", "UPSTREAM_AUTH_FAILED", "UPSTREAM_USAGE_UNCONFIRMED")) {
            var completion = AnalysisExecutionError.completion("failed", false, code);
            assertEquals(code, completion.errorCode());
            assertEquals(AnalysisExecutionError.valueOf(code).message(), completion.errorMessage());
            assertEquals("SUCCEEDED", AnalysisExecutionError.completion("completed", true, code).status());
            assertEquals("ANALYSIS_EXECUTION_FAILED", AnalysisExecutionError.completion("failed", false,
                    code + " https://private.example/token=secret").errorCode());
        }
    }

    @Test
    void executionFailureAndMissingSavedResultHaveDifferentTerminalCodes() {
        assertEquals("NOT_SAVED", AnalysisExecutionError.completion("completed", false, null).errorCode());
        assertEquals("ANALYSIS_EXECUTION_FAILED", AnalysisExecutionError.completion("failed", false, "provider error").errorCode());
        assertEquals("ANALYSIS_INTERRUPTED", AnalysisExecutionError.completion("interrupted", false, null).errorCode());
        assertEquals("SUCCEEDED", AnalysisExecutionError.completion("failed", true, "provider error").status());
        assertNull(AnalysisExecutionError.completion("failed", true, "provider error").errorCode());
        assertEquals("SUCCEEDED", AnalysisExecutionError.completion("completed", true, null).status());
        assertNull(AnalysisExecutionError.completion("completed", true, null).errorCode());
        assertEquals("CANCELLED", AnalysisExecutionError.completion("cancelled", false, null).status());
    }
    @Test void budgetFailureIsExplicitButNeverInvalidatesAnAlreadySavedDeliverable() {
        for(String detail:java.util.List.of("TEXT_BUDGET_EXHAUSTED","Billing refused: TEXT_BUDGET_EXHAUSTED",
                "Billing refused: 剩余授权积分不足以覆盖本次模型请求上限")) {
            var failed=AnalysisExecutionError.completion("failed",false,detail);
            assertEquals("TEXT_BUDGET_EXHAUSTED",failed.errorCode());
            assertTrue(failed.errorMessage().contains("调整预算重新授权"));
            assertEquals("SUCCEEDED",AnalysisExecutionError.completion("failed",true,detail).status());
        }
    }

    @Test
    void knownProtocolFailureIsVisibleForNewAndHistoricalTasksWithoutForwardingProviderText() {
        String expected = "模型服务返回的流式内容与最终结果不一致，分析未完成";
        assertEquals(expected, AnalysisExecutionError.completion("failed", false, MISMATCH).errorMessage());
        assertNull(AnalysisExecutionError.completion("failed", true, MISMATCH).errorMessage());
        assertEquals(expected, AnalysisExecutionError.taskMessage("ANALYSIS", "NOT_SAVED", MISMATCH));
        assertEquals(expected, AnalysisExecutionError.taskMessage("DISTILL", "NOT_SAVED", MISMATCH));
        assertEquals(expected, AnalysisExecutionError.taskMessage("ANALYSIS", "STREAM_RESULT_MISMATCH", null));
        String privateDetail = MISMATCH + " https://provider.example/?api_key=secret";
        assertEquals("模型执行失败，分析未完成，请稍后重试",
                AnalysisExecutionError.completion("failed", false, privateDetail).errorMessage());
        assertEquals("模型未保存结果，请重新执行",
                AnalysisExecutionError.taskMessage("ANALYSIS", "NOT_SAVED", privateDetail));
        assertNull(AnalysisExecutionError.taskMessage("CHAT", "NOT_SAVED", MISMATCH));
        assertNull(AnalysisExecutionError.taskMessage("ANALYSIS", "PRIVATE_UNKNOWN_CODE", privateDetail));
    }
}
