package com.vimix.credit.service;

import com.vimix.common.web.BusinessException;
import com.vimix.common.web.ErrorCode;
import com.vimix.credit.model.SdkBillingModels.Charge;
import com.vimix.credit.model.SdkBillingModels.Outcome;
import com.vimix.credit.model.SdkBillingModels.Tokens;
import com.vimix.modelcfg.model.ModelRows.ModelRow;
import com.vimix.modelcfg.model.ModelRows.PriceRow;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.List;

/** 原生计量验证与积分运算；USD 成本与客户积分没有换算关系。 */
final class SdkBillingPolicy {
    private static final long MAX_SAFE_INTEGER = 9_007_199_254_740_991L;
    private SdkBillingPolicy() { }

    static void charge(Charge c) {
        if (c == null) throw invalid("缺少 SDK 计费请求");
        required(c.id(), 120); required(c.account(), 100); required(c.purpose(), 40);
        required(c.projectId(), 120); required(c.sessionId(), 120); required(c.runId(), 120);
        required(c.routeId(), 120); required(c.kind(), 20); required(c.model(), 200); required(c.adapter(), 80);
        number(c.reservedMicros());
        if (!List.of("agent", "compaction").contains(c.purpose())) throw invalid("SDK 请求用途未获授权");
    }

    static void outcome(Outcome o) {
        if (o == null || o.status() == null || !List.of("settled", "void", "unknown").contains(o.status())) {
            throw invalid("SDK 计费结果状态无效");
        }
        number(o.revision());
        if (o.revision() == 0) throw invalid("SDK 计费版本必须为正整数");
        if (o.chargedMicros() != null) number(o.chargedMicros());
        optional(o.reference(), 500); optional(o.reason(), 1000); optional(o.responseId(), 120);
        if (o.tokens() != null) {
            number(o.tokens().input()); number(o.tokens().output());
            number(o.tokens().cacheRead()); number(o.tokens().cacheWrite());
        }
        if ("settled".equals(o.status()) && o.tokens() == null) throw invalid("已结算的 SDK 文本请求缺少计量");
    }

    static long reservation(ModelRow model, PriceRow price) {
        return reservation(model.contextWindow(), model.maxOutputTokens(), price);
    }

    static long reservation(Integer contextWindow, Integer maxOutputTokens, PriceRow price) {
        if (contextWindow == null || contextWindow <= 0 || maxOutputTokens == null || maxOutputTokens <= 0) {
            throw new BusinessException(ErrorCode.MODEL_UNAVAILABLE, "模型未配置有效的上下文与输出上限");
        }
        rates(price);
        BigDecimal input = price.rateUncachedInput().max(price.rateCacheRead()).max(price.rateCacheWrite());
        try {
            return input.multiply(BigDecimal.valueOf(contextWindow))
                    .add(price.rateOutput().multiply(BigDecimal.valueOf(maxOutputTokens)))
                    .setScale(0, RoundingMode.CEILING).longValueExact();
        } catch (ArithmeticException ex) { throw invalid("模型请求积分上界超出可处理范围"); }
    }

    static BigDecimal exact(Tokens t, PriceRow price) {
        rates(price);
        return BigDecimal.valueOf(t.input()).multiply(price.rateUncachedInput())
                .add(BigDecimal.valueOf(t.output()).multiply(price.rateOutput()))
                .add(BigDecimal.valueOf(t.cacheRead()).multiply(price.rateCacheRead()))
                .add(BigDecimal.valueOf(t.cacheWrite()).multiply(price.rateCacheWrite()))
                .movePointLeft(6);
    }

    static void withinBounds(Tokens t, int contextWindow, int maxOutputTokens) {
        BigDecimal input = BigDecimal.valueOf(t.input()).add(BigDecimal.valueOf(t.cacheRead()))
                .add(BigDecimal.valueOf(t.cacheWrite()));
        if (input.compareTo(BigDecimal.valueOf(contextWindow)) > 0 || t.output() > maxOutputTokens) {
            throw invalid("SDK 计量超过授权时模型上限，需要核实原始用量");
        }
    }

    private static void rates(PriceRow p) {
        if (!p.textReady() || p.rateUncachedInput().signum() < 0 || p.rateOutput().signum() < 0
                || p.rateCacheRead().signum() < 0 || p.rateCacheWrite().signum() < 0) {
            throw new BusinessException(ErrorCode.PRICE_NOT_READY);
        }
    }

    private static void number(Long value) {
        if (value == null || value < 0 || value > MAX_SAFE_INTEGER) throw invalid("SDK 计量必须为非负安全整数");
    }

    private static void required(String value, int max) {
        if (value == null || value.isBlank() || value.length() > max) throw invalid("SDK 请求身份字段无效");
    }

    private static void optional(String value, int max) {
        if (value != null && value.length() > max) throw invalid("SDK 计费证据字段过长");
    }

    private static BusinessException invalid(String message) { return new BusinessException(ErrorCode.BAD_REQUEST, message); }
}
