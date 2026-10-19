package com.vimix.credit.service;

import com.vimix.common.auth.Tokens;
import com.vimix.common.config.VimixProperties;
import com.vimix.common.web.BusinessException;
import com.vimix.common.web.ErrorCode;
import com.vimix.credit.model.OrderRows.OrderRow;
import com.vimix.credit.model.OrderRows.PaymentChannelRow;
import java.io.IOException;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Duration;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.TreeMap;
import java.util.stream.Collectors;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * 易支付（通用 epay 协议，兼容多数易支付聚合平台）：
 * <ul>
 * <li>下单：跳转 {gateway}/submit.php，参数 pid／type／out_trade_no／notify_url／return_url／name／money，MD5 签名；</li>
 * <li>异步通知：按同一签名规则验签，trade_status=TRADE_SUCCESS 视为已支付；</li>
 * <li>主动查询：{gateway}/api.php?act=order，用于本机部署无公网回调地址或通知丢失时确认到账。</li>
 * </ul>
 * 签名：参数按键名 ASCII 升序、去掉 sign／sign_type 与空值，拼成 k=v&amp;… 后直接接商户密钥，取 MD5 小写。
 * 只支持人民币；金额以订单快照为准，回调金额不一致一律拒绝。
 */
@Service
public class EpayService {

    private static final Logger log = LoggerFactory.getLogger(EpayService.class);

    /** gateway 为平台根地址；payTypes 为开放的支付方式（alipay、wxpay、qqpay…）；notifyBaseUrl 为平台可访问的本服务公网地址（可空）。 */
    public record EpayConfig(String gateway, List<String> payTypes, String notifyBaseUrl, String returnUrl) {
    }

    /** 已核实的支付结果（来自验签通知或主动查询）。 */
    public record Paid(String orderNo, String tradeNo, String pid, long amountMinor, boolean success) {
    }

