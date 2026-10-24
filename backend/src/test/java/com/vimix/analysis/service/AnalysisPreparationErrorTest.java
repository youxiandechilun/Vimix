package com.vimix.analysis.service;

import static org.junit.jupiter.api.Assertions.*;

import com.vimix.analysis.model.AnalysisPreparationError;
import com.vimix.common.web.BusinessException;
import com.vimix.common.web.ErrorCode;
import java.util.Map;
import org.junit.jupiter.api.Test;

class AnalysisPreparationErrorTest {
    @Test
    void knownSourceFailuresKeepUsefulCategoriesButNeverForwardRawDiagnostics() {
        var examples = Map.of("连接失败", AnalysisPreparationError.SOURCE_CONNECTION_FAILED,
                "连接抖音数据源超时", AnalysisPreparationError.SOURCE_REQUEST_TIMEOUT,
                "HTTP 429", AnalysisPreparationError.SOURCE_RATE_LIMITED,
                "HTTP 403", AnalysisPreparationError.SOURCE_ACCESS_REQUIRED,
                "作品不可见", AnalysisPreparationError.SOURCE_MEDIA_UNAVAILABLE,
                "数据源暂未返回有效结果", AnalysisPreparationError.SOURCE_EMPTY_RESULT);
        examples.forEach((detail, category) -> {
            var result = AnalysisPreparationError.classify(new BusinessException(ErrorCode.SOURCE_UNAVAILABLE,
                    "作品媒体获取失败：" + detail + " https://private.example/?token=secret"));
            assertEquals(category, result);
            assertEquals(category.message(), AnalysisPreparationError.messageForCode(category.name()));
            assertFalse(result.message().contains("private"));
            assertFalse(result.message().contains("token"));
        });
        assertNull(AnalysisPreparationError.classify(new BusinessException(ErrorCode.SOURCE_UNAVAILABLE, "未知内部错误")));
        assertNull(AnalysisPreparationError.classify(new BusinessException(ErrorCode.AGENT_UNAVAILABLE, "HTTP 403")));
        assertNull(AnalysisPreparationError.messageForCode("UNKNOWN_INTERNAL_ERROR"));
    }
}
