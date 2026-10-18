package com.vimix.common.web;

/** JSON 业务响应：code / message / data / traceId。 */
public record ApiResponse<T>(String code, String message, T data, String traceId) {

    public static <T> ApiResponse<T> ok(T data) {
        return new ApiResponse<>("OK", "成功", data, TraceIdFilter.currentTraceId());
    }

    public static ApiResponse<Object> error(ErrorCode code, String message, Object detail) {
        return new ApiResponse<>(code.name(), message, detail, TraceIdFilter.currentTraceId());
    }
}