    private final HttpClient http = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(10))
            .followRedirects(HttpClient.Redirect.NORMAL).build();
    private final JsonMapper json;
    private final PaymentSecretVault secrets;
    private final VimixProperties properties;

    public EpayService(JsonMapper json, PaymentSecretVault secrets, VimixProperties properties) {
        this.json = json;
        this.secrets = secrets;
        this.properties = properties;
    }

    public EpayConfig config(PaymentChannelRow channel) {
        if (channel.configJson() == null || channel.configJson().isBlank()) {
            throw new BusinessException(ErrorCode.PAYMENT_UNCONFIGURED, "易支付网关未配置");
        }
        try {
            EpayConfig c = json.readValue(channel.configJson(), EpayConfig.class);
            if (c.gateway() == null || c.gateway().isBlank()) {
                throw new BusinessException(ErrorCode.PAYMENT_UNCONFIGURED, "易支付网关未配置");
            }
            return c;
        } catch (RuntimeException ex) {
            if (ex instanceof BusinessException be) {
                throw be;
            }
            throw new BusinessException(ErrorCode.PAYMENT_UNCONFIGURED, "易支付配置格式错误");
        }
    }

    public List<String> payTypes(PaymentChannelRow channel) {
        List<String> types = config(channel).payTypes();
        return types == null || types.isEmpty() ? List.of("alipay", "wxpay") : types;
    }

    /** 只检查本地配置与密钥解密，不调用支付平台。 */
    public void requireConfigured(PaymentChannelRow channel) {
        config(channel);
        if (channel.merchantId() == null || channel.merchantId().isBlank() || key(channel).isBlank()) {
            throw new BusinessException(ErrorCode.PAYMENT_UNCONFIGURED, "请在支付配置中填写商户 ID 与商户密钥");
        }
    }

    /** 生成跳转支付地址（在系统浏览器中打开）。 */
    public String payUrl(PaymentChannelRow channel, OrderRow order, String type) {
        EpayConfig c = config(channel);
        if (!payTypes(channel).contains(type)) {
            throw new BusinessException(ErrorCode.BAD_REQUEST, "不支持的支付方式");
        }
        if (!"CNY".equals(order.currency())) {
            throw new BusinessException(ErrorCode.BAD_REQUEST, "易支付仅支持人民币订单");
        }
        Map<String, String> params = new LinkedHashMap<>();
        params.put("pid", channel.merchantId());
        params.put("type", type);
        params.put("out_trade_no", order.orderNo());
        params.put("notify_url", notifyUrl(c));
        params.put("return_url", c.returnUrl() == null || c.returnUrl().isBlank()
                ? properties.publicBaseUrl() + "/api/v1/public/pay-return" : c.returnUrl());
        params.put("name", order.skuName().length() > 60 ? order.skuName().substring(0, 60) : order.skuName());
        params.put("money", yuan(order.amountMinor()));
        params.put("sitename", "Vimix");
        params.put("sign", sign(params, key(channel)));
        params.put("sign_type", "MD5");
        return base(c) + "/submit.php?" + params.entrySet().stream()
                .map(e -> e.getKey() + "=" + URLEncoder.encode(e.getValue(), StandardCharsets.UTF_8))
                .collect(Collectors.joining("&"));
    }

    /** 校验异步通知；签名或商户不符返回空。 */
    public Optional<Paid> verifyNotify(PaymentChannelRow channel, Map<String, String> params) {
        String sign = params.get("sign");
        if (sign == null || !Tokens.constantTimeEquals(sign(params, key(channel)), sign.toLowerCase())) {
            return Optional.empty();
        }
        if (!String.valueOf(channel.merchantId()).equals(params.get("pid"))) {
            return Optional.empty();
        }
        return Optional.of(new Paid(params.get("out_trade_no"), params.get("trade_no"), params.get("pid"),
                minor(params.get("money")), "TRADE_SUCCESS".equals(params.get("trade_status"))));
    }

    /** 主动查询订单（api.php?act=order）；查询失败或未支付返回空，不影响订单状态。 */
    public Optional<Paid> query(PaymentChannelRow channel, String orderNo) {
        EpayConfig c = config(channel);
        String url = base(c) + "/api.php?act=order&pid=" + URLEncoder.encode(channel.merchantId(), StandardCharsets.UTF_8)
                + "&key=" + URLEncoder.encode(key(channel), StandardCharsets.UTF_8)
                + "&out_trade_no=" + URLEncoder.encode(orderNo, StandardCharsets.UTF_8);
        try {
            HttpResponse<String> response = http.send(HttpRequest.newBuilder(URI.create(url)).timeout(Duration.ofSeconds(15))
                    .GET().build(), HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
            if (response.statusCode() != 200) {
                return Optional.empty();
            }
            JsonNode body = json.readTree(response.body());
            if (body.path("code").asInt(0) != 1) {
                return Optional.empty();
            }
            boolean paid = "1".equals(body.path("status").asString(""));
            return Optional.of(new Paid(body.path("out_trade_no").asString(orderNo), body.path("trade_no").asString(null),
                    body.path("pid").asString(channel.merchantId()), minor(body.path("money").asString("0")), paid));
        } catch (IOException | RuntimeException ex) {
            log.warn("易支付订单查询失败 orderNo={} type={}", orderNo, ex.getClass().getSimpleName());
            return Optional.empty();
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
            return Optional.empty();
        }
    }

    static String sign(Map<String, String> params, String key) {
        String text = new TreeMap<>(params).entrySet().stream()
                .filter(e -> !"sign".equals(e.getKey()) && !"sign_type".equals(e.getKey()))
                .filter(e -> e.getValue() != null && !e.getValue().isEmpty())
                .map(e -> e.getKey() + "=" + e.getValue()).collect(Collectors.joining("&"));
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("MD5").digest((text + key).getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException ex) {
            throw new IllegalStateException(ex);
        }
    }

    static String yuan(long minor) {
        return BigDecimal.valueOf(minor).movePointLeft(2).setScale(2, RoundingMode.UNNECESSARY).toPlainString();
    }

    static long minor(String money) {
        try {
            return new BigDecimal(money).movePointRight(2).setScale(0, RoundingMode.HALF_UP).longValueExact();
        } catch (RuntimeException ex) {
            return -1;
        }
    }

    private String notifyUrl(EpayConfig c) {
        String base = c.notifyBaseUrl() == null || c.notifyBaseUrl().isBlank() ? properties.publicBaseUrl() : c.notifyBaseUrl();
        return base.replaceAll("/+$", "") + "/api/v1/payments/callback/epay/notify";
    }

    private String key(PaymentChannelRow channel) {
        return secrets.decrypt(channel.channel(), channel.secretCiphertext());
    }

    private static String base(EpayConfig c) {
        return c.gateway().strip().replaceAll("/+$", "");
    }
}
