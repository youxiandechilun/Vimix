package com.vimix.admin.service;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

import com.vimix.admin.mapper.AdminQueryMapper;
import com.vimix.admin.service.AdminCommerceService.ChannelInput;
import com.vimix.common.auth.AdminPrincipal;
import com.vimix.common.config.VimixProperties;
import com.vimix.common.web.BusinessException;
import com.vimix.credit.mapper.OrderMapper;
import com.vimix.credit.model.OrderRows.PaymentChannelRow;
import com.vimix.credit.service.EpayService.EpayConfig;
import com.vimix.credit.service.PaymentSecretVault;
import com.vimix.membership.mapper.MembershipMapper;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.mockito.ArgumentCaptor;
import tools.jackson.databind.json.JsonMapper;

class AdminPaymentConfigurationTest {
    private static final String SECRET = "merchant-test-secret";
    private static final Instant NOW = Instant.parse("2026-10-19T00:00:00Z");
    private static final AdminPrincipal ADMIN = new AdminPrincipal(1, "管理员", Set.of("channels"));
    private static final EpayConfig CONFIG = new EpayConfig("https://pay.example.com/", List.of("alipay"), null, null);
    @TempDir Path directory;
    private final OrderMapper orders = mock(OrderMapper.class);
    private final AdminAuthService audit = mock(AdminAuthService.class);
    private final JsonMapper json = JsonMapper.builder().build();

    @Test
    void responsesContainOnlyConfiguredFlagAndNeverReturnSecretOrCiphertext() {
        String encrypted = vault().encrypt("ONLINE", SECRET, false);
        PaymentChannelRow stored = row(encrypted);
        when(orders.channels()).thenReturn(List.of(stored));
        String result = json.writeValueAsString(service().paymentChannels(ADMIN));
        assertTrue(result.contains("\"secretConfigured\":true"));
        for (String disallowed : List.of(SECRET, encrypted, "secretCiphertext", "secretEnv")) {
            assertFalse(result.contains(disallowed));
            assertFalse(stored.toString().contains(disallowed));
        }
        assertFalse(input(SECRET, "配置支付").toString().contains(SECRET));
    }

    @Test
    void writesEncryptedValueAndOnlyRedactedSummaryToAudit() {
        when(orders.lockChannel("ONLINE")).thenReturn(Optional.of(row(null)));
        when(orders.updateChannel(anyString(), anyString(), anyString(), anyString(), anyString(), anyString(), any()))
                .thenReturn(1);
        service().savePaymentChannel(ADMIN, "ONLINE", input(SECRET, "密钥更新 " + SECRET));
        ArgumentCaptor<String> encrypted = ArgumentCaptor.forClass(String.class);
        verify(orders).updateChannel(eq("ONLINE"), eq("EPAY"), eq("ACTIVE"), eq("1001"), encrypted.capture(),
                anyString(), eq(NOW));
        assertNotEquals(SECRET, encrypted.getValue());
        assertEquals(SECRET, vault().decrypt("ONLINE", encrypted.getValue()));
        verify(audit).audit(1L, "PAYMENT_CHANNEL", "payment_channel", "ONLINE", "密钥更新 [密钥已隐藏]", "EPAY");
    }

    @Test
    void emptySecretPreservesStoredCiphertextButChangingMerchantRequiresNewValue() {
        String encrypted = vault().encrypt("ONLINE", SECRET, false);
        when(orders.lockChannel("ONLINE")).thenReturn(Optional.of(row(encrypted)));
        when(orders.updateChannel(anyString(), anyString(), anyString(), anyString(), anyString(), anyString(), any()))
                .thenReturn(1);
        service().savePaymentChannel(ADMIN, "ONLINE", input("  ", "更新通知地址 " + SECRET));
        verify(orders).updateChannel(eq("ONLINE"), eq("EPAY"), eq("ACTIVE"), eq("1001"), eq(encrypted), anyString(), eq(NOW));
        verify(audit).audit(1L, "PAYMENT_CHANNEL", "payment_channel", "ONLINE", "更新通知地址 [密钥已隐藏]", "EPAY");
        ChannelInput changedMerchant = new ChannelInput("EPAY", "ACTIVE", "other", null, CONFIG, "更换商户");
        assertThrows(BusinessException.class, () -> service().savePaymentChannel(ADMIN, "ONLINE", changedMerchant));
    }

    @Test
    void lostMasterKeyBlocksSecretReplacementAndDoesNotCreateAnotherFile() throws Exception {
        String encrypted = vault().encrypt("ONLINE", SECRET, false);
        when(orders.lockChannel("ONLINE")).thenReturn(Optional.of(row(encrypted)));
        when(orders.configuredPaymentSecrets()).thenReturn(1L);
        Path key = directory.resolve("secrets/payment-master.key");
        Files.delete(key);
        assertThrows(BusinessException.class, () -> service().savePaymentChannel(ADMIN, "ONLINE", input("new-secret", "更换密钥")));
        assertFalse(Files.exists(key));
        verifyNoInteractions(audit);
        verify(orders, never()).updateChannel(any(), any(), any(), any(), any(), any(), any());
    }

