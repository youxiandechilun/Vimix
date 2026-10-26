package com.vimix.modelcfg.service;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

import com.vimix.admin.service.AdminAuthService;
import com.vimix.admin.mapper.AdminCatalogDeletionMapper;
import com.vimix.common.auth.AdminPrincipal;
import com.vimix.common.config.SecretResolver;
import com.vimix.common.web.BusinessException;
import com.vimix.modelcfg.mapper.ModelConnectionMapper;
import com.vimix.modelcfg.mapper.ModelConnectionMapper.ConnectionRow;
import com.vimix.modelcfg.model.ModelRows.ModelRow;
import com.vimix.modelcfg.service.ModelConnectionService.ConnectionInput;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.Optional;
import java.util.Set;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.json.JsonMapper;

class ModelConnectionServiceTest {
    private final ModelConnectionMapper mapper = mock(ModelConnectionMapper.class);
    private final ModelSecretVault vault = mock(ModelSecretVault.class);
    private final SecretResolver secrets = mock(SecretResolver.class);
    private final AdminAuthService audit = mock(AdminAuthService.class);
    private final Clock clock = Clock.fixed(Instant.parse("2026-10-20T00:00:00Z"), ZoneOffset.UTC);
    private final AdminCatalogDeletionMapper work = mock(AdminCatalogDeletionMapper.class);
    private final ModelConnectionService service = new ModelConnectionService(mapper, vault, secrets, audit, clock, work);
    private final AdminPrincipal admin = new AdminPrincipal(1, "管理员", Set.of("models"));
    private final ConnectionRow connection = new ConnectionRow(7, "共享服务", "https://relay.example/v1", null, "encrypted-key", null);

    @Test
    void sharedConnectionDoesNotOverwriteIndividualModelIdentityOrCapabilities() {
        when(mapper.share(7)).thenReturn(Optional.of(connection));
        ModelRow first = service.bind(model("vision-a", true, 64000));
        ModelRow second = service.bind(model("text-b", false, 32000));
        assertEquals(first.connectionId(), second.connectionId());
        assertEquals(connection.baseUrl(), first.baseUrl());
        assertEquals("vision-a", first.modelId());
        assertEquals("text-b", second.modelId());
        assertTrue(first.acceptsImages());
        assertFalse(second.acceptsImages());
        assertEquals(64000, first.contextWindow());
        assertEquals(32000, second.contextWindow());
        assertEquals("openai-responses", first.protocol());
        assertFalse(first.enabled());
    }

    @Test
    void blankKeyOnEditKeepsStoredSecretAndRefreshesAllLinkedModels() {
        when(mapper.lock(7)).thenReturn(Optional.of(connection));
        when(mapper.find(7)).thenReturn(Optional.of(connection));
        service.save(admin, new ConnectionInput(7, "已改名服务", "https://relay.example/v1/", "", "调整名称"));
        verify(vault, never()).encrypt(anyString(), anyString(), anyBoolean());
        verify(mapper).update(7, "已改名服务", "https://relay.example/v1", null, "encrypted-key", clock.instant());
        verify(mapper).refreshModels(7, "已改名服务", "https://relay.example/v1", null, clock.instant());
    }

    @Test
    void updatedKeyIsEncryptedAndNeverReturnedOrPutInAuditDetail() {
        when(mapper.lock(7)).thenReturn(Optional.of(connection));
        when(mapper.find(7)).thenReturn(Optional.of(connection));
        when(mapper.storedSecrets()).thenReturn(1L);
        when(vault.encrypt("7", "private-model-key", true)).thenReturn("new-encrypted-value");
        ConnectionInput input = new ConnectionInput(7, "共享服务", connection.baseUrl(), "private-model-key", "更新凭据");
        String json = JsonMapper.builder().build().writeValueAsString(service.save(admin, input));
        assertFalse(json.contains("private-model-key"));
        assertFalse(json.contains("secretCiphertext"));
        assertFalse(input.toString().contains("private-model-key"));
        verify(mapper).update(7, "共享服务", connection.baseUrl(), null, "new-encrypted-value", clock.instant());
        verify(audit).audit(1L, "MODEL_CONNECTION_SAVE", "model_connection", "7", "更新凭据", "供应商信息及凭据已更新");
    }

    @Test void addressChangeRequiresAnExplicitKeyBeforeAnyModelOrCredentialIsChanged() {
        when(mapper.lock(7)).thenReturn(Optional.of(connection));
        assertThrows(BusinessException.class, () -> service.save(admin,
                new ConnectionInput(7, "共享服务", "https://other.example/v1", "", "换地址")));
        verify(mapper, never()).update(anyLong(), anyString(), anyString(), any(), any(), any());
        verifyNoInteractions(vault, work);
    }

    @Test void activeWorkRejectsCredentialChangeButAllowsOnlyRenaming() {
        when(mapper.lock(7)).thenReturn(Optional.of(connection));
        when(mapper.find(7)).thenReturn(Optional.of(connection));
        when(mapper.lockModels(7)).thenReturn(java.util.List.of(11L, 12L));
        when(work.modelHasActiveWork(12)).thenReturn(true);
        assertThrows(BusinessException.class, () -> service.save(admin,
                new ConnectionInput(7, "共享服务", connection.baseUrl(), "new-key", "换密钥")));
        verify(mapper, never()).update(anyLong(), anyString(), anyString(), any(), any(), any());
        service.save(admin, new ConnectionInput(7, "改名", connection.baseUrl(), "", "改名"));
        verify(mapper).refreshModels(7, "改名", connection.baseUrl(), null, clock.instant());
    }

