package com.vimix.agent.model;

/** Exact public failure categories; arbitrary provider diagnostics never become UI text. */
public record TextModelFailure(String code, String message) {
    public static TextModelFailure from(String detail) {
        if (detail == null) return null;
        String value=detail.strip();
        // The first deployed host wrapped our exact billing refusal in this SDK prefix.
        if (value.equals("Billing refused: 剩余授权积分不足以覆盖本次模型请求上限")
                ||value.equals("Billing refused: TEXT_BUDGET_EXHAUSTED")) value="TEXT_BUDGET_EXHAUSTED";
        if (value.startsWith("Upstream response stream was interrupted")
                ||value.startsWith("Provider JSON ended before completion")
                ||value.startsWith("stream ended without a terminal status")) value="UPSTREAM_RESPONSE_INTERRUPTED";
        return switch(value) {
            case "TEXT_BUDGET_EXHAUSTED" -> new TextModelFailure(value,"本次授权剩余额度不足以覆盖下一次模型请求，任务已停止；已有内容与原请求费用记录保留，请核对用量后调整预算重新授权继续。");
            case "UPSTREAM_RESPONSE_INTERRUPTED" -> new TextModelFailure(value,"模型服务的回复传输中断，本轮未完成；原任务记录已保留。");
            case "UPSTREAM_UNAVAILABLE" -> new TextModelFailure(value,"模型服务暂时不可用，已保留本轮内容，可稍后继续。");
            case "UPSTREAM_RATE_LIMITED" -> new TextModelFailure(value,"模型服务暂时限制请求，已保留本轮内容，可稍后继续。");
            case "UPSTREAM_AUTH_FAILED" -> new TextModelFailure(value,"模型服务凭据无效或没有访问权限，请检查模型配置后继续。");
            case "UPSTREAM_USAGE_UNCONFIRMED" -> new TextModelFailure(value,"模型响应未完整确认，已保留本轮内容；原请求用量仍待核实。");
            default -> null;
        };
    }
}
