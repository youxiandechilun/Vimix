package com.vimix.credit.service;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

import com.vimix.common.config.VimixProperties;
import com.vimix.credit.mapper.OrderMapper;
import com.vimix.credit.model.OrderRows.PaymentChannelRow;
import com.vimix.membership.service.MembershipService;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Clock;
import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import tools.jackson.databind.json.JsonMapper;

class OrderPaymentStatusTest {
    @TempDir Path directory;
    private final OrderMapper orders = mock(OrderMapper.class);

    @Test
    void legacyActiveChannelWithoutEncryptedSecretCannotStartPurchases() {
        when(orders.channel("ONLINE")).thenReturn(Optional.of(channel(null)));
        var status = service().paymentStatus();
        assertFalse(status.available());
        assertTrue(status.payTypes().isEmpty());
        assertFalse(Files.exists(directory.resolve("secrets/payment-master.key")));
    }

    @Test
    void lostOrDamagedMasterKeyMakesConfiguredChannelUnavailable() throws Exception {
        String encrypted = vault().encrypt("ONLINE", "merchant-test-key", false);
        when(orders.channel("ONLINE")).thenReturn(Optional.of(channel(encrypted)));
        Files.delete(directory.resolve("secrets/payment-master.key"));
        var status = service().paymentStatus();
        assertFalse(status.available());
        assertTrue(status.payTypes().isEmpty());
        assertFalse(status.reason().contains("主密钥"), "客户端不显示服务器存储实现信息");
    }

    @Test
    void validEncryptedSecretMakesChannelAvailableWithoutCallingGateway() {
        String encrypted = vault().encrypt("ONLINE", "merchant-test-key", false);
        when(orders.channel("ONLINE")).thenReturn(Optional.of(channel(encrypted)));
        var status = service().paymentStatus();
        assertTrue(status.available());
        assertEquals(List.of("alipay"), status.payTypes());
    }

    @Test
    void localSandboxDoesNotNeedAMerchantSecretOrMasterKeyFile() {
        when(orders.channel("ONLINE")).thenReturn(Optional.of(new PaymentChannelRow("ONLINE", "DEV_SANDBOX", "ACTIVE", null, null, null)));
        var status = service().paymentStatus();
        assertTrue(status.available());
        assertTrue(status.devSandbox());
        assertFalse(Files.exists(directory.resolve("secrets/payment-master.key")));
    }

    private PaymentChannelRow channel(String encrypted) {
        return new PaymentChannelRow("ONLINE", "EPAY", "ACTIVE", "1001", encrypted,
                "{\"gateway\":\"https://unreachable.invalid/\",\"payTypes\":[\"alipay\"]}");
    }

    private VimixProperties properties() {
        return new VimixProperties("local", directory.toString(), 24, 24, "internal", "unrelated", "sandbox",
                "http://h", "http://s", "http://127.0.0.1:18080", null, 0);
    }

    private PaymentSecretVault vault() { return new PaymentSecretVault(properties()); }

    private OrderService service() {
        return new OrderService(orders, mock(MembershipService.class), properties(), Clock.systemUTC(),
                new EpayService(JsonMapper.builder().build(), vault(), properties()), mock(PaymentCallbackService.class));
    }
}
