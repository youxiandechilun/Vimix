package com.vimix.credit.service;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.sun.net.httpserver.HttpServer;
import com.vimix.common.config.SecretResolver;
import com.vimix.common.config.VimixProperties;
import com.vimix.credit.model.OrderRows.OrderRow;
import com.vimix.credit.model.OrderRows.PaymentChannelRow;
import java.net.InetSocketAddress;
import java.net.URI;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.time.Instant;
import java.util.HashMap;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.Map;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import tools.jackson.databind.json.JsonMapper;

/** 易支付协议：签名规范化、跳转地址、通知验签、主动查询（本地假网关，非真实平台联调）。 */
class EpayServiceTest {

    private static final String KEY = "test-merchant-key";

    @TempDir
    Path dir;

    private HttpServer server;
    private String gateway;
    private volatile String queryStatus = "0";

    @BeforeEach
    void start() throws Exception {
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/api.php", ex -> {
            Map<String, String> q = query(ex.getRequestURI());
            String body = KEY.equals(q.get("key")) && "1001".equals(q.get("pid"))
                    ? "{\"code\":1,\"trade_no\":\"T20261019001\",\"out_trade_no\":\"" + q.get("out_trade_no")
                            + "\",\"pid\":\"1001\",\"money\":\"36.00\",\"status\":\"" + queryStatus + "\"}"
                    : "{\"code\":-1,\"msg\":\"KEY校验失败\"}";
            byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
            ex.sendResponseHeaders(200, bytes.length);
            ex.getResponseBody().write(bytes);
            ex.close();
        });
        server.start();
        gateway = "http://127.0.0.1:" + server.getAddress().getPort() + "/";
        Files.createDirectories(dir.resolve("secrets"));
        Files.writeString(dir.resolve("secrets").resolve("backend.env"), "EPAY_TEST_KEY=" + KEY + "\n");
    }

    @AfterEach
    void stop() {
        server.stop(0);
    }

    @Test
    void signSortsKeysDropsEmptyAndSignFieldsThenAppendsKey() throws Exception {
        Map<String, String> p = new LinkedHashMap<>();
        p.put("type", "alipay");
        p.put("pid", "1001");
        p.put("name", "积分包");
        p.put("money", "10.00");
        p.put("out_trade_no", "VX1");
        p.put("empty", "");
        p.put("sign", "x");
        p.put("sign_type", "MD5");
        String expected = HexFormat.of().formatHex(MessageDigest.getInstance("MD5").digest(
                ("money=10.00&name=积分包&out_trade_no=VX1&pid=1001&type=alipay" + KEY).getBytes(StandardCharsets.UTF_8)));
        assertEquals(expected, EpayService.sign(p, KEY));
    }

    @Test
    void payUrlCarriesSignedParameters() {
        String url = service().payUrl(channel(), order(3600), "wxpay");
        assertTrue(url.startsWith(gateway.replaceAll("/$", "") + "/submit.php?"));
        Map<String, String> q = query(URI.create(url));
        assertEquals("1001", q.get("pid"));
        assertEquals("36.00", q.get("money"));
        assertEquals("wxpay", q.get("type"));
        assertEquals("https://vimix.example.com/api/v1/payments/callback/epay/notify", q.get("notify_url"));
        String sign = q.remove("sign");
        assertEquals(EpayService.sign(q, KEY), sign);
    }

    @Test
    void notifyVerifiesSignatureAndMerchant() {
        Map<String, String> n = new HashMap<>(Map.of("pid", "1001", "trade_no", "T1", "out_trade_no", "VX20261019",
                "type", "alipay", "name", "积分包", "money", "36.00", "trade_status", "TRADE_SUCCESS"));
        n.put("sign", EpayService.sign(n, KEY));
        n.put("sign_type", "MD5");
        EpayService.Paid paid = service().verifyNotify(channel(), n).orElseThrow();
        assertTrue(paid.success());
        assertEquals(3600, paid.amountMinor());
        n.put("money", "0.01");
        assertTrue(service().verifyNotify(channel(), n).isEmpty(), "篡改金额后签名失效");
    }

    @Test
    void activeQueryReportsPaidOnlyWhenStatusIsOne() {
        assertFalse(service().query(channel(), "VX20261019").orElseThrow().success());
        queryStatus = "1";
        EpayService.Paid paid = service().query(channel(), "VX20261019").orElseThrow();
        assertTrue(paid.success());
        assertEquals("T20261019001", paid.tradeNo());
        assertEquals(3600, paid.amountMinor());
    }

    private EpayService service() {
        VimixProperties props = new VimixProperties("local", dir.toString(), 24, 24, "t", "k", "p", "http://h", "http://s",
                "http://127.0.0.1:18080", null, 0);
        return new EpayService(JsonMapper.builder().build(), new SecretResolver(props), props);
    }

    private PaymentChannelRow channel() {
        return new PaymentChannelRow("ONLINE", "EPAY", "ACTIVE", "1001", "EPAY_TEST_KEY",
                "{\"gateway\":\"" + gateway + "\",\"payTypes\":[\"alipay\",\"wxpay\"],\"notifyBaseUrl\":\"https://vimix.example.com\"}");
    }

    private static OrderRow order(long amountMinor) {
        Instant now = Instant.now();
        return new OrderRow(1, "VX20261019", 1, "CREDIT_PACKAGE", 2, "2000 积分", amountMinor, "CNY", 2_000_000_000L, "ONLINE",
                "1001", null, "CREATED", null, false, now.plusSeconds(1800), null, null, now);
    }

    private static Map<String, String> query(URI uri) {
        Map<String, String> out = new HashMap<>();
        for (String pair : uri.getRawQuery().split("&")) {
            int i = pair.indexOf('=');
            out.put(URLDecoder.decode(pair.substring(0, i), StandardCharsets.UTF_8),
                    URLDecoder.decode(pair.substring(i + 1), StandardCharsets.UTF_8));
        }
        return out;
    }
}
