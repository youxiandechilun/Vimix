package com.vimix.credit.service;

import com.vimix.common.auth.Tokens;
import com.vimix.common.config.VimixProperties;
import com.vimix.common.web.BusinessException;
import com.vimix.common.web.ErrorCode;
import com.vimix.credit.mapper.OrderMapper;
import com.vimix.credit.model.OrderRows.OrderRow;
import com.vimix.credit.model.OrderRows.PaymentChannelRow;
import com.vimix.membership.service.MembershipService;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.time.Clock;
import java.time.Instant;
import java.util.Map;
import java.util.HexFormat;
import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * 支付回调：验签后核对订单、商户、金额、币种与支付状态，以订单＋交易号唯一到账。
 * 当前适配“开发沙箱”通道（HMAC-SHA256）；真实通道按同一入口新增验签实现。
 */
@Service
public class PaymentCallbackService {

    public record CallbackPayload(String orderNo, String providerTxId, String merchantId, long amountMinor,
            String currency, String tradeStatus, String signature) {

        String canonical() {
            return orderNo + "|" + providerTxId + "|" + merchantId + "|" + amountMinor + "|" + currency + "|" + tradeStatus;
        }
    }

    /** outcome: CREDITED / DUPLICATE / IGNORED */
    public record CallbackResult(String outcome, String orderStatus) {
    }

    private final OrderMapper orderMapper;
    private final CreditAccountService creditAccountService;
    private final MembershipService membershipService;
    private final VimixProperties properties;
    private final Clock clock;
    private final EpayService epay;

    public PaymentCallbackService(OrderMapper orderMapper, CreditAccountService creditAccountService,
            MembershipService membershipService, VimixProperties properties, Clock clock, EpayService epay) {
        this.epay = epay;
        this.orderMapper = orderMapper;
        this.creditAccountService = creditAccountService;
        this.membershipService = membershipService;
        this.properties = properties;
        this.clock = clock;
    }

    @Transactional(noRollbackFor = BusinessException.class)
    public CallbackResult handle(String channelCode, CallbackPayload payload) {
        Instant now = clock.instant();
        PaymentChannelRow channel = orderMapper.channel(channelCode).filter(PaymentChannelRow::active)
                .orElseThrow(() -> new BusinessException(ErrorCode.PAYMENT_UNCONFIGURED));
        boolean signatureOk = channel.isDevSandbox() && properties.isLocal()
                && Tokens.constantTimeEquals(sign(payload.canonical()), payload.signature() == null ? "" : payload.signature());
        if (!signatureOk) {
            orderMapper.logCallback(channelCode, payload.orderNo(), payload.providerTxId(), false, "SIGNATURE_INVALID", now);
            throw new BusinessException(ErrorCode.PAYMENT_MISMATCH, "回调签名无效");
        }
        return apply(channelCode, channel, payload, now);
    }

    /**
     * 易支付异步通知：验签通过后走与沙箱相同的核对与到账路径。返回给平台的应答由调用方输出（success／fail）。
     */
    @Transactional(noRollbackFor = BusinessException.class)
    public CallbackResult handleEpay(String channelCode, Map<String, String> params) {
        Instant now = clock.instant();
        PaymentChannelRow channel = orderMapper.channel(channelCode).filter(c -> c.active() && c.isEpay())
                .orElseThrow(() -> new BusinessException(ErrorCode.PAYMENT_UNCONFIGURED));
        EpayService.Paid paid = epay.verifyNotify(channel, params).orElse(null);
        if (paid == null) {
            orderMapper.logCallback(channelCode, params.get("out_trade_no"), params.get("trade_no"), false, "SIGNATURE_INVALID", now);
            throw new BusinessException(ErrorCode.PAYMENT_MISMATCH, "回调签名无效");
        }
        return apply(channelCode, channel, toPayload(paid), now);
    }

    /** 主动查询确认（无公网回调或通知丢失时）：只有平台明确返回已支付才入账。 */
    @Transactional(noRollbackFor = BusinessException.class)
    public CallbackResult confirmByQuery(String channelCode, String orderNo) {
        Instant now = clock.instant();
        PaymentChannelRow channel = orderMapper.channel(channelCode).filter(c -> c.active() && c.isEpay()).orElse(null);
        if (channel == null) {
            return new CallbackResult("IGNORED", null);
        }
        EpayService.Paid paid = epay.query(channel, orderNo).orElse(null);
        if (paid == null || !paid.success()) {
            return new CallbackResult("IGNORED", null);
        }
        return apply(channelCode, channel, toPayload(paid), now);
    }

