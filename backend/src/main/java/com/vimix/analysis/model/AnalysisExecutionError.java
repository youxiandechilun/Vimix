package com.vimix.analysis.model;

/** 分析与规则提炼的执行终态及对外说明；上游诊断内容只用于精确识别已知错误。 */
public enum AnalysisExecutionError {
    NOT_SAVED("模型未保存结果，请重新执行"),
    UNIT_FAILED("模型执行未完成，已保存结果可从来源查看"),
    UNIT_CANCELLED("任务已取消"),
    ANALYSIS_EXECUTION_FAILED("模型执行失败，分析未完成，请稍后重试"),
    ANALYSIS_INTERRUPTED("模型执行被中断，分析未完成，请稍后重试"),
    STREAM_RESULT_MISMATCH("模型服务返回的流式内容与最终结果不一致，分析未完成");

    public record Completion(String status, AnalysisExecutionError error) {
        public String errorCode() { return error == null ? null : error.name(); }
        public String errorMessage() { return error == null ? null : error.message(); }
    }

    private static final String TERMINAL_TEXT_MISMATCH = "Responses terminal text differs from streamed text";
    private final String message;

    AnalysisExecutionError(String message) { this.message = message; }

    public String message() { return message; }

    public static Completion completion(String status, boolean saved, String internalDetail) {
        if ("completed".equals(status) && saved) return new Completion("SUCCEEDED", null);
        if ("cancelled".equals(status)) return new Completion("CANCELLED", UNIT_CANCELLED);
        AnalysisExecutionError known = knownFailure(internalDetail, null);
        if (known != null && ("failed".equals(status) || "interrupted".equals(status))) {
            return new Completion("FAILED", known);
        }
        if (saved) return new Completion("FAILED", UNIT_FAILED);
        AnalysisExecutionError failure = switch (status) {
            case "completed" -> NOT_SAVED;
            case "interrupted" -> ANALYSIS_INTERRUPTED;
            default -> ANALYSIS_EXECUTION_FAILED;
        };
        return new Completion("FAILED", failure);
    }

    /** 旧任务的 NOT_SAVED 可能掩盖真实执行错误，只对已知完整诊断文本转换。 */
    public static String taskMessage(String taskType, String code, String internalDetail) {
        if (!("ANALYSIS".equals(taskType) || "DISTILL".equals(taskType)) || code == null) return null;
        if ("NOT_SAVED".equals(code)) return knownFailure(internalDetail, NOT_SAVED).message();
        try { return valueOf(code).message(); }
        catch (IllegalArgumentException ignored) { return null; }
    }

    private static AnalysisExecutionError knownFailure(String detail, AnalysisExecutionError otherwise) {
        return detail != null && TERMINAL_TEXT_MISMATCH.equals(detail.trim()) ? STREAM_RESULT_MISMATCH : otherwise;
    }
}