    @Test void billingOnlyHistoryAllowsReplacingCredentialsWithoutTouchingItsBillingState() {
        when(mapper.lock(7)).thenReturn(Optional.of(connection));
        when(mapper.find(7)).thenReturn(Optional.of(connection));
        when(mapper.lockModels(7)).thenReturn(java.util.List.of(12L));
        when(vault.encrypt(eq("7"), eq("corrected-key"), anyBoolean())).thenReturn("corrected-cipher");
        service.save(admin, new ConnectionInput(7, "共享服务", connection.baseUrl(), "corrected-key", "修正原凭据"));
        verify(work).modelHasActiveWork(12);
        verify(work).modelHasRecoverableUnknownWork(12);
        verify(work).modelHasUnconfirmedAgentWork(12);
        verify(mapper).update(7, "共享服务", connection.baseUrl(), null, "corrected-cipher", clock.instant());
    }

    @Test void originalProviderTaskAndStaleAgentStillProtectTheOriginalRoute() {
        when(mapper.lock(7)).thenReturn(Optional.of(connection));
        when(mapper.lockModels(7)).thenReturn(java.util.List.of(12L));
        when(work.modelHasRecoverableUnknownWork(12)).thenReturn(true);
        var media = assertThrows(BusinessException.class, () -> service.save(admin,
                new ConnectionInput(7, "共享服务", connection.baseUrl(), "new-key", "更换Key")));
        assertTrue(media.getMessage().contains("原任务号"));
        assertFalse(media.getMessage().contains("正在执行"));
        when(work.modelHasRecoverableUnknownWork(12)).thenReturn(false);
        when(work.modelHasUnconfirmedAgentWork(12)).thenReturn(true);
        var stale = assertThrows(BusinessException.class, () -> service.save(admin,
                new ConnectionInput(7, "共享服务", "https://other.example/v1", "new-key", "更换路由")));
        assertTrue(stale.getMessage().contains("原 Agent 单元超时后尚未确认结束"));
        verify(mapper, never()).update(anyLong(), anyString(), anyString(), any(), any(), any());
        verify(vault, never()).encrypt(anyString(), anyString(), anyBoolean());
        verifyNoInteractions(audit);
    }

    @Test void repeatingTheSameKeyDoesNotRefreshVersionsOrRejectActiveWork() {
        when(mapper.lock(7)).thenReturn(Optional.of(connection));
        when(vault.decrypt("7", "encrypted-key")).thenReturn("same-key");
        service.save(admin, new ConnectionInput(7, "共享服务", connection.baseUrl(), "same-key", "重复提交"));
        verify(mapper, never()).refreshModels(anyLong(), anyString(), anyString(), any(), any());
        verify(vault, never()).encrypt(anyString(), anyString(), anyBoolean());
        verifyNoInteractions(work, audit);
    }

    @Test
    void referencedConnectionCannotBeDeleted() {
        when(mapper.lock(7)).thenReturn(Optional.of(connection));
        when(mapper.modelCount(7)).thenReturn(2L);
        assertThrows(BusinessException.class, () -> service.delete(admin, 7, "删除"));
        verify(mapper, never()).delete(anyLong());
    }

    @Test void zeroPriceLocalSpeechMustBeRepricedBeforeChangingToRemoteProvider() {
        var local = new ConnectionRow(7, "本机配音", "http://127.0.0.1:18999/v1", null, "fixture-cipher", clock.instant());
        when(mapper.lock(7)).thenReturn(Optional.of(local));
        when(mapper.zeroPriceModelCount(7, clock.instant())).thenReturn(1L);
        assertThrows(BusinessException.class, () -> service.save(admin,
                new ConnectionInput(7, "远程服务", "https://remote.example/v1", "fixture-key", "更换服务")));
        verify(mapper, never()).update(anyLong(), anyString(), anyString(), any(), any(), any());
        verify(mapper, never()).refreshModels(anyLong(), anyString(), anyString(), any(), any());
    }

    @Test
    void rejectsInvalidUrlsAndAllowsLocalMockService() {
        assertEquals("http://127.0.0.1:19000/v1", ModelConnectionService.validateUrl("http://127.0.0.1:19000/v1/"));
        for (String url : new String[] { "javascript:alert(1)", "https://key@relay.example/v1", "https://relay.example/v1?key=x", "http://relay.example/v1" }) {
            assertThrows(BusinessException.class, () -> ModelConnectionService.validateUrl(url));
        }
    }

    static ModelRow model(String id, boolean images, int context) {
        return new ModelRow(0, "model-code", "模型", "TEXT", "openai-responses", "旧服务", "https://old.example", "OLD_KEY",
                id, images, "high", context, 4096, "text", null, false, null, false, false, false, null, 7L);
    }
}