    @Test
    void switchingAwayFromEpayClearsStoredMerchantSecret() {
        String encrypted = vault().encrypt("ONLINE", SECRET, false);
        when(orders.lockChannel("ONLINE")).thenReturn(Optional.of(row(encrypted)));
        when(orders.updateChannel(anyString(), anyString(), anyString(), anyString(), isNull(), isNull(), any()))
                .thenReturn(1);
        for (String provider : List.of("NONE", "DEV_SANDBOX")) {
            service().savePaymentChannel(ADMIN, "ONLINE", new ChannelInput(provider, "DISABLED", "1001", null, null, "切换支付服务商"));
            verify(orders).updateChannel(eq("ONLINE"), eq(provider), eq(provider.equals("NONE") ? "UNCONFIGURED" : "DISABLED"),
                    eq("1001"), isNull(), isNull(), eq(NOW));
        }
    }

    @Test
    void rotationRedactsBothOldAndNewSecretsFromAuditReason() {
        String encrypted = vault().encrypt("ONLINE", SECRET, false);
        when(orders.lockChannel("ONLINE")).thenReturn(Optional.of(row(encrypted)));
        when(orders.configuredPaymentSecrets()).thenReturn(1L);
        when(orders.updateChannel(anyString(), anyString(), anyString(), anyString(), anyString(), anyString(), any()))
                .thenReturn(1);
        service().savePaymentChannel(ADMIN, "ONLINE", input("rotated-test-secret", "从 " + SECRET + " 更新为 rotated-test-secret"));
        verify(audit).audit(1L, "PAYMENT_CHANNEL", "payment_channel", "ONLINE", "从 [密钥已隐藏] 更新为 [密钥已隐藏]", "EPAY");
    }

    @Test
    void clearingUnreadableOldSecretUsesControlledAuditReason() throws Exception {
        String encrypted = vault().encrypt("ONLINE", SECRET, false);
        when(orders.lockChannel("ONLINE")).thenReturn(Optional.of(row(encrypted)));
        when(orders.updateChannel(anyString(), anyString(), anyString(), anyString(), isNull(), isNull(), any()))
                .thenReturn(1);
        Files.delete(directory.resolve("secrets/payment-master.key"));
        service().savePaymentChannel(ADMIN, "ONLINE", new ChannelInput("NONE", "DISABLED", "1001", null, null, "停用 " + SECRET));
        verify(audit).audit(1L, "PAYMENT_CHANNEL", "payment_channel", "ONLINE", "支付配置已更新；原密钥不可用，修改原因已隐藏", "NONE");
    }

    @Test
    void caseInsensitiveDatabaseLookupUsesCanonicalChannelForEncryptionAndAudit() {
        when(orders.lockChannel("online")).thenReturn(Optional.of(row(null)));
        when(orders.updateChannel(anyString(), anyString(), anyString(), anyString(), anyString(), anyString(), any()))
                .thenReturn(1);
        service().savePaymentChannel(ADMIN, "online", input(SECRET, "配置支付"));
        ArgumentCaptor<String> encrypted = ArgumentCaptor.forClass(String.class);
        verify(orders).updateChannel(eq("ONLINE"), eq("EPAY"), eq("ACTIVE"), eq("1001"), encrypted.capture(), anyString(), eq(NOW));
        assertEquals(SECRET, vault().decrypt("ONLINE", encrypted.getValue()));
        verify(audit).audit(1L, "PAYMENT_CHANNEL", "payment_channel", "ONLINE", "配置支付", "EPAY");
    }

    @Test
    void requiresPermissionAndFirstSecretAndKnownState() {
        assertThrows(BusinessException.class, () -> service().paymentChannels(new AdminPrincipal(1, "用户管理员", Set.of("users"))));
        verifyNoInteractions(orders);
        when(orders.lockChannel("ONLINE")).thenReturn(Optional.of(row(null)));
        assertThrows(BusinessException.class, () -> service().savePaymentChannel(ADMIN, "ONLINE", input(null, "配置支付")));
        assertThrows(BusinessException.class, () -> service().savePaymentChannel(ADMIN, "ONLINE",
                new ChannelInput("EPAY", "arbitrary", "1001", SECRET, CONFIG, "配置支付")));
        verifyNoInteractions(audit);
    }

    private PaymentChannelRow row(String encrypted) {
        return new PaymentChannelRow("ONLINE", "EPAY", "ACTIVE", "1001", encrypted, json.writeValueAsString(CONFIG));
    }

    private ChannelInput input(String secret, String reason) {
        return new ChannelInput("EPAY", "ACTIVE", "1001", secret, CONFIG, reason);
    }

    private VimixProperties properties() {
        return new VimixProperties("local", directory.toString(), 24, 24, "internal", "unrelated", "sandbox",
                "http://h", "http://s", "http://127.0.0.1:18080", null, 0);
    }

    private PaymentSecretVault vault() { return new PaymentSecretVault(properties()); }

    private AdminCommerceService service() {
        return new AdminCommerceService(mock(AdminQueryMapper.class), mock(MembershipMapper.class), orders, audit,
                Clock.fixed(NOW, ZoneOffset.UTC), properties(), json, vault());
    }
}
