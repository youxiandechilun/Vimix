package com.vimix.common.web;

import org.springframework.http.HttpStatus;

/** 稳定业务错误码；客户端按代码决定保留草稿、提示或允许的后续操作。 */
public enum ErrorCode {
    BAD_REQUEST(HttpStatus.BAD_REQUEST, "请求参数不正确"),
    UNAUTHENTICATED(HttpStatus.UNAUTHORIZED, "请先登录"),
    FORBIDDEN(HttpStatus.FORBIDDEN, "没有权限执行该操作"),
    NOT_FOUND(HttpStatus.NOT_FOUND, "资源不存在或无权访问"),
    CONFLICT(HttpStatus.CONFLICT, "数据已被修改，请刷新后重试"),
    VERSION_CONFLICT(HttpStatus.CONFLICT, "内容已更新，请基于最新版本修改"),
    REGISTRATION_CLOSED(HttpStatus.FORBIDDEN, "该注册方式当前未开放"),
    CHANNEL_UNAVAILABLE(HttpStatus.SERVICE_UNAVAILABLE, "发送通道未配置或不可用"),
    CODE_INVALID(HttpStatus.BAD_REQUEST, "验证码错误、已过期或已使用"),
    CODE_TOO_FREQUENT(HttpStatus.TOO_MANY_REQUESTS, "发送过于频繁，请稍后再试"),
    ACCOUNT_NOT_REGISTERED(HttpStatus.NOT_FOUND, "该账号尚未注册，请使用已开放的注册方式"),
    IDENTITY_CONFLICT(HttpStatus.CONFLICT, "该标识已被其他账号使用"),
    LOGIN_FAILED(HttpStatus.UNAUTHORIZED, "账号或密码不正确"),
    LAST_LOGIN_METHOD(HttpStatus.CONFLICT, "解绑后账号将没有可用登录方式"),
    CAPACITY_EXCEEDED(HttpStatus.CONFLICT, "超出当前会员容量"),
    FILE_REJECTED(HttpStatus.BAD_REQUEST, "文件类型、大小或时长不符合当前规格"),
    CREDIT_INSUFFICIENT(HttpStatus.PAYMENT_REQUIRED, "积分不足"),
    PRICE_NOT_READY(HttpStatus.CONFLICT, "该模型尚未配置可验证价格，暂不能执行"),
    MODEL_UNAVAILABLE(HttpStatus.CONFLICT, "当前模型不可用"),
    CAPABILITY_UNSUPPORTED(HttpStatus.CONFLICT, "当前模型不支持该能力"),
    AUTHORIZATION_CHANGED(HttpStatus.CONFLICT, "价格、模型或方案已变化，请重新确认"),
    USAGE_PENDING(HttpStatus.ACCEPTED, "用量待核实"),
    PAYMENT_UNCONFIGURED(HttpStatus.SERVICE_UNAVAILABLE, "支付通道未配置，暂不能购买"),
    PAYMENT_PENDING(HttpStatus.ACCEPTED, "订单待支付或待到账"),
    PAYMENT_MISMATCH(HttpStatus.BAD_REQUEST, "支付回调核对失败"),
    WORK_RECOVERABLE(HttpStatus.CONFLICT, "作品已自然到期，处于恢复区，不能用于新创作"),
    WORK_RECOVERY_ENDED(HttpStatus.GONE, "作品已超过恢复期"),
    WORK_PURGED(HttpStatus.GONE, "作品已清理，无法恢复"),
    CANDIDATE_EXPIRED(HttpStatus.GONE, "候选结果已过期或已丢弃"),
    TASK_ALREADY_SUBMITTED(HttpStatus.CONFLICT, "该方案已确认并开始，请勿重复提交"),
    SOURCE_UNAVAILABLE(HttpStatus.SERVICE_UNAVAILABLE, "数据源服务不可用"),
    SOURCE_LINK_INVALID(HttpStatus.BAD_REQUEST, "无法解析该链接"),
    SOURCE_LOGIN_REQUIRED(HttpStatus.CONFLICT, "需要连接抖音登录会话后才能继续"),
    AGENT_UNAVAILABLE(HttpStatus.SERVICE_UNAVAILABLE, "Agent 服务暂不可用"),
    INTERNAL_ERROR(HttpStatus.INTERNAL_SERVER_ERROR, "服务暂时不可用，请稍后重试");

    private final HttpStatus status;
    private final String defaultMessage;

    ErrorCode(HttpStatus status, String defaultMessage) {
        this.status = status;
        this.defaultMessage = defaultMessage;
    }

    public HttpStatus status() {
        return status;
    }

    public String defaultMessage() {
        return defaultMessage;
    }
}
