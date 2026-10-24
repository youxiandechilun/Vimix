package com.vimix.analysis.model;

import com.vimix.common.web.BusinessException;
import com.vimix.common.web.ErrorCode;
import java.util.Locale;

/** 准备阶段可操作的故障类别；永不向任务列表转发来源服务的原文、私有地址或凭据。 */
public enum AnalysisPreparationError {
    SOURCE_CONNECTION_FAILED("无法连接抖音数据源，请检查数据源服务和网络后重试"),
    SOURCE_REQUEST_TIMEOUT("获取抖音视频超时，请稍后重试"),
    SOURCE_RATE_LIMITED("抖音数据源请求过于频繁，请稍后重试"),
    SOURCE_ACCESS_REQUIRED("抖音限制了本次访问，请在设置中检查抖音登录状态后重试"),
    SOURCE_MEDIA_UNAVAILABLE("当前作品未提供可用视频，可能为图集、已下架或不可见"),
    SOURCE_EMPTY_RESULT("抖音暂未返回有效视频信息，请稍后重试；仍失败时请检查抖音登录状态");

    private final String message;

    AnalysisPreparationError(String message) { this.message = message; }

    public String message() { return message; }

    public static AnalysisPreparationError classify(BusinessException error) {
        if (error.code() != ErrorCode.SOURCE_UNAVAILABLE || error.getMessage() == null) return null;
        String text = error.getMessage().toLowerCase(Locale.ROOT);
        if (has(text, "429", "限流", "频繁")) return SOURCE_RATE_LIMITED;
        if (has(text, "403", "认证", "登录", "验证")) return SOURCE_ACCESS_REQUIRED;
        if (has(text, "超时", "timeout", "timed out")) return SOURCE_REQUEST_TIMEOUT;
        if (has(text, "不可达", "未启动", "连接失败", "无法连接", "连接拒绝")) return SOURCE_CONNECTION_FAILED;
        if (has(text, "不可见", "图集", "下架", "不存在", "未提供视频", "无可用视频")) return SOURCE_MEDIA_UNAVAILABLE;
        if (has(text, "有效结果", "有效视频", "空结果", "未返回", "为空")) return SOURCE_EMPTY_RESULT;
        return null;
    }

    private static boolean has(String text, String... values) {
        for (String value : values) if (text.contains(value)) return true;
        return false;
    }

    public static String messageForCode(String code) {
        try { return valueOf(code).message(); }
        catch (IllegalArgumentException ignored) { return null; }
    }
}