    private static CallbackPayload toPayload(EpayService.Paid paid) {
        return new CallbackPayload(paid.orderNo(), paid.tradeNo(), paid.pid(), paid.amountMinor(), "CNY",
                paid.success() ? "SUCCESS" : "NOT_PAID", null);
    }

    private CallbackResult apply(String channelCode, PaymentChannelRow channel, CallbackPayload payload, Instant now) {
        OrderRow order = orderMapper.lockByOrderNo(payload.orderNo()).orElse(null);
        String mismatch = mismatch(order, channel, payload);
        if (mismatch != null) {
            orderMapper.logCallback(channelCode, payload.orderNo(), payload.providerTxId(), true, mismatch, now);
            throw new BusinessException(ErrorCode.PAYMENT_MISMATCH, "回调核对失败");
        }
        if ("CREDITED".equals(order.status())) {
            orderMapper.logCallback(channelCode, order.orderNo(), payload.providerTxId(), true, "DUPLICATE", now);
            return new CallbackResult("DUPLICATE", order.status());
        }
        if (!"SUCCESS".equals(payload.tradeStatus())) {
            orderMapper.logCallback(channelCode, order.orderNo(), payload.providerTxId(), true, "NOT_PAID", now);
            return new CallbackResult("IGNORED", order.status());
        }
        // 迟到的有效支付即使本地已关闭也按原订单快照入账，不丢弃真实款项
        orderMapper.transition(order.id(), order.status(), "PAID_PENDING_CREDIT", payload.providerTxId(), now, null, now);
        if ("CREDIT_PACKAGE".equals(order.orderType())) {
            creditAccountService.credit(order.userId(), "PURCHASE", order.orderNo(), order.creditMicro(),
                    "payment:" + channelCode, order.isDev(), "积分包：" + order.skuName());
        } else {
            membershipService.activate(order.userId(), order.skuVersionId(), order.id(), order.isDev());
        }
        orderMapper.transition(order.id(), "PAID_PENDING_CREDIT", "CREDITED", null, null, now, now);
        orderMapper.logCallback(channelCode, order.orderNo(), payload.providerTxId(), true, "CREDITED", now);
        return new CallbackResult("CREDITED", "CREDITED");
    }

    /** 开发沙箱：模拟支付平台签名回调，走与真实回调相同的验签与到账路径。仅 local。 */
    public CallbackPayload devSandboxPayload(OrderRow order) {
        if (!properties.isLocal()) {
            throw new BusinessException(ErrorCode.FORBIDDEN, "开发沙箱仅限本机环境");
        }
        String txId = "DEVTX-" + order.orderNo();
        CallbackPayload unsigned = new CallbackPayload(order.orderNo(), txId, order.merchantId(), order.amountMinor(),
                order.currency(), "SUCCESS", null);
        return new CallbackPayload(order.orderNo(), txId, order.merchantId(), order.amountMinor(), order.currency(),
                "SUCCESS", sign(unsigned.canonical()));
    }

    private static String mismatch(OrderRow order, PaymentChannelRow channel, CallbackPayload payload) {
        if (order == null) {
            return "ORDER_NOT_FOUND";
        }
        if (!order.channel().equals(channel.channel()) || !String.valueOf(order.merchantId()).equals(payload.merchantId())) {
            return "MERCHANT_MISMATCH";
        }
        if (order.amountMinor() != payload.amountMinor() || !order.currency().equals(payload.currency())) {
            return "AMOUNT_MISMATCH";
        }
        if (order.providerTxId() != null && !order.providerTxId().equals(payload.providerTxId())) {
            return "TX_MISMATCH";
        }
        return null;
    }

    private String sign(String canonical) {
        try {
            Mac mac = Mac.getInstance("HmacSHA256");
            mac.init(new SecretKeySpec(properties.devPaymentSecret().getBytes(StandardCharsets.UTF_8), "HmacSHA256"));
            return HexFormat.of().formatHex(mac.doFinal(canonical.getBytes(StandardCharsets.UTF_8)));
        } catch (GeneralSecurityException ex) {
            throw new IllegalStateException(ex);
        }
    }
}
